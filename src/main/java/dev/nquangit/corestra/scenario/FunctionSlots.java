package dev.nquangit.corestra.scenario;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.FlowStepEffective;
import dev.nquangit.corestra.flow.execution.FlowInputValidator;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.extract.ResponseExtractionSuggestionService;
import dev.nquangit.corestra.intel.RawHttpMessages;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Lists the places of a flow a function parameter can fill or a result can be read from, and applies them. */
public final class FunctionSlots {
    private static final int MAX = 300;
    private static final ObjectMapper JSON = new ObjectMapper();
    private FunctionSlots() { }

    /** @param label e.g. "Step 2 Pay · JSON amount" or "Variable amount"; preview = current value */
    public record Choice(ProjectFunction.Slot slot, String label, String preview, String name) { }

    /** Variables the flow reads that none of its steps or defaults gives; {@code manual} = also those written in its requests. */
    public static List<String> needs(FlowDefinition source, boolean manual) {
        Set<String> missing = new LinkedHashSet<>(FlowInputValidator.missingExternalVariables(source, java.util.Map.of(), ""));
        if (manual) {
            FlowDefinition flow = FlowStepEffective.materialize(source);
            Set<String> given = new java.util.HashSet<>(FlowStepEffective.withDefaults(flow, java.util.Map.of()).keySet());
            for (FlowStep step : flow.steps()) if (step.enabled()) {
                dev.nquangit.corestra.flow.ManualRequestTemplate.variableKeys(step.requestTemplate()).stream().filter(key -> !given.contains(key)).forEach(missing::add);
                step.extractRules().stream().filter(ExtractRule::enabled).map(ExtractRule::targetVariableName).forEach(given::add);
            }
        }
        return List.copyOf(missing);
    }

    /** Flow variables the flow reads, then query, form, JSON, path-independent header fields of each request. */
    public static List<Choice> params(FlowDefinition source, boolean manual) {
        FlowDefinition flow = FlowStepEffective.materialize(source);
        List<Choice> out = new ArrayList<>(); Set<String> seen = new LinkedHashSet<>();
        for (String variable : needs(flow, manual))
            add(out, seen, new Choice(ProjectFunction.Slot.variable(variable), "Variable " + variable,
                    flow.rules().defaultVariables().getOrDefault(variable, ""), variable));
        flow.rules().defaultVariables().forEach((variable, value) -> add(out, seen,
                new Choice(ProjectFunction.Slot.variable(variable), "Variable " + variable, preview(value), variable)));
        List<FlowStep> steps = flow.steps();
        for (int i = 0; i < steps.size() && out.size() < MAX; i++) {
            FlowStep step = steps.get(i); String prefix = "Step " + (i + 1) + " " + step.name() + " · ";
            String path = step.requestTemplate().pathAndQuery(); int query = path.indexOf('?');
            if (query >= 0) for (Pair pair : pairs(path.substring(query + 1)))
                add(out, seen, choice(step, InjectRule.Target.REQUEST_QUERY_PARAMETER, pair.name, prefix + "query " + pair.name, pair.value));
            String contentType = RawHttpMessages.header(step.requestTemplate().headerLines(), "Content-Type").orElse("").toLowerCase(Locale.ROOT);
            if (contentType.contains("application/x-www-form-urlencoded")) for (Pair pair : pairs(step.requestTemplate().body()))
                add(out, seen, choice(step, InjectRule.Target.REQUEST_FORM_FIELD, pair.name, prefix + "form " + pair.name, pair.value));
            String body = step.requestTemplate().body();
            if (contentType.contains("json") || body.stripLeading().startsWith("{") || body.stripLeading().startsWith("[")) {
                try { jsonLeaves(JSON.readTree(body), "", (selector, value) -> add(out, seen,
                        choice(step, InjectRule.Target.REQUEST_JSON_PATH, selector, prefix + "JSON " + selector, value))); }
                catch (Exception ignored) { }
            }
            for (String header : step.requestTemplate().headerLines()) {
                int colon = header.indexOf(':'); if (colon <= 0) continue;
                String name = header.substring(0, colon).strip();
                if (name.equalsIgnoreCase("Host") || name.equalsIgnoreCase("Content-Length")) continue;
                add(out, seen, choice(step, InjectRule.Target.REQUEST_HEADER, name, prefix + "header " + name, header.substring(colon + 1).strip()));
            }
        }
        return List.copyOf(out.size() > MAX ? out.subList(0, MAX) : out);
    }
    /** Variables the flow extracts, then JSON leaves, status code and useful headers of each saved response. */
    public static List<Choice> returns(FlowDefinition flow) {
        flow = FlowStepEffective.materialize(flow);
        List<Choice> out = new ArrayList<>(); Set<String> seen = new LinkedHashSet<>();
        for (FlowStep step : flow.steps()) for (ExtractRule rule : step.extractRules()) if (rule.enabled())
            add(out, seen, new Choice(ProjectFunction.Slot.variable(rule.targetVariableName()),
                    "Variable " + rule.targetVariableName(), "", rule.targetVariableName()));
        var suggestions = new ResponseExtractionSuggestionService();
        List<FlowStep> steps = flow.steps();
        for (int i = 0; i < steps.size() && out.size() < MAX; i++) {
            FlowStep step = steps.get(i); var snapshot = RawHttpMessages.responseFromBase64(step.lastResponseRaw()).orElse(null);
            if (snapshot == null) continue;
            String prefix = "Step " + (i + 1) + " " + step.name() + " · ";
            var candidates = suggestions.analyze(snapshot, List.of()).candidates().stream()
                    .filter(c -> !c.selector().equals("pointer:")) // the whole body, listed as "body"
                    .sorted(java.util.Comparator.comparingInt(c -> c.type() == ExtractRule.ExtractorType.JSON_PATH ? 0 : 1)).toList();
            for (var candidate : candidates) add(out, seen, new Choice(
                    new ProjectFunction.Slot(step.id(), candidate.type().name(), candidate.selector()),
                    prefix + label(candidate.type()) + (candidate.selector().isBlank() ? "" : " " + candidate.selector().replaceFirst("^pointer:/", "")),
                    ScenarioRunner.display(preview(candidate.preview())), candidate.variable()));
        }
        return List.copyOf(out.size() > MAX ? out.subList(0, MAX) : out);
    }
    /** Best choice for a parameter/result name (same name first, then same last segment), or null. */
    public static Choice best(List<Choice> choices, String name) {
        if (name == null) return null;
        String wanted = normalized(name);
        for (Choice choice : choices) if (normalized(choice.name()).equals(wanted)) return choice;
        for (Choice choice : choices) {
            if (last(choice.slot().selector()).equals(wanted)) return choice;
        }
        return null;
    }
    private static String last(String selector) {
        String[] parts = selector.replaceAll("^pointer:/", "").split("[./\\[\\]]+");
        return parts.length == 0 ? "" : normalized(parts[parts.length - 1]);
    }

    /** Later steps that send a value of the same name as it was captured: the server may go by theirs, and {@code slot} does not reach it. */
    static List<String> elsewhere(FlowDefinition flow, boolean manual, ProjectFunction.Slot slot) {
        if (slot == null || slot.isVariable()) return List.of();
        FlowDefinition effective = FlowStepEffective.materialize(flow);
        List<String> order = effective.steps().stream().map(FlowStep::id).toList();
        Set<String> names = new LinkedHashSet<>();
        for (Choice choice : params(flow, manual)) {
            if (choice.slot().isVariable() || order.indexOf(choice.slot().stepId()) <= order.indexOf(slot.stepId()) || !last(choice.slot().selector()).equals(last(slot.selector())) || choice.preview().contains("{{")) continue;
            effective.steps().stream().filter(step -> step.id().equals(choice.slot().stepId()) && step.enabled() && step.injectRules().stream().noneMatch(rule -> rule.enabled()
                    && rule.target().name().equals(choice.slot().kind()) && last(rule.targetSelector()).equals(last(slot.selector())))).forEach(step -> names.add(step.name()));
        }
        return List.copyOf(names);
    }

    private static Choice choice(FlowStep step, InjectRule.Target target, String selector, String label, String preview) {
        return new Choice(new ProjectFunction.Slot(step.id(), target.name(), selector), label, preview(preview), selector);
    }
    private static void add(List<Choice> out, Set<String> seen, Choice choice) {
        String key = choice.slot().stepId() + ":" + choice.slot().kind() + ":" + choice.slot().selector().toLowerCase(Locale.ROOT);
        if (out.size() < MAX && seen.add(key)) out.add(choice);
    }
    private static List<Pair> pairs(String text) {
        List<Pair> pairs = new ArrayList<>();
        for (String part : text.split("&")) { int equals = part.indexOf('='); if (equals <= 0) continue;
            pairs.add(new Pair(decode(part.substring(0, equals)), decode(part.substring(equals + 1)))); }
        return pairs;
    }
    private static String decode(String value) { try { return URLDecoder.decode(value, StandardCharsets.UTF_8); } catch (Exception ignored) { return value; } }
    private interface Leaf { void add(String selector, String value); }
    private static void jsonLeaves(JsonNode node, String path, Leaf leaf) {
        if (node == null) return;
        if (node.isObject()) node.fields().forEachRemaining(field -> jsonLeaves(field.getValue(), path.isEmpty() ? field.getKey() : path + "." + field.getKey(), leaf));
        else if (node.isArray()) for (int i = 0; i < node.size(); i++) jsonLeaves(node.get(i), path.isEmpty() ? String.valueOf(i) : path + "." + i, leaf);
        else if (!path.isEmpty()) leaf.add(path, node.isTextual() ? node.textValue() : node.toString());
    }
    private static String label(ExtractRule.ExtractorType type) { return switch (type) {
        case JSON_PATH -> "JSON"; case STATUS_CODE -> "status"; case BODY_TEXT, BODY_RAW, BODY_BASE64 -> "body";
        case HEADER -> "header"; case COOKIE -> "cookie"; case REGEX -> "regex";
    }; }
    private static String preview(String value) { value = value == null ? "" : value; return value.length() <= 60 ? value : value.substring(0, 59) + "…"; }
    private static String normalized(String value) { return value == null ? "" : value.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT); }
    private record Pair(String name, String value) { }
}
