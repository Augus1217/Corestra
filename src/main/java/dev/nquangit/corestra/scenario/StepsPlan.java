package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.FlowStepEffective;
import dev.nquangit.corestra.scenario.FunctionSteps.Kind;
import dev.nquangit.corestra.scenario.FunctionSteps.Step;
import dev.nquangit.corestra.scenario.FunctionSteps.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** What can be said about functions that are made of steps before anything is sent: what is wrong, how much they send and wait, and what decides. */
public final class StepsPlan {
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_-]*");
    private final ScenarioPlanner planner;

    StepsPlan(ScenarioPlanner planner) { this.planner = planner; }

    // --- what decides -------------------------------------------------------------------------------------------------

    /** The call whose answer is the answer of the function: the one chosen, else the last one that changes something, else the last one; null = it calls nothing. */
    public Step deciding(ProjectFunction function) {
        List<Step> calls = FunctionSteps.flatten(function.steps().run()).stream().filter(step -> step.kind() == Kind.CALL).toList();
        return calls.stream().filter(Step::decides).findFirst().orElseGet(() -> calls.stream().filter(step -> planner.projectFunction(step.call()).map(this::changes).orElse(false)).reduce((first, second) -> second)
                .orElse(calls.isEmpty() ? null : calls.getLast()));
    }

    /** The function of a flow whose answer decides, be it inside functions inside this one; the function itself when it is one of a flow. Null = there is none (any more). */
    ProjectFunction decidingFlow(ProjectFunction function) {
        for (int deep = 0; function != null && deep <= FunctionSteps.MAX_DEPTH; deep++) {
            if (!function.ofSteps()) return function;
            Step step = deciding(function); function = step == null ? null : planner.projectFunction(step.call()).orElse(null);
        }
        return null;
    }

    /** Whether any request of it changes something. */
    public boolean changes(ProjectFunction function) { return flows(function).stream().flatMap(one -> enabled(one).stream()).anyMatch(ScenarioPlanner::changesState); }

    /** The functions of a flow that it calls, each once; the function itself when it is one. */
    public List<ProjectFunction> flows(ProjectFunction function) { Map<String, ProjectFunction> found = new LinkedHashMap<>(); flows(function, found, new HashSet<>()); return List.copyOf(found.values()); }
    private void flows(ProjectFunction function, Map<String, ProjectFunction> found, Set<String> seen) {
        if (!seen.add(function.id())) return;
        if (!function.ofSteps()) { found.put(function.id(), function); return; }
        for (Step step : function.steps().all()) if (step.kind() == Kind.CALL) planner.projectFunction(step.call()).ifPresent(called -> flows(called, found, seen));
    }

    List<FlowStep> enabled(ProjectFunction function) { return planner.flow(function).map(flow -> FlowStepEffective.materialize(flow).steps().stream().filter(FlowStep::enabled).toList()).orElse(List.of()); }

    // --- how much -----------------------------------------------------------------------------------------------------

    /** The most requests one call of it sends, of the steps that count. */
    public long sends(ProjectFunction function, Predicate<FlowStep> counts) { return sends(function, counts, 0); }
    private long sends(ProjectFunction function, Predicate<FlowStep> counts, int deep) {
        if (!function.ofSteps()) return enabled(function).stream().filter(counts).count();
        return deep > FunctionSteps.MAX_DEPTH ? 0 : Math.min(function.steps().maxRequests(), worst(function.steps().run(), counts, deep) + cleanUp(function.steps(), counts, deep));
    }
    /** The most requests its clean-up sends: once for every object a loop may have made. */
    long cleanUp(FunctionSteps steps) { return cleanUp(steps, any -> true, 0); }
    private long cleanUp(FunctionSteps steps, Predicate<FlowStep> counts, int deep) {
        if (steps.always().isEmpty()) return 0;
        Map<String, Long> loops = loops(steps); long all = 0;
        for (CleanUp each : cleanUps(steps)) all += Math.max(1, each.of().stream().mapToLong(loops::get).sum()) * worst(List.of(each.step()), counts, deep);
        return Math.min(all, Integer.MAX_VALUE);
    }
    /** @param of the calls inside loops whose results this step of the clean-up uses, also through a clean-up call before it; empty = it is made once */
    record CleanUp(Step step, Set<String> of) { }
    List<CleanUp> cleanUps(FunctionSteps steps) {
        Set<String> loops = loops(steps).keySet(); Map<String, Set<String>> behind = new java.util.HashMap<>(); List<CleanUp> all = new ArrayList<>();
        for (Step step : steps.always()) {
            Set<String> of = new LinkedHashSet<>();
            for (Step each : FunctionSteps.flatten(List.of(step))) for (String text : texts(each)) for (String name : ScenarioPlanner.names(text)) {
                int dot = name.lastIndexOf('.'); if (dot <= 0) continue;
                String call = name.substring(0, dot); if (loops.contains(call)) of.add(call); else of.addAll(behind.getOrDefault(call, Set.of()));
            }
            calls(step).forEach(name -> behind.put(name, of)); all.add(new CleanUp(step, of));
        }
        return all;
    }
    /** The names of the calls in a step. */
    static List<String> calls(Step step) { return FunctionSteps.flatten(List.of(step)).stream().filter(each -> each.kind() == Kind.CALL).map(Step::name).toList(); }
    private static List<String> texts(Step step) {
        List<String> all = new ArrayList<>(step.with().values()); all.add(step.each()); all.add(step.seconds());
        for (Test test : java.util.stream.Stream.concat(step.onlyIf().stream(), step.until().stream()).toList()) { all.add(test.value()); if (test.is().needsValue()) all.add(test.than()); }
        return all;
    }
    /** How often each call inside a loop may be made, by its name. */
    private static Map<String, Long> loops(FunctionSteps steps) { Map<String, Long> found = new LinkedHashMap<>(); loops(steps.run(), 1, false, found); return found; }
    private static void loops(List<Step> steps, long times, boolean inside, Map<String, Long> found) {
        for (Step step : steps) if (step.kind() == Kind.CALL) { if (inside) found.put(step.name(), times); } else if (!step.steps().isEmpty()) loops(step.steps(), Math.min(Integer.MAX_VALUE, times * rounds(step)), true, found);
    }
    private long worst(List<Step> steps, Predicate<FlowStep> counts, int deep) {
        long all = 0;
        for (Step step : steps) all += switch (step.kind()) {
            case CALL -> planner.projectFunction(step.call()).map(called -> sends(called, counts, deep + 1)).orElse(0L);
            case EACH, REPEAT -> rounds(step) * worst(step.steps(), counts, deep);
            case WAIT -> 0;
        };
        return Math.min(all, Integer.MAX_VALUE);
    }
    private static long rounds(Step step) {
        if (step.kind() == Kind.EACH && !ScenarioPlanner.hasTemplate(step.each())) try { return Math.min(step.atMost(), ScenarioPlanner.values(step.each(), Map.of()).size()); } catch (IllegalArgumentException said) { /* a problem of its own */ }
        return step.atMost();
    }

    /** The longest one call of it waits on purpose, in seconds; a time that an answer gives counts as nothing. */
    public long waits(ProjectFunction function) { return waits(function, 0); }
    private long waits(ProjectFunction function, int deep) {
        return !function.ofSteps() || deep > FunctionSteps.MAX_DEPTH ? 0 : Math.min(function.steps().maxSeconds(), waits(function.steps().run(), deep)) + waits(function.steps().always(), deep);
    }
    private long waits(List<Step> steps, int deep) {
        double all = 0;
        for (Step step : steps) all += switch (step.kind()) {
            case CALL -> planner.projectFunction(step.call()).map(called -> waits(called, deep + 1)).orElse(0L);
            case EACH -> rounds(step) * waits(step.steps(), deep);
            case REPEAT -> (step.atMost() - 1) * seconds(step.seconds()) + step.atMost() * waits(step.steps(), deep);
            case WAIT -> seconds(step.seconds());
        };
        return (long) Math.ceil(all);
    }
    private static double seconds(String text) { BigDecimal value = ScenarioRunner.decimal(text); return value == null ? 0 : Math.clamp(value.doubleValue(), 0, FunctionSteps.MOST_SECONDS); }

    // --- what is wrong ------------------------------------------------------------------------------------------------

    /** Why it cannot run, one plain sentence each; empty = it can. Also of the functions it calls. */
    public List<String> problems(ProjectFunction function) { return List.copyOf(problems(function, List.of(function))); }

    private Set<String> problems(ProjectFunction function, List<ProjectFunction> path) {
        Set<String> out = new LinkedHashSet<>(); FunctionSteps steps = function.steps();
        if (steps.run().stream().allMatch(step -> step.kind() == Kind.WAIT)) out.add("Add at least one call");
        Set<String> taken = new LinkedHashSet<>();
        for (String param : function.params().keySet()) { if (!NAME.matcher(param).matches()) out.add("“" + param + "” cannot be a name: use letters, digits, _ and -"); taken.add(param); }
        for (Step step : steps.all()) {
            String name = step.kind() == Kind.CALL ? step.name() : step.kind() == Kind.EACH ? step.item() : null;
            if (name == null) continue;
            if (!NAME.matcher(name).matches()) out.add(name.isEmpty() ? step.kind() == Kind.CALL ? "A call has no name for what it gives" : "A “For each” has no name for its value" : "“" + name + "” cannot be a name: use letters, digits, _ and -");
            else if (!taken.add(name)) out.add("“" + name + "” is used twice. Give one of them another name");
        }
        if (steps.all().stream().filter(Step::decides).count() > 1) out.add("Only one call can decide");
        if (FunctionSteps.flatten(steps.always()).stream().anyMatch(Step::decides)) out.add("A clean-up call cannot decide, because it always runs");
        Set<String> known = new LinkedHashSet<>(function.params().keySet());
        list(steps.run(), known, path, 1, out); Set<String> given = new LinkedHashSet<>(known); list(steps.always(), known, path, 1, out); known.retainAll(given); // what it gives back is settled before the clean-up
        long clean = cleanUp(steps);
        if (clean >= steps.maxRequests()) out.add("Its clean-up alone may send " + clean + (clean == 1 ? " request" : " requests") + ", but " + function.name() + " may send at most " + steps.maxRequests() + " in all. Raise that under Limits, or lower “At most” of its loops");
        function.returns().forEach((name, slot) -> {
            if (!NAME.matcher(name).matches()) out.add("“" + name + "” cannot be a name: use letters, digits, _ and -");
            else if (name.equals(FunctionSteps.ANSWER) || name.equals(FunctionSteps.STATUS)) out.add("A result cannot be called “" + name + "”: every call has one of that name");
            if (slot.selector().isBlank()) out.add("Say what " + name + " is, e.g. {{order.id}}"); else text(slot.selector(), name, known, out);
        });
        Set<String> used = java.util.stream.Stream.concat(steps.all().stream().flatMap(step -> texts(step).stream()), function.returns().values().stream().map(slot -> slot.selector())).flatMap(text -> ScenarioPlanner.names(text).stream()).collect(java.util.stream.Collectors.toSet());
        for (String param : function.params().keySet()) if (!used.contains(param)) out.add("No step uses {{" + param + "}}, so trying values for it would test nothing. Give it to a call, or remove it from “Takes”"); // a run over its values would read OK
        return out;
    }

    private void list(List<Step> steps, Set<String> known, List<ProjectFunction> path, int deep, Set<String> out) {
        if (deep > FunctionSteps.MAX_DEPTH) { out.add("Loops may be inside each other only " + FunctionSteps.MAX_DEPTH + " deep"); return; }
        for (Step step : steps) {
            tests(step.onlyIf(), name(step), known, out);
            switch (step.kind()) {
                case CALL -> call(step, known, path, out);
                case WAIT -> seconds(step.seconds(), "Wait", true, known, out);
                case EACH, REPEAT -> {
                    String name = name(step);
                    if (step.atMost() > FunctionSteps.MOST_ROUNDS) out.add(name + " may have at most " + FunctionSteps.MOST_ROUNDS + " rounds");
                    if (step.steps().isEmpty()) out.add("Put a step into " + name);
                    if (step.kind() == Kind.REPEAT) { if (step.until().isEmpty()) out.add("Say until when “Repeat until” goes on"); seconds(step.seconds(), "Between two rounds", false, known, out); }
                    else if (step.each().isBlank()) out.add("Say which values " + name + " takes"); else {
                        unknown(step.each(), name, known, out);
                        if (!ScenarioPlanner.hasTemplate(step.each())) try { ScenarioPlanner.values(step.each(), Map.of()); } catch (IllegalArgumentException bad) { out.add(name + ": " + bad.getMessage()); }
                    }
                    boolean own = step.kind() == Kind.EACH && known.add(step.item());
                    list(step.steps(), known, path, deep + 1, out); tests(step.until(), name, known, out);
                    if (own) known.remove(step.item());
                }
            }
        }
    }

    private void call(Step step, Set<String> known, List<ProjectFunction> path, Set<String> out) {
        ProjectFunction called = planner.projectFunction(step.call()).orElse(null); String name = name(step);
        if (called == null) { out.add(step.call().isBlank() ? "Choose which function " + name + " calls" : name + ": its function was deleted. Choose another one"); return; }
        step.with().forEach((param, text) -> { if (called.params().containsKey(param)) text(text, name + ", " + param, known, out); else out.add(name + ": " + called.name() + " takes no “" + param + "” any more"); });
        List<ProjectFunction> longer = java.util.stream.Stream.concat(path.stream(), java.util.stream.Stream.of(called)).toList();
        if (called.ofSteps()) {
            for (String param : called.params().keySet()) if (!step.with().containsKey(param)) out.add(name + ": give " + param + " a value");
            if (path.stream().anyMatch(each -> each.id().equals(called.id()))) out.add(called.name() + " would call itself: " + String.join(" → ", longer.stream().map(ProjectFunction::name).toList()));
            else if (path.size() > FunctionSteps.MAX_DEPTH) out.add("Functions may call each other only " + FunctionSteps.MAX_DEPTH + " deep: " + String.join(" → ", longer.stream().map(ProjectFunction::name).toList()));
            else problems(called, longer).forEach(problem -> out.add(called.name() + ": " + problem));
        } else {
            FlowDefinition whole = planner.flow(called.flowId()).orElse(null);
            if (whole == null) out.add(name + ": the flow of " + called.name() + " was deleted");
            else { String flow = flowProblem(called, whole, step.with().keySet()); if (!flow.isEmpty()) out.add(name + ": " + flow); }
        }
        called.returns().keySet().forEach(result -> known.add(step.name() + "." + result)); known.add(step.name() + "." + FunctionSteps.ANSWER); known.add(step.name() + "." + FunctionSteps.STATUS);
    }

    /** Why this function of a flow cannot be sent with values for these parameters, or blank. */
    private String flowProblem(ProjectFunction function, FlowDefinition whole, Set<String> given) {
        FlowDefinition flow = function.of(whole);
        String part = planner.partProblem(function, whole, given.stream().map(function.params()::get).toList());
        if (!part.isEmpty()) return part;
        if (!flow.enabled() || flow.steps().stream().noneMatch(FlowStep::enabled)) return "the flow of " + function.name() + " is off";
        for (String param : given) { String gone = ScenarioPlanner.placeProblem(flow, param, function.params().get(param)); if (!gone.isEmpty()) return gone; }
        Map<String, FunctionSlots.NotGiven> captured = FunctionSlots.notGiven(flow, function);
        for (String param : function.params().keySet()) if (!given.contains(param) && !captured.containsKey(param)) return "give " + param + " a value, because it is a variable of the flow without a default";
        return "";
    }

    private static void tests(List<Test> tests, String where, Set<String> known, Set<String> out) {
        for (Test test : tests) {
            if (test.value().isBlank()) { out.add(where + ": a condition does not say which value it looks at"); continue; }
            boolean exists = !test.is().needsValue();
            if (!ScenarioPlanner.hasTemplate(test.value())) out.add(where + ": “" + StepsRun.says(test, null) + "” needs a value in {{ }}");
            text(test.value(), where, known, out);
            if (exists) continue;
            if (test.than().isBlank() && (test.is().isNumeric() || test.is() == dev.nquangit.corestra.flow.control.StepConditionOperator.IN || test.is() == dev.nquangit.corestra.flow.control.StepConditionOperator.MATCHES_REGEX)) out.add(where + ": “" + StepsRun.says(test, null) + "” needs something to compare with");
            else if (test.is().isNumeric() && !ScenarioPlanner.hasTemplate(test.than()) && !Calculation.is(test.than()) && ScenarioRunner.number(test.than()) == null) out.add(where + ": “" + test.than() + "” is no number");
            else if (test.is() == dev.nquangit.corestra.flow.control.StepConditionOperator.MATCHES_REGEX && !ScenarioPlanner.hasTemplate(test.than())) try { Pattern.compile(test.than()); } catch (java.util.regex.PatternSyntaxException bad) { out.add(where + ": the pattern “" + test.than() + "” cannot be used: " + bad.getDescription()); }
            unknown(test.than(), where, known, out);
        }
    }
    private static void seconds(String text, String where, boolean needed, Set<String> known, Set<String> out) {
        if (text.isBlank()) { if (needed) out.add("Say how many seconds to wait"); return; }
        unknown(text, where, known, out); if (ScenarioPlanner.hasTemplate(text)) return;
        BigDecimal value = ScenarioRunner.decimal(text);
        if (value == null || value.signum() < 0 || value.compareTo(BigDecimal.valueOf(FunctionSteps.MOST_SECONDS)) > 0) out.add(where + ": “" + text + "” must be seconds from 0 to " + FunctionSteps.MOST_SECONDS);
    }
    private static void text(String text, String where, Set<String> known, Set<String> out) {
        unknown(text, where, known, out); String odd = ScenarioPlanner.calculation(text); if (!odd.isEmpty()) out.add(where + ": " + odd);
    }
    private static void unknown(String text, String where, Set<String> known, Set<String> out) {
        for (String name : ScenarioPlanner.names(text)) if (!known.contains(name) && !ScenarioPlanner.noName(name)) out.add(where + ": nothing before it gives {{" + name + "}}");
    }
    /** A condition in words: "order.status = PAID". */
    public static String says(Test test) { return StepsRun.says(test, null); }
    /** Whether a function calls the one with this id, be it inside functions it calls. */
    public boolean calls(ProjectFunction function, String id) { return calls(function, id, new HashSet<>()); }
    private boolean calls(ProjectFunction function, String id, Set<String> seen) {
        return function.ofSteps() && seen.add(function.id()) && function.steps().all().stream().anyMatch(step -> step.kind() == Kind.CALL && (step.call().equals(id) || planner.projectFunction(step.call()).map(called -> calls(called, id, seen)).orElse(false)));
    }
    /** What a step is called in a message. */
    public static String name(Step step) { return switch (step.kind()) { case CALL -> step.name().isEmpty() ? "a call" : step.name(); case EACH -> "“For each " + step.item() + "”"; case REPEAT -> "“Repeat until”"; case WAIT -> "“Wait”"; }; }
}
