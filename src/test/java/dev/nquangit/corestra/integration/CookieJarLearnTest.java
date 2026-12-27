package dev.nquangit.corestra.integration;

import burp.api.montoya.core.ToolSource;
import burp.api.montoya.core.ToolType;
import burp.api.montoya.http.handler.HttpRequestToBeSent;
import burp.api.montoya.http.handler.HttpResponseReceived;
import burp.api.montoya.http.handler.RequestAction;
import burp.api.montoya.http.handler.RequestToBeSentAction;
import burp.api.montoya.http.handler.ResponseReceivedAction;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import dev.nquangit.corestra.access.evaluate.BasicResultEvaluator;
import dev.nquangit.corestra.access.flow.AccessFlowTarget;
import dev.nquangit.corestra.access.flow.AccessTargetType;
import dev.nquangit.corestra.access.matrix.AccessTestCase;
import dev.nquangit.corestra.access.matrix.ExpectedResult;
import dev.nquangit.corestra.access.matrix.RunStatus;
import dev.nquangit.corestra.access.matrix.SetupConfig;
import dev.nquangit.corestra.access.matrix.TargetBinding;
import dev.nquangit.corestra.access.race.RaceAuthMode;
import dev.nquangit.corestra.access.race.RaceRunConfig;
import dev.nquangit.corestra.access.race.RaceRunner;
import dev.nquangit.corestra.access.race.RaceScenarioMode;
import dev.nquangit.corestra.access.repository.InMemoryAccessRepository;
import dev.nquangit.corestra.access.result.Verdict;
import dev.nquangit.corestra.access.runner.AccessRunResult;
import dev.nquangit.corestra.access.runner.AccessTargetRequestPreparer;
import dev.nquangit.corestra.access.runner.ManualAuthApplier;
import dev.nquangit.corestra.access.runner.SingleAccessTestRunner;
import dev.nquangit.corestra.access.runner.StoredRequestHttpRequestAdapter;
import dev.nquangit.corestra.access.security.RedactionService;
import dev.nquangit.corestra.access.teardown.TeardownAuthBinding;
import dev.nquangit.corestra.access.teardown.TeardownConfig;
import dev.nquangit.corestra.access.teardown.TeardownFlowRunner;
import dev.nquangit.corestra.access.teardown.TeardownMode;
import dev.nquangit.corestra.access.template.AccessRequestTemplate;
import dev.nquangit.corestra.access.template.AccessRequestTemplateRenderer;
import dev.nquangit.corestra.access.template.AccessScopedVariableStoreFactory;
import dev.nquangit.corestra.access.template.OperationMetadata;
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
import dev.nquangit.corestra.auth.AuthSuccessRule;
import dev.nquangit.corestra.auth.runtime.AuthFlowPurpose;
import dev.nquangit.corestra.auth.runtime.AuthFlowRunResult;
import dev.nquangit.corestra.auth.runtime.AuthFlowRunner;
import dev.nquangit.corestra.auth.runtime.AuthInjectionRuleRenderer;
import dev.nquangit.corestra.auth.runtime.AuthManager;
import dev.nquangit.corestra.auth.runtime.AuthRuleEvaluator;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.StepTriggerRule;
import dev.nquangit.corestra.flow.execution.FlowEngine;
import dev.nquangit.corestra.http.cookie.CookieJar;
import dev.nquangit.corestra.http.csrf.CsrfFields;
import dev.nquangit.corestra.http.extract.ExtractionService;
import dev.nquangit.corestra.http.inject.InjectionService;
import dev.nquangit.corestra.http.transform.JwtExpiry;
import dev.nquangit.corestra.integration.watch.WatchAccounts;
import dev.nquangit.corestra.manual.ManualRunOptions;
import dev.nquangit.corestra.manual.ManualSessionHttpClient;
import dev.nquangit.corestra.session.SessionInjectionFingerprint;
import dev.nquangit.corestra.session.SessionInjectionPlan;
import dev.nquangit.corestra.session.SessionManager;
import dev.nquangit.corestra.session.SessionProfile;
import dev.nquangit.corestra.session.SessionProfileRepository;
import dev.nquangit.corestra.shadow.ShadowConfig;
import dev.nquangit.corestra.shadow.ShadowEngine;
import dev.nquangit.corestra.shadow.ShadowPreparer;
import dev.nquangit.corestra.shadow.ShadowRequest;
import dev.nquangit.corestra.shadow.ShadowStore;
import dev.nquangit.corestra.variable.RenderMode;
import dev.nquangit.corestra.variable.TemplateRenderer;
import dev.nquangit.corestra.variable.VariableResolver;
import dev.nquangit.corestra.websocket.ActorSockets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import static dev.nquangit.corestra.integration.ManualTestMessages.response;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every place that sends a user's cookie jar keeps the cookies of the answer, against a target that wants the newest one each time. */
@ResourceLock("MontoyaObjectFactory")
class CookieJarLearnTest {
    /** Real time (Access Testing reads it too), and every reading later than the one before. */
    private static final Clock CLOCK = new Clock() {
        private final AtomicLong last = new AtomicLong();
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(last.updateAndGet(old -> Math.max(old + 1, System.currentTimeMillis()))); }
    };

    private final InMemoryAccessRepository access = new InMemoryAccessRepository();
    private final CorestraLog log = new CorestraLog();
    private final List<FlowDefinition> flows = new ArrayList<>();
    private final AtomicInteger logins = new AtomicInteger(), rolls = new AtomicInteger();
    /** Cookie header of every request to the target. */
    private final List<String> sent = Collections.synchronizedList(new ArrayList<>());
    private volatile Function<HttpRequest, String> server = this::rolling;
    /** What a login or keep-alive flow leaves in the jar. */
    private Function<AuthFlowPurpose, List<String>> issued = purpose -> List.of("sid=" + rolls.get() + "; Path=/");
    private MontoyaObjectFactory previous;
    private AuthManager auth;
    private SessionManager manager;
    private CorestraSessionHttpHandler handler;
    private SingleAccessTestRunner runner;
    private AccessTargetRequestPreparer racePreparer;
    private String bob;
    private int lastId;

    @BeforeEach
    void setUp() {
        previous = ObjectFactoryLocator.FACTORY;
        MontoyaObjectFactory messages = ManualTestMessages.factory();
        ObjectFactoryLocator.FACTORY = ManualTestMessages.proxy(MontoyaObjectFactory.class, (p, m, a) -> switch (m.getName()) {
            case "requestResult" -> ManualTestMessages.proxy(RequestToBeSentAction.class, (q, n, b) -> switch (n.getName()) {
                case "request" -> a.length == 4 ? a[1] : a[0];
                case "action" -> a.length == 4 ? a[0] : RequestAction.CONTINUE;
                default -> null;
            });
            case "responseResult" -> ManualTestMessages.proxy(ResponseReceivedAction.class, (q, n, b) -> n.getName().equals("response") ? a[0] : null);
            default -> Proxy.getInvocationHandler(messages).invoke(messages, m, a);
        });
        CorestraLog.install(log);
        flows.add(flow("login", step("form", request("GET", "/", "")), step("page", request("GET", "/login", "")),
                step("post", request("POST", "/login", "password={{credentials.password}}")), step("home", request("GET", "/home", ""))));
        provider(jarRule());
        auth = new AuthManager(access, new AuthFlowRunner() {
            @Override public AuthFlowRunResult runAuthFlow(String flowId, AuthProfile actor, AuthProvider provider, Map<String, String> env,
                                                           AuthFlowPurpose purpose, RenderMode mode) {
                if (purpose == AuthFlowPurpose.LOGIN) logins.incrementAndGet();
                if (issued == null) return AuthFlowRunResult.executed(true, "ok", 200, Map.of("sid", "1"), "HTTP/1.1 200 OK\r\n\r\n", List.of());
                String jar = CookieJar.EMPTY.received("app.test", "/login", issued.apply(purpose).stream().map(line -> "Set-Cookie: " + line).toList(),
                        System.currentTimeMillis()).text();
                return AuthFlowRunResult.executed(true, "ok", 200, Map.of(CookieJar.KEY, jar), "HTTP/1.1 200 OK\r\n\r\n", List.of());
            }
            @Override public Optional<FlowDefinition> flow(String flowId) {
                return flows.stream().filter(flow -> flow.id().equals(flowId)).findFirst();
            }
        }, new AuthRuleEvaluator(), CLOCK);
        ExtractionService extraction = new ExtractionService();
        InjectionService injection = new InjectionService();
        manager = new SessionManager(new SessionProfileRepository(), () -> flows, new FlowEngine(extraction, injection, request -> {
            throw new AssertionError("no standalone login");
        }), extraction, CLOCK, access, auth, new AuthInjectionRuleRenderer());
        access.saveAuthProfile(new AuthProfile("bob", "Bob", "USER", "provider", Map.of("password", "bob-pw"), AuthState.empty(), true));
        access.saveAuthProfile(AuthProfile.anonymous("anonymous", "Anonymous - App", "provider"));
        bob = manager.createLinkedProfile("bob", "Bob", true).orElseThrow().id();
        handler = new CorestraSessionHttpHandler(manager, injection);
        handler.setRetrySender(this::target);

        TemplateRenderer templates = new TemplateRenderer(new VariableResolver(key -> Optional.empty()));
        AtomicInteger ids = new AtomicInteger();
        runner = new SingleAccessTestRunner(new AccessRequestTemplateRenderer(templates), new AccessScopedVariableStoreFactory(), this::target,
                new BasicResultEvaluator(), new RedactionService(), new ManualAuthApplier(templates), new StoredRequestHttpRequestAdapter(),
                prefix -> prefix + "-" + ids.incrementAndGet(), auth, null, new TeardownFlowRunner(() -> flows, extraction, injection, this::target,
                new StoredRequestHttpRequestAdapter(), new RedactionService(), CLOCK, auth));
        runner.useCsrf(manager.csrf());
        racePreparer = new AccessTargetRequestPreparer(new AccessRequestTemplateRenderer(templates), new AccessScopedVariableStoreFactory(),
                new ManualAuthApplier(templates), new StoredRequestHttpRequestAdapter());
        racePreparer.useCsrf(manager.csrf());
    }

    @AfterEach
    void restore() {
        ObjectFactoryLocator.FACTORY = previous;
        CorestraLog.install(null);
        JwtExpiry.reset();
    }

    // ── every surface learns ────────────────────────────────────────────────

    @Test
    void accessRowsFlowStepsAndTeardownGoOnWithARollingCookie() {
        assertEquals(Verdict.OK, run("bob", ExpectedResult.ALLOW, "/a").verdict());
        assertEquals(Verdict.OK, run("bob", ExpectedResult.ALLOW, "/b").verdict());

        flows.add(flow("undo", step("undo", request("POST", "/undo", ""))));
        FlowDefinition shop = flow("shop", step("one", request("GET", "/one", "")), step("target", request("GET", "/two", "")));
        access.saveFlowTarget(new AccessFlowTarget("ft", "Shop", shop, shop.id(), shop.name(), "", "target", true, List.of()));
        assertEquals(Verdict.OK, run(row("bob", AccessTargetType.FLOW_TARGET, "ft", ExpectedResult.ALLOW,
                new TeardownConfig(TeardownMode.RUN_FLOW, "undo", TeardownAuthBinding.TARGET_ACTOR, "", true, true, true))).verdict());

        assertEquals(List.of("sid=0", "sid=1", "sid=2", "sid=3", "sid=4"), sent);
        assertEquals(1, logins.get());
        assertEquals("sid=5", jar());
    }

    @Test
    void aRowSentWithoutIdentityTeachesNobody() {
        login();
        server = request -> ok("sid=stranger; Path=/");
        run("anonymous", ExpectedResult.DENY, "/a");
        assertEquals(1, sent.size());
        assertEquals("sid=0", jar());
    }

    @Test
    void theAnswersOfABurstAddUp() {
        login();
        AtomicInteger number = new AtomicInteger();
        server = request -> ok("c" + number.incrementAndGet() + "=x; Path=/");
        template("/a");
        access.saveTestCase(row("bob", AccessTargetType.REQUEST_TEMPLATE, "t", ExpectedResult.ALLOW, TeardownConfig.none()));
        ExecutorService workers = Executors.newFixedThreadPool(6);
        AtomicInteger ids = new AtomicInteger();
        try {
            new RaceRunner(access, racePreparer, new StoredRequestHttpRequestAdapter(), this::target, new BasicResultEvaluator(),
                    new RedactionService(), prefix -> prefix + "-" + ids.incrementAndGet(), (SingleAccessTestRunner) null, null, null, CLOCK, workers)
                    .run(new RaceRunConfig("case", 6, 1, true, 0L, 0L, 10_000L, RaceScenarioMode.REUSE_SINGLE_SCENARIO,
                            RaceAuthMode.ENSURE_AUTH_BEFORE_GATE, false, false, false, false), Map.of(), Map.of(), RenderMode.STRICT);
        } finally {
            workers.shutdownNow();
        }
        assertEquals(6, sent.size());
        assertEquals(Set.of("sid", "c1", "c2", "c3", "c4", "c5", "c6"), CookieJar.parse(text()).names());
    }

    @Test
    void shadowReplaysAndWebSocketUpgradesLearnAndALostSessionIsNamed() throws InterruptedException {
        ShadowPreparer preparer = shadowPreparer();
        ShadowConfig config = new ShadowConfig(true, List.of("bob"), null, null, null, null, null, null, List.of(), 0, 10, 1, 0);
        ShadowStore store = new ShadowStore();
        try (ShadowEngine engine = new ShadowEngine(() -> config, preparer, request -> {
            HttpRequest message = httpRequest(new String(request.raw(), StandardCharsets.ISO_8859_1));
            sent.add(message.headerValue("Cookie"));
            return server.apply(message).getBytes(StandardCharsets.ISO_8859_1);
        }, store, id -> id, CLOCK, ms -> { })) {
            assertEquals(null, replay(engine, store).csrf());
            assertEquals(null, replay(engine, store).csrf());
            assertEquals(List.of("sid=0", "sid=1"), sent);
            server = request -> redirect("/login", "sid=stranger; Path=/");
            assertEquals("answered with a redirect to the login page /login: this user's session may be over, which says nothing about access control",
                    replay(engine, store).csrf());
            assertEquals("sid=2", jar(), "the cookies of a refused request are not Bob's");
        }
        ActorSockets sockets = new ActorSockets(preparer, (upgrade, listener) -> {
            listener.answered("HTTP/1.1 101 Switching\r\nSet-Cookie: sid=socket; Path=/\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            throw new IllegalStateException("closed");
        }, (actor, text, note) -> text, id -> id, CLOCK);
        sockets.connect(shadowRequest(), List.of("bob"));
        assertEquals("sid=socket", jar());
    }

    @Test
    void flowiseManualAndWatchLearn() {
        login();
        SessionAwareHttpClient flowise = new SessionAwareHttpClient(this::target, () -> manager, new InjectionService());
        for (int i = 0; i < 2; i++) flowise.send(httpRequest("GET /a HTTP/1.1\r\nHost: app.test\r\nX-Corestra-User: Bob\r\n\r\n"));
        assertEquals(List.of("sid=0", "sid=1"), sent);

        WatchAccounts watch = new WatchAccounts(manager, new InjectionService(), id -> id);
        for (int i = 0; i < 2; i++) {
            var probe = watch.applied("bob", httpRequest("GET /a HTTP/1.1\r\nHost: app.test\r\n\r\n"));
            probe.received().accept(target(probe.request()));
        }
        assertEquals(List.of("sid=2", "sid=3"), sent.subList(2, 4));

        ManualSessionHttpClient manual = new ManualSessionHttpClient(this::target, manager,
                new dev.nquangit.corestra.session.SessionSelectionService(manager, dev.nquangit.corestra.session.SessionSelectionConfig::disabled,
                        (context, choices, timeout) -> Optional.empty()), new InjectionService());
        var transport = new dev.nquangit.corestra.manual.ManualTestRunner(new FlowEngine(new ExtractionService(), new InjectionService(), manual,
                id -> Optional.empty(), ms -> { }), manual);
        var outcome = transport.run(flow("m", step("1", request("GET", "/a", "")), step("2", request("GET", "/b", ""))), 0, 1, false, Map.of(),
                dev.nquangit.corestra.manual.ManualTestRunner.State.empty(), new ManualRunOptions(ManualRunOptions.Mode.FIXED, bob, "REPEATER", List.of()),
                new java.util.concurrent.atomic.AtomicBoolean());
        assertTrue(outcome.result().success(), outcome.result().failureMessage());
        assertEquals(List.of("sid=4", "sid=5"), sent.subList(4, 6));
        assertEquals(1, logins.get());
    }

    @Test
    void aStepToAHostTheSessionHasNoCookieForSaysSoOnItsRow() {
        login();
        FlowStep elsewhere = step("1", new StoredRequestTemplate("GET", "https", "cdn.test", 443, "/a", List.of("X-Corestra-User: Bob", "Cookie: sid=alice"), ""));
        SessionAwareHttpClient flowise = new SessionAwareHttpClient(this::target, () -> manager, new InjectionService());
        var record = new FlowEngine(new ExtractionService(), new InjectionService(), flowise, id -> Optional.empty(), ms -> { })
                .execute(flow("f", elsewhere), dev.nquangit.corestra.flow.execution.ExecutionContext.start("r", "f", Map.of(), 0)).stepRecords().getFirst();
        assertTrue(record.skippedRules().toString().contains("no stored cookie belongs to cdn.test"), record.skippedRules().toString());

        ManualSessionHttpClient manual = new ManualSessionHttpClient(this::target, manager,
                new dev.nquangit.corestra.session.SessionSelectionService(manager, dev.nquangit.corestra.session.SessionSelectionConfig::disabled,
                        (context, choices, timeout) -> Optional.empty()), new InjectionService());
        var outcome = new dev.nquangit.corestra.manual.ManualTestRunner(new FlowEngine(new ExtractionService(), new InjectionService(), manual,
                id -> Optional.empty(), ms -> { }), manual).run(flow("m", elsewhere), 0, 0, false, Map.of(),
                dev.nquangit.corestra.manual.ManualTestRunner.State.empty(), new ManualRunOptions(ManualRunOptions.Mode.FIXED, bob, "REPEATER", List.of()),
                new java.util.concurrent.atomic.AtomicBoolean());
        assertEquals(1, outcome.result().stepRecords().getFirst().skippedRules().size(), "once: " + outcome.result().stepRecords().getFirst().skippedRules());
        assertEquals(List.of("null", "null"), sent, "and nobody's cookie went there");
    }

    @Test
    void aTestWithAnotherHostHeaderKeepsTheSession() {
        login();
        HttpRequest request = ManualTestMessages.parse(ManualTestMessages.service("app.test", 443, true),
                "GET /reset HTTP/1.1\r\nHost: evil.test\r\nX-Corestra-User: Bob\r\nCookie: sid=alice; sid=a2\r\n\r\n");
        assertEquals("sid=0", handler.handleHttpRequestToBeSent(toBeSent(++lastId, request)).request().headerValue("Cookie"));
    }

    @Test
    void anAutoTriggeredFlowGoesOnWithTheCookiesOfItsOwnSteps() {
        FlowStep live = step("live", request("GET", "/live", "")).withTriggerRule(new StepTriggerRule(true, List.of("REPEATER"),
                List.of(new StepTriggerRule.MatchCriterion(StepTriggerRule.MatchCriterion.MatchType.PATH, "", "^/live$")),
                StepTriggerRule.ExecutionScope.FULL_FLOW, "", true, List.of()));
        flows.add(flow("triggered", step("one", request("GET", "/one", "")), step("two", request("GET", "/two", "")), live));
        InjectionService injection = new InjectionService();
        ExtractionService extraction = new ExtractionService();
        handler = new CorestraSessionHttpHandler(manager, injection, new dev.nquangit.corestra.session.SessionSelectionService(manager,
                dev.nquangit.corestra.session.SessionSelectionConfig::disabled, (context, choices, timeout) -> Optional.empty()), message -> { }, traffic -> true);
        SessionFlowBindingService bindings = new SessionFlowBindingService(manager, injection, handler::takeSessionForRequest);
        FlowEngine engine = new FlowEngine(extraction, injection, new SessionAwareHttpClient(this::target, () -> manager, injection, () -> bindings),
                id -> Optional.empty(), ms -> { });
        try (AutoTriggerHttpHandler trigger = new AutoTriggerHttpHandler(() -> flows, engine, extraction, injection, bindings)) {
            trigger.setSessionHandler(handler);
            HttpRequest request = live("GET /live HTTP/1.1\r\nHost: app.test\r\n\r\n");
            RequestToBeSentAction action = trigger.handleHttpRequestToBeSent(toBeSent(lastId, request));
            assertEquals(RequestAction.CONTINUE, action.action(), log.snapshot().toString() + sent);
            assertEquals(List.of("sid=0", "sid=1"), sent, messages(CorestraLog.Level.WARN).toString());
            assertEquals("sid=2", action.request().headerValue("Cookie"));
        }
    }

    @Test
    void anAnswerToARequestOfAnOlderLoginChangesNothing() {
        login();
        long login = auth.cookieLogin("bob", access.authProfile("bob").orElseThrow().state().lastUpdatedAtEpochMillis());
        rolls.set(50);
        login();
        assertFalse(auth.receivedCookies("bob", login, "GET", "app.test", "/a", 200, List.of("Set-Cookie: sid=late; Path=/"), () -> "").changed());
        assertEquals("sid=50", jar());
    }

    @Test
    void theAnswerToALoginRequestIsTheSessionOfWhoeverItLogsIn() {
        login();
        for (int i = 0; i < 2; i++) receive(live("POST /login?try=" + i + " HTTP/1.1\r\nHost: app.test\r\nContent-Length: 10\r\n\r\nuser=alice"), redirect("/home", "sid=ALICE; Path=/"));
        assertEquals("sid=0", jar());
        assertEquals(1, messages(CorestraLog.Level.WARN).size(), messages(CorestraLog.Level.WARN).toString());
        assertTrue(messages(CorestraLog.Level.WARN).getFirst().startsWith("The answer to the login request POST /login brought another session"));

        server = request -> request.path().equals("/login") ? redirect("/home", "sid=ALICE; Path=/") : ok();
        access.saveTemplate(new AccessRequestTemplate("t", "T", request("POST", "/login", "user=alice"), Set.of(), OperationMetadata.unknown(), "", "", "", true));
        run(row("bob", AccessTargetType.REQUEST_TEMPLATE, "t", ExpectedResult.DENY, TeardownConfig.none()));
        assertEquals("sid=0", jar());
    }

    @Test
    void aLoginInATriggeredFlowOrOnATemplatedHostIsKnownToo() {
        login();
        FlowDefinition whole = flows.removeFirst();
        flows.add(new FlowDefinition("child", "child", "", true, whole.steps().stream().map(step -> step.withRequestTemplate(new StoredRequestTemplate(
                step.requestTemplate().method(), "https", "{{env.host}}", 443, step.requestTemplate().pathAndQuery(), List.of(), step.requestTemplate().body()))).toList(), null, null, null));
        flows.add(flow("login", step("start", request("GET", "/start", "")).withConditionActionRules(List.of(new dev.nquangit.corestra.flow.control.StepConditionActionRule(
                "r", "r", true, dev.nquangit.corestra.flow.control.ConditionMatchPolicy.ALL, List.of(), List.of(new dev.nquangit.corestra.flow.control.StepAction(
                "a", "a", true, dev.nquangit.corestra.flow.control.StepActionType.TRIGGER_FLOW, java.util.Map.of("flowId", "child"))))))));
        receive(live("POST /login HTTP/1.1\r\nHost: app.test\r\nContent-Length: 10\r\n\r\nuser=alice"), redirect("/home", "sid=ALICE; Path=/"));
        assertEquals("sid=0", jar());
        assertEquals("/login", auth.loginRedirect("bob", "app.test", "/orders", 302, "HTTP/1.1 302 Found\r\nLocation: /login\r\n\r\n").orElse(""));
    }

    /** {@code request} is sent as Bob and answered with Alice's session: whether Bob's jar keeps his own. */
    private boolean keepsBob(String request, String host) {
        login();
        String before = text();
        String[] line = request.split(" ");
        auth.receivedCookies("bob", auth.storedSessions("bob"), line[0], host, line[1], 302, List.of("Location: /home", "Set-Cookie: sid=ALICE; Path=/"), () -> redirect("/home"));
        return before.equals(text());
    }

    private static FlowStep at(String id, String method, String host, String path, String body, String... headers) {
        return step(id, new StoredRequestTemplate(method, "https", host, 443, path, List.of(headers), body));
    }

    private void loginFlow(FlowStep... steps) {
        flows.clear();
        flows.add(flow("login", steps));
    }

    private static FlowStep answered(FlowStep step, String raw) {
        return step.withLastResponseRaw(Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.ISO_8859_1)));
    }

    private boolean toLogin(String host, String target, String location) {
        return auth.loginRedirect("bob", host, target, 302, redirect(location)).isPresent();
    }

    @Test
    void everyStepThatLogsSomebodyInIsALoginRequest() {
        loginFlow(at("start", "GET", "app.test", "/sso", ""), at("post", "POST", "idp.test", "/auth", "password={{credentials.password}}"),
                at("otp", "POST", "idp.test", "/otp", "code=1"), at("cb", "GET", "app.test", "/cb?code=old", ""),
                answered(at("stats", "POST", "app.test", "/stats", ""), ok()), at("home", "GET", "app.test", "/home", ""));
        assertTrue(keepsBob("GET /cb?code=ALICES HTTP/1.1", "app.test"));
        assertTrue(keepsBob("POST /otp HTTP/1.1", "idp.test"));
        assertTrue(keepsBob("GET /other?code=0.AXoA9xYw7&state=2 HTTP/1.1", "app.test"), "what a single sign-on hands back, wherever");
        assertTrue(keepsBob("GET /cas?ticket=ST-1 HTTP/1.1", "app.test"));
        assertFalse(keepsBob("GET /cb HTTP/1.1", "app.test"));
        assertFalse(keepsBob("GET /home HTTP/1.1", "app.test"));
        assertFalse(keepsBob("GET /orders?code=VN HTTP/1.1", "app.test"));
        assertFalse(keepsBob("POST /stats HTTP/1.1", "app.test"), "its captured answer set no cookie");
    }

    @Test
    void theLoginIsKnownOnEveryNameOfItsHost() {
        loginFlow(at("post", "POST", "10.0.0.5", "/login", "password={{credentials.password}}", "Host: app.test"));
        assertTrue(keepsBob("POST /login HTTP/1.1", "app.test") && keepsBob("POST /login HTTP/1.1", "10.0.0.5:8443"));
        assertTrue(toLogin("app.test", "/me", "/login"));
        assertFalse(toLogin("other.test", "/me", "/login"));

        loginFlow(at("post", "POST", "app.test", "/login", "password={{credentials.password}}").withTargetRule(new dev.nquangit.corestra.flow.TargetRule(
                "t", "staging", true, "app.test", "https://staging.test", false, dev.nquangit.corestra.flow.TargetRule.HostMode.FOLLOW_CONNECT, "", null, "")));
        assertTrue(keepsBob("POST /login HTTP/1.1", "staging.test") && keepsBob("POST /login HTTP/1.1", "app.test"));
        assertTrue(toLogin("staging.test", "/me", "/login"));
    }

    @Test
    void thePagesOfTheAppAreNoLoginPages() {
        FlowStep post = at("post", "POST", "app.test", "/session", "password={{credentials.password}}");
        loginFlow(answered(at("account", "GET", "app.test", "/account", ""), redirect("/welcome")),
                answered(at("shop", "GET", "app.test", "/shop", ""), ok() + "hello"),
                answered(at("welcome", "GET", "app.test", "/welcome", ""), ok() + "<input type=password>"), post,
                at("again", "GET", "app.test", "/account", ""));
        assertFalse(toLogin("app.test", "/save", "/account"), "a healthy save goes there");
        assertFalse(toLogin("app.test", "/save", "/shop"));
        assertTrue(toLogin("app.test", "/save", "/welcome"), "it asks for the password");
        assertTrue(toLogin("app.test", "/save", "/session"));

        login();
        logins.set(0);
        for (int i = 0; i < 5; i++) receive(live("POST /save HTTP/1.1\r\nHost: app.test\r\nContent-Length: 0\r\n\r\n"), redirect("/account"));
        assertEquals(0, logins.get());
    }

    @Test
    void onePathForEveryPageIsToldApartByItsPageName() {
        loginFlow(at("form", "GET", "app.test", "/index.php?route=account/login", ""),
                at("post", "POST", "app.test", "/index.php?route=account/login&lang=en", "password={{credentials.password}}"));
        assertTrue(toLogin("app.test", "/index.php?route=orders", "/index.php?route=account/login"));
        assertTrue(toLogin("app.test", "/index.php?route=orders", "?route=account/login&back=1"));
        assertFalse(toLogin("app.test", "/index.php?route=orders", "/index.php?route=account/home"));
        assertFalse(toLogin("app.test", "/index.php?route=account/login", "/index.php?route=account/login"), "it asked for it");
        assertTrue(keepsBob("POST /index.php?route=account/login HTTP/1.1", "app.test"));
        assertFalse(keepsBob("POST /index.php?route=orders HTTP/1.1", "app.test"));
    }

    @Test
    void aPlaceholderInTheLoginPathStandsForOnePart() {
        loginFlow(at("post", "POST", "app.test", "/t/{{credentials.tenant}}/login", "password={{credentials.password}}"));
        assertTrue(keepsBob("POST /t/acme/login HTTP/1.1", "app.test"));
        assertTrue(toLogin("app.test", "/t/acme/me", "/t/acme/login"));
        assertFalse(toLogin("app.test", "/t/acme/me", "/t/a/b/login"));
    }

    @Test
    void aHostHeaderOfAnotherKnownHostNeitherSendsNorTeachesItsCookies() {
        login();
        auth.updateState("bob", old -> new AuthState(Map.of(CookieJar.KEY, "sid=app; Domain=app.test; HostOnly; Path=/\nidp=SECRET; Domain=idp.test; HostOnly; Path=/"),
                Map.of(), Map.of(), old.expiresAtEpochMillis(), old.lastUpdatedAtEpochMillis()));
        HttpRequest sentLive = handler.handleHttpRequestToBeSent(toBeSent(++lastId, ManualTestMessages.parse(ManualTestMessages.service("app.test", 443, true),
                "GET /p HTTP/1.1\r\nHost: idp.test\r\nX-Corestra-User: Bob\r\n\r\n"))).request();
        assertEquals("sid=app", sentLive.headerValue("Cookie"));
        receive(sentLive, ok("sid=rolled; Path=/"));
        assertEquals("sid=rolled", jar());
        assertTrue(text().contains("idp=SECRET; "), text());

        server = request -> ok();
        access.saveTemplate(new AccessRequestTemplate("t", "T", new StoredRequestTemplate("GET", "https", "app.test", 443, "/p", List.of("Host: idp.test"), ""),
                Set.of(), OperationMetadata.unknown(), "", "", "", true));
        run(row("bob", AccessTargetType.REQUEST_TEMPLATE, "t", ExpectedResult.ALLOW, TeardownConfig.none()));
        assertEquals("sid=rolled", sent.getLast());
    }

    @Test
    void aDenyRowSentWithoutASessionNeedsReview() {
        login();
        server = request -> answer("403 Forbidden");
        assertEquals(Verdict.OK, run("bob", ExpectedResult.DENY, "/p").verdict());
        access.saveTemplate(new AccessRequestTemplate("t", "T", new StoredRequestTemplate("GET", "https", "api.other", 443, "/p", List.of("Host: api.other"), ""),
                Set.of(), OperationMetadata.unknown(), "", "", "", true));
        var row = run(row("bob", AccessTargetType.REQUEST_TEMPLATE, "t", ExpectedResult.DENY, TeardownConfig.none()));
        assertEquals(Verdict.REVIEW, row.verdict());
        assertTrue(row.reason().startsWith("Sent without a session: no stored cookie of Bob belongs to this host"), row.reason());
    }

    @Test
    void theCsrfCookieGoesWithTheTokenOfItsPage() {
        issued = purpose -> List.of("sid=1; Path=/");
        access.saveAuthProvider(access.authProvider("provider").orElseThrow().withCsrf(new CsrfFields(true, CsrfFields.COMMON)));
        receive(live("GET /p1 HTTP/1.1\r\nHost: app.test\r\n\r\n"), page("csrf_token=A; Path=/", "/one", "A"));
        receive(live("GET /p2 HTTP/1.1\r\nHost: app.test\r\n\r\n"), page("csrf_token=B; Path=/", "/two", "B"));
        HttpRequest one = live("POST /one HTTP/1.1\r\nHost: app.test\r\nCookie: csrf_token=old\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: 14\r\n\r\ncsrf_token=old");
        assertEquals("csrf_token=A", one.bodyToString());
        assertTrue(one.headerValue("Cookie").contains("csrf_token=A") && one.headerValue("Cookie").contains("sid=1"), one.headerValue("Cookie"));
        HttpRequest without = live("POST /one HTTP/1.1\r\nHost: app.test\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: 14\r\n\r\ncsrf_token=old");
        assertTrue(without.headerValue("Cookie").contains("csrf_token=A"), without.headerValue("Cookie"));
    }

    private static String page(String cookie, String action, String token) {
        return "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nSet-Cookie: " + cookie + "\r\n\r\n<form action=\"" + action
                + "\" method=post><input type=hidden name=csrf_token value=" + token + "></form>";
    }

    @Test
    void onlyTheFirstReadThatChangesTheSessionIsNamedInTheRow() {
        login();
        server = request -> ok("sid=" + rolls.incrementAndGet() + "; Path=/");
        String note = "this answer changed the user's session cookies: the next requests go out with them";
        assertTrue(run("bob", ExpectedResult.ALLOW, "/switch").warnings().contains(note));
        assertFalse(run("bob", ExpectedResult.ALLOW, "/a").warnings().contains(note));
        login();
        assertTrue(run("bob", ExpectedResult.ALLOW, "/switch").warnings().contains(note));
    }

    @Test
    void someonesOwnVariableOfThatNameIsNoJar() {
        Map<String, String> own = Map.of(CookieJar.KEY, "sid=abc; Path=/; HttpOnly");
        assertEquals(own, AuthState.withoutCookieJar(own));
        login();
        assertEquals(Map.of(), AuthState.withoutCookieJar(access.authProfile("bob").orElseThrow().state().variables()));
    }

    @Test
    void aCookieStoredByHandThatHidesTheLoginsIsSaid() {
        access.saveAuthProfile(new AuthProfile("bob", "Bob", "USER", "provider", Map.of(), new AuthState(Map.of(), Map.of(), Map.of("sid", "old"), 0L, 0L), true));
        login();
        assertTrue(messages(CorestraLog.Level.WARN).stream().anyMatch(line -> line.startsWith("The login brought a new sid cookie, but the value stored by hand")),
                messages(CorestraLog.Level.WARN).toString());
    }

    @Test
    void anActionThatChangesTheSessionIsSaidInTheRowTheLogAndWhyThisSession() {
        SessionDecisions decisions = new SessionDecisions();
        handler.setDecisions(decisions);
        for (int i = 1; i < 4; i++) receive(live("GET /p" + i + " HTTP/1.1\r\nHost: app.test\r\n\r\n"), ok("sid=" + i + "; Path=/"));
        assertEquals(1, log.snapshot().stream().filter(entry -> entry.message().equals("Session cookies of 'Bob' changed")).count(), "one line, repeated");
        assertEquals(null, decisions.snapshot().getFirst().relogin());

        receive(live("POST /password HTTP/1.1\r\nHost: app.test\r\nContent-Length: 0\r\n\r\n"), ok("sid=new; Path=/"));
        assertEquals("sid=new", jar());
        assertTrue(messages(CorestraLog.Level.INFO).stream().anyMatch(line -> line.startsWith("Session cookies of 'Bob' changed by the answer to POST /password")));
        assertTrue(decisions.snapshot().stream().anyMatch(entry -> String.valueOf(entry.relogin()).startsWith("this answer changed the user's session cookies")));

        server = request -> ok("sid=row; Path=/");
        access.saveTemplate(new AccessRequestTemplate("t", "T", request("POST", "/password", ""), Set.of(), OperationMetadata.unknown(), "", "", "", true));
        var row = run(row("bob", AccessTargetType.REQUEST_TEMPLATE, "t", ExpectedResult.ALLOW, TeardownConfig.none()));
        assertTrue(row.warnings().contains("this answer changed the user's session cookies: the next requests go out with them"), row.warnings().toString());
        server = request -> ok("sid=; Path=/; Max-Age=0");
        assertTrue(run("bob", ExpectedResult.ALLOW, "/logout").warnings().contains("this answer ended the user's session: the next requests need another login"));
    }

    @Test
    void aHostHeaderChangedForATestTeachesTheHostItWasSentTo() {
        login();
        manager.receivedCookies(bob, plan().authenticationGeneration(), manager.csrf().epoch(bob),
                httpRequest("GET / HTTP/1.1\r\nHost: evil.test\r\n\r\n"), response(ok("sid=next; Path=/")));
        assertEquals("sid=next", jar());
        assertFalse(text().contains("evil.test"), text());
    }

    @Test
    void anAnswerNeverWaitsForALoginAndItsCookiesAreDropped() throws Exception {
        login();
        CorestraLog.install(log);
        SessionInjectionPlan plan = plan();
        long epoch = manager.csrf().epoch(bob);
        var running = new java.util.concurrent.CountDownLatch(1);
        var go = new java.util.concurrent.CountDownLatch(1);
        issued = purpose -> {
            running.countDown();
            try { go.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            return List.of("sid=9; Path=/");
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var login = pool.submit(this::login);
            running.await();
            pool.submit(() -> manager.receivedCookies(bob, plan.authenticationGeneration(), epoch, httpRequest("GET /p HTTP/1.1\r\nHost: app.test\r\n\r\n"),
                    response(ok("sid=late; Path=/")))).get(1, java.util.concurrent.TimeUnit.SECONDS);
            go.countDown();
            login.get(5, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            go.countDown();
            pool.shutdownNow();
        }
        assertEquals("sid=9", jar());
    }

    @Test
    void aCookieThatRollsDuringAKeepAliveIsKeptWithoutHoldingBurp() throws Exception {
        AuthProvider plain = access.authProvider("provider").orElseThrow();
        access.saveAuthProvider(new AuthProvider(plain.id(), plain.name(), "", true, "login", "", "", plain.injectionRules(), List.of(), plain.failureRules(),
                plain.fallbackPolicy(), plain.targetRetryPolicy(), 3_600L, new AuthKeepAliveConfig("login", List.of(), List.of())));
        login();
        SessionInjectionPlan plan = plan();
        long epoch = manager.csrf().epoch(bob);
        var running = new java.util.concurrent.CountDownLatch(1);
        var go = new java.util.concurrent.CountDownLatch(1);
        issued = purpose -> {
            running.countDown();
            try { go.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            return List.of("sid=0; Path=/");
        };
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            var alive = pool.submit(() -> auth.run("bob", AuthFlowPurpose.KEEP_ALIVE));
            running.await();
            long started = System.nanoTime();
            manager.receivedCookies(bob, plan.authenticationGeneration(), epoch, httpRequest("GET /p HTTP/1.1\r\nHost: app.test\r\n\r\n"), response(ok("sid=rolled; Path=/")));
            assertTrue(System.nanoTime() - started < 1_000_000_000L);
            go.countDown();
            alive.get(5, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            go.countDown();
            pool.shutdownNow();
        }
        for (long until = System.currentTimeMillis() + 5_000; !jar().equals("sid=rolled") && System.currentTimeMillis() < until; ) Thread.sleep(5);
        assertEquals("sid=rolled", jar());
    }

    @Test
    void aRolledCookieDoesNotEndTheBackoffOfAFailingKeepAlive() {
        AuthProvider plain = access.authProvider("provider").orElseThrow();
        access.saveAuthProvider(new AuthProvider(plain.id(), plain.name(), "", true, "login", "", "", plain.injectionRules(), List.of(), plain.failureRules(),
                plain.fallbackPolicy(), plain.targetRetryPolicy(), 3_600L, new AuthKeepAliveConfig("login", List.of(new AuthSuccessRule("s", "500", true, AuthRuleType.STATUS_CODE, "500", "")), List.of())));
        login();
        auth.maintainAuth("bob", "", Map.of(), RenderMode.STRICT);
        assertTrue(auth.maintenanceRetryAtEpochMillis("bob") > 0L);
        receive(live("GET /p HTTP/1.1\r\nHost: app.test\r\n\r\n"), ok("sid=rolled; Path=/"));
        assertEquals("sid=rolled", jar());
        assertTrue(auth.maintenanceRetryAtEpochMillis("bob") > 0L);
        login();
        assertEquals(0L, auth.maintenanceRetryAtEpochMillis("bob"), "a new session starts anew");
    }

    @Test
    void aSessionThatEndsAfterEveryLoginBacksOff() {
        for (int i = 0; i < 30; i++) {
            RequestToBeSentAction action = act("GET /p HTTP/1.1\r\nHost: app.test\r\n\r\n");
            if (action.action() == RequestAction.CONTINUE) receive(action.request(), ok("sid=; Path=/; Max-Age=0"));
        }
        assertEquals(5, logins.get());
        assertTrue(messages(CorestraLog.Level.WARN).stream().anyMatch(line -> line.startsWith("5 logins within a minute: the session cookies end")),
                messages(CorestraLog.Level.WARN).toString());
    }

    @Test
    void theCookiesOfAnOldLoginDoNotComeBackWithTheRule() {
        login();
        provider(new AuthInjectionRule("c", "C", true, AuthInjectionLocation.COOKIE, "sid", "{{auth.sid}}", AuthInjectionMode.OVERRIDE));
        issued = null; // this login keeps no jar
        login();
        assertEquals(null, text());
        issued = purpose -> List.of("sid=5; Path=/");
        provider(jarRule());
        assertEquals("sid=5", live("GET /p HTTP/1.1\r\nHost: app.test\r\n\r\n").headerValue("Cookie"));
    }

    // ── a request that leaves without a session, a jar without cookies ──────

    @Test
    void aTakenSessionWithoutCookiesIsNotSent() {
        access.saveAuthProvider(new AuthProvider("provider", "App", "", true, "", "", "", List.of(jarRule()), List.of(), List.of(),
                AuthFallbackPolicy.LOGIN_ONLY, AuthRetryPolicy.LOGIN_AND_RETRY_ONCE, 0L, AuthKeepAliveConfig.disabled()));
        access.saveAuthProfile(new AuthProfile("bob", "Bob", "USER", "provider", Map.of(), new AuthState(Map.of(CookieJar.KEY, "sid=taken; Domain=app.test; Path=/"),
                Map.of(), Map.of(), 0L, CLOCK.millis()), true));
        server = request -> ok("sid=; Path=/; Max-Age=0");
        run("bob", ExpectedResult.DENY, "/open");
        var second = run("bob", ExpectedResult.DENY, "/open");
        assertEquals(List.of("sid=taken"), sent);
        assertEquals(Verdict.ERROR, second.verdict());
        assertTrue(second.reason().contains("'Bob' has no cookies, or all of them have ended") && second.reason().contains("Take session for"), second.reason());
        assertFalse(act("GET /open HTTP/1.1\r\nHost: app.test\r\n\r\n").action() == RequestAction.CONTINUE);
    }

    @Test
    void aHostTheSessionHasNoCookieForIsSaidOncePerHost() {
        for (int i = 0; i < 3; i++) assertEquals(null, live("GET /x HTTP/1.1\r\nHost: other.test\r\n\r\n").headerValue("Cookie"));
        live("GET /x HTTP/1.1\r\nHost: third.test\r\n\r\n");
        List<String> warnings = messages(CorestraLog.Level.WARN).stream().filter(line -> line.contains("no stored cookie belongs to")).toList();
        assertEquals(2, warnings.size(), warnings.toString());
        assertTrue(warnings.getLast().contains("other.test"), warnings.toString());
    }

    @Test
    void aRefusalOfAHostTheLoginGivesNoCookieForNeitherLogsInNorMarksTheSession() {
        HttpRequest own = live("GET /a HTTP/1.1\r\nHost: app.test\r\n\r\n");
        assertEquals("sid=0", own.headerValue("Cookie"));
        for (int i = 0; i < 3; i++) receive(live("GET /x HTTP/1.1\r\nHost: other.test\r\n\r\n"), answer("401 Unauthorized"));
        assertEquals(1, logins.get());
        receive(live("GET /a HTTP/1.1\r\nHost: app.test\r\n\r\n"), answer("401 Unauthorized"));
        assertEquals(2, logins.get(), "the session's own host still gets its login");
        assertTrue(messages(CorestraLog.Level.WARN).stream().anyMatch(line -> line.contains("No cookie of 'Bob' belongs to other.test")),
                messages(CorestraLog.Level.WARN).toString());
    }

    @Test
    void aJarRuleAddedWhileTheUserIsLoggedInLogsInOnTheNextUse() {
        provider(new AuthInjectionRule("h", "H", true, AuthInjectionLocation.HEADER, "X-Token", "{{auth.token}}", AuthInjectionMode.OVERRIDE));
        access.saveAuthProfile(new AuthProfile("bob", "Bob", "USER", "provider", Map.of("password", "bob-pw"),
                new AuthState(Map.of("token", "t"), Map.of(), Map.of(), CLOCK.millis() + 900_000, CLOCK.millis()), true));
        assertEquals("t", live("GET /a HTTP/1.1\r\nHost: app.test\r\n\r\n").headerValue("X-Token"));
        assertEquals(0, logins.get());
        provider(jarRule());
        assertEquals("sid=0", live("GET /a HTTP/1.1\r\nHost: app.test\r\n\r\n").headerValue("Cookie"));
        assertEquals(1, logins.get());
    }

    @Test
    void aLoginThatBringsNoCookieFailsAndIsNotRepeatedForEveryRequest() {
        issued = purpose -> List.of();
        for (int i = 0; i < 5; i++) assertFalse(act("GET /a HTTP/1.1\r\nHost: app.test\r\n\r\n").action() == RequestAction.CONTINUE, "stopped, not sent without a session");
        assertEquals(1, logins.get());
        assertTrue(auth.ensureAuth("bob", "", Map.of(), RenderMode.STRICT).reason().contains("brought no cookie"));
    }

    // ── a redirect to the login page ────────────────────────────────────────

    @Test
    void aRedirectToTheLoginPageLogsInAndResends() {
        HttpRequest request = live("GET /me HTTP/1.1\r\nHost: app.test\r\n\r\n");
        rolls.set(7);
        HttpResponse shown = receive(request, redirect("https://app.test/login?next=%2Fme", "sid=stranger; Path=/"));
        assertEquals(200, shown.statusCode());
        assertEquals(2, logins.get());
        assertEquals(List.of("sid=7"), sent);
        assertTrue(messages(CorestraLog.Level.INFO).stream().anyMatch(line -> line.contains("answered with a redirect to the login page /login")));
    }

    @Test
    void onlyARedirectToALoginPageCounts() {
        for (String location : List.of("/", "/home", "/login/help", "https://other.test/login")) {
            assertEquals(302, receive(live("GET /me HTTP/1.1\r\nHost: app.test\r\n\r\n"), redirect(location)).statusCode(), location);
        }
        assertEquals(302, receive(live("GET /login HTTP/1.1\r\nHost: app.test\r\n\r\n"), redirect("/login")).statusCode(), "it asked for the login page");
        assertEquals(1, logins.get());
        assertEquals(302, receive(live("GET /login;jsessionid=1 HTTP/1.1\r\nHost: app.test\r\n\r\n"), redirect("/login")).statusCode());
        assertEquals(1, logins.get());
        receive(live("GET /me HTTP/1.1\r\nHost: app.test\r\n\r\n"), answer("308 Permanent Redirect\r\nLocation: /login;jsessionid=9F"));
        assertEquals(2, logins.get());
    }

    @Test
    void anAppThatSendsForbiddenUsersToTheLoginPageCausesNoLoginStorm() {
        server = request -> request.path().equals("/admin") ? redirect("/login") : ok();
        for (int i = 0; i < 10; i++) {
            RequestToBeSentAction action = act("GET /admin HTTP/1.1\r\nHost: app.test\r\n\r\n");
            if (action.action() == RequestAction.CONTINUE) receive(action.request(), redirect("/login"));
        }
        assertEquals(2, logins.get(), "the first use, and one try");
        assertTrue(messages(CorestraLog.Level.WARN).stream().anyMatch(line -> line.contains("was still answered with a redirect to the login page /login")),
                messages(CorestraLog.Level.WARN).toString());
    }

    @Test
    void aRowRefusedWithARedirectIsADenyOnlyWhenWhoamiPassesRightAfterIt() {
        sessionsThatDie();
        var unclear = deny("/admin");
        assertEquals(Verdict.REVIEW, unclear.verdict());
        assertTrue(unclear.reason().contains("A Whoami request on Auth Provider 'App' settles it"), unclear.reason());
        for (int i = 0; i < 5; i++) deny("/admin");
        assertEquals(2, logins.get(), "one try, then the same answer needs no other login");

        whoami();
        var refused = deny("/admin");
        assertEquals(Verdict.OK, refused.verdict(), refused.reason());
        assertTrue(refused.warnings().stream().anyMatch(line -> line.contains("Whoami check right after it passed")), refused.warnings().toString());
        assertEquals(Verdict.SUSPICIOUS, deny("/open").verdict());
        assertEquals(2, logins.get());

        alive.clear(); // an idle limit, a login elsewhere, a restart
        var over = deny("/open");
        assertEquals(Verdict.REVIEW, over.verdict());
        assertTrue(over.reason().contains("Whoami check right after it failed: HTTP 302"), over.reason());
        assertEquals(Verdict.SUSPICIOUS, deny("/open").verdict(), "and the next row logs in");
        assertEquals(3, logins.get());

        var logout = deny("/logout");
        assertEquals(Verdict.REVIEW, logout.verdict(), "the row ended its own session");
    }

    @Test
    void aFlowRowIsJudgedAsATemplateRowWhicheverRunsFirst() {
        sessionsThatDie();
        FlowDefinition admin = flow("adm", step("target", request("GET", "/admin", "")));
        access.saveFlowTarget(new AccessFlowTarget("ft", "Adm", admin, admin.id(), admin.name(), "", "target", true, List.of()));
        AccessTestCase row = new AccessTestCase("case", "Row", AccessTargetType.FLOW_TARGET, "", "ft", "", "target", SetupConfig.none(),
                new TargetBinding("bob", "", "", ""), ExpectedResult.DENY, "e", List.of(), List.of(), TeardownConfig.none(), true, RunStatus.PENDING, 0L);
        assertEquals(Verdict.REVIEW, run(row).verdict());
        deny("/admin");
        assertEquals(Verdict.REVIEW, run(row).verdict());
        whoami();
        assertEquals(Verdict.OK, run(row).verdict());
    }

    @Test
    void aRaceWorkerSentToTheLoginPageNeedsReview() {
        sessionsThatDie();
        login();
        alive.clear();
        template("/open");
        access.saveTestCase(denyRow());
        ExecutorService workers = Executors.newFixedThreadPool(3);
        AtomicInteger ids = new AtomicInteger();
        try {
            var out = new RaceRunner(access, racePreparer, new StoredRequestHttpRequestAdapter(), this::target, new BasicResultEvaluator(),
                    new RedactionService(), prefix -> prefix + "-" + ids.incrementAndGet(), (SingleAccessTestRunner) null, null, null, CLOCK, workers)
                    .run(new RaceRunConfig("case", 3, 1, true, 0L, 0L, 10_000L, RaceScenarioMode.REUSE_SINGLE_SCENARIO,
                            RaceAuthMode.ENSURE_AUTH_BEFORE_GATE, false, false, false, false), Map.of(), Map.of(), RenderMode.STRICT);
            assertEquals(3, out.workerResults().size());
            for (var worker : out.workerResults()) {
                assertEquals(Verdict.REVIEW, worker.verdict());
                assertTrue(worker.reason().contains("redirect to the login page /login"), worker.reason());
            }
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void anAllowRowSentToTheLoginPageNeedsReview() {
        server = request -> request.path().equals("/admin") ? redirect("/login") : ok();
        var allow = run("bob", ExpectedResult.ALLOW, "/admin");
        assertEquals(Verdict.REVIEW, allow.verdict());
        assertTrue(allow.reason().contains("answered with a redirect to the login page /login"), allow.reason());
    }

    @Test
    void anAccessRowOfALostSessionLogsInAndGoesOn() {
        login();
        rolls.set(9);
        assertEquals(Verdict.OK, run("bob", ExpectedResult.ALLOW, "/a").verdict());
        assertEquals(List.of("sid=0", "sid=9"), sent);
    }

    // ── same session or another one ─────────────────────────────────────────

    @Test
    void aKeepAliveThatOnlyMovesTheExpiryAndACookieAnAnswerChangesAreTheSameSession() {
        AuthProvider plain = access.authProvider("provider").orElseThrow();
        access.saveAuthProvider(new AuthProvider(plain.id(), plain.name(), "", true, "login", "", "", plain.injectionRules(), List.of(),
                plain.failureRules(), plain.fallbackPolicy(), plain.targetRetryPolicy(), 3_600L, new AuthKeepAliveConfig("ping", List.of(new AuthSuccessRule("ok", "ok", true,
                AuthRuleType.STATUS_CODE, "200", "")), List.of())));
        int[] age = {600};
        issued = purpose -> List.of("sid=0; Path=/; Max-Age=" + age[0]);
        login();
        SessionInjectionPlan before = plan();
        long stored = auth.storedSessions("bob");
        age[0] = 900;
        assertFalse(auth.run("bob", AuthFlowPurpose.KEEP_ALIVE).failed());
        assertTrue(SessionInjectionFingerprint.sameSession(SessionInjectionFingerprint.of(before), SessionInjectionFingerprint.of(plan())));
        assertEquals(stored, auth.storedSessions("bob"));
        assertEquals(before.authenticationGeneration(), plan().authenticationGeneration());

        SessionInjectionPlan now = plan();
        HttpRequest request = live("GET /a HTTP/1.1\r\nHost: app.test\r\n\r\n");
        receive(request, ok("sid=rolled; Path=/"));
        assertEquals("sid=rolled", jar());
        assertTrue(SessionInjectionFingerprint.sameSession(SessionInjectionFingerprint.of(now), SessionInjectionFingerprint.of(plan())));

        request = live("GET /a HTTP/1.1\r\nHost: app.test\r\n\r\n");
        stored = auth.storedSessions("bob");
        issued = purpose -> List.of("sid=rolled; Path=/", "lastSeen=2; Path=/");
        assertFalse(auth.run("bob", AuthFlowPurpose.KEEP_ALIVE).failed());
        assertEquals(stored, auth.storedSessions("bob"), "a last visit is no other session");
        receive(request, ok("sid=late; Path=/"));
        assertTrue(jar().contains("sid=late"), jar());

        issued = purpose -> List.of("sid=other; Path=/");
        login();
        assertFalse(SessionInjectionFingerprint.sameSession(SessionInjectionFingerprint.of(now), SessionInjectionFingerprint.of(plan())));
    }

    // ── CSRF and JWT ────────────────────────────────────────────────────────

    @Test
    void theHeaderRepeatsTheCookieTheJarSends() {
        access.saveAuthProvider(access.authProvider("provider").orElseThrow().withCsrf(new CsrfFields(true, CsrfFields.COMMON)));
        issued = purpose -> List.of("sid=0; Path=/", "XSRF-TOKEN=bobs%3D; Path=/");
        HttpRequest request = live("POST /pay HTTP/1.1\r\nHost: app.test\r\nX-XSRF-TOKEN: alices\r\nCookie: XSRF-TOKEN=alices\r\nContent-Length: 0\r\n\r\n");
        assertEquals("bobs=", request.headerValue("X-XSRF-TOKEN"));
        assertTrue(request.headerValue("Cookie").contains("XSRF-TOKEN=bobs%3D"), request.headerValue("Cookie"));

        auth.receivedCookies("bob", auth.storedSessions("bob"), "GET", "app.test", "/", 200, List.of("Set-Cookie: XSRF-TOKEN=next; Path=/"), () -> "");
        request = live("POST /pay HTTP/1.1\r\nHost: app.test\r\nX-XSRF-TOKEN: alices\r\nContent-Length: 0\r\n\r\n");
        assertEquals("next", request.headerValue("X-XSRF-TOKEN"));
        assertTrue(request.headerValue("Cookie").contains("XSRF-TOKEN=next"), request.headerValue("Cookie"));
    }

    @Test
    void aJwtInASessionCookieEndsTheSessionWhenItEnds() {
        long exp = System.currentTimeMillis() / 1_000L + 600;
        issued = purpose -> List.of("sid=" + jwt(exp) + "; Path=/");
        JwtExpiry.setEnabled(true);
        login();
        long until = access.authProfile("bob").orElseThrow().state().expiresAtEpochMillis();
        assertTrue(until <= exp * 1_000L, "not the provider's hour");
    }

    // ── fixtures ────────────────────────────────────────────────────────────

    private final Set<String> alive = Collections.synchronizedSet(new java.util.HashSet<>());

    /** Every request without a living session goes to the login page, and so does Bob on /admin; /open is open to him, /logout ends his session. */
    private void sessionsThatDie() {
        issued = purpose -> {
            alive.add("sid=" + rolls.incrementAndGet());
            return List.of("sid=" + rolls.get() + "; Path=/");
        };
        server = request -> {
            String session = String.valueOf(request.headerValue("Cookie"));
            if (request.path().equals("/logout")) alive.remove(session);
            return alive.contains(session) && !request.path().equals("/admin") ? ok() : redirect("/login");
        };
        access.saveEvaluationProfile(new dev.nquangit.corestra.access.evaluate.EvaluationProfile("e", "302 is a deny", true, List.of(),
                List.of(new dev.nquangit.corestra.access.evaluate.ResponseIndicator("i", "302", true,
                        dev.nquangit.corestra.access.evaluate.IndicatorType.STATUS_CODE_IN, "302", "302")), List.of(), List.of()));
    }

    private void whoami() {
        AuthProvider plain = access.authProvider("provider").orElseThrow();
        access.saveAuthProvider(new AuthProvider(plain.id(), plain.name(), "", true, "login", "", "", plain.injectionRules(), List.of(), plain.failureRules(),
                plain.fallbackPolicy(), plain.targetRetryPolicy(), 3_600L, plain.keepAlive(), plain.liveExtractRules(), plain.liveResend(),
                new dev.nquangit.corestra.auth.AuthWhoami(request("GET", "/me", ""), List.of())));
    }

    private static AccessTestCase denyRow() {
        return new AccessTestCase("case", "Row", AccessTargetType.REQUEST_TEMPLATE, "t", "", "", "", SetupConfig.none(),
                new TargetBinding("bob", "", "", ""), ExpectedResult.DENY, "e", List.of(), List.of(), TeardownConfig.none(), true, RunStatus.PENDING, 0L);
    }

    private dev.nquangit.corestra.access.result.AccessTestResult deny(String path) {
        template(path);
        return run(denyRow());
    }

    /** Accepts only the newest sid and replaces it with every answer. */
    private synchronized String rolling(HttpRequest request) {
        String cookies = request.headerValue("Cookie");
        if (!("sid=" + rolls.get()).equals(cookies)) return redirect("/login");
        return ok("sid=" + rolls.incrementAndGet() + "; Path=/");
    }

    private HttpResponse target(HttpRequest request) {
        sent.add(String.valueOf(request.headerValue("Cookie")));
        return response(server.apply(request));
    }

    private static String ok(String... cookies) { return answer("200 OK", cookies); }

    private static String redirect(String location, String... cookies) { return answer("302 Found\r\nLocation: " + location, cookies); }

    private static String answer(String start, String... cookies) {
        StringBuilder raw = new StringBuilder("HTTP/1.1 " + start + "\r\n");
        for (String cookie : cookies) raw.append("Set-Cookie: ").append(cookie).append("\r\n");
        return raw.append("\r\n").toString();
    }

    private static String jwt(long exp) {
        Base64.Encoder base64 = Base64.getUrlEncoder().withoutPadding();
        return base64.encodeToString("{\"alg\":\"HS256\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + base64.encodeToString(("{\"exp\":" + exp + "}").getBytes(StandardCharsets.UTF_8)) + ".c2ln";
    }

    private void login() {
        var result = auth.run("bob", AuthFlowPurpose.LOGIN);
        assertFalse(result.failed(), result.reason());
    }

    private String text() { return access.authProfile("bob").orElseThrow().state().variables().get(CookieJar.KEY); }

    /** What the jar sends to the app now. */
    private String jar() {
        return CookieJar.parse(text()).apply("app.test", "/", List.of(), name -> false, Set.of(), System.currentTimeMillis()).headers().stream()
                .map(line -> line.substring("Cookie: ".length())).findFirst().orElse("");
    }

    private SessionInjectionPlan plan() {
        return manager.prepareScopedSession(bob, SessionTrafficContexts.fromRequest(httpRequest("GET /a HTTP/1.1\r\nHost: app.test\r\nX-Corestra-User: Bob\r\n\r\n"), "FLOWISE"));
    }

    private List<String> messages(CorestraLog.Level level) {
        return log.snapshot().stream().filter(entry -> entry.level() == level).map(entry -> entry.message() + " " + entry.details()).toList();
    }

    /** As before the jar: a provider without the rule reads nothing from the answer to a WebSocket upgrade. */
    @Test
    void aSocketAnswerTeachesNoCsrfTokenWithoutTheJar() {
        for (boolean jar : new boolean[]{false, true}) {
            provider(jar ? jarRule() : new AuthInjectionRule("h", "H", true, AuthInjectionLocation.HEADER, "X", "{{auth.t}}", AuthInjectionMode.OVERRIDE));
            access.saveAuthProvider(access.authProvider("provider").orElseThrow().withCsrf(new CsrfFields(true, CsrfFields.COMMON)));
            access.saveAuthProfile(new AuthProfile("bob", "Bob", "USER", "provider", Map.of(), new AuthState(Map.of("t", "abc", CookieJar.KEY,
                    "sid=1; Domain=app.test; HostOnly; Path=/"), Map.of(), Map.of(), 0L, System.currentTimeMillis()), true));
            ShadowPreparer preparer = shadowPreparer();
            new ActorSockets(preparer, (upgrade, listener) -> {
                listener.answered("HTTP/1.1 403 No\r\nX-CSRF-Token: fromsocket\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                throw new IllegalStateException("closed");
            }, (actor, text, note) -> text, id -> id, CLOCK).connect(shadowRequest(), List.of("bob"));
            String next = new String(preparer.fitted("bob", ShadowRequest.parse(true, "app.test", 443,
                    "POST /a HTTP/1.1\r\nHost: app.test\r\nX-CSRF-Token: alices\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1))).request().raw(), StandardCharsets.ISO_8859_1);
            assertEquals(jar, next.contains("fromsocket"), next);
        }
    }

    @Test
    void aCookieOfALiveAnswerIsToldToTheViews() {
        login();
        List<String> changed = new ArrayList<>();
        HttpRequest request = live("GET /a HTTP/1.1\r\nHost: app.test\r\n\r\n");
        manager.addProfileChangeListener(event -> changed.add(event.type() + " " + event.profileId()));
        receive(request, ok("sid=two; Path=/"));
        assertTrue(changed.contains("STATE_UPDATED " + bob), changed.toString());
        changed.clear();
        receive(live("GET /a HTTP/1.1\r\nHost: app.test\r\n\r\n"), ok("sid=two; Path=/"));
        assertEquals(List.of(), changed, "the same cookie again changes nothing");
    }

    private static AuthInjectionRule jarRule() {
        return new AuthInjectionRule("jar", "All cookies", true, AuthInjectionLocation.COOKIE_JAR, "", "{{auth.cookieJar}}", AuthInjectionMode.OVERRIDE);
    }

    private void provider(AuthInjectionRule rule) {
        access.saveAuthProvider(new AuthProvider("provider", "App", "", true, "login", "", "", List.of(rule), List.of(),
                List.of(new AuthFailureRule("401", "401", true, AuthRuleType.STATUS_CODE, "401", "")), AuthFallbackPolicy.LOGIN_ONLY,
                AuthRetryPolicy.LOGIN_AND_RETRY_ONCE, 3_600L, AuthKeepAliveConfig.disabled()));
    }

    private static StoredRequestTemplate request(String method, String path, String body) {
        return new StoredRequestTemplate(method, "https", "app.test", 443, path, List.of("Host: app.test", "Cookie: sid=alice"), body);
    }

    private static FlowStep step(String id, StoredRequestTemplate request) {
        return new FlowStep(id, id, true, "", request, List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
    }

    private static FlowDefinition flow(String id, FlowStep... steps) {
        return new FlowDefinition(id, id, "", true, List.of(steps), null, null, null);
    }

    private void template(String path) {
        access.saveTemplate(new AccessRequestTemplate("t", "T", request("GET", path, ""), Set.of(), OperationMetadata.unknown(), "", "", "", true));
    }

    private AccessTestCase row(String actor, AccessTargetType type, String target, ExpectedResult expected, TeardownConfig teardown) {
        boolean flow = type == AccessTargetType.FLOW_TARGET;
        return new AccessTestCase("case", "Row", type, flow ? "" : target, flow ? target : "", "", flow ? "target" : "", SetupConfig.none(),
                new TargetBinding(actor, "", "", ""), expected, "", List.of(), List.of(), teardown, true, RunStatus.PENDING, 0L);
    }

    private dev.nquangit.corestra.access.result.AccessTestResult run(AccessTestCase row) {
        return runner.run(row, access.snapshot(), Map.of(), Map.of(), Map.of(), RenderMode.STRICT).result();
    }

    private AccessRunResult result(String actor, ExpectedResult expected, String path) {
        template(path);
        return runner.run(row(actor, AccessTargetType.REQUEST_TEMPLATE, "t", expected, TeardownConfig.none()), access.snapshot(), Map.of(), Map.of(),
                Map.of(), RenderMode.STRICT);
    }

    private dev.nquangit.corestra.access.result.AccessTestResult run(String actor, ExpectedResult expected, String path) {
        return result(actor, expected, path).result();
    }

    private ShadowPreparer shadowPreparer() {
        return new ShadowPreparer(access, id -> auth.ensureAuth(id, "", Map.of(), RenderMode.STRICT), new InjectionService(),
                new AuthInjectionRuleRenderer(), manager.csrf());
    }

    private static ShadowRequest shadowRequest() {
        return ShadowRequest.parse(true, "app.test", 443, "GET /a HTTP/1.1\r\nHost: app.test\r\nCookie: sid=alice\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
    }

    private static ShadowStore.Result replay(ShadowEngine engine, ShadowStore store) throws InterruptedException {
        int before = store.rows().size();
        engine.submit(shadowRequest(), "HTTP/1.1 200 OK\r\n\r\nok".getBytes(StandardCharsets.ISO_8859_1));
        for (long until = System.currentTimeMillis() + 5_000; System.currentTimeMillis() < until; Thread.sleep(5)) {
            if (store.rows().size() <= before) continue;
            ShadowStore.Result result = store.rows().stream().max(java.util.Comparator.comparingLong(ShadowStore.Row::id)).orElseThrow().results().get("bob");
            if (result.marker() != ShadowStore.Marker.PENDING) return result;
        }
        throw new AssertionError("no replay");
    }

    private static HttpRequest httpRequest(String raw) {
        return ManualTestMessages.parse(ManualTestMessages.service("app.test", 443, true), raw);
    }

    private HttpRequest live(String raw) {
        RequestToBeSentAction action = act(raw);
        assertEquals(RequestAction.CONTINUE, action.action());
        return action.request();
    }

    private RequestToBeSentAction act(String raw) {
        HttpRequest request = ManualTestMessages.parse(ManualTestMessages.service(raw.replaceFirst("(?s).*?Host: (\\S+).*", "$1"), 443, true),
                raw.replaceFirst("\r\n", "\r\n" + SessionManager.ACTOR_HEADER + ": Bob\r\n"));
        return handler.handleHttpRequestToBeSent(toBeSent(++lastId, request));
    }

    private static HttpRequestToBeSent toBeSent(int id, HttpRequest request) {
        ToolSource tool = ManualTestMessages.proxy(ToolSource.class, (p, m, a) -> ToolType.REPEATER);
        return ManualTestMessages.proxy(HttpRequestToBeSent.class, (p, m, a) -> switch (m.getName()) {
            case "messageId" -> id;
            case "toolSource" -> tool;
            default -> Proxy.getInvocationHandler(request).invoke(request, m, a);
        });
    }

    private HttpResponse receive(HttpRequest request, String raw) {
        int id = lastId;
        HttpResponse response = response(raw);
        return handler.handleHttpResponseReceived(ManualTestMessages.proxy(HttpResponseReceived.class, (p, m, a) -> switch (m.getName()) {
            case "messageId" -> id;
            case "initiatingRequest" -> request;
            default -> Proxy.getInvocationHandler(response).invoke(response, m, a);
        })).response();
    }

    private static final String PW = "password={{credentials.password}}", FORM = "<input type=password>";

    /** Logins caused by 12 healthy saves that redirect to {@code to}. */
    private int storm(String save, String to) {
        login();
        logins.set(0);
        for (int i = 0; i < 12; i++) {
            RequestToBeSentAction action = act("POST " + save + " HTTP/1.1\r\nHost: app.test\r\nContent-Length: 0\r\n\r\n");
            if (action.action() == RequestAction.CONTINUE) receive(action.request(), redirect(to));
        }
        return logins.get();
    }

    @Test void wooCommerceAccountPageIsAlsoTheLoginForm() {
        loginFlow(answered(at("form", "GET", "app.test", "/my-account/", ""), ok() + FORM),
                answered(at("post", "POST", "app.test", "/my-account/", PW), redirect("/my-account/", "wordpress_logged_in_x=1; Path=/")));
        assertEquals(0, storm("/my-account/edit-address/", "/my-account/"));
    }

    @Test void tenantInEveryPath() {
        loginFlow(at("form", "GET", "app.test", "/t/{{credentials.tenant}}/login", ""), at("post", "POST", "app.test", "/t/{{credentials.tenant}}/login", PW),
                answered(at("home", "GET", "app.test", "/t/{{credentials.tenant}}/home", ""), ok()));
        assertEquals(0, storm("/t/acme/save", "/t/acme/home"));
    }

    @Test void tenantHomeRolls() {
        loginFlow(at("post", "POST", "app.test", "/t/{{credentials.tenant}}/login", PW), answered(at("home", "GET", "app.test", "/t/{{credentials.tenant}}/home", ""), ok()));
        assertFalse(keepsBob("GET /t/acme/home HTTP/1.1", "app.test"), "a page's rolling cookie is lost");
    }

    @Test void basicAuthOfStagingOnEveryStep() {
        String basic = "Authorization: Basic {{credentials.staging}}";
        loginFlow(at("form", "GET", "app.test", "/login", "", basic), at("post", "POST", "app.test", "/login", PW, basic),
                answered(at("home", "GET", "app.test", "/home", "", basic), ok()));
        assertEquals(0, storm("/save", "/home"));
    }

    @Test void accessoriesContainsSso() {
        loginFlow(answered(at("shop", "GET", "app.test", "/accessories", ""), ok()), at("form", "GET", "app.test", "/login", ""), at("post", "POST", "app.test", "/login", PW));
        assertEquals(0, storm("/cart/add", "/accessories"));
    }

    @Test void mediaWikiTitle() {
        loginFlow(at("form", "GET", "app.test", "/index.php?title=Special:UserLogin", ""), at("post", "POST", "app.test", "/index.php?title=Special:UserLogin", PW));
        assertEquals(0, storm("/index.php?title=Foo&action=submit", "/index.php?title=Foo"));
    }

    private void endKeepsStrangerOut(String from, String location) {
        login();
        String before = text();
        auth.receivedCookies("bob", auth.storedSessions("bob"), "GET", "app.test", from, 302, List.of("Location: " + location, "Set-Cookie: sid=GUEST; Path=/"),
                () -> redirect(location, "sid=GUEST; Path=/"));
        assertEquals(before, text(), "a guest's cookie is in Bob's jar");
        assertTrue(toLogin("app.test", from, location), "the end of the session is not seen");
    }

    private void plainLogin(String path) { loginFlow(at("form", "GET", "app.test", path, ""), at("post", "POST", "app.test", path, PW)); }

    @Test void aGuestsCookieStaysOutWhenTheSessionEnds() { plainLogin("/login"); endKeepsStrangerOut("/me", "/login?next=/me"); }

    @Test void caseOfTheLoginPath() { plainLogin("/Account/Login"); endKeepsStrangerOut("/me", "/account/login?ReturnUrl=%2Fme"); }

    @Test void trailingSlash() { plainLogin("/login/"); endKeepsStrangerOut("/me", "/login?next=/me"); }

    @Test void loginPageWithAReason() { plainLogin("/login"); endKeepsStrangerOut("/me", "/login?action=timeout"); }

    @Test void encodedPath() { plainLogin("/realms/My%20Realm/login"); endKeepsStrangerOut("/me", "/realms/My%20Realm/login"); }

    @Test void callbackWithoutState() {
        loginFlow(at("post", "POST", "idp.test", "/auth", PW), at("cb", "GET", "app.test", "/cb?code=old&state=old", ""));
        assertTrue(keepsBob("GET /cb?code=ALICES&state=x HTTP/1.1", "app.test"), "control");
        assertTrue(keepsBob("GET /cb?code=ALICES HTTP/1.1", "app.test"), "Alice's session is in Bob's jar");
    }

    @Test void handOffWithAJwt() {
        loginFlow(at("post", "POST", "api.test", "/login", PW), answered(at("in", "GET", "app.test", "/access/jwt?jwt=old", ""), redirect("/home", "sid=1; Path=/")));
        assertTrue(keepsBob("GET /access/jwt?jwt=ALICES HTTP/1.1", "app.test"), "Alice's session is in Bob's jar");
    }

    @Test void silentRefreshInTheLoginFlow() {
        loginFlow(at("post", "POST", "app.test", "/api/login", PW), answered(at("refresh", "POST", "app.test", "/api/refresh", ""), ok("sid=2; Path=/")),
                at("me", "GET", "app.test", "/api/me", ""));
        assertFalse(keepsBob("POST /api/refresh HTTP/1.1", "app.test"), "Bob's own rotated token is lost");
    }

    @Test void postWithoutStoredAnswer() {
        loginFlow(at("post", "POST", "app.test", "/login", PW), at("cart", "POST", "app.test", "/cart", ""));
        assertFalse(keepsBob("POST /cart HTTP/1.1", "app.test"), "Bob's own change is lost");
    }

    @Test void ticketNumber() {
        plainLogin("/login");
        assertFalse(keepsBob("GET /support?ticket=42 HTTP/1.1", "app.test"), "a help desk page is no login");
    }

    @Test void stateAndCodeOfAnAddress() {
        plainLogin("/login");
        assertFalse(keepsBob("GET /shops?state=CA&code=90210 HTTP/1.1", "app.test"), "an address filter is no login");
    }

    @Test void passwordAsCaptured() {
        loginFlow(at("form", "GET", "app.test", "/login", ""), at("post", "POST", "app.test", "/login", "user=bob&password=hunter2"));
        assertTrue(keepsBob("POST /login HTTP/1.1", "app.test"), "Alice's session is in Bob's jar");
    }

    @Test void passwordAsCapturedEnd() {
        loginFlow(at("form", "GET", "app.test", "/login", ""), at("post", "POST", "app.test", "/login", "user=bob&password=hunter2"));
        endKeepsStrangerOut("/me", "/login");
    }

    @Test void aNewerAnswerIsNotOverwrittenByADeferredOne() throws Exception {
        plainLogin("/login");
        int wrong = 0;
        for (int round = 0; round < 100; round++) {
            login();
            long session = auth.storedSessions("bob");
            var held = new java.util.concurrent.CountDownLatch(1);
            var go = new java.util.concurrent.CountDownLatch(1);
            Thread holder = new Thread(() -> auth.updateState("bob", old -> {
                held.countDown();
                try { go.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                return old;
            }));
            holder.start();
            held.await();
            auth.receivedCookies("bob", session, "GET", "app.test", "/a", 200, List.of("Set-Cookie: sid=older; Path=/"), () -> ok());
            go.countDown();
            auth.receivedCookies("bob", session, "GET", "app.test", "/a", 200, List.of("Set-Cookie: sid=newer; Path=/"), () -> ok());
            holder.join();
            Thread.sleep(15);
            if (!jar().equals("sid=newer")) wrong++;
        }
        assertEquals(0, wrong, "of 100: an older answer overwrote the newer cookie");
    }

    private void jarOf(String text) {
        login();
        auth.updateState("bob", old -> new AuthState(Map.of(CookieJar.KEY, text), Map.of(), Map.of(), old.expiresAtEpochMillis(), old.lastUpdatedAtEpochMillis()));
    }

    private static final String WWW = "sid=bob; Domain=www.app.test; HostOnly; Path=/\n_ga=GA1; Domain=app.test; Path=/";

    @Test
    void liveOriginServerWithTheRealHostHeader() {
        jarOf(WWW);
        HttpRequest request = ManualTestMessages.parse(ManualTestMessages.service("origin.app.test", 443, true),
                "GET /p HTTP/1.1\r\nHost: www.app.test\r\nX-Corestra-User: Bob\r\nCookie: sid=alice\r\n\r\n");
        String cookie = String.valueOf(handler.handleHttpRequestToBeSent(toBeSent(++lastId, request)).request().headerValue("Cookie"));
        assertTrue(cookie.contains("sid=bob"), "sent: " + cookie + " warnings: " + messages(CorestraLog.Level.WARN));
    }

    @Test
    void accessOriginServerWithTheRealHostHeader() {
        jarOf(WWW);
        server = request -> answer("403 Forbidden");
        access.saveTemplate(new AccessRequestTemplate("t", "T", new StoredRequestTemplate("GET", "https", "origin.app.test", 443, "/p", List.of("Host: www.app.test", "Cookie: sid=alice"), ""),
                Set.of(), OperationMetadata.unknown(), "", "", "", true));
        var row = run(row("bob", AccessTargetType.REQUEST_TEMPLATE, "t", ExpectedResult.DENY, TeardownConfig.none()));
        assertEquals("[sid=bob; _ga=GA1]", sent.toString());
        assertEquals(Verdict.OK, row.verdict(), row.reason());
    }

    @Test
    void theAnswerOfTheOriginTeachesTheRealHost() {
        jarOf(WWW);
        manager.receivedCookies(bob, plan().authenticationGeneration(), manager.csrf().epoch(bob),
                ManualTestMessages.parse(ManualTestMessages.service("origin.app.test", 443, true), "GET / HTTP/1.1\r\nHost: www.app.test\r\n\r\n"), response(ok("sid=next; Path=/")));
        assertFalse(text().contains("sid=bob"), text());
    }

    @Test
    void aDenyRowWithOnlyAHarmlessCookie() {
        jarOf("sid=bob; Domain=app.test; HostOnly; Path=/app\nlang=vi; Domain=app.test; HostOnly; Path=/");
        server = request -> answer("403 Forbidden");
        var row = run("bob", ExpectedResult.DENY, "/admin");
        assertEquals(Verdict.REVIEW, row.verdict(), "sent " + sent + " warnings " + row.warnings());
    }

    @Test
    void aFlowRowWhoseStepRenamesTheSessionCookie() {
        login();
        server = request -> request.path().equals("/one") ? ok("sid=; Path=/; Max-Age=0", "session_9=x; Path=/") : answer("403 Forbidden");
        FlowDefinition shop = flow("shop", step("one", request("GET", "/one", "")), step("target", request("GET", "/two", "")));
        access.saveFlowTarget(new AccessFlowTarget("ft", "Shop", shop, shop.id(), shop.name(), "", "target", true, List.of()));
        var row = run(row("bob", AccessTargetType.FLOW_TARGET, "ft", ExpectedResult.DENY, TeardownConfig.none()));
        assertEquals("[sid=0, session_9=x]", sent.toString());
        assertEquals(Verdict.OK, row.verdict(), row.reason());
    }

    private void csrf() {
        issued = purpose -> List.of("sid=1; Path=/");
        access.saveAuthProvider(access.authProvider("provider").orElseThrow().withCsrf(new CsrfFields(true, CsrfFields.COMMON)));
    }

    private void twoPages() {
        csrf();
        receive(live("GET /p1 HTTP/1.1\r\nHost: app.test\r\n\r\n"), page("csrf_token=cA; Path=/", "/one", "A"));
        receive(live("GET /p2 HTTP/1.1\r\nHost: app.test\r\n\r\n"), page("csrf_token=cB; Path=/", "/two", "B"));
    }

    private static String post(String headers, String cookie, String token) {
        return "POST /one HTTP/1.1\r\nHost: app.test\r\n" + headers + "Cookie: csrf_token=" + cookie
                + "\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: " + (11 + token.length()) + "\r\n\r\ncsrf_token=" + token;
    }

    private static String pair(HttpRequest request) {
        return CookieJar.pairs(List.of("Cookie: " + request.headerValue("Cookie"))).get("csrf_token") + "/" + request.bodyToString().replace("csrf_token=", "");
    }

    @Test
    void aTokenNotSentYetKeepsItsCookie() {
        twoPages();
        assertEquals("cA/A", pair(live(post("", "cA", "A"))));
    }

    @Test
    void theSameTokenAgainKeepsItsCookie() {
        twoPages();
        assertEquals("cA/A", pair(live(post("", "old", "old"))), "first send, replaced");
        assertEquals("cA/A", pair(live(post("", "cA", "A"))), "sent again from the history");
    }

    @Test
    void keepLeavesTheCsrfCookieToo() {
        twoPages();
        assertEquals("mine/mine", pair(live(post("X-Corestra-Csrf: keep\r\n", "mine", "mine"))));
    }

    @Test
    void anotherHostHeaderKeepsThePair() {
        twoPages();
        HttpRequest request = ManualTestMessages.parse(ManualTestMessages.service("app.test", 443, true),
                post("X-Corestra-User: Bob\r\n", "old", "old").replace("Host: app.test", "Host: evil.test"));
        assertEquals("cA/A", pair(handler.handleHttpRequestToBeSent(toBeSent(++lastId, request)).request()));
    }

    private ManualSessionHttpClient manual() {
        return new ManualSessionHttpClient(this::target, manager,
                new dev.nquangit.corestra.session.SessionSelectionService(manager, dev.nquangit.corestra.session.SessionSelectionConfig::disabled,
                        (context, choices, timeout) -> Optional.empty()), new InjectionService());
    }

    private void exact(boolean pages) {
        if (pages) twoPages(); else { csrf(); login(); }
        ManualSessionHttpClient manual = manual();
        server = request -> ok("sid=rolled; Path=/");
        try (var run = manual.begin("r", new ManualRunOptions(ManualRunOptions.Mode.FIXED, bob, "REPEATER", List.of()), Map.of(), new java.util.concurrent.atomic.AtomicBoolean())) {
            var context = dev.nquangit.corestra.flow.execution.ExecutionContext.start("r", "f", Map.of(), 0);
            HttpRequest prepared = manual.prepareForExecution(httpRequest(post("", "old", "old")), context);
            manual.send(prepared, null, dev.nquangit.corestra.flow.execution.ExecutionContext.start("r", "f",
                    Map.of(dev.nquangit.corestra.flow.execution.StepExecutor.SEND_EXACT, "true"), 0));
        }
        assertTrue(text().contains("sid=rolled"), "sent " + sent + " jar " + text());
    }

    @Test
    void aBreakpointAnswerIsLearned() { exact(false); }

    @Test
    void aBreakpointAnswerIsLearnedWithAPairedCookie() { exact(true); }

    @Test
    void manualPinnedAndScopedPair() {
        twoPages();
        for (var mode : List.of(ManualRunOptions.Mode.FIXED, ManualRunOptions.Mode.SCOPED)) {
            ManualSessionHttpClient manual = manual();
            try (var run = manual.begin("r", new ManualRunOptions(mode, mode == ManualRunOptions.Mode.FIXED ? bob : "", "REPEATER", List.of()), Map.of(), new java.util.concurrent.atomic.AtomicBoolean())) {
                var context = dev.nquangit.corestra.flow.execution.ExecutionContext.start("r", "f", Map.of(), 0);
                for (int i = 0; i < 2; i++) assertEquals("cA/A", pair(manual.prepareForExecution(httpRequest(post("X-Corestra-User: Bob\r\n", "old", "old")), context)), mode + " " + i);
            }
        }
    }

    @Test
    void anAccessRowSendsTheTokenWithTheCookieOfItsPage() {
        twoPages();
        List<String> pairs = new ArrayList<>();
        server = request -> {
            pairs.add(pair(request));
            return pairs.getLast().equals("cA/A") ? ok() : answer("403 Forbidden");
        };
        access.saveTemplate(new AccessRequestTemplate("t", "T", new StoredRequestTemplate("POST", "https", "app.test", 443, "/one",
                List.of("Host: app.test", "Cookie: sid=alice; csrf_token=alices", "Content-Type: application/x-www-form-urlencoded"), "csrf_token=alices"),
                Set.of(), OperationMetadata.unknown(), "", "", "", true));
        var row = run(row("bob", AccessTargetType.REQUEST_TEMPLATE, "t", ExpectedResult.DENY, TeardownConfig.none()));
        assertEquals(List.of("cA/A"), pairs, "verdict " + row.verdict() + " " + row.reason() + " " + row.warnings());
    }

    @Test
    void probeAndCsrfOff() {
        twoPages();
        handler.probe(bob, httpRequest(post("", "old", "old")));
        assertTrue(sent.getLast().contains("csrf_token=cA"), sent.toString());
        access.saveAuthProvider(access.authProvider("provider").orElseThrow().withCsrf(CsrfFields.disabled()));
        assertEquals("cB/old", pair(live(post("", "old", "old"))));
    }

    private String cookieTo(String host, String named) {
        return String.valueOf(handler.handleHttpRequestToBeSent(toBeSent(++lastId, ManualTestMessages.parse(ManualTestMessages.service(host, 8443, true),
                "GET /p HTTP/1.1\r\nHost: " + named + "\r\nX-Corestra-User: Bob\r\nCookie: sid=alice\r\n\r\n"))).request().headerValue("Cookie"));
    }

    @Test
    void anAddressWithAPort() {
        jarOf(WWW);
        assertEquals("sid=bob; _ga=GA1", cookieTo("10.0.0.5", "www.app.test:8443"));
    }

    @Test
    void anAddressAndACookieForEveryHost() {
        jarOf("sid=bob; Domain=www.app.test; HostOnly; Path=/\ntheme=1; Path=/");
        assertEquals("sid=bob; theme=1", cookieTo("10.0.0.5", "www.app.test:8443"));
    }

    /** The same cases without the jar rule: what a user of origin/main sees. */
    @Test
    void baselineWithoutTheJar() {
        provider(new AuthInjectionRule("h", "H", true, AuthInjectionLocation.HEADER, "X-Token", "{{auth.sid}}", AuthInjectionMode.OVERRIDE));
        issued = null;
        access.saveAuthProvider(access.authProvider("provider").orElseThrow().withCsrf(new CsrfFields(true, CsrfFields.COMMON)));
        receive(live("GET /p1 HTTP/1.1\r\nHost: app.test\r\n\r\n"), page("csrf_token=cA; Path=/", "/one", "A"));
        receive(live("GET /p2 HTTP/1.1\r\nHost: app.test\r\n\r\n"), page("csrf_token=cB; Path=/", "/two", "B"));
        assertEquals("mine/mine", pair(live(post("X-Corestra-Csrf: keep\r\n", "mine", "mine"))));
        assertEquals("cA/A", pair(live(post("", "cA", "A"))));
        assertEquals("cA/A", pair(live(post("", "cA", "A"))));
        List<String> pairs = new ArrayList<>();
        server = request -> { pairs.add(pair(request)); return ok(); };
        access.saveTemplate(new AccessRequestTemplate("t", "T", new StoredRequestTemplate("POST", "https", "app.test", 443, "/one",
                List.of("Host: app.test", "Cookie: csrf_token=alices", "Content-Type: application/x-www-form-urlencoded"), "csrf_token=alices"),
                Set.of(), OperationMetadata.unknown(), "", "", "", true));
        run(row("bob", AccessTargetType.REQUEST_TEMPLATE, "t", ExpectedResult.DENY, TeardownConfig.none()));
        assertEquals(List.of("cA/A"), pairs);
    }

    private HttpResponse receiveAs(int id, HttpRequest request, String raw) {
        int was = lastId; lastId = id;
        try { return receive(request, raw); } finally { lastId = was; }
    }

    private static final String SAVE = "POST /save HTTP/1.1\r\nHost: app.test\r\nContent-Length: 0\r\n\r\n", ME = "GET /me HTTP/1.1\r\nHost: app.test\r\n\r\n";

    /** Session ended; a POST and a GET are both under way with it. The POST's answer comes first. */
    @Test void aGetUnderWayWhileAPostLogsInIsResent() {
        login();
        logins.set(0);
        HttpRequest post = live(SAVE); int postId = lastId;
        HttpRequest get = live(ME); int getId = lastId;
        server = request -> ok();
        receiveAs(postId, post, redirect("/login"));
        assertEquals(1, logins.get());
        HttpResponse shown = receiveAs(getId, get, redirect("/login"));
        assertEquals(200, shown.statusCode(), "the GET is not resent with the new session; " + messages(CorestraLog.Level.WARN));
    }

    /** Same, GET answered first: control. */
    @Test void twoGetsUnderWayLogInOnce() {
        login();
        HttpRequest a = live("GET /a HTTP/1.1\r\nHost: app.test\r\n\r\n"); int aId = lastId;
        HttpRequest get = live(ME); int getId = lastId;
        server = request -> ok();
        receiveAs(aId, a, redirect("/login"));
        assertEquals(200, receiveAs(getId, get, redirect("/login")).statusCode());
    }

    /** POST re-login; the new session then really ends within 60 s; a GET could prove a login helps. */
    @Test void aSessionThatEndsAgainWithinAMinuteIsRenewed() {
        login();
        logins.set(0);
        receive(live(SAVE), redirect("/login"));
        assertEquals(1, logins.get());
        server = request -> ok();
        HttpResponse shown = receive(live(ME), redirect("/login"));
        assertEquals(2, logins.get(), "status shown " + shown.statusCode() + " " + messages(CorestraLog.Level.WARN));
    }

    @Test void aLoginThatRedirectsToItsOwnPage() {
        loginFlow(answered(at("form", "GET", "app.test", "/login", ""), ok() + FORM),
                answered(at("post", "POST", "app.test", "/login", PW), redirect("/login", "sid=1; Path=/")), at("home", "GET", "app.test", "/home", ""));
        endKeepsStrangerOut("/me", "/login");
    }

    @Test void aFrontControllerBelowAnAuthFolder() {
        loginFlow(answered(at("form", "GET", "app.test", "/auth/index.php", ""), ok() + FORM), answered(at("post", "POST", "app.test", "/auth/index.php", PW),
                redirect("/auth/index.php?page=home", "sid=1; Path=/")));
        assertEquals(0, storm("/auth/index.php?page=save", "/auth/index.php?page=users"));
    }

    @Test void anApiKeyInAQueryIsNoLogin() {
        loginFlow(at("form", "GET", "app.test", "/login", ""), at("post", "POST", "app.test", "/login", PW),
                answered(at("cfg", "GET", "app.test", "/api/config?key=pub1", ""), ok("sid=2; Path=/")));
        assertFalse(keepsBob("GET /api/config?key=pub1 HTTP/1.1", "app.test"), "Bob's rolling cookie is lost " + messages(CorestraLog.Level.WARN));
    }

    @Test void theHostHeaderOfTheIdentityProviderGetsNoneOfItsCookies() {
        jarOf("app=1; Domain=app.test; HostOnly; Path=/\nsid=SECRET; Domain=idp.test; HostOnly; Path=/");
        assertEquals("app=1", cookieTo("app.test", "idp.test"));
    }

    @Test void aDenyRowWithOnlyTheLanguageWhileTheSessionIsElsewhere() {
        jarOf("sid=bob; Domain=idp.test; HostOnly; Path=/\nlang=vi; Domain=app.test; HostOnly; Path=/");
        server = request -> answer("403 Forbidden");
        var row = run("bob", ExpectedResult.DENY, "/admin");
        assertEquals(Verdict.REVIEW, row.verdict(), "sent " + sent);
    }

    /** 40 answers wait behind a holder: each late result reaches its own caller, in order, none lost. */
    @Test void answersThatWaitKeepTheirOrderAndTheirCaller() throws Exception {
        plainLogin("/login");
        for (int round = 0; round < 30; round++) {
            login();
            long session = auth.storedSessions("bob");
            var held = new java.util.concurrent.CountDownLatch(1);
            var go = new java.util.concurrent.CountDownLatch(1);
            Thread holder = new Thread(() -> auth.updateState("bob", old -> {
                held.countDown();
                try { go.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                return old;
            }));
            holder.start();
            held.await();
            int n = 12;
            var late = new java.util.concurrent.CountDownLatch(n);
            var got = new java.util.concurrent.ConcurrentHashMap<Integer, Boolean>();
            for (int i = 0; i < n; i++) {
                int at = i;
                auth.receivedCookies("bob", session, "GET", "app.test", "/a", 200, List.of("Set-Cookie: " + (i % 3 == 2 ? "sid=v" + (i - 1) : "sid=v" + i) + "; Path=/"), () -> ok(),
                        result -> { got.put(at, result.changed()); late.countDown(); });
            }
            go.countDown();
            assertTrue(late.await(5, java.util.concurrent.TimeUnit.SECONDS), "lost: " + got);
            holder.join();
            assertEquals("sid=v10", jar());
            for (int i = 0; i < n; i++) assertEquals(i % 3 != 2, got.get(i), "answer " + i + " of " + got);
        }
    }

    /** One path for every page below a folder called auth; the login form is the page without a name. */
    @Test void theEndBelowAnAuthFolderIsSeen() {
        loginFlow(answered(at("form", "GET", "app.test", "/auth/index.php", ""), ok() + FORM), answered(at("post", "POST", "app.test", "/auth/index.php", PW),
                redirect("/auth/index.php?page=home", "sid=1; Path=/")));
        endKeepsStrangerOut("/auth/index.php?page=me", "/auth/index.php");
    }

    @Test void anOriginServerWithALanguageCookieOfItsOwnStillGetsTheSession() {
        jarOf("sid=bob; Domain=www.app.test; HostOnly; Path=/");
        // Bob once asked the origin by its address; it answered with a language cookie
        manager.receivedCookies(bob, plan().authenticationGeneration(), manager.csrf().epoch(bob),
                ManualTestMessages.parse(ManualTestMessages.service("10.0.0.5", 443, true), "GET / HTTP/1.1\r\nHost: 10.0.0.5\r\n\r\n"), response(ok("lang=vi; Path=/")));
        assertTrue(text().contains("lang=vi"), text());
        String cookie = cookieTo("10.0.0.5", "www.app.test");
        assertTrue(cookie.contains("sid=bob"), "sent " + cookie);
    }

    @Test void aSignedHandOffIsALogin() {
        loginFlow(at("post", "POST", "sso.test", "/login", PW), answered(at("in", "GET", "app.test", "/session/sso_login?sso=b2xk&sig=old", ""), redirect("/", "sid=1; Path=/")));
        assertTrue(keepsBob("GET /session/sso_login?sso=YWxpY2U&sig=9f HTTP/1.1", "app.test"), "Alice's session is in Bob's jar");
    }

    @Test void aLinkWithAKeyThatRedirectsIsALogin() {
        loginFlow(at("post", "POST", "sso.test", "/login", PW), answered(at("in", "GET", "app.test", "/enter?key=old", ""), redirect("/", "sid=1; Path=/")));
        assertTrue(keepsBob("GET /enter?key=ALICES HTTP/1.1", "app.test"), "Alice's session is in Bob's jar");
    }

    @Test void aLoginThatRedirectsToItsOwnPageInALoginFolder() {
        loginFlow(answered(at("form", "GET", "app.test", "/login/index.php", ""), ok() + FORM),
                answered(at("post", "POST", "app.test", "/login/index.php", PW), redirect("/login/index.php", "sid=1; Path=/")), at("home", "GET", "app.test", "/home", ""));
        endKeepsStrangerOut("/me", "/login/index.php");
    }
    @Test void aLoginFolderWithAReason() { plainLogin("/login/index.php"); endKeepsStrangerOut("/me", "/login/index.php?action=timeout"); }

    @Test void anAccountPageBelowAnAuthFolder() {
        loginFlow(answered(at("form", "GET", "app.test", "/auth/my-account/", ""), ok() + FORM),
                answered(at("post", "POST", "app.test", "/auth/my-account/", PW), redirect("/auth/my-account/", "sid=1; Path=/")));
        assertEquals(0, storm("/auth/my-account/edit-address/", "/auth/my-account/"));
    }

    @Test void savesAndPagesThatAlwaysRedirectDoNotLogInAgainAndAgain() {
        login(); logins.set(0);
        server = request -> redirect("/login");
        for (int i = 0; i < 12; i++) for (String r : List.of(SAVE, ME)) {
            RequestToBeSentAction action = act(r);
            if (action.action() == RequestAction.CONTINUE) receive(action.request(), redirect("/login"));
        }
        assertTrue(logins.get() <= 2, "logins " + logins.get());
    }

    @Test void commonNamesOfSessionCookies() {
        List<String> lost = new ArrayList<>();
        for (String n : List.of("JSESSIONID", "PHPSESSID", "ASP.NET_SessionId", ".AspNetCore.Session", "connect.sid", "laravel_session", "_gitlab_session", "user_session",
                "__Secure-next-auth.session-token", "ci_session", "CFTOKEN", "sb-x-auth-token", "koa.sess", "MoodleSession", "wordpress_logged_in_1", "_t", "theme_session", "lang_sid",
                "country_session", "_gatekeeper_session", "_gateway_session", "_gauth", "utmsession", "consent_session", "_forum_session", "language_id_session"))
            if (!CookieJar.parse(n + "=1; Domain=app.test; HostOnly; Path=/").sessionNames(1L).contains(n)) lost.add(n);
        assertEquals(List.of(), lost);
    }
}
