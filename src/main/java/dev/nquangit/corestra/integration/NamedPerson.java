package dev.nquangit.corestra.integration;

import burp.api.montoya.http.message.requests.HttpRequest;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.inject.IdentityScrubber;
import dev.nquangit.corestra.http.inject.InjectionService.MutableHttpRequest;
import dev.nquangit.corestra.http.inject.RequestMutationResult;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The identity of somebody else in a request that names its person: which fields hold one, and what a step sends of it. */
public final class NamedPerson {
    private NamedPerson() { }

    /**
     * The {@link IdentityScrubber#identity} fields of a request that its session leaves as they are: a server may go by them.
     *
     * @param before the request before the session's {@code rules}, {@code after} with them
     */
    static List<String> stays(IdentityScrubber known, boolean surely, MutableHttpRequest before, String afterLine, List<String> afterHeaders, List<InjectRule> rules) {
        Map<String, String> identity = known.identity(before.requestLine(), before.headers(), before.defaultAuthority(), surely);
        if (identity.isEmpty()) return List.of();
        Map<String, String> after = IdentityScrubber.fields(afterLine, afterHeaders);
        return identity.keySet().stream().filter(field -> identity.get(field).equals(after.get(field)) && rules.stream().noneMatch(rule -> writes(rule, field))).toList();
    }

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
            case REQUEST_COOKIE -> field.equalsIgnoreCase(IdentityScrubber.COOKIE + at);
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
        Set<String> headers = new HashSet<>(), query = new HashSet<>(), cookies = new HashSet<>();
        for (String field : known.identity(message.requestLine(), message.headers(), message.defaultAuthority(), true).keySet()) {
            if (step.own().contains(field)) continue;
            step.removed().add(field);
            if (field.startsWith(IdentityScrubber.COOKIE)) cookies.add(field.substring(IdentityScrubber.COOKIE.length()));
            else if (field.startsWith(IdentityScrubber.QUERY)) query.add(field.substring(IdentityScrubber.QUERY.length()));
            else headers.add(field);
        }
        if (step.removed().isEmpty()) return request;
        IdentityScrubber.Scrubbed clean = IdentityScrubber.only(headers, query, cookies).scrub(message.requestLine(), message.headers(), "", List.of(), message.defaultAuthority());
        return HttpRequestMutationAdapter.apply(request, RequestMutationResult.of(clean.requestLine(), clean.headers(), message.body(), List.of()));
    }

    /** After the session's {@code rules} made {@code sent} of what {@link #withoutCaptured} left: notes what went and what of the step's own stays. */
    public static void note(IdentityScrubber known, HttpRequest clean, HttpRequest sent, List<InjectRule> rules) {
        TransportOptions.About step = TransportOptions.about();
        if (step == null || step.own() == null || known == null || step.named().isEmpty()) return;
        MutableHttpRequest after = HttpRequestMutationAdapter.message(sent);
        step.removed().removeAll(IdentityScrubber.fields(after.requestLine(), after.headers()).keySet()); // the session wrote its own there
        step.kept().addAll(stays(known, true, HttpRequestMutationAdapter.message(clean), after.requestLine(), after.headers(), rules));
    }
}
