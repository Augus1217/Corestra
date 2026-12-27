package dev.nquangit.corestra.flow.execution;

import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.HttpHeader;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.http.WireText;
import dev.nquangit.corestra.http.cookie.CookieJar;
import dev.nquangit.corestra.http.inject.IdentityScrubber;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * One run of a flow with a browser's cookies: every response fills the jar, every step sends what the jar holds, and
 * redirects are followed. Bound to the thread that runs the flow (child flows included), so concurrent logins never mix.
 *
 * <p>A redirect that leads to a later step of the flow is left to that step, which then uses the new address: its captured
 * one-time {@code code} and {@code state} are old. Anything else is followed with a GET, only to hosts the flow already names.</p>
 */
public final class FlowCookies {
    private static final ThreadLocal<FlowCookies> CURRENT = new ThreadLocal<>();
    private static final int MAX_REDIRECTS = 20;
    private static final Pattern URL = Pattern.compile("(?i)(https?)://([^/?#]+)([^#]*).*", Pattern.DOTALL);
    private static final IdentityScrubber IDENTITY = new IdentityScrubber();

    private final List<FlowStep> steps;
    private final Set<String> hosts;
    private final Set<String> issued;
    private final Map<String, String> redirectedTo = new HashMap<>();
    private final Clock clock;
    private CookieJar jar;
    private int followedStatus;

    public FlowCookies(FlowDefinition flow, CookieJar start, Clock clock) {
        this.steps = flow.steps().stream().filter(FlowStep::enabled).toList();
        this.hosts = steps.stream().map(step -> step.requestTemplate().host().toLowerCase(Locale.ROOT)).collect(Collectors.toCollection(HashSet::new));
        this.issued = steps.stream().flatMap(step -> CookieJar.namesSet(capturedHeaders(step.lastResponseRaw())).stream()).collect(Collectors.toSet());
        this.jar = Objects.requireNonNull(start);
        this.clock = Objects.requireNonNull(clock);
    }

    /** The cookies the captured answers of {@code flow} set, for their names. */
    public static CookieJar captured(FlowDefinition flow) {
        CookieJar jar = CookieJar.EMPTY;
        for (FlowStep step : flow.steps()) {
            StoredRequestTemplate template = step.requestTemplate();
            jar = jar.received(host(template.headerLines(), template.host()), template.pathAndQuery(), capturedHeaders(step.lastResponseRaw()), 0L);
        }
        return jar;
    }

    private static List<String> capturedHeaders(String base64) {
        try {
            return new String(Base64.getDecoder().decode(Objects.requireNonNullElse(base64, "").strip()), StandardCharsets.ISO_8859_1)
                    .lines().takeWhile(line -> !line.isBlank()).toList();
        } catch (IllegalArgumentException notStoredAsBase64) { return List.of(); }
    }

    static FlowCookies current() {
        return CURRENT.get();
    }

    public CookieJar jar() {
        return jar;
    }

    /** Status of the last page the last step was redirected to; 0 when it was not redirected. */
    public int followedStatus() {
        return followedStatus;
    }

    public <T> T during(Supplier<T> run) {
        FlowCookies previous = CURRENT.get();
        CURRENT.set(this);
        try { return run.get(); }
        finally { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
    }

    /** The path and query {@code step} asks for: where an earlier redirect pointed, else as captured. */
    String target(FlowStep step, StoredRequestTemplate template) {
        return redirectedTo.getOrDefault(step.id(), template.pathAndQuery());
    }

    /**
     * The step's headers with the jar's cookies. A captured cookie the server issues (seen in a captured response, or named
     * like a session) belongs to the captured login and is left out; a cookie an inject rule wrote stays as written.
     */
    List<String> apply(StoredRequestTemplate template, String requestLine, List<String> headers) {
        Map<String, String> captured = CookieJar.pairs(template.headerLines());
        Set<String> written = CookieJar.pairs(headers).entrySet().stream()
                .filter(cookie -> !cookie.getValue().equals(captured.get(cookie.getKey()))).map(Map.Entry::getKey).collect(Collectors.toSet());
        return jar.apply(host(headers, template.host()), requestLine.split(" ", 3)[1], headers,
                name -> issued.contains(name) || IDENTITY.isIdentityCookie(name), written, clock.millis()).headers();
    }

    /** Keeps the cookies of {@code response} and follows its redirects; {@code send} may throw as any step's send. */
    void received(FlowStep step, HttpRequest request, HttpResponse response, Function<HttpRequest, HttpResponse> send) {
        followedStatus = 0;
        for (int hop = 0; ; hop++) {
            HttpService from = request.httpService();
            jar = jar.received(host(lines(request), from.host()), request.path(), response.headers().stream()
                    .map(header -> header.name() + ": " + header.value()).toList(), clock.millis());
            int status = response.statusCode();
            String location = status < 301 || status > 308 || status > 303 && status < 307 ? null
                    : response.headers().stream().filter(header -> header.name().equalsIgnoreCase("Location")).map(HttpHeader::value).findFirst().orElse(null);
            if (location == null || location.isBlank()) {
                if (hop > 0 && status >= 400) warn(step, "Redirect of step '" + step.name() + "' ended in status " + status, request.path());
                return;
            }
            Matcher url = URL.matcher(absolute(from, request.path(), location.strip()));
            if (!url.matches()) {
                warn(step, "Redirect of step '" + step.name() + "' not followed: its address cannot be read", location);
                return;
            }
            boolean secure = url.group(1).equalsIgnoreCase("https");
            String authority = url.group(2), target = url.group(3).startsWith("/") ? url.group(3) : "/" + url.group(3);
            String host = authority.replaceFirst(":\\d+$", "");
            int port = host.length() == authority.length() ? secure ? 443 : 80 : Integer.parseInt(authority.substring(host.length() + 1));
            boolean repeats = status >= 307 && !request.method().equalsIgnoreCase("GET");
            FlowStep later = repeats ? null : laterStep(step, host, port, target);
            if (later != null) {
                redirectedTo.put(later.id(), target);
                return;
            }
            if (!host.equalsIgnoreCase(from.host()) && !hosts.contains(host.toLowerCase(Locale.ROOT))) {
                warn(step, "Redirect of step '" + step.name() + "' to " + host + " not followed: no step of this flow uses that host",
                        "The cookies that host or a later page sets are missing. Add its request to the flow as a step.");
                return;
            }
            if (hop == MAX_REDIRECTS) {
                warn(step, "Redirect of step '" + step.name() + "' stopped after " + MAX_REDIRECTS + " addresses", target);
                return;
            }
            if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("Run stopped");
            request = follow(request, repeats, HttpService.httpService(host, port, secure), authority, target);
            response = send.apply(request);
            if (response == null) throw new IllegalStateException("no response from " + host + " after a redirect");
            followedStatus = response.statusCode();
            CorestraLog.info(CorestraLog.Area.AUTH, step.name(), "Followed the redirect of step '" + step.name() + "' to " + host,
                    CorestraLog.details("Address", target, "Status", response.statusCode()));
        }
    }

    // shortcut: steps skipped by a condition still count as "later", ask the engine when a login flow with conditions needs it
    private FlowStep laterStep(FlowStep step, String host, int port, String target) {
        String path = target.split("\\?", 2)[0];
        int at = steps.stream().map(FlowStep::id).toList().indexOf(step.id());
        if (at < 0) return null; // a step of a triggered flow
        // a POST in between needs what the page behind this redirect sets
        return steps.stream().skip(at + 1L).takeWhile(next -> next.requestTemplate().method().equalsIgnoreCase("GET")).filter(next -> {
            StoredRequestTemplate template = next.requestTemplate();
            return template.host().equalsIgnoreCase(host) && template.port() == port
                    && template.pathAndQuery().split("\\?", 2)[0].equals(path);
        }).findFirst().orElse(null);
    }

    private HttpRequest follow(HttpRequest from, boolean repeats, HttpService to, String authority, String target) {
        boolean sameHost = to.host().equalsIgnoreCase(from.httpService().host());
        List<String> headers = new ArrayList<>(List.of("Host: " + authority));
        for (String line : lines(from)) {
            String name = line.substring(0, line.indexOf(':')).toLowerCase(Locale.ROOT);
            if (name.equals("host") || name.equals("cookie") || name.equals("content-length") || !sameHost && name.equals("authorization")
                    || !repeats && (name.startsWith("content-") || name.equals("origin") || name.equals("transfer-encoding"))) continue;
            headers.add(line);
        }
        headers = jar.apply(authority, target, headers, name -> false, Set.of(), clock.millis()).headers();
        String head = (repeats ? from.method() : "GET") + " " + target + " " + from.httpVersion() + "\r\n" + String.join("\r\n", headers) + "\r\n\r\n";
        HttpRequest request = HttpRequest.httpRequest(to, WireText.keepBytes(head));
        return repeats ? request.withBody(from.body()) : request;
    }

    private static String absolute(HttpService from, String path, String location) {
        String origin = (from.secure() ? "https://" : "http://") + from.host() + (from.port() == (from.secure() ? 443 : 80) ? "" : ":" + from.port());
        if (location.matches("(?i)https?://.*")) return location;
        if (location.startsWith("//")) return (from.secure() ? "https:" : "http:") + location;
        if (location.startsWith("/")) return origin + location;
        String current = path.split("[?#]", 2)[0];
        if (location.startsWith("?")) return origin + current + location;
        try { // "../home": the platform resolves the dots
            return java.net.URI.create(origin + current.substring(0, current.lastIndexOf('/') + 1)).resolve(location).toString();
        } catch (IllegalArgumentException unreadable) { return ""; }
    }

    private static List<String> lines(HttpRequest request) {
        return request.headers().stream().map(header -> header.name() + ": " + header.value()).toList();
    }

    private static String host(List<String> headers, String otherwise) {
        return headers.stream().filter(line -> line.regionMatches(true, 0, "Host:", 0, 5)).findFirst()
                .map(line -> line.substring(5).strip()).orElse(otherwise);
    }

    private static void warn(FlowStep step, String message, String details) {
        CorestraLog.warn(CorestraLog.Area.AUTH, step.name(), message, details);
    }
}
