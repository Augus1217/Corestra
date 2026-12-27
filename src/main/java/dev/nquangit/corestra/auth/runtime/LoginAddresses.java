package dev.nquangit.corestra.auth.runtime;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.FlowStepEffective;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.TargetRule;
import dev.nquangit.corestra.flow.execution.FlowCookies;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The addresses of a login flow, the flows it triggers included: the pages a target sends a user to who must log in, and the
 * requests that log somebody in, whose answers are about that person and not about the user they were sent as.
 */
final class LoginAddresses {
    /** Query names that choose the page in an app with one path for all of them. */
    // shortcut: known names; an app that uses another one, or names the page in the body (/graphql), has one address for everything: its answers teach no cookies
    private static final Pattern PAGE = Pattern.compile("(?i)page|p|pg|action|act|a|do|route|r|controller|c|module|mod|m|option|view|op|cmd|task|func|screen|tab|q");
    /** What a login hands back once in an address. */
    private static final Pattern ONE_TIME = Pattern.compile("(?i)code|state|ticket|saml\\w*|assertion|[\\w.-]*token");
    private static final Pattern LOGIN_NAME = Pattern.compile("(?i)log-?[io]n|sign-?[io]n|auth(?!ors?\\b)|sso|saml|idp|oidc");

    /** A flow step in the order it runs; {@code sends} = it sends a credential of the user. */
    private record Sent(FlowStep step, boolean sends) {
        private boolean asks(String method) { return step.requestTemplate().method().equalsIgnoreCase(method); }

        private List<String> answer() { return FlowCookies.capturedHeaders(step.lastResponseRaw()); }

        private boolean redirected() { return answer().stream().anyMatch(line -> line.regionMatches(true, 0, "Location:", 0, 9)); }

        /** Its captured answer set a cookie, or is not known. */
        private boolean maySetCookies() { return answer().isEmpty() || answer().stream().anyMatch(line -> line.regionMatches(true, 0, "Set-Cookie:", 0, 11)); }
    }

    /** Where a step asks; no hosts = any (a placeholder decides). */
    private record Place(String method, Set<String> hosts, String path, Map<String, String> pages, Set<String> oneTime) {
        private static Place of(FlowStep step) {
            StoredRequestTemplate captured = step.requestTemplate(), sent = captured;
            Set<String> hosts = new HashSet<>();
            TargetRule rule = step.targetRule();
            if (rule != null && rule.enabled()) {
                try { sent = rule.resolve(captured, Map.of()).template(); }
                catch (IllegalArgumentException aVariableDecides) { hosts.add("{{"); }
            }
            for (StoredRequestTemplate request : List.of(captured, sent)) {
                hosts.add(hostOf(request.host()));
                request.headerLines().stream().filter(line -> line.regionMatches(true, 0, "Host:", 0, 5)).forEach(line -> hosts.add(hostOf(line.substring(5))));
            }
            Map<String, String> query = queryOf(captured.pathAndQuery());
            return new Place(captured.method(), hosts.stream().anyMatch(host -> host.contains("{{")) ? Set.of() : hosts, pathOf(captured.pathAndQuery()),
                    pagesOf(query), query.keySet().stream().filter(name -> ONE_TIME.matcher(name).matches()).collect(Collectors.toSet()));
        }

        private boolean at(String host, String target) {
            return (hosts.isEmpty() || hosts.contains(hostOf(host))) && (path.equals(pathOf(target)) || path.contains("{{")
                    && java.util.Arrays.stream(path.split("\\{\\{.*?}}", -1)).map(Pattern::quote).collect(Collectors.collectingAndThen(Collectors.joining("[^/]*"),
                            pattern -> Pattern.compile(pattern).matcher(pathOf(target)).matches())));
        }

        /** The same page: what chooses it in the query is the same too. */
        private boolean isPage(String host, String target) {
            Map<String, String> asked = pagesOf(queryOf(target));
            return at(host, target) && asked.keySet().equals(pages.keySet())
                    && pages.entrySet().stream().allMatch(page -> page.getValue().contains("{{") || page.getValue().equals(asked.get(page.getKey())));
        }

        /** Rather once too often: the user's own session then only misses one change. */
        private boolean isRequest(String method, String host, String target) {
            Map<String, String> asked = queryOf(target);
            return this.method.equalsIgnoreCase(method) && at(host, target) && pages.entrySet().stream().allMatch(page -> page.getValue().contains("{{")
                    || !asked.containsKey(page.getKey()) || page.getValue().equals(asked.get(page.getKey())))
                    && (!method.equalsIgnoreCase("GET") || asked.keySet().containsAll(oneTime));
        }
    }

    private final List<Place> pages = new ArrayList<>(), requests = new ArrayList<>();

    LoginAddresses(FlowDefinition login, Function<String, Optional<FlowDefinition>> flows, BiPredicate<FlowDefinition, FlowStep> sendsCredentials) {
        List<Sent> steps = new ArrayList<>();
        collect(login, flows, sendsCredentials, steps, new HashSet<>());
        int first = -1, last = -1;
        for (int i = 0; i < steps.size(); i++) if (steps.get(i).sends()) {
            if (first < 0) first = i;
            last = i;
        }
        for (int i = 0; i < steps.size(); i++) {
            Sent sent = steps.get(i);
            Place place = Place.of(sent.step());
            if (sent.sends() || first >= 0 && i > first && sent.maySetCookies() && (!sent.asks("GET") || !place.oneTime().isEmpty())) requests.add(place);
            if (i > last || place.path().equals("/") && place.pages().isEmpty()) continue;
            // the app's own page, asked for again once logged in; a healthy request may redirect there
            boolean own = steps.subList(last + 1, steps.size()).stream().anyMatch(after -> after.asks("GET") && !after.redirected()
                    && Place.of(after.step()).equals(new Place(after.step().requestTemplate().method(), place.hosts(), place.path(), place.pages(), place.oneTime())));
            if (!own && (sent.sends() || LOGIN_NAME.matcher(place.path()).find() || FlowCookies.asksPassword(sent.step().lastResponseRaw()))) pages.add(place);
        }
    }

    private static void collect(FlowDefinition flow, Function<String, Optional<FlowDefinition>> flows, BiPredicate<FlowDefinition, FlowStep> sendsCredentials,
                                List<Sent> steps, Set<String> seen) {
        if (!seen.add(flow.id())) return;
        for (FlowStep step : flow.steps()) {
            if (!step.enabled()) continue;
            FlowStep effective = FlowStepEffective.of(flow, step);
            steps.add(new Sent(effective, sendsCredentials.test(flow, step)));
            for (String id : FlowCookies.triggered(effective)) flows.apply(id).ifPresent(child -> collect(child, flows, sendsCredentials, steps, seen));
        }
    }

    /**
     * The login page an answer redirects to: how an app with a cookie session says that it is over. Empty when the request
     * itself asked for a login page.
     *
     * @param host host the request named, with or without port
     * @param target path and query it asked for
     */
    Optional<String> redirect(String host, String target, int status, String rawResponse) {
        if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) return Optional.empty();
        String location = rawResponse.lines().takeWhile(line -> !line.isBlank()).filter(line -> line.regionMatches(true, 0, "Location:", 0, 9))
                .findFirst().map(line -> line.substring(9).strip().split("#", 2)[0]).orElse("");
        if (location.isEmpty()) return Optional.empty();
        String[] parts = location.split("\\?", 2);
        URI to;
        try {
            to = URI.create("http://" + host + pathOf(target).replaceAll("[^\\w/.~-]", "_")).resolve(parts[0].isEmpty() ? pathOf(target) : parts[0]);
        } catch (IllegalArgumentException unreadable) { return Optional.empty(); }
        String asked = to.getPath() + (parts.length == 2 ? "?" + parts[1] : "");
        return isPage(to.getAuthority(), asked) && !isPage(host, target) ? Optional.of(to.getPath()) : Optional.empty();
    }

    private boolean isPage(String host, String target) {
        return pages.stream().anyMatch(page -> page.isPage(host, target));
    }

    /** Whether a request logs somebody in: a credential or a later step of this login, or what a single sign-on hands back. */
    boolean logsIn(String method, String host, String target) {
        Set<String> names = queryOf(target).keySet().stream().map(name -> name.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        return names.contains("code") && names.contains("state") || names.contains("ticket") || names.contains("samlresponse")
                || requests.stream().anyMatch(request -> request.isRequest(method, host, target));
    }

    private static String hostOf(String authority) {
        return authority == null ? "" : authority.strip().toLowerCase(Locale.ROOT).replaceFirst(":\\d+$", "");
    }

    /** Without a session id written into the path ({@code /login;jsessionid=…}). */
    private static String pathOf(String target) {
        String path = target == null ? "" : target.split("[?#]", 2)[0].replaceAll(";[^/]*", "");
        return path.isEmpty() ? "/" : path;
    }

    private static Map<String, String> pagesOf(Map<String, String> query) {
        return query.entrySet().stream().filter(entry -> PAGE.matcher(entry.getKey()).matches()).collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private static Map<String, String> queryOf(String target) {
        Map<String, String> values = new HashMap<>();
        int at = target == null ? -1 : target.indexOf('?');
        if (at >= 0) for (String pair : target.substring(at + 1).split("#", 2)[0].split("&")) {
            String[] parts = pair.split("=", 2);
            if (!parts[0].isEmpty()) values.putIfAbsent(parts[0], parts.length == 2 ? parts[1] : "");
        }
        return values;
    }
}
