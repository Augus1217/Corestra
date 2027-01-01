package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.FlowStepEffective;
import dev.nquangit.corestra.flow.ManualRequestTemplate;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.intel.access.ObjectIdentifierDetector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Whether a scenario can be tried on a flow, what is still missing, and what a test of it starts with. Sends and stores nothing. */
public final class FlowFit {
    public enum Kind { READY, NEEDS, NO }
    /**
     * @param text      what a test would do, what the user still has to choose, or why it makes no sense
     * @param setup     what could be filled in without guessing; null when it cannot be tried at all. With {@code kind} NO it only looks useless, such as a GET that changes something
     * @param functions functions of {@code setup} that are new, or got one more result, and are not stored yet
     */
    public record Fit(Scenario scenario, Kind kind, String text, ScenarioSetup setup, List<ProjectFunction> functions) { }

    private static final Set<Scenario.Change> USED_VALUES = Set.of(Scenario.Change.REPEAT, Scenario.Change.BORROW);
    private final ScenarioPlanner planner;
    private final List<ProjectFunction> known;
    private final List<ScenarioTest> tests;
    private final boolean people;
    /** Ids of functions that are not stored yet, so nothing calls them and they may still get a parameter. */
    private final Set<String> fresh;

    /** @param people whether the project has anybody who could be the other person */
    public FlowFit(ScenarioPlanner planner, List<ProjectFunction> known, List<ScenarioTest> tests, boolean people) { this(planner, known, tests, people, Set.of()); }
    private FlowFit(ScenarioPlanner planner, List<ProjectFunction> known, List<ScenarioTest> tests, boolean people, Set<String> fresh) {
        this.fresh = Set.copyOf(fresh);
        this.planner = planner; this.known = List.copyOf(known); this.tests = List.copyOf(tests); this.people = people;
    }

    /** The function a scenario is about: the one it changes, else the first one it calls. Null while it has none. */
    public static String subject(Scenario scenario) {
        Scenario.Block mutate = ScenarioPlanner.mutation(scenario);
        if (mutate != null) return mutate.mutate();
        List<Scenario.Block> calls = ScenarioPlanner.flatten(scenario.run()).stream().filter(block -> block.function() != null).toList();
        java.util.Set<String> tried = ScenarioPlanner.flatten(scenario.run()).stream().flatMap(block -> block.varied().stream()).collect(java.util.stream.Collectors.toSet());
        return java.util.stream.Stream.concat(calls.stream().filter(call -> call.with().values().stream().flatMap(text -> ScenarioPlanner.namesIn(text).stream()).anyMatch(tried::contains)), calls.stream()) // one that gets a value of a list, not one that prepares for it
                .map(Scenario.Block::function).findFirst()
                .orElse(scenario.functions().isEmpty() ? null : scenario.functions().getFirst().name());
    }

    public Fit fit(Scenario scenario, FlowDefinition flow) {
        List<FlowStep> steps = enabled(flow);
        if (steps.isEmpty()) return no(scenario, "the flow has no step that is on");
        List<String> unfinished = ScenarioPlanner.problems(scenario);
        if (!unfinished.isEmpty()) return no(scenario, "the scenario is not finished: " + unfinished.getFirst());
        Scenario.Fn subject = scenario.function(subject(scenario));
        if (subject == null) return no(scenario, "the scenario calls no flow yet");
        List<ProjectFunction> made = new ArrayList<>();
        Map<String, ScenarioSetup.Passed> functions = new LinkedHashMap<>();
        ProjectFunction own = forFlow(subject, flow, made);
        functions.put(subject.name(), new ScenarioSetup.Passed(own.id(), Map.of()));
        if (!subject.params().isEmpty() && subject.params().stream().noneMatch(own.params()::containsKey) && FunctionSlots.params(flow, planner.manual(flow.id())).stream().allMatch(FunctionSlots.Choice::word))
            return no(scenario, "nothing in this flow can take " + String.join(" or ", subject.params()));
        List<ScenarioTest> sameFlow = tests.stream().filter(test -> flow.id().equals(flowOf(test))).toList();
        for (Scenario.Fn fn : scenario.functions()) if (!fn.equals(subject)) {
            List<ScenarioSetup.Passed> before = usedFor(fn, sameFlow.isEmpty() ? tests : sameFlow);
            if (before.isEmpty()) before = usedFor(fn, tests);
            if (before.size() == 1) functions.put(fn.name(), before.getFirst()); // more than one = the user has to say which
        }
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(functions);
        String me = sameFlow.stream().map(test -> test.setup().me()).filter(id -> !id.isBlank()).findFirst().orElse("");
        String other = !ScenarioPlanner.usesOther(scenario) ? "" : java.util.stream.Stream.concat(sameFlow.stream(), tests.stream()).map(test -> test.setup().other())
                .filter(id -> !id.isBlank() && !id.equals(me)).findFirst().orElse("");
        setup = setup.withPeople(me, other);
        List<Scenario.Who> used = ScenarioPlanner.people(scenario);
        for (Scenario.Who who : used) if (who.named()) {
            ScenarioSetup now = setup;
            List<String> before = sameFlow.stream().map(test -> test.setup().person(who)).filter(id -> !id.isBlank() && used.stream().noneMatch(each -> now.person(each).equals(id))).distinct().toList();
            if (before.size() == 1) setup = now.withPerson(who, before.getFirst());
        }
        setup = withSteps(scenario, setup, flow);

        ScenarioPlanner with = planner.with(java.util.stream.Stream.concat(made.stream(), known.stream()).toList());
        Scenario.Block mutate = ScenarioPlanner.mutation(scenario);
        String why = whyNot(scenario, subject, steps);
        if (mutate != null && with.cells(subject.name(), setup).stream().noneMatch(cell -> mutate.changes().contains(cell.change()))) return no(scenario, why.isEmpty() ? "no step of this flow can be changed this way" : why);
        if (!why.isEmpty()) return new Fit(scenario, Kind.NO, why, setup.withSkippedCells(List.of()), List.copyOf(made)); // read from the requests, so it may be wrong
        ScenarioPlanner.Estimate estimate = with.estimate(scenario, setup);
        if (estimate.problems().isEmpty()) return new Fit(scenario, Kind.READY, estimate.cases() + (estimate.cases() == 1 ? " case, about " : " cases, about ") + estimate.requests() + " requests", setup, List.copyOf(made));
        String first = estimate.problems().getFirst();
        if (ScenarioPlanner.usesOther(scenario) && !people) first = "Add a second user under Authentication first";
        else if (!people && used.stream().anyMatch(Scenario.Who::named)) first = "Add the users of this scenario under Authentication first";
        return new Fit(scenario, Kind.NEEDS, first + (estimate.problems().size() == 1 ? "" : ", and " + (estimate.problems().size() - 1) + " more"), setup, List.copyOf(made));
    }

    /** Tests of one flow, and the functions to store with them. */
    public record Prepared(List<ScenarioTest> tests, List<ProjectFunction> functions) { }
    /** A test of {@code flow} for each scenario that can be tried on it; what one of them needs made, the next ones use too. */
    public Prepared prepare(List<Scenario> chosen, FlowDefinition flow) {
        List<ScenarioTest> made = new ArrayList<>();
        Map<String, ProjectFunction> functions = new LinkedHashMap<>(), all = new LinkedHashMap<>();
        known.forEach(function -> all.put(function.id(), function));
        Set<String> stored = Set.copyOf(all.keySet());
        for (Scenario scenario : chosen) {
            Fit fit = new FlowFit(planner, List.copyOf(all.values()), tests, people, functions.keySet().stream().filter(id -> !stored.contains(id)).collect(Collectors.toSet())).fit(scenario, flow);
            if (fit.setup() == null) continue;
            fit.functions().forEach(function -> { functions.put(function.id(), function); all.put(function.id(), function); });
            made.add(new ScenarioTest(UUID.randomUUID().toString(), scenario.id(), scenario, fit.setup()));
        }
        return new Prepared(made, List.copyOf(functions.values()));
    }
    private static Fit no(Scenario scenario, String why) { return new Fit(scenario, Kind.NO, why, null, List.of()); }

    /** Id of the flow a test is about, or of its function when that is made of steps; blank while none is chosen. */
    public String flowOf(ScenarioTest test) { return test.scenario() == null ? "" : flowOf(test.scenario(), test.setup(), known); }
    public static String flowOf(Scenario scenario, ScenarioSetup setup, List<ProjectFunction> known) {
        ScenarioSetup.Passed passed = setup.functions().get(subject(scenario));
        return passed == null ? "" : known.stream().filter(function -> function.id().equals(passed.functionId())).map(function -> function.ofSteps() ? function.id() : function.flowId()).findFirst().orElse("");
    }

    /**
     * The steps a test of {@code flow} starts with: where a scenario only asks about used values, changes of steps that say nothing
     * about one are switched off; they can be switched on again under Steps.
     */
    public static ScenarioSetup withSteps(Scenario scenario, ScenarioSetup setup, FlowDefinition flow) {
        Scenario.Block mutate = ScenarioPlanner.mutation(scenario);
        if (mutate == null || !Set.copyOf(mutate.changes()).equals(USED_VALUES)) return setup.withSkippedCells(List.of());
        List<FlowStep> steps = enabled(flow); List<Values> values = values(steps); List<String> off = new ArrayList<>();
        for (int at = 0; at < steps.size(); at++) {
            if (!sentAgain(steps, values, at)) off.add(new ScenarioPlanner.Cell(Scenario.Change.REPEAT, steps.get(at).id(), "", false).key());
            if (!mixes(values, at)) off.add(new ScenarioPlanner.Cell(Scenario.Change.BORROW, steps.get(at).id(), "", false).key());
        }
        return setup.withSkippedCells(off);
    }

    /** Functions chosen for {@code fn} in other tests that still give all it needs, each once. */
    private List<ScenarioSetup.Passed> usedFor(Scenario.Fn fn, List<ScenarioTest> from) {
        Set<ScenarioSetup.Passed> found = new LinkedHashSet<>();
        for (ScenarioTest test : from) {
            ScenarioSetup.Passed passed = test.setup().functions().get(fn.name());
            if (passed != null && gives(passed, fn)) found.add(passed);
        }
        return List.copyOf(found);
    }
    private boolean gives(ScenarioSetup.Passed passed, Scenario.Fn fn) {
        ProjectFunction function = known.stream().filter(each -> each.id().equals(passed.functionId())).findFirst().orElse(null);
        return function != null && (function.ofSteps() ? planner.made().problems(function).isEmpty() : planner.flow(function.flowId()).filter(flow -> function.partProblem(flow).isEmpty()).isPresent()) && fn.params().stream().allMatch(name -> function.params().containsKey(passed.name(name)))
                && fn.returns().stream().allMatch(name -> function.returns().containsKey(passed.name(name)));
    }

    /**
     * What another test, or a function with results of the same names, could read for {@code fn}: offered, never filled in by itself.
     *
     * @param tests how many tests use it for a function of this name
     */
    public record Known(ProjectFunction function, ScenarioSetup.Passed passed, long tests) { }
    public List<Known> suggestions(Scenario.Fn fn) {
        Map<ScenarioSetup.Passed, Long> found = new LinkedHashMap<>();
        for (ScenarioTest test : tests) {
            ScenarioSetup.Passed passed = test.setup().functions().get(fn.name());
            if (passed != null && gives(passed, fn)) found.merge(passed, 1L, Long::sum);
        }
        if (fn.params().isEmpty() && !fn.returns().isEmpty()) for (ProjectFunction function : known) {
            ScenarioSetup.Passed passed = new ScenarioSetup.Passed(function.id(), Map.of());
            if (function.params().isEmpty() && gives(passed, fn) && found.keySet().stream().noneMatch(each -> each.functionId().equals(function.id()))) found.put(passed, 0L);
        }
        return found.entrySet().stream().sorted(Map.Entry.<ScenarioSetup.Passed, Long>comparingByValue().reversed())
                .map(each -> new Known(known.stream().filter(function -> function.id().equals(each.getKey().functionId())).findFirst().orElseThrow(), each.getKey(), each.getValue())).toList();
    }

    /** What to say when a value of {@code fn} is set in one step while others send one of the same name; reads every request of the flow. */
    public List<String> elsewhere(Scenario.Fn fn, ScenarioSetup.Passed passed) {
        ProjectFunction function = passed == null ? null : known.stream().filter(each -> each.id().equals(passed.functionId())).findFirst().orElse(null);
        FlowDefinition flow = function == null ? null : planner.flow(function).orElse(null);
        if (flow == null) return List.of();
        List<String> out = new ArrayList<>();
        for (String param : fn.params()) {
            List<String> steps = FunctionSlots.elsewhere(flow, planner.manual(flow.id()), function.params().get(passed.name(param)));
            if (!steps.isEmpty()) out.add(param + " is also in " + String.join(" and ", steps));
        }
        return out;
    }

    /**
     * A function of the flow with every parameter and result of {@code fn} that has a place of the same name in it; added to {@code made}
     * when it is not stored that way. A stored function never gets another parameter: requests in Repeater that call it would be stopped.
     */
    public ProjectFunction forFlow(Scenario.Fn fn, FlowDefinition flow) { return forFlow(fn, flow, new ArrayList<>()); }
    private ProjectFunction forFlow(Scenario.Fn fn, FlowDefinition flow, List<ProjectFunction> made) {
        List<ProjectFunction> own = known.stream().filter(function -> flow.id().equals(function.flowId()) && function.whole()).toList(); // a part does less than was asked for
        for (ProjectFunction function : own) if (function.params().keySet().containsAll(fn.params()) && function.returns().keySet().containsAll(fn.returns())) return function;
        ProjectFunction base = own.stream().filter(function -> function.params().keySet().containsAll(fn.params())).findFirst()
                .or(() -> own.stream().filter(function -> fresh.contains(function.id())).findFirst()).orElse(null);
        Map<String, ProjectFunction.Slot> params = new LinkedHashMap<>(base == null ? Map.of() : base.params());
        add(params, fn.params(), () -> FunctionSlots.params(flow, planner.manual(flow.id())));
        if (base == null) { // one of them does when the flow has no place for what it lacks: a new one would be just as short of it
            base = own.stream().filter(function -> function.params().keySet().containsAll(params.keySet())).findFirst().orElse(null);
            if (base != null) { params.clear(); params.putAll(base.params()); }
            else base = new ProjectFunction(UUID.randomUUID().toString(), ProjectFunction.freeName(flow.name(), known), flow.id(), params, Map.of(), own.isEmpty() ? "" : own.getFirst().decides());
        }
        Map<String, ProjectFunction.Slot> returns = new LinkedHashMap<>(base.returns());
        add(returns, fn.returns(), () -> FunctionSlots.returns(flow));
        ProjectFunction function = new ProjectFunction(base.id(), base.name(), base.flowId(), params, returns, base.decides());
        if (!known.contains(function)) made.add(function);
        return function;
    }
    private static void add(Map<String, ProjectFunction.Slot> slots, List<String> names, java.util.function.Supplier<List<FunctionSlots.Choice>> places) {
        if (slots.keySet().containsAll(names)) return;
        List<FunctionSlots.Choice> choices = places.get();
        for (String name : names) if (!slots.containsKey(name)) {
            FunctionSlots.Choice best = FunctionSlots.best(choices, name);
            if (best != null) slots.put(name, best.slot());
        }
    }

    private static String whyNot(Scenario scenario, Scenario.Fn subject, List<FlowStep> steps) {
        Scenario.Block mutate = ScenarioPlanner.mutation(scenario);
        if (mutate == null) return ScenarioPlanner.flatten(scenario.run()).stream().anyMatch(block -> block.prepareOnce() && ScenarioPlanner.flatten(block.blocks()).stream().anyMatch(call -> subject.name().equals(call.function())))
                && ScenarioPlanner.decider(steps) == null ? "every step only reads" : "";
        Set<Scenario.Change> changes = Set.copyOf(mutate.changes());
        List<Values> values = changes.equals(USED_VALUES) || changes.equals(Set.of(Scenario.Change.OTHER_PERSON)) ? values(steps) : List.of();
        if (changes.equals(USED_VALUES)) return IntStream.range(0, steps.size()).anyMatch(at -> sentAgain(steps, values, at) || mixes(values, at)) ? "" : "no request that changes something sends an earlier value, except a session";
        if (changes.equals(Set.of(Scenario.Change.OTHER_PERSON))) return IntStream.range(0, steps.size()).anyMatch(at -> fromEarlier(values, at, values.get(at).uses())) || steps.stream().anyMatch(FlowFit::mayHoldId)
                ? "" : "no request holds an id or a value of an earlier step";
        return "";
    }

    /** Variables of one step. {@code own} leaves out Authorization and Cookie: they carry the session, which may be used again. */
    private record Values(Set<String> uses, Set<String> own, Set<String> gives) { }
    private static List<Values> values(List<FlowStep> steps) {
        return steps.stream().map(step -> {
            StoredRequestTemplate sent = step.requestTemplate();
            Set<String> own = new HashSet<>(ManualRequestTemplate.variableKeys(sent.with(sent.method(), sent.scheme(), sent.host(), sent.port(), sent.pathAndQuery(),
                    sent.headerLines().stream().filter(line -> !session(line.split(":", 2)[0])).toList(), sent.body())));
            Set<String> uses = new HashSet<>(ManualRequestTemplate.variableKeys(new StoredRequestTemplate("GET", sent.scheme(), sent.host(), sent.port(), "/", sent.headerLines(), "")));
            for (InjectRule rule : step.injectRules()) if (rule.enabled())
                (rule.target() == InjectRule.Target.REQUEST_COOKIE || rule.target() == InjectRule.Target.REQUEST_HEADER && session(rule.targetSelector()) ? uses : own).addAll(rule.referencedVariableKeys());
            uses.addAll(own);
            return new Values(uses, own, step.extractRules().stream().filter(ExtractRule::enabled).map(ExtractRule::targetVariableName).collect(Collectors.toSet()));
        }).toList();
    }
    private static boolean session(String header) { return header.strip().equalsIgnoreCase("Authorization") || header.strip().equalsIgnoreCase("Cookie"); }
    private static boolean fromEarlier(List<Values> values, int at, Set<String> names) { return values.subList(0, at).stream().anyMatch(earlier -> !Collections.disjoint(earlier.gives(), names)); }
    private static boolean sentAgain(List<FlowStep> steps, List<Values> values, int at) { return ScenarioPlanner.changesState(steps.get(at)) && fromEarlier(values, at, values.get(at).own()); }
    /** Whether a later request sends what {@code giver} gives beside a value from before it. Alone, a value of another run only makes the other run's request. */
    private static boolean mixes(List<Values> values, int giver) {
        return values.subList(giver + 1, values.size()).stream().map(Values::own).anyMatch(own -> !Collections.disjoint(values.get(giver).gives(), own)
                && values.subList(0, giver).stream().anyMatch(before -> before.gives().stream().anyMatch(name -> own.contains(name) && !values.get(giver).gives().contains(name))));
    }
    /** shortcut: a body over 64 K characters is taken to hold an id, because looking through it would hold up the list. */
    private static boolean mayHoldId(FlowStep step) {
        return step.requestTemplate().body().length() > 65_536 || !new ObjectIdentifierDetector().detect(step.requestTemplate()).isEmpty();
    }
    private static List<FlowStep> enabled(FlowDefinition flow) { return FlowStepEffective.materialize(flow).steps().stream().filter(FlowStep::enabled).toList(); }
}