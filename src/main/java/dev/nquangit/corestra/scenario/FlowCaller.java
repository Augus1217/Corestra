package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.control.StepActionType;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Sends the enabled steps of a flow once as one person. Blocking; an interrupt stops it. */
@FunctionalInterface
public interface FlowCaller {
    /**
     * @param sessionProfileId Session profile to send as; blank = as captured
     * @param variables        values the flow starts with
     */
    Called call(FlowDefinition flow, String sessionProfileId, Map<String, String> variables);

    /** @param limit asked before every request, whichever If/Then rule sends it: why it must not be sent, which ends the call; blank = send it */
    default Called call(FlowDefinition flow, String sessionProfileId, Map<String, String> variables, Function<FlowStep, String> limit) { return call(flow, sessionProfileId, variables); }

    /** Signs a person in again after an answer said that the session is gone; blank = done, else why it could not. */
    default String renew(String sessionProfileId) { return "it cannot sign in by itself"; }

    /**
     * @param records every request in the order they were sent, retries and those of triggered flows included
     * @param problem blank when every step was sent, else why the flow stopped
     * @param inner   those of {@code records} (the very objects) that belong to a flow this one triggered
     * @param acted   If/Then rules of the flow itself that ended it or did not work
     */
    record Called(List<StepExecutionRecord> records, Map<String, String> variables, String problem, Map<StepExecutionRecord, Inner> inner, List<Acted> acted) {
        public Called(List<StepExecutionRecord> records, Map<String, String> variables, String problem) { this(records, variables, problem, Map.of(), List.of()); }
        /** The rule that ended the flow (“Stop flow”), or null. */
        Acted ended() { return acted.stream().filter(each -> each.type == StepActionType.BREAK_FLOW).findFirst().orElse(null); }
    }
    /** @param via the steps that triggered the flow of {@code step}, outermost first */
    record Inner(List<FlowStep> via, FlowStep step) { }
    /** @param failed why the action did not work; blank = it did, and ended the flow */
    record Acted(String stepId, String rule, StepActionType type, String failed) { }
}
