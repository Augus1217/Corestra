package dev.nquangit.corestra.integration.calls;

import dev.nquangit.corestra.http.transform.JsonCast;
import dev.nquangit.corestra.http.transform.PlaceholderPipe;
import dev.nquangit.corestra.http.transform.ValueTransformService;
import dev.nquangit.corestra.session.RequestTemplateRenderer;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds {@code {{key | transform}}} in a text, also percent-encoded as a URL or a form holds it, in one pass. */
final class CallPlaceholders {
    static final ValueTransformService TRANSFORMS = new ValueTransformService();
    /** Possessive: a long run never backtracks. */
    private static final Pattern ANY = Pattern.compile("\\{\\{([^{}|]++(?:\\|[^{}]*+)?)}}|(?i:%7B%7B)((?:[A-Za-z0-9_.*+:|$~-]|%(?!7[BbDd])[0-9A-Fa-f]{2})++)(?i:%7D%7D)");
    private static final Pattern DOTTED = Pattern.compile("[A-Za-z][A-Za-z0-9_]*+(?:\\.[A-Za-z0-9_-]++)++");

    private CallPlaceholders() { }

    /** What a key belongs to; TEXT = not ours to judge, such as <code>{{7*7}}</code>. */
    enum Kind { REQUEST, RESPONSE, CALL, SESSION, UNKNOWN, TEXT }

    /** @param malformed why its transforms cannot be read, or null */
    record Found(String shown, String key, List<String> transforms, String malformed, boolean encoded) {
        String head() { return key.substring(0, Math.max(0, key.indexOf('.'))); }
        String rest() { return key.substring(key.indexOf('.') + 1); }

        Kind kind(Set<String> calls) {
            if (calls.contains(key) || calls.contains(head())) return Kind.CALL;
            if (key.startsWith("totp:")) return Kind.SESSION;
            return switch (head()) {
                case "request" -> Kind.REQUEST;
                case "response" -> Kind.RESPONSE;
                default -> CallHeaders.RESERVED.contains(head()) ? Kind.SESSION : DOTTED.matcher(key).matches() ? Kind.UNKNOWN : Kind.TEXT;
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
            Found found = found(inner, encoded);
            String replacement = value.apply(found);
            if (replacement == null) continue;
            int start = matcher.start(), end = matcher.end();
            if (encoded) replacement = URLEncoder.encode(dev.nquangit.corestra.http.WireText.readable(replacement), StandardCharsets.UTF_8).replace("+", "%20");
            else if (JsonCast.of(found.transforms()).isPresent() && JsonCast.quoted(text, start, end)) { start--; end++; } // "{{id | number}}" → 42
            out.append(text, last, start).append(replacement);
            last = end;
        }
        return last == 0 ? text : out.append(text, last, text.length()).toString();
    }

    /** The first placeholder in {@code value} the Session Handler would fill, or null. */
    static String firstOfSession(String value) {
        String text = value.replaceAll("(?i)%7B", "{").replaceAll("(?i)%7D", "}");
        if (!RequestTemplateRenderer.opensPlaceholder(text)) return null;
        String[] first = {"{{…}}"};
        boolean[] found = {false};
        replace(text, one -> {
            if (!found[0] && one.kind(Set.of()) == Kind.SESSION) { first[0] = one.shown(); found[0] = true; }
            return null;
        });
        return first[0];
    }

    private static Found found(String inner, boolean encoded) {
        String shown = "{{" + inner.strip() + "}}";
        try {
            PlaceholderPipe.Expression expression = PlaceholderPipe.parse(inner);
            return new Found(shown, expression.key(), expression.transforms(), null, encoded);
        } catch (IllegalArgumentException malformed) {
            return new Found(shown, PlaceholderPipe.keyOf(inner.split("\\|", 2)[0]), List.of(), malformed.getMessage(), encoded);
        }
    }
}
