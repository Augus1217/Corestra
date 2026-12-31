package dev.nquangit.corestra.integration.calls;

import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.persistence.PersistedObject;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import dev.nquangit.corestra.http.WireText;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The headers of a request in Repeater or Intruder that call project functions:
 * {@code X-Corestra-Before: k7f2 order = create_order {"amount": 5}}. The first word is the key of the project, so a
 * header planted by a tested page calls nothing.
 */
public final class CallHeaders {
    public static final String BEFORE = "X-Corestra-Before";
    public static final String AFTER = "X-Corestra-After";
    /** What the calls gave, on the response Burp shows. */
    public static final String RESULT = "X-Corestra-Result";
    /** Names that already mean something between braces. */
    static final Set<String> RESERVED = Set.of("request", "response", "auth", "credentials", "session", "runtime", "profile",
            "totp", "pkce", "data", "csrf");

    private static final String KEY = "corestra.calls.key";
    private static final Pattern CALL = Pattern.compile("\\s*(\\S+)\\s+([^\\s=]+)\\s*=\\s*([^{]*)(\\{.*)?", Pattern.DOTALL);
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");
    private static final Pattern ESCAPE = Pattern.compile("\\\\u([0-9a-fA-F]{4})");
    private static final ObjectMapper JSON = JsonMapper.builder().enable(JsonWriteFeature.ESCAPE_NON_ASCII)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).build();

    private CallHeaders() { }

    /** @param args argument name → its value: text (numbers as they were written), or an object or array */
    public record Call(boolean before, String key, String name, String function, Map<String, JsonNode> args) {
        public Call { args = Collections.unmodifiableMap(new LinkedHashMap<>(args)); }

        public String header() { return before ? BEFORE : AFTER; }

        /** "order = create_order", as the user wrote it. */
        public String shown() { return name + " = " + function; }

        /** The arguments as they stand in a form field. */
        public Map<String, String> texts() {
            Map<String, String> texts = new LinkedHashMap<>();
            args.forEach((name, value) -> texts.put(name, value.isTextual() ? value.asText() : value.toString()));
            return texts;
        }
    }

    public static boolean isCall(String header) { return BEFORE.equalsIgnoreCase(header) || AFTER.equalsIgnoreCase(header); }

    public static boolean has(HttpRequest request) { return request.hasHeader(BEFORE) || request.hasHeader(AFTER); }

    /** {@code request} without any call: the target never sees one. */
    public static HttpRequest strip(HttpRequest request) {
        if (request == null) return null;
        for (String name : List.of(BEFORE, AFTER))
            for (int i = 0; i < 256 && request.hasHeader(name); i++) request = request.withRemovedHeader(name); // Burp removes one copy per call
        if (has(request)) throw new IllegalStateException("The headers that call functions could not be removed");
        return request;
    }

    /** The project key a header value starts with. */
    public static String keyOf(String value) { return value.strip().split("\\s", 2)[0]; }

    /** @throws IllegalArgumentException saying what is wrong with {@code value} */
    public static Call read(boolean before, String value) {
        Matcher parts = CALL.matcher(WireText.readable(value));
        String function = parts.matches() ? unescape(parts.group(3).strip()) : "";
        if (function.isEmpty()) throw new IllegalArgumentException("“" + value.strip() + "” cannot be read. Write: key name = function {\"parameter\": \"value\"}");
        String problem = nameProblem(parts.group(2));
        if (problem != null) throw new IllegalArgumentException(problem);
        return new Call(before, parts.group(1), parts.group(2), function, arguments(parts.group(2), parts.group(4)));
    }

    /** Why a call cannot have this name, or null. */
    public static String nameProblem(String name) {
        if (!NAME.matcher(name).matches()) return "The name “" + name + "” must start with a letter and hold only letters A-Z, digits and _";
        return RESERVED.contains(name.toLowerCase(Locale.ROOT)) ? "The name “" + name + "” already means something else in {{…}}. Choose another one" : null;
    }

    private static Map<String, JsonNode> arguments(String call, String text) {
        Map<String, JsonNode> args = new LinkedHashMap<>();
        if (text == null) return args;
        // \{{ is no escape of JSON, and here it means the same as in the request: the text itself
        try (JsonParser parser = JSON.createParser(text.replaceAll("(?<!\\\\)((?:\\\\{2})*)\\\\(?=\\{\\{)", "$1\\\\\\\\"))) {
            parser.nextToken();
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String name = parser.currentName();
                JsonToken token = parser.nextToken();
                if (token == JsonToken.VALUE_NULL)
                    throw new IllegalArgumentException(call + ": the argument “" + name + "” is null. Write \"\" for an empty value, or \"null\" for that word");
                args.put(name, token.isStructStart() ? parser.readValueAsTree() : TextNode.valueOf(parser.getText()));
            }
            if (parser.nextToken() != null) throw new IOException("text after the closing brace");
        } catch (IOException broken) {
            String why = broken instanceof com.fasterxml.jackson.core.JsonProcessingException json ? json.getOriginalMessage() : broken.getMessage();
            throw new IllegalArgumentException(call + ": the arguments are not valid JSON (" + why + ")");
        }
        return args;
    }

    /** The header value, in ASCII. @param args texts, or JSON objects and arrays */
    public static String write(String key, String name, String function, Map<String, ?> args) {
        StringBuilder escaped = new StringBuilder();
        for (char c : function.toCharArray()) escaped.append(c < 0x20 || c > 0x7E || c == '{' || c == '\\' ? String.format("\\u%04x", (int) c) : String.valueOf(c));
        return key + " " + name + " = " + escaped + (args.isEmpty() ? "" : " " + json(args));
    }

    private static String unescape(String text) {
        return ESCAPE.matcher(text).replaceAll(match -> Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(match.group(1), 16))));
    }

    /** One line of ASCII: {@code {"order.id": "1042", "undo": "done"}}. */
    public static String json(Map<String, ?> values) {
        return values.entrySet().stream().map(entry -> quoted(entry.getKey()) + ": " + quoted(entry.getValue())).collect(Collectors.joining(", ", "{", "}"));
    }

    private static String quoted(Object value) {
        try { return JSON.writeValueAsString(value).replace("\u007f", "\\u007f"); }
        catch (IOException impossible) { throw new IllegalStateException(impossible); }
    }

    /** The key of this project, made on first use. Not exported: a request goes with the project it was written in. */
    public static synchronized String projectKey(PersistedObject data) {
        String key = data.getString(KEY);
        if (key != null && !key.isBlank()) return key;
        String letters = "abcdefghjkmnpqrstuvwxyz23456789";
        key = new SecureRandom().ints(8, 0, letters.length()).mapToObj(i -> String.valueOf(letters.charAt(i))).collect(Collectors.joining());
        data.setString(KEY, key);
        return key;
    }
}
