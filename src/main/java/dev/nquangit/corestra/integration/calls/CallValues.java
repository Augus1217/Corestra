package dev.nquangit.corestra.integration.calls;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import dev.nquangit.corestra.http.WireText;
import dev.nquangit.corestra.http.extract.ExtractionService;
import dev.nquangit.corestra.http.json.JsonPathSelector;
import dev.nquangit.corestra.http.transform.JsonCast;
import dev.nquangit.corestra.integration.calls.CallHeaders.Call;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the placeholders of one send stand for, as far as it has come: {@code {{order.id}}}, {@code {{request.json.amount}}},
 * {@code {{response.cookie.sid}}}. A value that is not there is an {@link IllegalArgumentException} with the reason, never a guess.
 */
public final class CallValues {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Map<String, Map<String, String>> results = new HashMap<>();
    private final Set<String> failed = new HashSet<>();
    private Message request, response;
    /** Every call of the request, also those that have not run. */
    private final Set<String> names = new HashSet<>();
    /** The request holds the results of the calls already. */
    private boolean filled;

    private record Message(String who, int status, List<String> headers, String body) { }

    /** @param names every call of the request */
    public CallValues(java.util.Collection<String> names) { this.names.addAll(names); }

    public void results(String call, Map<String, String> values) { results.put(call, values); }

    /** {@code call} did not work, so nothing can be read from it. */
    public void failed(String call) { failed.add(call); }

    /** Once as written, and again with the results in it. @param body as Burp hands it over, one char per byte */
    public void request(List<String> headers, String body) {
        filled = request != null;
        request = filled ? new Message("request", 0, List.copyOf(headers), body)
                : new Message("request", 0, headers.stream().map(line -> CallPlaceholders.plain(line, names)).toList(), CallPlaceholders.plain(body, names));
    }

    public void response(int status, List<String> headers, String body) { response = new Message("response", status, List.copyOf(headers), body); }

    /** The arguments of a call, filled in after their JSON was read: a quote in a value breaks nothing. */
    public Map<String, String> arguments(Call call) {
        Map<String, String> filled = new LinkedHashMap<>();
        call.args().forEach((name, value) -> filled.put(name, value.isTextual() ? argument(value.asText()) : filled(value).toString()));
        return filled;
    }

    /** A copy of {@code node} with every text in it filled; a text that is one placeholder ending in a JSON cast takes that type. */
    private JsonNode filled(JsonNode node) {
        if (node.isTextual()) {
            String quoted = "\"" + node.asText() + "\"", value = CallPlaceholders.replace(quoted, found -> value(found, true));
            if (value.startsWith("\"") || quoted.equals(value)) return TextNode.valueOf(value.substring(1, value.length() - 1));
            try { return JSON.readTree(value); } catch (java.io.IOException impossible) { return TextNode.valueOf(value); } // the cast has checked it
        }
        if (node instanceof ArrayNode array) {
            ArrayNode out = JSON.createArrayNode();
            array.forEach(item -> out.add(filled(item)));
            return out;
        }
        if (node instanceof ObjectNode object) {
            ObjectNode out = JSON.createObjectNode();
            object.properties().forEach(field -> out.set(argument(field.getKey()), filled(field.getValue())));
            return out;
        }
        return node;
    }

    /** {@code text} of an argument with its values. */
    public String argument(String text) { return CallPlaceholders.replace(text, found -> value(found, true)); }

    /**
     * {@code text} of the request with the results of the calls, one char per byte as Burp sends it. Placeholders of the
     * session stay for the Session Handler.
     *
     * @param path whether the text is the URL (true) or a header (false), where some values cannot stand; null = a body
     *
     * <p>shortcut: a result that is a binary file is written as text; keep its bytes when a function returns files.</p>
     */
    public String request(String text, Boolean path) {
        String[] last = {""};
        String filled = CallPlaceholders.replace(text, found -> {
            CallPlaceholders.Kind kind = found.kind(names);
            if (kind != CallPlaceholders.Kind.CALL) return kind == CallPlaceholders.Kind.LITERAL ? CallPlaceholders.LITERAL : null;
            String value = value(found, false);
            last[0] = found.shown();
            if (path == null || found.encoded()) return WireText.of(value);
            if (path && value.chars().anyMatch(c -> c <= 0x20 || c == 0x7F))
                throw new IllegalArgumentException(found.shown() + " holds a space or a line break, which cannot stand in a URL. Write %7B%7B" + found.key() + "%7D%7D, which is filled in percent-encoded");
            if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0 || value.indexOf(0) >= 0)
                throw new IllegalArgumentException(found.shown() + " holds a line break, which cannot stand in a header");
            return WireText.of(value);
        });
        // The Session Handler reads the request next: what a server answered, alone or with the text around it, must never make it put a password in.
        String opens = CallPlaceholders.newOfSession(text, filled);
        if (opens != null) throw new IllegalArgumentException("With " + last[0] + " filled in, the request holds " + opens + ", which would be filled with a value of the session");
        return filled;
    }

    private String value(CallPlaceholders.Found found, boolean argument) {
        CallPlaceholders.Kind kind = found.kind(names);
        if (kind == CallPlaceholders.Kind.LITERAL) return CallPlaceholders.LITERAL;
        String value = switch (kind) {
            case TEXT, LITERAL -> null;
            case REQUEST -> part(request, found);
            case RESPONSE -> part(response, found);
            case CALL -> {
                String result = results.getOrDefault(found.head(), Map.of()).get(found.rest());
                if (result == null) throw new IllegalArgumentException("“" + (found.head().isEmpty() ? found.key() : found.head()) + "” gave no " + (failed.contains(found.head()) ? "result" : found.rest()));
                yield result;
            }
            case SESSION, UNKNOWN -> {
                if (argument) throw new IllegalArgumentException(found.shown() + " is not known here");
                yield null;
            }
        };
        return value == null ? null : found.transformed(WireText.readable(value));
    }

    private String part(Message message, CallPlaceholders.Found found) {
        if (message == null) throw new IllegalArgumentException(found.shown() + " is not known yet");
        String rest = found.rest(), what = rest.substring(rest.indexOf('.') + 1), who = "the " + message.who();
        String value = null, missing = who + " has no value at " + what, label = what;
        if (rest.equals("status")) return String.valueOf(message.status());
        if (rest.equals("body")) return message.body();
        if (rest.startsWith("json.")) {
            List<String> values = JsonPathSelector.bodyValues(message.body(), what);
            if (!values.isEmpty()) value = values.getFirst();
            else if (!JsonCast.valid("json", message.body())) missing = who + " is not JSON, so it has no " + what;
        } else if (rest.startsWith("header.")) {
            missing = who + " has no header " + what;
            label = "Header " + what;
            value = message.headers().stream().filter(line -> line.regionMatches(true, 0, what + ":", 0, what.length() + 1)).findFirst()
                    .map(line -> line.substring(what.length() + 1).strip()).orElse(null);
        } else if (rest.startsWith("cookie.")) {
            missing = who + " sets no cookie “" + what + "”";
            int line = ExtractionService.setCookieLine(message.headers(), what);
            if (line >= 0) {
                String pair = message.headers().get(line).split(":", 2)[1].split(";", 2)[0];
                value = pair.substring(pair.indexOf('=') + 1).strip();
            }
        }
        if (value == null) throw new IllegalArgumentException(missing);
        return message == request ? settled(label, value) : value;
    }

    /** The request as written may itself hold a placeholder there; its text must not go on as if it were the value. Any other {@code {{…}}} is text the user marked as such. */
    private String settled(String label, String value) {
        CallPlaceholders.replace(value, inner -> {
            CallPlaceholders.Kind kind = inner.kind(names);
            if (kind == CallPlaceholders.Kind.SESSION || kind == CallPlaceholders.Kind.CALL && !filled) throw new IllegalArgumentException(label + " of the request is " + inner.shown() + ", not a value yet");
            return null;
        });
        return value;
    }
}
