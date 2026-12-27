package dev.nquangit.corestra.integration;

import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import dev.nquangit.corestra.access.evaluate.BasicResultEvaluator;
import dev.nquangit.corestra.access.evaluate.EvaluationProfile;
import dev.nquangit.corestra.access.evaluate.IndicatorType;
import dev.nquangit.corestra.access.evaluate.ResponseIndicator;
import dev.nquangit.corestra.access.flow.AccessFlowTarget;
import dev.nquangit.corestra.access.flow.AccessTargetType;
import dev.nquangit.corestra.access.matrix.AccessTestCase;
import dev.nquangit.corestra.access.matrix.ExpectedResult;
import dev.nquangit.corestra.access.matrix.RunStatus;
import dev.nquangit.corestra.access.matrix.SetupConfig;
import dev.nquangit.corestra.access.matrix.TargetBinding;
import dev.nquangit.corestra.access.race.RaceAuthMode;
import dev.nquangit.corestra.access.race.RaceRunConfig;
import dev.nquangit.corestra.access.race.RaceRunResult;
import dev.nquangit.corestra.access.race.RaceRunner;
import dev.nquangit.corestra.access.race.RaceScenarioMode;
import dev.nquangit.corestra.access.repository.InMemoryAccessRepository;
import dev.nquangit.corestra.access.result.AccessTestResult;
import dev.nquangit.corestra.access.result.Verdict;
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
import dev.nquangit.corestra.auth.AuthInjectionLocation;
import dev.nquangit.corestra.auth.AuthInjectionMode;
import dev.nquangit.corestra.auth.AuthInjectionRule;
import dev.nquangit.corestra.auth.AuthProfile;
import dev.nquangit.corestra.auth.AuthProvider;
import dev.nquangit.corestra.auth.AuthState;
import dev.nquangit.corestra.auth.runtime.AuthFlowRunResult;
import dev.nquangit.corestra.auth.runtime.AuthInjectionRuleRenderer;
import dev.nquangit.corestra.auth.runtime.AuthManager;
import dev.nquangit.corestra.auth.runtime.AuthRuleEvaluator;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.execution.FlowEngine;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.csrf.CsrfFields;
import dev.nquangit.corestra.http.extract.ExtractionService;
import dev.nquangit.corestra.http.inject.InjectionService;
import dev.nquangit.corestra.session.SessionAuthConfig;
import dev.nquangit.corestra.session.SessionManager;
import dev.nquangit.corestra.session.SessionProfile;
import dev.nquangit.corestra.session.SessionProfileRepository;
import dev.nquangit.corestra.session.SessionSchedulerConfig;
import dev.nquangit.corestra.session.SessionScope;
import dev.nquangit.corestra.session.SessionState;
import dev.nquangit.corestra.shadow.ShadowConfig;
import dev.nquangit.corestra.shadow.ShadowEngine;
import dev.nquangit.corestra.shadow.ShadowPreparer;
import dev.nquangit.corestra.shadow.ShadowRequest;
import dev.nquangit.corestra.shadow.ShadowStore;
import dev.nquangit.corestra.variable.RenderMode;
import dev.nquangit.corestra.variable.TemplateRenderer;
import dev.nquangit.corestra.variable.VariableResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static dev.nquangit.corestra.integration.ManualTestMessages.factory;
import static dev.nquangit.corestra.integration.ManualTestMessages.response;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Requests captured from Alice with her CSRF token, sent as Bob by Access Testing, races and Shadow replay. */
@ResourceLock("MontoyaObjectFactory")
class CsrfAccessTest {
    private static final String FORM = "Content-Type: application/x-www-form-urlencoded";
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC);
    private final List<HttpRequest> sent = Collections.synchronizedList(new ArrayList<>());
    private final InMemoryAccessRepository access = new InMemoryAccessRepository();
    private final SessionProfileRepository profiles = new SessionProfileRepository();
    private final CorestraLog log = new CorestraLog();
    private final List<FlowDefinition> teardowns = new ArrayList<>();
    private volatile Function<HttpRequest, HttpResponse> server = request -> status(403, "");
    private MontoyaObjectFactory previous;
    private SessionManager manager;
    private AuthManager auth;
    private SingleAccessTestRunner runner;
    private AccessTargetRequestPreparer racePreparer;

    @BeforeEach
    void setup() {
        previous = ObjectFactoryLocator.FACTORY;
        ObjectFactoryLocator.FACTORY = factory();
        CorestraLog.install(log);
        provider(true, cookieRule());
        for (String user : List.of("alice", "bob")) actor(new AuthProfile(user, user, "user", "shop", Map.of(),
                new AuthState(Map.of("sid", user), Map.of(), Map.of(), 900_000, 100), true));
        actor(AuthProfile.anonymous("anonymous", "Anonymous - Shop", "shop"));
        access.saveAuthProfile(new AuthProfile("manual", "Manual", "user", "", Map.of(),
                new AuthState(Map.of(), Map.of("Authorization", "Bearer m"), Map.of(), 0, 0), true));

        ExtractionService extraction = new ExtractionService();
        InjectionService injection = new InjectionService();
        auth = new AuthManager(access, (flowId, actor, provider, env, purpose, mode) -> AuthFlowRunResult.executed(
                true, "ok", 200, Map.of("sid", actor.id()), "HTTP/1.1 200 OK\r\n\r\n", List.of()), new AuthRuleEvaluator(), CLOCK);
        manager = new SessionManager(profiles, List::of, new FlowEngine(extraction, injection, request -> {
            throw new AssertionError("no standalone login");
        }), extraction, CLOCK, access, auth, new AuthInjectionRuleRenderer());
        TemplateRenderer templates = new TemplateRenderer(new VariableResolver(key -> Optional.empty()));
        AtomicInteger ids = new AtomicInteger();
        var teardown = new TeardownFlowRunner(() -> teardowns, extraction, injection, this::send, new StoredRequestHttpRequestAdapter(),
                new RedactionService(), CLOCK, auth);
        runner = new SingleAccessTestRunner(new AccessRequestTemplateRenderer(templates), new AccessScopedVariableStoreFactory(), this::send,
                new BasicResultEvaluator(), new RedactionService(), new ManualAuthApplier(templates), new StoredRequestHttpRequestAdapter(),
                prefix -> prefix + "-" + ids.incrementAndGet(), auth, null, teardown);
        runner.useCsrf(manager.csrf());
        racePreparer = new AccessTargetRequestPreparer(new AccessRequestTemplateRenderer(templates), new AccessScopedVariableStoreFactory(),
                new ManualAuthApplier(templates), new StoredRequestHttpRequestAdapter());
        racePreparer.useCsrf(manager.csrf());
    }

    @AfterEach
    void cleanup() {
        CorestraLog.install(null);
        ObjectFactoryLocator.FACTORY = previous;
    }

    @Test
    void bobsOwnTokenReplacesTheCapturedOneAndADenialIsProven() {
        knows("bob", "bobs");
        AccessTestResult row = run("bob", ExpectedResult.DENY, form("_token=alices&amount=10"));

        assertEquals("_token=bobs&amount=10", sent.getLast().bodyToString());
        assertEquals("sid=bob", sent.getLast().headerValue("Cookie"));
        assertEquals(Verdict.OK, row.verdict(), row.reason());
        assertTrue(csrfLog(CorestraLog.Level.INFO).getFirst().message().startsWith("CSRF token replaced: _token from /form"));
    }

    @Test
    void aDenialWithTheCapturedTokenIsNotProven() {
        AccessTestResult row = run("bob", ExpectedResult.DENY, form("_token=alices&amount=10"));

        assertEquals("_token=alices&amount=10", sent.getLast().bodyToString(), "nothing is invented");
        assertEquals(1, sent.size(), "Corestra opens no page by itself");
        assertEquals(Verdict.REVIEW, row.verdict());
        assertEquals("Refused, but not proven: HTTP 403 may be the CSRF check, because the request still has the captured _token; "
                + "_token: no token seen yet on api.test; open the page that has it with this session first "
                + "(Denied as expected with status 403). A deny indicator for the text of a real access refusal also settles it", row.reason());
    }

    @ParameterizedTest
    @CsvSource({"400, REVIEW", "403, REVIEW", "419, REVIEW", "401, OK", "404, OK", "200, SUSPICIOUS"})
    void onlyAStatusThatCanBeACsrfRefusalIsDoubted(int status, Verdict verdict) {
        server = request -> status(status, "");
        AccessTestResult row = run("bob", ExpectedResult.DENY, form("_token=alices"));
        // 400 and 419 were Review before, for a reason of their own.
        assertEquals(verdict, row.verdict(), row.reason());
    }

    @Test
    void theOwnersRefusalIsNotCalledSuspiciousWhileItsTokenIsOld() {
        assertEquals(Verdict.REVIEW, run("alice", ExpectedResult.ALLOW, form("_token=of-an-old-login")).verdict());
        knows("alice", "fresh");
        assertEquals(Verdict.SUSPICIOUS, run("alice", ExpectedResult.ALLOW, form("_token=of-an-old-login")).verdict());
    }

    @Test
    void withTheSwitchOffTheDenialIsStillNotProvenAndTheReasonNamesTheSwitch() {
        provider(false, cookieRule());
        AccessTestResult row = run("bob", ExpectedResult.DENY, request("POST", "/pay", "{}", "Content-Type: application/json", "X-CSRF-Token: alices"));

        assertEquals("alices", sent.getLast().headerValue("X-CSRF-Token"));
        assertEquals(Verdict.REVIEW, row.verdict());
        assertTrue(row.reason().contains("still has the captured X-CSRF-Token; switch on \"Keep CSRF tokens fresh\" of Auth Provider 'Shop'"), row.reason());
    }

    @ParameterizedTest
    @CsvSource({"anonymous, Anonymous", "manual, a manual user"})
    void anActorWithoutTokensSaysSo(String actor, String who) {
        AccessTestResult row = run(actor, ExpectedResult.DENY, form("_token=alices"));
        assertEquals(Verdict.REVIEW, row.verdict());
        assertTrue(row.reason().contains("Corestra keeps no CSRF tokens for " + who), row.reason());
    }

    @Test
    void aDenyIndicatorThatMatchesTheAnswerIsProof() {
        access.saveEvaluationProfile(evaluation(IndicatorType.BODY_CONTAINS, "not the owner"));
        server = request -> status(403, "you are not the owner");
        assertEquals(Verdict.OK, run("bob", ExpectedResult.DENY, form("_token=alices")).verdict());
        for (IndicatorType weak : List.of(IndicatorType.STATUS_CODE_IN, IndicatorType.BODY_NOT_CONTAINS)) {
            access.saveEvaluationProfile(evaluation(weak, "403"));
            assertEquals(Verdict.REVIEW, run("bob", ExpectedResult.DENY, form("_token=alices")).verdict(), weak.name());
        }
    }

    @Test
    void readingNeedsNoTokenUnlessItIsInTheLink() {
        assertEquals(Verdict.OK, run("bob", ExpectedResult.DENY, request("GET", "/orders", "", "X-CSRF-Token: alices")).verdict());
        assertEquals(Verdict.REVIEW, run("bob", ExpectedResult.DENY, request("GET", "/delete?_token=alices", "")).verdict());
    }

    @Test
    void aValueAPlaceholderOrARuleWroteStays() {
        knows("bob", "bobs");
        provider(true, cookieRule(), new AuthInjectionRule("csrf", "CSRF", true, AuthInjectionLocation.HEADER, "X-CSRF-Token", "ruled",
                AuthInjectionMode.OVERRIDE));
        AccessTestResult row = run("bob", ExpectedResult.DENY, request("POST", "/pay?_token={{env.mine}}", "", "X-CSRF-Token: alices"));

        assertEquals("/pay?_token=typed", sent.getLast().path());
        assertEquals("ruled", sent.getLast().headerValue("X-CSRF-Token"));
        assertEquals(Verdict.OK, row.verdict(), row.reason());
    }

    @Test
    void aJsonBodyWithUnquotedPlaceholdersIsFitted() {
        knows("bob", "bobs");
        run("bob", ExpectedResult.DENY, request("POST", "/pay", "{\"amount\":{{env.amount}},\"_token\":\"alices\"}", "Content-Type: application/json"));
        assertEquals("{\"amount\":5,\"_token\":\"bobs\"}", sent.getLast().bodyToString());
    }

    @Test
    void anUploadKeepsItsBytes() {
        knows("bob", "bobs");
        byte[] file = {(byte) 0x89, 'P', 'N', 'G', 0, (byte) 0xff, (byte) 0xe1, (byte) 0xbb};
        String wire = "--b\r\nContent-Disposition: form-data; name=\"_token\"\r\n\r\n%s\r\n--b\r\nContent-Disposition: form-data; name=\"f\"; "
                + "filename=\"a.png\"\r\n\r\n" + new String(file, StandardCharsets.ISO_8859_1) + "\r\n--b--\r\n";
        byte[] raw = wire.formatted("alices").getBytes(StandardCharsets.ISO_8859_1);
        StoredRequestTemplate upload = new StoredRequestTemplate("POST", "https", "api.test", 443, "/up", List.of("Host: api.test",
                "Content-Type: multipart/form-data; boundary=b"), new String(raw, StandardCharsets.ISO_8859_1), null, raw);
        run("bob", ExpectedResult.DENY, upload);
        assertEquals(wire.formatted("bobs"), new String(sent.getLast().body().getBytes(), StandardCharsets.ISO_8859_1));
    }

    @Test
    void theCookieOfTheCapturedUserGoesWithTheTokenButOneTheProviderWritesStays() {
        learn("bob", List.of("Content-Type: text/html", "Set-Cookie: csrftoken=bobs-cookie"), "<input name=csrfmiddlewaretoken value=bobs>");
        var pay = request("POST", "/pay", "csrfmiddlewaretoken=alices", FORM, "Cookie: csrftoken=alices-cookie");
        run("bob", ExpectedResult.DENY, pay);
        assertEquals(Map.of("csrftoken", "bobs-cookie", "sid", "bob"),
                dev.nquangit.corestra.http.csrf.CsrfTokens.cookies(List.of("Cookie: " + sent.getLast().headerValue("Cookie"))));

        provider(true, cookieRule(), new AuthInjectionRule("c", "C", true, AuthInjectionLocation.COOKIE, "csrftoken", "ruled", AuthInjectionMode.OVERRIDE));
        run("bob", ExpectedResult.DENY, pay);
        assertTrue(sent.getLast().headerValue("Cookie").contains("csrftoken=ruled"), sent.getLast().headerValue("Cookie"));
    }

    @Test
    void theStepBeforeInAFlowTargetBringsTheToken() {
        server = request -> request.path().equals("/form") ? page("from-" + request.headerValue("Cookie")) : status(403, "");
        FlowDefinition flow = flow("pay", step("form", request("GET", "/form", "")), step("target", form("_token=alices")));
        access.saveFlowTarget(new AccessFlowTarget("ft", "Pay", flow, flow.id(), flow.name(), "", "target", true, List.of()));

        var row = runner.run(row("bob", AccessTargetType.FLOW_TARGET, "ft", ExpectedResult.DENY, TeardownConfig.none()), access.snapshot(),
                Map.of(), Map.of(), Map.of(), RenderMode.STRICT).result();

        assertEquals("_token=from-sid%3Dbob", sent.getLast().bodyToString());
        assertEquals(Verdict.OK, row.verdict(), row.reason());
    }

    @Test
    void aFlowTargetWhosePageBroughtNoTokenIsNotProven() {
        FlowDefinition flow = flow("pay", step("target", form("_token=alices")));
        access.saveFlowTarget(new AccessFlowTarget("ft", "Pay", flow, flow.id(), flow.name(), "", "target", true, List.of()));
        var row = runner.run(row("bob", AccessTargetType.FLOW_TARGET, "ft", ExpectedResult.DENY, TeardownConfig.none()), access.snapshot(),
                Map.of(), Map.of(), Map.of(), RenderMode.STRICT).result();
        assertEquals(Verdict.REVIEW, row.verdict());
        assertTrue(row.reason().contains("captured _token"), row.reason());
    }

    @Test
    void theCleanupAlsoSendsTheActorsOwnToken() {
        knows("bob", "bobs");
        server = request -> status(200, "");
        teardowns.add(flow("undo", step("undo", request("POST", "/undo", "_token=alices", FORM))));
        template(request("POST", "/pay", "_token=alices", FORM));
        runner.run(row("bob", AccessTargetType.REQUEST_TEMPLATE, "t", ExpectedResult.ALLOW, new TeardownConfig(TeardownMode.RUN_FLOW, "undo",
                TeardownAuthBinding.TARGET_ACTOR, "", true, true, true)), access.snapshot(), Map.of(), Map.of(), Map.of(), RenderMode.STRICT);

        assertEquals(List.of("/pay", "/undo"), sent.stream().map(HttpRequest::path).toList());
        assertEquals("_token=bobs", sent.getLast().bodyToString());
    }

    @Test
    void theAnswerOfOneRowBringsTheTokenOfTheNextForTheSameActorOnly() {
        server = request -> page("next-of-" + request.headerValue("Cookie").replace("sid=", ""));
        run("bob", ExpectedResult.ALLOW, request("GET", "/form", ""));
        server = request -> status(403, "");
        run("bob", ExpectedResult.DENY, form("_token=alices"));
        assertEquals("_token=next-of-bob", sent.getLast().bodyToString());
        run("alice", ExpectedResult.DENY, form("_token=old"));
        assertEquals("_token=old", sent.getLast().bodyToString(), "Bob's token never goes to Alice");
    }

    @Test
    void aLoginMadeByAccessTestingDropsTheTokensOfTheLoginBefore() {
        knows("bob", "of-the-old-login");
        login("bob");
        AccessTestResult row = run("bob", ExpectedResult.DENY, form("_token=alices"));
        assertEquals("_token=alices", sent.getLast().bodyToString());
        assertEquals(Verdict.REVIEW, row.verdict());
    }

    @Test
    void anAnswerThatArrivesAfterANewLoginIsNotRemembered() {
        server = request -> {
            login("bob");
            return page("late");
        };
        run("bob", ExpectedResult.ALLOW, request("GET", "/form", ""));
        server = request -> status(403, "");
        run("bob", ExpectedResult.DENY, form("_token=alices"));
        assertEquals("_token=alices", sent.getLast().bodyToString());
    }

    @Test
    void aTokenAlreadySentOnceIsSaidInTheWarnings() {
        knows("bob", "bobs");
        assertTrue(run("bob", ExpectedResult.DENY, form("_token=alices")).warnings().isEmpty());
        AccessTestResult second = run("bob", ExpectedResult.DENY, form("_token=alices"));
        assertEquals(Verdict.OK, second.verdict(), second.reason());
        assertEquals(List.of("The actor's own _token was already sent once: if the app takes a token only once, HTTP 403 may be its CSRF check; "
                + "open the page that has the token again and rerun"), second.warnings());
    }

    @Test
    void aPreviewUsesUpAndLogsNothing() {
        knows("bob", "bobs");
        var preview = racePreparer.prepare(template(form("_token=alices")), access.authProfile("bob").orElseThrow(), access.authProvider("shop").orElseThrow(),
                null, Map.of(), Map.of(), Map.of(), RenderMode.STRICT, List.of());
        assertTrue(preview.rawRequest().endsWith("_token=bobs"), preview.rawRequest());
        assertTrue(csrfLog(CorestraLog.Level.INFO).isEmpty());
        assertTrue(run("bob", ExpectedResult.DENY, form("_token=alices")).warnings().isEmpty(), "still unsent");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aRaceWhoseWorkersWereAllRefusedWithTheCapturedTokenIsNotOk(boolean limited) {
        template(form("_token=alices"));
        access.saveTestCase(row("bob", AccessTargetType.REQUEST_TEMPLATE, "t", ExpectedResult.DENY, TeardownConfig.none()));
        RaceRunResult unproven = race(limited);
        assertEquals(Verdict.REVIEW, unproven.verdict());
        String reason = access.results().stream().filter(result -> result.id().equals(unproven.resultId())).findFirst().orElseThrow().reason();
        assertTrue(reason.contains("captured _token") || !limited, reason);

        knows("bob", "bobs");
        assertEquals(Verdict.OK, race(limited).verdict());
        assertEquals("_token=bobs", sent.getLast().bodyToString());
    }

    @Test
    void shadowSendsTheActorsTokenAndSaysWhenARefusalMayBeCsrf() throws Exception {
        ShadowStore store = new ShadowStore();
        ShadowPreparer preparer = new ShadowPreparer(access, id -> auth.ensureAuth(id, "", Map.of(), RenderMode.STRICT), new InjectionService(),
                new AuthInjectionRuleRenderer(), manager.csrf());
        List<String> bodies = Collections.synchronizedList(new ArrayList<>());
        byte[] refused = "HTTP/1.1 403 Forbidden\r\nContent-Type: text/html\r\n\r\n<input name=_token value=bobs>".getBytes(StandardCharsets.ISO_8859_1);
        ShadowConfig config = new ShadowConfig(true, List.of("bob"), null, null, null, null, null, null, List.of(), 0, 10, 1, 0);
        try (ShadowEngine engine = new ShadowEngine(() -> config, preparer, request -> { bodies.add(request.body()); return refused; }, store,
                id -> id, CLOCK, ms -> { })) {
            ShadowRequest original = ShadowRequest.parse(true, "api.test", 443, ("POST /pay HTTP/1.1\r\nHost: api.test\r\nCookie: sid=alice\r\n"
                    + FORM + "\r\nContent-Length: 13\r\n\r\n_token=alices").getBytes(StandardCharsets.ISO_8859_1));
            ShadowStore.Result first = replay(engine, store, original), second = replay(engine, store, original);

            assertEquals(List.of("_token=alices", "_token=bobs"), bodies);
            assertTrue(first.refusal().startsWith("HTTP 403 may be the CSRF check, not access control, because the request still has the captured _token"), first.refusal());
            assertNull(second.refusal());
        }
    }

    private static ShadowStore.Result replay(ShadowEngine engine, ShadowStore store, ShadowRequest original) throws InterruptedException {
        int before = store.rows().size();
        engine.submit(original, "HTTP/1.1 200 OK\r\n\r\nok".getBytes(StandardCharsets.ISO_8859_1));
        for (long until = System.currentTimeMillis() + 5_000; System.currentTimeMillis() < until; Thread.sleep(5)) {
            if (store.rows().size() <= before) continue;
            ShadowStore.Result result = store.rows().stream().max(java.util.Comparator.comparingLong(ShadowStore.Row::id)).orElseThrow().results().get("bob");
            if (result.marker() != ShadowStore.Marker.PENDING) return result;
        }
        throw new AssertionError("no replay");
    }

    private RaceRunResult race(boolean limited) {
        ExecutorService workers = Executors.newFixedThreadPool(4);
        AtomicInteger ids = new AtomicInteger();
        try {
            return new RaceRunner(access, racePreparer, new StoredRequestHttpRequestAdapter(), this::send, new BasicResultEvaluator(),
                    new RedactionService(), prefix -> prefix + "-" + ids.incrementAndGet(), (SingleAccessTestRunner) null, null,
                    null, CLOCK, workers).run(new RaceRunConfig("case", 2, 1, true, 0L, 0L, 10_000L, RaceScenarioMode.REUSE_SINGLE_SCENARIO,
                    RaceAuthMode.ENSURE_AUTH_BEFORE_GATE, false, false, false, false).withMaxSuccesses(limited ? 1 : -1),
                    Map.of(), Map.of(), RenderMode.STRICT);
        } finally {
            workers.shutdownNow();
        }
    }

    /** As Access Testing does it, without the Session Handler. */
    private void login(String user) {
        assertFalse(auth.run(user, dev.nquangit.corestra.auth.runtime.AuthFlowPurpose.LOGIN).failed());
    }

    /** As if {@code user} had opened /form in the browser or Repeater. */
    private void knows(String user, String token) {
        learn(user, List.of("Content-Type: text/html"), "<input name=_token value=" + token + "><input name=X-CSRF-Token value=" + token + ">");
    }

    private void learn(String user, List<String> headers, String body) {
        manager.csrf().learn(user, 0, "api.test", "/form", List.of(), headers, body);
    }

    private AccessTestResult run(String actor, ExpectedResult expected, StoredRequestTemplate request) {
        template(request);
        var result = runner.run(row(actor, AccessTargetType.REQUEST_TEMPLATE, "t", expected, TeardownConfig.none()), access.snapshot(),
                Map.of("mine", "typed", "amount", "5"), Map.of(), Map.of(), RenderMode.STRICT);
        assertFalse(result.result().runStatus() == RunStatus.INVALID, result.result().reason());
        return result.result();
    }

    private AccessRequestTemplate template(StoredRequestTemplate request) {
        AccessRequestTemplate template = new AccessRequestTemplate("t", "Pay", request, Set.of(), OperationMetadata.unknown(), "", "", "", true);
        access.saveTemplate(template);
        return template;
    }

    private AccessTestCase row(String actor, AccessTargetType type, String target, ExpectedResult expected, TeardownConfig teardown) {
        boolean flow = type == AccessTargetType.FLOW_TARGET;
        return new AccessTestCase("case", "Row", type, flow ? "" : target, flow ? target : "", "", flow ? "target" : "", SetupConfig.none(),
                new TargetBinding(actor, "", "", ""), expected, access.snapshot().evaluationProfiles().isEmpty() ? "" : "eval", List.of(), List.of(),
                teardown, true, RunStatus.PENDING, 0L);
    }

    private static EvaluationProfile evaluation(IndicatorType type, String value) {
        String expected = type == IndicatorType.BODY_NOT_CONTAINS ? "balance" : value;
        return new EvaluationProfile("eval", "Eval", true, List.of(), List.of(new ResponseIndicator("i", "i", true, type, "", expected)), List.of(), List.of());
    }

    private void provider(boolean csrf, AuthInjectionRule... rules) {
        access.saveAuthProvider(new AuthProvider("shop", "Shop", "", true, "login", "", "", List.of(rules), List.of(), List.of(), null, null)
                .withCsrf(new CsrfFields(csrf, CsrfFields.COMMON)));
    }

    private static AuthInjectionRule cookieRule() {
        return new AuthInjectionRule("cookie", "Cookie", true, AuthInjectionLocation.COOKIE, "sid", "{{auth.sid}}", AuthInjectionMode.OVERRIDE);
    }

    private void actor(AuthProfile profile) {
        access.saveAuthProfile(profile);
        profiles.saveProfile(new SessionProfile(profile.id(), profile.name(), false, false, SessionScope.custom(List.of()), profile.id(),
                SessionAuthConfig.defaults(), SessionSchedulerConfig.disabled(), SessionState.empty(), List.of(), List.of()));
    }

    private HttpResponse send(HttpRequest request) {
        sent.add(request);
        return server.apply(request);
    }

    private static HttpResponse status(int code, String body) {
        return response("HTTP/1.1 " + code + " X\r\nContent-Type: text/plain\r\n\r\n" + body);
    }

    private static HttpResponse page(String token) {
        return response("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n<form action=/pay method=post><input name=_token value='" + token + "'></form>");
    }

    private static StoredRequestTemplate form(String body) {
        return request("POST", "/pay", body, FORM, "Cookie: sid=alice");
    }

    private static StoredRequestTemplate request(String method, String path, String body, String... headers) {
        List<String> lines = new ArrayList<>(List.of("Host: api.test"));
        lines.addAll(List.of(headers));
        return new StoredRequestTemplate(method, "https", "api.test", 443, path, lines, body);
    }

    private static FlowStep step(String id, StoredRequestTemplate request) {
        return new FlowStep(id, id, true, "", request, List.of(), List.<InjectRule>of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
    }

    private static FlowDefinition flow(String id, FlowStep... steps) {
        return new FlowDefinition(id, id, "", true, List.of(steps), null, null, null);
    }

    private List<CorestraLog.Entry> csrfLog(CorestraLog.Level level) {
        return log.snapshot().stream().filter(entry -> entry.level() == level && entry.message().contains("CSRF")).toList();
    }
}
