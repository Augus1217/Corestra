package dev.nquangit.corestra.session;

import dev.nquangit.corestra.access.repository.InMemoryAccessRepository;
import dev.nquangit.corestra.auth.AuthInjectionLocation;
import dev.nquangit.corestra.auth.AuthInjectionMode;
import dev.nquangit.corestra.auth.AuthInjectionRule;
import dev.nquangit.corestra.auth.AuthProfile;
import dev.nquangit.corestra.auth.AuthProvider;
import dev.nquangit.corestra.auth.runtime.AuthFlowRunResult;
import dev.nquangit.corestra.auth.runtime.AuthManager;
import dev.nquangit.corestra.auth.runtime.AuthRuleEvaluator;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.inject.InjectionService;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** An Auth Provider's Anonymous profile on live traffic: removes the provider's auth, never logs in. */
class AnonymousSessionTest {
    private final Clock clock = Clock.fixed(Instant.ofEpochMilli(1_000), ZoneOffset.UTC);
    private final InMemoryAccessRepository access = new InMemoryAccessRepository();
    private final SessionProfileRepository sessions = new SessionProfileRepository();
    private final AtomicInteger logins = new AtomicInteger();

    private SessionManager setup(boolean providerEnabled) {
        AuthProvider base = LinkedSessionAuthTest.provider();
        List<AuthInjectionRule> rules = new ArrayList<>(base.injectionRules());
        rules.add(new AuthInjectionRule("tenant", "Tenant", true, AuthInjectionLocation.HEADER, "X-Tenant-Token",
                "{{auth.tenant}}", AuthInjectionMode.OVERRIDE));
        rules.add(new AuthInjectionRule("sid", "Sid", true, AuthInjectionLocation.COOKIE, "app_state", "{{auth.sid}}",
                AuthInjectionMode.OVERRIDE));
        rules.add(new AuthInjectionRule("key", "Key", true, AuthInjectionLocation.QUERY, "k", "{{auth.k}}",
                AuthInjectionMode.OVERRIDE));
        access.saveAuthProvider(new AuthProvider(base.id(), base.name(), base.description(), providerEnabled, base.loginFlowId(),
                base.refreshFlowId(), base.validateFlowId(), rules, base.successRules(), base.failureRules(),
                base.fallbackPolicy(), base.targetRetryPolicy(), base.stateTtlSeconds()));
        access.saveAuthProfile(AuthProfile.anonymous("anon", "Anonymous - Web login", base.id()));
        AuthManager authManager = new AuthManager(access, (flowId, profile, p, env, purpose, mode) -> {
            logins.incrementAndGet();
            return AuthFlowRunResult.executed(true, "ok", 200, Map.of(), "", List.of());
        }, new AuthRuleEvaluator(), clock);
        SessionManager manager = LinkedSessionAuthTest.manager(sessions, access, authManager, clock);
        manager.createLinkedProfile("anon", "Anonymous - Web login", true).orElseThrow();
        return manager;
    }

    private SessionProfile anonymousSession(SessionManager manager) {
        return manager.profiles().stream().filter(p -> p.linkedAuthProfileId().equals("anon")).findFirst().orElseThrow();
    }

    @Test
    void anonymousProfileModelMarksTheProviderAndNeverLogsIn() {
        AuthProfile anon = AuthProfile.anonymous("a", "Anonymous - P", "p1");
        assertTrue(anon.anonymous());
        assertEquals("p1", anon.anonymousOf());
        assertTrue(anon.manualAuth());
        assertEquals("anonymous", anon.role());
        AuthProfile copy = new AuthProfile(anon.id(), "Renamed", anon.role(), anon.providerId(), anon.credentials(),
                anon.state(), false, anon.totpReuse());
        assertTrue(copy.anonymous(), "every copy keeps the marker");
        AuthProfile normal = new AuthProfile("b", "Bob", "user", "p1", Map.of(), null, true);
        assertFalse(normal.anonymous());
        assertFalse(normal.manualAuth());
        assertEquals("", normal.anonymousOf());
    }

    @Test
    void anonymousSessionNamesItsProvider() {
        SessionManager manager = setup(true);
        assertEquals(LinkedSessionAuthTest.provider().name(), manager.linkedAuthProviderName("anon"));
    }

    /** A 401 ends a session, but for someone without one it is a refusal; an answer rule that names the status has the last word. */
    @Test
    void anAnswerMeansWhatTheProfileItWasSentAsSays() {
        SessionManager manager = setup(true);
        access.saveAuthProvider(LinkedSessionAuthTest.provider().withFailureRules(List.of(
                new dev.nquangit.corestra.auth.AuthFailureRule("s", "Status 200", true, dev.nquangit.corestra.auth.AuthRuleType.STATUS_CODE, "200", ""),
                new dev.nquangit.corestra.auth.AuthFailureRule("f", "Status 403", true, dev.nquangit.corestra.auth.AuthRuleType.STATUS_CODE, "403", ""))));
        access.saveAuthProfile(new AuthProfile("bob", "Bob", "user", "provider", Map.of(), null, true));
        String bob = manager.createLinkedProfile("bob", "Bob", true).orElseThrow().id(), anon = anonymousSession(manager).id();
        var none = dev.nquangit.corestra.http.answer.AnswerRules.NONE;
        String request = "GET /a HTTP/1.1\r\nHost: h\r\n\r\n", ok = "HTTP/1.1 200 OK\r\n\r\n{}";
        var lost = dev.nquangit.corestra.http.answer.Answer.Meaning.SESSION_LOST;
        var refused = dev.nquangit.corestra.http.answer.Answer.Meaning.REFUSED;

        assertEquals(lost, manager.answer("", none, request, 401, "HTTP/1.1 401 X\r\n\r\n").meaning());
        assertEquals(refused, manager.answer(anon, none, request, 401, "HTTP/1.1 401 X\r\n\r\n").meaning());
        assertEquals(lost, manager.answer(bob, none, request, 200, ok).meaning(), "the failure rule of the provider");
        assertEquals(refused, manager.answer(bob, none, request, 403, "HTTP/1.1 403 X\r\n\r\n").meaning(), "a bare 403 is a refusal");
        var one = new dev.nquangit.corestra.auth.AuthRuleOptions(dev.nquangit.corestra.flow.control.StepConditionOperator.CONTAINS, 1, false, true, null);
        var group = List.of(new dev.nquangit.corestra.auth.AuthFailureRule("a", "401", true, dev.nquangit.corestra.auth.AuthRuleType.STATUS_CODE, "", "401", one),
                new dev.nquangit.corestra.auth.AuthFailureRule("b", "says error", true, dev.nquangit.corestra.auth.AuthRuleType.BODY_CONTAINS, "", "error", one));
        assertEquals(group, dev.nquangit.corestra.auth.runtime.TargetAuthFailureDetector.beyondStatus(group), "half a group never matches alone");
        assertEquals(List.of(), dev.nquangit.corestra.auth.runtime.TargetAuthFailureDetector.beyondStatus(group.subList(0, 1)));
        var status = List.of(new dev.nquangit.corestra.http.retry.RetryCondition(true, 1, dev.nquangit.corestra.http.retry.RetryConditionSource.STATUS, "",
                dev.nquangit.corestra.flow.control.StepConditionOperator.EQUALS, "200", false, false));
        var named = new dev.nquangit.corestra.http.answer.AnswerRules(List.of(new dev.nquangit.corestra.http.answer.AnswerRules.Rule("h", "", "", List.of(), status)));
        assertEquals(refused, manager.answer(bob, named, request, 200, ok).meaning());
        assertEquals(0, logins.get());
    }

    @Test
    void liveRequestsLoseTheProvidersAuthWithoutAnyLogin() {
        SessionManager manager = setup(true);
        SessionInjectionPlan plan = manager.prepareInjectionRules(anonymousSession(manager), LinkedSessionAuthTest.context());

        assertEquals(List.of(InjectRule.Target.REQUEST_STRIP_IDENTITY), plan.rules().stream().map(InjectRule::target).toList());
        var result = new InjectionService().apply(plan.rules(), Map.of(), new InjectionService.MutableHttpRequest(
                "GET /api?k=1&page=2 HTTP/1.1",
                List.of("Host: example.com", "Authorization: Bearer t", "X-Tenant-Token: x",
                        "Cookie: app_state=s; theme=dark; JSESSIONID=j", "Accept: */*"), ""));
        assertEquals("GET /api?page=2 HTTP/1.1", result.requestLine());
        assertEquals(List.of("Host: example.com", "Cookie: theme=dark", "Accept: */*"), result.headers());
        assertTrue(result.problems().isEmpty(), result.problems().toString());
        assertEquals(0, logins.get());
    }

    @Test
    void requestsDoNotRewriteTheAnonymousProfileOrNotifyEachTime() {
        SessionManager manager = setup(true);
        SessionProfile profile = anonymousSession(manager);
        manager.prepareInjectionRules(profile, LinkedSessionAuthTest.context());
        SessionProfile afterFirst = sessions.profile(profile.id()).orElseThrow();
        List<SessionProfileChangeEvent> events = new java.util.ArrayList<>();
        manager.addProfileChangeListener(events::add);

        for (int i = 0; i < 3; i++) manager.prepareInjectionRules(profile, LinkedSessionAuthTest.context());

        assertSame(afterFirst, sessions.profile(profile.id()).orElseThrow(), "the profiles document is not written again");
        assertTrue(events.isEmpty(), events.toString());
    }

    @Test
    void unchangedStateIsNotSavedAgain() {
        sessions.saveProfile(SessionProfile.general());
        SessionProfile general = sessions.profile(SessionProfile.GENERAL_ID).orElseThrow();
        assertSame(general, sessions.updateState(SessionProfile.GENERAL_ID, state -> state).orElseThrow());
    }

    @Test
    void savingAProfileFromAFormKeepsTheStateStoredMeanwhile() {
        SessionManager manager = setup(true);
        sessions.saveProfile(SessionProfile.general());
        SessionProfile form = sessions.profile(SessionProfile.GENERAL_ID).orElseThrow(); // the form's copy
        sessions.updateState(SessionProfile.GENERAL_ID, ignored -> new SessionState(Map.of("token", "fresh"), 5, 0, 5));

        manager.saveProfile(form.withEnabled(!form.enabled()));

        SessionProfile saved = sessions.profile(SessionProfile.GENERAL_ID).orElseThrow();
        assertEquals(!form.enabled(), saved.enabled());
        assertEquals("fresh", saved.state().values().get("token"), "the form's old state must not overwrite a new token");
    }

    @Test
    void worksWhileTheProviderIsDisabled() {
        SessionManager manager = setup(false);
        SessionInjectionPlan plan = manager.prepareInjectionRules(anonymousSession(manager), LinkedSessionAuthTest.context());
        assertEquals(1, plan.rules().size());
        assertTrue(plan.rules().getFirst().staticValue().contains("x-tenant-token"));
    }

    @Test
    void movingInTheListSkipsTheUnlistedAnonymousProfile() {
        SessionManager manager = setup(true);
        for (String id : List.of("a", "b")) sessions.saveProfile(new SessionProfile(id, id, true, false,
                SessionScope.burpTargetScope(), SessionAuthConfig.defaults(), SessionSchedulerConfig.disabled(),
                SessionState.empty(), List.of(), List.of()));
        manager.moveProfileNextTo(anonymousSession(manager).id(), "a", true); // a, Anonymous, b
        manager.moveProfileNextTo("b", "a", false);
        assertEquals(List.of("b", "a"), listed(manager));
        manager.moveProfileNextTo("b", "a", true);
        assertEquals(List.of("a", "b"), listed(manager));
    }

    private static List<String> listed(SessionManager manager) {
        return manager.listedProfiles().stream().filter(p -> !p.isGeneral()).map(SessionProfile::id).toList();
    }

    @Test
    void theSessionProfileIsReadOnlyAlwaysOnAndNotListed() {
        SessionManager manager = setup(true);
        SessionProfile session = anonymousSession(manager);
        assertTrue(session.enabled());
        assertTrue(manager.anonymousManaged(session));

        SessionProfile edited = manager.saveProfile(session.withConfig("Mine", SessionScope.burpTargetScope(),
                session.authConfig(), session.scheduler(), List.of(), List.of()).withEnabled(false));
        assertEquals(session.name(), edited.name());
        assertEquals(session.scope(), edited.scope());
        assertTrue(edited.enabled(), "always on");
        assertFalse(manager.listedProfiles().stream().anyMatch(p -> p.id().equals(session.id())));

        sessions.saveProfile(session.withEnabled(false)); // stored off by an older version or an import
        manager.enableAnonymousProfiles();
        assertTrue(anonymousSession(manager).enabled());

        assertThrows(IllegalArgumentException.class, () -> manager.deleteProfile(session.id()));
        assertThrows(IllegalArgumentException.class, () -> manager.duplicateProfile(session.id()));
        access.deleteAuthProfile("anon"); // the provider (and its Anonymous profile) went away
        assertEquals(1, manager.deleteLinkedProfiles("anon"));
    }
}
