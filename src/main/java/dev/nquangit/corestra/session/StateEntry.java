package dev.nquangit.corestra.session;

import dev.nquangit.corestra.http.cookie.CookieJar;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * One stored session value with the bucket it lives in. Editors keep the bucket instead of parsing a prefixed key:
 * a linked actor's variable named {@code header.x} and its header {@code x} are different values.
 *
 * @param bucket where the value is stored
 * @param key key inside the bucket
 * @param value raw value
 * @param attributes of a {@link Bucket#JAR_COOKIE}: {@code Domain=app.test; HostOnly; Path=/}, as {@link CookieJar#text()} writes them
 */
public record StateEntry(Bucket bucket, String key, String value, String attributes) {
    /** Where a value is stored: a standalone profile's values, or a linked actor's variables, headers or cookies (its own, or one of its cookie jar). */
    public enum Bucket {
        VALUE("value", "session."),
        VARIABLE("variable", "auth."),
        HEADER("header", "auth.header."),
        COOKIE("cookie", "auth.cookie."),
        JAR_COOKIE("cookie", "");

        private final String label;
        private final String prefix;

        Bucket(String label, String prefix) {
            this.label = label;
            this.prefix = prefix;
        }

        /** Column/combo label. */
        public String label() {
            return label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public StateEntry {
        Objects.requireNonNull(bucket, "bucket");
        key = key == null ? "" : key;
        value = value == null ? "" : value;
        attributes = attributes == null ? "" : attributes;
    }

    /** A value that is no {@link Bucket#JAR_COOKIE}. */
    public StateEntry(Bucket bucket, String key, String value) {
        this(bucket, key, value, "");
    }

    /** The request-template placeholder that renders this value, e.g. {@code {{auth.header.X}}}. */
    public String placeholder() {
        return "{{" + bucket.prefix + key + "}}";
    }

    /** One entry per cookie of a {@link CookieJar}'s text; a line that is no cookie becomes one without a value, so it stays visible. */
    public static List<StateEntry> cookies(String jar) {
        return Objects.requireNonNullElse(jar, "").lines().filter(line -> !line.isBlank()).map(line -> {
            String[] parts = line.split(";", 2);
            int equals = parts[0].indexOf('=');
            return new StateEntry(Bucket.JAR_COOKIE, (equals < 0 ? parts[0] : parts[0].substring(0, equals)).strip(),
                    equals < 0 ? "" : parts[0].substring(equals + 1).strip(), parts.length < 2 ? "" : parts[1].strip());
        }).toList();
    }

    /** This cookie with other fields. One the server deleted, or that has ended, is sent again; any other end is kept. */
    public StateEntry cookie(String name, String value, String host, String path, long now) {
        List<String> next = new ArrayList<>();
        String to = host.strip().toLowerCase(java.util.Locale.ROOT);
        if (!to.isEmpty()) next.add("Domain=" + to.replaceFirst("^\\.", "") + (to.startsWith(".") ? "" : "; HostOnly"));
        next.add("Path=" + (path.isBlank() ? "/" : path.strip()));
        for (String attribute : attributes.split(";")) {
            String own = attribute.strip();
            if (!own.isEmpty() && !own.matches("(?i)(domain=.*|hostonly|path=.*|removed)") && !(own.matches("(?i)expires=.*") && endsAt() <= now)) next.add(own);
        }
        return new StateEntry(Bucket.JAR_COOKIE, name.strip(), value.strip(), String.join("; ", next));
    }

    /** Host of a jar cookie: {@code app.test}, {@code .app.test} with its subdomains, "" for every host. */
    public String host() {
        String domain = attribute("domain");
        return domain.isEmpty() || attributes.matches("(?i)(.*;)?\\s*hostonly\\s*(;.*)?") ? domain : "." + domain;
    }

    /** Path of a jar cookie. */
    public String path() {
        String path = attribute("path");
        return path.isEmpty() ? "/" : path;
    }

    /** Whether the server deleted this jar cookie: it is kept so that a captured request does not bring it back. */
    public boolean deleted() {
        return attributes.matches("(?i)(.*;)?\\s*removed\\s*(;.*)?");
    }

    /** When a jar cookie ends; 0 = with the session. */
    public long endsAt() {
        try {
            return Instant.parse(attribute("expires")).toEpochMilli();
        } catch (java.time.format.DateTimeParseException none) {
            return 0L;
        }
    }

    /** Where a jar cookie is sent: {@code app.test /admin}, {@code any host}. */
    public String place() {
        return (host().isEmpty() ? "any host" : host()) + (path().equals("/") ? "" : " " + path());
    }

    /** The jar's line for this cookie. */
    public String line() {
        return key + "=" + value + (attributes.isEmpty() ? "" : "; " + attributes);
    }

    /** Why the jar cannot hold this cookie as it is written, or null. */
    public String cookieProblem() {
        if (key.matches("(?s).*[=;\\r\\n].*")) return "Cookie name '" + key + "' holds '=', ';' or a line break.";
        if (value.matches("(?s).*[;\\r\\n].*")) return "The value of cookie '" + key + "' holds ';' or a line break, which ends a cookie.";
        if (!path().startsWith("/") || path().matches("(?s).*[\\r\\n].*") || attribute("path").isEmpty()) return "The path of cookie '" + key + "' has to start with '/' and hold no ';'.";
        if (host().matches("(?s).*[/\\s].*|[^\\[]*:.*")) return "The host of cookie '" + key + "' is a name such as app.test, without scheme and port.";
        List<StateEntry> read = cookies(CookieJar.parse(line()).text());
        return read.size() == 1 && read.getFirst().sameCookie(this) && read.getFirst().value.equals(value) ? null
                : "Cookie '" + key + "' for " + place() + " cannot be stored as written.";
    }

    /** Whether both are the same cookie to a browser: name, domain and path. */
    public boolean sameCookie(StateEntry other) {
        return bucket == other.bucket && key.equals(other.key) && attribute("domain").equals(other.attribute("domain")) && path().equals(other.path());
    }

    private String attribute(String name) {
        for (String attribute : attributes.split(";")) {
            int equals = attribute.indexOf('=');
            if (equals > 0 && attribute.substring(0, equals).strip().equalsIgnoreCase(name)) return attribute.substring(equals + 1).strip();
        }
        return "";
    }
}
