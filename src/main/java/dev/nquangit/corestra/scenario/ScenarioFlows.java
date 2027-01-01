package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowGroup;
import dev.nquangit.corestra.flow.FlowGroups;
import dev.nquangit.corestra.flow.FlowStepEffective;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/** The flows a function can be made of: Flowise flows, then Manual Testing flows (their requests hold {@code {{variables}}}). */
public final class ScenarioFlows {
    private final Supplier<List<FlowDefinition>> flowise, manual;
    private final Supplier<List<FlowGroup>> manualGroups;

    public ScenarioFlows(Supplier<List<FlowDefinition>> flowise, Supplier<List<FlowDefinition>> manual, Supplier<List<FlowGroup>> manualGroups) {
        this.flowise = Objects.requireNonNull(flowise); this.manual = Objects.requireNonNull(manual); this.manualGroups = Objects.requireNonNull(manualGroups);
    }

    public List<FlowDefinition> all() {
        List<FlowDefinition> all = new ArrayList<>(flowise.get());
        manual.get().stream().map(ScenarioFlows::asManualSendsIt).forEach(all::add);
        return List.copyOf(all);
    }

    public Optional<FlowDefinition> resolve(String id) {
        return find(flowise, id).or(() -> find(manual, id).map(ScenarioFlows::asManualSendsIt));
    }

    /** See {@link FunctionSlots#notGiven}; when the flow is gone, that is what stops a call, not a value it does not give. */
    public java.util.Map<String, FunctionSlots.NotGiven> notGiven(ProjectFunction function) {
        if (function.ofSteps()) return java.util.Map.of();
        return resolve(function.flowId()).map(flow -> FunctionSlots.notGiven(flow, function)).orElseGet(() -> {
            java.util.Map<String, FunctionSlots.NotGiven> all = new java.util.HashMap<>();
            function.params().keySet().forEach(param -> all.put(param, new FunctionSlots.NotGiven(null, "as captured")));
            return all;
        });
    }

    public boolean manual(String id) { return find(flowise, id).isEmpty() && find(manual, id).isPresent(); }

    /** "Group → Flow", with "Manual Testing · " before the flows of that tab. */
    public String label(FlowDefinition flow) {
        return manual(flow.id()) ? "Manual Testing · " + FlowGroups.displayName(flow, manualGroups.get()) : FlowGroups.displayName(flow);
    }

    private static Optional<FlowDefinition> find(Supplier<List<FlowDefinition>> flows, String id) {
        return flows.get().stream().filter(flow -> flow.id().equals(id)).findFirst();
    }

    /** Manual Testing ignores the inject rules of a step whose rules are switched off; without them the switch may go on for a scenario's own values. */
    private static FlowDefinition asManualSendsIt(FlowDefinition source) {
        if (source.steps().stream().allMatch(step -> step.manualInjectRulesEnabled())) return source;
        FlowDefinition flow = FlowStepEffective.materialize(source);
        return new FlowDefinition(flow.id(), flow.name(), flow.description(), flow.enabled(), flow.steps().stream()
                .map(step -> step.manualInjectRulesEnabled() ? step : step.withInjectRules(List.of()).withManualInjectRulesEnabled(true)).toList(),
                flow.rules(), flow.aggregation(), flow.triggerConfig());
    }
}
