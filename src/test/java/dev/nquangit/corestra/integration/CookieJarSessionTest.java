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
import burp.api.montoya.persistence.PersistedObject;
import burp.api.montoya.persistence.Persistence;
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
import dev.nquangit.corestra.auth.runtime.AuthFlowExecutor;
import dev.nquangit.corestra.auth.runtime.AuthInjectionRuleRenderer;
import dev.nquangit.corestra.auth.runtime.AuthManager;
import dev.nquangit.corestra.auth.runtime.AuthRuleEvaluator;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.execution.FlowEngine;
import dev.nquangit.corestra.flow.execution.ThreadSleeper;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.cookie.CookieJar;
import dev.nquangit.corestra.http.extract.ExtractionService;
import dev.nquangit.corestra.http.inject.InjectionService;
import dev.nquangit.corestra.persistence.FlowRepository;
import dev.nquangit.corestra.persistence.FlowSerializer;
import dev.nquangit.corestra.persistence.PersistenceMigrationService;
import dev.nquangit.corestra.session.SessionAction;
import dev.nquangit.corestra.session.SessionManager;
import dev.nquangit.corestra.session.SessionProfileRepository;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A provider whose one rule is "All cookies": login flow, redirects and live traffic, against a server that behaves as a real one. */
@ResourceLock("MontoyaObjectFactory")
class CookieJarSessionTest {
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(1_800_000_000_000L), ZoneOffset.UTC);

    private final InMemoryAccessRepository access = new InMemoryAccessRepository();
    private final CorestraLog log = new CorestraLog();
    /** "METHOD host/path | Cookie header" of every request the flows and resends made. */
    private final List<String> sent = new ArrayList<>();
    private final List<FlowStep> steps = new ArrayList<>();
    private Function<HttpRequest, String> server;
    private MontoyaObjectFactory previousFactory;
    private SessionManager manager;
    private FlowRepository flows;
    private CorestraSessionHttpHandler handler;
    private int lastId;

    @BeforeEach
    void setUp() {
        previousFactory = ObjectFactoryLocator.FACTORY;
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
        Map<String, String> storage = new HashMap<>();
        PersistedObject data = ManualTestMessages.proxy(PersistedObject.class, (p, m, a) -> switch (m.getName()) {
            case "getString" -> storage.get(a[0]);
            case "setString" -> storage.put((String) a[0], (String) a[1]);
            case "deleteString" -> storage.remove(a[0]);
            default -> null;
        });
        flows = new FlowRepository(ManualTestMessages.proxy(Persistence.class, (p, m, a) -> data), new FlowSerializer(), new PersistenceMigrationService());
        FlowEngine engine = new FlowEngine(new ExtractionService(), new InjectionService(), this::answer,
                id -> flows.loadAll().stream().filter(flow -> flow.id().equals(id)).findFirst(), new ThreadSleeper());
        AuthManager auth = new AuthManager(access, new AuthFlowExecutor(flows, engine, CLOCK), new AuthRuleEvaluator(), CLOCK);
        manager = new SessionManager(new SessionProfileRepository(), flows::loadAll, engine, new ExtractionService(), CLOCK, access, auth,
                new AuthInjectionRuleRenderer());
        provider();
        access.saveAuthProfile(new AuthProfile("bob", "Bob", "USER", "provider", Map.of("password", "bob-pw"), AuthState.empty(), true));
        manager.createLinkedProfile("bob", "Bob", true).orElseThrow();
        handler = new CorestraSessionHttpHandler(manager, new InjectionService());
        handler.setRetrySender(this::answer);
    }

    @AfterEach
    void restore() {
        ObjectFactoryLocator.FACTORY = previousFactory;
        CorestraLog.install(null);
    }

    @Test
    void aLoginThatNeedsEveryCookieAndThePageAfterItWorksWithoutAnyExtractor() {
        step("form", "GET", "app.test", "/login", "sid=alice; pre=alice; lang=vi", "", "pre=alice");
        step("login", "POST", "app.test", "/login", "sid=alice; pre=alice; lang=vi", "user=bob", "");
        server = request -> switch (request.method() + request.path()) {
            case "GET/login" -> ok("pre=p1");
            case "POST/login" -> found("/home", "sid=s1; Path=/; HttpOnly", "chunk.1=c1; Path=/", "pre=; Path=/; Max-Age=0");
            case "GET/home" -> ok("home=h1");
            default -> status(404);
        };
        assertTrue(login());
        assertEquals(List.of("GET app.test/login | lang=vi", "POST app.test/login | pre=p1; lang=vi",
                "GET app.test/home | sid=s1; chunk.1=c1"), sent, "Alice's captured cookies never go out in Bob's login");

        HttpRequest live = send("GET /me HTTP/1.1\r\nHost: app.test\r\nCookie: lang=en; sid=alice; pre=alice; home=alice; access_token=alice\r\n\r\n");
        assertEquals("lang=en; sid=s1; home=h1; chunk.1=c1", live.headerValue("Cookie"));
    }

    @Test
    void singleSignOnThroughAnotherHostUsesTheFreshCode() {
        step("start", "GET", "app.test", "/sso/login", "state=alice", "", "state=alice");
        step("authorize", "GET", "idp.test", "/authorize?state=old", "idp=alice", "", "");
        step("password", "POST", "idp.test", "/login", "idp=alice", "user=bob", "idp=alice");
        step("callback", "GET", "app.test", "/sso/callback?code=old&state=old", "state=alice", "", "sid=alice");
        server = request -> switch (request.method() + request.httpService().host() + request.path()) {
            case "GETapp.test/sso/login" -> found("https://idp.test/authorize?state=s1", "state=s1; Path=/sso");
            case "GETidp.test/authorize?state=s1" -> "idp=i1".equals(request.headerValue("Cookie"))
                    ? found("https://app.test/sso/callback?code=c1&state=s1") : ok();
            case "POSTidp.test/login" -> found("/authorize?state=s1", "idp=i1; Path=/");
            case "GETapp.test/sso/callback?code=c1&state=s1" -> "state=s1".equals(request.headerValue("Cookie")) ? found("/", "sid=bob; Path=/") : status(400);
            case "GETapp.test/" -> ok();
            default -> status(400);
        };
        assertTrue(login());
        assertEquals("GET app.test/sso/callback?code=c1&state=s1 | state=s1", sent.get(4), sent.toString());
        assertEquals("sid=bob", send("GET /me HTTP/1.1\r\nHost: app.test\r\nCookie: sid=alice\r\n\r\n").headerValue("Cookie"), "the other host's cookie stays there");
    }

    @Test
    void liveResponsesKeepRollingCookiesCurrentAndLateOnesOfTheOldSessionDoNot() {
        step("login", "POST", "app.test", "/login", "", "", "");
        int[] logins = {0};
        server = request -> request.path().equals("/login") ? ok("sid=login" + ++logins[0] + "; Path=/") : status(200);
        assertTrue(login());
        HttpRequest first = send("GET /a HTTP/1.1\r\nHost: app.test\r\n\r\n");
        int late = lastId;
        assertEquals("sid=login1", first.headerValue("Cookie"));
        receive(lastId, first, ok("sid=rolled; Path=/", "track=1; Path=/"));
        assertEquals("sid=rolled; track=1", send("GET /b HTTP/1.1\r\nHost: app.test\r\n\r\n").headerValue("Cookie"));

        HttpRequest second = send("GET /b HTTP/1.1\r\nHost: app.test\r\n\r\n");
        late = lastId;
        assertTrue(login());
        receive(late, second, ok("sid=of-the-old-session; Path=/"));
        assertEquals("sid=login2", send("GET /c HTTP/1.1\r\nHost: app.test\r\n\r\n").headerValue("Cookie"), "a new login starts clean");
    }

    @Test
    void aLostSessionLogsInAgainAndResendsWithTheNewCookies() {
        step("login", "POST", "app.test", "/login", "", "", "");
        int[] logins = {0};
        server = request -> request.path().equals("/login") ? ok("sid=login" + ++logins[0] + "; Path=/") : ok();
        assertTrue(login());
        HttpRequest request = send("GET /me HTTP/1.1\r\nHost: app.test\r\nCookie: sid=alice\r\n\r\n");
        sent.clear();
        HttpResponse shown = receive(lastId, request, "HTTP/1.1 401 Unauthorized\r\nSet-Cookie: sid=anonymous; Path=/\r\n\r\n");
        assertEquals(200, shown.statusCode());
        assertEquals(List.of("POST app.test/login | ", "GET app.test/me | sid=login2"), sent);
    }

    @Test
    void aCookieAnInjectRuleWritesWinsAndARedirectToAnUnknownHostIsSaid() {
        InjectRule own = new InjectRule("r", "device", true, InjectRule.Target.REQUEST_COOKIE, "device", InjectRule.ValueSourceType.STATIC, "",
                "mine", InjectRule.WriteStrategy.OVERWRITE, List.of());
        step("form", "GET", "app.test", "/login", "", "", "");
        step("login", "POST", "app.test", "/login", "device=alice", "", "device=alice", own);
        server = request -> request.method().equals("GET") ? ok("device=server") : found("https://other.test/next", "sid=1; Path=/");
        assertTrue(login());
        assertEquals("POST app.test/login | device=mine", sent.get(1));
        assertEquals(2, sent.size(), "no request to a host the flow does not name");
        assertTrue(log.snapshot().stream().anyMatch(entry -> entry.level() == CorestraLog.Level.WARN && entry.message().contains("to other.test not followed")));
    }

    @Test
    void aLoginThatSetsNoCookieIsNotASession() {
        step("login", "POST", "app.test", "/login", "", "", "");
        server = request -> status(200);
        login();
        assertFalse(CookieJar.parse(access.authProfile("bob").orElseThrow().state().variables().get(CookieJar.KEY)).hasCookies(CLOCK.millis()));
        RequestToBeSentAction action = act("GET /me HTTP/1.1\r\nHost: app.test\r\nCookie: sid=alice\r\n\r\n");
        assertFalse(action.action() == RequestAction.CONTINUE, "stopped, not sent as Alice");
    }

    @Test
    void aRefusedLoginIsNotASessionEvenWithACookie() {
        step("login", "POST", "app.test", "/login", "", "", "");
        server = request -> "HTTP/1.1 403 Forbidden\r\nSet-Cookie: visitor=1\r\n\r\n";
        assertFalse(login());
    }

    @Test
    void aSessionThatEndsByItselfLogsInBeforeTheNextRequest() {
        step("login", "POST", "app.test", "/login", "", "", "");
        int[] logins = {0};
        server = request -> request.path().equals("/login") ? ok("sid=login" + ++logins[0] + "; Path=/; Max-Age=600", "device=1; Max-Age=99999") : ok();
        assertTrue(login());
        assertEquals(CLOCK.millis() + 600_000, access.authProfile("bob").orElseThrow().state().expiresAtEpochMillis(), "the cookie ends before the TTL of an hour");
        HttpRequest request = send("GET /me HTTP/1.1\r\nHost: app.test\r\n\r\n");
        receive(lastId, request, "HTTP/1.1 302 Found\r\nLocation: /login\r\nSet-Cookie: sid=; Path=/; Max-Age=0\r\n\r\n");
        sent.clear();
        assertEquals("sid=login2; device=1", send("GET /me HTTP/1.1\r\nHost: app.test\r\n\r\n").headerValue("Cookie"));
        assertEquals(List.of("POST app.test/login | "), sent, "a login starts without the old cookies");
    }

    @Test
    void aLoginThatLandsOnARefusedPageIsNotASession() {
        step("login", "POST", "app.test", "/login", "", "", "");
        server = request -> request.path().equals("/login") ? found("/home", "sid=1; Path=/") : status(401);
        assertFalse(login());
    }

    // ── fixtures ────────────────────────────────────────────────────────────

    private boolean login() {
        flows.saveAll(List.of(new FlowDefinition("login", "login", "", true, steps, null, null, null)));
        return manager.run(manager.profiles().stream().filter(p -> "bob".equals(p.linkedAuthProfileId())).findFirst().orElseThrow().id(),
                SessionAction.LOGIN).succeeded();
    }

    private void step(String id, String method, String host, String target, String cookies, String body, String capturedSetCookie, InjectRule... rules) {
        String response = capturedSetCookie.isEmpty() ? "" : Base64.getEncoder().encodeToString(
                ("HTTP/1.1 200 OK\r\nSet-Cookie: " + capturedSetCookie + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
        steps.add(new FlowStep(id, id, true, "", new StoredRequestTemplate(method, "https", host, 443, target,
                cookies.isEmpty() ? List.of() : List.of("Cookie: " + cookies), body), List.of(), List.of(rules), List.of(),
                FlowStep.StepErrorStrategy.FAIL_FLOW, response));
    }

    private void provider() {
        access.saveAuthProvider(new AuthProvider("provider", "Login", "", true, "login", "", "",
                List.of(new AuthInjectionRule("jar", "All cookies", true, AuthInjectionLocation.COOKIE_JAR, "", "{{auth.cookieJar}}", AuthInjectionMode.OVERRIDE)),
                List.of(), List.of(new AuthFailureRule("401", "401", true, AuthRuleType.STATUS_CODE, "401", "")), AuthFallbackPolicy.LOGIN_ONLY,
                AuthRetryPolicy.LOGIN_AND_RETRY_ONCE, 3_600L, AuthKeepAliveConfig.disabled()));
    }

    private HttpResponse answer(HttpRequest request) {
        String cookies = request.headerValue("Cookie");
        sent.add(request.method() + " " + request.httpService().host() + request.path() + " | " + (cookies == null ? "" : cookies));
        return ManualTestMessages.response(server.apply(request));
    }

    private static String ok(String... cookies) { return "HTTP/1.1 200 OK\r\n" + set(cookies) + "\r\n"; }

    private static String found(String location, String... cookies) { return "HTTP/1.1 302 Found\r\nlocation: " + location + "\r\n" + set(cookies) + "\r\n"; }

    private static String status(int code) { return "HTTP/1.1 " + code + " X\r\n\r\n"; }

    private static String set(String... cookies) {
        StringBuilder lines = new StringBuilder();
        for (String cookie : cookies) lines.append("Set-Cookie: ").append(cookie).append("\r\n");
        return lines.toString();
    }

    private HttpRequest send(String raw) {
        RequestToBeSentAction action = act(raw);
        assertEquals(RequestAction.CONTINUE, action.action());
        return action.request();
    }

    private RequestToBeSentAction act(String raw) {
        HttpRequest request = ManualTestMessages.parse(ManualTestMessages.service("app.test", 443, true),
                raw.replaceFirst("\r\n", "\r\n" + SessionManager.ACTOR_HEADER + ": Bob\r\n"));
        int id = ++lastId;
        ToolSource tool = ManualTestMessages.proxy(ToolSource.class, (p, m, a) -> ToolType.REPEATER);
        return handler.handleHttpRequestToBeSent(ManualTestMessages.proxy(HttpRequestToBeSent.class, (p, m, a) -> switch (m.getName()) {
            case "messageId" -> id;
            case "toolSource" -> tool;
            default -> Proxy.getInvocationHandler(request).invoke(request, m, a);
        }));
    }

    private HttpResponse receive(int id, HttpRequest request, String raw) {
        HttpResponse response = ManualTestMessages.response(raw);
        return handler.handleHttpResponseReceived(ManualTestMessages.proxy(HttpResponseReceived.class, (p, m, a) -> switch (m.getName()) {
            case "messageId" -> id;
            case "initiatingRequest" -> request;
            default -> Proxy.getInvocationHandler(response).invoke(response, m, a);
        })).response();
    }
}
