package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;

import java.util.List;
import java.util.Map;

/** Sends the enabled steps of a flow once as one person. Blocking; an interrupt stops it. */
@FunctionalInterface
public interface FlowCaller {
    /**
     * @param sessionProfileId Session profile to send as; blank = as captured
     * @param variables        values the flow starts with
     */
    Called call(FlowDefinition flow, String sessionProfileId, Map<String, String> variables);

    /** Signs a person in again after an answer said that the session is gone; blank = done, else why it could not. */
    default String renew(String sessionProfileId) { return "it cannot sign in by itself"; }

    /** @param problem blank when every step was sent, else why the flow stopped */
    record Called(List<StepExecutionRecord> records, Map<String, String> variables, String problem) { }
}
