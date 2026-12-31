package dev.nquangit.corestra.manual;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.execution.StepExecutionProgress;
import java.util.*;

/** Compact, per-run progress owned by the UI thread, independent of selection and persisted flow configuration. */
public final class ManualRunProgress {
    /** Display states distinguish execution failure, cancellation and deliberately skipped requests. */
    public enum State {
        NOT_RUN("Not run"), RUNNING("Running"), COMPLETED("Done"), FAILED("Failed"), SKIPPED("Skipped"), STOPPED("Stopped"),
        /** Answered, but not as the user would think from "Done"; the detail says why. */
        CHECK("Check");
        private final String label;
        State(String label) { this.label = label; }
        /** Returns a readable status without relying only on color. */
        public String label() { return label; }
    }
    /** Metadata for one request's latest attempt. */
    public record Status(State state, int attempt, int statusCode, String detail) {
        /** Creates a state before any request attempt. */
        public static Status initial(boolean enabled) { return new Status(enabled ? State.NOT_RUN : State.SKIPPED, 0, 0, enabled ? "Not run in this execution" : "Disabled or outside the selected range"); }
    }
    private final String flowId;
    private final Map<String, Status> states = new LinkedHashMap<>();
    private final Set<String> scheduled = new HashSet<>();
    private boolean finished;
    private String lastStarted;
    private String stoppedBefore;
    private String ended;
    private boolean endedBadly;
    private final String runId, renderStep;
    /** Step → the last finished run that was to send it. */
    private final Map<String, String> due = new HashMap<>();
    private final Map<String, Integer> order = new HashMap<>();

    /** Resets colors for a new explicit selected-step/range/full-flow run. */
    public ManualRunProgress(FlowDefinition flow, int first, int last, boolean singleStep) { this(flow, first, last, singleStep, "", null, null); }

    /**
     * Same, for the run {@code runId} of an actor whose run before was {@code previous} (nullable): tells answers that are older than
     * they should be ({@link #earlier}). {@code renderStep} (nullable) is prepared only, so no answer is due for it.
     */
    public ManualRunProgress(FlowDefinition flow, int first, int last, boolean singleStep, String runId, String renderStep, ManualRunProgress previous) {
        flowId = flow.id(); this.runId = runId; this.renderStep = renderStep;
        if (previous != null) due.putAll(previous.due);
        for (int i = 0; i < flow.steps().size(); i++) {
            var step = flow.steps().get(i); boolean enabled = i >= first && i <= last && (singleStep || step.enabled());
            states.put(step.id(), Status.initial(enabled)); order.put(step.id(), i); if (enabled) scheduled.add(step.id());
        }
    }
    /** Applies only this parent flow's events. Child flow IDs cannot overwrite parent rows. */
    public void accept(StepExecutionProgress event) {
        accept(event, false);
    }
    /** Suppresses new preparation attempts after a stop request, while retaining a response already in flight. */
    public void accept(StepExecutionProgress event, boolean cancelled) {
        if (finished || !flowId.equals(event.flowId()) || !scheduled.contains(event.stepId())) return;
        if (cancelled && (event.phase() == StepExecutionProgress.Phase.STARTED || states.get(event.stepId()).state() == State.NOT_RUN)) return;
        if (event.phase() == StepExecutionProgress.Phase.STARTED) {
            if (lastStarted != null && order.get(event.stepId()) < order.get(lastStarted)) {
                // A retry from the beginning must not leave later rows green from the previous pass.
                int from = order.get(event.stepId());
                states.replaceAll((id, old) -> scheduled.contains(id) && order.get(id) >= from ? Status.initial(true) : old);
            }
            lastStarted = event.stepId();
        }
        State state = switch (event.phase()) { case STARTED -> State.RUNNING; case COMPLETED -> State.COMPLETED; case FAILED -> State.FAILED; };
        // A render-only step was prepared on purpose and not sent: gray, not a failure.
        if (state == State.FAILED && dev.nquangit.corestra.flow.execution.StepExecutor.RENDERED_MESSAGE.equals(event.message())) state = State.SKIPPED;
        states.put(event.stepId(), new Status(state, event.attempt(), event.statusCode(), Objects.requireNonNullElse(event.message(), "")));
    }
    /** What the answers mean once the run is over: {@code why} each of these steps is not simply done. Read again, it replaces what was said before. */
    public void markCheck(Map<String, String> why) {
        states.replaceAll((id, old) -> old.state() != State.COMPLETED && old.state() != State.CHECK ? old
                : why.containsKey(id) ? new Status(State.CHECK, old.attempt(), old.statusCode(), why.get(id))
                : old.state() == State.CHECK ? new Status(State.COMPLETED, old.attempt(), old.statusCode(), "") : old);
    }
    /** Marks an unstarted scheduled request deliberately skipped at a breakpoint. */
    public void markSkipped(String stepId) {
        Status current = states.get(stepId);
        if (finished || current == null || !scheduled.contains(stepId) || current.state() != State.NOT_RUN) return;
        states.put(stepId, new Status(State.SKIPPED, 0, 0, "Skipped at breakpoint"));
    }
    /** The user ended this actor at the breakpoint on {@code stepId}, before that request. */
    public void markStopped(String stepId, String stepName) {
        if (finished || !scheduled.contains(stepId)) return;
        stoppedBefore = stepName;
        states.put(stepId, new Status(State.STOPPED, 0, 0, "Actor stopped at this breakpoint"));
    }
    /** Name of the step whose breakpoint ended this actor; null when it was not stopped at one. */
    public String stoppedBefore() { return stoppedBefore; }
    /**
     * True when the last finished run that was to send {@code stepId} did not: its newest answer is of {@code answerRunId}, a run before.
     * Runs that leave the step out change nothing; a run in progress says nothing yet.
     */
    public boolean earlier(String stepId, String answerRunId) {
        String last = due.get(stepId);
        return last != null && !last.equals(answerRunId) && !runId.equals(answerRunId);
    }
    /**
     * This actor ended before the end of its range, {@code how} as {@link ManualLaneRunner.Ended#how}: {@code badly} = with an error
     * (also one of an If/Then action after a good answer), else by a Stop flow action.
     */
    public void markEnded(String how, boolean badly) { ended = how; endedBadly = badly; }
    /** True while a request of the range was not reached. */
    public boolean unreached() { return count(State.NOT_RUN) > 0; }
    /** Prevents stale events changing a completed run; unstarted steps remain gray. */
    public void finish(boolean cancelled) {
        if (finished) return; finished = true;
        for (String id : scheduled) if (!runId.isEmpty() && !id.equals(renderStep)) due.put(id, runId);
        states.replaceAll((id, old) -> old.state() == State.RUNNING || (cancelled && id.equals(lastStarted) && old.state() == State.FAILED && old.statusCode() == 0)
                ? new Status(cancelled ? State.STOPPED : State.FAILED, old.attempt(), old.statusCode(), cancelled ? "Execution stopped" : "Execution ended before this attempt completed") : old);
    }
    /** Returns immutable display state without retaining any HTTP payloads. */
    public Map<String, Status> snapshot() { return Map.copyOf(states); }
    /** One state for the whole run (most severe first), used by the Flows list dot. */
    public State overall() {
        if (endedBadly) return State.FAILED;
        var scheduledStates = scheduled.stream().map(id -> states.get(id).state()).toList();
        for (State severe : List.of(State.FAILED, State.RUNNING, State.STOPPED, State.CHECK)) if (scheduledStates.contains(severe)) return severe;
        return !scheduledStates.isEmpty() && scheduledStates.stream().allMatch(s -> s == State.COMPLETED) ? State.COMPLETED : State.NOT_RUN;
    }
    /**
     * Compact text for an actor chip: "done/total" while running, else "3✓ 1✗ 1■" (zero counts left out; "1!" = to check), "3✓ ended" or
     * "3✓ failed" when an If/Then action ended it, "—" when nothing ran.
     */
    public String shortSummary() {
        long done = count(State.COMPLETED), failed = count(State.FAILED), stopped = count(State.STOPPED), check = count(State.CHECK);
        if (count(State.RUNNING) > 0) return done + check + "/" + scheduled.size();
        String text = ((done == 0 ? "" : done + "✓ ") + (failed == 0 ? "" : failed + "✗ ") + (check == 0 ? "" : check + "! ") + (stopped == 0 ? "" : stopped + "■ ")
                + (ended == null || endedBadly && failed > 0 ? "" : endedBadly ? "failed" : "ended")).strip();
        return text.isEmpty() ? "—" : text;
    }
    /** " · step 3 of 12" for the step started last; empty before the first one and for a single step. */
    public String position() {
        return lastStarted == null || scheduled.size() < 2 ? "" : " · step " + (order.get(lastStarted) + 1) + " of " + order.size();
    }
    private long count(State state) { return scheduled.stream().filter(id -> states.get(id).state() == state).count(); }
    /** Returns completed request count against scheduled requests; retries do not inflate the count. */
    public String summary() {
        long done = scheduled.stream().filter(id -> states.get(id).state() == State.COMPLETED).count();
        long failed = scheduled.stream().filter(id -> states.get(id).state() == State.FAILED).count();
        long stopped = scheduled.stream().filter(id -> states.get(id).state() == State.STOPPED).count();
        long check = count(State.CHECK);
        return done + check + "/" + scheduled.size() + " done" + (check == 0 ? "" : " · " + check + " to check") + (failed == 0 ? "" : " · " + failed + " failed") + (stopped == 0 ? "" : " · " + stopped + " stopped")
                + (ended == null ? "" : " · " + ended);
    }
}
