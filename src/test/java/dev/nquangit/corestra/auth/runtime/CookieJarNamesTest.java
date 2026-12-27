package dev.nquangit.corestra.auth.runtime;

import dev.nquangit.corestra.access.repository.InMemoryAccessRepository;
import dev.nquangit.corestra.auth.*;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.control.ConditionMatchPolicy;
import dev.nquangit.corestra.flow.control.StepAction;
import dev.nquangit.corestra.flow.control.StepActionType;
import dev.nquangit.corestra.flow.control.StepConditionActionRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.cookie.CookieJar;
import dev.nquangit.corestra.http.inject.IdentityScrubber;
import dev.nquangit.corestra.http.inject.InjectionService;
import dev.nquangit.corestra.http.inject.InjectionService.MutableHttpRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A captured cookie that is some user's session goes out as nobody else, whatever it is called. */
@ResourceLock("IdentityScrubber.sessionCookies")
class CookieJarNamesTest {
    private final InMemoryAccessRepository access = new InMemoryAccessRepository();
    private final AuthProvider provider = provider("provider", AuthInjectionLocation.COOKIE_JAR);
    private final List<FlowDefinition> flows = List.of(new FlowDefinition("login", "login", "", true, List.of(new FlowStep("s", "s", true, "",
            new StoredRequestTemplate("POST", "https", "app.test", 443, "/login", List.of(), ""), List.of(), List.of(), List.of(),
            FlowStep.StepErrorStrategy.FAIL_FLOW, Base64.getEncoder().encodeToString(
                    "HTTP/1.1 200 OK\r\nSet-Cookie: loginonly=1\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1)))), null, null, null));

    @BeforeEach
    void setUp() {
        access.saveAuthProvider(provider);
        user("alice", "provider", "XK7=a; Domain=app.test; Path=/admin\ncf_clearance=c; Domain=app.test; Path=/\nXSRF-TOKEN=x; Domain=app.test; Path=/\nother=1; Domain=else.test; Path=/");
        user("bob", "provider", "sid=b; Domain=app.test; HostOnly; Path=/");
        IdentityScrubber.installSessionCookies(new SessionCookieNames(access, () -> flows));
    }

    @AfterEach
    void restore() { IdentityScrubber.installSessionCookies(null); }

    @Test
    void anonymousAndOtherUsersNeverCarryAnotherUsersCookie() {
        String captured = "Cookie: XK7=a; loginonly=1; cf_clearance=now; XSRF-TOKEN=x; other=1; lang=vi";
        assertEquals("Cookie: cf_clearance=now; XSRF-TOKEN=x; other=1; lang=vi",
                sent(AuthInjectionRuleRenderer.anonymousRule(provider), captured, "app.test"));
        InjectRule bob = new AuthInjectionRuleRenderer().render(access.authProfile("bob").orElseThrow(), provider).getFirst();
        assertEquals("Cookie: cf_clearance=now; XSRF-TOKEN=x; other=1; lang=vi; sid=b", sent(bob, captured, "app.test"));
        assertEquals("Cookie: XK7=a; loginonly=1; cf_clearance=now; XSRF-TOKEN=x; lang=vi", sent(AuthInjectionRuleRenderer.anonymousRule(provider), captured, "else.test:8443"));
        // Access runs scrub the template, whose host need not be a header
        assertEquals(List.of("Cookie: lang=vi"), AuthInjectionRuleRenderer.identityScrubber(null, provider).scrub(new StoredRequestTemplate("GET", "https", "app.test", 443, "/",
                List.of("Cookie: XK7=a; lang=vi"), "")).headerLines());
        assertEquals(List.of("Cookie: lang=vi"), AuthInjectionRuleRenderer.identityScrubber(null, provider).scrub(new StoredRequestTemplate("GET", "https", "{{env.host}}", 443, "/",
                List.of("Cookie: XK7=a; lang=vi"), "")).headerLines(), "the host is not known yet: names of every host count");
    }

    @Test
    void aChangedHostHeaderNeitherKeepsTheCapturedCookieNorLosesTheSession() {
        String captured = "Cookie: XK7=a; lang=vi";
        InjectRule bob = new AuthInjectionRuleRenderer().render(access.authProfile("bob").orElseThrow(), provider).getFirst();
        for (String host : List.of("127.0.0.1", "evil.test")) {
            assertEquals(List.of("Host: " + host, "Cookie: lang=vi"), headers(AuthInjectionRuleRenderer.anonymousRule(provider), captured, host, "app.test"));
            assertEquals(List.of("Host: " + host, "Cookie: lang=vi; sid=b"), headers(bob, captured, host, "app.test"));
        }
        assertEquals(List.of("Host: else.test", "Cookie: XK7=a; lang=vi"), headers(bob, captured, "else.test", "else.test"));
    }

    /** A provider whose users sign in by header sends its requests as before, also when another login keeps a jar with those names. */
    @Test
    void usersOfAnotherProviderKeepTheCookiesThatAreNotTheirSession() {
        AuthProvider api = provider("api", AuthInjectionLocation.HEADER);
        access.saveAuthProvider(api);
        user("dan", "api", "");
        String captured = "Cookie: XK7=acme; lang=vi";
        assertEquals(captured, sent(AuthInjectionRuleRenderer.stripCapturedIdentityRule(access.authProfile("dan").orElseThrow(), api), captured, "app.test"));
        assertEquals(captured, sent(AuthInjectionRuleRenderer.anonymousRule(api), captured, "app.test"));
        assertEquals("Cookie: lang=vi", sent(AuthInjectionRuleRenderer.anonymousRule(provider), captured, "app.test"));
    }

    @Test
    void aFlowTheLoginTriggersCounts() {
        FlowStep login = flows.getFirst().steps().getFirst();
        FlowStep triggers = login.withLastResponseRaw("").withConditionActionRules(List.of(new StepConditionActionRule("r", "r", true, ConditionMatchPolicy.ALL, List.of(),
                List.of(new StepAction("a", "a", true, StepActionType.TRIGGER_FLOW, Map.of("flowId", "child"))))));
        List<FlowDefinition> nested = List.of(new FlowDefinition("child", "child", "", true, List.of(login), null, null, null),
                new FlowDefinition("login", "login", "", true, List.of(triggers), null, null, null));
        IdentityScrubber.installSessionCookies(new SessionCookieNames(access, () -> nested));
        assertEquals("Cookie: lang=vi", sent(AuthInjectionRuleRenderer.anonymousRule(provider), "Cookie: loginonly=1; lang=vi", "app.test"));
    }

    @Test
    void aRuleCannotWriteTheWholeJarIntoOneHeader() {
        assertEquals(List.of(), new AuthInjectionRuleRenderer().render(access.authProfile("bob").orElseThrow(), provider("p", AuthInjectionLocation.HEADER)));
    }

    @Test
    void withoutTheRuleNothingIsRemovedByIt() {
        access.saveAuthProvider(provider("provider", AuthInjectionLocation.HEADER));
        assertEquals("Cookie: XK7=a", sent(AuthInjectionRuleRenderer.anonymousRule(null), "Cookie: XK7=a", "app.test"));
    }

    @Test
    void readingEveryJarForEachRequestIsCheap() {
        for (int i = 0; i < 20; i++) {
            StringBuilder jar = new StringBuilder();
            for (int c = 0; c < 30; c++) jar.append("c").append(c).append('=').append(i).append("; Domain=app.test; Path=/; Expires=2030-01-01T00:00:00Z\n");
            user("u" + i, "provider", jar.toString());
        }
        SessionCookieNames names = new SessionCookieNames(access, () -> flows);
        for (int i = 0; i < 2_000; i++) names.apply("provider", "app.test");
        long start = System.nanoTime();
        for (int i = 0; i < 1_000; i++) names.apply("provider", "app.test");
        long micros = (System.nanoTime() - start) / 1_000_000;
        org.junit.jupiter.api.Assertions.assertTrue(micros < 1_000, micros + " us per request");
    }

    @Test
    void aRuleThatNamesOneCookieWinsOverTheJarWhateverTheirOrder() {
        AuthInjectionRule own = new AuthInjectionRule("own", "sid", true, AuthInjectionLocation.COOKIE, "sid", "own", AuthInjectionMode.OVERRIDE);
        AuthProvider mixed = new AuthProvider("mixed", "Mixed", "", true, "login", "", "", List.of(own, provider.injectionRules().getFirst()),
                List.of(), List.of(), AuthFallbackPolicy.LOGIN_ONLY, AuthRetryPolicy.LOGIN_AND_RETRY_ONCE, 3_600L, AuthKeepAliveConfig.disabled());
        assertEquals(List.of("Cookie: sid=own"), new InjectionService().apply(new AuthInjectionRuleRenderer().render(access.authProfile("bob").orElseThrow(), mixed),
                Map.of(), new MutableHttpRequest("GET /me HTTP/1.1", List.of("Host: app.test"), "")).headers().stream().filter(line -> line.startsWith("Cookie")).toList());
    }

    private void user(String id, String providerId, String jar) {
        access.saveAuthProfile(new AuthProfile(id, id, "USER", providerId, Map.of(),
                new AuthState(Map.of(CookieJar.KEY, jar), Map.of(), Map.of(), 0L, 1L), true));
    }

    private static List<String> headers(InjectRule rule, String cookies, String host, String connected) {
        return new InjectionService().apply(List.of(rule), Map.of(),
                new MutableHttpRequest("GET /me HTTP/1.1", List.of("Host: " + host, cookies), "", connected)).headers();
    }

    private static String sent(InjectRule rule, String cookies, String host) {
        return new InjectionService().apply(List.of(rule), Map.of(), new MutableHttpRequest("GET /me HTTP/1.1", List.of("Host: " + host, cookies), ""))
                .headers().stream().filter(line -> line.startsWith("Cookie")).findFirst().orElse("");
    }

    private static AuthProvider provider(String id, AuthInjectionLocation location) {
        return new AuthProvider(id, "Login", "", true, "login", "", "",
                List.of(new AuthInjectionRule("jar", "All cookies", true, location, location == AuthInjectionLocation.HEADER ? "X-A" : "", "{{auth.cookieJar}}", AuthInjectionMode.OVERRIDE)),
                List.of(), List.of(), AuthFallbackPolicy.LOGIN_ONLY, AuthRetryPolicy.LOGIN_AND_RETRY_ONCE, 3_600L, AuthKeepAliveConfig.disabled());
    }
}
