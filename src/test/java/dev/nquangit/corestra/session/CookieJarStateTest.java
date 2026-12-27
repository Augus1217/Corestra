package dev.nquangit.corestra.session;

import dev.nquangit.corestra.access.repository.InMemoryAccessRepository;
import dev.nquangit.corestra.auth.*;
import dev.nquangit.corestra.auth.runtime.*;
import dev.nquangit.corestra.flow.execution.TestFlowEngineFactory;
import dev.nquangit.corestra.http.cookie.CookieJar;
import dev.nquangit.corestra.http.extract.ExtractionService;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static dev.nquangit.corestra.session.StateEntry.Bucket.*;
import static org.junit.jupiter.api.Assertions.*;

/** The State tab of a user whose session is a cookie jar: one entry per cookie, and nothing the jar cannot hold is dropped unsaid. */
class CookieJarStateTest {
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(61_000), ZoneOffset.UTC);
    private static final String JAR = """
            sid=1; Domain=app.test; HostOnly; Path=/
            adm=2=x; Domain=app.test; Path=/admin; Expires=2030-01-01T00:00:00Z
            old=; Domain=app.test; HostOnly; Path=/; Removed
            any=3; Path=/""";
    private final InMemoryAccessRepository access = new InMemoryAccessRepository();
    private SessionManager manager;

    @Test
    void everyCookieIsOneEntryThatSaysWhereItGoesAndWhenItEnds() {
        manager(AuthInjectionLocation.COOKIE_JAR, Map.of("cookieJar", JAR, "csrf", "t"));
        List<StateEntry> cookies = cookies();
        assertEquals(List.of("sid", "adm", "old", "any"), cookies.stream().map(StateEntry::key).toList());
        assertEquals(List.of("app.test", ".app.test /admin", "app.test", "any host"), cookies.stream().map(StateEntry::place).toList());
        assertEquals("2=x", cookies.get(1).value());
        assertEquals(Instant.parse("2030-01-01T00:00:00Z").toEpochMilli(), cookies.get(1).endsAt());
        assertEquals(0L, cookies.get(0).endsAt());
        assertTrue(cookies.get(2).deleted());
        assertTrue(snapshot().entries().contains(new StateEntry(VARIABLE, "csrf", "t")));
        assertEquals(5, snapshot().entries().size(), "the text itself is no entry");

        assertTrue(save(snapshot().entries()).succeeded());
        assertEquals(JAR, jar(), "saving what is shown changes nothing");
    }

    @Test
    void editAddAndRemoveActOnTheJar() {
        manager(AuthInjectionLocation.COOKIE_JAR, Map.of("cookieJar", JAR));
        List<StateEntry> cookies = new ArrayList<>(cookies());
        cookies.set(1, cookies.get(1).cookie("adm", "new", ".app.test", "/admin", 61_000));
        cookies.set(2, cookies.get(2).cookie("old", "back", "app.test", "/", 61_000));
        cookies.removeLast();
        cookies.add(new StateEntry(JAR_COOKIE, "", "").cookie("lang", "vi", "", "", 61_000));
        SessionAuthenticationResult result = save(cookies);
        assertTrue(result.succeeded(), result.reason());
        assertEquals("""
                sid=1; Domain=app.test; HostOnly; Path=/
                adm=new; Domain=app.test; Path=/admin; Expires=2030-01-01T00:00:00Z
                old=back; Domain=app.test; HostOnly; Path=/
                lang=vi; Path=/""", jar());
    }

    @Test
    void whatTheJarCannotReadIsRefusedWithTheReason() {
        manager(AuthInjectionLocation.COOKIE_JAR, Map.of("cookieJar", JAR));
        refused("';'", cookie("a", "1; Path=/x", "", "/"));
        refused("';'", cookie("a", "1\nb=2", "", "/"));
        refused("'='", cookie("a=b", "1", "", "/"));
        assertNull(cookie("a b", "1", "", "/").cookieProblem(), "odd, but a server may set it");
        refused("start with '/'", cookie("a", "1", "", "admin"));
        refused("scheme and port", cookie("a", "1", "https://app.test", "/"));
        refused("scheme and port", cookie("a", "1", "app.test:8443", "/"));
        refused("Two cookies are named 'sid'", cookie("sid", "2", "app.test", "/"));
        refused("add each one", new StateEntry(VARIABLE, "cookieJar", "a=1"));
        refused("more cookies than one session keeps", IntStream.range(0, 300).mapToObj(i -> cookie("c" + i, "1", "", "/")).toArray(StateEntry[]::new));
        assertEquals(JAR, jar());
        List<StateEntry> odd = StateEntry.cookies("no cookie\n" + JAR);
        assertEquals("no cookie", odd.getFirst().key(), "a line that is no cookie stays visible");
        assertNotNull(odd.getFirst().cookieProblem());
    }

    @Test
    void withoutTheRuleAVariableOfThatNameIsAVariable() {
        manager(AuthInjectionLocation.COOKIE, Map.of("cookieJar", "mine"));
        assertEquals(List.of(new StateEntry(VARIABLE, "cookieJar", "mine")), snapshot().entries());
        assertTrue(save(List.of(new StateEntry(VARIABLE, "cookieJar", "other"))).succeeded());
        assertEquals("other", manager.requestTemplateValues("linked").get("auth.cookieJar"));
    }

    @Test
    void theJarIsNoVariableToPick() {
        manager(AuthInjectionLocation.COOKIE_JAR, Map.of("cookieJar", JAR, "csrf", "t"));
        assertEquals(Map.of("auth.csrf", "t"), manager.requestTemplateValues("linked"));
    }

    @Test
    void takenCookiesReplaceTheOnesOfThatHostOnly() {
        CookieJar taken = CookieJar.parse(JAR + "\nsid=9; Domain=other.test; HostOnly; Path=/").taken("app.test:443", List.of("Cookie: sid=new; x=1"));
        assertEquals("""
                old=; Domain=app.test; HostOnly; Path=/; Removed
                any=3; Path=/
                sid=9; Domain=other.test; HostOnly; Path=/
                sid=new; Domain=app.test; HostOnly; Path=/
                x=1; Domain=app.test; HostOnly; Path=/""", taken.text());
    }

    private static StateEntry cookie(String name, String value, String host, String path) {
        return new StateEntry(JAR_COOKIE, "", "").cookie(name, value, host, path, 0L);
    }

    private void refused(String reason, StateEntry... added) {
        List<StateEntry> entries = new ArrayList<>(snapshot().entries());
        entries.addAll(List.of(added));
        SessionAuthenticationResult result = save(entries);
        assertFalse(result.succeeded(), reason);
        assertTrue(result.reason().contains(reason), result.reason());
    }

    private StateSnapshot snapshot() {
        return manager.stateSnapshot("linked").orElseThrow();
    }

    private List<StateEntry> cookies() {
        return snapshot().entries().stream().filter(entry -> entry.bucket() == JAR_COOKIE).toList();
    }

    private SessionAuthenticationResult save(List<StateEntry> entries) {
        return manager.replaceState("linked", entries, 0L, snapshot().updatedAt());
    }

    private String jar() {
        return access.authProfile("alice").orElseThrow().state().variables().get("cookieJar");
    }

    private void manager(AuthInjectionLocation location, Map<String, String> variables) {
        access.saveAuthProvider(new AuthProvider("provider", "Provider", "", true, "login", "", "",
                List.of(new AuthInjectionRule("r", "All cookies", true, location, "x", "{{auth.cookieJar}}", AuthInjectionMode.OVERRIDE)),
                List.of(), List.of(), AuthFallbackPolicy.LOGIN_ONLY, AuthRetryPolicy.NO_RETRY, 180L, AuthKeepAliveConfig.disabled()));
        access.saveAuthProfile(new AuthProfile("alice", "Alice", "USER", "provider", Map.of(),
                new AuthState(variables, Map.of(), Map.of(), 0L, 1_000), true));
        SessionProfileRepository repository = new SessionProfileRepository();
        repository.saveProfile(new SessionProfile("linked", "linked", true, false, SessionScope.custom(List.of()), "alice",
                SessionAuthConfig.defaults(), SessionSchedulerConfig.disabled(), SessionState.empty(), List.of(), List.of()));
        AuthManager auth = new AuthManager(access, (flowId, actor, provider, env, purpose, mode) -> {
            throw new AssertionError("Editing state sends nothing");
        }, new AuthRuleEvaluator(), CLOCK);
        manager = new SessionManager(repository, List::of, TestFlowEngineFactory.withHttpClient(req -> { throw new AssertionError("no send"); }),
                new ExtractionService(), CLOCK, access, auth, new AuthInjectionRuleRenderer());
    }
}
