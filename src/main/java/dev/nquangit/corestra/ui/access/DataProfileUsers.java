package dev.nquangit.corestra.ui.access;

import dev.nquangit.corestra.access.data.DataProfile;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.FlowStepEffective;
import dev.nquangit.corestra.flow.execution.FlowInputValidator;
import dev.nquangit.corestra.http.transform.ProfileValues;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * What reads a Data Profile outside Access Testing.
 *
 * @param senders Auto Triggers, and flows that read {@code {{profile.<name>.data.*}}}: without it they do not send
 * @param actors  Manual Testing actors: they keep the values already loaded
 */
public record DataProfileUsers(List<String> senders, List<String> actors) {
    static final DataProfileUsers NONE = new DataProfileUsers(List.of(), List.of());

    /** Flows, steps, rules and triggers that are off are left out. Burp requests cannot be listed. */
    public static DataProfileUsers of(DataProfile profile, List<FlowDefinition> flowise, List<FlowDefinition> manual, List<String> actors) {
        List<String> senders = new ArrayList<>();
        for (FlowDefinition flow : flowise) {
            if (!flow.enabled()) continue;
            for (FlowStep step : flow.steps()) {
                if (step.enabled() && step.triggerRule() != null && step.triggerRule().enabled()
                        && profile.id().equals(step.triggerRule().inputBindings().dataProfileId())) {
                    senders.add("Auto Trigger of \"" + flow.name() + "\" (" + step.name() + ")");
                }
            }
            if (reads(flow, profile, false)) senders.add("flow \"" + flow.name() + "\"");
        }
        for (FlowDefinition flow : manual) {
            if (flow.enabled() && reads(flow, profile, true)) senders.add("Manual flow \"" + flow.name() + "\"");
        }
        return new DataProfileUsers(senders, actors);
    }

    List<String> names() {
        return Stream.concat(senders.stream(), actors.stream()).toList();
    }

    private static boolean reads(FlowDefinition flow, DataProfile profile, boolean manual) {
        return flow.steps().stream().filter(FlowStep::enabled).map(step -> FlowStepEffective.of(flow, step))
                .map(step -> manual && !step.manualInjectRulesEnabled() ? step.withInjectRules(List.of()) : step)
                .flatMap(step -> FlowInputValidator.profileKeys(step, manual).stream())
                .anyMatch(key -> ProfileValues.reads(key, profile.name(), "data"));
    }
}
