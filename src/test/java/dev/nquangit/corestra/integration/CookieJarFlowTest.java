package dev.nquangit.corestra.integration;

import burp.api.montoya.http.message.HttpHeader;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import burp.api.montoya.persistence.PersistedObject;
import burp.api.montoya.persistence.Persistence;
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
import dev.nquangit.corestra.auth.runtime.AuthFlowExecutor;
import dev.nquangit.corestra.auth.runtime.AuthFlowPurpose;
import dev.nquangit.corestra.auth.runtime.AuthFlowRunResult;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowRuleSet;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.TargetRule;
import dev.nquangit.corestra.flow.control.ConditionMatchPolicy;
import dev.nquangit.corestra.flow.control.ConditionValueSource;
import dev.nquangit.corestra.flow.control.StepAction;
import dev.nquangit.corestra.flow.control.StepActionType;
import dev.nquangit.corestra.flow.control.StepCondition;
import dev.nquangit.corestra.flow.control.StepConditionActionRule;
import dev.nquangit.corestra.flow.control.StepConditionOperator;
import dev.nquangit.corestra.flow.control.StepConditionSource;
import dev.nquangit.corestra.flow.execution.ExecutionResult;
import dev.nquangit.corestra.flow.execution.FlowEngine;
import dev.nquangit.corestra.flow.execution.ThreadSleeper;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.cookie.CookieJar;
import dev.nquangit.corestra.http.extract.ExtractionService;
import dev.nquangit.corestra.http.inject.InjectionService;
import dev.nquangit.corestra.persistence.FlowRepository;
import dev.nquangit.corestra.persistence.FlowSerializer;
import dev.nquangit.corestra.persistence.PersistenceMigrationService;
import dev.nquangit.corestra.variable.RenderMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One auth flow run with a cookie jar: what its requests carry, which redirects it follows and when it is no login. */
@ResourceLock("MontoyaObjectFactory")
class CookieJarFlowTest {
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(1_800_000_000_000L), ZoneOffset.UTC);

    private final CorestraLog log = new CorestraLog();
    /** "METHOD https://connected-host:port/path Host=… sni=… | Cookie header". */
    private final List<String> sent = new ArrayList<>();
    private final List<HttpRequest> requests = new ArrayList<>();
    private final List<ExecutionResult> results = new ArrayList<>();
    private final List<FlowDefinition> stored = new ArrayList<>();
    private Function<HttpRequest, String> server;
    private String held = "";
    private List<AuthSuccessRule> successRules = List.of();
    private MontoyaObjectFactory previousFactory;

    @BeforeEach
    void setUp() {
        previousFactory = ObjectFactoryLocator.FACTORY;
        ObjectFactoryLocator.FACTORY = ManualTestMessages.factory();
        CorestraLog.install(log);
    }

    @AfterEach
    void restore() {
        Thread.interrupted();
        ObjectFactoryLocator.FACTORY = previousFactory;
        CorestraLog.install(null);
    }

    // ── 1, 4: captured cookies ──────────────────────────────────────────────

    @Test
    void noCapturedCookieIsSentExceptPlaceholdersRulesAndBotProtection() {
        server = request -> request.path().equals("/a") ? ok("", "_abck=fresh; Path=/") : ok("");
        run(step("a", "GET", "https://app.test/a", "Cookie: JUNK_ID=alice; cf_clearance=human; _abck=old; own={{x}}", rule("device", "d1")),
                step("b", "GET", "https://app.test/b", "Cookie: JUNK_ID=alice; _abck=old; incap_ses_12=i", new InjectRule[0]));
        assertEquals("own={{x}}; device=d1; cf_clearance=human; _abck=old", cookie(0));
        assertEquals("incap_ses_12=i; _abck=fresh", cookie(1), "the server's own replaces the captured one");
        CorestraLog.Entry said = log.snapshot().stream().filter(entry -> entry.message().startsWith("Captured cookies not sent")).findFirst().orElseThrow();
        assertEquals("Captured cookies not sent: JUNK_ID", said.message());
        assertEquals(CorestraLog.Level.INFO, said.level());
        assertTrue(said.details().contains("JUNK_ID in a, b") && said.details().contains("Cookie inject rule"), said.details());
    }

    @Test
    void aRuleThatWritesTheCapturedValueStillCounts() {
        server = request -> ok("");
        run(step("a", "GET", "https://app.test/a", "Cookie: session=t1; sid=alice", rule("session", "t1")));
        assertEquals("session=t1", cookie(0));
    }

    @Test
    void aRefreshSendsTheHeldJarAndNoCapturedCookie() {
        held = "sid=bob; Domain=app.test; HostOnly; Path=/";
        server = request -> ok("");
        assertTrue(run(AuthFlowPurpose.REFRESH, step("a", "GET", "https://app.test/a", "Cookie: JUNK_ID=alice; sid=alice")).success());
        assertEquals("sid=bob", cookie(0));
    }

    // ── 2: a login that failed ──────────────────────────────────────────────

    @Test
    void theLastPageDecidesWithoutASuccessRule() {
        FlowStep login = step("login", "POST", "https://app.test/login", "");
        server = request -> request.path().equals("/login") ? found("/home", "sid=1") : status(500);
        assertEquals("The last page answered with status 500: https://app.test/home. If that is normal here, add a success rule to the Auth Provider",
                run(login).reason());
        server = request -> request.path().equals("/login") ? found("/login?error=1", "sid=1") : ok("<form><INPUT\n name=p TYPE = 'password'></form>");
        AuthFlowRunResult refused = run(login);
        assertFalse(refused.success());
        assertTrue(refused.reason().startsWith("The last page still asks for a password: https://app.test/login?error=1"), refused.reason());

        server = request -> "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Encoding: gzip\r\n\r\n" + gzip("<input type=password>");
        assertFalse(run(login).success(), "compressed");
        server = request -> "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n{\"form\":\"<input type=password>\"}";
        assertTrue(run(login).success(), "not a page");
        server = request -> ok("<input type=text placeholder=password>");
        assertTrue(run(login).success());
    }

    @Test
    void anOwnSuccessRuleDecidesAloneAndReadsTheStepsAnswer() {
        successRules = List.of(new AuthSuccessRule("s", "302", true, AuthRuleType.STATUS_CODE, "302", ""));
        server = request -> request.path().equals("/login") ? found("/home", "sid=1") : status(500);
        AuthFlowRunResult result = run(step("login", "POST", "https://app.test/login", ""));
        assertTrue(result.success());
        assertEquals(302, result.finalStatusCode());
        assertTrue(result.finalResponseRaw().contains("/home"));
    }

    @Test
    void aKeepAliveIsLeftToItsOwnRules() {
        server = request -> ok("<input type=password>");
        assertTrue(run(AuthFlowPurpose.KEEP_ALIVE, step("ping", "GET", "https://app.test/account", "")).success());
        assertFalse(run(AuthFlowPurpose.VALIDATE, step("ping", "GET", "https://app.test/account", "")).success());
    }

    @Test
    void thePageAfterTheCredentialsDecidesToo() {
        FlowStep form = step("form", "GET", "https://app.test/login", ""), home = step("home", "GET", "https://app.test/home", "");
        server = request -> switch (request.method() + request.path()) {
            case "GET/login" -> ok("<input type=password>", "sid=anon; Path=/");
            case "POST/login" -> found("/login?error=1");
            case "GET/login?error=1" -> ok("Wrong password <input type=password>");
            default -> ok("Welcome to the shop");
        };
        assertEquals("The page after the credentials of step 'login' still asks for a password: https://app.test/login?error=1. "
                + "If that is normal here, add a success rule to the Auth Provider", run(form, password("https://app.test/login"), home).reason());

        server = request -> request.method().equals("POST") ? status(401) : ok("Welcome", "sid=anon; Path=/");
        assertTrue(run(form, password("https://app.test/login"), home).reason().startsWith("The page after the credentials of step 'login' answered with status 401"));

        // the redirect is left to the step 'home', whose answer is then the one to the password
        server = request -> request.method().equals("POST") ? found("/home", "sid=1; Path=/") : request.path().equals("/home") ? status(403) : ok("");
        assertTrue(run(password("https://app.test/login"), home, step("news", "GET", "https://app.test/news", "")).reason().contains("answered with status 403"));
    }

    @Test
    void anErrorOfAnotherStepIsNoRefusal() {
        server = request -> request.path().equals("/beacon") ? status(404) : ok("", "sid=1; Path=/");
        AuthFlowRunResult result = run(password("https://app.test/login"), step("beacon", "GET", "https://app.test/beacon", ""), step("home", "GET", "https://app.test/home", ""));
        assertTrue(result.success(), result.reason());
    }

    @Test
    void redirectsWithoutAnEndAreNoLogin() {
        server = request -> found("/login", "visitor=1; Path=/");
        assertEquals("The redirects did not end after 20 addresses: https://app.test/login. If that is normal here, add a success rule to the Auth Provider",
                run(step("login", "POST", "https://app.test/login", "")).reason());
    }

    @Test
    void aLoginThatChangesNoCookieIsSaid() {
        server = request -> request.method().equals("GET") ? ok("", "sid=anon; Path=/")
                : "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n{\"error\":\"wrong password\"}";
        FlowStep form = step("form", "GET", "https://app.test/login", "");
        assertTrue(run(form, password("https://app.test/login")).success());
        assertEquals(List.of("The login of 'Login' set no new cookie after the password: Corestra cannot tell whether it worked. Add a success rule to the Auth Provider"), warnings());

        log.clear();
        successRules = List.of(new AuthSuccessRule("s", "200", true, AuthRuleType.STATUS_CODE, "200", ""));
        run(form, password("https://app.test/login"));
        successRules = List.of();
        server = request -> ok("", "sid=" + requests.size() + "; Path=/");
        run(form, password("https://app.test/login"));
        // a second factor that sets nothing: the password did
        server = request -> request.path().equals("/otp") ? ok("") : ok("", "sid=" + requests.size() + "; Path=/");
        run(form, password("https://app.test/login"), password("https://app.test/otp"));
        assertEquals(List.of(), warnings());
    }

    @Test
    void aRunThatLosesTheSessionCookiesFailsWhateverItsRulesSay() {
        held = "sid=dead; Domain=app.test; HostOnly; Path=/";
        FlowStep ping = step("ping", "GET", "https://app.test/refresh", "");
        for (AuthFlowPurpose purpose : List.of(AuthFlowPurpose.REFRESH, AuthFlowPurpose.VALIDATE, AuthFlowPurpose.KEEP_ALIVE)) {
            for (List<AuthSuccessRule> rules : List.of(List.<AuthSuccessRule>of(), List.of(new AuthSuccessRule("s", "302", true, AuthRuleType.STATUS_CODE, "302", "")))) {
                successRules = rules;
                server = request -> request.path().equals("/refresh") ? found("/login", "sid=; Path=/; Max-Age=0") : ok("<div id=app></div>");
                AuthFlowRunResult result = run(purpose, ping);
                assertFalse(result.success());
                assertEquals("The target deleted the session cookies: the session is over", result.reason());
                server = request -> ok("", "sid=next; Path=/");
                assertTrue(run(purpose, ping).success());
            }
        }
    }

    // ── 3: redirects ────────────────────────────────────────────────────────

    @Test
    void aRedirectGoesThroughTheTargetRuleOfItsAddress() {
        TargetRule staging = new TargetRule("t", "staging", true, "app.test", "https://10.0.0.5:8443", false, TargetRule.HostMode.KEEP, "",
                TargetRule.SniMode.FOLLOW_HOST, "");
        TargetRule idp = new TargetRule("i", "idp", true, "idp.test", "https://idp.staging", false, null, "", null, "");
        server = request -> switch (request.path()) {
            case "/login" -> found("/relative", "sid=1; Path=/");
            case "/relative" -> found("https://app.test/absolute");
            case "/absolute" -> found("https://idp.test/authorize?fresh");
            case "/authorize?fresh" -> found("https://idp.staging/logged-in");
            case "/logged-in" -> found("https://app.test/callback?code=fresh");
            default -> ok("");
        };
        run(new FlowRuleSet(List.of(), List.of(), null, null, List.of(staging, idp)),
                step("login", "POST", "https://app.test/login", ""), step("idp", "GET", "https://idp.test/other", ""),
                step("callback", "GET", "https://app.test/callback?code=old", ""));
        assertEquals(List.of(
                "POST https://10.0.0.5:8443/login Host=app.test sni=app.test | ",
                "GET https://10.0.0.5:8443/relative Host=app.test sni=app.test | sid=1",
                "GET https://10.0.0.5:8443/absolute Host=app.test sni=app.test | sid=1",
                "GET https://idp.staging:443/authorize?fresh Host=idp.staging sni=null | ",
                "GET https://idp.staging:443/logged-in Host=idp.staging sni=null | ",
                "GET https://idp.staging:443/other Host=idp.staging sni=null | ",
                "GET https://10.0.0.5:8443/callback?code=fresh Host=app.test sni=app.test | sid=1"), sent);
    }

    @Test
    void aTargetRuleThatCannotBeRenderedStopsTheRunInsteadOfGoingToTheRealHost() {
        TargetRule rule = new TargetRule("i", "idp", true, "idp.test", "https://{{unknown}}", false, null, "", null, "");
        server = request -> found("https://idp.test/x");
        FlowStep idp = step("idp", "GET", "https://idp.test/other", "").withTargetRule(rule);
        AuthFlowRunResult result = run(step("login", "POST", "https://app.test/login", ""), idp);
        assertFalse(result.success());
        assertTrue(sent.stream().noneMatch(line -> line.contains("idp.test")), sent.toString());
    }

    @Test
    void aTriggeredFlowFollowsItsOwnHostsAndHandsTheLastRedirectBack() {
        stored.add(flow("child", FlowRuleSet.empty(), step("password", "POST", "https://idp.test/login", "")));
        server = request -> switch (request.path()) {
            case "/start" -> found("https://idp.test/authorize", "state=s; Path=/");
            case "/login" -> found("/consent", "idp=1; Path=/");
            case "/consent" -> found("https://app.test/callback?code=fresh");
            default -> ok("");
        };
        assertTrue(run(step("start", "GET", "https://app.test/start", "").withConditionActionRules(List.of(on("200|302", StepActionType.TRIGGER_FLOW, Map.of("flowId", "child")))),
                step("callback", "GET", "https://app.test/callback?code=old", "")).success());
        assertEquals(List.of("/start", "/authorize", "/login", "/consent", "/callback?code=fresh"), requests.stream().map(HttpRequest::path).toList());
        assertTrue(log.snapshot().stream().noneMatch(entry -> entry.level() == CorestraLog.Level.WARN), log.snapshot().toString());
    }

    @Test
    void retryFromStartForgetsTheCookiesAndAddressesOfTheFirstTry() {
        held = "sid=held; Domain=app.test; HostOnly; Path=/";
        int[] tries = {0};
        server = request -> switch (request.path().split("\\?")[0]) {
            case "/start" -> ++tries[0] == 1 ? found("/callback?code=first", "try=1; Path=/") : ok("");
            default -> tries[0] == 1 ? status(503) : ok("");
        };
        assertTrue(run(AuthFlowPurpose.REFRESH, step("start", "GET", "https://app.test/start", ""),
                step("callback", "GET", "https://app.test/callback?code=old", "")
                        .withConditionActionRules(List.of(on("503", StepActionType.RETRY_FLOW_FROM_START, Map.of("maxAttempts", "1"))))).success());
        assertEquals(List.of("/start", "/callback?code=first", "/start", "/callback?code=old"), requests.stream().map(HttpRequest::path).toList());
        assertEquals("sid=held", cookie(2));
        assertEquals("sid=held", cookie(3));
    }

    @Test
    void aRepeatedPostThatALaterStepSendsGoesOutOnce() {
        server = request -> request.path().equals("/login") ? "HTTP/1.1 307 X\r\nLocation: /v2/login?token=fresh\r\n\r\n" : ok("");
        run(step("login", "POST", "https://app.test/login", ""), step("page", "GET", "https://app.test/page", ""),
                step("v2", "POST", "https://app.test/v2/login?token=old", ""));
        assertEquals(List.of("/login", "/page", "/v2/login?token=fresh"), requests.stream().map(HttpRequest::path).toList());

        requests.clear();
        run(step("login", "POST", "https://app.test/login", ""));
        assertEquals(List.of("POST", "POST"), requests.stream().map(HttpRequest::method).toList());
        assertEquals("user=bob", requests.get(1).bodyToString());
    }

    @Test
    void locationsAreReadAsABrowserReadsThem() {
        Map<String, String> read = new java.util.LinkedHashMap<>();
        read.put("/a b?c=d e", "https://app.test:443/a%20b?c=d%20e");
        read.put("HTTPS://App.Test:/x", "https://app.test:443/x");
        read.put("http://app.test", "http://app.test:80/");
        read.put("/a/../b/./c/..", "https://app.test:443/b/");
        read.put("../../up?q=../x", "https://app.test:443/up?q=../x");
        read.put("next#part", "https://app.test:443/dir/next");
        read.put("?only=query", "https://app.test:443/dir/login?only=query");
        read.put("https://user:pw@app.test/x", "https://app.test:443/x");
        read.put("#x", "https://app.test:443/dir/login?first");
        read.forEach((location, expected) -> {
            sent.clear();
            server = request -> sent.size() == 1 ? found(location) : ok("");
            run(step("login", "POST", "https://app.test/dir/login?first", ""));
            assertEquals("GET " + expected + " Host=app.test sni=null | ", sent.get(1), location);
        });
        for (String unreadable : List.of("myapp://callback?code=1", "https://app.test:99999/", "https://")) {
            sent.clear();
            server = request -> found(unreadable);
            run(step("login", "POST", "https://app.test/login", ""));
            assertEquals(1, sent.size(), unreadable);
            assertTrue(log.snapshot().stream().anyMatch(entry -> entry.message().contains("cannot be read") && entry.details().contains(unreadable)));
        }
    }

    @Test
    void stopDuringTheLastRedirectIsAStoppedRun() {
        server = request -> {
            if (request.path().equals("/login")) return found("/home", "sid=1");
            Thread.currentThread().interrupt();
            return ok("");
        };
        AuthFlowRunResult result = run(step("login", "POST", "https://app.test/login", ""));
        assertFalse(result.success());
        assertTrue(result.reason().contains("Run stopped"), result.reason());
        assertTrue(Thread.interrupted());
    }

    @Test
    void credentialsStayWithTheirHostAndRuleCookiesFollowOnIt() {
        server = request -> switch (request.path()) {
            case "/login" -> found("/home", "sid=1; Path=/");
            case "/home" -> found("https://idp.test/x");
            default -> ok("");
        };
        FlowStep login = new FlowStep("login", "login", true, "", new StoredRequestTemplate("POST", "https", "app.test", 443, "/login",
                List.of("Authorization: Basic x", "X-Api-Key: k", "X-CSRF-Token: c", "RequestVerificationToken: r", "Referer: https://app.test/?s=1",
                        "Accept: text/html", "Content-Type: text/plain", "Cookie: cf_clearance=human; JUNK_ID=alice"), "user=bob"),
                List.of(), List.of(rule("device", "d1")), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW, "");
        run(login, step("idp", "GET", "https://idp.test/y", ""));
        assertEquals("device=d1; cf_clearance=human; sid=1", cookie(1));
        assertTrue(requests.get(1).hasHeader("Authorization"));
        assertEquals(List.of("Host", "Accept"), requests.get(2).headers().stream().map(HttpHeader::name).toList());
    }

    @Test
    void aStepOfAnAppWithOnePathForAllPagesKeepsItsOwnAddress() {
        server = request -> request.method().equals("POST") ? found("/index.php?route=account/home", "sid=1; Path=/") : ok("");
        FlowStep login = step("login", "POST", "https://app.test/index.php?route=login", ""), token = step("token", "GET", "https://app.test/index.php?route=token", "");
        run(login, token);
        assertEquals(List.of("/index.php?route=login", "/index.php?route=account/home", "/index.php?route=token"), requests.stream().map(HttpRequest::path).toList());

        // captured as the page the login led to: the step gets the page it leads to now
        requests.clear();
        run(login.withLastResponseRaw(java.util.Base64.getEncoder().encodeToString(found("?route=token").getBytes(StandardCharsets.ISO_8859_1))), token);
        assertEquals(List.of("/index.php?route=login", "/index.php?route=account/home"), requests.stream().map(HttpRequest::path).toList());
        assertTrue(log.snapshot().stream().anyMatch(entry -> entry.message().equals("Left the redirect of step 'login' to step 'token'")
                && entry.level() == CorestraLog.Level.INFO && entry.details().contains("route=account/home") && entry.details().contains("route=token")));
    }

    @Test
    void aOneTimeAddressBehindAnotherPostIsAskedOnceAndItsAnswerIsTheSteps() {
        server = request -> switch (request.path()) {
            case "/login" -> found("https://app.test/cb?code=fresh", "idp=1; Path=/");
            case "/cb?code=fresh" -> found("/", "sid=bob; Path=/");
            case "/stats" -> status(404);
            case "/cb?code=old" -> status(400);
            default -> ok("");
        };
        ExtractRule to = new ExtractRule("e", "to", true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.HEADER, "Location", "to", List.of());
        AuthFlowRunResult result = run(password("https://idp.test/login"), step("stats", "POST", "https://idp.test/stats", ""),
                step("cb", "GET", "https://app.test/cb?code=old", "").withExtractRules(List.of(to)));
        assertTrue(result.success(), result.reason());
        assertEquals(List.of("/login", "/cb?code=fresh", "/", "/stats"), requests.stream().map(HttpRequest::path).toList());
        assertEquals("/", result.extractedVariables().get("to"));
        assertEquals("redirect followed to https://app.test/cb?code=fresh by step 'login', not sent again", results.getFirst().stepRecords().get(2).target());
        assertTrue(log.snapshot().stream().anyMatch(entry -> entry.message().equals("Step 'cb' not sent again: the redirect of step 'login' led to it")));

        // a page that may be asked twice is: the POST in between may have changed it
        requests.clear();
        server = request -> request.path().equals("/login") ? found("https://app.test/home") : ok("");
        run(password("https://idp.test/login"), step("terms", "POST", "https://idp.test/terms", ""), step("home", "GET", "https://app.test/home", ""));
        assertEquals(List.of("/login", "/home", "/terms", "/home"), requests.stream().map(HttpRequest::path).toList());
    }

    // ── 5: the step's record ────────────────────────────────────────────────

    @Test
    void theRunResultNamesTheFollowedRedirects() {
        server = request -> switch (request.path()) {
            case "/login" -> found("/a");
            case "/a" -> found("/b");
            default -> ok("");
        };
        run(step("login", "POST", "https://app.test/login", ""), step("plain", "GET", "https://app.test/plain", ""));
        assertEquals("redirect followed to https://app.test/a (302), then https://app.test/b (200)", results.getFirst().stepRecords().getFirst().target());
        assertNull(results.getFirst().stepRecords().get(1).target());
        assertTrue(log.snapshot().stream().noneMatch(entry -> entry.message().contains("retargeted")));
    }

    @Test
    void theAnswerOfALaterRedirectReplacesTheOneOfAnEarlierOne() {
        server = request -> switch (request.path()) {
            case "/login" -> found("/portal?ts=1", "pre=1; Path=/");
            case "/portal/otp" -> found("/portal?ts=2");
            case "/portal?ts=2" -> ok("welcome", "sid=REAL; Path=/");
            default -> ok("half logged in");
        };
        AuthFlowRunResult result = run(password("https://app.test/login"), step("otp", "POST", "https://app.test/portal/otp", ""),
                step("portal", "GET", "https://app.test/portal?ts=0", ""));
        assertEquals("/portal?ts=2", requests.getLast().path());
        assertTrue(result.extractedVariables().get(CookieJar.KEY).contains("sid=REAL"), result.extractedVariables().toString());
    }

    @Test
    void aCodeAskedForInAPasswordFieldIsNoRefusalOnceItWasSent() {
        FlowStep otp = step("otp", "POST", "https://app.test/otp", ""), home = step("home", "GET", "https://app.test/home", "");
        server = request -> switch (request.method() + request.path()) {
            case "POST/login" -> ok("Enter your code <input type=password name=otp>", "pre=1; Path=/");
            case "POST/otp" -> found("/home", "sid=REAL; Path=/");
            default -> ok("welcome bob");
        };
        assertTrue(run(password("https://app.test/login"), otp, home).success());
        server = request -> ok("Wrong <input type=password name=otp>", "pre=1; Path=/");
        assertFalse(run(password("https://app.test/login"), otp).success(), "the last page still asks");
        assertFalse(run(password("https://app.test/login")).success());
    }

    @Test
    void anotherPortOfTheSameHostGetsNoCredentials() {
        server = request -> request.path().equals("/login") ? found("https://app.test:9443/x", "sid=1; Path=/") : ok("");
        run(new FlowStep("login", "login", true, "", new StoredRequestTemplate("POST", "https", "app.test", 443, "/login",
                List.of("Authorization: Basic x", "X-Api-Key: k"), "user=bob"), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW, ""));
        assertFalse(requests.getLast().hasHeader("Authorization") || requests.getLast().hasHeader("X-Api-Key"));
        assertEquals("sid=1", cookie(1), "cookies know no port");
    }

    @Test
    void aJsonAnswerThatNamesAnErrorIsSaidAlsoWhenItSetsACookie() {
        FlowStep login = password("https://app.test/api/login");
        server = request -> "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nSet-Cookie: connect.sid=anon; Path=/\r\n\r\n{\"error\":null,\"failed\":false,\"ok\":true}";
        run(login);
        assertEquals(List.of(), warnings());
        server = request -> "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nSet-Cookie: connect.sid=anon; Path=/\r\n\r\n{\"error\":\"wrong password\"}";
        run(login);
        assertEquals(List.of("The login of 'Login' was answered with JSON that names an error: Corestra cannot tell whether it worked. Add a success rule to the Auth Provider"), warnings());
    }

    // ── fixtures ────────────────────────────────────────────────────────────

    private AuthFlowRunResult run(FlowStep... steps) { return run(AuthFlowPurpose.LOGIN, steps); }

    private AuthFlowRunResult run(AuthFlowPurpose purpose, FlowStep... steps) { return run(purpose, FlowRuleSet.empty(), steps); }

    private AuthFlowRunResult run(FlowRuleSet rules, FlowStep... steps) { return run(AuthFlowPurpose.LOGIN, rules, steps); }

    private AuthFlowRunResult run(AuthFlowPurpose purpose, FlowRuleSet rules, FlowStep... steps) {
        Map<String, String> storage = new HashMap<>();
        PersistedObject data = ManualTestMessages.proxy(PersistedObject.class, (p, m, a) -> switch (m.getName()) {
            case "getString" -> storage.get(a[0]);
            case "setString" -> storage.put((String) a[0], (String) a[1]);
            case "deleteString" -> storage.remove(a[0]);
            default -> null;
        });
        FlowRepository flows = new FlowRepository(ManualTestMessages.proxy(Persistence.class, (p, m, a) -> data), new FlowSerializer(), new PersistenceMigrationService());
        List<FlowDefinition> all = new ArrayList<>(stored);
        all.add(flow("flow", rules, steps));
        flows.saveAll(all);
        FlowEngine engine = new FlowEngine(new ExtractionService(), new InjectionService(), request -> {
            String cookies = request.headerValue("Cookie");
            requests.add(request);
            sent.add(request.method() + " " + (request.httpService().secure() ? "https" : "http") + "://" + request.httpService().host() + ":" + request.httpService().port()
                    + request.path() + " Host=" + request.headerValue("Host") + " sni=" + TransportOptions.sni() + " | " + (cookies == null ? "" : cookies));
            return ManualTestMessages.response(server.apply(request));
        }, id -> flows.loadAll().stream().filter(flow -> flow.id().equals(id)).findFirst(), new ThreadSleeper());
        engine.addExecutionListener(results::add);
        AuthProvider provider = new AuthProvider("provider", "Login", "", true, "flow", "", "",
                List.of(new AuthInjectionRule("jar", "All cookies", true, AuthInjectionLocation.COOKIE_JAR, "", "{{auth.cookieJar}}", AuthInjectionMode.OVERRIDE)),
                successRules, List.of(), AuthFallbackPolicy.LOGIN_ONLY, AuthRetryPolicy.LOGIN_AND_RETRY_ONCE, 3_600L, AuthKeepAliveConfig.disabled());
        AuthProfile bob = new AuthProfile("bob", "Bob", "USER", "provider", Map.of("password", "pw"),
                new AuthState(held.isEmpty() ? Map.of() : Map.of(CookieJar.KEY, held), Map.of(), Map.of(), 0L, 0L), true);
        return new AuthFlowExecutor(flows, engine, CLOCK).runAuthFlow("flow", bob, provider, Map.of(), purpose, RenderMode.STRICT);
    }

    private static FlowDefinition flow(String id, FlowRuleSet rules, FlowStep... steps) {
        return new FlowDefinition(id, id, "", true, List.of(steps), rules, null, null);
    }

    private static FlowStep step(String id, String method, String url, String header, InjectRule... rules) {
        java.net.URI uri = java.net.URI.create(url);
        return new FlowStep(id, id, true, "", new StoredRequestTemplate(method, "https", uri.getHost(), 443,
                uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()), header.isEmpty() ? List.of() : List.of(header),
                method.equals("POST") ? "user=bob" : ""), List.of(), List.of(rules), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW, "");
    }

    /** A POST that sends the user's password, named after its path. */
    private static FlowStep password(String url) {
        return step(url.substring(url.lastIndexOf('/') + 1), "POST", url, "", new InjectRule("pw", "password", true, InjectRule.Target.REQUEST_FORM_FIELD, "password",
                InjectRule.ValueSourceType.VARIABLE, "credentials.password", "", InjectRule.WriteStrategy.OVERWRITE, List.of()));
    }

    private List<String> warnings() {
        return log.snapshot().stream().filter(entry -> entry.level() == CorestraLog.Level.WARN).map(CorestraLog.Entry::message).toList();
    }

    private static InjectRule rule(String cookie, String value) {
        return new InjectRule("r-" + cookie, cookie, true, InjectRule.Target.REQUEST_COOKIE, cookie, InjectRule.ValueSourceType.STATIC, "", value,
                InjectRule.WriteStrategy.OVERWRITE, List.of());
    }

    private static StepConditionActionRule on(String statusRegex, StepActionType type, Map<String, String> parameters) {
        return new StepConditionActionRule("rule", "rule", true, ConditionMatchPolicy.ALL,
                List.of(new StepCondition("c", "c", true, StepConditionSource.RESPONSE_STATUS, "", StepConditionOperator.MATCHES_REGEX,
                        ConditionValueSource.STATIC, statusRegex, true, false)),
                List.of(new StepAction("a", "a", true, type, parameters)));
    }

    private String cookie(int request) {
        return java.util.Objects.requireNonNullElse(requests.get(request).headerValue("Cookie"), "");
    }

    private static String ok(String body, String... cookies) { return "HTTP/1.1 200 OK\r\n" + set(cookies) + "\r\n" + body; }

    private static String found(String location, String... cookies) { return "HTTP/1.1 302 Found\r\nlocation: " + location + "\r\n" + set(cookies) + "\r\n"; }

    private static String status(int code) { return "HTTP/1.1 " + code + " X\r\n\r\n"; }

    private static String set(String... cookies) {
        StringBuilder lines = new StringBuilder();
        for (String cookie : cookies) lines.append("Set-Cookie: ").append(cookie).append("\r\n");
        return lines.toString();
    }

    private static String gzip(String text) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(bytes)) { out.write(text.getBytes(StandardCharsets.UTF_8)); }
        catch (IOException impossible) { throw new IllegalStateException(impossible); }
        return bytes.toString(StandardCharsets.ISO_8859_1);
    }

    // ── round 3 probes ──────────────────────────────────────────────────────

    /** A wrong password; {@code between} runs after it, then a public page. */
    private AuthFlowRunResult wrongPassword(FlowStep... between) {
        server = request -> switch (request.method() + request.path()) {
            case "GET/login" -> ok(" <input type=password>", "sid=anon1; Path=/");
            case "POST/login" -> found("/login?error=1", "sid=anon2; Path=/");
            case "GET/login?error=1" -> ok("Wrong password <input type=password>");
            case "POST/collect" -> status(204);
            default -> ok("Welcome to the shop");
        };
        List<FlowStep> steps = new ArrayList<>(List.of(step("form", "GET", "https://app.test/login", ""), password("https://app.test/login")));
        steps.addAll(List.of(between));
        steps.add(step("home", "GET", "https://app.test/home", ""));
        return run(steps.toArray(FlowStep[]::new));
    }

    @Test void control() { assertFalse(wrongPassword().success()); }

    @Test void aBeaconAfterAWrongPasswordIsNoSecondFactor() {
        AuthFlowRunResult result = wrongPassword(step("beacon", "POST", "https://stats.test/collect", ""));
        assertFalse(result.success(), "a wrong password counts as a login; warnings: " + warnings());
    }

    @Test void theChildFlowsRedirectReplacesTheParentsOldAnswer() {
        stored.add(flow("child", FlowRuleSet.empty(), step("confirm", "POST", "https://app.test/portal/confirm", "")));
        server = request -> switch (request.path()) {
            case "/login" -> found("/portal?ts=1", "pre=1; Path=/");
            case "/portal/confirm" -> found("/portal?ts=2");
            case "/portal?ts=2" -> ok("welcome", "sid=REAL; Path=/");
            default -> ok("half logged in");
        };
        AuthFlowRunResult result = run(password("https://app.test/login"), step("otp", "POST", "https://app.test/portal/otp", "")
                        .withConditionActionRules(List.of(on("200", StepActionType.TRIGGER_FLOW, Map.of("flowId", "child")))),
                step("portal", "GET", "https://app.test/portal?ts=0", ""));
        assertTrue(result.extractedVariables().get(CookieJar.KEY).contains("sid=REAL"), requests.stream().map(HttpRequest::path).toList() + " " + result.success());
    }

    private static FlowStep body(FlowStep step, String body) {
        StoredRequestTemplate t = step.requestTemplate();
        return step.withRequestTemplate(t.with(t.method(), t.scheme(), t.host(), t.port(), t.pathAndQuery(), t.headerLines(), body));
    }

    /** PHP app: the session id stays, the code is asked for in a password field. */
    private String otp(String field) {
        server = request -> switch (request.method() + request.path()) {
            case "GET/login" -> ok("<input type=password>", "PHPSESSID=1; Path=/");
            case "POST/login" -> ok("Enter your code <input type=password name=x>");
            case "POST/verify" -> found("/home");
            default -> ok("welcome bob");
        };
        AuthFlowRunResult result = run(step("form", "GET", "https://app.test/login", ""), password("https://app.test/login"),
                body(step("verify", "POST", "https://app.test/verify", ""), field), step("home", "GET", "https://app.test/home", ""));
        return result.success() ? "" : field + " -> " + result.reason() + "\n";
    }

    @Test void theFieldsOfASecondFactor() {
        assertEquals("", otp("otp=123456"), "control");
        assertEquals("", otp("user%5Botp_attempt%5D=123456") + otp("token=123456") + otp("token-otp_token=123456") + otp("totpToken=123456") + otp("answer=rex")
                + otp("{\"otpCode\":\"1\"}") + otp("--b\r\nContent-Disposition: form-data; name=\"otp\"\r\n\r\n123456\r\n--b--"));
    }

    private String wrong(String body) {
        server = request -> switch (request.method() + request.path()) {
            case "GET/login" -> ok("<input type=password>", "PHPSESSID=1; Path=/");
            case "POST/login" -> ok("Wrong password <input type=password name=x>");
            default -> ok("welcome to the shop");
        };
        AuthFlowRunResult result = run(step("form", "GET", "https://app.test/login", ""), password("https://app.test/login"),
                body(step("track", "POST", "https://app.test/track", ""), body), step("home", "GET", "https://app.test/home", ""));
        return result.success() ? body.replaceAll("\\s+", " ") + "\n" : "";
    }

    @Test void csrfTokensAreNoSecondFactor() {
        String all = "";
        for (String n : List.of("csrf_token", "authenticity_token", "__RequestVerificationToken", "csrfmiddlewaretoken", "_token", "_csrf", "xsrf", "user[csrf_token]", "user%5Bcsrf_token%5D", "security_token", "form_token"))
            all += wrong(n + "=9f8e7d6c5b4a") + wrong("{\"" + n + "\":\"9f8e7d6c5b4a\"}") + wrong("--b\r\nContent-Disposition: form-data; name=\"" + n + "\"\r\n\r\n9f8e7d\r\n--b--");
        assertEquals("", all);
    }

    @Test void aPlainTokenIsNoSecondFactor() { assertEquals("", wrong("event=view&token=9f8e7d6c5b4a39281706f5e4d3c2b1a0")); }

    @Test void wordsWithOtpInThemAreNoSecondFactor() {
        assertEquals("", wrong("footprint=a1b2") + wrong("{\"rootPath\":\"/\"}") + wrong("{\"hotProducts\":[1]}") + wrong("{\"slotPosition\":\"top\"}") + wrong("notprod=1"));
    }

    @Test void csrfValuesAreNoFieldNames() {
        assertEquals("", wrong("{\"csrf\":\"kX2fAq81ZbM3u0==\"}") + wrong("{\n  \"page\": \"home\",\n  \"csrf\": \"1b2fa7c99d\"\n}") + wrong("csrf=kX2fAq81ZbM3u0=="));
    }

    /** Bodies of this size took seconds with an open-ended name. */
    @Test void aLargeBodyIsReadInNoTime() {
        for (String body : List.of("f=" + "otp".repeat(20_000), "f=" + "3f%2B".repeat(150_000), "{\"f\":\"" + "0a".repeat(500_000) + "\"}")) {
            FlowStep step = body(step("x", "POST", "https://app.test/x", ""), body);
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2), () -> dev.nquangit.corestra.flow.execution.FlowCookies.sendsCode(step.requestTemplate()));
        }
    }
}
