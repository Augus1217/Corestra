package dev.nquangit.corestra.scenario;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.json.JsonPathSelector;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What the later requests of a flow send when the step that gives them a value is left out: the field with nothing in it, or no
 * such field. Without it those requests could not be sent, and a server that never looks at the value would not be noticed.
 */
final class LostValue {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .setNodeFactory(JsonNodeFactory.withExactBigDecimals(true));
    /** Stands for the value while a request is taken apart; no captured text holds it. */
    private static final String GONE = "\uE000gone\uE000";

    private LostValue() { }

    /** Variables only the step at {@code at} gives to a later step: no default, no other step before the one that needs them. */
    static Set<String> of(FlowDefinition flow, List<FlowStep> steps, int at) {
        Set<String> lost = new LinkedHashSet<>(), open = new LinkedHashSet<>(given(steps.get(at)));
        open.removeAll(flow.rules().defaultVariables().keySet());
        steps.subList(0, at).forEach(step -> open.removeAll(given(step)));
        for (FlowStep step : steps.subList(at + 1, steps.size())) {
            open.stream().filter(name -> ScenarioPlanner.usesAny(step, Set.of(name))).forEach(lost::add);
            open.removeAll(given(step));
        }
        return lost;
    }

    /** Whether leaving the field out makes another request than sending it empty; a part of the path, say, can only be empty. */
    static boolean canLeaveOut(List<FlowStep> steps, int at, Set<String> names) { return !shape(send(steps, at, names, false)).equals(shape(send(steps, at, names, true))); }

    /** Whether some request still has the value with nothing in it when it is left out elsewhere. */
    static boolean partly(List<FlowStep> steps, int at, Set<String> names) { boolean[] empty = {false}; send(steps, at, names, false, empty); return empty[0]; }

    /** @param field true = the field is sent with nothing in it, false = it is not sent where it can be taken out */
    static List<FlowStep> send(List<FlowStep> steps, int at, Set<String> names, boolean field) { return send(steps, at, names, field, new boolean[1]); }

    private static List<FlowStep> send(List<FlowStep> steps, int at, Set<String> names, boolean field, boolean[] empty) {
        List<FlowStep> out = new ArrayList<>(steps); Set<String> open = new LinkedHashSet<>(names);
        for (int i = at + 1; i < out.size(); i++) { out.set(i, without(out.get(i), open, field, empty)); open.removeAll(given(out.get(i))); }
        return out;
    }

    private static Set<String> given(FlowStep step) { return step.extractRules().stream().filter(ExtractRule::enabled).map(ExtractRule::targetVariableName).collect(Collectors.toCollection(LinkedHashSet::new)); }

    private static String shape(List<FlowStep> steps) {
        return steps.stream().map(step -> { var t = step.requestTemplate(); return t.pathAndQuery() + t.headerLines() + t.body() + step.injectRules().stream().map(InjectRule::id).toList(); }).collect(Collectors.joining("\n"));
    }

    private static FlowStep without(FlowStep step, Set<String> names, boolean field, boolean[] empty) {
        if (names.isEmpty() || !ScenarioPlanner.usesAny(step, names)) return step;
        StoredRequestTemplate request = step.requestTemplate(); List<InjectRule> rules = new ArrayList<>();
        for (InjectRule rule : step.injectRules()) {
            if (!rule.enabled() || rule.referencedVariableKeys().stream().noneMatch(names::contains)) { rules.add(rule); continue; }
            StoredRequestTemplate taken = field ? null : takeOut(request, rule);
            if (taken != null) { request = taken; continue; }
            empty[0] = true;
            boolean template = rule.valueSourceType() == InjectRule.ValueSourceType.TEMPLATE;
            rules.add(new InjectRule(rule.id(), rule.name(), true, rule.target(), rule.targetSelector(), template ? rule.valueSourceType() : InjectRule.ValueSourceType.STATIC, "",
                    template ? replace(rule.staticValue(), names, "") : "", rule.writeStrategy(), template ? rule.transformChain() : List.of()));
        }
        // shortcut: a JSON body with other unquoted {{variables}} is not taken apart, so there the field can only be empty.
        String path = replace(request.pathAndQuery(), names, GONE), body = replace(request.body(), names, GONE);
        List<String> headers = request.headerLines().stream().map(line -> replace(line, names, GONE)).toList();
        if (!field) {
            BiPredicate<String, String> gone = (name, value) -> value.contains(GONE);
            path = query(path, gone);
            body = body(headers, body, gone, null);
            headers = headers(headers, gone);
            empty[0] |= path.contains(GONE) || body.contains(GONE);
        }
        return step.withInjectRules(rules).withRequestTemplate(request.with(request.method(), request.scheme(), request.host(), request.port(), path.replace(GONE, ""),
                headers.stream().map(line -> line.replace(GONE, "")).toList(), body.replaceAll("(?<=[:\\[,]\\s{0,20})" + GONE + "(?=\\s*[,}\\]])", "\"\"").replace(GONE, "")));
    }

    /** The request without the field a rule writes; null when that rule writes no field of its own. */
    private static StoredRequestTemplate takeOut(StoredRequestTemplate request, InjectRule rule) {
        String wanted = rule.targetSelector(), path = request.pathAndQuery(), body = request.body(); List<String> headers = request.headerLines();
        BiPredicate<String, String> same = (name, value) -> name.equals(wanted);
        switch (rule.target()) {
            case REQUEST_HEADER -> headers = headers.stream().filter(line -> !line.split(":", 2)[0].strip().equalsIgnoreCase(wanted)).toList();
            case REQUEST_COOKIE -> headers = cookies(headers, same);
            case REQUEST_QUERY_PARAMETER -> path = query(path, same);
            case REQUEST_FORM_FIELD -> body = pairs(body, "&", same);
            case REQUEST_JSON_PATH -> { String next = body(headers, body, null, wanted); if (next.equals(body)) return absent(body, wanted) ? request : null; body = next; }
            default -> { return null; }
        }
        return request.with(request.method(), request.scheme(), request.host(), request.port(), path, headers, body);
    }

    private static List<String> headers(List<String> lines, BiPredicate<String, String> gone) {
        return cookies(lines, gone).stream().filter(line -> { String[] parts = line.split(":", 2); return parts.length < 2 || !gone.test(parts[0], parts[1]); }).toList();
    }

    private static List<String> cookies(List<String> lines, BiPredicate<String, String> gone) {
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            if (!line.regionMatches(true, 0, "Cookie:", 0, 7)) { out.add(line); continue; }
            String kept = Arrays.stream(line.substring(7).split(";")).map(String::strip).filter(pair -> !gone.test(pair.split("=", 2)[0], pair)).collect(Collectors.joining("; "));
            if (!kept.isEmpty()) out.add(line.substring(0, 7) + " " + kept);
        }
        return out;
    }

    private static String query(String path, BiPredicate<String, String> gone) {
        int at = path.indexOf('?'); if (at < 0) return path;
        String kept = pairs(path.substring(at + 1), "&", gone);
        return kept.isEmpty() ? path.substring(0, at) : path.substring(0, at + 1) + kept;
    }

    private static String pairs(String text, String between, BiPredicate<String, String> gone) {
        return Arrays.stream(text.split(between, -1)).filter(pair -> !gone.test(decode(pair.split("=", 2)[0]), pair)).collect(Collectors.joining(between));
    }

    private static String decode(String text) { try { return URLDecoder.decode(text, StandardCharsets.UTF_8); } catch (IllegalArgumentException raw) { return text; } }

    /** A form or JSON body without the fields {@code gone} names or without those at {@code selector}; anything else as it is. */
    private static String body(List<String> headers, String body, BiPredicate<String, String> gone, String selector) {
        String type = headers.stream().filter(line -> line.regionMatches(true, 0, "Content-Type:", 0, 13)).findFirst().orElse("").toLowerCase(java.util.Locale.ROOT);
        if (type.contains("x-www-form-urlencoded")) return gone == null ? body : pairs(body, "&", gone);
        if (!body.stripLeading().startsWith("{") && !body.stripLeading().startsWith("[")) return body;
        try {
            JsonNode root = JSON.readTree(body.replaceAll("(?<=[:\\[,]\\s{0,20})" + GONE, "\"" + GONE + "\""));
            boolean changed = false;
            if (selector == null) changed = prune(root);
            else for (JsonPathSelector.Location at : JsonPathSelector.locations(root, selector)) if (at.parent() instanceof ObjectNode parent && at.field() != null) changed |= parent.remove(at.field()) != null;
            return changed ? JSON.writeValueAsString(root) : body;
        } catch (com.fasterxml.jackson.core.JsonProcessingException notJson) { return body; }
    }

    /** Whether only the rule would have made this field: without the rule it is not sent. */
    private static boolean absent(String body, String selector) {
        try { return JsonPathSelector.locations(JSON.readTree(body), selector).isEmpty(); }
        catch (com.fasterxml.jackson.core.JsonProcessingException | RuntimeException unknown) { return false; }
    }

    private static boolean prune(JsonNode node) {
        boolean changed = false;
        if (node instanceof ObjectNode object) for (Iterator<Map.Entry<String, JsonNode>> fields = object.fields(); fields.hasNext(); ) {
            JsonNode value = fields.next().getValue();
            if (value instanceof TextNode text && text.textValue().contains(GONE)) { fields.remove(); changed = true; } else changed |= prune(value);
        } else for (JsonNode child : node) changed |= prune(child);
        return changed;
    }

    private static String replace(String text, Set<String> names, String with) {
        if (text == null || !text.contains("{{")) return text;
        String any = names.stream().map(Pattern::quote).collect(Collectors.joining("|"));
        return Pattern.compile("(?<!\\\\)\\{\\{\\s*(?:" + any + ")\\s*(?:\\|[^{}]*)?}}").matcher(text).replaceAll(Matcher.quoteReplacement(with));
    }
}
