package dev.nquangit.corestra.access.runner;

import dev.nquangit.corestra.auth.runtime.TargetAuthFailureDetector;

import burp.api.montoya.http.message.HttpHeader;
import burp.api.montoya.http.message.responses.HttpResponse;
import dev.nquangit.corestra.auth.AuthProfile;
import dev.nquangit.corestra.auth.AuthProvider;
import dev.nquangit.corestra.auth.AuthRetryPolicy;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.auth.runtime.AuthManager;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.integration.HttpClient;

import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;

import static dev.nquangit.corestra.access.runner.RunnerSupport.isManual;

/** Sends a prepared Access target request and decides whether a target auth failure gets one retry. */
final class TargetSender {
    private final HttpClient httpClient;
    private final StoredRequestHttpRequestAdapter requestAdapter;
    private final AuthManager authManager;
    private final AccessTargetRequestPreparer preparer;
    private final TargetAuthFailureDetector targetAuthFailureDetector;
    private final Whoami whoami;

    /** {@link SingleAccessTestRunner#whoami}: whether the user's session works right now. */
    interface Whoami {
        SingleAccessTestRunner.WhoamiResult check(AuthProfile actor, AuthProvider provider, Map<String, String> env,
                                                  dev.nquangit.corestra.variable.RenderMode mode);
    }

    TargetSender(HttpClient httpClient, StoredRequestHttpRequestAdapter requestAdapter, AuthManager authManager,
                 TargetAuthFailureDetector targetAuthFailureDetector, AccessTargetRequestPreparer preparer, Whoami whoami) {
        this.preparer = preparer;
        this.whoami = whoami;
        this.httpClient = httpClient;
        this.requestAdapter = requestAdapter;
        this.authManager = authManager;
        this.targetAuthFailureDetector = targetAuthFailureDetector;
    }

    SentTargetRequest send(PreparedAccessRequest prepared) {
        StoredRequestTemplate request = prepared.request().orElseThrow();
        HttpResponse response = httpClient.send(requestAdapter.toHttpRequest(request));
        String session = preparer.received(prepared.csrf(), response);
        return new SentTargetRequest(request, prepared.rawRequest(), response, rawResponse(response), prepared.csrf(), session);
    }

    /** A redirect to the login page that came right after a login: another login would bring the same answer. It says nothing about the row. */
    private record Settled(long login, long at) { }

    private static final long SETTLED_MILLIS = 30_000L;
    private final Map<String, Settled> settled = new java.util.concurrent.ConcurrentHashMap<>();

    private java.util.Optional<String> loginRedirect(AuthProfile actor, AuthProvider provider, SentTargetRequest sent) {
        if (authManager == null || actor == null) return java.util.Optional.empty();
        StoredRequestTemplate request = sent.request();
        String host = request.headerLines().stream().filter(line -> line.regionMatches(true, 0, "Host:", 0, 5)).findFirst()
                .map(line -> line.substring(5).strip()).orElse(request.host());
        return authManager.loginRedirect(actor, provider, host, request.pathAndQuery(), sent.response().statusCode(), sent.rawResponse());
    }

    private boolean settled(AuthProfile actor) {
        Settled last = settled.get(actor.id());
        return last != null && last.login() == authManager.storedSessions(actor.id()) && System.currentTimeMillis() - last.at() < SETTLED_MILLIS;
    }

    /** {@code sent} was resent after a new login: a redirect to the login page is then no reason for another one. */
    void resent(AuthProfile actor, AuthProvider provider, SentTargetRequest sent) {
        if (loginRedirect(actor, provider, sent).isPresent()) {
            settled.put(actor.id(), new Settled(authManager.storedSessions(actor.id()), System.currentTimeMillis()));
        }
    }

    /** {@code warnings}, and what the answer did to the user's session. */
    static java.util.List<String> noted(java.util.List<String> warnings, SentTargetRequest sent) {
        if (sent.session().isEmpty()) return warnings;
        java.util.List<String> all = new ArrayList<>(warnings);
        all.add(sent.session());
        return all;
    }

    void logAuthRetry(AuthProfile actor, AuthProvider provider, SentTargetRequest sent) {
        if (!CorestraLog.isEnabled(CorestraLog.Level.INFO)) return;
        try {
            java.util.Optional<String> page = targetAuthFailureDetector.isAuthFailure(provider, sent.response().statusCode(), sent.rawResponse())
                    ? java.util.Optional.empty() : loginRedirect(actor, provider, sent);
            if (page.isPresent()) {
                CorestraLog.info(CorestraLog.Area.ACCESS, actor.name(), "Target answered with a redirect to the login page " + page.get()
                                + " (HTTP " + sent.response().statusCode() + "); re-authenticating and resending once",
                        CorestraLog.details("provider", provider.name(), "policy", provider.targetRetryPolicy()));
                return;
            }
            String rule = dev.nquangit.corestra.auth.runtime.AuthRuleMatcher.firstMatch(
                    dev.nquangit.corestra.auth.runtime.AuthRuleMatcher.Rule.of(provider.failureRules()),
                    dev.nquangit.corestra.auth.AuthRuleScope.TARGET,
                    new dev.nquangit.corestra.auth.runtime.AuthRuleMatcher.Subject(
                            sent.response().statusCode(), sent.rawResponse(), Map.of()),
                    new ArrayList<>()).orElse("?");
            CorestraLog.info(CorestraLog.Area.ACCESS, actor.name(), "Target response matched failure rule \""
                            + rule + "\" (HTTP " + sent.response().statusCode() + "); re-authenticating and resending once",
                    CorestraLog.details("provider", provider.name(), "policy", provider.targetRetryPolicy()));
        } catch (RuntimeException ignored) {
            // Logging must never change a run result.
        }
    }

    boolean shouldRetryAuth(
            AuthProfile authProfile,
            AuthProvider authProvider,
            SentTargetRequest sent) {
        return authManager != null
                && authProvider != null
                && authProvider.enabled()
                && !isManual(authProfile)
                && authProvider.targetRetryPolicy() != AuthRetryPolicy.NO_RETRY
                && AuthManager.canLogIn(authProvider) // nothing to retry with: the row keeps the target's answer
                && (targetAuthFailureDetector.isAuthFailure(
                        authProvider,
                        sent.response().statusCode(),
                        sent.rawResponse())
                || loginRedirect(authProfile, authProvider, sent).isPresent() && !settled(authProfile));
    }

    /** {@code evaluation} of a row's answer, or REVIEW when the answer says that the actor's own session is not valid. */
    dev.nquangit.corestra.access.evaluate.EvaluationResult sessionChecked(dev.nquangit.corestra.access.evaluate.EvaluationResult evaluation,
            AuthProfile actor, AuthProvider provider, dev.nquangit.corestra.access.matrix.ExpectedResult expected, SentTargetRequest sent,
            Map<String, String> env, dev.nquangit.corestra.variable.RenderMode mode) {
        java.util.List<String> notes = new ArrayList<>(evaluation.warnings());
        java.util.Optional<String> dead = deadSession(actor, provider, expected, sent, env, mode, notes);
        return RunnerSupport.sessionChecked(new dev.nquangit.corestra.access.evaluate.EvaluationResult(evaluation.verdict(), evaluation.reason(), notes), dead);
    }

    /**
     * Why the final target response says the actor's own session is not valid, or empty. A dead session makes
     * every expectation meaningless (a 401 on a DENY row is not a deny), so the row needs review. A redirect to the login
     * page is what an app answers to both an ended session and a user it refuses: only the provider's Whoami tells them apart.
     */
    private java.util.Optional<String> deadSession(AuthProfile actor, AuthProvider provider,
                                                   dev.nquangit.corestra.access.matrix.ExpectedResult expected, SentTargetRequest sent,
                                                   Map<String, String> env, dev.nquangit.corestra.variable.RenderMode mode, java.util.List<String> notes) {
        if (actor == null || actor.anonymous()) {
            return java.util.Optional.empty();
        }
        int status = sent.response().statusCode();
        boolean denies = expected == dev.nquangit.corestra.access.matrix.ExpectedResult.DENY || expected == dev.nquangit.corestra.access.matrix.ExpectedResult.READ_ONLY;
        if (provider != null && !isManual(actor)) {
            java.util.Optional<String> rule = targetAuthFailureDetector.matchedRule(provider, status, sent.rawResponse());
            // A retry policy with nothing to log in with: no fresh login has shown that this 403 is not the session's end.
            boolean unproven = provider.targetRetryPolicy() != AuthRetryPolicy.NO_RETRY && !AuthManager.canLogIn(provider);
            if (rule.isPresent() && status == 403 && !unproven && (expected == dev.nquangit.corestra.access.matrix.ExpectedResult.DENY
                    || expected == dev.nquangit.corestra.access.matrix.ExpectedResult.READ_ONLY)) {
                // A 403 is the deny such a row expects: only a rule that reads more than the status proves a dead session.
                rule = targetAuthFailureDetector.matchedRule(provider.withFailureRules(provider.failureRules().stream()
                        .filter(failure -> failure.type() != dev.nquangit.corestra.auth.AuthRuleType.STATUS_CODE).toList()),
                        status, sent.rawResponse());
            }
            if (rule.isPresent()) {
                return java.util.Optional.of("Actor session invalid: the response matched failure rule \""
                        + rule.get() + "\" of " + provider.name() + " (HTTP " + status + ")");
            }
            java.util.Optional<String> page = loginRedirect(actor, provider, sent);
            if (page.isPresent()) {
                String redirected = "answered with a redirect to the login page " + page.get() + " (HTTP " + status + ")";
                if (!denies) {
                    return java.util.Optional.of("Actor session invalid: " + redirected);
                }
                if (provider.whoami() == null) {
                    return java.util.Optional.of("Not clear whether this is a refusal or an ended session: " + redirected
                            + ". A Whoami request on Auth Provider '" + provider.name() + "' settles it: add one and run the row again");
                }
                SingleAccessTestRunner.WhoamiResult check = whoami.check(actor, provider, env, mode);
                if (check.ok()) {
                    notes.add("Answered with a redirect to the login page " + page.get() + ", and the Whoami check right after it passed: read as a refusal of a logged-in user");
                    return java.util.Optional.empty();
                }
                settled.remove(actor.id()); // the next row needs a login
                return java.util.Optional.of("Actor session invalid: " + redirected + ", and the Whoami check right after it failed: " + check.reason());
            }
        }
        if (denies && provider != null && !isManual(actor) && sentWithoutSession(actor, provider, sent.request())) {
            return java.util.Optional.of("Sent without a session: no stored cookie of " + actor.name() + " belongs to this host and path, so the answer is not about "
                    + actor.name() + " (HTTP " + status + ")");
        }
        if (isManual(actor) && expected == dev.nquangit.corestra.access.matrix.ExpectedResult.DENY && status == 401) {
            return java.util.Optional.of("Actor session may be invalid: HTTP 401 for manual actor " + actor.name()
                    + " on a DENY row; check its credentials before trusting the deny");
        }
        return java.util.Optional.empty();
    }

    /** Whether cookies are all that identifies the actor, and {@code request} carries none of them. */
    private boolean sentWithoutSession(AuthProfile actor, AuthProvider provider, StoredRequestTemplate request) {
        if (!provider.keepsCookies() || !actor.state().headers().isEmpty() || !actor.state().cookies().isEmpty()
                || provider.injectionRules().stream().anyMatch(rule -> rule.enabled() && rule.location() != dev.nquangit.corestra.auth.AuthInjectionLocation.COOKIE_JAR)) return false;
        var jar = dev.nquangit.corestra.http.cookie.CookieJar.parse(preparer.cookies(actor)); // as it is now: an earlier step may have renamed the session's cookie
        String named = request.headerLines().stream().filter(line -> line.regionMatches(true, 0, "Host:", 0, 5)).findFirst().map(line -> line.substring(5).strip()).orElse(request.host());
        return java.util.Collections.disjoint(dev.nquangit.corestra.http.cookie.CookieJar.pairs(request.headerLines()).keySet(), jar.sessionNames(jar.host(named, request.host())));
    }

    static String rawResponse(HttpResponse response) {
        StringBuilder raw = new StringBuilder();
        raw.append(response.httpVersion()).append(' ')
                .append(response.statusCode()).append(' ')
                .append(response.reasonPhrase()).append('\n');
        for (HttpHeader header : response.headers()) {
            raw.append(header).append('\n');
        }
        raw.append('\n');
        raw.append(response.bodyToString());
        return raw.toString();
    }

    /** {@code session} = what the answer did to the user's session, for a warning; blank = nothing. */
    record SentTargetRequest(
            StoredRequestTemplate request,
            String rawRequest,
            HttpResponse response,
            String rawResponse,
            dev.nquangit.corestra.http.csrf.ActorCsrf.Fit csrf,
            String session) {
        SentTargetRequest {
            request = Objects.requireNonNull(request, "request");
            rawRequest = Objects.requireNonNull(rawRequest, "rawRequest");
            response = Objects.requireNonNull(response, "response");
            rawResponse = Objects.requireNonNull(rawResponse, "rawResponse");
        }
    }
}
