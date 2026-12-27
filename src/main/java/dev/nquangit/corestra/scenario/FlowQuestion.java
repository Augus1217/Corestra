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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Questions a flow can be asked without building a scenario first; each becomes an ordinary scenario. Sends and stores nothing. */
public enum FlowQuestion {
    OTHER_PERSON("Can another person use my requests?", "another person",
            "Sends each request that holds an id or a value of an earlier step as the other person, one per case, and all others as me. A request that is not refused is a “Check”: compare the two answers."),
    AT_ONCE("Can it be done twice at the same time?", "at the same time",
            "Runs the flow once up to its last request that changes something. Then that request is sent several times at the same moment, with the same values. More than one accepted is a “Check”: look at what each call really did."),
    REUSE("Can a used value be used again?", "used values again",
            "Sends each request that changes something once more with the values it has already used, then sends a value of one run together with those of another, such as the code of another order. What goes through is a “Check”: some values may be used again.");

    /** Name of the scenario function that stands for the flow. */
    public static final String ACTION = "action";
    private final String text, name, about;
    FlowQuestion(String text, String name, String about) { this.text = text; this.name = name; this.about = about; }

    public String text() { return text; }

    /** @param function an existing function of the flow, or a new one that is not stored yet */
    public record Draft(Scenario scenario, ProjectFunction function, ScenarioSetup setup) { }

    /** Why this question shows nothing about the flow; blank = it can be asked. Called while a menu opens, so it must stay quick. */
    public String whyNot(FlowDefinition flow) {
        List<FlowStep> steps = enabled(flow);
        if (steps.isEmpty()) return "the flow has no step that is on";
        List<Values> values = this == AT_ONCE ? List.of() : values(steps);
        return switch (this) {
            case AT_ONCE -> ScenarioPlanner.decider(steps) == null ? "every step only reads" : "";
            case REUSE -> IntStream.range(0, steps.size()).anyMatch(at -> sentAgain(steps, values, at) || mixes(values, at)) ? "" : "no request that changes something sends an earlier value, except a session";
            case OTHER_PERSON -> IntStream.range(0, steps.size()).anyMatch(at -> fromEarlier(values, at, values.get(at).uses())) || steps.stream().anyMatch(FlowQuestion::mayHoldId)
                    ? "" : "no request holds an id or a value of an earlier step";
        };
    }

    /** The same flow and question always give the same scenario id, so asking again finds the scenario made before. */
    public String scenarioId(FlowDefinition flow) {
        return "flow." + name().toLowerCase(Locale.ROOT).replace('_', '-') + "." + flow.id().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "-");
    }

    public Draft draft(FlowDefinition flow, List<ProjectFunction> known) {
        ProjectFunction function = known.stream().filter(each -> flow.id().equals(each.flowId())).findFirst()
                .orElseGet(() -> new ProjectFunction(UUID.randomUUID().toString(), flow.name(), flow.id(), Map.of(), Map.of()));
        Scenario scenario = Scenario.create(scenarioId(flow), flow.name() + ": " + name).withAbout(about)
                .withFunctions(List.of(new Scenario.Fn(ACTION, List.of(), List.of(), "The flow this question is about.")));
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of(ACTION, new ScenarioSetup.Passed(function.id(), Map.of())));
        if (this == AT_ONCE) return new Draft(scenario.withInputs(List.of(new Scenario.Input("times", "10", "How often the last request that changes something is sent at once, at most 30.")))
                .withRun(List.of(Scenario.Block.repeat("{{times}}", List.of(Scenario.Block.call(ACTION, null, Map.of()).withAllow("1"))).withTogether(true).withPrepareOnce(true))), function, setup);
        scenario = scenario.withRun(List.of(Scenario.Block.mutate(ACTION, changes())));
        if (this == OTHER_PERSON) return new Draft(scenario.withRules(List.of(Scenario.Rule.refused(Scenario.Who.OTHER))), function, setup);
        // The changes that say nothing about a used value start switched off; they can be switched on under Steps.
        List<FlowStep> steps = enabled(flow); List<Values> values = values(steps); List<String> off = new ArrayList<>();
        for (int at = 0; at < steps.size(); at++) {
            if (!sentAgain(steps, values, at)) off.add(new ScenarioPlanner.Cell(Scenario.Change.REPEAT, steps.get(at).id(), "", false).key());
            if (!mixes(values, at)) off.add(new ScenarioPlanner.Cell(Scenario.Change.BORROW, steps.get(at).id(), "", false).key());
        }
        return new Draft(scenario, function, setup.withSkippedCells(off));
    }

    private List<Scenario.Change> changes() { return this == REUSE ? List.of(Scenario.Change.REPEAT, Scenario.Change.BORROW) : List.of(Scenario.Change.OTHER_PERSON); }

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
    /** shortcut: a body over 64 K characters is taken to hold an id, because looking through it would hold up the menu. */
    private static boolean mayHoldId(FlowStep step) {
        return step.requestTemplate().body().length() > 65_536 || !new ObjectIdentifierDetector().detect(step.requestTemplate()).isEmpty();
    }
    private static List<FlowStep> enabled(FlowDefinition flow) { return FlowStepEffective.materialize(flow).steps().stream().filter(FlowStep::enabled).toList(); }
}
