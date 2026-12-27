package dev.nquangit.corestra.http.cookie;

import dev.nquangit.corestra.http.inject.IdentityScrubber;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * The cookies one user's session holds, kept as a browser would (RFC 6265: host, path, expiry, deletion). Immutable.
 *
 * <p>Stored as text, one cookie a line ({@code sid=abc; Domain=app.test; HostOnly; Path=/}), in the user's Auth State, so a
 * login replaces it, Clear drops it and the user can read and edit it. A line without {@code Domain} is sent to every host.
 * A cookie the server deleted stays as a {@code Removed} line: a captured request must not bring it back.</p>
 */
// shortcut: no public suffix list and Secure is not checked, add them when a jar is used outside the user's own scope
public final class CookieJar {
    /** Auth State key (without {@code auth.}) of the jar. */
    public static final String KEY = "cookieJar";
    private static final int LIMIT = 300;
    private static final IdentityScrubber IDENTITY = new IdentityScrubber();

    /** {@code domain} empty = every host; {@code expiresAt} 0 = session cookie, {@link #REMOVED} = deleted by the server. */
    private record Cookie(String name, String value, String domain, boolean hostOnly, String path, long expiresAt) {
        boolean live(long now) { return expiresAt == 0L || expiresAt > now; }

        boolean goesTo(String host, String requestPath) {
            boolean hostFits = domain.isEmpty() || host.equals(domain)
                    || !hostOnly && host.endsWith("." + domain) && !isAddress(host);
            return hostFits && (requestPath.equals(path) || requestPath.startsWith(path)
                    && (path.endsWith("/") || requestPath.charAt(path.length()) == '/'));
        }

        boolean sameAs(Cookie other) {
            return name.equals(other.name) && domain.equals(other.domain) && path.equals(other.path);
        }

        @Override public String toString() {
            return name + "=" + value + (domain.isEmpty() ? "" : "; Domain=" + domain) + (hostOnly && !domain.isEmpty() ? "; HostOnly" : "")
                    + "; Path=" + path + (expiresAt == REMOVED ? "; Removed" : expiresAt == 0L ? "" : "; Expires=" + Instant.ofEpochMilli(expiresAt));
        }
    }

    private static final long REMOVED = -1L;
    public static final CookieJar EMPTY = new CookieJar(List.of());

    private final List<Cookie> cookies;

    private CookieJar(List<Cookie> cookies) {
        this.cookies = List.copyOf(cookies.size() <= LIMIT ? cookies : cookies.subList(cookies.size() - LIMIT, cookies.size()));
    }

    /** Reads {@link #text()}; lines that are no cookie are ignored. */
    public static CookieJar parse(String text) {
        List<Cookie> read = new ArrayList<>();
        for (String line : Objects.requireNonNullElse(text, "").split("\\R")) {
            Cookie cookie = cookie(line, "", "/", 0L);
            if (cookie != null) read.add(cookie);
        }
        return read.isEmpty() ? EMPTY : new CookieJar(read);
    }

    /** The jar of a request a logged-in browser sent to {@code host}: its {@code Cookie} header has no paths or expiry. */
    public static CookieJar ofRequest(String host, List<String> headers) {
        List<Cookie> read = new ArrayList<>();
        pairs(headers).forEach((name, value) -> read.add(new Cookie(name, value, bare(host), true, "/", 0L)));
        return new CookieJar(read);
    }

    public String text() {
        return cookies.stream().map(Cookie::toString).collect(Collectors.joining("\n"));
    }

    /** Whether any cookie could still be sent. */
    public boolean hasCookies(long now) {
        return cookies.stream().anyMatch(cookie -> cookie.live(now));
    }

    /** Whether a response with these header lines sets a cookie. */
    public static boolean sets(List<String> responseHeaders) {
        return responseHeaders.stream().anyMatch(line -> line.regionMatches(true, 0, "Set-Cookie:", 0, 11));
    }

    /** This jar after {@code host} answered a request for {@code target} with these header lines. */
    public CookieJar received(String host, String target, List<String> responseHeaders, long now) {
        List<Cookie> next = null;
        for (String line : responseHeaders) {
            if (!line.regionMatches(true, 0, "Set-Cookie:", 0, 11)) continue;
            Cookie set = cookie(line.substring(11), bare(host), defaultPath(path(target)), now);
            if (set == null) continue;
            if (next == null) next = new ArrayList<>(cookies);
            int at = -1;
            for (int i = next.size() - 1; i >= 0; i--) {
                Cookie old = next.get(i);
                if (!old.sameAs(set) && !(old.domain.isEmpty() && old.name.equals(set.name))) continue;
                next.remove(i);
                at = i;
            }
            next.add(at < 0 ? next.size() : at, set);
        }
        return next == null || next.equals(cookies) ? this : new CookieJar(next);
    }

    /** What a new login starts with: persistent cookies (a trusted device), none that is a session. */
    public CookieJar forNewLogin(long now) {
        List<Cookie> kept = cookies.stream().filter(cookie -> cookie.expiresAt > now && !IDENTITY.isIdentityCookie(cookie.name)).toList();
        return new CookieJar(kept);
    }

    /** {@code name → value} of the cookies a request to {@code host} and {@code target} carries, longest path first. */
    // shortcut: one value per name (the most specific path), a browser sends both; add it when an app reads the second one
    private Map<String, String> sent(String host, String target, long now) {
        Map<String, String> sent = new LinkedHashMap<>();
        String path = path(target), to = bare(host);
        cookies.stream().filter(cookie -> cookie.live(now) && cookie.goesTo(to, path))
                .sorted(Comparator.comparingInt((Cookie cookie) -> cookie.path.length()).reversed())
                .forEach(cookie -> sent.putIfAbsent(cookie.name, cookie.value));
        return sent;
    }

    /** A request's header lines with this jar's cookies, and which names changed. */
    public record Applied(List<String> headers, List<String> written, List<String> removed) { }

    /**
     * The jar decides every cookie it knows: its value replaces the captured one, and one it holds for another host or path,
     * or that the server deleted, is taken out. A cookie it never saw (made by a script in the page) stays.
     *
     * @param stale further cookies that must not go out as captured
     * @param fixed names that stay as the request has them (written by a rule)
     */
    public Applied apply(String host, String target, List<String> headers, Predicate<String> stale, Set<String> fixed, long now) {
        Map<String, String> own = sent(host, target, now);
        Set<String> known = cookies.stream().map(Cookie::name).collect(Collectors.toSet());
        Map<String, String> before = pairs(headers), after = new LinkedHashMap<>();
        List<String> removed = new ArrayList<>();
        before.forEach((name, value) -> {
            if (fixed.contains(name) || !known.contains(name) && !stale.test(name)) after.put(name, value);
            else if (own.containsKey(name)) after.put(name, own.get(name));
            else removed.add(name);
        });
        own.forEach(after::putIfAbsent);
        List<String> written = own.keySet().stream().filter(name -> !fixed.contains(name)).toList();
        if (after.equals(before)) return new Applied(headers, written, removed);
        List<String> result = new ArrayList<>();
        boolean placed = after.isEmpty();
        String line = "Cookie: " + after.entrySet().stream().map(pair -> pair.getKey() + "=" + pair.getValue()).collect(Collectors.joining("; "));
        for (String header : headers) {
            if (!isCookie(header)) result.add(header);
            else if (!placed) placed = result.add(line);
        }
        if (!placed) result.add(line);
        return new Applied(result, written, removed);
    }

    /** Whether a session cookie of {@code older} has another value here, or a new one came: the session went on. */
    public boolean renews(CookieJar older) {
        return cookies.stream().anyMatch(cookie -> cookie.expiresAt >= 0L && IDENTITY.isIdentityCookie(cookie.name) && !older.cookies.contains(cookie));
    }

    /** Names of the cookies these response header lines set. */
    public static Set<String> namesSet(List<String> responseHeaders) {
        return responseHeaders.stream().filter(line -> line.regionMatches(true, 0, "Set-Cookie:", 0, 11))
                .map(line -> line.substring(11).split("[=;]", 2)[0].strip()).collect(Collectors.toSet());
    }

    /** Cookies of a request's {@code Cookie} header lines. */
    public static Map<String, String> pairs(List<String> headers) {
        Map<String, String> pairs = new LinkedHashMap<>();
        for (String header : headers) {
            if (!isCookie(header)) continue;
            for (String pair : header.substring(header.indexOf(':') + 1).split(";")) {
                int equals = pair.indexOf('=');
                if (equals > 0 && !pair.substring(0, equals).isBlank()) pairs.putIfAbsent(pair.substring(0, equals).strip(), pair.substring(equals + 1).strip());
            }
        }
        return pairs;
    }

    private static boolean isCookie(String header) {
        return header.regionMatches(true, 0, "Cookie:", 0, 7);
    }

    /** One {@code Set-Cookie} value, or a line of {@link #text()} when {@code host} is empty; null = refused, as a browser would. */
    private static Cookie cookie(String line, String host, String path, long now) {
        String[] parts = line.split(";");
        int equals = parts[0].indexOf('=');
        if (equals <= 0 || parts[0].substring(0, equals).isBlank()) return null;
        String domain = host;
        boolean hostOnly = !host.isEmpty();
        Long maxAge = null, expires = null;
        for (int i = 1; i < parts.length; i++) {
            int at = parts[i].indexOf('=');
            String name = (at < 0 ? parts[i] : parts[i].substring(0, at)).strip().toLowerCase(Locale.ROOT);
            String value = at < 0 ? "" : parts[i].substring(at + 1).strip();
            switch (name) {
                case "domain" -> {
                    String given = value.toLowerCase(Locale.ROOT).replaceFirst("^\\.", "");
                    if (given.isEmpty()) break;
                    if (!host.isEmpty() && !host.equals(given) && (!host.endsWith("." + given) || !given.contains(".") || isAddress(host))) return null;
                    domain = given;
                    hostOnly = false;
                }
                case "hostonly" -> hostOnly = true;
                case "path" -> path = value.startsWith("/") ? value : path;
                case "max-age" -> {
                    try { maxAge = Long.parseLong(value); } catch (NumberFormatException ignored) { /* as a browser: attribute ignored */ }
                }
                case "expires" -> expires = date(value);
                case "removed" -> expires = REMOVED;
                default -> { }
            }
        }
        long until = maxAge != null ? maxAge <= 0L ? REMOVED : now + Math.min(maxAge, 315_360_000L) * 1_000L
                : expires == null ? 0L : expires <= now ? host.isEmpty() ? expires : REMOVED : expires;
        return new Cookie(parts[0].substring(0, equals).strip(), until == REMOVED ? "" : parts[0].substring(equals + 1).strip(),
                domain, hostOnly, path, until);
    }

    private static Long date(String value) {
        try { return Instant.parse(value).toEpochMilli(); } catch (DateTimeParseException notIso) { /* an HTTP date */ }
        try {
            return Instant.from(DateTimeFormatter.RFC_1123_DATE_TIME.parse(value.replace('-', ' ')
                    .replaceFirst("^[A-Za-z]+,", "").strip().replaceFirst("^(\\d+ \\w+) (\\d\\d) ", "$1 20$2 "))).toEpochMilli();
        } catch (RuntimeException unreadable) { return null; }
    }

    private static String bare(String host) {
        String text = Objects.requireNonNullElse(host, "").strip().toLowerCase(Locale.ROOT);
        int port = text.lastIndexOf(':');
        return port > 0 && text.indexOf(']') < port && text.substring(port + 1).chars().allMatch(Character::isDigit) ? text.substring(0, port) : text;
    }

    private static boolean isAddress(String host) {
        return host.startsWith("[") || host.matches("[\\d.]+");
    }

    private static String path(String target) {
        String text = Objects.requireNonNullElse(target, "/").replaceFirst("^(?i)https?://[^/?#]*", "").split("[?#]", 2)[0];
        return text.startsWith("/") ? text : "/";
    }

    private static String defaultPath(String path) {
        int last = path.lastIndexOf('/');
        return last <= 0 ? "/" : path.substring(0, last);
    }

    @Override public boolean equals(Object other) {
        return other instanceof CookieJar jar && jar.cookies.equals(cookies);
    }

    @Override public int hashCode() {
        return cookies.hashCode();
    }

    @Override public String toString() {
        return "CookieJar" + cookies.stream().map(Cookie::name).toList();
    }
}
