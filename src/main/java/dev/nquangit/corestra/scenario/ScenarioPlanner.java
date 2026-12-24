package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.FlowStepEffective;
import dev.nquangit.corestra.flow.rule.ExtractRule;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Checks a scenario with its setup and turns it into cases, one at a time (nothing is generated ahead). */
public final class ScenarioPlanner {
    static final int MAX_CASES = 5_000;
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_-]*");
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9._-]*");
    private static final Pattern TEMPLATE = Pattern.compile("\\{\\{\\s*([^{}]+?)\\s*}}");
    private static final Pattern ROUNDING = Pattern.compile("(?i)rounding\\(([^,]+),([^,]+),([^)]*)\\)");
    private final Function<String, Optional<ProjectFunction>> functions;
    private final Function<String, Optional<FlowDefinition>> flows;

    public ScenarioPlanner(Function<String, Optional<ProjectFunction>> functions, Function<String, Optional<FlowDefinition>> flows) {
        this.functions = functions; this.flows = flows;
    }

    /** Problems of the scenario file itself, without any project; empty = valid. */
    public static List<String> problems(Scenario scenario) {
        List<String> out = new ArrayList<>();
        if (scenario == null) return List.of("Choose a scenario");
        if (!Scenario.KIND.equals(scenario.corestra())) out.add("This is not a Corestra scenario");
        if (scenario.version() != Scenario.VERSION) out.add("Scenario version must be 1");
        if (!ID.matcher(scenario.id()).matches()) out.add("Scenario id has invalid characters");
        names(scenario.functions().stream().map(Scenario.Fn::name).toList(), "function", out);
        names(scenario.inputs().stream().map(Scenario.Input::name).toList(), "input", out);
        names(flatten(scenario.run()).stream().filter(block -> block.kind() == Scenario.Block.Kind.VARY)
                .map(Scenario.Block::vary).toList(), "Try values", out);
        Set<String> supplied = new LinkedHashSet<>();
        scenario.inputs().forEach(input -> supplied.add(input.name()));
        Set<String> declaredResults = new LinkedHashSet<>();
        for (Scenario.Fn fn : scenario.functions()) {
            names(fn.params(), fn.name() + " parameter", out);
            names(fn.returns(), fn.name() + " result", out);
            fn.returns().forEach(result -> declaredResults.add(fn.name() + "." + result));
        }
        supplied.addAll(declaredResults);
        int[] mutations = {0};
        validateBlocks(scenario, scenario.run(), 1, new LinkedHashSet<>(supplied), mutations, out);
        if (mutations[0] > 1) out.add("Use at most one Mutate block");
        if (scenario.rules().isEmpty()) out.add("Add a rule, or nothing can be concluded");
        boolean hasMutation = mutations[0] == 1;
        for (Scenario.Rule rule : scenario.rules()) validateRule(scenario, rule, supplied, hasMutation, out);
        return distinct(out);
    }

    /** @param problems why Test cannot start (scenario and setup), empty = ready; cases/requests count the whole plan incl. value reads */
    public record Estimate(List<String> problems, long cases, long requests) { }
    public Estimate estimate(Scenario scenario, ScenarioSetup setup) {
        setup = setup == null ? ScenarioSetup.empty() : setup;
        List<String> out = new ArrayList<>(problems(scenario));
        Map<String, String> inputs = inputValues(scenario, setup);
        long combinations = countVary(scenario.run(), inputs, out);
        long mutationCases = 0;
        long baseRequests = countCalls(scenario.run(), setup, null);
        long mutationRequests = 0;
        boolean hasMutation = false;
        for (Scenario.Block block : flatten(scenario.run())) if (block.kind() == Scenario.Block.Kind.MUTATE) {
            hasMutation = true;
            List<Cell> cells = cells(block.mutate(), setup).stream()
                    .filter(Cell::on).filter(c -> block.changes().contains(c.change())).toList();
            // Without a function there is nothing to change yet: that problem is named below.
            if (cells.isEmpty() && !cells(block.mutate(), setup).isEmpty()) out.add("Turn on at least one mutation");
            for (Cell cell : cells) {
                long copies = mutationMultiplicity(cell, block.mutate(), setup);
                mutationCases += copies;
                mutationRequests += copies * (baseRequests + mutationDelta(cell, block.mutate(), setup));
            }
        }
        long cases = combinations * Math.max(1, mutationCases);
        if (mutationCases > 0) cases++;
        long reads = valueReadRequests(scenario, setup);
        long requests = hasMutation && mutationCases > 0
                ? baseRequests + reads + saturatingMultiply(combinations, mutationRequests + mutationCases * reads)
                : saturatingMultiply(combinations, baseRequests + reads);
        if (cases > MAX_CASES) out.add("Scenario makes more than 5000 cases");

        for (Scenario.Fn fn : scenario.functions()) {
            ScenarioSetup.Passed passed = setup.functions().get(fn.name());
            if (passed == null || passed.functionId() == null || passed.functionId().isBlank()) {
                out.add("Choose a function for " + fn.name()); continue;
            }
            ProjectFunction project = functions.apply(passed.functionId()).orElse(null);
            if (project == null) { out.add("Choose a function for " + fn.name()); continue; }
            FlowDefinition flow = flows.apply(project.flowId()).orElse(null);
            if (flow == null) { out.add(fn.name() + ": flow is missing"); continue; }
            if (!flow.enabled()) out.add(fn.name() + ": flow is disabled");
            if (flow.steps().stream().noneMatch(FlowStep::enabled)) out.add(fn.name() + ": flow has no enabled steps");
            for (String param : fn.params()) if (!project.params().containsKey(passed.name(param)))
                out.add(fn.name() + ": " + param + " is not connected to the flow");
            for (String result : fn.returns()) if (!project.returns().containsKey(passed.name(result)))
                out.add(fn.name() + ": " + result + " is not connected to the flow");
            Set<String> on = flow.steps().stream().filter(FlowStep::enabled).map(FlowStep::id).collect(java.util.stream.Collectors.toSet());
            fn.params().forEach(param -> slotProblem(fn, param, project.params().get(passed.name(param)), on, out));
            fn.returns().forEach(result -> slotProblem(fn, result, project.returns().get(passed.name(result)), on, out));
        }
        boolean other = usesOther(scenario);
        if (other && setup.other().isBlank()) out.add("Choose who the other person is");
        if (!setup.me().isBlank() && setup.me().equals(setup.other())) out.add("Me and the other person must be different");
        return new Estimate(distinct(out), Math.min(cases, Long.MAX_VALUE), Math.min(requests, Long.MAX_VALUE));
    }

    private static void slotProblem(Scenario.Fn fn, String name, ProjectFunction.Slot slot, Set<String> enabledSteps, List<String> out) {
        if (slot != null && !slot.isVariable() && !enabledSteps.contains(slot.stepId()))
            out.add(fn.name() + ": " + name + " is connected to a step that is off or deleted");
    }

    /** One possible mutation of a step of the flow behind {@code function}; {@code on} = not skipped in the setup. */
    public record Cell(Scenario.Change change, String stepId, String stepLabel, boolean on) {
        public String key() { return change + ":" + stepId; }
    }
    /** Every change that makes sense for each step of the bound flow, all kinds; empty while the function is not bound. */
    public List<Cell> cells(String function, ScenarioSetup setup) {
        if (setup == null) return List.of();
        ScenarioSetup.Passed passed = setup.functions().get(function);
        if (passed == null) return List.of();
        ProjectFunction project = functions.apply(passed.functionId()).orElse(null);
        if (project == null) return List.of();
        FlowDefinition found = flows.apply(project.flowId()).orElse(null);
        if (found == null) return List.of();
        FlowDefinition flow = FlowStepEffective.materialize(found);
        List<FlowStep> enabled = flow.steps().stream().filter(FlowStep::enabled).toList();
        List<Cell> result = new ArrayList<>();
        for (int i = 0; i < enabled.size(); i++) {
            FlowStep step = enabled.get(i);
            String label = (i + 1) + " " + step.name();
            if (enabled.size() > 1) add(result, setup, Scenario.Change.SKIP, step, label);
            if (changesState(step)) add(result, setup, Scenario.Change.REPEAT, step, label);
            if (changesState(step) && i + 1 < enabled.size()) add(result, setup, Scenario.Change.AGAIN_LATER, step, label);
            if (i + 1 < enabled.size() && (changesState(step) || changesState(enabled.get(i + 1))))
                add(result, setup, Scenario.Change.SWAP, step, label);
            Set<String> extracted = step.extractRules().stream().filter(ExtractRule::enabled)
                    .map(ExtractRule::targetVariableName).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
            if (!extracted.isEmpty() && enabled.subList(i + 1, enabled.size()).stream().anyMatch(later -> usesAny(later, extracted)))
                add(result, setup, Scenario.Change.BORROW, step, label);
            boolean earlier = enabled.subList(0, i).stream().flatMap(s -> s.extractRules().stream())
                    .filter(ExtractRule::enabled).map(ExtractRule::targetVariableName).anyMatch(v -> usesAny(step, Set.of(v)));
            if (earlier || !new dev.nquangit.corestra.intel.access.ObjectIdentifierDetector().detect(step.requestTemplate()).isEmpty())
                add(result, setup, Scenario.Change.OTHER_PERSON, step, label);
        }
        return List.copyOf(result);
    }

    Optional<ProjectFunction> projectFunction(String id) { return functions.apply(id); }
    Optional<FlowDefinition> flow(String id) { return flows.apply(id); }

    static Map<String, String> inputValues(Scenario scenario, ScenarioSetup setup) {
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        scenario.inputs().forEach(input -> values.put(input.name(), setup.inputs().getOrDefault(input.name(), input.value())));
        return values;
    }

    static List<String> values(String source, Map<String, String> context) {
        String rendered = render(source, context);
        List<String> result = new ArrayList<>();
        for (String raw : splitValues(rendered)) {
            String item = raw.strip();
            if (item.equals("\"\"") || item.equals("''")) { result.add(""); continue; }
            Matcher rounding = ROUNDING.matcher(item);
            if (rounding.matches()) {
                BigDecimal min = decimal(rounding.group(1)), rate = decimal(rounding.group(2)), unit = decimal(rounding.group(3));
                if (min == null || rate == null || unit == null || rate.signum() <= 0 || unit.signum() <= 0)
                    throw new IllegalArgumentException("Rounding values must be positive numbers");
                BigDecimal gap = rate.multiply(unit);
                BigDecimal first = min.divide(gap, 0, RoundingMode.CEILING);
                Set<BigDecimal> edge = new java.util.TreeSet<>();
                for (int n = 0; n < 3; n++) {
                    BigDecimal k = first.add(BigDecimal.valueOf(n));
                    BigDecimal half = k.add(new BigDecimal("0.5")).multiply(gap).setScale(0, RoundingMode.CEILING);
                    BigDecimal just = k.multiply(gap).setScale(0, RoundingMode.FLOOR).add(BigDecimal.ONE);
                    if (half.compareTo(min) >= 0) edge.add(half);
                    if (just.compareTo(min) >= 0) edge.add(just);
                }
                edge.stream().map(ScenarioPlanner::plain).forEach(result::add); continue;
            }
            Matcher range = Pattern.compile("^(.+?)\\.\\.(.+?)(?:\\s+step\\s+(.+))?$", Pattern.CASE_INSENSITIVE).matcher(item);
            if (range.matches()) {
                BigDecimal start = decimal(range.group(1)), end = decimal(range.group(2));
                BigDecimal step = range.group(3) == null ? BigDecimal.ONE : decimal(range.group(3));
                if (start == null || end == null || step == null || step.signum() == 0)
                    throw new IllegalArgumentException("Range needs numeric ends and a non-zero step");
                if (start.compareTo(end) < 0 && step.signum() < 0 || start.compareTo(end) > 0 && step.signum() > 0)
                    throw new IllegalArgumentException("Range step goes the wrong way");
                BigDecimal current = start;
                for (int count = 0; count < 1_000 && (step.signum() > 0 ? current.compareTo(end) <= 0 : current.compareTo(end) >= 0); count++) {
                    result.add(plain(current)); current = current.add(step);
                }
                if (step.signum() > 0 ? current.compareTo(end) <= 0 : current.compareTo(end) >= 0)
                    throw new IllegalArgumentException("A value range may contain at most 1000 values");
                continue;
            }
            if (!item.isEmpty()) result.add(item);
        }
        if (result.isEmpty()) throw new IllegalArgumentException("Try values needs at least one value");
        if (result.size() > 1_000) throw new IllegalArgumentException("Try values may contain at most 1000 values");
        return List.copyOf(result);
    }

    static String render(String text, Map<String, String> context) {
        if (text == null) return "";
        Matcher matcher = TEMPLATE.matcher(text); StringBuilder out = new StringBuilder(); int at = 0;
        while (matcher.find()) {
            out.append(text, at, matcher.start());
            String key = matcher.group(1).strip();
            if (!context.containsKey(key)) throw new IllegalArgumentException("{{" + key + "}} has no value");
            out.append(context.get(key)); at = matcher.end();
        }
        return out.append(text, at, text.length()).toString();
    }

    private static void validateBlocks(Scenario scenario, List<Scenario.Block> blocks, int depth, Set<String> supplied,
                                       int[] mutations, List<String> out) {
        if (depth > 6) { out.add("Blocks may be nested at most 6 levels"); return; }
        for (Scenario.Block block : blocks) {
            if (block == null || block.kind() == null) { out.add("Every block must have exactly one kind"); continue; }
            Scenario.Block.Kind kind = block.kind();
            if (kind == Scenario.Block.Kind.CALL || kind == Scenario.Block.Kind.MUTATE) {
                Scenario.Fn fn = scenario.function(block.function());
                if (fn == null) out.add("Unknown function " + block.function());
                else {
                    for (String arg : block.with().keySet()) if (!fn.params().contains(arg)) out.add(block.function() + ": unknown argument " + arg);
                    for (String arg : fn.params()) if (!block.with().containsKey(arg)) out.add(block.function() + ": add argument " + arg);
                    block.with().values().forEach(value -> templates(value, supplied, out));
                    if (kind == Scenario.Block.Kind.CALL) fn.returns().forEach(result -> supplied.add(fn.name() + "." + result));
                }
            }
            if (kind == Scenario.Block.Kind.MUTATE) {
                mutations[0]++;
                if (block.changes().isEmpty()) out.add("Choose at least one change for Mutate");
            } else if (kind == Scenario.Block.Kind.REPEAT) {
                if (block.blocks().isEmpty()) out.add("Repeat needs blocks to run");
                templates(block.repeat(), supplied, out);
                if (!hasTemplate(block.repeat())) {
                    BigDecimal count = decimal(block.repeat());
                    if (count == null || count.scale() > 0 && count.stripTrailingZeros().scale() > 0
                            || count.compareTo(BigDecimal.ONE) < 0 || count.compareTo(BigDecimal.valueOf(200)) > 0)
                        out.add("Repeat must be between 1 and 200");
                }
                validateBlocks(scenario, block.blocks(), depth + 1, new LinkedHashSet<>(supplied), mutations, out);
            } else if (kind == Scenario.Block.Kind.VARY) {
                if (!NAME.matcher(block.vary() == null ? "" : block.vary()).matches()) out.add("Try values name has invalid characters");
                if (block.blocks().isEmpty()) out.add("Try values needs blocks to run");
                templates(block.values(), supplied, out);
                try {
                    Map<String, String> known = new LinkedHashMap<>();
                    scenario.inputs().forEach(input -> known.put(input.name(), input.value()));
                    if (!TEMPLATE.matcher(block.values()).results().map(match -> match.group(1).strip()).allMatch(known::containsKey)) {
                        if (!hasTemplate(block.values())) values(block.values(), Map.of());
                    } else values(block.values(), known);
                } catch (IllegalArgumentException bad) { out.add(bad.getMessage()); }
                Set<String> nested = new LinkedHashSet<>(supplied); nested.add(block.vary());
                validateBlocks(scenario, block.blocks(), depth + 1, nested, mutations, out);
            }
        }
    }

    private static void validateRule(Scenario scenario, Scenario.Rule rule, Set<String> supplied, boolean mutate, List<String> out) {
        if (rule.refuse() != null) return;
        if (rule.value().isEmpty()) { out.add("A value rule needs at least one term"); return; }
        Set<String> params = new HashSet<>();
        for (Scenario.Term term : rule.value()) {
            Scenario.Fn fn = scenario.function(term.call());
            if (fn == null) out.add("Unknown function " + term.call());
            else {
                params.addAll(fn.params());
                if (!fn.returns().contains(term.get())) out.add(term.call() + ": unknown result " + term.get());
            }
            if (!term.times().isBlank() && !hasTemplate(term.times()) && decimal(term.times()) == null)
                out.add("Term times must be a number or template");
            templates(term.times(), supplied, out);
        }
        for (String arg : rule.with().keySet()) if (!params.contains(arg)) out.add("Rule has unknown argument " + arg);
        rule.with().values().forEach(value -> templates(value, supplied, out));
        if (rule.againstNormal() && (!mutate || rule.measure() != Scenario.Measure.CHANGE))
            out.add("Normal needs a Mutate block and a change measure");
        else if (!rule.againstNormal() && !hasTemplate(rule.than()) && decimal(rule.than()) == null)
            out.add("Rule limit must be a number, template, or normal");
        templates(rule.than(), supplied, out);
    }

    private static void names(List<String> names, String kind, List<String> out) {
        Set<String> seen = new HashSet<>();
        for (String name : names) {
            if (name == null || !NAME.matcher(name).matches()) out.add("Invalid " + kind + " name");
            else if (!seen.add(name)) out.add("Duplicate " + kind + " name " + name);
        }
    }

    private static void templates(String text, Set<String> supplied, List<String> out) {
        if (text == null) return;
        Matcher matcher = TEMPLATE.matcher(text);
        while (matcher.find()) { String key = matcher.group(1).strip(); if (!supplied.contains(key)) out.add("{{" + key + "}} has no value"); }
    }

    private static boolean usesOther(Scenario scenario) {
        if (flatten(scenario.run()).stream().anyMatch(b -> b.as() == Scenario.Who.OTHER
                || b.changes().contains(Scenario.Change.OTHER_PERSON))) return true;
        return scenario.rules().stream().anyMatch(r -> r.of() == Scenario.Who.OTHER || r.refuse() == Scenario.Who.OTHER);
    }

    private static long countVary(List<Scenario.Block> blocks, Map<String, String> inputs, List<String> problems) {
        long count = 1;
        for (Scenario.Block block : flatten(blocks)) if (block.kind() == Scenario.Block.Kind.VARY) {
            try { count = saturatingMultiply(count, values(block.values(), inputs).size()); }
            catch (IllegalArgumentException bad) { if (!bad.getMessage().contains("has no value")) problems.add(bad.getMessage()); }
        }
        return count;
    }

    private long countCalls(List<Scenario.Block> blocks, ScenarioSetup setup, String skipMutation) {
        long count = 0;
        for (Scenario.Block block : blocks) {
            if (block.kind() == Scenario.Block.Kind.CALL || block.kind() == Scenario.Block.Kind.MUTATE) {
                if (block.kind() == Scenario.Block.Kind.MUTATE && block.function().equals(skipMutation)) continue;
                count += enabledSteps(block.function(), setup);
            } else if (block.kind() == Scenario.Block.Kind.REPEAT) {
                BigDecimal n = decimal(block.repeat()); long times = n == null ? 1 : Math.max(1, Math.min(200, n.longValue()));
                count += times * countCalls(block.blocks(), setup, skipMutation);
            } else if (block.kind() == Scenario.Block.Kind.VARY) count += countCalls(block.blocks(), setup, skipMutation);
        }
        return count;
    }

    private long enabledSteps(String function, ScenarioSetup setup) {
        ScenarioSetup.Passed passed = setup.functions().get(function); if (passed == null) return 0;
        ProjectFunction project = functions.apply(passed.functionId()).orElse(null); if (project == null) return 0;
        return flows.apply(project.flowId()).map(flow -> flow.steps().stream().filter(FlowStep::enabled).count()).orElse(0L);
    }

    private long mutationMultiplicity(Cell cell, String function, ScenarioSetup setup) {
        if (cell.change() != Scenario.Change.AGAIN_LATER) return 1;
        ScenarioSetup.Passed passed = setup.functions().get(function); if (passed == null) return 1;
        ProjectFunction pf = functions.apply(passed.functionId()).orElse(null); if (pf == null) return 1;
        List<FlowStep> steps = flows.apply(pf.flowId()).map(f -> FlowStepEffective.materialize(f).steps().stream().filter(FlowStep::enabled).toList()).orElse(List.of());
        for (int i = 0; i < steps.size(); i++) if (steps.get(i).id().equals(cell.stepId())) return Math.max(1, steps.size() - i - 1);
        return 1;
    }

    private long mutationDelta(Cell cell, String function, ScenarioSetup setup) {
        if (cell.change() == Scenario.Change.SKIP) return -1;
        if (cell.change() == Scenario.Change.REPEAT || cell.change() == Scenario.Change.AGAIN_LATER) return 1;
        if (cell.change() != Scenario.Change.BORROW) return 0;
        ScenarioSetup.Passed passed = setup.functions().get(function); if (passed == null) return 0;
        ProjectFunction pf = functions.apply(passed.functionId()).orElse(null); if (pf == null) return 0;
        List<FlowStep> steps = flows.apply(pf.flowId()).map(f -> FlowStepEffective.materialize(f).steps().stream().filter(FlowStep::enabled).toList()).orElse(List.of());
        for (int i = 0; i < steps.size(); i++) if (steps.get(i).id().equals(cell.stepId())) return i;
        return 0;
    }

    private long valueReadRequests(Scenario scenario, ScenarioSetup setup) {
        Set<String> reads = new LinkedHashSet<>();
        for (Scenario.Rule rule : scenario.rules()) if (rule.refuse() == null) for (Scenario.Term term : rule.value())
            reads.add(term.call() + "|" + Objects.toString(rule.of(), "ME") + "|" + rule.with());
        long requests = 0;
        for (String read : reads) requests += enabledSteps(read.substring(0, read.indexOf('|')), setup) * 2;
        return requests;
    }

    private static void add(List<Cell> result, ScenarioSetup setup, Scenario.Change change, FlowStep step, String label) {
        Cell cell = new Cell(change, step.id(), label, !setup.skippedCells().contains(change + ":" + step.id())); result.add(cell);
    }

    static boolean changesState(FlowStep step) {
        return !Set.of("GET", "HEAD", "OPTIONS").contains(step.requestTemplate().method().toUpperCase(java.util.Locale.ROOT));
    }

    private static boolean usesAny(FlowStep step, Set<String> variables) {
        if (step.injectRules().stream().filter(r -> r.enabled()).flatMap(r -> r.referencedVariableKeys().stream()).anyMatch(variables::contains)) return true;
        String request = step.requestTemplate().pathAndQuery() + "\n" + String.join("\n", step.requestTemplate().headerLines()) + "\n" + step.requestTemplate().body();
        return variables.stream().anyMatch(v -> request.contains("{{" + v + "}}"));
    }

    static List<Scenario.Block> flatten(List<Scenario.Block> blocks) {
        List<Scenario.Block> result = new ArrayList<>();
        for (Scenario.Block block : blocks) { result.add(block); result.addAll(flatten(block.blocks())); }
        return result;
    }

    private static List<String> splitValues(String source) {
        List<String> parts = new ArrayList<>(); StringBuilder part = new StringBuilder(); int parens = 0; char quote = 0;
        for (int i = 0; i < source.length(); i++) { char c = source.charAt(i);
            if (quote != 0) { part.append(c); if (c == quote) quote = 0; continue; }
            if (c == '\'' || c == '"') { quote = c; part.append(c); }
            else if (c == '(') { parens++; part.append(c); }
            else if (c == ')') { parens--; part.append(c); }
            else if (c == ',' && parens == 0) { parts.add(part.toString()); part.setLength(0); }
            else part.append(c);
        }
        parts.add(part.toString()); return parts;
    }

    private static boolean hasTemplate(String text) { return text != null && TEMPLATE.matcher(text).find(); }
    private static BigDecimal decimal(String text) { try { return new BigDecimal(text.strip()); } catch (Exception ignored) { return null; } }
    private static String plain(BigDecimal value) { value = value.stripTrailingZeros(); return value.scale() < 0 ? value.setScale(0).toPlainString() : value.toPlainString(); }
    private static long saturatingMultiply(long a, long b) { if (a == 0 || b == 0) return 0; return a > Long.MAX_VALUE / b ? Long.MAX_VALUE : a * b; }
    private static List<String> distinct(List<String> values) { return List.copyOf(new LinkedHashSet<>(values)); }
}
