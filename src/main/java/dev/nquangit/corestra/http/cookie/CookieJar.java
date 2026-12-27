package dev.nquangit.corestra.http.cookie;

import dev.nquangit.corestra.http.inject.IdentityScrubber;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
    /** Live traffic reads every user's jar on each request. */
    private static final Map<String, CookieJar> PARSED = new java.util.concurrent.ConcurrentHashMap<>();
    public static final CookieJar EMPTY = new CookieJar(List.of());

    private final List<Cookie> cookies;

    private CookieJar(List<Cookie> cookies) {
        this.cookies = List.copyOf(cookies.size() <= LIMIT ? cookies : cookies.subList(cookies.size() - LIMIT, cookies.size()));
    }

    /** Reads {@link #text()}; lines that are no cookie are ignored. */
    public static CookieJar parse(String text) {
        if (text == null || text.isBlank()) return EMPTY;
        CookieJar known = PARSED.get(text);
        if (known != null) return known;
        List<Cookie> read = new ArrayList<>();
        for (String line : text.split("\n")) {
            Cookie cookie = cookie(line, "", "/", 0L, 0L);
            if (cookie != null) read.add(cookie);
        }
        CookieJar jar = read.isEmpty() ? EMPTY : new CookieJar(read);
        if (PARSED.size() >= 256) PARSED.clear();
        PARSED.put(text, jar);
        return jar;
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

    /** Whether {@code text} is one of {@link #text()}, and not somebody's own value. */
    public static boolean isJar(String text) {
        return text != null && !text.isBlank() && parse(text).text().equals(text);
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
        // an end is meant by the server's clock, which may be hours from ours
        long ahead = responseHeaders.stream().filter(line -> line.regionMatches(true, 0, "Date:", 0, 5)).findFirst()
                .map(line -> date(line.substring(5).strip())).map(date -> now - date).orElse(0L);
        for (String line : responseHeaders) {
            if (!line.regionMatches(true, 0, "Set-Cookie:", 0, 11)) continue;
            Cookie set = cookie(line.substring(11), bare(host), defaultPath(path(target)), now, ahead);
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
     * or that the server deleted, is taken out. A cookie it never saw (made by a script in the page) stays, and so does one
     * of bot protection: the browser that sent the request has the newer one.
     *
     * @param stale further cookies that must not go out as captured
     * @param fixed names that stay as the request has them (written by a rule)
     */
    public Applied apply(String host, String target, List<String> headers, Predicate<String> stale, Set<String> fixed, long now) {
        Map<String, String> own = sent(host, target, now);
        Set<String> known = cookies.stream().map(Cookie::name).collect(Collectors.toSet());
        List<String> before = headers.stream().filter(CookieJar::isCookie).flatMap(line -> Arrays.stream(line.substring(7).split(";")))
                .map(String::strip).filter(pair -> !pair.isEmpty()).toList(), after = new ArrayList<>();
        Set<String> placed = new HashSet<>(), removed = new LinkedHashSet<>();
        for (String pair : before) { // a name can be there twice (two paths): neither value of a session cookie stays
            String name = pair.substring(0, Math.max(0, pair.indexOf('='))).strip();
            if (fixed.contains(name) || IdentityScrubber.isBotProtection(name) || !known.contains(name) && !stale.test(name)) after.add(pair);
            else if (!own.containsKey(name)) removed.add(name);
            else if (!placed.contains(name)) after.add(name + "=" + own.get(name));
            placed.add(name);
        }
        own.forEach((name, value) -> { if (placed.add(name)) after.add(name + "=" + value); });
        List<String> written = own.keySet().stream().filter(name -> !fixed.contains(name)).toList();
        if (after.equals(before)) return new Applied(headers, written, List.copyOf(removed));
        List<String> result = new ArrayList<>();
        boolean done = after.isEmpty();
        String line = "Cookie: " + String.join("; ", after);
        for (String header : headers) {
            if (!isCookie(header)) result.add(header);
            else if (!done) done = result.add(line);
        }
        if (!done) result.add(line);
        return new Applied(result, written, List.copyOf(removed));
    }

    /** Whether the server took every session cookie {@code older} had away: no request with this jar is logged in. */
    public boolean lostSession(CookieJar older, long now) {
        return older.sessionCookies(now).findAny().isPresent() && sessionCookies(now).findAny().isEmpty();
    }

    /** {@code expiresAt}, or the moment the session cookies end when that comes first; one that ends within 10 s counts as unknown (no login loop). */
    public long capped(long expiresAt, long now) {
        List<Cookie> session = sessionCookies(now).toList();
        long end = session.stream().anyMatch(cookie -> cookie.expiresAt == 0L) ? 0L : session.stream().mapToLong(Cookie::expiresAt).max().orElse(0L);
        return end < now + 10_000L ? expiresAt : Math.min(expiresAt, end);
    }

    /** Whether the session cookies here are other than in {@code older} (value or end). */
    public boolean changedSession(CookieJar older, long now) {
        return !sessionCookies(now).toList().equals(older.sessionCookies(now).toList());
    }

    // shortcut: known by name (sid, session, token…), any cookie when none has such a name; store the names the login sets to be exact
    private java.util.stream.Stream<Cookie> sessionCookies(long now) {
        List<Cookie> own = cookies.stream().filter(cookie -> !HELPER.matcher(cookie.name).find() && !IdentityScrubber.isBotProtection(cookie.name)).toList();
        boolean named = own.stream().anyMatch(cookie -> IDENTITY.isIdentityCookie(cookie.name));
        return own.stream().filter(cookie -> cookie.live(now) && (!named || IDENTITY.isIdentityCookie(cookie.name)));
    }

    /**
     * Cookies an app sets beside its session, whatever else their name says: for a moment ({@code login_redirect}, {@code auth_state},
     * {@code session_flash}), for taste ({@code lang}, {@code theme}) or for statistics.
     */
    private static final java.util.regex.Pattern HELPER = java.util.regex.Pattern.compile("(?i:redirect|return|nonce|flash|csrf|xsrf|(?<![a-z])state(?![a-z])"
            + "|(?<![a-z])next(?![a-z]|[-_.]?(auth|sess|sid)))|[a-z]State(?![a-z])"
            + "|(?i:^(?:.*[._-])?(?:lang(?:uage)?|locale|theme|time-?zone|tz|currency|country)$|^_(?:ga|gid|gat|gcl|fbp|fbc)(?![a-z])|consent(?!.*sess)|^_*utm(?:[abctvxz]$|_))");

    /** Names of every cookie it knows, deleted ones too. */
    public Set<String> names() {
        return cookies.stream().map(Cookie::name).collect(Collectors.toSet());
    }

    /** Names of the cookies that belong to {@code host}, on any path, deleted ones too; of every host while it is not known ({@code {{env.host}}}, blank). */
    public Set<String> names(String host) {
        if (host == null || host.isBlank() || host.contains("{{")) return names();
        String to = bare(host);
        return cookies.stream().filter(cookie -> cookie.goesTo(to, cookie.path)).map(Cookie::name).collect(Collectors.toSet());
    }

    /**
     * Whose cookies a request carries: those of the host it is {@code connected} to, also when a test {@code named} another one in its
     * Host header; of that one when the first misses its session (an IP address, the server behind the app's name).
     */
    public String host(String named, String connected) {
        if (connected == null || connected.isBlank()) return named;
        List<Cookie> here = session(connected, 0L), there = session(named, 0L);
        return here.isEmpty() && there.isEmpty() ? names(connected).isEmpty() ? named : connected
                : there.size() > here.size() && there.containsAll(here) && names(connected).stream()
                        .allMatch(name -> HELPER.matcher(name).find() || names(named).contains(name)) ? named : connected;
    }

    /** The session cookies that belong to {@code host}, on any path. */
    private List<Cookie> session(String host, long now) {
        String to = bare(Objects.requireNonNullElse(host, ""));
        return sessionCookies(now).filter(cookie -> cookie.goesTo(to, cookie.path)).toList();
    }

    /** Names of the cookies that say who the user is on {@code host}, deleted ones too; on any host when none belongs to it. */
    public Set<String> sessionNames(String host) {
        String to = bare(host);
        CookieJar own = new CookieJar(cookies.stream().filter(cookie -> cookie.goesTo(to, cookie.path)).toList());
        Set<String> names = own.sessionNames(Long.MIN_VALUE); // every end is later
        return names.isEmpty() ? sessionNames(Long.MIN_VALUE) : names;
    }

    /** Names of the cookies that say who the user is. */
    public Set<String> sessionNames(long now) {
        return sessionCookies(now).map(Cookie::name).collect(Collectors.toSet());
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

    /** One {@code Set-Cookie} value, or a line of {@link #text()} when {@code host} is empty; {@code ahead} = our clock before the server's; null = refused, as a browser would. */
    private static Cookie cookie(String line, String host, String path, long now, long ahead) {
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
                    if (value.matches("-?\\d+")) maxAge = value.startsWith("-") ? 0L : value.length() > 12 ? Long.MAX_VALUE : Long.parseLong(value);
                }
                case "expires" -> {
                    Long end = date(value);
                    expires = end == null ? null : (Long) (end + ahead);
                }
                case "removed" -> expires = REMOVED;
                default -> { }
            }
        }
        long until = maxAge != null ? maxAge <= 0L ? REMOVED : now + Math.min(maxAge, 315_360_000L) * 1_000L
                : expires == null ? 0L : expires <= now ? host.isEmpty() ? expires : REMOVED : expires;
        return new Cookie(parts[0].substring(0, equals).strip(), until == REMOVED ? "" : parts[0].substring(equals + 1).strip(),
                domain, hostOnly, path, until);
    }

    /** RFC 6265 5.1.1: the parts in any order and with any separator, which is how browsers read a server's odd dates. */
    private static Long date(String value) {
        try { return Instant.parse(value).toEpochMilli(); } catch (DateTimeParseException notOurs) { /* a server's date */ }
        String time = null;
        int day = 0, month = 0, year = -1;
        for (String part : value.split("[^A-Za-z0-9:]+")) {
            int named = part.length() < 3 ? -1 : "janfebmaraprmayjunjulaugsepoctnovdec".indexOf(part.substring(0, 3).toLowerCase(Locale.ROOT));
            if (time == null && part.matches("\\d{1,2}:\\d{1,2}:\\d{1,2}")) time = part;
            else if (day == 0 && part.matches("\\d{1,2}")) day = Integer.parseInt(part);
            else if (month == 0 && named >= 0 && named % 3 == 0) month = named / 3 + 1;
            else if (year < 0 && part.matches("\\d{2}|\\d{4}")) year = Integer.parseInt(part);
        }
        if (time == null || year < 0) return null;
        String[] clock = time.split(":");
        try {
            return java.time.LocalDateTime.of(year > 99 ? year : year >= 70 ? 1900 + year : 2000 + year, month, day,
                    Integer.parseInt(clock[0]), Integer.parseInt(clock[1]), Integer.parseInt(clock[2])).toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
        } catch (java.time.DateTimeException noDate) { return null; }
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

    /**
     * This jar once the user's browser was seen sending these header lines to {@code host}: its cookies replace the ones held for
     * that host. Kept: other hosts' cookies, one for every host the request does not carry, and what the server deleted.
     */
    public CookieJar taken(String host, List<String> headers) {
        CookieJar shown = ofRequest(host, headers);
        Set<String> names = shown.names();
        List<Cookie> next = new ArrayList<>(cookies.stream().filter(cookie -> !cookie.goesTo(bare(host), cookie.path)
                || !names.contains(cookie.name) && (cookie.domain.isEmpty() || cookie.expiresAt == REMOVED)).toList());
        next.addAll(shown.cookies);
        return new CookieJar(next);
    }

    /** Whether both hold the same session cookies, whenever they end: a renewed {@code Expires} or another cookie (a last visit) starts no session. */
    public boolean sameSession(CookieJar other) {
        return endless().equals(other.endless());
    }

    private List<Cookie> endless() {
        return sessionCookies(0L).map(cookie -> new Cookie(cookie.name, cookie.value, cookie.domain, cookie.hostOnly, cookie.path, 0L)).toList();
    }

    /** Values of the session cookies, one of which may be a JWT with an end of its own. */
    public List<String> sessionValues(long now) {
        return sessionCookies(now).map(Cookie::value).toList();
    }
}
