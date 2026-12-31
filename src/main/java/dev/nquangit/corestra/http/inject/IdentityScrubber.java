package dev.nquangit.corestra.http.inject;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.nquangit.corestra.flow.StoredRequestTemplate;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Removes identity material that was captured together with a request before an actor's own
 * authentication is applied.
 *
 * <p>Access tests must send each request strictly as the tested actor. Captured requests usually
 * still carry the session cookies, bearer tokens or API keys of whoever browsed the application;
 * leaving them in place makes another actor's request look authorized (false SUSPICIOUS) or keeps
 * extra identity cookies such as {@code remember_me} that the actor's auth never overrides.</p>
 *
 * <p>Only identity material is removed: credential headers, token query parameters and body fields,
 * cookies whose names look like session/auth cookies, and every header, cookie or parameter name
 * the actor's own auth will set. Body scrubbing is limited to form-urlencoded bodies and top-level
 * JSON fields (including a top-level GraphQL {@code variables} object). Other cookies (CSRF
 * double-submit, locale, load-balancer, bot-protection) are kept. Values containing a template
 * placeholder ({@code {{...}}}) were written by the template author on purpose and are always
 * preserved.</p>
 *
 * <p>Access runs use it on captured requests ({@code AuthInjectionRuleRenderer.identityScrubber} adds the actor's names);
 * an Auth Provider's Anonymous profile applies it to live traffic through
 * {@code InjectRule.Target.REQUEST_STRIP_IDENTITY}, whose value is {@link #config()}.</p>
 */
public final class IdentityScrubber {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> DEFAULT_HEADERS = Set.of(
            "authorization",
            "x-api-key",
            "x-auth-token",
            "x-access-token",
            "x-session-token");
    private static final Set<String> DEFAULT_QUERY_PARAMETERS = Set.of(
            "access_token",
            "api_key",
            "apikey",
            "auth_token");
    private static final Set<String> DEFAULT_BODY_FIELDS = Set.of(
            "access_token",
            "api_key",
            "apikey",
            "auth_token",
            "token",
            "id_token",
            "refresh_token");
    /** Words that mark a cookie as carrying identity, matched on whole name parts. */
    private static final Set<String> IDENTITY_COOKIE_WORDS = Set.of(
            "session", "sessionid", "sess", "sid", "jsessionid", "phpsessid", "auth", "authtoken", "token",
            "accesstoken", "refreshtoken", "idtoken", "jwt", "remember", "rememberme", "login", "identity",
            "access", "refresh", "bearer");
    /** Login cookies of common platforms that hold none of those words; the number is a chunk of a long cookie. */
    private static final Pattern PLATFORM_LOGIN_COOKIE = Pattern.compile("\\.aspxauth|\\.aspnetcore\\.cookies(c\\d+)?"
            + "|\\.aspnet\\.applicationcookie(c\\d+)?|fedauth\\d*|rtfa|ltpatoken2?|mysapsso2|wordpress_(logged_in|sec)_.+");

    /** Cookies of bot protection: they belong to a browser, not to a user, and without them the site answers with a challenge. */
    private static final Pattern BOT_PROTECTION_COOKIE = Pattern.compile("cf_clearance|__cf_bm|__cfruid|_cfuvid|_abck|bm_s[a-z]|bm_mi|bm_lso|ak_bmsc|datadome"
            + "|aws-waf-token|(incap_ses|visid_incap|nlbi|reese84|_px)[a-z0-9_]*");

    private static volatile java.util.function.BiFunction<String, String, Set<String>> sessionCookies = (provider, host) -> Set.of();

    /** Stands for every Auth Provider in {@link #knowingUsersOf}. */
    public static final String ANY_PROVIDER = "*";

    /** Installs who knows the cookies the sessions of an Auth Provider's users hold for a host, whatever they are called ({@code null} = nobody). */
    public static void installSessionCookies(java.util.function.BiFunction<String, String, Set<String>> names) {
        sessionCookies = names == null ? (provider, host) -> Set.of() : names;
    }

    /**
     * Names of the cookies the session of some user of {@code provider} holds for the host a request names or the one it is
     * sent to (a tester may have changed the Host header): captured with it, they are that user's identity. A blank or
     * templated host stands for any. Users of another provider keep them: they can be a tenant or a language there.
     */
    public static Set<String> sessionCookies(String provider, String named, String connected) {
        if (provider.isEmpty()) return Set.of();
        String first = Objects.requireNonNullElse(named, ""), second = Objects.requireNonNullElse(connected, "");
        if (first.isBlank() || second.isBlank() || first.equalsIgnoreCase(second)) return sessionCookies.apply(provider, first.isBlank() ? second : first);
        Set<String> both = new LinkedHashSet<>(sessionCookies.apply(provider, first));
        both.addAll(sessionCookies.apply(provider, second));
        return both;
    }

    /** Whether a cookie belongs to the site's bot protection. */
    public static boolean isBotProtection(String cookieName) {
        return BOT_PROTECTION_COOKIE.matcher(cookieName.toLowerCase(Locale.ROOT)).matches();
    }

    private final Set<String> headerNames;
    private final Set<String> queryParameterNames;
    private final Set<String> bodyFieldNames;
    private final Set<String> cookieNames;
    private final Set<String> extraHeaders;
    private final Set<String> extraQuery;
    private final Set<String> extraCookies;
    /** Fields the user listed as CSRF tokens: {@code token} is both, and a CSRF token is replaced, not removed. */
    private final Set<String> kept;
    private final boolean wellKnown;
    /** Id of the Auth Provider whose users' cookies count as identity whatever they are called; empty = none. */
    private final String usersOf;

    /**
     * Creates a scrubber with the default names only.
     */
    public IdentityScrubber() {
        this(Set.of(), Set.of(), Set.of());
    }

    /**
     * Creates a scrubber that also removes extra names, such as those set by the actor's auth.
     *
     * @param extraHeaderNames additional header names to remove (case-insensitive)
     * @param extraQueryParameterNames additional query parameter names to remove (case-insensitive)
     * @param extraCookieNames additional cookie names to remove (case-insensitive)
     */
    public IdentityScrubber(
            Set<String> extraHeaderNames,
            Set<String> extraQueryParameterNames,
            Set<String> extraCookieNames) {
        this(extraHeaderNames, extraQueryParameterNames, extraCookieNames, true, Set.of(), "");
    }

    /** A scrubber that removes exactly these names, not the well-known identity names. */
    public static IdentityScrubber only(Set<String> headerNames, Set<String> queryParameterNames, Set<String> cookieNames) {
        return new IdentityScrubber(headerNames, queryParameterNames, cookieNames, false, Set.of(), "");
    }

    /** This scrubber, but leaving query and body fields called {@code names} alone unless the actor's own auth writes them. */
    public IdentityScrubber keeping(java.util.Collection<String> names) {
        return new IdentityScrubber(extraHeaders, extraQuery, extraCookies, wellKnown, Set.copyOf(names), usersOf);
    }

    /** This scrubber, removing also every cookie that is in the jar of a user of {@code provider} ({@link #ANY_PROVIDER} = any user). */
    public IdentityScrubber knowingUsersOf(String provider) {
        return new IdentityScrubber(extraHeaders, extraQuery, extraCookies, wellKnown, kept, provider);
    }

    private IdentityScrubber(Set<String> extraHeaderNames, Set<String> extraQueryParameterNames, Set<String> extraCookieNames,
                             boolean wellKnown, Set<String> keptNames, String usersOf) {
        this.usersOf = usersOf;
        this.wellKnown = wellKnown;
        this.extraHeaders = lowerCaseUnion(Set.of(), extraHeaderNames);
        this.extraQuery = lowerCaseUnion(Set.of(), extraQueryParameterNames);
        this.extraCookies = lowerCaseUnion(Set.of(), extraCookieNames);
        this.headerNames = lowerCaseUnion(wellKnown ? DEFAULT_HEADERS : Set.of(), extraHeaderNames);
        this.kept = lowerCaseUnion(Set.of(), keptNames).stream().filter(name -> DEFAULT_BODY_FIELDS.contains(name) || DEFAULT_QUERY_PARAMETERS.contains(name))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        this.queryParameterNames = lowerCaseUnion(wellKnown ? without(DEFAULT_QUERY_PARAMETERS, kept) : Set.of(), extraQueryParameterNames);
        this.bodyFieldNames = wellKnown ? lowerCaseUnion(without(DEFAULT_BODY_FIELDS, kept), extraQueryParameterNames) : Set.of();
        this.cookieNames = extraCookies;
    }

    /** The extra names as {@code header=a,b} / {@code query=…} / {@code cookie=…} lines (sorted; the rule value). */
    public String config() {
        return "header=" + String.join(",", new java.util.TreeSet<>(extraHeaders))
                + "\nquery=" + String.join(",", new java.util.TreeSet<>(extraQuery))
                + "\ncookie=" + String.join(",", new java.util.TreeSet<>(extraCookies)) + (wellKnown ? "" : "\nonly=names")
                + (kept.isEmpty() ? "" : "\nkeep=" + String.join(",", new java.util.TreeSet<>(kept)))
                + (usersOf.isEmpty() ? "" : "\nusers=" + usersOf);
    }

    /** Reads {@link #config()}; unknown lines are ignored, so a blank value means the default names only. */
    public static IdentityScrubber fromConfig(String config) {
        java.util.Map<String, Set<String>> names = new java.util.HashMap<>();
        for (String line : Objects.requireNonNullElse(config, "").split("\\R")) {
            int equals = line.indexOf('=');
            if (equals <= 0) continue;
            Set<String> values = new LinkedHashSet<>();
            for (String name : line.substring(equals + 1).split(",")) if (!name.isBlank()) values.add(name.strip());
            names.put(line.substring(0, equals).strip().toLowerCase(Locale.ROOT), values);
        }
        return new IdentityScrubber(names.getOrDefault("header", Set.of()), names.getOrDefault("query", Set.of()),
                names.getOrDefault("cookie", Set.of()), !names.containsKey("only"), names.getOrDefault("keep", Set.of()),
                String.join(",", names.getOrDefault("users", Set.of())));
    }

    /** One line per kind of what is removed, for people (Anonymous profile drawers). */
    public List<String> describe() {
        return List.of(
                "Headers: " + String.join(", ", new java.util.TreeSet<>(headerNames)),
                "Query parameters: " + String.join(", ", new java.util.TreeSet<>(queryParameterNames)),
                "Body fields: " + String.join(", ", new java.util.TreeSet<>(bodyFieldNames)),
                "Cookies: " + (extraCookies.isEmpty() ? "" : String.join(", ", new java.util.TreeSet<>(extraCookies)) + ", plus ")
                        + "every cookie a user's cookie jar holds for the host, plus any named like session, sid, token, auth, jwt, remember, login, and the login cookies of ASP.NET (.ASPXAUTH,"
                        + " .AspNetCore.Cookies, .AspNet.ApplicationCookie), SharePoint/WIF (FedAuth, rtFa), WebSphere (LtpaToken),"
                        + " SAP (MYSAPSSO2) and WordPress (wordpress_logged_in_*, wordpress_sec_*) (CSRF/XSRF cookies are kept)");
    }

    /** A live request without identity material: its request line (query), header lines and body. */
    public record Scrubbed(String requestLine, List<String> headers, String body, boolean changed) {
    }

    /** Scrubs a raw request line ({@code METHOD target VERSION}) and its header lines. */
    public Scrubbed scrub(String requestLine, List<String> headers) {
        return scrub(requestLine, headers, "");
    }

    /**
     * Scrubs a raw request line, header lines and supported request body fields.
     *
     * @param requestLine raw HTTP request line
     * @param headers raw header lines
     * @param body raw request body
     * @return the scrubbed request parts and whether any part changed
     */
    public Scrubbed scrub(String requestLine, List<String> headers, String body) {
        return scrub(requestLine, headers, body, Set.of());
    }

    /**
     * As above, but a body field holding one of {@code ownValues} stays: this run obtained it (a payment token from the
     * previous step), it was not captured with the request.
     */
    public Scrubbed scrub(String requestLine, List<String> headers, String body, java.util.Collection<String> ownValues) {
        return scrub(requestLine, headers, body, ownValues, "");
    }

    /** As above, for a request sent to {@code connected} ({@code host[:port]}), whatever its Host header says. */
    public Scrubbed scrub(String requestLine, List<String> headers, String body, java.util.Collection<String> ownValues, String connected) {
        String[] parts = Objects.requireNonNullElse(requestLine, "").split(" ", 3);
        String line = requestLine;
        if (parts.length >= 2) {
            String target = scrubQuery(parts[1]);
            if (!target.equals(parts[1])) line = parts[0] + " " + target + (parts.length == 3 ? " " + parts[2] : "");
        }
        List<String> kept = scrubHeaders(headers, connected);
        String keptBody = scrubBody(headers, Objects.requireNonNullElse(body, ""), ownValues);
        return new Scrubbed(line, kept, keptBody,
                !Objects.equals(line, requestLine) || !kept.equals(headers) || !keptBody.equals(body));
    }

    /**
     * Returns a copy of the request without captured identity material.
     *
     * @param request rendered or template request
     * @return scrubbed request, or the same instance when nothing was removed
     */
    public StoredRequestTemplate scrub(StoredRequestTemplate request) {
        Objects.requireNonNull(request, "request");
        List<String> headers = scrubHeaders(request.headerLines(), request.host());
        boolean changed = !headers.equals(request.headerLines());
        String pathAndQuery = scrubQuery(request.pathAndQuery());
        String body = scrubBody(request.headerLines(), request.body(), Set.of());
        if (!pathAndQuery.equals(request.pathAndQuery())) {
            changed = true;
        }
        if (!body.equals(request.body())) changed = true;
        if (!changed) {
            return request;
        }
        return request.with(
                request.method(),
                request.scheme(),
                request.host(),
                request.port(),
                pathAndQuery,
                headers,
                body);
    }

    private String scrubBody(List<String> headers, String body, java.util.Collection<String> ownValues) {
        String contentType = contentType(headers);
        if (contentType != null
                && contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/x-www-form-urlencoded")) {
            return scrubForm(body, ownValues);
        }
        if ((contentType != null && contentType.toLowerCase(Locale.ROOT).contains("json"))
                || (contentType == null && body.stripLeading().startsWith("{"))) {
            return scrubJson(body, ownValues);
        }
        return body;
    }

    private String scrubForm(String body, java.util.Collection<String> ownValues) {
        List<String> kept = new ArrayList<>();
        boolean removed = false;
        for (String pair : body.split("&", -1)) {
            int equals = pair.indexOf('=');
            String rawName = equals < 0 ? pair : pair.substring(0, equals);
            String value = equals < 0 ? "" : pair.substring(equals + 1);
            if (bodyFieldNames.contains(decode(rawName).toLowerCase(Locale.ROOT)) && !hasPlaceholder(value) && !ownValues.contains(decode(value))) {
                removed = true;
            } else {
                kept.add(pair);
            }
        }
        return removed ? String.join("&", kept) : body;
    }

    private String scrubJson(String body, java.util.Collection<String> ownValues) {
        try {
            JsonNode parsed = JSON.readTree(body);
            if (!(parsed instanceof ObjectNode root)) return body;
            boolean removed = removeBodyFields(root, ownValues);
            if (root.get("variables") instanceof ObjectNode variables) removed |= removeBodyFields(variables, ownValues);
            return removed ? JSON.writeValueAsString(root) : body;
        } catch (JsonProcessingException exception) {
            return body;
        }
    }

    private boolean removeBodyFields(ObjectNode object, java.util.Collection<String> ownValues) {
        List<String> remove = new ArrayList<>();
        for (var field : object.properties()) {
            if (bodyFieldNames.contains(field.getKey().toLowerCase(Locale.ROOT))
                    && !hasPlaceholder(field.getValue().toString()) && !ownValues.contains(field.getValue().asText())) {
                remove.add(field.getKey());
            }
        }
        object.remove(remove);
        return !remove.isEmpty();
    }

    private static String contentType(List<String> headers) {
        for (String header : headers) {
            int colon = header == null ? -1 : header.indexOf(':');
            if (colon > 0 && header.substring(0, colon).strip().equalsIgnoreCase("Content-Type")) {
                return header.substring(colon + 1).strip();
            }
        }
        return null;
    }

    private List<String> scrubHeaders(List<String> lines, String connected) {
        String host = lines.stream().filter(line -> line != null && line.regionMatches(true, 0, "Host:", 0, 5)).findFirst()
                .map(line -> line.substring(5).strip()).orElse("");
        List<String> headers = new ArrayList<>();
        for (String header : lines) {
            int colon = header == null ? -1 : header.indexOf(':');
            if (colon <= 0) {
                headers.add(header);
                continue;
            }
            String name = header.substring(0, colon).strip();
            String value = header.substring(colon + 1).strip();
            String lowerName = name.toLowerCase(Locale.ROOT);
            if ("cookie".equals(lowerName)) {
                String kept = keptCookies(value, sessionCookies(usersOf, host, connected));
                if (kept == null) {
                    headers.add(header); // nothing removed: the line stays byte for byte
                } else if (!kept.isEmpty()) {
                    headers.add(name + ": " + kept);
                }
                continue;
            }
            if (headerNames.contains(lowerName) && !hasPlaceholder(value)) {
                continue;
            }
            headers.add(header);
        }
        return headers;
    }

    /** The cookie pairs to keep, joined; null when no pair is removed. */
    private String keptCookies(String value, Set<String> ofUsers) {
        List<String> kept = new ArrayList<>();
        boolean removed = false;
        for (String pair : value.split(";")) {
            String trimmed = pair.strip();
            if (trimmed.isEmpty()) {
                continue;
            }
            int equals = trimmed.indexOf('=');
            String name = equals < 0 ? trimmed : trimmed.substring(0, equals).strip();
            if (hasPlaceholder(trimmed) || !isIdentityCookie(name) && !ofUsers.contains(name)) {
                kept.add(trimmed);
            } else {
                removed = true;
            }
        }
        return removed ? String.join("; ", kept) : null;
    }

    private static final Set<String> SIGNATURE_HEADERS = Set.of("authorization", "x-amz-date", "x-amz-security-token", "x-amz-content-sha256");

    /** Orders the names of {@link #fields}: whatever their case, but {@code token} and {@code Token} are two cookies. */
    public static final java.util.Comparator<String> BY_NAME = (one, two) -> {
        int order = one.compareToIgnoreCase(two);
        return order != 0 || !one.startsWith(IdentityScrubber.COOKIE) ? order : one.compareTo(two);
    };

    /** Every header, {@code cookie NAME} and {@code query parameter NAME} of a request with its values, by {@link #BY_NAME}. */
    public static java.util.TreeMap<String, List<String>> fields(String requestLine, List<String> headers) {
        java.util.TreeMap<String, List<String>> fields = new java.util.TreeMap<>(BY_NAME);
        java.util.function.BiConsumer<String, String> add = (name, value) -> fields.computeIfAbsent(name, key -> new ArrayList<>()).add(value);
        for (String header : headers) {
            int colon = header == null ? -1 : header.indexOf(':');
            if (colon <= 0) continue;
            String name = header.substring(0, colon).strip(), value = header.substring(colon + 1).strip();
            if (!name.equalsIgnoreCase("Cookie")) add.accept(name, value);
            else for (String pair : value.split(";")) {
                if (!pair.isBlank()) add.accept(COOKIE + name(pair).strip(), value(pair).strip());
            }
        }
        String[] line = Objects.requireNonNullElse(requestLine, "").split(" ", 3);
        int query = line.length < 2 ? -1 : line[1].indexOf('?');
        if (query >= 0) for (String pair : line[1].substring(query + 1).split("&")) {
            if (!pair.isEmpty()) add.accept(QUERY + decode(name(pair)), value(pair));
        }
        return fields;
    }
    private static String name(String pair) { int equals = pair.indexOf('='); return equals < 0 ? pair : pair.substring(0, equals); }
    private static String value(String pair) { int equals = pair.indexOf('='); return equals < 0 ? "" : pair.substring(equals + 1); }

    /** The request line and headers without these values of {@link #fields}; another value of the same field stays. */
    public static Scrubbed without(String requestLine, List<String> headers, java.util.Map<String, List<String>> gone) {
        List<String> kept = new ArrayList<>();
        for (String header : headers) {
            int colon = header == null ? -1 : header.indexOf(':');
            String name = colon <= 0 ? "" : header.substring(0, colon).strip(), value = colon <= 0 ? "" : header.substring(colon + 1).strip();
            if (!name.equalsIgnoreCase("Cookie")) {
                if (!gone.getOrDefault(name, List.of()).contains(value)) kept.add(header);
                continue;
            }
            List<String> pairs = java.util.Arrays.stream(value.split(";")).filter(pair -> !pair.isBlank()).map(String::strip).toList();
            List<String> left = pairs.stream().filter(pair -> !gone.getOrDefault(COOKIE + name(pair).strip(), List.of()).contains(value(pair).strip())).toList();
            if (left.size() == pairs.size()) kept.add(header);
            else if (!left.isEmpty()) kept.add(name + ": " + String.join("; ", left));
        }
        String[] line = Objects.requireNonNullElse(requestLine, "").split(" ", 3);
        int query = line.length < 2 ? -1 : line[1].indexOf('?');
        if (query >= 0) {
            String left = java.util.Arrays.stream(line[1].substring(query + 1).split("&", -1))
                    .filter(pair -> pair.isEmpty() || !gone.getOrDefault(QUERY + decode(name(pair)), List.of()).contains(value(pair))).collect(java.util.stream.Collectors.joining("&"));
            line[1] = line[1].substring(0, query) + (left.isEmpty() ? "" : "?" + left);
        }
        return new Scrubbed(query < 0 ? requestLine : String.join(" ", line), kept, "", true);
    }
    public static final String COOKIE = "cookie ", QUERY = "query parameter ";

    /**
     * The {@link #fields} that say who sends a request; one with a placeholder was written on purpose and is left out.
     *
     * @param surely only what is a person's for certain: {@code Authorization}, a signature, session cookies and the names the
     *     actor's own auth sets, not the key of an application or the Basic login in front of a test site
     */
    public java.util.TreeMap<String, List<String>> identity(String requestLine, List<String> headers, String connected, boolean surely) {
        java.util.TreeMap<String, List<String>> fields = fields(requestLine, headers);
        Set<String> ofUsers = sessionCookies(usersOf, fields.getOrDefault("Host", List.of("")).getLast(), connected);
        fields.replaceAll((name, values) -> values.stream().filter(value -> !hasPlaceholder(value)
                && !(surely && name.equalsIgnoreCase("Authorization") && !sets(name) && GATE.matcher(value).lookingAt())).toList());
        fields.entrySet().removeIf(field -> {
            String name = field.getKey(), lower = name.toLowerCase(Locale.ROOT);
            if (field.getValue().isEmpty()) return true;
            if (name.startsWith(COOKIE)) return !isIdentityCookie(name.substring(COOKIE.length())) && !ofUsers.contains(name.substring(COOKIE.length()));
            if (name.startsWith(QUERY)) return !(surely ? extraQuery : queryParameterNames).contains(lower.substring(QUERY.length()));
            return !(surely ? SIGNATURE_HEADERS.contains(lower) || extraHeaders.contains(lower) : headerNames.contains(lower));
        });
        return fields;
    }

    private static final Pattern GATE = Pattern.compile("(?i)(basic|digest)\\b");

    /** Whether the actor's own auth sets one of {@link #fields}. */
    public boolean sets(String field) {
        String lower = field.toLowerCase(Locale.ROOT);
        return lower.startsWith(COOKIE) ? extraCookies.contains(lower.substring(COOKIE.length()))
                : lower.startsWith(QUERY) ? extraQuery.contains(lower.substring(QUERY.length())) : extraHeaders.contains(lower);
    }

    /** Whether one of {@link #fields} is the key of an application: it says nothing of the person, unless their own auth sets it. */
    public boolean isApplicationKey(String field) {
        return Set.of("x-api-key", QUERY + "api_key", QUERY + "apikey").contains(field.toLowerCase(Locale.ROOT)) && !sets(field);
    }

    /** Whether a header carries credentials ({@code Authorization}, {@code X-Api-Key}, … plus the actor's own). */
    public boolean isIdentityHeader(String name) {
        return headerNames.contains(name.strip().toLowerCase(Locale.ROOT));
    }

    /** Whether a query parameter name carries a token ({@code access_token}, {@code api_key}, …). */
    public boolean isIdentityQueryParameter(String name) {
        return queryParameterNames.contains(name.strip().toLowerCase(Locale.ROOT));
    }

    /**
     * Returns whether a cookie name carries identity: one of the actor's own auth cookie names or a
     * name made of session/auth words ({@code session}, {@code JSESSIONID}, {@code remember_me},
     * {@code access_token}), or a platform's login cookie ({@code .ASPXAUTH}, {@code FedAuth}). CSRF/XSRF cookies are
     * never treated as identity.
     *
     * @param name cookie name
     * @return true when the captured value must not be sent as another actor
     */
    public boolean isIdentityCookie(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (cookieNames.contains(lower)) {
            return true;
        }
        if (!wellKnown || lower.contains("csrf") || lower.contains("xsrf")) {
            return false;
        }
        String compact = lower.replaceAll("[^a-z0-9]", "");
        if (IDENTITY_COOKIE_WORDS.contains(compact) || compact.contains("session")
                || PLATFORM_LOGIN_COOKIE.matcher(lower).matches()) {
            return true;
        }
        for (String word : lower.split("[^a-z0-9]+")) {
            if (IDENTITY_COOKIE_WORDS.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private String scrubQuery(String pathAndQuery) {
        String target = Objects.requireNonNullElse(pathAndQuery, "");
        int queryStart = target.indexOf('?');
        if (queryStart < 0) {
            return target;
        }
        int fragmentStart = target.indexOf('#', queryStart);
        String query = fragmentStart < 0 ? target.substring(queryStart + 1) : target.substring(queryStart + 1, fragmentStart);
        String fragment = fragmentStart < 0 ? "" : target.substring(fragmentStart);
        List<String> kept = new ArrayList<>();
        boolean removed = false;
        for (String pair : query.split("&", -1)) {
            int equals = pair.indexOf('=');
            String rawName = equals < 0 ? pair : pair.substring(0, equals);
            String value = equals < 0 ? "" : pair.substring(equals + 1);
            if (queryParameterNames.contains(decode(rawName).toLowerCase(Locale.ROOT)) && !hasPlaceholder(value)) {
                removed = true;
                continue;
            }
            kept.add(pair);
        }
        if (!removed) {
            return target;
        }
        String path = target.substring(0, queryStart);
        return (kept.isEmpty() ? path : path + "?" + String.join("&", kept)) + fragment;
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            return value;
        }
    }

    private static boolean hasPlaceholder(String value) {
        int open = value.indexOf("{{");
        return open >= 0 && value.indexOf("}}", open + 2) > open;
    }

    private static Set<String> without(Set<String> names, Set<String> removed) {
        return names.stream().filter(name -> !removed.contains(name)).collect(java.util.stream.Collectors.toSet());
    }

    private static Set<String> lowerCaseUnion(Set<String> defaults, Set<String> extras) {
        LinkedHashSet<String> names = new LinkedHashSet<>(defaults);
        if (extras != null) {
            for (String extra : extras) {
                if (extra != null && !extra.isBlank()) {
                    names.add(extra.strip().toLowerCase(Locale.ROOT));
                }
            }
        }
        return Set.copyOf(names);
    }
}
