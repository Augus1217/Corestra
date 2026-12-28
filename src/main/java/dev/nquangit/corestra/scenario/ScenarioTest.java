package dev.nquangit.corestra.scenario;

/**
 * One scenario used on this project's flows. The scenario itself is shared and never changed by a test; what this project fills
 * in, and what it switches off, is only here.
 *
 * @param scenario the scenario as it was when the test was prepared or last ran, so that the results can still be read and the
 *                 test still runs when its file is missing; null = not kept yet
 */
public record ScenarioTest(String id, String scenarioId, Scenario scenario, ScenarioSetup setup) {
    public ScenarioTest {
        id = id == null ? "" : id; scenarioId = scenarioId == null ? "" : scenarioId;
        setup = setup == null ? ScenarioSetup.empty() : setup;
    }
    public ScenarioTest withSetup(ScenarioSetup setup) { return new ScenarioTest(id, scenarioId, scenario, setup); }
    public ScenarioTest withScenario(Scenario scenario) { return new ScenarioTest(id, scenarioId, scenario, setup); }
}
