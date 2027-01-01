package dev.nquangit.corestra.integration;

import burp.api.montoya.core.ToolType;
import burp.api.montoya.http.handler.HttpHandler;
import burp.api.montoya.http.handler.HttpRequestToBeSent;
import burp.api.montoya.http.handler.HttpResponseReceived;
import burp.api.montoya.http.handler.RequestToBeSentAction;
import burp.api.montoya.http.handler.ResponseReceivedAction;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.diagnostics.LogTrace;
import dev.nquangit.corestra.http.extract.ContentDecoding;
import dev.nquangit.corestra.http.inject.RequestMutationResult;
import dev.nquangit.corestra.http.transform.JsonCast;
import dev.nquangit.corestra.integration.calls.CallHeaders;
import dev.nquangit.corestra.integration.calls.CallPlaceholders;
import dev.nquangit.corestra.integration.calls.CallPlan;
import dev.nquangit.corestra.integration.calls.CallValues;
import dev.nquangit.corestra.scenario.FunctionSlots;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.scenario.ScenarioRunner.Tried;
import dev.nquangit.corestra.session.SessionGuard;

import javax.swing.SwingUtilities;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Project functions called around one request of Repeater or Intruder ({@link CallHeaders}). {@link #before} runs the Before calls and
 * fills the request; it is registered before the Session Handler, so the session is read after the calls. {@link #after}
 * is registered last: it runs the After calls on the response Burp shows. Whatever goes wrong before the request
 * leaves stops it with a 503 that says why; after that it is only told, the response stays the server's.
 */
public final class FunctionCallHandlers implements AutoCloseable {
    /** Requests that wait for their response; the oldest is given up beyond this. */
    private static final int MAX_WAITING = 200;
    private static final int MAX_SHOWN = 1_000;

    /** Runs a function as a Session profile (blank = as captured); blocking, an interrupt stops it. */
    public interface Caller {
        Tried call(ProjectFunction function, Map<String, String> args, String sessionProfileId);
    }

    private record Waiting(CallPlan plan, CallValues values, CorestraSessionHttpHandler.Person person, Map<String, String> result, String request) { }

    /** Why a call did not work; {@code details} = who, arguments, results and requests, as far as it came. */
    private record Failure(String why, String details) { }

    /** Why a request was not sent. */
    private static final class Stop extends Exception {
        private final String headline, details;
        Stop(String headline, String message) { this(headline, message, ""); }
        Stop(String headline, String message, String details) { super(message, null, false, false); this.headline = headline; this.details = details; }
    }

    private final CorestraTrafficOrigin origin;
    private final Supplier<String> key;
    private final Supplier<List<ProjectFunction>> functions;
    private final Function<ProjectFunction, Map<String, FunctionSlots.NotGiven>> notGiven;
    private final Caller caller;
    private final BiFunction<HttpRequest, String, CorestraSessionHttpHandler.Person> person;
    private final Duration limit;
    private final Map<Integer, Waiting> waiting = new LinkedHashMap<>();
    /** Requests that every handler of Corestra let through: their response is the server's, whatever it says. */
    private final Set<Integer> left = new HashSet<>();
    private final Set<Thread> running = ConcurrentHashMap.newKeySet();
    /** When a response that calls wait for is missed. */
    Duration missedAfter = Duration.ofSeconds(150);
    private volatile boolean closed;

    /**
     * @param origin what Corestra sends itself, which never calls functions (null = unknown)
     * @param key    the key of this project
     * @param notGiven see {@link CallPlan#of}
     * @param person whom the Session Handler will send a request of a tool (its name) as
     * @param limit  how long one call may take
     */
    public FunctionCallHandlers(CorestraTrafficOrigin origin, Supplier<String> key, Supplier<List<ProjectFunction>> functions,
                                Function<ProjectFunction, Map<String, FunctionSlots.NotGiven>> notGiven, Caller caller,
                                BiFunction<HttpRequest, String, CorestraSessionHttpHandler.Person> person, Duration limit) {
        this.origin = origin;
        this.key = Objects.requireNonNull(key);
        this.functions = Objects.requireNonNull(functions);
        this.notGiven = Objects.requireNonNull(notGiven);
        this.caller = Objects.requireNonNull(caller);
        this.person = Objects.requireNonNull(person);
        this.limit = Objects.requireNonNull(limit);
    }

    /** Register after Global Retry and before the Session Handler. */
    public HttpHandler before() {
        return new HttpHandler() {
            @Override public RequestToBeSentAction handleHttpRequestToBeSent(HttpRequestToBeSent request) { return outgoing(request); }
            @Override public ResponseReceivedAction handleHttpResponseReceived(HttpResponseReceived response) { return ResponseReceivedAction.continueWith(response); }
        };
    }

    /** Register after every other handler. */
    public HttpHandler after() {
        return new HttpHandler() {
            @Override public RequestToBeSentAction handleHttpRequestToBeSent(HttpRequestToBeSent request) {
                synchronized (waiting) { if (waiting.containsKey(request.messageId())) left.add(request.messageId()); }
                return RequestToBeSentAction.continueWith(request);
            }
            @Override public ResponseReceivedAction handleHttpResponseReceived(HttpResponseReceived response) { return incoming(response); }
        };
    }

    // ── the request ─────────────────────────────────────────────────────────

    private RequestToBeSentAction outgoing(HttpRequestToBeSent request) {
        if (!CallHeaders.has(request)) return RequestToBeSentAction.continueWith(RequestLinePlaceholders.readable(request, false));
        try (LogTrace.Scope ignored = LogTrace.open(RequestLogText.trace(request::messageId))) {
            take(request.messageId());
            HttpRequest plain = RequestLinePlaceholders.readable(CallHeaders.strip(request), true);
            if (origin != null && origin.owns(request) || SessionGuard.isActive() || AutoTriggerHttpHandler.hasProxyPipelineMarker(request)
                    || request.hasHeader(CorestraSessionHandlingAction.INTERACTION_ABORT_HEADER)) {
                return RequestToBeSentAction.continueWith(plain);
            }
            List<String> lines = request.headers().stream().filter(header -> CallHeaders.isCall(header.name())).map(header -> header.value()).toList();
            ToolType from = request.toolSource().toolType();
            boolean calls = from == ToolType.REPEATER || from == ToolType.INTRUDER; // Intruder: once per payload
            String own = key.get();
            if (!calls && lines.stream().noneMatch(line -> CallHeaders.keyOf(line).equals(own))) {
                CorestraLog.warn(CorestraLog.Area.FUNCTIONS, "Function calls", "Removed a function call that was written for another project; nothing was called",
                        CorestraLog.details("Request", RequestLogText.of(request), "Tool", RequestLogText.tool(request), "Header", String.join("\n", lines)));
                return RequestToBeSentAction.continueWith(plain);
            }
            if (!calls) throw new Stop("function calls work only in Repeater and Intruder", "Function calls work only in Repeater and Intruder, this request comes from "
                    + from.toolName() + ". Send it from Repeater, or remove the " + CallHeaders.BEFORE + " and " + CallHeaders.AFTER + " headers.");
            if (closed) throw new Stop("Corestra is unloaded", "Corestra is being unloaded, so it cannot call functions.");
            if (lines.stream().anyMatch(line -> !CallHeaders.keyOf(line).equals(own))) throw new Stop("function call of another project",
                    "A function call of this request was written for another project, so nothing was called. Right-click the request > Extensions > Corestra > Call a function…, open that call and write it again.");
            return RequestToBeSentAction.continueWith(called(request, plain));
        } catch (Stop stop) {
            CorestraLog.warn(CorestraLog.Area.FUNCTIONS, "Function calls", "Request not sent: " + stop.headline,
                    CorestraLog.details("Request", RequestLogText.of(request), "Reason", stop.getMessage()) + (stop.details.isEmpty() ? "" : "\n" + stop.details));
            return stopped(stop.headline, stop.getMessage());
        } catch (RuntimeException failure) { // never let {{order.id}} or the headers out
            CorestraLog.error(CorestraLog.Area.FUNCTIONS, "Function calls", "Request not sent: the function calls failed",
                    CorestraLog.details("Request", RequestLogText.of(request), "Error", CorestraLog.describe(failure)));
            return stopped("function calls failed", String.valueOf(failure.getMessage()));
        }
    }

    private static RequestToBeSentAction stopped(String headline, String why) {
        return RequestToBeSentAction.spoof(StoppedResponse.create(headline, "Corestra did not send this request.\n\n" + why + "\n"));
    }

    private HttpRequest called(HttpRequestToBeSent request, HttpRequest plain) throws Stop {
        String path = Objects.requireNonNullElse(plain.path(), "/"), body = Objects.requireNonNullElse(plain.bodyToString(), "");
        List<String> headers = headerLines(plain.headers());
        List<String> problems = new ArrayList<>();
        CallPlan plan = plan(request, RequestLinePlaceholders.firstLine(plain), path, headers, body, problems);
        if (!problems.isEmpty()) throw new Stop("a function call cannot run", String.join("\n", problems) + "\n\nNo function was called.");
        String tool = request.toolSource().toolType().name();
        CorestraSessionHttpHandler.Person who = person.apply(plain, tool);
        if (!who.problem().isEmpty()) throw new Stop("no session for the function calls", who.problem() + "\n\nNo function was called.");

        CallValues values = new CallValues(java.util.stream.Stream.concat(plan.before().stream(), plan.after().stream()).map(step -> step.call().name()).toList());
        values.request(headers, ContentDecoding.text(body, header(headers, "content-encoding")));
        Map<String, String> result = new LinkedHashMap<>();
        List<String> done = new ArrayList<>();
        for (CallPlan.Step step : plan.before()) {
            Failure failure = run(step, values, who, result, "before the request");
            if (failure != null) throw new Stop("a function call failed", step.call().shown() + ": " + failure.why() + already(done), failure.details());
            done.add(step.call().shown());
        }
        HttpRequest filled;
        try { filled = filled(plain, path, headers, body, values); }
        catch (IllegalArgumentException unfit) { throw new Stop("a value could not be put into the request", unfit.getMessage() + already(done)); }
        if (!done.isEmpty()) { // a value in the path may bring the request into the scope of someone else
            CorestraSessionHttpHandler.Person now = person.apply(filled, tool);
            if (!now.problem().isEmpty() || !now.profileId().equals(who.profileId())) throw new Stop("the function calls ran as someone else",
                    "The calls ran as " + who.name() + " (" + who.why() + "), but with their values in it this request "
                            + (now.problem().isEmpty() ? "would be sent as " + now.name() + " (" + now.why() + ")" : "cannot be sent: " + now.problem())
                            + ". Name the user in the request with " + dev.nquangit.corestra.session.SessionManager.ACTOR_HEADER + ", then both are the same." + already(done));
        }
        List<String> sent = headerLines(filled.headers());
        String sentBody = plan.after().isEmpty() ? "" : Objects.requireNonNullElse(filled.bodyToString(), "");
        values.request(sent, ContentDecoding.text(sentBody, header(sent, "content-encoding")));
        put(request.messageId(), new Waiting(plan, values, who, result, RequestLogText.of(filled)));
        return filled;
    }

    private CallPlan plan(HttpRequestToBeSent request, String line, String path, List<String> headers, String body, List<String> problems) {
        List<CallHeaders.Call> calls = new ArrayList<>();
        request.headers().stream().filter(header -> CallHeaders.isCall(header.name())).forEach(header -> {
            try { calls.add(CallHeaders.read(CallHeaders.BEFORE.equalsIgnoreCase(header.name()), header.value())); }
            catch (IllegalArgumentException unreadable) { problems.add(unreadable.getMessage()); }
        });
        if (!problems.isEmpty()) { // a call that could not be read would only make others look wrong
            CallPlan.of(calls, functions.get(), notGiven, List.of(), problems);
            return null;
        }
        List<String> known = CallPlaceholders.shown(path);
        CallPlaceholders.shown(line).stream().filter(one -> !known.contains(one)).findFirst().ifPresent(lost ->
                problems.add("The first line of the request, “" + line.strip() + "”, cannot be read, so " + lost + " in it cannot be filled in. Write it as: METHOD /path HTTP/1.1, with %20 for a space"));
        List<String> texts = new ArrayList<>(headers);
        texts.add(path);
        texts.add(body);
        return CallPlan.of(calls, functions.get(), notGiven, texts, problems);
    }

    private static String already(List<String> done) {
        return done.isEmpty() ? "" : "\n\nAlready done: " + String.join(", ", done) + ".";
    }

    private static HttpRequest filled(HttpRequest plain, String path, List<String> headers, String body, CallValues values) {
        String line = values.request(path, true);
        List<String> lines = headers.stream().map(header -> values.request(header, false)).toList();
        String text = values.request(body, null);
        if (!text.equals(body) && JsonCast.valid("json", body) && !JsonCast.valid("json", text)) {
            CorestraLog.warn(CorestraLog.Area.FUNCTIONS, "Function calls", "The body is no longer valid JSON with the results of the calls in it; sent as it is",
                    CorestraLog.details("Request", RequestLogText.of(plain), "Hint", "{{order.id | jsonEscape}} keeps quotes and line breaks of a value inside its text", "Body", text));
        }
        return HttpRequestMutationAdapter.apply(plain, RequestMutationResult.of(plain.method() + " " + line + " " + plain.httpVersion(), lines, text, List.of()));
    }

    // ── the response ────────────────────────────────────────────────────────

    private ResponseReceivedAction incoming(HttpResponseReceived received) {
        try (LogTrace.Scope ignored = LogTrace.open(RequestLogText.trace(received::messageId))) {
            HttpResponse response = ResponseDebugHeaders.without(received, CallHeaders.RESULT); // the target must not speak for Corestra
            boolean passed;
            synchronized (waiting) { passed = left.contains(received.messageId()); }
            Waiting state = take(received.messageId());
            if (state == null) return ResponseReceivedAction.continueWith(response);
            try { runAfter(state, response, passed); }
            catch (RuntimeException failure) {
                CorestraLog.error(CorestraLog.Area.FUNCTIONS, "Function calls", "The calls after the response failed", CorestraLog.describe(failure));
                state.result().put("error", String.valueOf(failure.getMessage()));
            }
            return ResponseReceivedAction.continueWith(state.result().isEmpty() ? response : response.withAddedHeader(CallHeaders.RESULT, CallHeaders.json(state.result())));
        }
    }

    /** @param passed no handler of Corestra stopped the request, so a response that says so is the server's */
    private void runAfter(Waiting state, HttpResponse response, boolean passed) {
        List<CallPlan.Step> calls = state.plan().after();
        if (calls.isEmpty()) return;
        if (StoppedResponse.is(response) && !passed) {
            calls.forEach(step -> state.result().put(step.call().name(), "not run: Corestra did not send the request"));
            CorestraLog.info(CorestraLog.Area.FUNCTIONS, "Function calls", "Calls after the response not run: Corestra did not send the request", state.request());
            return;
        }
        List<String> headers = headerLines(response.headers());
        state.values().response(response.statusCode(), headers,
                ContentDecoding.text(Objects.requireNonNullElse(response.bodyToString(), ""), header(headers, "content-encoding")));
        for (CallPlan.Step step : calls) {
            Failure failure = run(step, state.values(), state.person(), state.result(), "after the response");
            if (failure == null) continue;
            state.values().failed(step.call().name());
            state.result().put(step.call().name(), shown(failure.why()));
            CorestraLog.warn(CorestraLog.Area.FUNCTIONS, step.call().shown(), "Call after the response " + failure.why(),
                    CorestraLog.details("Request", state.request()) + (failure.details().isEmpty() ? "" : "\n" + failure.details()));
        }
    }

    // ── one call ────────────────────────────────────────────────────────────

    /** Runs {@code step} and keeps what it gave; returns why it did not work, or null. */
    private Failure run(CallPlan.Step step, CallValues values, CorestraSessionHttpHandler.Person who, Map<String, String> result, String when) {
        boolean after = !step.call().before();
        Map<String, String> args;
        try { args = values.arguments(step.call()); }
        catch (IllegalArgumentException missing) { return new Failure("not run: " + missing.getMessage(), ""); }
        String left = args.size() == step.function().params().size() ? "" : FunctionSlots.leftToCapture(notGiven.apply(step.function()), args.keySet(), "; ");
        long start = System.nanoTime();
        Tried tried = call(step, args, who);
        String details = CorestraLog.details("Person", who.name() + " (" + who.why() + ")", "Arguments", CallHeaders.json(args), "Not given", left, "Results", CallHeaders.json(tried.outputs()),
                "Requests", String.join(", ", tried.sent().stream().map(FunctionCallHandlers::sent).toList()),
                "Took", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) + " ms");
        if (!tried.problem().isBlank()) return new Failure((after ? "failed: " : "") + tried.problem()
                + (tried.sent().isEmpty() ? "" : ". Requests of this call: " + String.join(", ", tried.sent().stream().map(FunctionCallHandlers::sent).toList())), details);
        String name = step.call().name();
        values.results(name, tried.outputs());
        for (String note : tried.notes()) CorestraLog.warn(CorestraLog.Area.FUNCTIONS, step.call().shown(), note, details);
        if (after || tried.outputs().isEmpty()) result.put(name, "done");
        if (!tried.notes().isEmpty()) result.put(name + " clean-up", shown(tried.notes().getFirst()));
        tried.outputs().forEach((output, value) -> result.put(name + "." + output, shown(value)));
        CorestraLog.info(CorestraLog.Area.FUNCTIONS, step.call().shown(), "Called " + step.function().name() + " " + when + " as " + who.name(), details);
        return null;
    }

    private static String sent(ScenarioResult.Sent sent) {
        return sent.step() + " (" + (sent.status() > 0 ? String.valueOf(sent.status()) : sent.request().isBlank() ? "not sent" : "no answer") + ")";
    }

    private Tried call(CallPlan.Step step, Map<String, String> args, CorestraSessionHttpHandler.Person who) {
        if (SwingUtilities.isEventDispatchThread()) return failed("a function cannot run on the thread that draws the screen");
        // A function made of steps ends by itself at its own limit; its last request and its clean-up come on top of that.
        Duration most = step.function().ofSteps() ? limit.plusSeconds(step.function().steps().maxSeconds()) : limit;
        String trace = LogTrace.current();
        FutureTask<Tried> task = new FutureTask<>(() -> {
            try (LogTrace.Scope ignored = LogTrace.open(trace)) { return caller.call(step.function(), args, who.profileId()); }
        });
        Thread thread = new Thread(task, "corestra-call-" + step.call().name());
        thread.setDaemon(true);
        running.add(thread);
        try {
            if (closed) return failed("Stopped: Corestra is being unloaded");
            thread.start();
            return task.get(most.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException slow) {
            thread.interrupt();
            Tried had = whatWasDone(task); List<ScenarioResult.Sent> sent = had.sent();
            return new Tried(Map.of(), sent, "it took longer than " + most.toSeconds() + " seconds and was stopped. What it had sent may still have been carried out"
                    + (had.cleanUp().isEmpty() ? "" : ". Not cleaned up: " + String.join(", ", had.cleanUp().stream().map(dev.nquangit.corestra.scenario.ScenarioRunner.CleanUp::shown).toList()))
                    + (sent.isEmpty() ? ". It is still waiting for an answer, so what it sent is not known here: look at the end of Burp's Logger" : ""));
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            return failed("Stopped. What it had sent may still have been carried out");
        } catch (ExecutionException failure) {
            return failed(String.valueOf(failure.getCause().getMessage()));
        } finally {
            running.remove(thread);
            if (!task.isDone()) thread.interrupt();
        }
    }

    /** What a call that was just stopped had done; it needs a moment to end. */
    private static Tried whatWasDone(FutureTask<Tried> task) {
        try { return task.get(1, TimeUnit.SECONDS); }
        catch (InterruptedException stop) { Thread.currentThread().interrupt(); return failed(""); }
        catch (ExecutionException | TimeoutException unknown) { return failed(""); }
    }

    private static Tried failed(String problem) { return new Tried(Map.of(), List.of(), problem); }

    private static String shown(String value) {
        return value.length() <= MAX_SHOWN ? value : value.substring(0, MAX_SHOWN) + "… (" + value.length() + " characters)";
    }

    private static List<String> headerLines(List<burp.api.montoya.http.message.HttpHeader> headers) {
        return headers.stream().map(header -> header.name() + ": " + header.value()).toList();
    }

    private static String header(List<String> headers, String name) {
        return headers.stream().filter(line -> line.regionMatches(true, 0, name + ":", 0, name.length() + 1)).findFirst().map(line -> line.substring(name.length() + 1).strip()).orElse("");
    }

    // ── waiting for the response ────────────────────────────────────────────

    private Waiting take(int messageId) {
        synchronized (waiting) { left.remove(messageId); return waiting.remove(messageId); }
    }

    private void put(int messageId, Waiting state) {
        Waiting lost = null;
        synchronized (waiting) {
            if (closed) return;
            waiting.put(messageId, state);
            if (waiting.size() > MAX_WAITING) lost = take(waiting.keySet().iterator().next());
        }
        if (lost != null && !lost.plan().after().isEmpty())
            CorestraLog.warn(CorestraLog.Area.FUNCTIONS, "Function calls", "No response came for a request, so its calls after the response were not run", lost.request());
        if (state.plan().after().isEmpty()) return;
        String trace = LogTrace.current();
        CompletableFuture.delayedExecutor(missedAfter.toMillis(), TimeUnit.MILLISECONDS).execute(() -> {
            boolean sent;
            synchronized (waiting) {
                if (waiting.get(messageId) != state) return;
                sent = left.contains(messageId);
            }
            try (LogTrace.Scope ignored = LogTrace.open(trace)) {
                CorestraLog.warn(CorestraLog.Area.FUNCTIONS, "Function calls", (sent ? "No response after " + missedAfter.toSeconds() + " seconds" : "The request was stopped before it was sent") + ", so the calls after the response have not run: "
                        + String.join(", ", state.plan().after().stream().map(step -> step.call().shown()).toList()), "They run only when a response comes. If the connection failed or you cancelled the request, run what they should clean up by hand.\n" + state.request());
            }
        });
    }

    @Override public void close() {
        closed = true;
        running.forEach(Thread::interrupt);
        synchronized (waiting) { waiting.clear(); left.clear(); }
    }
}
