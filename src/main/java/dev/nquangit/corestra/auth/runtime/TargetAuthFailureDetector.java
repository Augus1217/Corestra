package dev.nquangit.corestra.auth.runtime;


import dev.nquangit.corestra.auth.AuthFailureRule;
import dev.nquangit.corestra.auth.AuthProvider;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.FlowStepEffective;

import java.util.Objects;

/**
 * Decides whether a target response means the actor's session was lost, using the Auth Provider's
 * enabled failure rules. Shared by Access Testing, Race and live Session Handler traffic so every
 * path interprets the user's rules identically.
 */
public final class TargetAuthFailureDetector {
    /**
     * Returns whether an enabled provider failure rule matches the response.
     *
     * @param provider auth provider whose failure rules are evaluated
     * @param statusCode response status code
     * @param rawResponse raw response text (status line, headers, blank line, body)
     * @return true when a failure rule matches
     */
    public boolean isAuthFailure(AuthProvider provider, int statusCode, String rawResponse) {
        Objects.requireNonNull(provider, "provider");
        return isAuthFailure(provider.failureRules(), statusCode, rawResponse);
    }

    /**
     * Returns whether an enabled failure rule matches the response. Used directly by standalone
     * Session Handler profiles, which own their failure rules instead of an Auth Provider.
     *
     * @param rules failure rules to evaluate
     * @param statusCode response status code
     * @param rawResponse raw response text (status line, headers, blank line, body)
     * @return true when a failure rule matches
     */
    public boolean isAuthFailure(java.util.List<AuthFailureRule> rules, int statusCode, String rawResponse) {
        return matchedRule(rules, statusCode, rawResponse).isPresent();
    }

    /** Name of the first enabled provider failure rule matching the response, or empty. */
    public java.util.Optional<String> matchedRule(AuthProvider provider, int statusCode, String rawResponse) {
        Objects.requireNonNull(provider, "provider");
        return matchedRule(provider.failureRules(), statusCode, rawResponse);
    }

    /** Name of the first enabled failure rule (or AND group) matching the response, or empty. */
    public java.util.Optional<String> matchedRule(java.util.List<AuthFailureRule> rules, int statusCode, String rawResponse) {
        if (rules == null) {
            return java.util.Optional.empty();
        }
        return dev.nquangit.corestra.auth.runtime.AuthRuleMatcher.firstMatch(
                dev.nquangit.corestra.auth.runtime.AuthRuleMatcher.Rule.of(rules),
                dev.nquangit.corestra.auth.AuthRuleScope.TARGET,
                new dev.nquangit.corestra.auth.runtime.AuthRuleMatcher.Subject(statusCode, rawResponse, java.util.Map.of()),
                new java.util.ArrayList<>());
    }

    /**
     * The page of {@code login} a target answer redirects to: how an app with a cookie session says that it is over. Its login
     * pages are the steps up to the last one that sends a credential. Empty when the request itself asked for one of them.
     *
     * @param credentials names of the user's credentials, which a rule may read without {@code credentials.}
     * @param host host the request named, with or without port
     * @param target path and query it asked for
     */
    // shortcut: a page the login flow only passes on its way (/home before /login) counts too, exclude it when an app redirects there while logged in
    public java.util.Optional<String> loginRedirect(FlowDefinition login, java.util.Set<String> credentials, String host, String target,
                                                    int status, String rawResponse) {
        if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) return java.util.Optional.empty();
        String location = rawResponse.lines().takeWhile(line -> !line.isBlank()).filter(line -> line.regionMatches(true, 0, "Location:", 0, 9))
                .findFirst().map(line -> line.substring(9).strip().split("[?#]", 2)[0]).orElse("");
        if (location.isEmpty()) return java.util.Optional.empty();
        java.net.URI from, to;
        try {
            from = java.net.URI.create("http://" + host + path(target).replaceAll("[^\\w/.~-]", "_"));
            to = from.resolve(location);
        } catch (IllegalArgumentException unreadable) { return java.util.Optional.empty(); }
        java.util.Set<String> pages = loginPages(login, credentials);
        return holds(pages, to.getAuthority(), to.getPath()) && !holds(pages, host, path(target))
                ? java.util.Optional.of(to.getPath()) : java.util.Optional.empty();
    }

    /**
     * Whether a request is one {@code login} sends a credential with: its answer is about whoever logs in with it, not about
     * the user it was sent as.
     */
    // shortcut: known by method, host and path, so an app with one address for everything (/graphql) learns nothing from its answers; compare the body when that matters
    public static boolean isLogin(FlowDefinition login, java.util.Set<String> credentialKeys, String method, String host, String target) {
        return login.steps().stream().filter(FlowStep::enabled).anyMatch(step -> step.requestTemplate().method().equalsIgnoreCase(method)
                && holds(java.util.Set.of(page(step.requestTemplate().host(), path(step.requestTemplate().pathAndQuery()))), host, path(target)) && sendsCredentials(login, step, credentialKeys));
    }

    private static java.util.Set<String> loginPages(FlowDefinition login, java.util.Set<String> credentials) {
        java.util.List<FlowStep> steps = login.steps().stream().filter(FlowStep::enabled).toList();
        java.util.Set<String> pages = new java.util.HashSet<>(), upTo = new java.util.HashSet<>();
        for (FlowStep step : steps) {
            var request = step.requestTemplate();
            String path = path(request.pathAndQuery());
            if (!path.equals("/")) upTo.add(page(request.host(), path));
            if (sendsCredentials(login, step, credentials)) pages.addAll(upTo);
        }
        return pages;
    }

    /** Whether {@code step} of {@code flow} sends a user's credential; {@code credentialKeys} = their names, which a rule may read without {@code credentials.} */
    public static boolean sendsCredentials(FlowDefinition flow, FlowStep step, java.util.Set<String> credentialKeys) {
        var request = step.requestTemplate();
        return CREDENTIAL.matcher(request.pathAndQuery() + "\n" + request.headerLines() + "\n" + request.body()).find()
                || FlowStepEffective.of(flow, step).injectRules().stream().anyMatch(rule -> rule.enabled()
                && (CREDENTIAL.matcher(rule.staticValue()).find() || rule.referencedVariableKeys().stream()
                        .anyMatch(key -> key.startsWith("credentials.") || credentialKeys.contains(key))));
    }

    private static final java.util.regex.Pattern CREDENTIAL = java.util.regex.Pattern.compile("\\{\\{\\s*(totp:\\s*)?credentials\\.");

    private static boolean holds(java.util.Set<String> pages, String authority, String path) {
        return pages.contains(page(authority, path)) || pages.contains(page("{{", path));
    }

    /** Without a session id written into the path ({@code /login;jsessionid=…}); a templated host ({@code {{env.host}}}) stands for any. */
    private static String page(String authority, String path) {
        String host = Objects.requireNonNullElse(authority, "");
        return (host.contains("{{") ? "*" : host.toLowerCase(java.util.Locale.ROOT).replaceFirst(":\\d+$", "")) + " " + path.replaceAll(";[^/]*", "");
    }

    private static String path(String target) {
        return Objects.requireNonNullElse(target, "/").split("[?#]", 2)[0];
    }
}
