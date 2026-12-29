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
import dev.nquangit.corestra.integration.calls.CallPlan;
import dev.nquangit.corestra.integration.calls.CallValues;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.scenario.ScenarioRunner.Tried;
import dev.nquangit.corestra.session.SessionGuard;

import javax.swing.SwingUtilities;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Project functions called around one Repeater request ({@link CallHeaders}). {@link #before} runs the Before calls and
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

    /** Why a request was not sent. */
    private static final class Stop extends Exception {
        private final String headline;
        Stop(String headline, String message) { super(message, null, false, false); this.headline = headline; }
    }

    private final CorestraTrafficOrigin origin;
    private final Supplier<String> key;
    private final Supplier<List<ProjectFunction>> functions;
    private final Caller caller;
    private final Function<HttpRequestToBeSent, CorestraSessionHttpHandler.Person> person;
    private final Duration limit;
    private final Map<Integer, Waiting> waiting = new LinkedHashMap<>();
    private final Set<Thread> running = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    /**
     * @param origin what Corestra sends itself, which never calls functions (null = unknown)
     * @param key    the key of this project
     * @param person whom the Session Handler will send a request as
     * @param limit  how long one call may take
     */
    public FunctionCallHandlers(CorestraTrafficOrigin origin, Supplier<String> key, Supplier<List<ProjectFunction>> functions, Caller caller,
                                Function<HttpRequestToBeSent, CorestraSessionHttpHandler.Person> person, Duration limit) {
        this.origin = origin;
        this.key = Objects.requireNonNull(key);
        this.functions = Objects.requireNonNull(functions);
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
            @Override public RequestToBeSentAction handleHttpRequestToBeSent(HttpRequestToBeSent request) { return RequestToBeSentAction.continueWith(request); }
            @Override public ResponseReceivedAction handleHttpResponseReceived(HttpResponseReceived response) { return incoming(response); }
        };
    }

    // ── the request ─────────────────────────────────────────────────────────

    private RequestToBeSentAction outgoing(HttpRequestToBeSent request) {
        if (!CallHeaders.has(request)) return RequestToBeSentAction.continueWith(request);
        try (LogTrace.Scope ignored = LogTrace.open(RequestLogText.trace(request::messageId))) {
            take(request.messageId());
            HttpRequest plain = CallHeaders.strip(request);
            if (origin != null && origin.owns(request) || SessionGuard.isActive() || AutoTriggerHttpHandler.hasProxyPipelineMarker(request)
                    || request.hasHeader(CorestraSessionHandlingAction.INTERACTION_ABORT_HEADER)) {
                return RequestToBeSentAction.continueWith(plain);
            }
            List<String> lines = request.headers().stream().filter(header -> CallHeaders.isCall(header.name())).map(header -> header.value()).toList();
            boolean repeater = request.toolSource().toolType() == ToolType.REPEATER;
            String own = key.get();
            if (!repeater && lines.stream().noneMatch(line -> CallHeaders.keyOf(line).equals(own))) {
                CorestraLog.warn(CorestraLog.Area.SCENARIOS, "Function calls", "Removed a function call that was written for another project; nothing was called",
                        CorestraLog.details("Request", RequestLogText.of(request), "Tool", RequestLogText.tool(request), "Header", String.join("\n", lines)));
                return RequestToBeSentAction.continueWith(plain);
            }
            if (!repeater) throw new Stop("function calls work only in Repeater", "Function calls work only in Repeater, this request comes from "
                    + request.toolSource().toolType().toolName() + ". Send it from Repeater, or remove the " + CallHeaders.BEFORE + " and " + CallHeaders.AFTER + " headers.");
            if (closed) throw new Stop("Corestra is unloaded", "Corestra is being unloaded, so it cannot call functions.");
            if (lines.stream().anyMatch(line -> !CallHeaders.keyOf(line).equals(own))) throw new Stop("function call of another project",
                    "A function call of this request was written for another project, so nothing was called. Right-click the request > Extensions > Corestra > Call a function…, open that call and write it again.");
            return RequestToBeSentAction.continueWith(called(request, plain));
        } catch (Stop stop) {
            CorestraLog.warn(CorestraLog.Area.SCENARIOS, "Function calls", "Request not sent: " + stop.headline,
                    CorestraLog.details("Request", RequestLogText.of(request), "Reason", stop.getMessage()));
            return stopped(stop.headline, stop.getMessage());
        } catch (RuntimeException failure) { // never let {{order.id}} or the headers out
            CorestraLog.error(CorestraLog.Area.SCENARIOS, "Function calls", "Request not sent: the function calls failed",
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
        CallPlan plan = plan(request, path, headers, body, problems);
        if (!problems.isEmpty()) throw new Stop("a function call cannot run", String.join("\n", problems) + "\n\nNo function was called.");
        CorestraSessionHttpHandler.Person who = person.apply(request);
        if (!who.problem().isEmpty()) throw new Stop("no session for the function calls", who.problem() + "\n\nNo function was called.");

        CallValues values = new CallValues();
        values.request(headers, ContentDecoding.text(body, header(headers, "content-encoding")));
        Map<String, String> result = new LinkedHashMap<>();
        List<String> done = new ArrayList<>();
        for (CallPlan.Step step : plan.before()) {
            String problem = run(step, values, who, result, "before the request");
            if (problem != null) throw new Stop("a function call failed", step.call().shown() + ": " + problem + already(done));
            done.add(step.call().shown());
        }
        HttpRequest filled;
        try { filled = filled(plain, path, headers, body, values); }
        catch (IllegalArgumentException unfit) { throw new Stop("a value could not be put into the request", unfit.getMessage() + already(done)); }
        List<String> sent = headerLines(filled.headers());
        String sentBody = plan.after().isEmpty() ? "" : Objects.requireNonNullElse(filled.bodyToString(), "");
        values.request(sent, ContentDecoding.text(sentBody, header(sent, "content-encoding")));
        put(request.messageId(), new Waiting(plan, values, who, result, RequestLogText.of(filled)));
        return filled;
    }

    private CallPlan plan(HttpRequestToBeSent request, String path, List<String> headers, String body, List<String> problems) {
        List<CallHeaders.Call> calls = new ArrayList<>();
        request.headers().stream().filter(header -> CallHeaders.isCall(header.name())).forEach(header -> {
            try { calls.add(CallHeaders.read(CallHeaders.BEFORE.equalsIgnoreCase(header.name()), header.value())); }
            catch (IllegalArgumentException unreadable) { problems.add(unreadable.getMessage()); }
        });
        if (!problems.isEmpty()) { // a call that could not be read would only make others look wrong
            CallPlan.of(calls, functions.get(), List.of(), problems);
            return null;
        }
        List<String> texts = new ArrayList<>(headers);
        texts.add(path);
        texts.add(body);
        return CallPlan.of(calls, functions.get(), texts, problems);
    }

    private static String already(List<String> done) {
        return done.isEmpty() ? "" : "\n\nAlready done: " + String.join(", ", done) + ".";
    }

    private static HttpRequest filled(HttpRequest plain, String path, List<String> headers, String body, CallValues values) {
        String line = values.request(path, true);
        List<String> lines = headers.stream().map(header -> values.request(header, false)).toList();
        String text = values.request(body, null);
        if (!text.equals(body) && JsonCast.valid("json", body) && !JsonCast.valid("json", text)) {
            CorestraLog.warn(CorestraLog.Area.SCENARIOS, "Function calls", "The body is no longer valid JSON with the results of the calls in it; sent as it is",
                    CorestraLog.details("Request", RequestLogText.of(plain), "Hint", "{{order.id | jsonEscape}} keeps quotes and line breaks of a value inside its text", "Body", text));
        }
        return HttpRequestMutationAdapter.apply(plain, RequestMutationResult.of(plain.method() + " " + line + " " + plain.httpVersion(), lines, text, List.of()));
    }

    // ── the response ────────────────────────────────────────────────────────

    private ResponseReceivedAction incoming(HttpResponseReceived received) {
        try (LogTrace.Scope ignored = LogTrace.open(RequestLogText.trace(received::messageId))) {
            HttpResponse response = ResponseDebugHeaders.without(received, CallHeaders.RESULT); // the target must not speak for Corestra
            Waiting state = take(received.messageId());
            if (state == null) return ResponseReceivedAction.continueWith(response);
            try { runAfter(state, response); }
            catch (RuntimeException failure) {
                CorestraLog.error(CorestraLog.Area.SCENARIOS, "Function calls", "The calls after the response failed", CorestraLog.describe(failure));
                state.result().put("error", String.valueOf(failure.getMessage()));
            }
            return ResponseReceivedAction.continueWith(state.result().isEmpty() ? response : response.withAddedHeader(CallHeaders.RESULT, CallHeaders.json(state.result())));
        }
    }

    private void runAfter(Waiting state, HttpResponse response) {
        List<CallPlan.Step> calls = state.plan().after();
        if (calls.isEmpty()) return;
        if (StoppedResponse.is(response)) {
            calls.forEach(step -> state.result().put(step.call().name(), "not run: Corestra did not send the request"));
            CorestraLog.info(CorestraLog.Area.SCENARIOS, "Function calls", "Calls after the response not run: Corestra did not send the request", state.request());
            return;
        }
        List<String> headers = headerLines(response.headers());
        state.values().response(response.statusCode(), headers,
                ContentDecoding.text(Objects.requireNonNullElse(response.bodyToString(), ""), header(headers, "content-encoding")));
        for (CallPlan.Step step : calls) {
            String problem = run(step, state.values(), state.person(), state.result(), "after the response");
            if (problem == null) continue;
            state.values().failed(step.call().name());
            state.result().put(step.call().name(), shown(problem));
            CorestraLog.warn(CorestraLog.Area.SCENARIOS, step.call().shown(), "Call after the response " + problem, state.request());
        }
    }

    // ── one call ────────────────────────────────────────────────────────────

    /** Runs {@code step} and keeps what it gave; returns why it did not work, or null. */
    private String run(CallPlan.Step step, CallValues values, CorestraSessionHttpHandler.Person who, Map<String, String> result, String when) {
        boolean after = !step.call().before();
        Map<String, String> args;
        try { args = values.arguments(step.call()); }
        catch (IllegalArgumentException missing) { return "not run: " + missing.getMessage(); }
        long start = System.nanoTime();
        Tried tried = call(step, args, who);
        String problem = problem(tried);
        if (problem != null) return after ? "failed: " + problem : problem;
        String name = step.call().name();
        values.results(name, tried.outputs());
        if (after || tried.outputs().isEmpty()) result.put(name, "done");
        tried.outputs().forEach((output, value) -> result.put(name + "." + output, shown(value)));
        CorestraLog.info(CorestraLog.Area.SCENARIOS, step.call().shown(), "Called " + step.function().name() + " " + when + " as " + who.name(),
                CorestraLog.details("Person", who.name() + " (" + who.why() + ")", "Arguments", CallHeaders.json(args), "Results", CallHeaders.json(tried.outputs()),
                        "Requests", String.join(", ", tried.sent().stream().map(sent -> sent.step() + " " + sent.status()).toList()),
                        "Took", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) + " ms"));
        return null;
    }

    private Tried call(CallPlan.Step step, Map<String, String> args, CorestraSessionHttpHandler.Person who) {
        if (SwingUtilities.isEventDispatchThread()) return failed("a function cannot run on the thread that draws the screen");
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
            return task.get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException slow) {
            return failed("it took longer than " + limit.toSeconds() + " seconds and was stopped. What it had sent may still have been carried out");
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

    private static Tried failed(String problem) { return new Tried(Map.of(), List.of(), problem); }

    /** Why a call does not count as done: its own problem, or the last request was not accepted; else null. */
    private static String problem(Tried tried) {
        ScenarioResult.Sent last = tried.sent().isEmpty() ? null : tried.sent().getLast();
        if (!tried.problem().isBlank()) return tried.problem() + (last == null ? "" : " (last request: step " + last.step() + ", " + last.status() + ")");
        if (last == null) return null;
        String answer = Objects.requireNonNullElse(last.answer(), "");
        boolean bad = last.status() >= 400 && !answer.startsWith("accepted") || answer.startsWith("refused") || answer.startsWith("session lost")
                || answer.startsWith("no answer") || answer.startsWith("not sent");
        return bad ? "step " + last.step() + " was " + (answer.startsWith("refused") ? answer : "not accepted" + (answer.isBlank() ? "" : ", " + answer)) + " (" + last.status() + ")" : null;
    }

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
        synchronized (waiting) { return waiting.remove(messageId); }
    }

    private void put(int messageId, Waiting state) {
        Waiting lost = null;
        synchronized (waiting) {
            if (closed) return;
            waiting.put(messageId, state);
            if (waiting.size() > MAX_WAITING) lost = waiting.remove(waiting.keySet().iterator().next());
        }
        if (lost != null && !lost.plan().after().isEmpty())
            CorestraLog.warn(CorestraLog.Area.SCENARIOS, "Function calls", "No response came for a request, so its calls after the response were not run", lost.request());
    }

    @Override public void close() {
        closed = true;
        running.forEach(Thread::interrupt);
        synchronized (waiting) { waiting.clear(); }
    }
}
