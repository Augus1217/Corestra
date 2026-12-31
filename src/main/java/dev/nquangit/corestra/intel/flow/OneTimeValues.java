package dev.nquangit.corestra.intel.flow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.intel.RawHttpMessages;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/**
 * Finds ids the client makes up for every request, such as {@code X-Request-Id}: another value in each captured request, given by
 * no answer. A server that takes each one only once refuses the captured one. One request alone shows nothing.
 */
public final class OneTimeValues {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern UUID_FORM = Pattern.compile("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern HEX = Pattern.compile("(?i)(?=.*\\d)(?=.*[a-f])[0-9a-f]{16,64}"), ALNUM = Pattern.compile("(?=.*\\d)(?=.*[A-Za-z])[A-Za-z0-9]{16,64}");
    /** Other random-looking values may be a signature or the id of a thing the capture did not show; the name has to say what it is. */
    private static final Pattern NAMED = Pattern.compile("(?i).*(request[-_]?(id|no|uuid)|req[-_]?id|idempoten|nonce|correlation[-_]?id|trace[-_]?id).*");
    /** Names an id of the client's own as well as one the server gave: only the saved answers tell. */
    private static final Pattern MAYBE = Pattern.compile("(?i).*(message|msg|transaction|txn|trans)[-_]?(id|uuid|ref)");
    private static final Pattern EARLIER = Pattern.compile("(?i)(.*\\.)?(x-)?(last|latest|prev(ious)?|orig(inal)?|parent|first|next|related|reply|in-?reply).*");
    private static final Pattern SIGNATURE = Pattern.compile("(?i).*(signature|(^|[-_])sign($|[-_])|hmac|checksum|(^|[-_])mac$).*");

    private OneTimeValues() { }

    /**
     * @param value   {@code runtime.*} variable that makes a value of the same form
     * @param letters transform that gives it the captured upper or lower case; blank = none
     * @param stepIds steps whose request carries the field
     */
    public record Field(InjectRule.Target target, String selector, String value, String letters, List<String> stepIds) {
        public String place() {
            return selector + switch (target) { case REQUEST_HEADER -> " (header)"; case REQUEST_QUERY_PARAMETER -> " (query)"; default -> " (body)"; };
        }
        String key() { return target + " " + selector.toLowerCase(Locale.ROOT); }
    }

    private record Seen(InjectRule.Target target, String selector, Map<String, String> byStep) { }

    public static List<Field> find(FlowDefinition flow) {
        Map<String, Seen> fields = new LinkedHashMap<>();
        Set<String> renewed = new HashSet<>(); // already new each time on another step: then one more request is enough to ask
        for (FlowStep step : flow.steps()) {
            Set<String> written = new HashSet<>();
            for (InjectRule rule : step.injectRules()) if (rule.enabled()) {
                written.add(key(rule.target(), rule.targetSelector()));
                if (String.valueOf(rule.valueSourceKey()).startsWith("runtime.")) renewed.add(key(rule.target(), rule.targetSelector()));
            }
            for (InjectRule rule : flow.rules().sharedInjectRules()) if (rule.enabled()) written.add(key(rule.target(), rule.targetSelector()));
            read(step.requestTemplate(), (at, value) -> {
                if (value.matches("\\{\\{\\s*runtime\\..*")) renewed.add(key(at.target(), at.selector()));
                if (written.contains(key(at.target(), at.selector())) || value.contains("{{")) return;
                fields.computeIfAbsent(key(at.target(), at.selector()), ignored -> new Seen(at.target(), at.selector(), new LinkedHashMap<>())).byStep().put(step.id(), value);
            });
        }
        Map<String, String> answers = new java.util.HashMap<>(); // decoded once, and only when a field needs them
        List<Field> out = new ArrayList<>();
        for (Seen seen : fields.values()) {
            List<String> values = List.copyOf(seen.byStep().values());
            if (values.size() < (renewed.contains(key(seen.target(), seen.selector())) ? 1 : 2) || new HashSet<>(values).size() < values.size()) continue;
            String runtime = form(values);
            boolean named = NAMED.matcher(seen.selector()).matches() || renewed.contains(key(seen.target(), seen.selector()));
            if (runtime == null || EARLIER.matcher(seen.selector()).matches() || !named && !(MAYBE.matcher(seen.selector()).matches() && savedBefore(flow, seen.byStep()))) continue;
            if (givenBefore(flow, seen.byStep(), answers)) continue; // an echo in the answer to the same request is no gift
            out.add(new Field(seen.target(), seen.selector(), runtime, letters(values), List.copyOf(seen.byStep().keySet())));
        }
        return out;
    }

    /**
     * The fields of a request, by name, that surely carry a value the client made up for this one request. A “requestId” in a body may
     * as well be the id of a thing, so there only a nonce and an idempotency key count. Ids for tracing are left out: no server refuses a second one.
     */
    public static Map<String, String> sent(StoredRequestTemplate request) {
        Map<String, String> found = new LinkedHashMap<>();
        read(request, (at, value) -> { if (!value.isBlank() && (at.target() == InjectRule.Target.REQUEST_HEADER ? NAMED : NEVER_A_THING).matcher(at.selector()).matches() && !TRACE.matcher(at.selector()).matches()) found.put(at.selector(), value); });
        return found;
    }
    /** Whether a header names an id that most servers only log and some take as an idempotency key. */
    public static boolean maybeLogged(String header) { return header.matches("(?i)(x-)?request[-_]?id"); }
    private static final Pattern NEVER_A_THING = Pattern.compile("(?i).*(idempoten|nonce).*"), TRACE = Pattern.compile("(?i).*(correlation|trace).*");

    /** The flow with a rule on every step that makes the field new for each request. */
    public static FlowDefinition apply(FlowDefinition flow, List<Field> fields) {
        List<FlowStep> steps = flow.steps().stream().map(step -> {
            List<InjectRule> rules = new ArrayList<>(step.injectRules());
            for (Field field : fields) if (field.stepIds().contains(step.id()) && rules.stream().noneMatch(rule -> rule.enabled() && key(rule.target(), rule.targetSelector()).equals(field.key())))
                rules.add(new InjectRule(UUID.randomUUID().toString(), "New " + field.selector() + " each time", true, field.target(), field.selector(),
                        InjectRule.ValueSourceType.VARIABLE, field.value(), "", InjectRule.WriteStrategy.OVERWRITE, field.letters().isEmpty() ? List.of() : List.of(field.letters())));
            return rules.size() == step.injectRules().size() ? step : step.withInjectRules(rules);
        }).toList();
        return new FlowDefinition(flow.id(), flow.name(), flow.description(), flow.enabled(), steps, flow.rules(), flow.aggregation(), flow.triggerConfig());
    }

    private static String key(InjectRule.Target target, String selector) { return target + " " + String.valueOf(selector).toLowerCase(Locale.ROOT); }

    private static String form(List<String> values) {
        if (values.stream().allMatch(value -> UUID_FORM.matcher(value).matches())) return "runtime.uuid";
        int length = values.getFirst().length();
        if (values.stream().anyMatch(value -> value.length() != length)) return null;
        if (values.stream().allMatch(value -> value.matches("1[5-9]\\d{8}"))) return "runtime.epoch";
        if (values.stream().allMatch(value -> value.matches("1[5-9]\\d{11}"))) return "runtime.timestamp";
        // The same start means a date, a prefix or a ULID: a random value would have another form.
        if (values.size() > 1 && values.stream().allMatch(value -> value.regionMatches(0, values.getFirst(), 0, 3))) return null;
        if (values.stream().allMatch(value -> HEX.matcher(value).matches())) return "runtime.randomHex." + length;
        if (values.stream().allMatch(value -> value.matches("\\d{10,32}"))) return "runtime.randomDigits." + length;
        return values.stream().allMatch(value -> ALNUM.matcher(value).matches()) ? "runtime.randomAlnum." + length : null;
    }

    private static String letters(List<String> values) {
        String all = String.join("", values);
        if (all.chars().noneMatch(Character::isLetter)) return "";
        if (all.equals(all.toUpperCase(Locale.ROOT))) return "uppercase";
        return all.equals(all.toLowerCase(Locale.ROOT)) && values.stream().noneMatch(value -> UUID_FORM.matcher(value).matches() || HEX.matcher(value).matches()) ? "lowercase" : "";
    }

    /** A header or field of these requests that looks like a signature, which a new value may break; blank when there is none. */
    public static String signature(FlowDefinition flow, List<Field> fields) {
        String[] found = {""};
        for (FlowStep step : flow.steps()) if (fields.stream().anyMatch(field -> field.stepIds().contains(step.id())))
            read(step.requestTemplate(), (at, value) -> { if (found[0].isEmpty() && SIGNATURE.matcher(at.selector()).matches()) found[0] = at.selector(); });
        return found[0];
    }

    /** Whether the answer of every request before the last one with this field is known. */
    private static boolean savedBefore(FlowDefinition flow, Map<String, String> byStep) {
        int last = 0;
        for (int i = 0; i < flow.steps().size(); i++) if (byStep.containsKey(flow.steps().get(i).id())) last = i;
        return flow.steps().subList(0, last).stream().allMatch(step -> step.lastResponseRaw() != null && !step.lastResponseRaw().isBlank());
    }

    private static boolean givenBefore(FlowDefinition flow, Map<String, String> byStep, Map<String, String> answers) {
        List<String> open = new ArrayList<>(byStep.values()); // a value is looked for only in what came before its request
        for (int i = flow.steps().size() - 1, left = open.size(); i >= 0; i--) {
            FlowStep step = flow.steps().get(i);
            List<String> later = open.subList(left, open.size());
            if (!later.isEmpty()) {
                String text = answers.computeIfAbsent(step.id(), ignored -> answer(step));
                if (later.stream().anyMatch(text::contains)) return true;
            }
            if (byStep.containsKey(step.id())) left--;
        }
        return false;
    }

    private static String answer(FlowStep step) { return RawHttpMessages.responseFromBase64(step.lastResponseRaw()).map(response -> response.headers() + "\n" + response.body()).orElse(""); }

    private record At(InjectRule.Target target, String selector) { }

    private static void read(StoredRequestTemplate request, BiConsumer<At, String> field) {
        for (String line : request.headerLines()) {
            String[] parts = line.split(":", 2);
            if (parts.length == 2 && !parts[0].equalsIgnoreCase("Cookie") && !parts[0].equalsIgnoreCase("Authorization")) field.accept(new At(InjectRule.Target.REQUEST_HEADER, parts[0].strip()), parts[1].strip());
        }
        int query = request.pathAndQuery().indexOf('?');
        if (query >= 0) pairs(request.pathAndQuery().substring(query + 1), InjectRule.Target.REQUEST_QUERY_PARAMETER, field);
        String body = request.body().strip();
        if (body.startsWith("{")) {
            try { json(JSON.readTree(body), "", field); } catch (com.fasterxml.jackson.core.JsonProcessingException notJson) { /* a template or another format: nothing to read */ }
        } else if (request.headerLines().stream().anyMatch(line -> line.toLowerCase(Locale.ROOT).matches("content-type:.*x-www-form-urlencoded.*"))) pairs(body, InjectRule.Target.REQUEST_FORM_FIELD, field);
    }

    private static void pairs(String text, InjectRule.Target target, BiConsumer<At, String> field) {
        for (String pair : text.split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts.length == 2) try { field.accept(new At(target, URLDecoder.decode(parts[0], StandardCharsets.UTF_8)), URLDecoder.decode(parts[1], StandardCharsets.UTF_8)); } catch (IllegalArgumentException odd) { /* not encoded as a form: left as captured */ }
        }
    }

    private static void json(JsonNode object, String path, BiConsumer<At, String> field) {
        object.fields().forEachRemaining(entry -> {
            if (!entry.getKey().matches("[A-Za-z_][A-Za-z0-9_-]*")) return;
            if (entry.getValue().isTextual()) field.accept(new At(InjectRule.Target.REQUEST_JSON_PATH, path + entry.getKey()), entry.getValue().asText());
            else if (entry.getValue().isObject()) json(entry.getValue(), path + entry.getKey() + ".", field);
        });
    }
}
