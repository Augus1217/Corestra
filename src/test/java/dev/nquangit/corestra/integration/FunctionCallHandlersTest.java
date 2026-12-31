package dev.nquangit.corestra.integration;

import burp.api.montoya.core.ToolSource;
import burp.api.montoya.core.ToolType;
import burp.api.montoya.http.handler.HttpHandler;
import burp.api.montoya.http.handler.HttpRequestToBeSent;
import burp.api.montoya.http.handler.HttpResponseReceived;
import burp.api.montoya.http.handler.RequestAction;
import burp.api.montoya.http.handler.RequestToBeSentAction;
import burp.api.montoya.http.handler.ResponseReceivedAction;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import dev.nquangit.corestra.access.repository.InMemoryAccessRepository;
import dev.nquangit.corestra.auth.AuthFailureRule;
import dev.nquangit.corestra.auth.AuthFallbackPolicy;
import dev.nquangit.corestra.auth.AuthInjectionLocation;
import dev.nquangit.corestra.auth.AuthInjectionMode;
import dev.nquangit.corestra.auth.AuthInjectionRule;
import dev.nquangit.corestra.auth.AuthKeepAliveConfig;
import dev.nquangit.corestra.auth.AuthProfile;
import dev.nquangit.corestra.auth.AuthProvider;
import dev.nquangit.corestra.auth.AuthRetryPolicy;
import dev.nquangit.corestra.auth.AuthRuleType;
import dev.nquangit.corestra.auth.AuthState;
import dev.nquangit.corestra.auth.runtime.AuthFlowRunResult;
import dev.nquangit.corestra.auth.runtime.AuthInjectionRuleRenderer;
import dev.nquangit.corestra.auth.runtime.AuthManager;
import dev.nquangit.corestra.auth.runtime.AuthRuleEvaluator;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.execution.TestFlowEngineFactory;
import dev.nquangit.corestra.http.extract.ExtractionService;
import dev.nquangit.corestra.http.inject.InjectionService;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.scenario.ScenarioRunner.Tried;
import dev.nquangit.corestra.session.SessionManager;
import dev.nquangit.corestra.session.SessionProfileRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/** Functions called around a Repeater request, with the real Session Handler after them. */
@ResourceLock("MontoyaObjectFactory")
class FunctionCallHandlersTest {
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(61_000), ZoneOffset.UTC);
    private static final String PAY = "POST /pay HTTP/1.1\r\nHost: app.test\r\n%s\r\n{\"order\": \"{{order.id}}\", \"t\": \"{{auth.token}}\"}";
    private static final String BEFORE = "X-Corestra-Before: k7f2 order = create_order {\"amount\": 5}\r\n";
    private static final String AFTER = "X-Corestra-After: k7f2 undo = refund {\"order\": \"{{order.id}}\", \"payment\": \"{{response.json.data.paymentId}}\"}\r\n";

    private final CorestraLog log = new CorestraLog();
    private final List<String> calls = new ArrayList<>();
    private final Map<String, Function<Map<String, String>, Tried>> answers = new HashMap<>();
    private final List<ProjectFunction> functions = new ArrayList<>(List.of(
            function("create_order", List.of("amount"), List.of("id")), function("refund", List.of("order", "payment"), List.of("status")),
            function("reset", List.of(), List.of())));
    private final List<HttpRequest> resent = new ArrayList<>();
    private final InMemoryAccessRepository access = new InMemoryAccessRepository();
    private MontoyaObjectFactory previousFactory;
    private SessionManager manager;
    private CorestraSessionHttpHandler session;
    private FunctionCallHandlers handlers;
    private ToolType tool = ToolType.REPEATER;
    private int lastId;
    private HttpResponse stopped;

    @BeforeEach void setUp() {
        previousFactory = ObjectFactoryLocator.FACTORY;
        MontoyaObjectFactory messages = ManualTestMessages.factory();
        ObjectFactoryLocator.FACTORY = ManualTestMessages.proxy(MontoyaObjectFactory.class, (p, m, a) -> switch (m.getName()) {
            case "requestResult" -> {
                for (Object part : a) if (part instanceof HttpResponse response) stopped = response;
                yield ManualTestMessages.proxy(RequestToBeSentAction.class, (q, n, b) -> switch (n.getName()) {
                    case "request" -> a.length == 4 ? a[1] : a[0];
                    case "action" -> a.length == 4 ? a[0] : RequestAction.CONTINUE;
                    default -> null;
                });
            }
            case "responseResult" -> ManualTestMessages.proxy(ResponseReceivedAction.class, (q, n, b) -> n.getName().equals("response") ? a[0] : null);
            default -> Proxy.getInvocationHandler(messages).invoke(messages, m, a);
        });
        log.setRecordLevel(CorestraLog.Level.DEBUG);
        CorestraLog.install(log);
        access.saveAuthProvider(new AuthProvider("provider", "Login", "", true, "login", "refresh", "",
                List.of(new AuthInjectionRule("token", "token", true, AuthInjectionLocation.COOKIE, "token", "{{auth.token}}", AuthInjectionMode.OVERRIDE)), List.of(),
                List.of(new AuthFailureRule("401", "401", true, AuthRuleType.STATUS_CODE, "401", "")), AuthFallbackPolicy.LOGIN_ONLY,
                AuthRetryPolicy.LOGIN_AND_RETRY_ONCE, 3_600L, AuthKeepAliveConfig.disabled(), List.of())
                .withLiveResend(new dev.nquangit.corestra.auth.LiveResendPolicy(List.of("POST"), "")));
        AuthManager auth = new AuthManager(access, (flowId, actor, p, env, purpose, mode) ->
                AuthFlowRunResult.executed(true, "ok", 200, Map.of("token", "again"), "", List.of()), new AuthRuleEvaluator(), CLOCK);
        manager = new SessionManager(new SessionProfileRepository(), List::of, TestFlowEngineFactory.withHttpClient(r -> { throw new AssertionError("extra request"); }),
                new ExtractionService(), CLOCK, access, auth, new AuthInjectionRuleRenderer());
        access.saveAuthProfile(new AuthProfile("alice", "Alice", "USER", "provider", Map.of(),
                new AuthState(Map.of("token", "alice"), Map.of(), Map.of(), 10_000_000, 1_000), true));
        manager.createLinkedProfile("alice", "Alice", true).orElseThrow();
        session = new CorestraSessionHttpHandler(manager, new InjectionService());
        session.setRetrySender(request -> { resent.add(request); return ManualTestMessages.response("HTTP/1.1 200 OK\r\n\r\n{\"data\":{\"paymentId\":\"p-2\"}}"); });
        answers.put("create_order", args -> done(Map.of("id", "10\"42")));
        answers.put("refund", args -> done(Map.of("status", "refunded")));
        answers.put("reset", args -> done(Map.of()));
        handlers = handlers(Duration.ofSeconds(20));
    }

    private FunctionCallHandlers handlers(Duration limit) {
        return new FunctionCallHandlers(null, () -> "k7f2", () -> functions, function -> function.name().equals("refund") ? Map.of("payment", new dev.nquangit.corestra.scenario.FunctionSlots.NotGiven("p-0", "as captured, p-0")) : Map.of(), (function, args, profile) -> {
            assertTrue(Thread.currentThread().getName().startsWith("corestra-call-"), Thread.currentThread().getName());
            synchronized (calls) { calls.add(function.name() + args + " as " + (profile.isEmpty() ? "captured" : manager.profiles().stream().filter(p -> p.id().equals(profile)).findFirst().orElseThrow().name())); }
            return answers.get(function.name()).apply(args);
        }, session::personOf, limit);
    }

    @AfterEach void restore() {
        handlers.close();
        ObjectFactoryLocator.FACTORY = previousFactory;
        CorestraLog.install(null);
    }

    // ── the whole way ───────────────────────────────────────────────────────

    @Test void callsRunAroundTheRequestAndTheResponseSaysWhatTheyGave() {
        answers.put("create_order", args -> done(Map.of("id", "1042")));
        HttpRequest sent = send("Alice", PAY.formatted(BEFORE + AFTER));
        assertEquals("{\"order\": \"1042\", \"t\": \"alice\"}", sent.bodyToString());
        assertEquals("token=alice", sent.headerValue("Cookie"));
        assertEquals(String.valueOf(sent.bodyToString().length()), sent.headerValue("Content-Length"));
        assertTrue(sent.headers().stream().noneMatch(header -> header.name().startsWith("X-Corestra")), sent.toString());
        assertEquals(List.of("create_order{amount=5} as Alice"), calls);

        HttpResponse shown = receive(sent, "HTTP/1.1 422 No\r\nX-Corestra-Result: fake\r\nx-corestra-result: {\"order.id\": \"1\"}\r\n\r\n{\"data\":{\"paymentId\":\"p-1\"}}");

        assertEquals("create_order{amount=5} as Alice, refund{order=1042, payment=p-1} as Alice", String.join(", ", calls));
        assertEquals(List.of("{\"order.id\": \"1042\", \"undo\": \"done\", \"undo.status\": \"refunded\"}"), result(shown));
        assertEquals("{\"data\":{\"paymentId\":\"p-1\"}}", shown.bodyToString());
        assertEquals(2, log.snapshot().stream().filter(e -> e.level() == CorestraLog.Level.INFO && e.area() == CorestraLog.Area.FUNCTIONS).count(), log.snapshot().toString());
    }

    @Test void aParameterThatIsNotGivenIsNamedInTheLog() {
        String body = stop("Alice", PAY.formatted("X-Corestra-Before: k7f2 undo = refund {\"payment\": \"p-1\"}\r\n"));
        assertTrue(body.contains("needs a value for “order”"), body);
        send("Alice", PAY.formatted("X-Corestra-Before: k7f2 order = create_order {\"amount\": 5}\r\nX-Corestra-Before: k7f2 undo = refund {\"order\": \"7\"}\r\n"));
        assertEquals("refund{order=7} as Alice", calls.getLast());
        assertTrue(log.snapshot().stream().anyMatch(entry -> entry.details().contains("payment: as captured, p-0")), log.snapshot().toString());
    }

    @Test void aMissingValueSkipsOnlyItsOwnCall() {
        HttpRequest sent = send("Alice", PAY.formatted(BEFORE + AFTER + "X-Corestra-After: k7f2 again = refund {\"order\": \"{{undo.status}}\", \"payment\": \"1\"}\r\n"
                + "X-Corestra-After: k7f2 clean = reset\r\n"));
        HttpResponse shown = receive(sent, "HTTP/1.1 500 No\r\n\r\n{\"data\":{}}");
        assertEquals(List.of("{\"order.id\": \"10\\\"42\", \"undo\": \"not run: the response has no value at data.paymentId\", \"again\": \"not run: “undo” gave no result\", \"clean\": \"done\"}"
                .replace("“", "\\u201C").replace("”", "\\u201D")), result(shown));
        assertEquals(2, calls.size(), calls.toString());
        assertEquals(2, log.snapshot().stream().filter(e -> e.level() == CorestraLog.Level.WARN && e.message().startsWith("Call after")).count(), "seen on the Log icon too");
    }

    @Test void anAfterCallThatIsRefusedSaysSo() {
        answers.put("refund", args -> new Tried(Map.of("status", "x"), List.of(answer("2 Refund", 403, "refused")), "2 Refund was refused with 403"));
        HttpResponse shown = receive(send("Alice", PAY.formatted(BEFORE + AFTER)), "HTTP/1.1 200 OK\r\n\r\n{\"data\":{\"paymentId\":\"p-1\"}}");
        assertTrue(result(shown).getFirst().contains("\"undo\": \"failed: 2 Refund was refused with 403. Requests of this call: 2 Refund (403)\""), result(shown).toString());
    }

    // ── nothing is sent ─────────────────────────────────────────────────────

    @Test void aFailedCallStopsTheRequestAndSaysWhatAlreadyHappened() {
        answers.put("refund", args -> new Tried(Map.of(), List.of(answer("1 Open", 200, "accepted"), answer("2 Refund", 403, "refused: no rights")), "2 Refund was refused with 403, no rights"));
        String body = stop("Alice", PAY.formatted(BEFORE + "X-Corestra-Before: k7f2 back = refund {\"order\": \"{{order.id}}\", \"payment\": \"\"}\r\n" + AFTER));
        assertTrue(body.contains("back = refund"), body);
        assertTrue(body.contains("2 Refund was refused with 403, no rights. Requests of this call: 1 Open (200), 2 Refund (403)"), body);
        assertTrue(body.contains("Already done: order = create_order"), body);
        assertEquals(2, calls.size());
        assertNull(receive(null, "HTTP/1.1 503 x\r\nX-Corestra-Blocked: x\r\n\r\n").headerValue("X-Corestra-Result"));
        assertEquals(2, calls.size(), "no After call for a request that was not sent");
        String logged = log.snapshot().stream().filter(e -> e.message().startsWith("Request not sent")).findFirst().orElseThrow().details();
        for (String part : List.of("Alice", "\"order\"", "1 Open (200), 2 Refund (403)")) assertTrue(logged.contains(part), logged);
    }

    @Test void aTargetCannotPretendThatCorestraStoppedTheRequest() {
        HttpRequest sent = send("Alice", PAY.formatted(BEFORE + AFTER));
        HttpResponse shown = receive(sent, "HTTP/1.1 503 x\r\nX-Corestra-Blocked: x\r\n\r\n{\"data\":{\"paymentId\":\"p-1\"}}");
        assertEquals(2, calls.size(), "the server answered, so the After call runs");
        assertTrue(result(shown).getFirst().contains("\"undo\": \"done\""), result(shown).toString());
    }

    @Test void aMissingResponseIsTold() throws Exception {
        handlers.missedAfter = Duration.ofMillis(50);
        send("Alice", PAY.formatted(BEFORE + AFTER));
        send("Alice", PAY.formatted(BEFORE)); // nothing waits for this one
        for (int i = 0; i < 100 && missed() == 0; i++) Thread.sleep(20);
        Thread.sleep(150);
        assertEquals(1, missed(), log.snapshot().toString());
    }
    private long missed() { return log.snapshot().stream().filter(e -> e.level() == CorestraLog.Level.WARN && e.message().contains("have not run: undo = refund")).count(); }

    @Test void aRequestLineThatCannotBeReadIsNotSentWithItsPlaceholder() {
        String line = "GET GET /start?id={{order.id}} HTTP/1.1"; // Burp keeps the line, and its path is only "GET"
        String body = stop("Alice", line + "\r\nHost: app.test\r\n" + BEFORE + "\r\n");
        assertTrue(body.contains("GET GET /start") && body.contains("{{order.id}}"), body);
        assertEquals(List.of(), calls);
    }

    /** Measured in Burp: the path ends at the first space, so the rest of the line went out as it was typed. */
    @Test void spacesInAPlaceholderOfTheFirstLineDoNotHideIt() {
        String sent = send("Alice", "GET /{{ order.id | sha256 }}?t={{runtime.epoch | sha256}}&j={{7*7|x}} HTTP/1.1\r\nHost: app.test\r\n" + BEFORE + "\r\n").toString();
        assertTrue(sent.matches("(?s)GET /[0-9a-f]{64}\\?t=[0-9a-f]{64}&j=\\{\\{7\\*7\\|x}} HTTP/1\\.1\r\n.*"), sent);
        sent = send("Alice", "GET /?t={{ runtime.epoch | sha256 }}&j={{config.items|x}} HTTP/1.1\r\nHost: app.test\r\n\r\n").toString(); // without a call
        assertTrue(sent.matches("(?s)GET /\\?t=[0-9a-f]{64}&j=\\{\\{config\\.items\\|x}} HTTP/1\\.1\r\n.*"), sent);
        String body = stop("Alice", "GET /{{order.id | append:a b}} HTTP/1.1\r\nHost: app.test\r\n" + BEFORE + "\r\n");
        assertTrue(body.contains("with %20 for a space"), body);
    }

    @Test void aValueThatBringsTheRequestToSomeoneElseStopsIt() {
        var alice = manager.profiles().stream().filter(p -> p.name().equals("Alice")).findFirst().orElseThrow();
        manager.saveProfile(alice.withConfig(alice.name(), dev.nquangit.corestra.session.SessionScope.custom(List.of(new dev.nquangit.corestra.session.SessionScopeCriterion(
                dev.nquangit.corestra.session.SessionCriterionType.PATH, "", "^/vip/"))), alice.authConfig(), alice.scheduler(), alice.injectionRules(), alice.extractionRules()));
        answers.put("create_order", args -> done(Map.of("id", "vip")));
        String body = stop(null, "GET /{{order.id}}/ HTTP/1.1\r\nHost: app.test\r\n" + BEFORE + "\r\n");
        assertTrue(body.contains("ran as captured") && body.contains("would be sent as Alice") && body.contains("X-Corestra-User") && body.contains("Already done"), body);
    }

    @Test void aProblemOfTheFunctionAndAnExceptionAreNamed() {
        answers.put("create_order", args -> new Tried(Map.of(), List.of(), "id could not be read"));
        assertTrue(stop("Alice", PAY.formatted(BEFORE)).contains("order = create_order: id could not be read"));
        answers.put("create_order", args -> { throw new IllegalStateException("boom"); });
        assertTrue(stop("Alice", PAY.formatted(BEFORE)).contains("boom"));
    }

    @Test void aMistakeInAnyCallIsFoundBeforeTheFirstOneRuns() {
        String body = stop("Alice", PAY.formatted(BEFORE + "X-Corestra-After: k7f2 undo = refnd {}\r\nX-Corestra-After: k7f2 request = reset\r\n"));
        assertTrue(body.contains("there is no function “refnd”"), body);
        assertTrue(body.contains("“request” already means something else"), body);
        assertEquals(List.of(), calls);
    }

    @Test void aCallIsStoppedAtItsTimeLimit() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);
        answers.put("create_order", args -> {
            try { Thread.sleep(60_000); } catch (InterruptedException stop) { interrupted.countDown(); }
            return new Tried(Map.of(), List.of(answer("1 Send", 200, "accepted")), "Stopped");
        });
        handlers = handlers(Duration.ofMillis(150));
        String body = stop("Alice", PAY.formatted(BEFORE));
        assertTrue(body.contains("took longer than"), body);
        assertTrue(body.contains("may still have been carried out. Requests of this call: 1 Send (200)"), body);
        assertTrue(interrupted.await(5, TimeUnit.SECONDS));
    }

    @Test void unloadingStopsARunningCallAndSendsNothing() throws Exception {
        CountDownLatch running = new CountDownLatch(1);
        answers.put("create_order", args -> {
            running.countDown();
            try { Thread.sleep(60_000); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
            return new Tried(Map.of(), List.of(), "Stopped");
        });
        String[] body = {""};
        Thread burp = new Thread(() -> body[0] = stop("Alice", PAY.formatted(BEFORE)));
        burp.start();
        assertTrue(running.await(5, TimeUnit.SECONDS));
        handlers.close();
        burp.join(5_000);
        assertTrue(body[0].contains("Stopped"), body[0]);
        assertTrue(stop("Alice", PAY.formatted(BEFORE)).contains("unloaded"));
    }

    @Test void intruderCallsOncePerPayload() {
        int[] made = {0};
        answers.put("create_order", args -> done(Map.of("id", "9" + made[0]++)));
        tool = ToolType.INTRUDER;
        for (int payload = 0; payload < 3; payload++) {
            HttpRequest sent = send("Alice", PAY.formatted(BEFORE));
            assertTrue(sent.toString().contains("9" + payload), sent.toString());
            assertFalse(sent.hasHeader("X-Corestra-Before"));
        }
        assertEquals(3, calls.size());
        assertTrue(stop("Alice", "GET / HTTP/1.1\r\nHost: app.test\r\nX-Corestra-Before: evil a = reset\r\n\r\n").contains("another project"));
    }

    @Test void onlyRepeaterAndIntruderWithTheKeyOfThisProjectCall() {
        tool = ToolType.SCANNER;
        assertTrue(stop("Alice", PAY.formatted(BEFORE)).contains("only in Repeater and Intruder"));
        String planted = "GET / HTTP/1.1\r\nHost: app.test\r\nX-Corestra-Before: evil a = reset\r\n\r\n";
        tool = ToolType.PROXY;
        assertFalse(send("Alice", planted).hasHeader("X-Corestra-Before"), "a page cannot plant a call");
        assertEquals(1, log.snapshot().stream().filter(e -> e.level() == CorestraLog.Level.WARN && e.message().contains("another project")).count());
        tool = ToolType.REPEATER;
        assertTrue(stop("Alice", planted).contains("another project"));
        assertEquals(List.of(), calls);
    }

    @Test void aSecretIsNeverPulledInByAResult() {
        answers.put("create_order", args -> done(Map.of("id", "{{credentials.password}}")));
        assertTrue(stop("Alice", PAY.formatted(BEFORE)).contains("With {{order.id}} filled in, the request holds {{credentials.password}}"));
    }

    @Test void aValueThatBreaksTheRequestLineOrAHeaderIsNotSent() {
        answers.put("create_order", args -> done(Map.of("id", "a b\r\nX: 1")));
        String path = "GET /o/%s HTTP/1.1\r\nHost: app.test\r\n" + BEFORE + "\r\n";
        assertTrue(stop("Alice", path.formatted("{{order.id}}")).contains("Write %7B%7Border.id%7D%7D"));
        assertEquals("/o/a+b%0D%0AX%3A+1", send("Alice", path.formatted("{{order.id|urlEncode}}")).path());
        assertEquals("/o/a%20b%0D%0AX%3A%201", send("Alice", path.formatted("%7B%7Border.id%7D%7D")).path());
        assertTrue(stop("Alice", "GET / HTTP/1.1\r\nHost: app.test\r\nX-Id: {{order.id}}\r\n" + BEFORE + "\r\n").contains("line break"));
    }

    @Test void aBodyThatStopsBeingJsonIsSentWithAWarning() {
        assertEquals("{\"order\": \"10\"42\", \"t\": \"alice\"}", send("Alice", PAY.formatted(BEFORE)).bodyToString());
        assertTrue(log.snapshot().stream().anyMatch(e -> e.level() == CorestraLog.Level.WARN && e.message().contains("no longer valid JSON") && e.details().contains("jsonEscape")), log.snapshot().toString());
    }

    // ── who ─────────────────────────────────────────────────────────────────

    @Test void thePersonIsTheOneTheSessionHandlerPicks() {
        assertTrue(stop("Bob", PAY.formatted(BEFORE)).contains("no Session profile matches"));
        assertEquals(List.of(), calls);
        send(null, "GET /{{order.id | urlEncode}} HTTP/1.1\r\nHost: app.test\r\n" + BEFORE + "\r\n");
        assertEquals(List.of("create_order{amount=5} as captured"), calls);
        session.setLivePaused(() -> true);
        send("Alice", "GET /{{order.id | urlEncode}} HTTP/1.1\r\nHost: app.test\r\n" + BEFORE + "\r\n");
        assertEquals("create_order{amount=5} as captured", calls.getLast());
        assertTrue(log.snapshot().stream().anyMatch(e -> e.details().contains("paused")), log.snapshot().toString());
    }

    @Test void theResendAfterALoginCarriesTheFilledValuesAndCallsNothingAgain() {
        answers.put("create_order", args -> done(Map.of("id", "1042")));
        HttpRequest sent = send("Alice", PAY.formatted(BEFORE + AFTER));
        HttpResponse shown = receive(sent, "HTTP/1.1 401 No\r\n\r\n");
        assertEquals(1, resent.size());
        assertEquals("{\"order\": \"1042\", \"t\": \"again\"}", resent.getFirst().bodyToString());
        assertEquals("token=again", resent.getFirst().headerValue("Cookie"));
        assertEquals("refund{order=1042, payment=p-2} as Alice", calls.getLast(), "the After call reads the answer that is shown");
        assertEquals(2, calls.size());
        assertEquals(200, shown.statusCode());
    }

    @Test void whenTheSessionHandlerStopsTheRequestNoAfterCallRuns() {
        handlers.before().handleHttpRequestToBeSent(live(ManualTestMessages.parse(ManualTestMessages.service("app.test", 443, true), PAY.formatted(BEFORE + AFTER)), ++lastId));
        HttpResponse shown = receive(null, "HTTP/1.1 503 x\r\nX-Corestra-Blocked: not ready\r\n\r\nno");
        assertEquals(1, calls.size());
        assertTrue(result(shown).getFirst().contains("\"undo\": \"not run: Corestra did not send the request\""), result(shown).toString());
    }

    @Test void aResponseWithoutCallsLosesOnlyAForgedResult() {
        tool = ToolType.PROXY;
        HttpRequest sent = send("Alice", "GET / HTTP/1.1\r\nHost: app.test\r\n\r\n");
        assertEquals(List.of(), result(receive(sent, "HTTP/1.1 200 OK\r\nX-Corestra-Result: {}\r\n\r\nok")));
    }

    // ── fixtures ────────────────────────────────────────────────────────────

    private static ProjectFunction function(String name, List<String> params, List<String> returns) {
        Map<String, ProjectFunction.Slot> in = new java.util.LinkedHashMap<>(), out = new java.util.LinkedHashMap<>();
        params.forEach(param -> in.put(param, ProjectFunction.Slot.variable(param)));
        returns.forEach(result -> out.put(result, ProjectFunction.Slot.variable(result)));
        return new ProjectFunction(name, name, "flow", in, out);
    }

    private static Tried done(Map<String, String> outputs) { return new Tried(outputs, List.of(answer("1 Send", 200, "accepted")), ""); }

    private static ScenarioResult.Sent answer(String step, int status, String answer) {
        return new ScenarioResult.Sent(step, "me", status, "", "", "", false, "", answer, 0, 5, "Alice", "");
    }

    private static List<String> result(HttpResponse response) {
        return response.headers().stream().filter(header -> header.name().equalsIgnoreCase("X-Corestra-Result")).map(header -> header.value()).toList();
    }

    /** What leaves Burp, or null and {@link #stopped}. */
    private HttpRequest send(String user, String raw) {
        stopped = null;
        HttpRequest request = ManualTestMessages.parse(ManualTestMessages.service("app.test", 443, true),
                user == null ? raw : raw.replaceFirst("\r\n", "\r\n" + SessionManager.ACTOR_HEADER + ": " + user + "\r\n"));
        int id = ++lastId;
        for (HttpHandler handler : List.of(handlers.before(), session, handlers.after())) {
            RequestToBeSentAction action = handler.handleHttpRequestToBeSent(live(request, id));
            if (action.action() != RequestAction.CONTINUE) return null;
            request = action.request();
        }
        return request;
    }

    private HttpRequestToBeSent live(HttpRequest request, int id) {
        ToolSource source = ManualTestMessages.proxy(ToolSource.class, (p, m, a) -> tool);
        return ManualTestMessages.proxy(HttpRequestToBeSent.class, (p, m, a) -> switch (m.getName()) {
            case "messageId" -> id;
            case "toolSource" -> source;
            default -> Proxy.getInvocationHandler(request).invoke(request, m, a);
        });
    }

    private String stop(String user, String raw) {
        HttpRequest sent = send(user, raw);
        assertNull(sent, () -> "sent: " + sent);
        assertEquals("503", String.valueOf(stopped.statusCode()));
        assertNotNull(stopped.headerValue("X-Corestra-Blocked"));
        return new String(stopped.body().getBytes(), StandardCharsets.UTF_8);
    }

    private HttpResponse receive(HttpRequest sent, String raw) {
        HttpResponse response = ManualTestMessages.response(raw);
        HttpRequest initiating = sent == null ? ManualTestMessages.parse(ManualTestMessages.service("app.test", 443, true), "") : sent;
        for (HttpHandler handler : List.of(handlers.before(), session, handlers.after())) {
            HttpResponse current = response;
            response = handler.handleHttpResponseReceived(ManualTestMessages.proxy(HttpResponseReceived.class, (p, m, a) -> switch (m.getName()) {
                case "messageId" -> lastId;
                case "initiatingRequest" -> initiating;
                case "annotations" -> null;
                case "toolSource" -> ManualTestMessages.proxy(ToolSource.class, (q, n, b) -> tool);
                default -> Proxy.getInvocationHandler(current).invoke(current, m, a);
            })).response();
        }
        return response;
    }
}
