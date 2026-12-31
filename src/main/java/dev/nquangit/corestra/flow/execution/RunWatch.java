package dev.nquangit.corestra.flow.execution;

import dev.nquangit.corestra.flow.FlowStep;

import java.util.List;

/** Follows one run through its retries and the flows it triggers, which the result of the run does not show. */
public interface RunWatch {
    /** Asked before each request: why it must not be sent, which ends the run as failed; blank = send it. */
    String stop(FlowStep step);

    /** @param via the steps whose “Trigger flow” led to this one, outermost first; empty = a step of the flow itself */
    void sent(List<FlowStep> via, FlowStep step, StepExecutionRecord record);
}
