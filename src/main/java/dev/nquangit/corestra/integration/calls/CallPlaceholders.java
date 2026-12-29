package dev.nquangit.corestra.integration.calls;

import dev.nquangit.corestra.http.transform.JsonCast;
import dev.nquangit.corestra.http.transform.PlaceholderPipe;
import dev.nquangit.corestra.http.transform.ValueTransformService;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds {@code {{key | transform}}} in a text, also percent-encoded as a URL or a form holds it, in one pass. */
public final class CallPlaceholders {
    static final ValueTransformService TRANSFORMS = new ValueTransformService();
    /** Possessive: a long run never backtracks. */
    private static final Pattern ANY = Pattern.compile("\\{\\{([^{}|]++(?:\\|[^{}]*+)?)}}|(?i:%7B%7B)((?:[A-Za-z0-9_.*+:|$~-]|%(?!7[BbDd])[0-9A-Fa-f]{2})++)(?i:%7D%7D)");
    private static final Pattern DOTTED = Pattern.compile("[A-Za-z][A-Za-z0-9_]*+(?:\\.[A-Za-z0-9_-]++)++");

    /** How a placeholder of the Session Handler starts, once percent-encoding is read. */
    private static final Pattern OF_SESSION = Pattern.compile("\\{\\{\\s*(?:totp:|(?:auth|session|credentials|data|runtime|profile)\\.)[^{}]*+}{0,2}");

    /** Answer of a value function: leave the text as it is, without the backslash before it. */
    static final String LITERAL = "\0literal";

    private CallPlaceholders() { }

    /** What a key belongs to; TEXT = not ours to judge, such as <code>{{7*7}}</code>; LITERAL = the user says it is text. */
    enum Kind { REQUEST, RESPONSE, CALL, SESSION, UNKNOWN, TEXT, LITERAL }

    /**
     * @param written   as it stands in the text
     * @param malformed why its transforms cannot be read, or null
     * @param escaped   a backslash stands before it: <code>\{{config.items}}</code> is that text, not a value of ours
     */
    record Found(String shown, String written, String key, List<String> transforms, String malformed, boolean encoded, boolean escaped) {
        String head() { return key.substring(0, Math.max(0, key.indexOf('.'))); }
        String asText() { return ". To send this text itself, write \\" + written; }
        String rest() { return key.substring(key.indexOf('.') + 1); }

        Kind kind(Set<String> calls) {
            if (calls.contains(key) || calls.contains(head())) return Kind.CALL;
            if (key.startsWith("totp:")) return Kind.SESSION;
            return switch (head()) {
                case "request" -> escaped ? Kind.LITERAL : Kind.REQUEST; // {{request.application.__globals__}} is a common payload
                case "response" -> escaped ? Kind.LITERAL : Kind.RESPONSE;
                default -> CallHeaders.RESERVED.contains(head()) ? Kind.SESSION : !DOTTED.matcher(key).matches() ? Kind.TEXT : escaped ? Kind.LITERAL : Kind.UNKNOWN;
            };
        }

        /** {@code value} through the transforms. */
        String transformed(String value) {
            if (malformed != null) throw new IllegalArgumentException(shown + ": " + malformed);
            return PlaceholderPipe.apply(key, value, transforms, TRANSFORMS);
        }
    }

    /** {@code text} with every placeholder {@code value} answers replaced; null leaves it as written. A value put in is never read again. */
    static String replace(String text, Function<Found, String> value) {
        Matcher matcher = ANY.matcher(text);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            boolean encoded = matcher.group(1) == null;
            String inner = encoded ? URLDecoder.decode(matcher.group(2), StandardCharsets.UTF_8) : matcher.group(1);
            int start = matcher.start(), end = matcher.end();
            Found found = found(inner, matcher.group(), encoded, escaped(text, start));
            String replacement = value.apply(found);
            if (replacement == null) continue;
            if (replacement.equals(LITERAL)) { start--; replacement = found.written(); }
            else if (encoded) replacement = URLEncoder.encode(dev.nquangit.corestra.http.WireText.readable(replacement), StandardCharsets.UTF_8).replace("+", "%20");
            else if (JsonCast.of(found.transforms()).isPresent() && JsonCast.quoted(text, start, end)) { start--; end++; } // "{{id | number}}" → 42
            out.append(text, last, start).append(replacement);
            last = end;
        }
        return last == 0 ? text : out.append(text, last, text.length()).toString();
    }

    /** An odd number of backslashes: in JSON, two are one backslash of the text. */
    private static boolean escaped(String text, int start) {
        int at = start;
        while (at > 0 && text.charAt(at - 1) == '\\') at--;
        return (start - at) % 2 == 1;
    }

    /** {@code text} without the backslash of what the user marked as text. */
    static String plain(String text, Set<String> calls) { return replace(text, found -> found.kind(calls) == Kind.LITERAL ? LITERAL : null); }

    /** Every placeholder in {@code text}. */
    public static List<String> shown(String text) { return all(text, one -> true); }

    /** Every placeholder in {@code text} that {@code wanted} takes, as {@code {{…}}}. */
    static List<String> all(String text, Predicate<Found> wanted) {
        List<String> all = new ArrayList<>();
        replace(text, one -> { if (wanted.test(one)) all.add(one.shown()); return null; });
        return all;
    }

    /** The first placeholder the Session Handler would fill in {@code after} that was not in {@code before}, or null. */
    static String newOfSession(String before, String after) {
        List<String> had = ofSession(before);
        return ofSession(after).stream().filter(one -> !had.remove(one)).findFirst().orElse(null);
    }

    /** Found by how they start, also inside other braces and in every percent-encoded form: a target must not find a way around. */
    private static List<String> ofSession(String text) {
        List<String> all = new ArrayList<>();
        String decoded = Pattern.compile("%([0-9A-Fa-f]{2})").matcher(text).replaceAll(one -> Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(one.group(1), 16))));
        for (String form : decoded.contains("{{+") ? List.of(decoded, decoded.replace('+', ' ')) : List.of(decoded)) OF_SESSION.matcher(form).results().forEach(one -> all.add(one.group()));
        return all;
    }

    private static Found found(String inner, String written, boolean encoded, boolean escaped) {
        String shown = "{{" + inner.strip() + "}}";
        try {
            PlaceholderPipe.Expression expression = PlaceholderPipe.parse(inner);
            return new Found(shown, written, expression.key(), expression.transforms(), null, encoded, escaped);
        } catch (IllegalArgumentException malformed) {
            return new Found(shown, written, PlaceholderPipe.keyOf(inner.split("\\|", 2)[0]), List.of(), malformed.getMessage(), encoded, escaped);
        }
    }
}
