package dev.nquangit.corestra.scenario;

import java.util.List;
import java.util.Optional;

/** Functions and per-scenario setups of the current Burp project (extension data). Thread-safe. */
public interface ScenarioProject {
    List<ProjectFunction> functions();
    Optional<ProjectFunction> function(String id);
    void saveFunction(ProjectFunction function);
    void deleteFunction(String id);
    /** Never null; {@link ScenarioSetup#empty()} when the scenario was never set up here. */
    ScenarioSetup setup(String scenarioId);
    void saveSetup(String scenarioId, ScenarioSetup setup);
    /** The last run stored for the scenario; request texts of OK cases are not in it. */
    Optional<ScenarioRun> lastRun(String scenarioId);
    /** {@code run} null = forget it. */
    void saveRun(String scenarioId, ScenarioRun run);
}
