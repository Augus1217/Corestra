package dev.nquangit.corestra.scenario;

import java.util.function.Consumer;

/** Runs a scenario on the calling thread; interrupt that thread to stop. Never touches Swing. */
public final class ScenarioRunner {
    private final ScenarioPlanner planner;
    private final FlowCaller caller;

    public ScenarioRunner(ScenarioPlanner planner, FlowCaller caller) { this.planner = planner; this.caller = caller; }

    public enum End { DONE, STOPPED, REQUEST_LIMIT, FAILED }
    /** @param note why the run ended early, else blank */
    public record Summary(End end, int cases, int requests, String note) { }
    /** Live counts, sent after every flow call. */
    public record Progress(int cases, int requests, String running) { }

    public Summary run(Scenario scenario, ScenarioSetup setup, Consumer<ScenarioResult> results, Consumer<Progress> progress) {
        throw new UnsupportedOperationException();
    }
}
