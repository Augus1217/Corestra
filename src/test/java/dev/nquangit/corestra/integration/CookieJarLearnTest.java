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
        assertFalse(auth.receivedCookies("bob", login, "app.test", "/a", 200, List.of("Set-Cookie: sid=late; Path=/"), () -> ""));
        assertEquals("sid=50", jar());
    }

    // ── a request that leaves without a session, a jar without cookies ──────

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
    void anAccessRowReadsTheRedirectAsARefusalOnlyAfterAFreshLogin() {
        server = request -> request.path().equals("/admin") ? redirect("/login") : ok();
        AccessRunResult first = result("bob", ExpectedResult.DENY, "/admin");
        assertEquals(2, logins.get());
        assertFalse(first.result().reason().contains("session invalid"), first.result().reason());
        assertTrue(first.result().warnings().stream().anyMatch(line -> line.contains("although the user had just logged in")),
                first.result().warnings().toString());
        for (int i = 0; i < 5; i++) run("bob", ExpectedResult.DENY, "/admin");
        assertEquals(2, logins.get(), "the same answer needs no other proof");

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

        auth.receivedCookies("bob", auth.storedSessions("bob"), "app.test", "/", 200, List.of("Set-Cookie: XSRF-TOKEN=next; Path=/"), () -> "");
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
}
