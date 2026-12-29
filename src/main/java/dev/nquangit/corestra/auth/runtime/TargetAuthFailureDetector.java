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

    /** The rules that read more than the status: an AND group stays whole, or goes when all it reads is the status. */
    public static java.util.List<AuthFailureRule> beyondStatus(java.util.List<AuthFailureRule> rules) {
        return rules.stream().filter(rule -> rule.type() != dev.nquangit.corestra.auth.AuthRuleType.STATUS_CODE
                || rule.options().group() != 0 && rules.stream().anyMatch(other -> other.enabled() && other.options().group() == rule.options().group()
                && other.options().appliesTo() != dev.nquangit.corestra.auth.AuthRuleScope.AUTH_FLOW && other.type() != dev.nquangit.corestra.auth.AuthRuleType.STATUS_CODE)).toList();
    }

    /** Whether {@code step} of {@code flow} sends a user's credential; {@code credentialKeys} = their names, which a rule may read without {@code credentials.} */
    public static boolean sendsCredentials(FlowDefinition flow, FlowStep step, java.util.Set<String> credentialKeys) {
        var request = step.requestTemplate();
        return !request.method().equalsIgnoreCase("GET") && PASSWORD.matcher(request.body()).find() // also one left as captured
                || CREDENTIAL.matcher(request.pathAndQuery() + "\n" + request.headerLines() + "\n" + request.body()).find()
                || FlowStepEffective.of(flow, step).injectRules().stream().anyMatch(rule -> rule.enabled()
                && (CREDENTIAL.matcher(rule.staticValue()).find() || rule.referencedVariableKeys().stream()
                        .anyMatch(key -> key.startsWith("credentials.") || credentialKeys.contains(key))));
    }

    private static final java.util.regex.Pattern CREDENTIAL = java.util.regex.Pattern.compile("\\{\\{\\s*(totp:\\s*)?credentials\\.");
    /** A password field of a form, JSON or multipart body. */
    private static final java.util.regex.Pattern PASSWORD = java.util.regex.Pattern.compile(
            "(?i)(?:password|passwd|passphrase|passcode|pwd|(?<![a-z])pass)(?:[\"\\]\\d_]|%5D)*\\s*(?:[=:]|(?<=\"[\\r\\n]{1,4}))");
}
