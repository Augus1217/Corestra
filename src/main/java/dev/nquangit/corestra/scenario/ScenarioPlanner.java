package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.FlowStepEffective;
import dev.nquangit.corestra.flow.rule.ExtractRule;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Checks a scenario with its setup and turns it into cases, one at a time (nothing is generated ahead). */
public final class ScenarioPlanner {
    static final int MAX_CASES = 10_000;
    /** Values one list may hold. */
    static final int MAX_VALUES = 10_000;
    /** Cases from lists above which a run checks now and then that the call still works, and tries a broken rule once more. */
    public static final int LONG_LIST = 50;
    static final int MAX_TOGETHER = 30;
    private static final int MAX_ORDER = 6;
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_-]*");
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9._-]*");
    private static final Pattern TEMPLATE = Pattern.compile("\\{\\{\\s*([^{}]+?)\\s*}}");
    private static final Pattern ROUNDING = Pattern.compile("(?i)rounding\\(([^,]+),([^,]+),([^)]*)\\)");
    private final Function<String, Optional<ProjectFunction>> functions;
    private final Function<String, Optional<FlowDefinition>> flows;

    private final java.util.function.Predicate<String> manual;
    /** Every function of the project: a list of a test may name one the scenario does not know. */
    private final java.util.function.Supplier<List<ProjectFunction>> all;

    public ScenarioPlanner(Function<String, Optional<ProjectFunction>> functions, Function<String, Optional<FlowDefinition>> flows) {
        this(functions, flows, id -> false);
    }
    /** @param manual whether the flow with this id comes from Manual Testing: its requests hold {@code {{variables}}} */
    public ScenarioPlanner(Function<String, Optional<ProjectFunction>> functions, Function<String, Optional<FlowDefinition>> flows, java.util.function.Predicate<String> manual) { this(functions, flows, manual, List::of); }
    /** @param all every function of the project, for lists that are read from one by its name */
    public ScenarioPlanner(Function<String, Optional<ProjectFunction>> functions, Function<String, Optional<FlowDefinition>> flows, java.util.function.Predicate<String> manual, java.util.function.Supplier<List<ProjectFunction>> all) {
        this.functions = functions; this.flows = flows; this.manual = manual; this.all = all;
    }
    /** What is known about functions made of steps. */
    private final StepsPlan made = new StepsPlan(this);
    public StepsPlan made() { return made; }
    static boolean noName(String name) { return NO_NAME.matcher(name).find(); }

    /** The same planner for one run: a function or flow is read once and stays as it was, whatever is edited meanwhile. */
    ScenarioPlanner frozen() {
        Map<String, Optional<ProjectFunction>> knownFunctions = new java.util.concurrent.ConcurrentHashMap<>();
        Map<String, Optional<FlowDefinition>> knownFlows = new java.util.concurrent.ConcurrentHashMap<>();
        List<ProjectFunction> named = List.copyOf(all.get());
        return new ScenarioPlanner(id -> knownFunctions.computeIfAbsent(id, functions), id -> knownFlows.computeIfAbsent(id, flows), manual, () -> named);
    }

    /** The same planner, also knowing functions that are not stored yet. */
    ScenarioPlanner with(List<ProjectFunction> more) {
        return new ScenarioPlanner(id -> more.stream().filter(function -> function.id().equals(id)).findFirst().or(() -> functions.apply(id)), flows, manual,
                () -> java.util.stream.Stream.concat(more.stream(), all.get().stream().filter(one -> more.stream().noneMatch(function -> function.id().equals(one.id())))).toList());
    }

    /** Variables of the flow that neither it nor the given parameters fill in; empty when conditions may skip the step that needs one. */
    private List<String> unfilled(FlowDefinition flow, java.util.stream.Stream<ProjectFunction.Slot> given) {
        if (FlowStepEffective.materialize(flow).steps().stream().anyMatch(step -> !step.preconditions().isEmpty() || !step.conditionActionRules().isEmpty())) return List.of();
        Set<String> filled = given.filter(slot -> slot != null && slot.isVariable()).map(ProjectFunction.Slot::selector).collect(java.util.stream.Collectors.toSet());
        return FunctionSlots.needs(flow, manual.test(flow.id())).stream().filter(name -> !filled.contains(name)).toList();
    }
    private static String unfilled(List<String> names) { return "the flow needs " + String.join(", ", names) + ", and nothing gives it a value; set a default in its Flow settings"; }

    /** Why {@code function} cannot run its part of {@code flow} with these places filled in, or blank. Never left to the first request: the ones before it would have been sent. */
    String partProblem(ProjectFunction function, FlowDefinition flow, java.util.Collection<ProjectFunction.Slot> given) {
        String broken = function.partProblem(flow);
        if (!broken.isEmpty()) return broken;
        List<FunctionSlots.LeftOut> open = FunctionSlots.leftOut(flow, function, manual.test(flow.id())).stream().filter(value -> value.given().isBlank()
                && given.stream().noneMatch(slot -> slot != null && slot.isVariable() && slot.selector().equals(value.variable()))).toList();
        for (FlowStep step : function.of(flow).steps()) if (step.enabled()) for (FlowStep.StepPrecondition needs : step.preconditions()) {
            int at = needs.preconditionType() == FlowStep.PreconditionType.STEP_COMPLETED ? ProjectFunction.at(flow, needs.subjectKey()) : -1;
            if (at >= 0 && function.of(flow).steps().stream().noneMatch(each -> each.enabled() && each.id().equals(needs.subjectKey())) && flow.steps().get(at).enabled())
                return label(flow, step) + " only runs after " + label(flow, flow.steps().get(at)) + ", which this part leaves out. Choose a part that holds both, or remove that precondition from the step";
        }
        return open.isEmpty() ? "" : "it needs " + open.stream().map(value -> value.variable() + " from step " + value.step()).collect(java.util.stream.Collectors.joining(", "))
                + ", which it leaves out. Give it a value: a parameter that the scenario fills in, or a default in the Flow settings";
    }

    /** Why the value of a parameter would not reach the server, or blank. */
    static String placeProblem(FlowDefinition flow, String param, ProjectFunction.Slot slot) {
        String gone = slot == null ? "" : FunctionSlots.gone(flow, slot);
        return gone.isEmpty() ? "" : param + " goes to " + gone + " any more. Choose its place again in the function";
    }

    /** "4 Pay": a step with its place in its own flow, whatever part or changed order of it runs. */
    static String label(FlowDefinition flow, FlowStep step) {
        int at = ProjectFunction.at(flow, CaseJudge.base(step.id()));
        return at < 0 ? step.name() : (at + 1) + " " + step.name();
    }

    /** Problems of the scenario file itself, without any project; empty = valid. */
    public static List<String> problems(Scenario scenario) {
        List<String> out = new ArrayList<>();
        if (scenario == null) return List.of("Choose a scenario");
        if (!Scenario.KIND.equals(scenario.corestra())) out.add("This is not a Corestra scenario");
        if (scenario.version() < 1 || scenario.version() > Scenario.VERSION) out.add("Scenario version must be from 1 to " + Scenario.VERSION);
        if (!ID.matcher(scenario.id()).matches()) out.add("Scenario id has invalid characters");
        names(scenario.functions().stream().map(Scenario.Fn::name).toList(), "function", out);
        names(scenario.inputs().stream().map(Scenario.Input::name).toList(), "input", out);
        names(flatten(scenario.run()).stream().filter(block -> block.kind() == Scenario.Block.Kind.VARY)
                .flatMap(block -> block.varied().stream()).toList(), "For each value", out);
        lists(scenario, inputValues(scenario, ScenarioSetup.empty()), out);
        for (LiveList list : lists(scenario, inputValues(scenario, ScenarioSetup.empty()))) {
            Scenario.Fn fn = scenario.function(list.function());
            if (fn == null) out.add("“" + list.text() + "”: the scenario has no function " + list.function());
            else if (!fn.returns().contains(list.result())) out.add("“" + list.text() + "”: " + list.function() + " has no result " + list.result());
        }
        List<Scenario.Block> named = flatten(scenario.run()).stream().filter(block -> block.name() != null).toList();
        if (named.stream().anyMatch(block -> block.kind() != Scenario.Block.Kind.CALL)) out.add("Only a call can have a name");
        named.forEach(block -> { String problem = nameProblem(scenario, block, block.name()); if (!problem.isEmpty()) out.add(problem); });
        Set<String> supplied = new LinkedHashSet<>();
        scenario.inputs().forEach(input -> supplied.add(input.name()));
        Set<String> declaredResults = new LinkedHashSet<>();
        for (Scenario.Fn fn : scenario.functions()) {
            names(fn.params(), fn.name() + " parameter", out);
            names(fn.returns(), fn.name() + " result", out);
            fn.returns().forEach(result -> declaredResults.add(fn.name() + "." + result));
        }
        for (Scenario.Block block : named) if (block.call() != null && scenario.function(block.call()) != null) scenario.function(block.call()).returns().forEach(result -> declaredResults.add(block.name() + "." + result));
        Map<String, String> renamed = onlyNamed(scenario); declaredResults.removeAll(renamed.keySet());
        supplied.addAll(declaredResults);
        int[] mutations = {0};
        validateBlocks(scenario, scenario.run(), 1, new LinkedHashSet<>(supplied), mutations, out);
        if (mutations[0] > 1) out.add("Use Change the flow at most once");
        blocks(scenario.run(), 1, false, "", Map.of(), out);
        List<Scenario.Block> all = flatten(scenario.run());
        long orders = all.stream().filter(block -> block.kind() == Scenario.Block.Kind.ORDERS).count();
        for (Scenario.Block block : all) if (block.mustAccept()) {
            String must = block.shown() + ": it must be accepted, so ";
            if (block.allow() != null) out.add(must + "it cannot also say how many calls may be accepted. Keep one of the two");
            if (block.blockedAfter() != null) out.add(must + "it cannot also have to be blocked after refused tries. Keep one of the two");
            if (block.endRefused()) out.add(must + "an ended session cannot count as its refusal. Keep one of the two");
        }
        if (orders > 1) out.add("Use Every order at most once");
        if (mutations[0] > 0 && all.stream().anyMatch(block -> block.blockedAfter() != null)) out.add("“Must be blocked after” cannot be used with Change the flow: the changed cases would meet the block of the normal run");
        if (orders > 0 && mutations[0] > 0) out.add("Every order cannot be used with Change the flow");
        // The unchanged run must be accepted everywhere; of simultaneous calls some are rightly refused.
        if (mutations[0] > 0 && all.stream().anyMatch(Scenario.Block::together)) out.add("At the same time cannot be used with Change the flow");
        if (scenario.rules().isEmpty() && all.stream().allMatch(block -> block.function() == null)) out.add("Add a step: this scenario calls nothing yet");
        for (Scenario.Fn fn : scenario.functions()) if (fn.optional() && !onlyForRules(scenario, fn.name())) out.add(fn.name() + " is used by a step, so it cannot be optional");
        boolean hasMutation = mutations[0] == 1;
        Set<String> tried = ScenarioRunner.varies(scenario.run()).stream().flatMap(vary -> vary.names().stream()).collect(java.util.stream.Collectors.toSet());
        List<String> inside = all.stream().filter(Scenario.Block::oneCase).flatMap(block -> block.varied().stream()).toList(), ofRules = new ArrayList<>();
        for (Scenario.Rule rule : scenario.rules()) validateRule(scenario, rule, supplied, tried, hasMutation, ofRules);
        ofRules.replaceAll(line -> inside.stream().anyMatch(name -> line.equals("{{" + name + "}} has no value")) ? line + " in a check: it only exists inside its “All of them in one case”" : line); out.addAll(ofRules);
        out.replaceAll(line -> { for (var each : renamed.entrySet()) if (line.equals("{{" + each.getKey() + "}} has no value")) return line + ": every call of it has a name, so write " + each.getValue(); return line; });
        return distinct(out);
    }

    /** Why {@code call} cannot have this name, or blank: {@code {{a}}} and {@code {{a.id}}} must never mean two things. */
    public static String nameProblem(Scenario scenario, Scenario.Block call, String name) {
        if (!NAME.matcher(name).matches()) return "The call name “" + name + "” needs a-z, digits, - or _ only, and no digit first";
        String taken = scenario.function(name) != null ? "a function" : scenario.inputs().stream().anyMatch(input -> input.name().equals(name)) ? "an input" : varies(scenario).contains(name) ? "a value to try"
                : flatten(scenario.run()).stream().anyMatch(block -> block != call && name.equals(block.name())) ? "another call" : "";
        return !taken.isEmpty() ? "The call name " + name + " is already the name of " + taken : RESERVED.contains(name) ? "The call name " + name + " is a word Corestra uses itself" : "";
    }
    private static Set<String> varies(Scenario scenario) { return flatten(scenario.run()).stream().filter(block -> block.vary() != null).flatMap(block -> block.varied().stream()).collect(java.util.stream.Collectors.toSet()); }
    /** {@code {{auth.token}}} and the like are values of a session everywhere else in Corestra. */
    private static final Set<String> RESERVED = Set.of(Scenario.Rule.NORMAL, "auth", "credentials", "data", "profile", "request", "response", "runtime", "session", "totp");

    /** Results nothing gives under the function's own name, because each of its calls has a name, and what to write instead. */
    private static Map<String, String> onlyNamed(Scenario scenario) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Scenario.Fn fn : scenario.functions()) {
            List<Scenario.Block> calls = flatten(scenario.run()).stream().filter(block -> fn.name().equals(block.function())).toList();
            if (calls.isEmpty() || calls.stream().anyMatch(block -> block.name() == null)) continue;
            fn.returns().forEach(result -> out.put(fn.name() + "." + result, calls.stream().map(block -> "{{" + block.name() + "." + result + "}}").distinct().collect(java.util.stream.Collectors.joining(" or "))));
        }
        return out;
    }

    /** What {@code {{name.result}}} stands for at this place of the scenario; blank when the call has no name. */
    public static String nameMeans(Scenario scenario, Scenario.Block call) {
        Scenario.Fn fn = call.name() == null ? null : scenario.function(call.call());
        if (fn == null) return "";
        if (fn.returns().isEmpty()) return fn.name() + " gives no results, so the name only shows in the results of a test";
        String value = "{{" + call.name() + "." + fn.returns().getFirst() + "}}", other = "{{" + fn.name() + "." + fn.returns().getFirst() + "}}";
        List<Scenario.Block> around = around(scenario.run(), call);
        String last = around.stream().anyMatch(Scenario.Block::together) ? ": of the calls at the same time, what the last accepted one gave"
                : around.stream().anyMatch(block -> block.kind() == Scenario.Block.Kind.REPEAT) ? ": in a repeat, what the last round gave"
                : around.stream().anyMatch(block -> block.kind() == Scenario.Block.Kind.ORDERS) ? ": in Every order, what its last use before that step gave" : "";
        return "Later steps read what this call gives as " + value + last + ". It does not change " + other;
    }
    /** The blocks around {@code target}, outermost first; empty when it stands on its own. */
    private static List<Scenario.Block> around(List<Scenario.Block> blocks, Scenario.Block target) {
        for (Scenario.Block block : blocks) if (flatten(block.blocks()).stream().anyMatch(each -> each == target)) {
            List<Scenario.Block> out = new ArrayList<>(List.of(block)); out.addAll(around(block.blocks(), target)); return out;
        }
        return List.of();
    }

    /**
     * @param problems why Test cannot start (scenario and setup), empty = ready; cases/requests count the whole plan incl. value reads
     * @param deciding how often the step that decides is sent, by its name; without a sign-in in the middle, which sends it once more
     * @param again    those of them that may be sent more often: by an If/Then rule, or a number of repeats only an answer gives
     * @param notes    what the user should know although Test can start, such as a step that decides which was only guessed
     */
    public record Estimate(List<String> problems, long cases, long requests, Map<String, Long> deciding, Set<String> again, List<String> notes) {
        public Estimate(List<String> problems, long cases, long requests, Map<String, Long> deciding, Set<String> again) { this(problems, cases, requests, deciding, again, List.of()); }
        public Estimate(List<String> problems, long cases, long requests) { this(problems, cases, requests, Map.of(), Set.of()); }
    }
    /** Whether no step calls the function or uses what it returns. */
    private static boolean onlyForRules(Scenario scenario, String function) {
        return lists(scenario, inputValues(scenario, ScenarioSetup.empty())).stream().noneMatch(list -> list.function().equals(function)) && flatten(scenario.run()).stream().noneMatch(block -> function.equals(block.function())
                || java.util.stream.Stream.concat(block.with().values().stream(), java.util.stream.Stream.of(block.repeat(), block.values(), block.orders(), block.allow(), block.blockedAfter(), block.blockedText())).anyMatch(text -> reads(text, function)));
    }
    private static boolean reads(String text, String function) { return text != null && TEMPLATE.matcher(hide(text)).results().anyMatch(match -> match.group(1).strip().startsWith(function + ".")); }
    private static boolean reads(Scenario.Rule rule, String function) {
        return rule.refuse() == null && (rule.value().stream().anyMatch(term -> term.call().equals(function) || reads(term.times(), function))
                || rule.with().values().stream().anyMatch(text -> reads(text, function)) || reads(rule.than(), function) || reads(rule.fee(), function));
    }

    /** Names of the optional functions this setup leaves out. */
    public static List<String> leftOut(Scenario scenario, ScenarioSetup setup) {
        List<String> names = scenario.functions().stream().filter(Scenario.Fn::optional).map(Scenario.Fn::name)
                .filter(name -> { ScenarioSetup.Passed passed = setup.functions().get(name); return passed == null || passed.functionId() == null || passed.functionId().isBlank(); }).toList();
        // Without any rule left nothing could be concluded: then what they give is needed after all.
        return names.isEmpty() || judgedWithoutRule(scenario) || scenario.rules().stream().anyMatch(rule -> names.stream().noneMatch(name -> reads(rule, name))) ? names : List.of();
    }

    /** Names something was chosen for that the scenario does not use any more. One renamed in the Library keeps its choice under both names: that one is answered. */
    public static List<String> noLongerAsked(Scenario scenario, ScenarioSetup setup) {
        return setup.functions().entrySet().stream().filter(each -> each.getValue().functionId() != null && !each.getValue().functionId().isBlank() && scenario.functions().stream().noneMatch(fn -> fn.name().equals(each.getKey()) || each.getValue().equals(setup.functions().get(fn.name()))))
                .map(Map.Entry::getKey).sorted().toList();
    }

    /** The scenario without the optional functions this setup leaves out, and without the rules that need them. */
    static Scenario used(Scenario scenario, ScenarioSetup setup) {
        List<String> out = leftOut(scenario, setup);
        return out.isEmpty() ? scenario : scenario.withFunctions(scenario.functions().stream().filter(fn -> !out.contains(fn.name())).toList())
                .withRules(scenario.rules().stream().filter(rule -> out.stream().noneMatch(name -> reads(rule, name))).toList());
    }

    /** What the user still has to do for a function nothing was chosen for. */
    private static String choose(Scenario.Fn fn) {
        return fn.params().isEmpty() && !fn.returns().isEmpty() ? "Choose where " + String.join(" and ", fn.returns()) + (fn.returns().size() == 1 ? " is" : " are") + " read (" + fn.name() + ")"
                : "Choose a flow for " + fn.name();
    }

    public Estimate estimate(Scenario whole, ScenarioSetup filled) {
        ScenarioSetup setup = filled == null ? ScenarioSetup.empty() : filled;
        Scenario scenario = used(whole, setup);
        List<String> out = new ArrayList<>(problems(whole));
        List<String> spare = leftOut(whole, setup), old = noLongerAsked(whole, setup);
        if (!spare.isEmpty() && !old.isEmpty()) out.add("Choose a flow for " + spare.getFirst() + ", or “Do not use”: the scenario does not ask for " + String.join(" and ", old) + " any more"); // renamed, probably: its rules would go unchecked
        Map<String, String> inputs = inputValues(scenario, setup);
        blocks(scenario.run(), 1, false, "", inputs, out);
        for (Scenario.Block block : flatten(scenario.run())) if (block.oneCase()) inOneCase(block, inputs, out);
        long combinations = countVary(scenario.run(), inputs, out);
        long mutationCases = 0, orderCases = 0;
        for (Scenario.Block block : flatten(scenario.run())) {
            if (block.kind() == Scenario.Block.Kind.MUTATE) {
                List<Cell> cells = chosen(block, setup);
                // Without a function there is nothing to change yet: that problem is named below.
                if (cells.isEmpty() && !cells(block.mutate(), setup).isEmpty()) out.add("Turn on at least one mutation");
                for (Cell cell : cells) mutationCases += mutationMultiplicity(cell, block.mutate(), setup);
            }
            if (block.repeat() != null) wholeNumber("Repeat " + block.repeat() + " must be a whole number from 1 to 200", block.repeat(), 1, 200, inputs, out);
            if (block.allow() != null) wholeNumber("How many calls " + (block.function() == null ? "at once" : "of " + block.function()) + " may be accepted (" + block.allow() + ") must be a whole number, 0 or more", block.allow(), 0, Integer.MAX_VALUE, inputs, out);
            if (block.together() && (long) number(block.repeat(), inputs) * block.blocks().size() > MAX_TOGETHER) out.add("At the same time allows at most 30 calls");
            if (block.kind() != Scenario.Block.Kind.ORDERS || mutation(scenario) != null) continue;
            int longest = longest(block, inputs);
            if (longest < 1) { out.add("Every order: longest must be between 1 and 6"); continue; }
            for (List<Integer> order : orders(scenario, block, longest)) if (++orderCases > MAX_CASES) break;
            if (orderCases == 0) out.add("Every order needs a value that no step gives");
        }
        long each = mutationCases > 0 ? mutationCases + 1 : Math.max(1, orderCases); // a normal run for every value
        long cases = saturatingMultiply(combinations, each);
        ToLongFunction<String> steps = function -> enabledSteps(function, setup), prepared = function -> { List<FlowStep> own = steps(function, setup); FlowStep decider = decider(function, setup); return Math.max(0, decider == null ? own.size() - 1 : own.indexOf(decider)); };
        long confirms = mutationCases > 0 ? combinations : cases > 1 ? 1 : 0, runs = cases + confirms; // one case once more in the end, when refusals are left to be checked
        long requests = overValues(scenario, inputs, combinations, values -> sent(scenario, setup, values, steps, prepared, cell -> mutationDelta(cell, mutation(scenario).mutate(), setup)))
                + saturatingMultiply(cases, valueReads(scenario, steps));
        Map<String, Long> deciding = new LinkedHashMap<>(); Set<String> again = new LinkedHashSet<>(), counted = new HashSet<>();
        List<String> notes = new ArrayList<>();
        if (observes(scenario)) notes.add("No rule: every case is shown as Observed");
        ProjectFunction reset = setup.before().isBlank() ? null : functions.apply(setup.before()).orElse(null);
        for (String function : flatten(scenario.run()).stream().map(Scenario.Block::function).filter(Objects::nonNull).distinct().toList()) {
            List<FlowStep> own = steps(function, setup); FlowStep decider = decider(function, setup);
            if (decider == null) continue;
            String guessed = guessed(function, setup, own, decider);
            if (!guessed.isEmpty()) notes.add(guessed);
            long times = overValues(scenario, inputs, combinations, values -> sent(scenario, setup, values, name -> name.equals(function) ? often(function, setup, decider) : 0, name -> 0,
                    cell -> function.equals(mutation(scenario).mutate()) ? more(cell, own, decider) : NOTHING_MORE));
            times += mutationCases > 0 ? overValues(scenario, inputs, combinations, values -> countCalls(scenario.run(), values, name -> name.equals(function) ? often(function, setup, decider) : 0, name -> 0)) : confirms * Math.ceilDiv(times, cases);
            if (counted.add(decider.id())) { // the same step also counts where it reads a value or puts things back
                times += saturatingMultiply(runs + 1, reset == null ? 0 : made.sends(reset, step -> step.id().equals(decider.id())));
                times += saturatingMultiply(runs, valueReads(scenario, name -> often(name, setup, decider)));
            }
            deciding.merge(decider.name(), times, Long::sum);
            if (sendsAgain(own, decider)) again.add(decider.name());
            if (flatten(scenario.run()).stream().anyMatch(block -> block.kind() == Scenario.Block.Kind.REPEAT && fromAnswer(block.repeat(), scenario, inputs))) again.add(decider.name());
        }
        for (String function : java.util.stream.Stream.concat(flatten(scenario.run()).stream().map(Scenario.Block::function).filter(Objects::nonNull), scenario.rules().stream().filter(rule -> rule.refuse() == null).flatMap(rule -> rule.value().stream()).map(Scenario.Term::call)).distinct().toList()) {
            Map<String, FlowDefinition> inner = new LinkedHashMap<>(); ProjectFunction behind = bound(function, setup); if (behind != null) made.flows(behind).forEach(one -> triggered(made.enabled(one), inner)); long more = inner.values().stream().flatMap(flow -> flow.steps().stream()).filter(FlowStep::enabled).count();
            if (more > 0) notes.add(function + " may send more than is counted here: its If/Then rules can run " + String.join(" and ", inner.values().stream().map(FlowDefinition::name).toList()) + ", " + more + " more request" + (more == 1 ? "" : "s") + " each time");
        }
        for (String function : scenario.rules().stream().filter(rule -> rule.refuse() == null).flatMap(rule -> rule.value().stream()).map(Scenario.Term::call).distinct().toList()) {
            FlowStep changes = decider(function, setup); if (changes == null || !changesState(changes)) continue;
            // before and after each case, twice before the first one, and once more at the end; while a late change is waited for, more often
            long looks = valueReads(scenario, name -> name.equals(function) ? 1 : 0) / 2, times = looks * 3 + (counted.contains(changes.id()) ? 0 : saturatingMultiply(runs, looks * 2));
            deciding.merge(changes.name(), times, Long::sum); again.add(changes.name());
            notes.add("Each look at a value of " + function + " sends " + changes.name() + ", which changes something: " + (looks * 3 + saturatingMultiply(runs, looks * 2)) + " times in this run, or more. Read the value with a function that only reads");
        }
        if (cases > MAX_CASES) out.add("Scenario makes more than " + MAX_CASES + " cases");
        if (!setup.before().isBlank()) {
            ProjectFunction before = functions.apply(setup.before()).orElse(null);
            FlowDefinition flow = before == null ? null : flow(before).orElse(null);
            String part = flow == null ? "" : partProblem(before, flows.apply(before.flowId()).orElse(flow), List.of());
            if (before == null) out.add("The function to run before each case was deleted; choose another, or Nothing");
            else if (!before.params().isEmpty()) out.add("Before each case: " + before.name() + " has parameters, so it cannot run there");
            else if (before.ofSteps()) { made.problems(before).forEach(problem -> out.add("Before each case: " + before.name() + ": " + problem)); requests += saturatingMultiply(cases + 1, made.sends(before, any -> true)); }
            else if (flow == null) out.add("Before each case: the flow of " + before.name() + " was deleted; choose another function, or Nothing");
            else if (!part.isEmpty()) out.add("Before each case: " + before.name() + ": " + part);
            else if (!flow.enabled() || flow.steps().stream().noneMatch(FlowStep::enabled)) out.add("Before each case: the flow of " + before.name() + " is off");
            else if (!unfilled(flow, java.util.stream.Stream.empty()).isEmpty()) out.add("Before each case: " + unfilled(unfilled(flow, java.util.stream.Stream.empty())));
            else requests += saturatingMultiply(cases + 1, flow.steps().stream().filter(FlowStep::enabled).count());
        }

        lists(scenario, inputs, out);
        for (LiveList list : lists(scenario, inputs)) {
            ListSource source = source(list, scenario, setup);
            if (!source.problem().isEmpty()) { out.add(source.problem()); continue; }
            FlowStep changes = decider(source.function()); if (changes != null && !changesState(changes)) changes = null;
            requests += made.sends(source.function(), any -> true); notes.add(list.shown() + " is read when the test runs, so it counts as one value here");
            String captured = asCaptured(source.function(), source.passed(), List.of()); if (!captured.isEmpty()) notes.add(list.shown() + " is read" + list.as().as() + " with " + captured + (list.as() == Scenario.Who.ME ? "" : ". Its values may not be theirs, so what breaks a rule with them is only a Check"));
            if (changes != null) { deciding.merge(changes.name(), 1L, Long::sum); notes.add("Reading " + list.shown() + " sends " + changes.name() + ", which changes something. Read the list with a function that only reads"); }
        }
        for (Scenario.Fn fn : scenario.functions()) {
            ScenarioSetup.Passed passed = setup.functions().get(fn.name());
            if (passed == null || passed.functionId() == null || passed.functionId().isBlank()) {
                out.add(choose(fn)); continue;
            }
            ProjectFunction project = functions.apply(passed.functionId()).orElse(null);
            if (project == null) { out.add("Choose another flow for " + fn.name() + ": its function was deleted"); continue; }
            if (project.ofSteps()) { ofSteps(scenario, fn, project, passed, out); continue; }
            FlowDefinition source = flows.apply(project.flowId()).orElse(null);
            if (source == null) { out.add("Choose another flow for " + fn.name() + ": its flow was deleted"); continue; }
            FlowDefinition flow = project.of(source);
            String part = partProblem(project, source, fn.params().stream().map(param -> project.params().get(passed.name(param))).toList());
            if (!part.isEmpty()) { out.add(fn.name() + ": " + part); if (!project.partProblem(source).isEmpty()) continue; }
            if (!flow.enabled()) out.add(fn.name() + ": flow is disabled");
            if (flow.steps().stream().noneMatch(FlowStep::enabled)) out.add(fn.name() + ": flow has no enabled steps");
            for (String param : fn.params()) if (!project.params().containsKey(passed.name(param)))
                out.add("Choose where " + param + " goes (" + fn.name() + ")");
            for (String result : fn.returns()) if (!project.returns().containsKey(passed.name(result)))
                out.add("Choose where " + result + " is read (" + fn.name() + ")");
            Set<String> on = flow.steps().stream().filter(FlowStep::enabled).map(FlowStep::id).collect(java.util.stream.Collectors.toSet());
            if (!project.decides().isEmpty() && !on.contains(project.decides())) out.add(fn.name() + ": its “Step that decides” is no longer sent; choose another in the function");
            List<String> unfilled = unfilled(flow, fn.params().stream().map(param -> project.params().get(passed.name(param))));
            if (!unfilled.isEmpty() && part.isEmpty()) out.add(fn.name() + ": " + unfilled(unfilled));
            fn.params().forEach(param -> slotProblem(fn, param, project.params().get(passed.name(param)), on, out));
            for (String param : fn.params()) { String gone = placeProblem(source, param, project.params().get(passed.name(param))); if (!gone.isEmpty()) out.add(fn.name() + ": " + gone); }
            fn.returns().forEach(result -> slotProblem(fn, result, project.returns().get(passed.name(result)), on, out));
        }
        asCaptured(scenario, setup, notes); waits(scenario, setup, inputs, combinations, valueReadsOnly(scenario, setup), cases, notes);
        calculations(scenario, inputs, out);
        numbers(scenario, inputs, out);
        for (Scenario.Block block : flatten(scenario.run())) if (block.mustAccept()) for (String text : block.with().values()) // else every case ends without a verdict, after everything was sent
            for (String name : TEMPLATE.matcher(text).results().map(match -> match.group(1).strip()).toList())
                if (inputs.containsKey(name) && inputs.get(name).isBlank()) out.add("Fill in " + name + ": " + block.shown() + " must be accepted with it");
        Scenario asked = asked(scenario, setup); boolean other = usesOther(asked);
        if (other && setup.other().isBlank()) out.add("Choose who the other person is");
        if (other && people(asked).contains(Scenario.Who.ME) && !setup.me().isBlank() && setup.me().equals(setup.other())) out.add("Me and the other person must be different");
        people(asked, setup, out);
        long one = Math.ceilDiv(requests, Math.max(1, cases)); boolean many = longLists(scenario, inputs);
        if (rechecks(scenario, setup) && !observes(scenario)) notes.add("A case that breaks a rule is run once more: up to " + saturatingMultiply(Math.min(ScenarioRunner.MAX_AGAIN, cases), one) + " more requests if rules break");
        if (mutationCases == 0 && many) notes.add("After every " + LONG_LIST + " cases, when something was refused or failed, one case that was accepted is run once more: up to " + saturatingMultiply((cases - 1) / LONG_LIST, one) + " more requests. When it is refused by then, the run stops");
        if (mutationCases == 0 && cases > 1) { long once = one; notes.add("When something was refused or failed, one accepted case is run once more at the end to see whether that counts: up to " + once + " more request" + (once == 1 ? "" : "s") + (observes(scenario) ? "" : ". It may be one that was accepted against a rule")); }
        return new Estimate(distinct(out), Math.min(cases, Long.MAX_VALUE), Math.min(requests, Long.MAX_VALUE), java.util.Collections.unmodifiableMap(deciding), again, List.copyOf(notes));
    }

    /** Which of several changing steps is taken as the one that decides when nobody chose one, or blank. */
    private String guessed(String function, ScenarioSetup setup, List<FlowStep> steps, FlowStep decider) {
        long changing = steps.stream().filter(ScenarioPlanner::changesState).count();
        ProjectFunction whole = functions.apply(setup.functions().get(function).functionId()).orElseThrow(), project = made.decidingFlow(whole);
        if (whole.ofSteps()) {
            List<String> calls = FunctionSteps.flatten(whole.steps().run()).stream().filter(step -> step.kind() == FunctionSteps.Kind.CALL && functions.apply(step.call()).map(made::changes).orElse(false)).map(FunctionSteps.Step::name).toList();
            if (calls.size() > 1 && !made.deciding(whole).decides()) return function + ": " + String.join(", ", calls) + " change something, and nobody said which one counts. Corestra goes by the answer of the last one, " + calls.getLast() + ". If another one counts, choose “Its answer decides” on it in the function";
        }
        return changing < 2 || project.decides().equals(decider.id()) ? "" : function + ": " + changing + " steps change something, and nobody said which one counts. Corestra goes by the answer of the last one, "
                + label(flow(project).orElseThrow(), decider) + ". If another one counts, choose it as “Step that decides” in the function";
    }

    private static void people(Scenario scenario, ScenarioSetup setup, List<String> out) {
        Set<String> declared = new HashSet<>();
        for (Scenario.Person person : scenario.people()) {
            if (person.name().isBlank()) out.add("A person of the scenario has no name");
            else if (!Scenario.Who.of(person.name()).named()) out.add("A person cannot be called “" + person.name() + "”: that name is taken by " + Scenario.Who.of(person.name()).shown());
            else if (!declared.add(person.name())) out.add("Two people are called “" + person.name() + "”");
        }
        List<Scenario.Who> used = people(scenario);
        for (Scenario.Who who : used) if (who.named()) {
            if (!declared.contains(who.name())) out.add("“" + who + "” is used, but the scenario has no such person");
            else if (setup.person(who).isBlank()) out.add("Choose who " + who + " is");
        }
        for (int i = 0; i < used.size(); i++) for (int k = i + 1; k < used.size(); k++) {
            Scenario.Who one = used.get(i), two = used.get(k);
            if ((one.named() || two.named()) && !setup.person(one).isBlank() && setup.person(one).equals(setup.person(two)))
                out.add((one == Scenario.Who.ME ? "Me" : one.shown()) + " and " + two.shown() + " must be different");
        }
    }

    private static final Pattern ALMOST_LIVE = Pattern.compile("each\\(\\s*[^.\\n]+\\..*\\)");

    /** The lists a run has to read first: those of every For each value, written there or in an input it takes its values from. */
    static List<LiveList> lists(Scenario scenario, Map<String, String> inputs) {
        return flatten(scenario.run()).stream().filter(block -> block.vary() != null).flatMap(block -> lists(block, inputs).stream()).distinct().toList();
    }
    static List<LiveList> lists(Scenario.Block block, Map<String, String> inputs) {
        List<LiveList> found = new ArrayList<>(LiveList.all(block.values()));
        if (hasTemplate(block.values())) for (String name : names(unquoted(block.values()))) found.addAll(LiveList.all(inputs.get(name)));
        return found;
    }

    /** What a call sends as captured because nobody gives it a value ({@code given} = the names the scenario gives): "user as captured, alice"; blank = nothing. */
    String asCaptured(ProjectFunction project, ScenarioSetup.Passed passed, java.util.Collection<String> given) {
        return project == null ? "" : flow(project).map(flow -> FunctionSlots.sentAsCaptured(flow, project, given.stream().map(passed::name).collect(java.util.stream.Collectors.toSet()))).orElse("");
    }
    /** Every function of the scenario that sends something nobody gives it, once per person and wording. */
    private void asCaptured(Scenario scenario, ScenarioSetup setup, List<String> notes) {
        java.util.function.BiFunction<String, java.util.Collection<String>, String> sends = (name, given) -> { ScenarioSetup.Passed passed = setup.functions().get(name); return passed == null || passed.functionId() == null ? "" : asCaptured(functions.apply(passed.functionId()).orElse(null), passed, given); };
        LinkedHashSet<String> found = new LinkedHashSet<>();
        for (Scenario.Block block : flatten(scenario.run())) if (block.function() != null) { String what = sends.apply(block.function(), block.with().keySet()); if (!what.isEmpty()) found.add(sentAs(block.function(), block.as() == null ? Scenario.Who.ME : block.as(), what)); }
        for (Scenario.Rule rule : scenario.rules()) if (rule.refuse() == null) for (Scenario.Term term : rule.value()) { String what = sends.apply(term.call(), rule.with().keySet()); if (!what.isEmpty()) found.add(sentAs(term.call(), rule.person(term), what)); }
        notes.addAll(found);
    }
    static String sentAs(String function, Scenario.Who who, String what) { return function + who.as() + " is sent with " + what + ", because the scenario gives no value for it"; }
    /** What is wrong with where such lists stand and how they are written. */
    private static void lists(Scenario scenario, Map<String, String> inputs, List<String> out) {
        Set<String> live = new LinkedHashSet<>(); List<String> texts = new ArrayList<>();
        inputs.forEach((name, value) -> { if (LiveList.in(value)) live.add(name); });
        for (Scenario.Block block : flatten(scenario.run())) {
            if (block.vary() != null) {
                List<String> plain = names(unquoted(block.values()));
                if (block.varied().size() > 1 && (LiveList.in(block.values()) || plain.stream().anyMatch(live::contains))) out.add("“For each " + block.vary() + "” takes its values " + block.varied().size() + " at a time, which only works with typed values, not with a list from a function");
                java.util.stream.Stream.concat(java.util.stream.Stream.of(block.values()), plain.stream().map(name -> inputs.getOrDefault(name, ""))).filter(list -> list.contains("each(")).flatMap(list -> splitValues(list).stream()).map(String::strip)
                        .filter(item -> ALMOST_LIVE.matcher(item).matches() && LiveList.of(item) == null).forEach(item -> out.add("“" + item + "” cannot be read. Write each(function.result), each(function.result as other) or each(function.result up to 200), or put it in quotes if that text is meant"));
                List<String> quoted = new ArrayList<>(names(hide(block.values()))); plain.forEach(quoted::remove); quoted.forEach(name -> texts.add("{{" + name + "}}"));
            }
            texts.addAll(block.with().values()); java.util.stream.Stream.of(block.repeat(), block.orders(), block.allow(), block.blockedAfter(), block.blockedText()).filter(Objects::nonNull).forEach(texts::add);
        }
        for (Scenario.Rule rule : scenario.rules()) if (rule.refuse() == null) { texts.addAll(rule.with().values()); texts.add(rule.than()); texts.add(rule.fee()); rule.value().forEach(term -> texts.add(term.times())); }
        live.stream().filter(name -> texts.stream().anyMatch(text -> holds(text, name))).forEach(name -> out.add("“" + name + "” is a list from a function, so only a For each value can take its values from it"));
    }

    /** Where a list is read: the scenario's own function as the test binds it, else the function of the project with this name; {@code problem} blank = it can be read. */
    record ListSource(ProjectFunction function, ScenarioSetup.Passed passed, String problem) { }
    ListSource source(LiveList list, Scenario scenario, ScenarioSetup setup) {
        Scenario.Fn own = scenario.function(list.function()); ScenarioSetup.Passed passed = own == null ? null : setup.functions().get(own.name()); ProjectFunction project; String problem = "";
        if (own != null) {
            project = passed == null || passed.functionId() == null || passed.functionId().isBlank() ? null : functions.apply(passed.functionId()).orElse(null);
            if (project == null) problem = passed == null || passed.functionId() == null || passed.functionId().isBlank() ? choose(own) : "Choose another flow for " + own.name() + ": its function was deleted";
        } else {
            List<ProjectFunction> same = all.get().stream().filter(function -> function.name().equals(list.function())).toList();
            project = same.size() == 1 ? same.getFirst() : null;
            if (project == null) problem = list.shown() + " cannot be read: " + (same.isEmpty() ? "there is no function " + list.function() : same.size() + " functions are called " + list.function() + ", so give one of them another name"); else passed = new ScenarioSetup.Passed(project.id(), Map.of());
        }
        if (project != null) {
            if (project.ofSteps()) {
                List<String> wrong = made.problems(project);
                problem = !project.returns().containsKey(passed.name(list.result())) ? list.function() + " has no result " + list.result() : !project.params().isEmpty() ? list.function() + " needs " + String.join(", ", project.params().keySet()) + ", and a list gives it nothing" : wrong.isEmpty() ? "" : wrong.getFirst();
            } else {
            FlowDefinition source = flows.apply(project.flowId()).orElse(null), flow = source == null ? null : project.of(source);
            String part = source == null ? "" : partProblem(project, source, List.of()); List<String> needs = flow == null ? List.of() : unfilled(flow, java.util.stream.Stream.empty());
            problem = !project.returns().containsKey(passed.name(list.result())) ? list.function() + " has no result " + list.result() + ". Choose where it is read, in the function"
                    : flow == null ? "the flow of " + list.function() + " was deleted" : !part.isEmpty() ? part : !flow.enabled() || flow.steps().stream().noneMatch(FlowStep::enabled) ? "the flow of " + list.function() + " is off" : needs.isEmpty() ? "" : unfilled(needs);
            }
            if (!problem.isEmpty()) problem = list.shown() + " cannot be read: " + problem;
        }
        if (problem.isEmpty() && list.as().named() && scenario.people().stream().noneMatch(person -> person.name().equals(list.as().name()))) problem = "“" + list.as() + "” is used, but the scenario has no such person";
        else if (problem.isEmpty() && list.as() != Scenario.Who.ME && setup.person(list.as()).isBlank()) problem = "Choose who " + list.as().shown() + " is";
        return new ListSource(project, passed, problem);
    }

    /** The scenario and its settings with the lists that were read written where they are asked for. */
    record Filled(Scenario scenario, ScenarioSetup setup) { }
    static Filled filled(Scenario scenario, ScenarioSetup setup, Map<String, List<String>> lists) {
        if (lists.isEmpty()) return new Filled(scenario, setup);
        Map<String, String> inputs = new LinkedHashMap<>(setup.inputs()), items = new HashMap<>();
        lists.forEach((list, values) -> items.put(list, values.stream().map(ScenarioPlanner::asReadItem).collect(java.util.stream.Collectors.joining(", "))));
        inputValues(scenario, setup).forEach((name, value) -> { if (LiveList.in(value)) inputs.put(name, filled(value, items)); });
        return new Filled(scenario.withRun(filled(scenario.run(), items)), setup.withInputs(inputs));
    }
    private static List<Scenario.Block> filled(List<Scenario.Block> blocks, Map<String, String> items) {
        return blocks.stream().map(block -> (LiveList.in(block.values()) ? block.withValues(filled(block.values(), items)) : block).withBlocks(filled(block.blocks(), items))).toList();
    }
    private static String filled(String list, Map<String, String> items) {
        return splitValues(list).stream().map(part -> { LiveList live = LiveList.of(part); return live == null ? part : items.getOrDefault(live.text(), part); }).collect(java.util.stream.Collectors.joining(","));
    }

    /** The scenario with the values of the test as its defaults: who it needs may hang on a list the test reads. */
    public static Scenario asked(Scenario scenario, ScenarioSetup setup) {
        return scenario.withInputs(scenario.inputs().stream().map(input -> new Scenario.Input(input.name(), setup.inputs().getOrDefault(input.name(), input.value()), input.about())).toList());
    }

    /** Everybody the scenario sends as or reads a value of: me and the other person first, then its own people as it lists them. Never empty. */
    public static List<Scenario.Who> people(Scenario scenario) { return people(scenario, true); }
    /** @param lists also who only reads a list */
    static List<Scenario.Who> people(Scenario scenario, boolean lists) {
        LinkedHashSet<Scenario.Who> used = new LinkedHashSet<>();
        for (Scenario.Block block : flatten(scenario.run())) if (block.function() != null) used.add(block.as() == null ? Scenario.Who.ME : block.as());
        if (lists) lists(scenario, inputValues(scenario, ScenarioSetup.empty())).forEach(list -> used.add(list.as()));
        for (Scenario.Rule rule : scenario.rules()) {
            if (rule.refuse() != null) used.add(rule.refuse());
            rule.value().forEach(term -> used.add(rule.person(term)));
        }
        if (sendsAsOther(scenario)) used.add(Scenario.Who.OTHER);
        List<Scenario.Who> out = new ArrayList<>();
        for (Scenario.Who who : List.of(Scenario.Who.ME, Scenario.Who.OTHER)) if (used.remove(who)) out.add(who);
        for (Scenario.Person person : scenario.people()) if (used.remove(Scenario.Who.of(person.name()))) out.add(Scenario.Who.of(person.name()));
        out.addAll(used);
        return out.isEmpty() ? List.of(Scenario.Who.ME) : List.copyOf(out);
    }

    /** A rate or limit that is still open would leave every case without a verdict, after everything was sent. */
    private static void numbers(Scenario scenario, Map<String, String> inputs, List<String> out) {
        for (Scenario.Rule rule : scenario.rules()) if (rule.refuse() == null) {
            for (Scenario.Term term : rule.value()) numbers(term.times(), "multiplies with it", inputs, out);
            if (rule.must().text()) {
                for (String name : TEMPLATE.matcher(rule.than()).results().map(match -> match.group(1).strip()).toList())
                    if (inputs.containsKey(name) && inputs.get(name).isBlank()) out.add("Fill in " + name + ": a rule compares with it");
            } else if (!rule.againstNormal()) numbers(rule.than(), "compares with it", inputs, out);
            numbers(rule.fee(), "takes it as the fee", inputs, out);
        }
    }
    private static void numbers(String text, String use, Map<String, String> inputs, List<String> out) {
        if (Calculation.is(text)) return; // it says itself what it cannot use
        for (String name : TEMPLATE.matcher(text).results().map(match -> match.group(1).strip()).toList()) {
            String value = inputs.get(name);
            if (value != null && value.isBlank()) out.add("Fill in " + name + ": a rule " + use);
            else if (value != null && !inputs.containsKey(Calculation.INPUT + name) && ScenarioRunner.number(value) == null) out.add(name + " must be one number, because a rule " + use);
        }
    }

    /** What was chosen for a function of the scenario, or null. */
    private ProjectFunction bound(String function, ScenarioSetup setup) { ScenarioSetup.Passed passed = setup.functions().get(function); return passed == null || passed.functionId() == null ? null : functions.apply(passed.functionId()).orElse(null); }

    /** The enabled steps of the flow behind {@code function}, with what they share; of a function made of steps, those of the call that decides. Empty while it is not bound. */
    List<FlowStep> steps(String function, ScenarioSetup setup) {
        ProjectFunction project = bound(function, setup), deciding = project == null ? null : made.decidingFlow(project);
        return deciding == null ? List.of() : made.enabled(deciding);
    }
    /** How often one call of it sends this step at most. */
    private long often(String function, ScenarioSetup setup, FlowStep step) { ProjectFunction project = bound(function, setup); return project == null ? 0 : made.sends(project, each -> each.id().equals(step.id())); }

    /** What is wrong with the choice of a function made of steps. */
    private void ofSteps(Scenario scenario, Scenario.Fn fn, ProjectFunction project, ScenarioSetup.Passed passed, List<String> out) {
        made.problems(project).forEach(problem -> out.add(fn.name() + ": " + problem));
        for (String param : fn.params()) if (!project.params().containsKey(passed.name(param))) out.add(fn.name() + ": " + project.name() + " does not take " + param + ". Add it to the function, or choose another one");
        for (String result : fn.returns()) if (!project.returns().containsKey(passed.name(result))) out.add(fn.name() + ": " + project.name() + " does not give " + result + ". Add it to the function, or choose another one");
        for (String param : project.params().keySet()) if (fn.params().stream().noneMatch(mine -> passed.name(mine).equals(param))) out.add(fn.name() + ": " + project.name() + " needs " + param + ", and the scenario has no such parameter");
        for (Scenario.Block block : flatten(scenario.run())) {
            if (!fn.name().equals(block.function())) { if (block.together() && flatten(block.blocks()).stream().anyMatch(each -> fn.name().equals(each.function()))) out.add(project.name() + " is made of steps, so it cannot be called “At the same time”. Call the function that counts there instead"); continue; }
            if (block.kind() == Scenario.Block.Kind.MUTATE) out.add(project.name() + " is made of steps, and “Change the flow” needs a function made of a flow");
            for (String param : fn.params()) if (!block.with().containsKey(param)) out.add(block.shown() + " gives " + param + " no value, and " + project.name() + " needs one");
        }
        for (Scenario.Rule rule : scenario.rules()) if (rule.refuse() == null && rule.value().stream().anyMatch(term -> term.call().equals(fn.name())))
            for (String param : fn.params()) if (!rule.with().containsKey(param)) out.add("A rule reads " + fn.name() + " without " + param + ", and " + project.name() + " needs one");
    }

    /** Says how long the functions of steps wait on purpose. */
    private void waits(Scenario scenario, ScenarioSetup setup, Map<String, String> inputs, long combinations, long reading, long cases, List<String> notes) {
        ToLongFunction<String> waits = name -> { ProjectFunction project = bound(name, setup); return project == null ? 0 : made.waits(project); };
        ProjectFunction before = setup.before().isBlank() ? null : functions.apply(setup.before()).orElse(null);
        long all = overValues(scenario, inputs, combinations, values -> sent(scenario, setup, values, waits, name -> 0, cell -> NOTHING_MORE)) + saturatingMultiply(cases, reading) + (before == null ? 0 : saturatingMultiply(cases + 1, made.waits(before)));
        if (all > 0) notes.add("The functions made of steps wait up to " + (all < 120 ? all + " s" : Math.ceilDiv(all, 60) + " min") + " in this run, on top of what the server needs");
    }
    private long valueReadsOnly(Scenario scenario, ScenarioSetup setup) { return valueReads(scenario, name -> { ProjectFunction project = bound(name, setup); return project == null ? 0 : made.waits(project); }); }

    /** The step whose answer counts: the one chosen for the function, else the last step that changes something; null when all only read. */
    FlowStep decider(String function, ScenarioSetup setup) {
        ProjectFunction project = bound(function, setup); return project == null ? null : decider(project);
    }
    FlowStep decider(ProjectFunction project) {
        ProjectFunction deciding = made.decidingFlow(project); if (deciding == null) return null;
        List<FlowStep> steps = made.enabled(deciding); return steps.stream().filter(step -> step.id().equals(deciding.decides())).findFirst().orElseGet(() -> decider(steps));
    }
    public static FlowStep decider(List<FlowStep> steps) { return steps.stream().filter(ScenarioPlanner::changesState).reduce((first, second) -> second).orElse(null); }

    /** Adds the flows that If/Then rules of these steps can run, and those that these run. */
    private void triggered(List<FlowStep> steps, Map<String, FlowDefinition> found) {
        for (FlowStep step : steps) if (step.enabled()) for (var rule : step.conditionActionRules()) if (rule.enabled()) for (var action : rule.actions())
            if (action.enabled() && action.type() == dev.nquangit.corestra.flow.control.StepActionType.TRIGGER_FLOW)
                flows.apply(action.parameters().getOrDefault("flowId", "").strip()).ifPresent(flow -> { FlowDefinition whole = FlowStepEffective.materialize(flow); if (found.putIfAbsent(flow.id(), whole) == null) triggered(whole.steps(), found); });
    }

    /** Whether an If/Then rule may send {@code decider} once more. */
    private static boolean sendsAgain(List<FlowStep> steps, FlowStep decider) {
        for (FlowStep step : steps.subList(steps.indexOf(decider), steps.size())) for (var rule : step.conditionActionRules()) if (rule.enabled()) for (var action : rule.actions())
            if (action.enabled() && (action.type() == dev.nquangit.corestra.flow.control.StepActionType.RETRY_FLOW_FROM_START
                    || step == decider && action.type() == dev.nquangit.corestra.flow.control.StepActionType.RETRY_CURRENT_STEP)) return true;
        return false;
    }

    private static boolean fromAnswer(String repeat, Scenario scenario, Map<String, String> inputs) {
        Set<String> tried = varies(scenario);
        return TEMPLATE.matcher(repeat).results().map(match -> match.group(1).strip()).anyMatch(name -> !inputs.containsKey(name) && !tried.contains(name));
    }

    /** {@code count} for every set of tried values, added up; how often a block repeats may depend on them. */
    private static long overValues(Scenario scenario, Map<String, String> inputs, long combinations, ToLongFunction<Map<String, String>> count) {
        List<Scenario.Block> repeats = flatten(scenario.run()).stream().filter(block -> block.repeat() != null || block.oneCase()).toList();
        if (combinations > MAX_CASES || repeats.stream().flatMap(block -> names(block.oneCase() ? hide(block.values()) : block.repeat()).stream()).allMatch(inputs::containsKey)) return saturatingMultiply(combinations, count.applyAsLong(inputs));
        Map<List<Integer>, Long> known = new HashMap<>(); long total = 0;
        try {
            for (Map<String, String> values : ScenarioRunner.combinations(ScenarioRunner.varies(scenario.run()), inputs))
                total += known.computeIfAbsent(repeats.stream().map(block -> rounds(block, values)).toList(), same -> count.applyAsLong(values));
            return total;
        } catch (IllegalArgumentException unreadable) { return saturatingMultiply(combinations, count.applyAsLong(inputs)); } // countVary says why
    }

    private static final long[] NOTHING_MORE = {0, 0};

    /** How much more often than in an unchanged run the deciding step is sent in the case of one cell: once, and with every changed call. */
    private static long[] more(Cell cell, List<FlowStep> steps, FlowStep decider) {
        boolean same = cell.stepId().equals(decider.id());
        return switch (cell.change()) {
            case SKIP -> new long[]{0, same ? -1 : 0};
            case REPEAT, AGAIN_LATER -> new long[]{0, same ? 1 : 0};
            case BORROW -> new long[]{same || steps.stream().map(FlowStep::id).filter(id -> id.equals(cell.stepId()) || id.equals(decider.id())).findFirst().orElse("").equals(decider.id()) ? 1 : 0, same ? -1 : 0};
            case SWAP, OTHER_PERSON -> NOTHING_MORE;
        };
    }

    private List<Cell> chosen(Scenario.Block mutate, ScenarioSetup setup) { return cells(mutate.mutate(), setup).stream().filter(Cell::on).filter(cell -> mutate.changes().contains(cell.change())).toList(); }

    /**
     * What all cases of one set of values send together, value reads aside.
     *
     * @param perCall what one call of a function counts for
     * @param shared  what of that is only sent once when calls at once are prepared once
     * @param more    what the case of a cell sends more than the unchanged flow: once, and with every changed call
     */
    private long sent(Scenario scenario, ScenarioSetup setup, Map<String, String> inputs, ToLongFunction<String> perCall, ToLongFunction<String> shared, java.util.function.Function<Cell, long[]> more) {
        long base = countCalls(scenario.run(), inputs, perCall, shared), total = base;
        Scenario.Block mutate = mutation(scenario);
        if (mutate != null) {
            long changed = changedCalls(scenario.run(), inputs);
            for (Cell cell : chosen(mutate, setup)) { long[] extra = more.apply(cell); total += mutationMultiplicity(cell, mutate.mutate(), setup) * (base + extra[0] + changed * extra[1]); }
            return total;
        }
        for (Scenario.Block block : flatten(scenario.run())) {
            int longest = block.kind() == Scenario.Block.Kind.ORDERS ? longest(block, inputs) : 0;
            if (longest < 1) continue;
            long[] each = block.blocks().stream().mapToLong(child -> countCalls(List.of(child), inputs, perCall, shared)).toArray(); int cases = 0; total = 0;
            for (List<Integer> order : orders(scenario, block, longest)) {
                if (++cases > MAX_CASES) break;
                total += base; for (int index : order) total += each[index];
            }
        }
        return total;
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
        if (project == null || project.ofSteps()) return List.of();
        FlowDefinition found = flow(project).orElse(null);
        if (found == null) return List.of();
        FlowDefinition flow = FlowStepEffective.materialize(found);
        List<FlowStep> enabled = flow.steps().stream().filter(FlowStep::enabled).toList();
        List<Cell> result = new ArrayList<>();
        for (int i = 0; i < enabled.size(); i++) {
            FlowStep step = enabled.get(i);
            String label = label(flow, step);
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
    /** The flow as {@code function} runs it: its other steps are off. */
    Optional<FlowDefinition> flow(ProjectFunction function) { return function.ofSteps() ? Optional.empty() : flows.apply(function.flowId()).map(function::of); }
    boolean manual(String flowId) { return manual.test(flowId); }

    static Map<String, String> inputValues(Scenario scenario, ScenarioSetup setup) {
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        scenario.inputs().forEach(input -> {
            String value = setup.inputs().getOrDefault(input.name(), input.value());
            values.put(input.name(), value);
            if (Calculation.is(value)) values.put(Calculation.INPUT + input.name(), "");
        });
        return values;
    }

    /** The longest sequence of a Try orders block, or 0 when it is not a whole number from 1 to 6. */
    static int longest(Scenario.Block block, Map<String, String> inputs) {
        int value = number(block.orders(), inputs);
        return value > MAX_ORDER ? 0 : Math.max(0, value);
    }

    /** A whole number text with inputs filled in; -1 when it is not one (yet). */
    private static int number(String text, Map<String, String> inputs) {
        try { String said = render(text, inputs).strip(); return said.length() > 200 ? -1 : new BigDecimal(said).intValueExact(); } // thousands of digits take seconds to read
        catch (IllegalArgumentException | ArithmeticException unknown) { return -1; }
    }

    /** Says {@code problem} when the inputs of a test make the text something else; a number that a case or an answer gives is looked at then. */
    private static void wholeNumber(String problem, String text, int least, int most, Map<String, String> inputs, List<String> out) {
        String value;
        try { value = render(text, inputs).strip(); } catch (IllegalArgumentException open) { return; }
        int number = whole(value);
        if (hasTemplate(text) && (number < least || number > most)) out.add(problem + ", but it is " + (value.isEmpty() ? "blank" : "“" + value + "”"));
    }

    /**
     * Every sequence of 1 to {@code longest} blocks inside {@code block} (indexes, each usable again), shortest first and made
     * one at a time. A block that needs a result only its siblings give is used after one of them, never before.
     */
    static Iterable<List<Integer>> orders(Scenario scenario, Scenario.Block block, int longest) {
        List<Scenario.Block> blocks = block.blocks();
        Set<String> before = new HashSet<>();
        resultsBefore(scenario, scenario.run(), block, before);
        List<Set<String>> gives = new ArrayList<>(), needs = new ArrayList<>();
        Set<String> siblings = new HashSet<>();
        for (Scenario.Block child : blocks) {
            Set<String> given = new HashSet<>(), needed = new HashSet<>();
            walk(scenario, List.of(child), given, needed);
            gives.add(given); needs.add(needed); siblings.addAll(given);
        }
        needs.forEach(needed -> { needed.retainAll(siblings); needed.removeAll(before); });
        return () -> new java.util.Iterator<>() {
            private final List<Integer> order = new ArrayList<>();
            private int length = 1;
            private List<Integer> next = find(0);

            /** The next sequence of this length whose last open place starts at {@code from}; then longer ones. */
            private List<Integer> find(int from) {
                while (length <= longest) {
                    while (true) {
                        int index = from;
                        while (index < blocks.size() && !ready(index)) index++;
                        if (index < blocks.size()) {
                            order.add(index);
                            if (order.size() == length) return List.copyOf(order);
                            from = 0;
                        } else if (order.isEmpty()) break;
                        else from = order.removeLast() + 1;
                    }
                    length++; from = 0;
                }
                return null;
            }
            private boolean ready(int index) {
                return needs.get(index).stream().allMatch(name -> order.stream().anyMatch(done -> gives.get(done).contains(name)));
            }
            @Override public boolean hasNext() { return next != null; }
            @Override public List<Integer> next() {
                if (next == null) throw new java.util.NoSuchElementException();
                List<Integer> result = next;
                next = find(order.removeLast() + 1);
                return result;
            }
        };
    }

    /** Results available when {@code target} starts; true once it was reached. */
    private static boolean resultsBefore(Scenario scenario, List<Scenario.Block> blocks, Scenario.Block target, Set<String> out) {
        for (Scenario.Block block : blocks) {
            if (block == target) return true;
            walk(scenario, block.blocks().isEmpty() ? List.of(block) : List.of(), out, new HashSet<>());
            if (resultsBefore(scenario, block.blocks(), target, out)) return true;
        }
        return false;
    }

    /** Collects what the blocks give and what they need from outside, in running order. */
    private static void walk(Scenario scenario, List<Scenario.Block> blocks, Set<String> gives, Set<String> needs) {
        for (Scenario.Block block : blocks) {
            List<String> texts = new ArrayList<>(block.with().values());
            if (block.repeat() != null) texts.add(block.repeat());
            for (String text : texts) TEMPLATE.matcher(text).results().map(match -> match.group(1).strip())
                    .filter(name -> !gives.contains(name)).forEach(needs::add);
            Scenario.Fn fn = block.call() == null ? null : scenario.function(block.call());
            if (fn != null) fn.returns().forEach(result -> gives.add(block.result() + "." + result));
            walk(scenario, block.blocks(), gives, needs);
        }
    }

    static List<String> values(String source, Map<String, String> context) { return items(source, context).stream().map(Item::value).toList(); }

    /** "12 values", or why the list cannot be read; blank while it depends on an input. */
    public static String valuesHint(String source) {
        String odd = splitValues(source).stream().map(ScenarioPlanner::calculation).filter(line -> !line.isEmpty()).findFirst().orElse("");
        if (hasTemplate(unquoted(source)) || LiveList.in(source)) return odd;
        try { int count = items(source, Map.of()).size(); return String.format(java.util.Locale.ROOT, "%,d", count) + (count == 1 ? " value" : " values"); }
        catch (IllegalArgumentException problem) { return problem.getMessage(); }
    }

    /** The same for values that belong together: "2 rows", or the line that has too few. */
    public static String valuesHint(String source, int together) {
        if (together < 2 || hasTemplate(unquoted(source)) || LiveList.in(source)) return valuesHint(source);
        try { int rows = tuples(java.util.Collections.nCopies(together, "value"), source, Map.of()).size(); return String.format(java.util.Locale.ROOT, "%,d", rows) + (rows == 1 ? " row of " : " rows of ") + together + " values"; }
        catch (IllegalArgumentException problem) { return problem.getMessage(); }
    }
    /** Whether a hint counts values and does not name a problem. */
    public static boolean counts(String hint) { return hint.matches("[\\d,]+ (?:values?|rows?)(?: .*)?"); }

    /** One value to try; {@code text} = it was in quotes, so {@code "null"} is sent as that text and {@code "5"} not as a number. */
    record Item(String value, boolean text, Map<String, String> marks) {
        Item(String value, boolean text) { this(value, text, Map.of()); }
        Item(String value) { this(value, false); }
        /** A number Corestra wrote itself: its dot starts the decimals. */
        static Item number(BigDecimal value) { return new Item(plain(value), false, Map.of(Calculation.DOTS, "false")); }
        static Item calculated(String text, Map<String, String> context) {
            try { Calculation.Made made = Calculation.of(text, context); return new Item(plain(made.value()), false, Map.of(Calculation.DOTS, "false", Calculation.HOW, made.how())); }
            catch (Calculation.Bad bad) { return new Item(text, true, Map.of(Calculation.BAD, bad.getMessage())); }
        }
    }

    /**
     * The values of a list, as many at a time as there are {@code names}. Each written line has to come out even on its own, so that one
     * value left out does not shift all that come after it.
     */
    static List<List<Item>> tuples(List<String> names, String list, Map<String, String> context) {
        String source = hide(list); int width = names.size(); List<Item> all = items(source, context); List<List<Item>> result = new ArrayList<>();
        if (width > 1) {
            String each = " values, and each case needs " + width + ": " + String.join(", ", names);
            for (String line : split(source, true).stream().flatMap(line -> hasTemplate(unquoted(line)) && splitValues(line).stream().noneMatch(Calculation::is) ? split(fill(line, context), true).stream() : java.util.stream.Stream.of(line)).toList()) {
                int count;
                try { count = line.isBlank() ? 0 : items(line, context).size(); } catch (IllegalArgumentException odd) { continue; } // the list as a whole was read
                if (count % width != 0) throw new IllegalArgumentException("The line “" + (line.strip().length() > 60 ? line.strip().substring(0, 60) + "…" : line.strip()) + "” has " + count + (count == 1 ? each.replaceFirst("values", "value") : each));
            }
            if (all.size() % width != 0) throw new IllegalArgumentException("The list has " + all.size() + each);
        }
        for (int i = 0; i < all.size(); i += width) result.add(List.copyOf(all.subList(i, i + width)));
        return result;
    }

    /** Values one case tries at most, one after the other. */
    static final int MAX_IN_ONE = 200;
    /** How often one case runs what is inside the block; 1 while that is not known. */
    static int rounds(Scenario.Block block, Map<String, String> inputs) {
        if (block.oneCase()) try { return Math.clamp(tuples(block.varied(), block.values(), inputs).size(), 1, MAX_IN_ONE); } catch (IllegalArgumentException open) { return 1; }
        return block.kind() == Scenario.Block.Kind.REPEAT ? Math.clamp(number(block.repeat(), inputs), 1, 200) : 1;
    }
    private static void inOneCase(Scenario.Block block, Map<String, String> inputs, List<String> out) {
        if (!names(unquoted(block.values())).stream().allMatch(inputs::containsKey) || !unfilled(block, inputs).isEmpty()) return;
        try { int count = tuples(block.varied(), block.values(), inputs).size(); if (count > MAX_IN_ONE) out.add(tooMany(block, count)); }
        catch (IllegalArgumentException bad) { out.add(bad.getMessage()); }
    }
    static String tooMany(Scenario.Block block, int count) { return "One case tries at most " + MAX_IN_ONE + " values, and “For each " + block.vary() + "” has " + count + ". Turn off “All of them in one case”, or use fewer"; }
    /** The inputs a list is made of when none of them has a value yet: the test has to give it. */
    private static List<String> unfilled(Scenario.Block block, Map<String, String> inputs) {
        List<String> parts = splitValues(block.values()).stream().map(String::strip).filter(part -> !part.isEmpty()).toList(), names = names(block.values());
        return !parts.isEmpty() && parts.stream().allMatch(part -> TEMPLATE.matcher(part).matches() && inputs.getOrDefault(names(part).getFirst(), "open").isBlank()) ? names : List.of();
    }

    static List<Item> items(String source, Map<String, String> context) { return read(hide(source), context).stream().map(item -> item.value().indexOf(HIDDEN) < 0 ? item : new Item(item.value().replace("{" + HIDDEN + "{", "{{"), item.text(), item.marks())).toList(); }
    private static List<Item> read(String source, Map<String, String> context) {
        List<String> parts = splitValues(source);
        if (parts.stream().noneMatch(part -> Calculation.is(part) || almost(part))) return written(source, context);
        List<Item> result = new ArrayList<>();
        for (String part : parts) if (Calculation.is(part)) result.add(Item.calculated(part.strip(), context));
            else if (nearly(part, context)) written(part, context).forEach(item -> result.add(new Item(item.value(), item.text(), Map.of(Calculation.NEAR, ""))));
            else if (!part.isBlank()) result.addAll(written(part, context));
        if (result.size() > MAX_VALUES) throw new IllegalArgumentException("For each value may contain at most " + MAX_VALUES + " values");
        return List.copyOf(result);
    }

    /** The values of a list without calculations. */
    private static List<Item> written(String source, Map<String, String> context) {
        List<Item> result = new ArrayList<>();
        for (String part : splitValues(source)) if (quoted(part.strip())) result.add(new Item(fill(unquote(part.strip()), context, true), true));
        else for (String raw : splitValues(hide(fill(part, context)))) {
            String item = raw.strip();
            if (quoted(item)) { result.add(new Item(unquote(item), true)); continue; }
            if (item.startsWith("\"") || item.startsWith("'")) { String line = item.lines().findFirst().orElse(item).strip(); // one that closes on a later line has taken the values between for its own
                if (item.indexOf(item.charAt(0), 1) < 0 || item.length() > line.length()) throw new IllegalArgumentException("A quote is not closed: " + (line.length() > 30 ? line.substring(0, 30) + "…" : line) + ". If it belongs to the value, put the whole value in the other kind of quotes: " + (item.startsWith("'") ? "\"' OR 1=1--\"" : "'\"><b>'")); }
            else if (item.chars().filter(c -> "([{".indexOf(c) >= 0).count() > item.chars().filter(c -> ")]}".indexOf(c) >= 0).count()) throw new IllegalArgumentException("A bracket is not closed: " + (item.length() > 30 ? item.substring(0, 30) + "…" : item) + ". Put the value in quotes if that is meant");
            Matcher longText = LONG.matcher(item);
            if (longText.matches()) {
                int length = whole(longText.group(1));
                if (length < 1 || length > 1_000_000) throw new IllegalArgumentException("long(…) needs a length from 1 to 1000000");
                result.add(new Item("A".repeat(length), true)); continue;
            }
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
                edge.stream().map(Item::number).forEach(result::add); continue;
            }
            Matcher range = Pattern.compile("^([^.].*?|\\..+?)\\.\\.([^/.].*?)(?:\\s+step\\s+(.+))?$", Pattern.CASE_INSENSITIVE).matcher(item);
            if (range.matches()) {
                BigDecimal start = decimal(range.group(1)), end = decimal(range.group(2));
                BigDecimal step = range.group(3) == null ? BigDecimal.ONE : decimal(range.group(3));
                if (start == null || end == null || step == null || step.signum() == 0)
                    throw new IllegalArgumentException("Range needs numeric ends and a non-zero step. An end is not calculated here: make an input that holds the calculation");
                if (start.compareTo(end) < 0 && step.signum() < 0 || start.compareTo(end) > 0 && step.signum() > 0)
                    throw new IllegalArgumentException("Range step goes the wrong way");
                String from = range.group(1).strip(), to = range.group(2).strip();
                boolean code = from.matches("\\d+") && to.matches("\\d+") && (from.matches("0\\d+") || to.matches("0\\d+")) && step.stripTrailingZeros().scale() <= 0; // 0000..9999 are codes, not numbers
                BigDecimal current = start;
                for (int count = 0; count < MAX_VALUES && (step.signum() > 0 ? current.compareTo(end) <= 0 : current.compareTo(end) >= 0); count++) {
                    Item number = Item.number(current); result.add(code ? new Item("0".repeat(Math.max(0, from.length() - number.value().length())) + number.value(), false, number.marks()) : number); current = current.add(step);
                }
                if (step.signum() > 0 ? current.compareTo(end) <= 0 : current.compareTo(end) >= 0)
                    throw new IllegalArgumentException("A value range may contain at most " + MAX_VALUES + " values");
                continue;
            }
            if (!item.isEmpty()) result.add(new Item(item));
        }
        if (result.isEmpty()) throw new IllegalArgumentException("For each value needs at least one value");
        if (result.size() > MAX_VALUES) throw new IllegalArgumentException("For each value may contain at most " + MAX_VALUES + " values");
        return List.copyOf(result);
    }

    /** No value can have such a name: {{7*7}} is a payload and is sent as it stands. */
    private static final Pattern NO_NAME = Pattern.compile("^[^\\p{L}_]|[*()'\"\\[\\]]");

    /** The names in the {{…}} of a text. */
    static List<String> names(String text) { return text == null ? List.of() : TEMPLATE.matcher(text).results().map(match -> match.group(1).strip()).toList(); }
    /** The same of a list, where a backslash makes {{name}} a text. */
    static List<String> namesIn(String list) { return names(hide(list)); }
    /** Whether a text holds {{name}}. */
    static boolean holds(String text, String name) { return TEMPLATE.matcher(text).results().anyMatch(match -> match.group(1).strip().equals(name)); }

    /** The text with its values filled in, or the number it stands for when it is a calculation. */
    static String render(String text, Map<String, String> context) {
        if (!Calculation.is(text)) return fill(text, context);
        String recorded = context.values().stream().anyMatch(Calculation::recorded) ? fill(text, context) : "";
        return Calculation.recorded(recorded) ? recorded : plain(Calculation.of(text, context).value());
    }

    /** The same for a comma list of texts, each of which may be a calculation. */
    static String renderList(String text, Map<String, String> context) {
        List<String> parts = splitValues(text);
        return parts.stream().noneMatch(Calculation::is) ? fill(text, context) : parts.stream().map(part -> render(part.strip(), context)).collect(java.util.stream.Collectors.joining(", "));
    }

    /** The parts of a list that are not in quotes: a name in quotes that nothing gives is a text. */
    private static String unquoted(String list) { return splitValues(hide(list)).stream().filter(part -> !quoted(part.strip())).collect(java.util.stream.Collectors.joining(",")); }

    /** The text with its values filled in; a calculation in it stays a text. */
    static String fill(String text, Map<String, String> context) { return fill(text, context, false); }
    private static String fill(String text, Map<String, String> context, boolean keepUnknown) {
        if (text == null) return "";
        Matcher matcher = TEMPLATE.matcher(text); StringBuilder out = new StringBuilder(); int at = 0;
        while (matcher.find()) {
            out.append(text, at, matcher.start());
            String key = matcher.group(1).strip();
            if (!context.containsKey(key) && (keepUnknown || NO_NAME.matcher(key).find())) { out.append(matcher.group()); at = matcher.end(); continue; }
            if (!context.containsKey(key)) throw new IllegalArgumentException("{{" + key + "}} has no value");
            out.append(context.containsKey(Calculation.INPUT + key) ? plain(Calculation.of(context.get(key), context).value()) : context.get(key)); at = matcher.end();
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
                    block.with().values().forEach(value -> { templates(value, supplied, out); if (Calculation.is(value)) numeric(value, out); });
                    templates(block.allow(), supplied, out);
                    numeric(block.allow(), out);
                    templates(block.blockedAfter(), supplied, out); templates(block.blockedText(), supplied, out);
                    numeric(block.blockedAfter(), out);
                    if (kind == Scenario.Block.Kind.CALL) fn.returns().forEach(result -> supplied.add(block.result() + "." + result));
                }
            }
            boolean burst = kind == Scenario.Block.Kind.REPEAT && block.together();
            if (burst) { templates(block.allow(), supplied, out); numeric(block.allow(), out); }
            if (block.allow() != null && kind != Scenario.Block.Kind.CALL && !burst) out.add("Only a call, or calls at the same time, can say how many may be accepted");
            else if (block.allow() != null && !hasTemplate(block.allow()) && whole(block.allow()) < 0) out.add("How many calls may be accepted must be a whole number, 0 or more");
            if (kind == Scenario.Block.Kind.MUTATE) {
                mutations[0]++;
                if (block.changes().isEmpty()) out.add("Choose at least one change of the flow");
            } else if (kind == Scenario.Block.Kind.REPEAT) {
                if (block.blocks().isEmpty()) out.add("Repeat has no steps inside yet");
                templates(block.repeat(), supplied, out);
                numeric(block.repeat(), out);
                if (!hasTemplate(block.repeat())) {
                    BigDecimal count = decimal(block.repeat());
                    if (count == null || count.scale() > 0 && count.stripTrailingZeros().scale() > 0
                            || count.compareTo(BigDecimal.ONE) < 0 || count.compareTo(BigDecimal.valueOf(200)) > 0)
                        out.add("Repeat must be between 1 and 200");
                }
                if (block.together()) {
                    if (block.blocks().isEmpty() || block.blocks().stream().anyMatch(child -> child.kind() != Scenario.Block.Kind.CALL))
                        out.add("At the same time needs function calls inside, and nothing else");
                    else if (block.blocks().size() > 1 && block.allow() == null && block.blocks().stream().allMatch(child -> child.allow() == null) && !observes(scenario) && scenario.rules().stream().noneMatch(rule -> rule.refuse() == null))
                        out.add("Different calls at the same time: say how many of them may be accepted, or add a check of a value");
                    if ((long) number(block.repeat(), Map.of()) * block.blocks().size() > MAX_TOGETHER) out.add("At the same time allows at most 30 calls");
                }
                validateBlocks(scenario, block.blocks(), depth + 1, new LinkedHashSet<>(supplied), mutations, out);
            } else if (kind == Scenario.Block.Kind.ORDERS) {
                if (block.blocks().isEmpty()) out.add("Every order has no steps inside yet");
                if (flatten(block.blocks()).stream().anyMatch(child -> child.kind() == Scenario.Block.Kind.VARY)) out.add("Every order cannot contain For each value");
                Set<String> inputs = scenario.inputs().stream().map(Scenario.Input::name).collect(java.util.stream.Collectors.toSet());
                templates(block.orders(), inputs, out);
                if (!hasTemplate(block.orders()) && longest(block, Map.of()) < 1) out.add("Every order: longest must be between 1 and 6");
                validateBlocks(scenario, block.blocks(), depth + 1, new LinkedHashSet<>(supplied), mutations, out);
            } else if (kind == Scenario.Block.Kind.VARY) {
                if (block.varied().isEmpty() || !block.varied().stream().allMatch(name -> NAME.matcher(name).matches())) out.add("For each value name has invalid characters");
                if (block.oneCase() || block.varied().size() > 1) for (String name : block.varied()) // one name alone could hide an input all along
                    if (scenario.inputs().stream().anyMatch(input -> input.name().equals(name)) || scenario.function(name) != null) out.add("The value name " + name + " is already the name of " + (scenario.function(name) != null ? "a function" : "an input"));
                if (block.oneCase() && flatten(block.blocks()).stream().anyMatch(child -> child.kind() == Scenario.Block.Kind.MUTATE)) out.add("“All of them in one case” cannot hold Change the flow");
                if (block.blocks().isEmpty()) out.add("For each value has no steps inside yet");
                templates(unquoted(block.values()), supplied, out);
                Set<String> early = scenario.inputs().stream().map(Scenario.Input::name).collect(java.util.stream.Collectors.toSet());
                ScenarioRunner.varies(scenario.run()).forEach(vary -> early.addAll(vary.names()));
                names(hide(block.values())).stream().filter(name -> supplied.contains(name) && !early.contains(name)).distinct().forEach(name -> out.add("For each value: {{" + name + "}} is not known yet when the cases are made. Only inputs and the values of a list around this one work here; put a calculation with it into the call instead"));
                splitValues(block.values()).stream().filter(Calculation::is).forEach(value -> numeric(value, out));
                try {
                    Map<String, String> known = inputValues(scenario, ScenarioSetup.empty());
                    if (block.oneCase()) inOneCase(block, known, out); // of an input without a default only the test knows the values
                    else if (names(unquoted(block.values())).stream().allMatch(known::containsKey) && unfilled(block, known).isEmpty()) tuples(block.varied(), block.values(), known);
                } catch (Calculation.Bad open) { /* a test may give other inputs: said when it is planned */ }
                catch (IllegalArgumentException bad) { out.add(bad.getMessage()); }
                Set<String> nested = new LinkedHashSet<>(supplied); nested.addAll(block.varied());
                validateBlocks(scenario, block.blocks(), depth + 1, nested, mutations, out);
            }
        }
    }

    /**
     * Whether “must be blocked after N refused tries” can be answered at all: that takes more than N tries in one case, one after the other.
     *
     * @param tries  how often one case makes the calls of these blocks, 0 = only an answer tells
     * @param no     why no call here can say it, or blank
     * @param inputs what is known by now; a number that needs more is looked at when the case runs
     */
    private static void blocks(List<Scenario.Block> blocks, long tries, boolean repeated, String no, Map<String, String> inputs, List<String> out) {
        for (Scenario.Block block : blocks) {
            if (block == null || block.kind() == null) continue;
            if (block.blockedAfter() == null) { if (block.blockedText() != null) out.add(block.shown() + ": “Or it contains” needs the number of refused tries after which it must be blocked"); }
            else if (block.kind() != Scenario.Block.Kind.CALL) out.add("Only a call can say after how many refused tries it must be blocked");
            else if (!no.isEmpty()) out.add(block.shown() + ": “must be blocked after” " + no);
            else if (!repeated) out.add(block.shown() + ": “must be blocked after” counts the tries of one case, so put the call into a Repeat. For each value makes a case of its own, with one try, for every value, unless “All of them in one case” is on");
            else if (ScenarioRunner.renders(block.blockedAfter(), inputs)) {
                int most = number(block.blockedAfter(), inputs);
                if (most < 1) out.add(block.shown() + ": the number of refused tries after which it must be blocked must be a whole number, 1 or more");
                else if (tries > 0 && most >= tries) out.add(block.shown() + " is called " + tries + (tries == 1 ? " time" : " times") + " in one case, so nobody can see whether it is blocked after " + most + " refused tries. Repeat it more than " + most + " times, better " + 2L * most);
            }
            if (flatten(block.blocks()).stream().allMatch(each -> each.blockedAfter() == null && each.blockedText() == null)) continue; // reading a huge number of repeats is slow
            boolean repeat = block.kind() == Scenario.Block.Kind.REPEAT || block.oneCase(); int times = !repeat ? 1 : block.oneCase() ? names(unquoted(block.values())).stream().allMatch(inputs::containsKey) ? rounds(block, inputs) : 0 : Math.max(0, number(block.repeat(), inputs));
            blocks(block.blocks(), saturatingMultiply(tries, times), repeated || repeat, !no.isEmpty() ? no : block.together() ? "needs tries one after another: calls at the same time have no order"
                    : block.kind() == Scenario.Block.Kind.ORDERS ? "cannot be used inside Every order, where the number of tries changes from case to case" : "", inputs, out);
        }
    }

    private static void validateRule(Scenario scenario, Scenario.Rule rule, Set<String> results, Set<String> tried, boolean mutate, List<String> out) {
        Set<String> supplied = new HashSet<>(results); supplied.addAll(tried); // each case is judged with its own value
        if (rule.refuse() != null) return;
        if (rule.value().isEmpty()) { out.add("A value rule needs at least one term"); return; }
        Set<String> params = new HashSet<>(); Map<String, Scenario.Term> asks = new HashMap<>();
        for (Scenario.Term term : rule.value()) {
            Scenario.Fn fn = scenario.function(term.call());
            if (fn == null) out.add("Unknown function " + term.call());
            else {
                params.addAll(fn.params()); fn.params().forEach(param -> asks.putIfAbsent(param, term));
                if (!fn.returns().contains(term.get())) out.add(term.call() + ": unknown result " + term.get());
            }
            if (!term.times().isBlank() && !hasTemplate(term.times()) && decimal(term.times()) == null)
                out.add("Term times must be a number or template");
            templates(term.times(), supplied, out);
        }
        for (String arg : rule.with().keySet()) if (!params.contains(arg)) out.add("Rule has unknown argument " + arg);
        params.stream().filter(arg -> !rule.with().containsKey(arg)).sorted().forEach(arg -> out.add("The check of " + asks.get(arg).call() + "." + asks.get(arg).get() + ": add argument " + arg));
        rule.with().values().forEach(value -> { templates(value, supplied, out); if (Calculation.is(value)) numeric(value, out); });
        rule.with().values().stream().flatMap(value -> names(value).stream()).filter(tried::contains).filter(name -> !results.contains(name)).forEach(name -> out.add("{{" + name + "}} cannot say which object a check reads: every case would read another one. Use it in the limit, “times” or the fee"));
        Set<String> made = scenario.functions().stream().flatMap(fn -> fn.returns().stream().map(result -> fn.name() + "." + result)).collect(java.util.stream.Collectors.toSet());
        for (Scenario.Block block : flatten(scenario.run())) if (block.name() != null && block.call() != null && scenario.function(block.call()) != null) scenario.function(block.call()).returns().forEach(result -> made.add(block.name() + "." + result));
        if (rule.changes()) rule.with().values().stream().flatMap(value -> TEMPLATE.matcher(value).results()).map(match -> match.group(1).strip()).filter(made::contains).findFirst()
                .ifPresent(name -> out.add("A value read with {{" + name + "}} does not exist before the case, so it has no change: use “ends at”"));
        templates(rule.fee(), supplied, out);
        if (!rule.fee().isBlank() && !hasTemplate(rule.fee()) && decimal(rule.fee()) == null) out.add("The fee must be a number or template");
        if (!rule.fee().isBlank() && !(rule.twoPeople() && rule.must() == Scenario.Compare.AT_MOST)) out.add("A fee only counts when the changes of two people may be “at most” something; clear it");
        if (rule.must().text()) {
            if (rule.value().size() > 1 || !rule.value().getFirst().times().isBlank()) out.add("A text is compared on its own: use one value, without “times”");
            if (texts(rule.than()).isEmpty()) out.add("Name at least one text to compare with");
        } else if (rule.againstNormal() && (!mutate || !rule.changes()))
            out.add("\"As in the normal run\" needs a Change the flow step");
        else if (!rule.againstNormal() && !hasTemplate(rule.than()) && decimal(rule.than()) == null)
            out.add("Rule limit must be a number, template, or normal");
        templates(rule.than(), supplied, out);
        if (!rule.must().text()) numeric(rule.than(), out);
        numeric(rule.fee(), out);
        rule.value().forEach(term -> numeric(term.times(), out));
    }

    private static final String OPERAND = "(?:\\{\\{[^{}]+}}|\\d+(?:[.,]\\d+)?)";
    private static final Pattern SUM = Pattern.compile("\\s*" + OPERAND + "(?:(?:\\s*[*/]\\s*|\\s+[+-]\\s+|(?<=}})\\+(?=\\d))" + OPERAND + ")+\\s*");
    /** Nothing but values, numbers, operators and brackets, and something no id, date or phone number has. */
    private static final Pattern ALMOST = Pattern.compile("(?i)(?=.*(?:\\*|round\\(|\\s[-+/]\\s|}}\\s*[+%^]))(?:\\{\\{[^{}]+}}|round|[-\\d.,+*/%^()\\s])+");
    /** Also numbers as people write them: "1 000", "1.000.000", "10%", "5 \u0111". */
    private static final String SIGNED = "-?(?:round)?\\(*-?(?:\\{\\{[^{}]+}}|\\.\\d+|\\d+(?:[.,'\\h]\\d{3})*(?:[.,]\\d+)?(?:\\h?(?:%|\\p{Sc}|\u0111))?)\\)*";
    /** A range or a size of two values: "20\u2013100", "100\u00d720". */
    private static final Pattern PAIR = Pattern.compile("\\s*\\{\\{[^{}]+}}[\u2013\u2212\u00d7]\\{\\{[^{}]+}}\\s*");
    private static final Pattern NEAR = Pattern.compile("(?i)\\s*" + SIGNED + "(?:(?:\\s*[+*^\u00d7\u00f7\u2013\u2212\u2014]\\s*|\\s+x\\s+|\\s+[-/]\\s*|[-/]\\s+|-(?=\\())" + SIGNED + ")++(?:\\s*,\\s*\\d+\\s*\\)+)?\\s*");
    /** {{a}}-1: a calculation, or an id. */
    static final Pattern MINUS = Pattern.compile("\\s*\\{\\{[^{}]+}}-\\d+(?:[.,]\\d+)?\\s*");
    private static boolean almost(String text) { return hasTemplate(text) && text.length() <= 2_000 && !Calculation.is(text) && !PAIR.matcher(text).matches() && NEAR.matcher(text).matches(); }
    /** Whether a text that is sent as it stands was most likely meant to be calculated: its values are numbers, or one of them is such a text itself. */
    static boolean nearly(String text, Map<String, String> context) {
        List<String> names = names(text);
        return almost(text) && names.stream().map(context::get).allMatch(value -> value != null && (hasTemplate(value) || value.strip().matches("[\\d.,]+") || ScenarioRunner.number(value) != null))
                || names.stream().anyMatch(name -> context.containsKey(Calculation.NEAR + name) || context.containsKey(name) && almost(context.get(name)) && !context.containsKey(ScenarioRunner.QUOTED + name));
    }
    /** What to say when a text looks like a calculation but is sent, or read as a number, as it stands, or cannot be calculated; else blank. */
    public static String calculation(String text) {
        return Calculation.is(text) ? Calculation.problem(text) : hasTemplate(text) && text.length() <= 2_000 && (SUM.matcher(text).matches() || ALMOST.matcher(text).matches() || almost(text))
                ? "“" + text.strip() + "” stays a text. A calculation needs at least one + - * / with a space on both sides, a dot for decimals, and nothing else but numbers, {{values}}, ( ) and round(…, digits)" : "";
    }
    private static void numeric(String text, List<String> out) { if (text != null && !calculation(text).isEmpty()) out.add(calculation(text)); }

    /** What can be said about the calculations of a test before it runs: a value that is known by now and cannot be calculated with. */
    private static void calculations(Scenario scenario, Map<String, String> inputs, List<String> out) {
        Set<String> given = new HashSet<>(inputs.keySet()); given.addAll(varies(scenario));
        for (Scenario.Fn fn : scenario.functions()) for (Scenario.Block block : flatten(scenario.run())) if (fn.name().equals(block.function())) fn.returns().forEach(result -> given.add(block.result() + "." + result));
        for (Scenario.Input input : scenario.inputs()) if (inputs.containsKey(Calculation.INPUT + input.name())) templates(inputs.get(input.name()), given, out);
        List<String> texts = new ArrayList<>();
        scenario.inputs().forEach(input -> texts.add("{{" + input.name() + "}}"));
        for (Scenario.Block block : flatten(scenario.run())) {
            texts.addAll(block.with().values()); java.util.stream.Stream.of(block.repeat(), block.orders(), block.allow(), block.blockedAfter()).filter(Objects::nonNull).forEach(texts::add);
            // a value to try that cannot be calculated is one case without a verdict: the other values can still be tried
        }
        for (Scenario.Rule rule : scenario.rules()) if (rule.refuse() == null) {
            texts.addAll(rule.with().values()); texts.addAll(rule.must().text() ? splitValues(rule.than()) : List.of(rule.than())); texts.add(rule.fee());
            rule.value().forEach(term -> texts.add(term.times()));
        }
        for (String text : texts) if (hasTemplate(text)) try { render(text, inputs); } catch (Calculation.Bad bad) { out.add(bad.getMessage()); } catch (IllegalArgumentException later) { /* a value only the case gives */ }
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
        while (matcher.find()) { String key = matcher.group(1).strip(); if (!supplied.contains(key) && !NO_NAME.matcher(key).find()) out.add("{{" + key + "}} has no value"); }
    }

    /** A changed flow that still goes through, and more calls accepted than allowed, are reported even when no rule is written. */
    public static boolean judgedWithoutRule(Scenario scenario) { return judged(scenario.run(), false); }
    /** Whether nothing says what must hold: then the cases are only shown, never judged. */
    public static boolean observes(Scenario scenario) { return scenario.rules().isEmpty() && !judgedWithoutRule(scenario); }
    /** One call that may be accepted once can never be wrong; only one made again, or one that must be refused, says something. */
    private static boolean judged(List<Scenario.Block> blocks, boolean again) {
        return blocks.stream().anyMatch(block -> block.kind() == Scenario.Block.Kind.MUTATE || block.blockedAfter() != null || block.allow() != null && (again || block.together() || block.allow().strip().equals("0"))
                || judged(block.blocks(), again || block.kind() == Scenario.Block.Kind.REPEAT || block.oneCase() || block.kind() == Scenario.Block.Kind.ORDERS));
    }

    /** The block that changes a flow, or null. */
    public static Scenario.Block mutation(Scenario scenario) {
        return flatten(scenario.run()).stream().filter(block -> block.kind() == Scenario.Block.Kind.MUTATE).findFirst().orElse(null);
    }

    /** Whether the scenario needs a second person. */
    public static boolean usesOther(Scenario scenario) {
        return sendsAsOther(scenario) || lists(scenario, inputValues(scenario, ScenarioSetup.empty())).stream().anyMatch(list -> list.as() == Scenario.Who.OTHER);
    }
    private static boolean sendsAsOther(Scenario scenario) {
        if (flatten(scenario.run()).stream().anyMatch(b -> b.as() == Scenario.Who.OTHER
                || b.changes().contains(Scenario.Change.OTHER_PERSON))) return true;
        return scenario.rules().stream().anyMatch(r -> r.value().stream().anyMatch(term -> r.person(term) == Scenario.Who.OTHER) || r.refuse() == Scenario.Who.OTHER);
    }

    /** Whether the lists of the run make so many cases that it checks on its way whether the server still answers as before. */
    static boolean longLists(Scenario scenario, Map<String, String> inputs) { return countVary(scenario.run(), inputs, new ArrayList<>()) > LONG_LIST; }
    /** Whether a case that broke a rule is run once more: as the test says, else with long lists. */
    static boolean rechecks(Scenario scenario, ScenarioSetup setup) { return setup.recheck() != null ? setup.recheck() : longLists(scenario, inputValues(scenario, setup)); }

    private static long countVary(List<Scenario.Block> blocks, Map<String, String> inputs, List<String> problems) {
        List<String> open = flatten(blocks).stream().filter(block -> block.kind() == Scenario.Block.Kind.VARY).flatMap(block -> unfilled(block, inputs).stream()).distinct().toList();
        open.forEach(name -> problems.add("Enter the values of “" + name + "”")); if (!open.isEmpty()) return 1;
        List<ScenarioRunner.Vary> varies = ScenarioRunner.varies(blocks);
        if (varies.stream().anyMatch(vary -> hasTemplate(hide(vary.values())))) try { // the values of one block may depend on those of another
            long all = 0;
            for (var each : ScenarioRunner.combinations(varies, inputs)) if (++all > MAX_CASES) break;
            return all;
        } catch (IllegalArgumentException bad) { // maybe only with some values of the block around it, so nobody else says it
            if (problems.isEmpty() || !bad.getMessage().contains("has no value")) problems.add(bad.getMessage());
        }
        long count = 1;
        for (ScenarioRunner.Vary vary : varies) {
            try { count = saturatingMultiply(count, tuples(vary.names(), vary.values(), inputs).size()); }
            catch (IllegalArgumentException bad) { if (!bad.getMessage().contains("has no value")) problems.add(bad.getMessage()); }
        }
        return count;
    }

    /** Requests of the blocks; a Try orders block counts as none here, its sequences are counted one by one. */
    private static long countCalls(List<Scenario.Block> blocks, Map<String, String> inputs, ToLongFunction<String> perCall, ToLongFunction<String> shared) {
        long count = 0;
        for (Scenario.Block block : blocks) {
            if (block.kind() == null) continue;
            count += switch (block.kind()) {
                case CALL, MUTATE -> perCall.applyAsLong(block.function());
                case REPEAT -> { int times = Math.clamp(number(block.repeat(), inputs), 1, 200);
                    yield times * countCalls(block.blocks(), inputs, perCall, shared) - (block.prepareOnce() ? (times - 1) * countCalls(block.blocks(), inputs, shared, shared) : 0); }
                case VARY -> rounds(block, inputs) * countCalls(block.blocks(), inputs, perCall, shared);
                case ORDERS -> 0;
            };
        }
        return count;
    }

    /** How often the block that changes a flow runs in one case. */
    private static long changedCalls(List<Scenario.Block> blocks, Map<String, String> inputs) {
        long count = 0;
        for (Scenario.Block block : blocks) if (block.kind() != null) count += block.kind() == Scenario.Block.Kind.MUTATE ? 1
                : rounds(block, inputs) * changedCalls(block.blocks(), inputs);
        return count;
    }

    private long enabledSteps(String function, ScenarioSetup setup) {
        ProjectFunction project = bound(function, setup); return project == null ? 0 : made.sends(project, any -> true);
    }

    private long mutationMultiplicity(Cell cell, String function, ScenarioSetup setup) {
        if (cell.change() != Scenario.Change.AGAIN_LATER && cell.change() != Scenario.Change.SKIP) return 1;
        List<FlowStep> steps = steps(function, setup);
        for (int i = 0; i < steps.size(); i++) if (steps.get(i).id().equals(cell.stepId())) {
            if (cell.change() == Scenario.Change.AGAIN_LATER) return Math.max(1, steps.size() - i - 1);
            Set<String> lost = LostValue.of(flow(functions.apply(setup.functions().get(function).functionId()).orElseThrow()).orElseThrow(), steps, i);
            return !lost.isEmpty() && LostValue.canLeaveOut(steps, i, lost) ? 2 : 1;
        }
        return 1;
    }

    private long[] mutationDelta(Cell cell, String function, ScenarioSetup setup) {
        if (cell.change() == Scenario.Change.SKIP) return new long[]{0, -1};
        if (cell.change() == Scenario.Change.REPEAT || cell.change() == Scenario.Change.AGAIN_LATER) return new long[]{0, 1};
        if (cell.change() != Scenario.Change.BORROW) return NOTHING_MORE;
        List<FlowStep> steps = steps(function, setup);
        for (int i = 0; i < steps.size(); i++) if (steps.get(i).id().equals(cell.stepId())) return new long[]{i + 1, -1}; // the flow up to that step first, once
        return NOTHING_MORE;
    }

    /** What reading all values before and after one case counts for. */
    static long valueReads(Scenario scenario, ToLongFunction<String> perCall) {
        Set<String> reads = new LinkedHashSet<>();
        for (Scenario.Rule rule : scenario.rules()) if (rule.refuse() == null) for (Scenario.Term term : rule.value())
            reads.add(term.call() + "|" + rule.person(term) + "|" + rule.with());
        return reads.stream().mapToLong(read -> perCall.applyAsLong(read.substring(0, read.indexOf('|'))) * 2).sum();
    }

    private static void add(List<Cell> result, ScenarioSetup setup, Scenario.Change change, FlowStep step, String label) {
        Cell cell = new Cell(change, step.id(), label, !setup.skippedCells().contains(change + ":" + step.id())); result.add(cell);
    }

    /** By its method, except for what surely only reads although it is a POST: a GraphQL query. */
    public static boolean changesState(FlowStep step) {
        var request = step.requestTemplate();
        if (Set.of("GET", "HEAD", "OPTIONS").contains(request.method().toUpperCase(java.util.Locale.ROOT))) return false;
        if (!request.method().equalsIgnoreCase("POST")) return true; // GraphQL reads with POST
        String head = (request.pathAndQuery() + request.headerLines()).toLowerCase(java.util.Locale.ROOT);
        return !(request.body().contains("\"query\"") || head.contains("query=") || head.contains("graphql")) // reading a large body each time is slow
                || new dev.nquangit.corestra.intel.access.OperationClassifier().classify(request).metadata().stateChanging();
    }

    static boolean usesAny(FlowStep step, Set<String> variables) {
        if (step.injectRules().stream().filter(r -> r.enabled()).flatMap(r -> r.referencedVariableKeys().stream()).anyMatch(variables::contains)) return true;
        return dev.nquangit.corestra.flow.ManualRequestTemplate.variableKeys(step.requestTemplate()).stream().anyMatch(variables::contains);
    }

    public static List<Scenario.Block> flatten(List<Scenario.Block> blocks) {
        List<Scenario.Block> result = new ArrayList<>();
        for (Scenario.Block block : blocks) { result.add(block); result.addAll(flatten(block.blocks())); }
        return result;
    }

    static List<String> splitValues(String source) { return split(source, false); }
    /** @param lines only at the ends of lines, where no quotes or brackets are open */
    private static List<String> split(String source, boolean lines) {
        List<String> parts = new ArrayList<>(); StringBuilder part = new StringBuilder(); int parens = 0; char quote = 0; boolean blank = true;
        for (int i = 0; i < source.length(); i++) { char c = source.charAt(i);
            if (quote != 0) { part.append(c); if (c == quote) quote = 0; continue; }
            boolean first = blank; blank &= Character.isWhitespace(c);
            if ((c == '\'' || c == '"') && first) { // inside a word it is an apostrophe
                int end = endOfThree(source, i);
                if (end > 0) { part.append(source, i, end); i = end - 1; } else { quote = c; part.append(c); }
            }
            else if (c == '(' || c == '[' || c == '{') { parens++; part.append(c); }
            else if ((c == ')' || c == ']' || c == '}') && parens > 0) { parens--; part.append(c); }
            else if (c == ',' && parens == 0 && lines) { part.append(c); blank = true; }
            else if ((c == ',' || c == '\n') && parens == 0) { parts.add(part.toString()); part.setLength(0); blank = true; }
            else part.append(c);
        }
        parts.add(part.toString()); return parts;
    }

    /** Where an item that stands in three quotes on each side ends, or -1: then its quotes are ordinary ones, or a payload such as {@code ' OR ''='}. */
    private static int endOfThree(String source, int from) {
        char quote = source.charAt(from); String three = String.valueOf(quote).repeat(3);
        int close = source.startsWith(three, from) ? source.indexOf(three, from + 3) : -1; if (close < 0) return -1;
        while (close + 3 < source.length() && source.charAt(close + 3) == quote) close++; // the text may end with that quote
        if (source.substring(from + 3, close).chars().allMatch(c -> c == quote)) return -1;
        int next = close + 3; while (next < source.length() && source.charAt(next) != '\n' && Character.isWhitespace(source.charAt(next))) next++;
        return next == source.length() || source.charAt(next) == ',' || source.charAt(next) == '\n' ? close + 3 : -1;
    }

    private static final Pattern QUOTED = Pattern.compile("(?s)\"[^\"]*\"|'[^']*'");
    private static boolean threeQuotes(String item) { return !item.isEmpty() && "\"'".indexOf(item.charAt(0)) >= 0 && endOfThree(item, 0) == item.length(); }
    /** Whether an item of a list stands in quotes: one on each side, or three when the text has both kinds in it. */
    private static boolean quoted(String item) { return QUOTED.matcher(item).matches() || threeQuotes(item); }
    private static String unquote(String item) { int quotes = threeQuotes(item) ? 3 : 1; return item.substring(quotes, item.length() - quotes); }
    private static String quote(String text) {
        String quotes = !text.contains("\"") ? "\"" : !text.contains("'") ? "'" : !text.contains("\"\"\"") ? "\"\"\"" : "'''"; // shortcut: a text with """ and ''' in it cannot be written; add another form should one turn up
        return quotes + text + quotes;
    }

    /**
     * In a list {@code \{{name}}} is that very text and no value of ours, as in a call from Repeater: an odd number of backslashes, of which the
     * others count half. While a list is read, {@link #HIDDEN} stands between the two braces of such a text. {{7*7}} needs none: it is no name.
     */
    private static final Pattern LITERAL = Pattern.compile("(\\\\*)\\{(\\{\\s*([^{}]+?)\\s*}})");
    private static final char HIDDEN = '\uE000';
    private static String hide(String list) {
        return list == null || !list.contains("\\{{") ? list : LITERAL.matcher(list).replaceAll(found -> { int slashes = found.group(1).length();
            return Matcher.quoteReplacement(slashes % 2 == 0 || NO_NAME.matcher(found.group(3)).find() ? found.group() : "\\".repeat(slashes / 2) + "{" + HIDDEN + found.group(2)); });
    }
    /** {@link #asItem} for a text nobody typed, such as one an answer gave: {{name}} in it is text as well. */
    public static String asReadItem(String text) {
        String literal = literal(text);
        return literal.equals(text) && !text.contains("{{") ? asItem(text) : quote(literal);
    }
    static String literal(String text) { return LITERAL.matcher(text).replaceAll(found -> Matcher.quoteReplacement(NO_NAME.matcher(found.group(3)).find() ? found.group() : found.group(1).repeat(2) + "\\{" + found.group(2))); }

    /** {@code text} written so that a list reads it as exactly this one value: as it is where that works, else in quotes. {{name}} in it stands for a value. */
    public static String asItem(String text) {
        List<String> alone = splitValues(text + ","); // an open bracket would take the values after it too, and so would three quotes
        if (LiveList.of(text) == null && !text.stripLeading().startsWith("\"\"\"") && !text.stripLeading().startsWith("'''") && alone.size() == 2 && alone.getFirst().equals(text) && (hasTemplate(text) ? !text.contains("..") && text.equals(text.strip()) && !text.startsWith("\"") && !text.startsWith("'") : readsAs(text, text))) return text;
        return quote(text);
    }
    private static boolean readsAs(String list, String value) {
        try { List<Item> items = items(list, Map.of()); return items.size() == 1 && items.getFirst().value().equals(value); }
        catch (IllegalArgumentException noList) { return false; }
    }
    /** A list written over several lines on one; a line break inside a value stays. */
    public static String onOneLine(String list) { return !list.contains("\n") ? list : splitValues(list).stream().map(String::strip).filter(part -> !part.isEmpty()).collect(java.util.stream.Collectors.joining(", ")); }

    /** A long list on one line with one value per line, as a text area shows it best; a list over several lines stays as it is. */
    public static String onLines(String list) {
        if (list.contains("\n") || list.length() < 200) return list;
        return splitValues(list).stream().map(String::strip).filter(part -> !part.isEmpty()).collect(java.util.stream.Collectors.joining("\n"));
    }
    private static final Pattern LONG = Pattern.compile("(?i)long\\(\\s*(\\d+)\\s*\\)");
    /** The texts of a comma list; quotes keep a comma or an empty text. */
    static List<String> texts(String source) {
        return splitValues(source).stream().map(String::strip).filter(item -> !item.isEmpty()).map(item -> quoted(item) ? unquote(item) : item).toList();
    }
    /** The same with its values filled in: what an answer gave, or a tried value in quotes, is one text, whatever commas are in it. */
    static List<String> texts(String list, Map<String, String> context) {
        return splitValues(list).stream().flatMap(part -> !OF_ANSWER.matcher(part).find() && names(part).stream().noneMatch(name -> context.containsKey(ScenarioRunner.QUOTED + name)) ? texts(renderList(part, context)).stream()
                : java.util.stream.Stream.of(render(quoted(part.strip()) ? unquote(part.strip()) : part, context).strip())).toList();
    }
    private static final Pattern OF_ANSWER = Pattern.compile("\\{\\{\\s*[^{}.]+\\.[^{}]+}}");
    /** A whole number from 0 on, or -1. */
    static int whole(String text) { try { return text.length() > 200 ? -1 : Math.max(-1, new BigDecimal(text.strip()).intValueExact()); } catch (ArithmeticException | NumberFormatException other) { return -1; } }

    static boolean hasTemplate(String text) { return text != null && TEMPLATE.matcher(text).find(); }
    private static BigDecimal decimal(String text) { return text == null ? null : ScenarioRunner.decimal(text); }
    private static String plain(BigDecimal value) { value = value.stripTrailingZeros(); return value.scale() < 0 ? value.setScale(0).toPlainString() : value.toPlainString(); }
    private static long saturatingMultiply(long a, long b) { if (a == 0 || b == 0) return 0; return a > Long.MAX_VALUE / b ? Long.MAX_VALUE : a * b; }
    private static List<String> distinct(List<String> values) { return List.copyOf(new LinkedHashSet<>(values)); }
}
