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
import dev.nquangit.corestra.http.inject.PathPart;
import dev.nquangit.corestra.intel.RawHttpMessages;
import dev.nquangit.corestra.intel.access.ObjectIdentifierDetector;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Lists the places of a flow a function parameter can fill or a result can be read from, and applies them. */
public final class FunctionSlots {
    private static final int MAX = 300;
    private static final ObjectMapper JSON = new ObjectMapper();
    private FunctionSlots() { }
    private static final Map<String, String> NOT_JSON = new java.util.HashMap<>();

    /** @param label e.g. "Step 2 Pay · JSON amount" or "Variable amount"; preview = current value */
    public record Choice(ProjectFunction.Slot slot, String label, String preview, String name) {
        /** A plain word in a path: a place, but not one for just any value. */
        public boolean word() { return slot.kind().equals("REQUEST_PATH_PART") && name.equals("part" + PathPart.number(slot.selector())); }
    }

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

    /**
     * A value a part of a flow reads that a step before it sets.
     *
     * @param step  number and name of the step that is left out
     * @param given the flow's default variable, sent instead; blank = nothing gives it a value
     */
    public record LeftOut(String variable, String step, String given) { }

    /** What {@code function} reads and only a step before its first one sets: by a rule, a target, an If/Then condition or, in a {@code manual} flow, a request. */
    public static List<LeftOut> leftOut(FlowDefinition source, ProjectFunction function, boolean manual) {
        if (function.whole()) return List.of();
        FlowDefinition flow = FlowStepEffective.materialize(source), part = function.of(flow);
        java.util.Map<String, String> before = new java.util.HashMap<>(); List<LeftOut> out = new ArrayList<>(); Set<String> known = new java.util.HashSet<>();
        boolean started = false;
        for (int i = 0; i < flow.steps().size(); i++) {
            FlowStep step = flow.steps().get(i);
            if (!step.enabled()) continue;
            List<String> gives = step.extractRules().stream().filter(ExtractRule::enabled).map(ExtractRule::targetVariableName).toList();
            if (!part.steps().get(i).enabled()) {
                if (started) break;
                for (String name : gives) before.put(name, (i + 1) + " " + step.name());
                continue;
            }
            started = true;
            Set<String> reads = reads(step, manual), conditions = conditions(step);
            conditions.removeAll(gives); // they are looked at after the step's own answer
            reads.addAll(conditions);
            for (String name : reads) if (before.containsKey(name) && known.add(name)) out.add(new LeftOut(name, before.get(name), flow.rules().defaultVariables().getOrDefault(name, "")));
            known.addAll(gives);
        }
        return List.copyOf(out);
    }
    /** Steps of a part with a “Retry flow from start”: it goes back to the first step of the part, not of the flow. */
    public static List<String> startAgain(FlowDefinition source, ProjectFunction function) {
        FlowDefinition part = function.of(FlowStepEffective.materialize(source));
        return function.whole() ? List.of() : part.steps().stream().filter(step -> step.enabled() && step.conditionActionRules().stream().anyMatch(rule -> rule.enabled() && rule.actions().stream()
                .anyMatch(action -> action.enabled() && action.type() == dev.nquangit.corestra.flow.control.StepActionType.RETRY_FLOW_FROM_START))).map(step -> ScenarioPlanner.label(part, step)).toList();
    }
    private static Set<String> reads(FlowStep step, boolean manual) {
        Set<String> keys = new LinkedHashSet<>();
        for (InjectRule rule : step.injectRules()) if (rule.enabled() && step.manualInjectRulesEnabled()) {
            keys.addAll(rule.referencedVariableKeys());
            for (String transform : rule.transformChain()) try { keys.addAll(dev.nquangit.corestra.flow.rule.InjectValueTemplate.variableKeys(transform)); }
            catch (IllegalArgumentException malformed) { } // the rule's own check reports it
        }
        if (step.targetRule() != null && step.targetRule().enabled()) keys.addAll(step.targetRule().variableKeys());
        if (manual) keys.addAll(dev.nquangit.corestra.flow.ManualRequestTemplate.variableKeys(step.requestTemplate()));
        return keys;
    }
    private static Set<String> conditions(FlowStep step) {
        Set<String> keys = new LinkedHashSet<>();
        for (var rule : step.conditionActionRules()) if (rule.enabled()) for (var condition : rule.conditions()) if (condition.enabled()) {
            if (condition.source() == dev.nquangit.corestra.flow.control.StepConditionSource.VARIABLE) keys.add(condition.selector());
            if (condition.expectedValueSource() == dev.nquangit.corestra.flow.control.ConditionValueSource.VARIABLE) keys.add(condition.expectedValue());
        }
        return keys;
    }

    /**
     * Values the requests of a part send as they were captured, although a step that is left out gave them: "token in 3 Pay (header X-Token), from 1 Login".
     * Reads every saved answer before each step, which can take seconds; an interrupt ends it with a {@link java.util.concurrent.CancellationException}.
     */
    public static List<String> captured(FlowDefinition source, ProjectFunction function) {
        if (function.whole()) return List.of();
        FlowDefinition flow = FlowStepEffective.materialize(source), part = function.of(flow);
        var correlation = new dev.nquangit.corestra.intel.flow.ValueCorrelationService(); List<String> out = new ArrayList<>();
        for (int i = 0; i < flow.steps().size(); i++) if (part.steps().get(i).enabled()) for (var found : correlation.suggest(flow, flow.steps().get(i))) {
            int from = ProjectFunction.at(flow, found.producerStepId());
            if (from < 0 || part.steps().get(from).enabled() || found.confidence() == dev.nquangit.corestra.intel.SuggestionConfidence.LOW
                    || found.newExtractRule() != null && found.newExtractRule().sourceSide() == ExtractRule.SourceSide.REQUEST) continue; // typed twice, not given by an answer
            out.add(found.location() + " in " + (i + 1) + " " + flow.steps().get(i).name() + ", from " + (from + 1) + " " + flow.steps().get(from).name());
        }
        return List.copyOf(out);
    }

    /** The places of the part {@code function} runs, first the variables a step that is left out sets. */
    public static List<Choice> params(FlowDefinition source, ProjectFunction function, boolean manual) {
        List<Choice> out = new ArrayList<>(), own = params(function.of(source), manual);
        for (LeftOut value : leftOut(source, function, manual)) if (own.stream().noneMatch(choice -> choice.slot().isVariable() && choice.slot().selector().equals(value.variable())))
            out.add(new Choice(ProjectFunction.Slot.variable(value.variable()), "Variable " + value.variable(), preview(value.given()), value.variable()));
        out.addAll(own);
        return List.copyOf(out);
    }

    /** Flow variables the flow reads, then query, form, JSON, ids in the path and headers of each request; the plain words of the paths come last. */
    public static List<Choice> params(FlowDefinition source, boolean manual) {
        FlowDefinition flow = FlowStepEffective.materialize(source);
        List<Choice> out = new ArrayList<>(); Set<String> seen = new LinkedHashSet<>();
        for (String variable : needs(flow, manual))
            add(out, seen, new Choice(ProjectFunction.Slot.variable(variable), "Variable " + variable,
                    flow.rules().defaultVariables().getOrDefault(variable, ""), variable));
        flow.rules().defaultVariables().forEach((variable, value) -> add(out, seen,
                new Choice(ProjectFunction.Slot.variable(variable), "Variable " + variable, preview(value), variable)));
        List<FlowStep> steps = flow.steps(); List<Choice> words = new ArrayList<>();
        for (int i = 0; i < steps.size() && out.size() < MAX; i++) {
            FlowStep step = steps.get(i); String prefix = "Step " + (i + 1) + " " + step.name() + " · ";
            if (!step.enabled()) continue; // never sent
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
            List<String> parts = PathPart.parts(path);
            for (int part = 1; part < parts.size(); part++) if (!parts.get(part).isBlank()) {
                String selector = PathPart.selector(path, part), value = PathPart.value(path, selector), id = ObjectIdentifierDetector.pathName(parts.get(part - 1), value);
                Choice place = new Choice(new ProjectFunction.Slot(step.id(), InjectRule.Target.REQUEST_PATH_PART.name(), selector), prefix + "Path · part " + part, preview(value), id == null ? "part" + part : id);
                if (id == null) words.add(place); else add(out, seen, place);
            }
            for (String header : step.requestTemplate().headerLines()) {
                int colon = header.indexOf(':'); if (colon <= 0) continue;
                String name = header.substring(0, colon).strip();
                if (name.equalsIgnoreCase("Host") || name.equalsIgnoreCase("Content-Length")) continue;
                add(out, seen, choice(step, InjectRule.Target.REQUEST_HEADER, name, prefix + "header " + name, header.substring(colon + 1).strip()));
            }
        }
        words.forEach(place -> add(out, seen, place));
        return List.copyOf(out.size() > MAX ? out.subList(0, MAX) : out);
    }
    /** Variables the flow extracts, then JSON leaves, status code and useful headers of each saved response. */
    public static List<Choice> returns(FlowDefinition flow) {
        flow = FlowStepEffective.materialize(flow);
        List<Choice> out = new ArrayList<>(); Set<String> seen = new LinkedHashSet<>();
        for (FlowStep step : flow.steps()) if (step.enabled()) for (ExtractRule rule : step.extractRules()) if (rule.enabled())
            add(out, seen, new Choice(ProjectFunction.Slot.variable(rule.targetVariableName()),
                    "Variable " + rule.targetVariableName(), "", rule.targetVariableName()));
        var suggestions = new ResponseExtractionSuggestionService();
        List<FlowStep> steps = flow.steps();
        for (int i = 0; i < steps.size() && out.size() < MAX; i++) {
            FlowStep step = steps.get(i); var snapshot = RawHttpMessages.responseFromBase64(step.lastResponseRaw()).orElse(null);
            if (snapshot == null || !step.enabled()) continue;
            String prefix = "Step " + (i + 1) + " " + step.name() + " · ";
            var candidates = suggestions.analyze(snapshot, List.of()).candidates().stream()
                    .filter(c -> !c.selector().equals("pointer:")) // the whole body, listed as "body"
                    .sorted(java.util.Comparator.comparingInt(c -> c.type() == ExtractRule.ExtractorType.JSON_PATH ? 0 : 1)).toList();
            for (var candidate : candidates) add(out, seen, new Choice(
                    new ProjectFunction.Slot(step.id(), candidate.type().name(), candidate.selector()),
                    prefix + label(candidate.type()) + (candidate.selector().isBlank() ? "" : " " + candidate.selector().replaceFirst("^pointer:/", "")),
                    ScenarioRunner.display(preview(candidate.preview())), candidate.variable()));
            Map<String, Every> lists = new LinkedHashMap<>();
            try { if (snapshot.body().length() <= ResponseExtractionSuggestionService.MAX_JSON_CHARS) every(JSON.readTree(snapshot.body()), "$", "", "", lists); } catch (Exception notJson) { }
            lists.forEach((selector, every) -> add(out, seen, new Choice(new ProjectFunction.Slot(step.id(), ExtractRule.ExtractorType.JSON_PATH.name(), selector),
                    prefix + "JSON every " + (every.field.isEmpty() ? "value" : every.field) + " in " + (every.list.isEmpty() ? "the list" : every.list),
                    preview(every.values.toString()), plural(every.field.isEmpty() ? lastWord(every.list) : every.field))));
        }
        return List.copyOf(out.size() > MAX ? out.subList(0, MAX) : out);
    }
    /** One field of every object of a list, or every value of it; {@code list} = its path as people read it. */
    private record Every(String field, String list, com.fasterxml.jackson.databind.node.ArrayNode values) { }
    /** Whether a slot reads every match: a JSON array text. */
    public static boolean every(ProjectFunction.Slot slot) { return slot.kind().equals(ExtractRule.ExtractorType.JSON_PATH.name()) && slot.selector().startsWith("$") && slot.selector().contains("[*]"); }
    /** @param list the innermost list {@code node} is in, blank outside of one, and {@code field} its path inside an item */
    private static void every(JsonNode node, String path, String list, String field, Map<String, Every> out) {
        if (node.isArray()) for (JsonNode item : node) every(item, path + "[*]", (path + "[*]").replaceFirst("^\\$\\.?", ""), "", out);
        else if (node.isObject()) node.fields().forEachRemaining(entry -> every(entry.getValue(), path + (entry.getKey().matches("[A-Za-z_][A-Za-z0-9_]*") ? "." + entry.getKey() : "['" + entry.getKey().replace("\\", "\\\\").replace("'", "\\'") + "']"),
                list, field.isEmpty() ? entry.getKey() : field + "." + entry.getKey(), out));
        else if (path.contains("[*]") && !node.isNull() && (out.size() < MAX || out.containsKey(path)))
            out.computeIfAbsent(path, any -> new Every(field, list.replaceAll("\\[\\*]|\\['|(?<!\\\\)']", ""), JSON.createArrayNode())).values.add(node);
    }
    private static String lastWord(String path) { return path.isEmpty() ? "values" : path.replaceAll(".*[.\\]]", ""); }
    private static String plural(String name) { String word = lastWord(name); return word.endsWith("s") ? word : word + "s"; }

    /**
     * What a place holds when a call gives no value for it.
     *
     * @param value the captured value to begin with; null = it is no fixed text
     * @param says  such as "as captured, 5"
     */
    public record NotGiven(String value, String says) { }

    /** What goes out for each parameter a call leaves out. One that is missing here has to be given: a variable of the flow without a default. */
    public static Map<String, NotGiven> notGiven(FlowDefinition source, ProjectFunction function) {
        FlowDefinition flow = FlowStepEffective.materialize(source); Map<String, NotGiven> out = new LinkedHashMap<>();
        function.params().forEach((param, slot) -> {
            String given = flow.rules().defaultVariables().getOrDefault(slot.selector(), "");
            if (slot.isVariable()) { if (!given.isBlank()) out.put(param, new NotGiven(given, "the flow’s default, " + given)); return; }
            int at = ProjectFunction.at(flow, slot.stepId());
            String value = at < 0 ? null : value(flow.steps().get(at), slot);
            boolean rule = at >= 0 && flow.steps().get(at).injectRules().stream().anyMatch(each -> each.enabled() && each.target().name().equals(slot.kind()) && each.targetSelector().equalsIgnoreCase(slot.selector()));
            out.put(param, rule ? new NotGiven(null, "set by a rule of the flow") : value == null ? new NotGiven(null, "as captured")
                    : value.contains("{{") ? new NotGiven(null, "as the flow has it, " + value) : new NotGiven(value, "as captured, " + (value.isEmpty() ? "empty" : value)));
        });
        return out;
    }

    /** "amount: as captured, 5; note: as captured, empty": the parameters that are not among {@code given}, or blank. */
    public static String leftToCapture(Map<String, NotGiven> places, Set<String> given, String between) {
        return places.entrySet().stream().filter(each -> !given.contains(each.getKey())).map(each -> each.getKey() + ": " + each.getValue().says()).collect(java.util.stream.Collectors.joining(between));
    }

    /** "user as captured, alice and page as captured, 1": what a call sends that nobody gave it, or blank. Left out is what a rule of the flow writes and what no step sends. */
    static String sentAsCaptured(FlowDefinition source, ProjectFunction function, Set<String> given) {
        if (given.containsAll(function.params().keySet())) return "";
        return notGiven(source, function).entrySet().stream().filter(each -> !given.contains(each.getKey()) && each.getValue().value() != null)
                .filter(each -> { ProjectFunction.Slot slot = function.params().get(each.getKey()); return slot.isVariable() || source.steps().stream().anyMatch(step -> step.enabled() && step.id().equals(slot.stepId())); })
                .map(each -> { String says = each.getValue().says(); return each.getKey() + " " + (says.length() <= 80 ? says : says.substring(0, 80) + "…"); }).collect(java.util.stream.Collectors.joining(" and "));
    }

    /** The value a place holds in the captured request, or null when it has no such place. */
    static String value(FlowStep step, ProjectFunction.Slot slot) {
        var request = step.requestTemplate(); String path = request.pathAndQuery(), name = slot.selector();
        return switch (slot.kind()) {
            case "REQUEST_QUERY_PARAMETER" -> path.indexOf('?') < 0 ? null : pair(path.substring(path.indexOf('?') + 1), name);
            case "REQUEST_FORM_FIELD" -> pair(request.body(), name);
            case "REQUEST_JSON_PATH" -> json(request.body(), name);
            case "REQUEST_HEADER" -> RawHttpMessages.header(request.headerLines(), name).orElse(null);
            case "REQUEST_COOKIE" -> request.headerLines().stream().filter(line -> line.regionMatches(true, 0, "Cookie:", 0, 7)).flatMap(line -> java.util.Arrays.stream(line.substring(7).split(";")))
                    .map(pair -> pair.strip().split("=", 2)).filter(pair -> pair[0].equals(name)).map(pair -> pair.length < 2 ? "" : pair[1]).findFirst().orElse(null);
            case "REQUEST_PATH_PART" -> PathPart.value(path, name);
            default -> "";
        };
    }
    private static String pair(String pairs, String name) {
        for (String pair : pairs.split("&")) { String[] parts = pair.split("=", 2); if (decode(parts[0]).equals(name)) return parts.length < 2 ? "" : decode(parts[1]); }
        return null;
    }
    private static String json(String body, String selector) {
        // {"id": {{id|number}}} in Manual Testing is no JSON: with quotes it is, unless the text has some of its own
        for (String text : List.of(body, body.replaceAll("([:\\[,]\\s*)(\\{\\{[^{}]*}})", "$1\"$2\""), body.replaceAll("\\{\\{[^{}]*}}", "0"))) {
            JsonNode root;
            try { root = JSON.readTree(text); } catch (Exception notJson) { continue; }
            String[] found = {null}; jsonLeaves(root, "", (path, value) -> { if (path.equals(selector)) found[0] = value; });
            if (found[0] != null) return found[0];
            return dev.nquangit.corestra.http.json.JsonPathSelector.select(root, selector).stream().findFirst().map(node -> node.isTextual() ? node.textValue() : node.toString()).orElse(null);
        }
        return null;
    }

    /**
     * "JSON amount in 2 Pay, but that request has no such field": the captured request no longer holds the place a value goes to, so the
     * value would go into a new field that the server most likely ignores. Blank = it is there, or a rule of the step adds it on purpose.
     */
    static String gone(FlowDefinition source, ProjectFunction.Slot slot) {
        FlowDefinition flow = FlowStepEffective.materialize(source); int at = ProjectFunction.at(flow, slot.stepId());
        if (slot.isVariable() || at < 0) return "";
        FlowStep step = flow.steps().get(at); String name = slot.selector(), in = " in " + (at + 1) + " " + step.name();
        for (InjectRule rule : step.injectRules()) if (rule.enabled() && (rule.target().name().equals(slot.kind()) && rule.targetSelector().equalsIgnoreCase(name)
                || rule.target() == InjectRule.Target.REQUEST_RAW_BODY_REPLACE || rule.target() == InjectRule.Target.REQUEST_FULL_REGEX_REPLACEMENT)) return "";
        if (!step.enabled() || value(step, slot) != null) return "";
        return switch (slot.kind()) {
            case "REQUEST_PATH_PART" -> "part " + PathPart.number(name) + " of the path" + in + ", but that request does not have the path " + name;
            case "REQUEST_HEADER" -> "header " + name + in + ", but that request has no such header";
            case "REQUEST_COOKIE" -> "cookie " + name + in + ", but that request has no such cookie";
            default -> (slot.kind().equals("REQUEST_JSON_PATH") ? "JSON " : slot.kind().equals("REQUEST_FORM_FIELD") ? "form " : "query ") + name + in + ", but that request has no such field";
        };
    }

    /** What the captured request holds at {@code slot}, whole; empty when there is no such place. */
    public static String capturedText(FlowDefinition flow, ProjectFunction.Slot slot) {
        return flow.steps().stream().filter(step -> step.id().equals(slot.stepId())).map(step -> value(step, slot)).filter(java.util.Objects::nonNull).findFirst().orElse("");
    }

    /** The same for many places of one flow: a JSON body is read once. */
    public static java.util.function.Function<ProjectFunction.Slot, String> capturedTexts(FlowDefinition flow) {
        Map<String, Map<String, String>> bodies = new java.util.HashMap<>();
        return slot -> {
            String found = !slot.kind().equals("REQUEST_JSON_PATH") ? null : bodies.computeIfAbsent(slot.stepId(), id -> {
                Map<String, String> leaves = new java.util.HashMap<>();
                for (FlowStep step : flow.steps()) if (step.id().equals(id)) try { jsonLeaves(JSON.readTree(step.requestTemplate().body()), "", leaves::put); } catch (Exception notJson) { return NOT_JSON; }
                return leaves;
            }).get(slot.selector());
            return found != null ? found : slot.kind().equals("REQUEST_JSON_PATH") && bodies.get(slot.stepId()) == NOT_JSON ? "" : capturedText(flow, slot); // not parsed again for every place
        };
    }

    /** Best choice for a parameter/result name (same name first, then same last segment), or null. */
    public static Choice best(List<Choice> choices, String name) {
        if (name == null) return null;
        String wanted = normalized(name);
        for (Choice choice : choices) if (normalized(choice.name()).equals(wanted)) return choice;
        for (Choice choice : choices) {
            if (last(choice.slot()).equals(wanted)) return choice;
        }
        return null;
    }
    private static String last(ProjectFunction.Slot slot) { return slot.kind().equals("REQUEST_PATH_PART") ? "" : last(slot.selector()); } // the words beside it are no name
    private static String last(String selector) {
        String[] parts = selector.replaceAll("^pointer:/", "").split("[./\\[\\]]+");
        return parts.length == 0 ? "" : normalized(parts[parts.length - 1]);
    }

    /** Later steps that send a value of the same name as it was captured: the server may go by theirs, and {@code slot} does not reach it. */
    static List<String> elsewhere(FlowDefinition flow, boolean manual, ProjectFunction.Slot slot) {
        if (slot == null || slot.isVariable() || last(slot).isEmpty()) return List.of();
        FlowDefinition effective = FlowStepEffective.materialize(flow);
        List<String> order = effective.steps().stream().map(FlowStep::id).toList();
        Set<String> names = new LinkedHashSet<>();
        for (Choice choice : params(flow, manual)) {
            if (choice.slot().isVariable() || order.indexOf(choice.slot().stepId()) <= order.indexOf(slot.stepId()) || !last(choice.slot()).equals(last(slot)) || choice.preview().contains("{{")) continue;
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
