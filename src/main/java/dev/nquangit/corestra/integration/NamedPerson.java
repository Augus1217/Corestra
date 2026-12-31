package dev.nquangit.corestra.integration;

import burp.api.montoya.http.message.requests.HttpRequest;
import dev.nquangit.corestra.auth.runtime.AuthInjectionRuleRenderer;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.inject.IdentityScrubber;
import dev.nquangit.corestra.http.inject.InjectionService.MutableHttpRequest;
import dev.nquangit.corestra.http.inject.RequestMutationResult;

import java.util.List;
import java.util.Map;

/** The identity of somebody else in a request that names its person: which fields hold one, and what a step sends of it. */
public final class NamedPerson {
    private NamedPerson() { }

    /**
     * The {@link IdentityScrubber#identity} values of a request that its session leaves as they are: a server may go by them.
     *
     * @param before the request before the session's {@code rules}, {@code after} with them
     */
    static Map<String, List<String>> stays(IdentityScrubber known, MutableHttpRequest before, String afterLine, List<String> afterHeaders, List<InjectRule> rules) {
        Map<String, List<String>> stays = known.identity(before.requestLine(), before.headers(), before.defaultAuthority(), false);
        if (stays.isEmpty()) return stays;
        Map<String, List<String>> after = IdentityScrubber.fields(afterLine, afterHeaders);
        stays.replaceAll((field, values) -> values.stream().filter(after.getOrDefault(field, List.of())::contains).toList());
        stays.entrySet().removeIf(field -> field.getValue().isEmpty() || rules.stream().anyMatch(rule -> writes(rule, field.getKey())));
        return stays;
    }

    static final String STAYS = " stays as written: the session of ";

    /** @param waits the session is to set the field, but has no value for it yet */
    public static String staysNote(String field, String person, boolean waits) {
        return Character.toUpperCase(field.charAt(0)) + field.substring(1) + STAYS + person + (waits ? " has no value for it yet" : " does not set it")
                + ". A server may take that identity instead; turn on \"" + STRIP + "\" in the provider to remove it";
    }

    /** The option of an Auth Provider, as its switch is called. */
    public static final String STRIP = "Strip captured identity";

    /** Whether {@code rule} replaces {@code field}, also when it writes the value that is there. */
    public static boolean writes(InjectRule rule, String field) {
        return switch (rule.target()) {
            case REQUEST_COOKIE_JAR -> field.startsWith(IdentityScrubber.COOKIE); // the jar takes out what it does not hold
            case REQUEST_AWS_SIGV4 -> field.equalsIgnoreCase("Authorization") || field.regionMatches(true, 0, "X-Amz-", 0, 6);
            default -> rule.writeStrategy() == InjectRule.WriteStrategy.OVERWRITE && aimsAt(rule, field);
        };
    }

    /** Whether {@code field} is what {@code rule} is about, whatever it does with it. */
    public static boolean aimsAt(InjectRule rule, String field) {
        String at = rule.targetSelector() == null ? "" : rule.targetSelector().strip();
        return switch (rule.target()) {
            case REQUEST_HEADER -> field.equalsIgnoreCase(at) || at.equalsIgnoreCase("Cookie") && field.startsWith(IdentityScrubber.COOKIE);
            case REQUEST_COOKIE -> field.equals(IdentityScrubber.COOKIE + at);
            case REQUEST_QUERY_PARAMETER -> field.equalsIgnoreCase(IdentityScrubber.QUERY + at);
            case REQUEST_AWS_SIGV4 -> writes(rule, field);
            default -> false;
        };
    }

    /**
     * The request of a step that names {@code person}, without what was captured with it and is surely a person's. What the step
     * wrote itself stays, and so do the body and the keys of an application.
     *
     * @param known null when the names of the person's session are not known: nothing is taken out
     */
    public static HttpRequest withoutCaptured(HttpRequest request, String person, IdentityScrubber known) {
        TransportOptions.About step = TransportOptions.about();
        if (step == null) return request; // no step: nobody knows what was captured
        step.sentAs(person);
        if (known == null || step.own() == null) return request;
        MutableHttpRequest message = HttpRequestMutationAdapter.message(request);
        Map<String, List<String>> captured = known.identity(message.requestLine(), message.headers(), message.defaultAuthority(), true);
        captured.replaceAll((field, values) -> values.stream().filter(value -> !step.own(field).contains(value)).toList());
        captured.values().removeIf(List::isEmpty);
        if (captured.isEmpty()) return request;
        step.removed().addAll(captured.keySet());
        IdentityScrubber.Scrubbed clean = IdentityScrubber.without(message.requestLine(), message.headers(), captured);
        return HttpRequestMutationAdapter.apply(request, RequestMutationResult.of(clean.requestLine(), clean.headers(), message.body(), List.of()));
    }

    /** After the session's {@code rules} made {@code sent} of what {@link #withoutCaptured} left: notes what went and what of the step's own stays. */
    public static void note(IdentityScrubber known, HttpRequest clean, HttpRequest sent, List<InjectRule> rules) {
        TransportOptions.About step = TransportOptions.about();
        if (step == null || step.own() == null || known == null || step.named().isEmpty()) return;
        MutableHttpRequest before = HttpRequestMutationAdapter.message(clean), after = HttpRequestMutationAdapter.message(sent);
        Map<String, List<String>> was = IdentityScrubber.fields(before.requestLine(), before.headers()), is = IdentityScrubber.fields(after.requestLine(), after.headers());
        step.removed().removeIf(field -> is.containsKey(field) && !is.get(field).equals(was.get(field))); // the session wrote its own there
        stays(known, before, after.requestLine(), after.headers(), rules).forEach((field, values) -> {
            if (known.isApplicationKey(field)) return;
            if (values.stream().anyMatch(step.own(field)::contains)) step.kept().add(field);
            if (!step.own(field).containsAll(values)) step.stays().add(field);
        });
        if (rules.stream().noneMatch(rule -> rule.id().equals(AuthInjectionRuleRenderer.STRIP_CAPTURED_IDENTITY_ID))) return;
        step.strip();
        known.identity(before.requestLine(), before.headers(), before.defaultAuthority(), false).forEach((field, values) -> {
            if (!is.containsKey(field) && values.stream().anyMatch(step.own(field)::contains)) step.stripped().add(field);
        });
    }
}
