package dev.nquangit.corestra.auth.runtime;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.FlowStepEffective;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.TargetRule;
import dev.nquangit.corestra.flow.execution.FlowCookies;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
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
    private static final Pattern PAGE = Pattern.compile("(?i)page|p|pg|action|act|a|do|route|r|controller|c|module|mod|m|option|view|op|cmd|task|func|screen|tab|q|title|mode");
    /** What a login hands back once in an address. */
    private static final Pattern ONE_TIME = Pattern.compile("(?i)code|state|ticket|saml\\w*|assertion|[\\w.-]*token|jwt|otp");
    /** The same when the step's captured answer redirected; else an API key or a cache buster. */
    private static final Pattern ONE_TIME_THEN_REDIRECT = Pattern.compile("(?i)key|nonce|hash|sig(nature)?");
    private static final Pattern LOGIN_NAME = Pattern.compile("(?i)log-?[io]n|(?<!de|as|re)sign-?[io]n|auth(?!ors?\\b)|(?<![a-z])(sso|idp)(?![a-z])|saml|oidc");
    /** Names a login page wherever it stands in a path; an {@code /auth/} folder can hold the whole app. */
    private static final Pattern LOGIN_FOLDER = Pattern.compile("log-?[io]n|(?<!de|as|re)sign-?[io]n");
    /** A later step that only prolongs the session of whoever sends it. */
    private static final Pattern RENEWS = Pattern.compile("(?i)refresh|renew|extend|keep-?alive|heartbeat");

    /** A flow step in the order it runs; {@code sends} = it sends a credential of the user. */
    private record Sent(FlowStep step, boolean sends) {
        private boolean asks(String method) { return step.requestTemplate().method().equalsIgnoreCase(method); }

        private List<String> answer() { return FlowCookies.capturedHeaders(step.lastResponseRaw()); }

        private boolean redirected() { return answer().stream().anyMatch(line -> line.regionMatches(true, 0, "Location:", 0, 9)); }

        /** Its captured answer set a cookie; an answer that is not stored counts when the step hands over something that works once. */
        private boolean maySetCookies(boolean oneTime) {
            return answer().isEmpty() ? oneTime : answer().stream().anyMatch(line -> line.regionMatches(true, 0, "Set-Cookie:", 0, 11));
        }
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
            boolean redirected = new Sent(step, false).redirected();
            return new Place(captured.method(), hosts.stream().anyMatch(host -> host.contains("{{")) ? Set.of() : hosts, plain(captured.pathAndQuery()),
                    pagesOf(query), query.keySet().stream().filter(name -> ONE_TIME.matcher(name).matches()
                            || redirected && ONE_TIME_THEN_REDIRECT.matcher(name).matches()).collect(Collectors.toSet()));
        }

        private boolean at(String host, String target) {
            return (hosts.isEmpty() || hosts.contains(hostOf(host))) && (path.equals(plain(target)) || path.contains("{{")
                    && java.util.Arrays.stream(path.split("\\{\\{.*?}}", -1)).map(Pattern::quote).collect(Collectors.collectingAndThen(Collectors.joining("[^/]*"),
                            pattern -> Pattern.compile(pattern).matcher(plain(target)).matches())));
        }

        /** The same page: what chooses it in the query is the same too ({@code /login?action=timeout} is the login page all the same). */
        private boolean isPage(String host, String target) {
            Map<String, String> asked = pagesOf(queryOf(target));
            return at(host, target) && (asked.keySet().equals(pages.keySet()) || pages.isEmpty() && namesLogin())
                    && pages.entrySet().stream().allMatch(page -> page.getValue().contains("{{") || page.getValue().equals(asked.get(page.getKey())));
        }

        /** Rather once too often: the user's own session then only misses one change. */
        private boolean isRequest(String method, String host, String target) {
            Map<String, String> asked = queryOf(target);
            return this.method.equalsIgnoreCase(method) && at(host, target) && pages.entrySet().stream().allMatch(page -> page.getValue().contains("{{")
                    || !asked.containsKey(page.getKey()) || page.getValue().equals(asked.get(page.getKey())))
                    && (!method.equalsIgnoreCase("GET") || oneTime.isEmpty() || asked.keySet().stream().anyMatch(oneTime::contains));
        }

        /** Where a redirect of this step leads. */
        private Place to(Address address) {
            return new Place("GET", hosts.isEmpty() || hosts.contains(hostOf(address.host())) ? hosts : Set.of(hostOf(address.host())), plain(address.target()),
                    pagesOf(queryOf(address.target())), Set.of());
        }

        /** The page has a login-like name; of the folder it is in only a clear one counts. */
        private boolean namesLogin() { return LOGIN_FOLDER.matcher(path).find() || LOGIN_NAME.matcher(path.substring(path.lastIndexOf('/') + 1)).find(); }

        private boolean samePage(Place other) { return hosts.equals(other.hosts) && path.equals(other.path) && pages.equals(other.pages); }
    }

    private final List<Place> pages = new ArrayList<>(), requests = new ArrayList<>();

    LoginAddresses(FlowDefinition login, Function<String, Optional<FlowDefinition>> flows, BiPredicate<FlowDefinition, FlowStep> sendsCredentials) {
        List<Sent> steps = new ArrayList<>();
        collect(login, flows, sendsCredentials, steps, new HashSet<>());
        // a credential in every address (a tenant, the staging server's Basic login) does not make every page a login
        if (steps.stream().anyMatch(sent -> sent.sends() && !sent.asks("GET"))) steps.replaceAll(sent -> new Sent(sent.step(), sent.sends() && !sent.asks("GET")));
        int first = -1, last = -1;
        for (int i = 0; i < steps.size(); i++) if (steps.get(i).sends()) {
            if (first < 0) first = i;
            last = i;
        }
        List<Place> landings = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            Sent sent = steps.get(i);
            Place place = Place.of(sent.step());
            boolean get = sent.asks("GET");
            if (sent.sends() || first >= 0 && i > first && !RENEWS.matcher(place.path()).find() && (!get || !place.oneTime().isEmpty())
                    && sent.maySetCookies(get || FlowCookies.sendsCode(sent.step().requestTemplate()))) {
                requests.add(place);
                landings.clear(); // where the last of them leads, as captured
                sent.answer().stream().filter(line -> line.regionMatches(true, 0, "Location:", 0, 9)).findFirst()
                        .flatMap(line -> resolve(sent.step().requestTemplate().host(), sent.step().requestTemplate().pathAndQuery(), line.substring(9).strip()))
                        .map(Place.of(sent.step())::to).filter(to -> !to.namesLogin()).ifPresent(landings::add);
            }
        }
        for (int i = 0; i < steps.size(); i++) {
            Sent sent = steps.get(i);
            Place place = Place.of(sent.step());
            if (i > last || place.path().equals("/") && place.pages().isEmpty()) continue;
            // the app's own page, asked for again or led to once logged in; a healthy request may redirect there
            List<Sent> again = steps.subList(last + 1, steps.size()).stream().filter(after -> after.asks("GET") && Place.of(after.step()).samePage(place)).toList();
            boolean own = again.isEmpty() ? landings.stream().anyMatch(place::samePage) : !again.stream().allMatch(Sent::redirected);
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
        return isPage(host, target) ? Optional.empty() : resolve(host, target, location).filter(to -> isPage(to.host(), to.target())).map(to -> pathOf(to.target()));
    }

    private record Address(String host, String target) { }

    private static Optional<Address> resolve(String host, String target, String location) {
        String[] parts = location.split("#", 2)[0].split("\\?", 2);
        try {
            URI to = URI.create("http://" + host + pathOf(target).replaceAll("[^\\w/.~-]", "_")).resolve(parts[0].isEmpty() ? pathOf(target) : parts[0]);
            return Optional.of(new Address(to.getAuthority(), to.getRawPath() + (parts.length == 2 ? "?" + parts[1] : "")));
        } catch (IllegalArgumentException unreadable) { return Optional.empty(); }
    }

    private boolean isPage(String host, String target) {
        return pages.stream().anyMatch(page -> page.isPage(host, target));
    }

    /** Whether a request logs somebody in: a credential or a later step of this login, or what a single sign-on hands back. */
    boolean logsIn(String method, String host, String target) {
        Map<String, String> query = new HashMap<>();
        queryOf(target).forEach((name, value) -> query.put(name.toLowerCase(Locale.ROOT), value));
        // a code of an authorization server is long; a CAS ticket says what it is (code=90210&state=CA and ticket=42 are something else)
        return query.containsKey("state") && query.getOrDefault("code", "").length() >= 10 || query.getOrDefault("ticket", "").matches("[SP]T-.*") || query.containsKey("samlresponse")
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

    /** To compare: decoded, without a slash at its end, in lower case. */
    private static String plain(String target) {
        String path = pathOf(target);
        try { path = URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8); }
        catch (IllegalArgumentException asItIs) { /* a bare % */ }
        path = path.replaceFirst("(?<=.)/$", "").toLowerCase(Locale.ROOT);
        return path;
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
