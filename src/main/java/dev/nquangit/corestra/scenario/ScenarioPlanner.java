package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/** Checks a scenario with its setup and turns it into cases, one at a time (nothing is generated ahead). */
public final class ScenarioPlanner {
    private final Function<String, Optional<ProjectFunction>> functions;
    private final Function<String, Optional<FlowDefinition>> flows;

    public ScenarioPlanner(Function<String, Optional<ProjectFunction>> functions, Function<String, Optional<FlowDefinition>> flows) {
        this.functions = functions; this.flows = flows;
    }

    /** Problems of the scenario file itself, without any project; empty = valid. */
    public static List<String> problems(Scenario scenario) { throw new UnsupportedOperationException(); }

    /** @param problems why Test cannot start (scenario and setup), empty = ready; cases/requests count the whole plan incl. value reads */
    public record Estimate(List<String> problems, long cases, long requests) { }
    public Estimate estimate(Scenario scenario, ScenarioSetup setup) { throw new UnsupportedOperationException(); }

    /** One possible mutation of a step of the flow behind {@code function}; {@code on} = not skipped in the setup. */
    public record Cell(Scenario.Change change, String stepId, String stepLabel, boolean on) {
        public String key() { return change + ":" + stepId; }
    }
    /** Every change that makes sense for each step of the bound flow, all kinds; empty while the function is not bound. */
    public List<Cell> cells(String function, ScenarioSetup setup) { throw new UnsupportedOperationException(); }
}
