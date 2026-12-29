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
import dev.nquangit.corestra.access.postcheck.PostCheckAssertion;
import dev.nquangit.corestra.access.postcheck.PostCheckAssertionType;
import dev.nquangit.corestra.access.postcheck.PostCheckAuthBinding;
import dev.nquangit.corestra.access.postcheck.PostCheckRequest;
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
    /** Every login is later than the one before. */
    private static final Clock LATER = new Clock() {
        private final java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong(1_000);
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(now.incrementAndGet()); }
    };
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC);
    private final List<HttpRequest> sent = Collections.synchronizedList(new ArrayList<>());
    private final InMemoryAccessRepository access = new InMemoryAccessRepository();
    private final SessionProfileRepository profiles = new SessionProfileRepository();
    private final CorestraLog log = new CorestraLog();
    private final List<FlowDefinition> teardowns = new ArrayList<>();
    private static final InjectionService.MutableHttpRequest PLAIN = new InjectionService.MutableHttpRequest("GET /form HTTP/1.1", List.of(), "");
    private volatile String newSid;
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
                true, "ok", 200, Map.of("sid", newSid == null ? actor.id() : newSid), "HTTP/1.1 200 OK\r\n\r\n", List.of()), new AuthRuleEvaluator(), LATER);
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
                + "no token seen on api.test since this user's last login; open the page that has it with this session first "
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
    void aLoginWhileAFlowTargetRunsProvesNothingAndItsPagesTeachNothing() {
        server = request -> {
            if (request.path().equals("/first")) { newSid = "second"; login("bob"); }
            return request.path().equals("/pay") ? status(403, "") : page("from-" + request.headerValue("Cookie"));
        };
        FlowDefinition flow = flow("pay", step("first", request("GET", "/first", "")), step("form", request("GET", "/form", "")), step("target", form("_token=alices")));
        access.saveFlowTarget(new AccessFlowTarget("ft", "Pay", flow, flow.id(), flow.name(), "", "target", true, List.of()));
        var row = runner.run(row("bob", AccessTargetType.FLOW_TARGET, "ft", ExpectedResult.DENY, TeardownConfig.none()), access.snapshot(),
                Map.of(), Map.of(), Map.of(), RenderMode.STRICT).result();
        assertEquals(Verdict.REVIEW, row.verdict());
        assertTrue(row.reason().contains("this user was logged in again while this ran"), row.reason());

        assertEquals(Verdict.REVIEW, run("bob", ExpectedResult.DENY, form("_token=alices")).verdict());
        assertEquals("_token=alices", sent.getLast().bodyToString(), "the page of the old session taught nothing");
    }

    @Test
    void aPostCheckOfARowThatALoginOvertookTeachesNothing() {
        access.saveTemplate(new AccessRequestTemplate("page", "Page", request("GET", "/form", ""), Set.of(), OperationMetadata.unknown(), "", "", "", true));
        template(form("_token=alices"));
        auth.ensureAuth("bob", "", Map.of(), RenderMode.STRICT);
        server = request -> {
            if (request.path().equals("/form")) return page("of-" + request.headerValue("Cookie"));
            if (newSid == null) { newSid = "second"; login("bob"); }
            return status(403, "");
        };
        AccessTestCase plain = row("bob", AccessTargetType.REQUEST_TEMPLATE, "t", ExpectedResult.DENY, TeardownConfig.none());
        var check = new PostCheckRequest("p", "Page", true, "page", "", PostCheckAuthBinding.TARGET_ACTOR, "", "", List.of());
        runner.run(new AccessTestCase(plain.id(), plain.name(), plain.targetType(), plain.templateId(), "", "", "", plain.setup(), plain.target(),
                plain.expected(), "", List.of(), List.of(check), TeardownConfig.none(), true, RunStatus.PENDING, 0L), access.snapshot(), Map.of(), Map.of(), Map.of(),
                RenderMode.STRICT);
        assertTrue(sent.getLast().headerValue("Cookie").contains("sid=bob"), "the check still runs in the row's session");

        assertEquals(Verdict.REVIEW, run("bob", ExpectedResult.DENY, form("_token=alices")).verdict());
        assertEquals("_token=alices", sent.getLast().bodyToString());
    }

    @Test
    void aValidationThatBringsAnotherSessionDropsTheTokensAndOneThatDoesNotKeepsThem() {
        access.saveAuthProvider(new AuthProvider("shop", "Shop", "", true, "login", "", "validate", List.of(cookieRule()), List.of(), List.of(), null, null)
                .withCsrf(new CsrfFields(true, CsrfFields.COMMON)));
        knows("bob", "bobs");
        for (String sid : List.of("bob", "other")) {
            newSid = sid;
            assertFalse(auth.run("bob", dev.nquangit.corestra.auth.runtime.AuthFlowPurpose.VALIDATE).failed());
            run("bob", ExpectedResult.DENY, form("_token=alices"));
            assertEquals(sid.equals("bob") ? "_token=bobs" : "_token=alices", sent.getLast().bodyToString());
        }
    }

    @Test
    void aCapturedTokenThatRepeaterSentAndThePageRepeatedIsNotTheActors() {
        var asBob = new InjectionService.MutableHttpRequest("POST /pay HTTP/1.1", List.of(FORM), "_token=alices");
        for (int twice = 0; twice < 2; twice++) {
            manager.csrf().learn("bob", 0, manager.csrf().epoch("bob"), "api.test", "/pay", asBob, List.of("Content-Type: text/html"),
                    "<form><input name=_token value=alices></form>");
        }
        manager.csrf().learn("bob", 0, manager.csrf().epoch("bob"), "api.test", "/pay", new InjectionService.MutableHttpRequest("GET /pay HTTP/1.1",
                List.of("Cookie: csrftoken=alices-cookie"), ""), List.of("Set-Cookie: csrftoken=alices-cookie"), "");
        for (String token : List.of("alices", "alices-cookie")) {
            assertEquals(Verdict.REVIEW, run("bob", ExpectedResult.DENY, form("_token=" + token)).verdict(), token);
        }

        knows("bob", "alices"); // now a page showed it by itself
        assertEquals(Verdict.OK, run("bob", ExpectedResult.DENY, form("_token=alices")).verdict());
    }

    @Test
    void anEchoedTokenStaysOneWhenItReplacedAnotherCapturedToken() {
        manager.csrf().learn("bob", 0, manager.csrf().epoch("bob"), "api.test", "/pay", new InjectionService.MutableHttpRequest("POST /pay HTTP/1.1",
                List.of(FORM), "_token=alices1"), List.of("Content-Type: text/html"), "<input name=_token value=alices1>");
        server = request -> response("HTTP/1.1 403 X\r\nContent-Type: text/html\r\n\r\n<input name=_token value=alices1>");
        for (int run = 0; run < 3; run++) assertEquals(Verdict.REVIEW, run("bob", ExpectedResult.DENY, form("_token=alices2")).verdict(), "run " + run);
    }

    @Test
    void aPageThatShowsTheTokenOfTheBrowsersCookieGivesItToTheActor() {
        manager.csrf().learn("bob", 0, manager.csrf().epoch("bob"), "api.test", "/form", new InjectionService.MutableHttpRequest("GET /form HTTP/1.1",
                List.of("Cookie: XSRF-TOKEN=bobx"), ""), List.of("Content-Type: text/html"), "<input name=_token value=bobx>");
        AccessTestResult row = run("bob", ExpectedResult.DENY, request("POST", "/pay", "_token=alices", FORM, "Cookie: XSRF-TOKEN=alices"));
        assertEquals(Verdict.OK, row.verdict(), row.reason());
        assertEquals("_token=bobx", sent.getLast().bodyToString());
    }

    @Test
    void theActorsOwnTokenWrittenByARuleIsLearnedFromItsPage() {
        provider(true, cookieRule(), new AuthInjectionRule("h", "H", true, AuthInjectionLocation.HEADER, "X-CSRF-Token", "bobs", AuthInjectionMode.OVERRIDE));
        server = request -> page("bobs");
        run("bob", ExpectedResult.ALLOW, request("GET", "/form", ""));
        run("bob", ExpectedResult.DENY, form("_token=alices"));
        assertEquals("_token=bobs", sent.getLast().bodyToString());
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
        assertEquals(List.of("HTTP 403 may be the CSRF check: this user's _token was already sent once, and some apps take a token only once; "
                + "open the page that has it again and rerun"), second.warnings());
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

    /** Else a rerun of a row that found a bug reads OK, and Retest says "Fixed". */
    @ParameterizedTest
    @CsvSource({"200, /pay, REVIEW", "302, /pay, REVIEW", "403, /pay, OK", "200, /pay?x=1, REVIEW", "200, /other, OK"})
    void aTokenThisPathAlreadyTookProvesNothingWhenRefused(int first, String path, Verdict verdict) {
        knows("bob", "bobs");
        server = request -> status(first, "");
        run("bob", ExpectedResult.DENY, form("_token=alices"));
        server = request -> status(403, "");
        AccessTestResult row = run("bob", ExpectedResult.DENY, request("POST", path, "_token=alices", FORM));
        assertEquals(verdict, row.verdict(), row.reason());
        assertEquals(verdict == Verdict.REVIEW, row.reason().contains("because this path already took this user's _token once"), row.reason());
        assertEquals(verdict == Verdict.OK ? 1 : 0, row.warnings().size());
    }

    /** method path status, then /pay again with 403. */
    @ParameterizedTest
    @CsvSource({"POST /pay 200;POST /admin 302, REVIEW", "POST /admin 302;POST /pay 200, REVIEW", "GET /list 200;POST /pay 200, REVIEW",
            "GET /pay 200, OK", "POST /pay 200;POST /admin 200, OK"})
    void aUsedTokenIsRememberedWhateverElseWasSentWithIt(String before, Verdict verdict) {
        knows("bob", "bobs");
        for (String step : before.split(";")) {
            String[] parts = step.split(" ");
            server = request -> status(Integer.parseInt(parts[2]), "");
            run("bob", ExpectedResult.DENY, parts[0].equals("GET") ? request("GET", parts[1], "", "X-CSRF-Token: alices") : request("POST", parts[1], "_token=alices", FORM));
        }
        server = request -> status(403, "");
        AccessTestResult row = run("bob", ExpectedResult.DENY, form("_token=alices"));
        assertEquals("_token=bobs", sent.getLast().bodyToString());
        assertEquals(verdict, row.verdict(), row.reason());
    }

    @ParameterizedTest
    @CsvSource({"anonymous, true", "anonymous, false", "bob, false"})
    void aFieldOnlyTheProviderNamesIsKnownForEveryActorOfIt(String actor, boolean on) {
        access.saveAuthProvider(access.authProvider("shop").orElseThrow().withCsrf(new CsrfFields(on, List.of("my_csrf", "token"))));
        for (String field : List.of("my_csrf", "token")) {
            AccessTestResult row = run(actor, ExpectedResult.DENY, form(field + "=alices"));
            assertEquals(field + "=alices", sent.getLast().bodyToString());
            assertEquals(Verdict.REVIEW, row.verdict(), field);
        }
    }

    @Test
    void aGuessThatWorkedTwiceHereIsNoLongerAGuess() {
        learn("bob", List.of("Content-Type: text/html", "Set-Cookie: csrftoken=c1; Path=/"), "<form action=/comment><input name=_token value=other></form>");
        server = request -> status(200, "");
        for (int i = 0; i < 2; i++) run("bob", ExpectedResult.ALLOW, form("_token=alices"));
        server = request -> status(403, "");
        assertEquals(Verdict.OK, run("bob", ExpectedResult.DENY, form("_token=alices")).verdict());
    }

    @Test
    void aCookieTheAnswerOnlyRepeatsIsNotTheActors() {
        server = request -> response("HTTP/1.1 403 X\r\nSet-Cookie: csrftoken=alices%3D\r\n\r\n");
        for (int i = 0; i < 2; i++) assertEquals(Verdict.REVIEW, run("bob", ExpectedResult.DENY,
                request("POST", "/pay", "csrfmiddlewaretoken=masked", FORM, "Cookie: sid=alice; csrftoken=alices%3D")).verdict());
    }

    @Test
    void aTokenTakenTwiceIsNoOneTimeToken() {
        knows("bob", "bobs");
        server = request -> status(200, "");
        for (int i = 0; i < 2; i++) run("bob", ExpectedResult.ALLOW, form("_token=alices"));
        server = request -> status(403, "");
        assertEquals(List.of(), run("bob", ExpectedResult.DENY, form("_token=alices")).warnings());
    }

    @Test
    void aPathWithASpaceIsSentWhole() {
        knows("bob", "bobs");
        Function<String, String> line = path -> racePreparer.prepare(template(request("DELETE", path, "")), access.authProfile("bob").orElseThrow(),
                access.authProvider("shop").orElseThrow(), null, Map.of("mine", "2025"), Map.of(), Map.of(), RenderMode.STRICT, List.of())
                .rawRequest().lines().findFirst().orElseThrow();
        assertEquals("DELETE /files/report 2025.pdf HTTP/1.1", line.apply("/files/report {{env.mine}}.pdf"));
        assertEquals("DELETE /files/a%20b.pdf?_token=bobs HTTP/1.1", line.apply("/files/a b.pdf?_token=alices"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Content-Type: text/html\r\n\r\n<form action=/pay><input name=_token value=alices></form>",
            "Set-Cookie: XSRF-TOKEN=alices\r\nX-CSRF-Token: alices\r\n\r\n"})
    void aPageThatOnlyRepeatsTheCapturedTokenGivesTheActorNone(String answer) {
        server = request -> response("HTTP/1.1 403 X\r\n" + answer);
        for (int i = 0; i < 2; i++) for (String body : List.of(FORM, "X-CSRF-Token: alices"))
            assertEquals(Verdict.REVIEW, run("bob", ExpectedResult.DENY, request("POST", "/pay", "_token=alices", FORM, body)).verdict());
    }

    @Test
    void aTokenOfAnotherFormIsAGuessAndProvesNothing() {
        learn("bob", List.of("Content-Type: text/html"), "<form action=/comment><input name=_token value=other></form>");
        AccessTestResult row = run("bob", ExpectedResult.DENY, form("_token=alices"));
        assertEquals("_token=other", sent.getLast().bodyToString());
        assertEquals(Verdict.REVIEW, row.verdict());
        assertTrue(row.reason().contains("because _token is only a guess, from the form for /comment; open the page whose form posts to /pay"), row.reason());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aTokenWithoutTheCookieOfItsPageProvesNothing(boolean ruleWritesTheHeader) {
        if (ruleWritesTheHeader) provider(true, new AuthInjectionRule("h", "Cookies", true, AuthInjectionLocation.HEADER, "Cookie", "sid={{auth.sid}}", AuthInjectionMode.OVERRIDE));
        learn("bob", List.of("Content-Type: text/html", "Set-Cookie: csrftoken=c1; Path=/"), "<form action=/pay><input name=csrfmiddlewaretoken value=bobs></form>");
        AccessTestResult row = run("bob", ExpectedResult.DENY, request("POST", "/pay", "csrfmiddlewaretoken=alices", FORM,
                ruleWritesTheHeader ? "Cookie: sid=alice; csrftoken=a1" : "Cookie: sid=alice"));
        assertEquals("csrfmiddlewaretoken=bobs", sent.getLast().bodyToString());
        assertEquals(Verdict.REVIEW, row.verdict());
        assertTrue(row.reason().contains("the request has no csrftoken cookie"), row.reason());
    }

    @Test
    void aReadWithTheCapturedHeaderGetsAWarning() {
        AccessTestResult row = run("bob", ExpectedResult.DENY, request("GET", "/api", "", "X-CSRF-Token: alices"));
        assertEquals(Verdict.OK, row.verdict());
        assertEquals(List.of("HTTP 403 may be the CSRF check: the GET still has the captured X-CSRF-Token, which some apps check on reads too"), row.warnings());
    }

    @Test
    void aFieldCalledTokenIsReplacedNotRemovedOnceItIsACsrfField() {
        access.saveAuthProvider(access.authProvider("shop").orElseThrow().withCsrf(new CsrfFields(true, List.of("token"))));
        learn("bob", List.of("Content-Type: text/html"), "<form action=/pay><input name=token value=bobs></form>");
        run("bob", ExpectedResult.DENY, form("token=alices&amount=10"));
        assertEquals("token=bobs&amount=10", sent.getLast().bodyToString());
    }

    @Test
    void aLoginThatFailsKeepsTheTokensAndOneThatWorksRefusesAnswersOfTheOldSession() {
        knows("bob", "bobs");
        access.saveAuthProvider(new AuthProvider("shop", "Shop", "", true, "login", "", "", List.of(cookieRule()),
                List.of(new dev.nquangit.corestra.auth.AuthSuccessRule("ok", "ok", true, dev.nquangit.corestra.auth.AuthRuleType.STATUS_CODE, "", "299")), List.of(), null, null)
                .withCsrf(new CsrfFields(true, CsrfFields.COMMON)));
        assertTrue(auth.run("bob", dev.nquangit.corestra.auth.runtime.AuthFlowPurpose.LOGIN).failed());
        run("bob", ExpectedResult.DENY, form("_token=alices"));
        assertEquals("_token=bobs", sent.getLast().bodyToString());

        provider(true, cookieRule());
        long before = manager.csrf().epoch("bob");
        login("bob");
        manager.csrf().learn("bob", 0, before, "api.test", "/form", PLAIN, List.of("Content-Type: text/html"), "<input name=_token value=late>");
        run("bob", ExpectedResult.DENY, form("_token=alices"));
        assertEquals("_token=alices", sent.getLast().bodyToString());
    }

    @ParameterizedTest
    @CsvSource({"STATUS_CODE, 200", "STATUS_CODE, 403", "BODY_NOT_CONTAINS, balance", "BODY_CONTAINS, owner", "BODY_CONTAINS, !balance"})
    void aPostCheckRefusedWithTheCapturedTokenProvesNothingUnlessItsTextDoes(PostCheckAssertionType type, String expected) {
        server = request -> request.path().equals("/undo") ? status(403, "not the owner") : status(404, "");
        access.saveTemplate(new AccessRequestTemplate("undo", "Undo", request("POST", "/undo", "_token=alices", FORM), Set.of(), OperationMetadata.unknown(), "", "", "", true));
        AccessTestCase plain = row("bob", AccessTargetType.REQUEST_TEMPLATE, "t", ExpectedResult.DENY, TeardownConfig.none());
        template(form("_token=alices"));
        var check = new PostCheckRequest("p", "Undo", true, "undo", "", PostCheckAuthBinding.TARGET_ACTOR, "", "",
                List.of(new PostCheckAssertion("a", "a", true, type, "", expected.replace("!", ""), expected.startsWith("!"))));
        AccessTestResult row = runner.run(new AccessTestCase(plain.id(), plain.name(), plain.targetType(), plain.templateId(), "", "", "", plain.setup(), plain.target(),
                plain.expected(), "", List.of(), List.of(check), TeardownConfig.none(), true, RunStatus.PENDING, 0L), access.snapshot(), Map.of(), Map.of(), Map.of(),
                RenderMode.STRICT).result();
        assertEquals(expected.equals("owner") ? Verdict.OK : Verdict.REVIEW, row.verdict(), row.reason() + row.warnings());
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 419, 422})
    void aLimitedRaceRefusedWithTheCapturedTokenWasNotTested(int status) {
        server = request -> status(status, "");
        template(form("_token=alices"));
        access.saveTestCase(row("bob", AccessTargetType.REQUEST_TEMPLATE, "t", ExpectedResult.DENY, TeardownConfig.none()));
        assertEquals(Verdict.REVIEW, race(true).verdict());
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
            assertTrue(first.csrf().startsWith("HTTP 403 may be the CSRF check, not access control: the request still has the captured _token"), first.csrf());
            assertTrue(first.unproven());
            assertNull(second.csrf());
            var third = replay(engine, store, original);
            assertNull(third.csrf(), "the page showed the token again");
        }
    }

    /** The answer rule says "refused" of a 200, so its refusal may be the CSRF check too. */
    @Test
    void shadowAlsoDoubtsARefusalThatOnlyAnAnswerRuleSees() throws Exception {
        ShadowStore store = new ShadowStore();
        ShadowPreparer preparer = new ShadowPreparer(access, id -> auth.ensureAuth(id, "", Map.of(), RenderMode.STRICT), new InjectionService(),
                new AuthInjectionRuleRenderer(), manager.csrf());
        var code = new dev.nquangit.corestra.http.retry.RetryCondition(true, 1, dev.nquangit.corestra.http.retry.RetryConditionSource.RESPONSE_JSON_PATH, "code",
                dev.nquangit.corestra.flow.control.StepConditionOperator.EQUALS, "E1", false, false);
        ShadowConfig config = new ShadowConfig(true, List.of("bob"), null, null, null, null, null, null, List.of(), 0, 10, 1, 0);
        try (ShadowEngine engine = new ShadowEngine(() -> config, preparer, request -> "HTTP/1.1 200 OK\r\n\r\n{\"code\":\"E1\"}".getBytes(StandardCharsets.ISO_8859_1), store,
                id -> id, CLOCK, ms -> { })) {
            ShadowRequest original = ShadowRequest.parse(true, "api.test", 443, ("POST /pay HTTP/1.1\r\nHost: api.test\r\nCookie: sid=alice\r\n"
                    + FORM + "\r\nContent-Length: 13\r\n\r\n_token=alices").getBytes(StandardCharsets.ISO_8859_1));
            assertNull(replay(engine, store, original).csrf(), "a 200 without a rule is no refusal");

            engine.setAnswerRules(() -> new dev.nquangit.corestra.http.answer.AnswerRules(List.of(
                    new dev.nquangit.corestra.http.answer.AnswerRules.Rule("api.test", "", "", List.of(), List.of(code)))));
            ShadowStore.Result refused = replay(engine, store, original);
            assertEquals("refused: E1", refused.answer());
            assertTrue(refused.unproven() && refused.csrf().contains("captured _token"), refused.toString());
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
        manager.csrf().learn(user, 0, manager.csrf().epoch(user), "api.test", "/form", PLAIN, headers, body);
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
