package dev.nquangit.corestra.scenario;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What one project fills in for one scenario.
 *
 * @param functions    scenario function name → the project function passed for it
 * @param inputs       input name → value (absent = the scenario's default)
 * @param me           Session profile id sent as "me"; blank = requests go out as captured
 * @param other        Session profile id sent as "other"; blank = not chosen
 * @param skippedCells {@code CHANGE:stepId} pairs of Mutate blocks switched off in this project
 * @param maxRequests  a run stops at this many requests
 * @param waitMillis   wait before values are read after a case
 * @param before       project function that puts things back before every case (no parameters); blank = none
 */
public record ScenarioSetup(Map<String, Passed> functions, Map<String, String> inputs, String me, String other,
                            List<String> skippedCells, int maxRequests, int waitMillis, String before) {
    public static final int DEFAULT_MAX_REQUESTS = 500;

    public ScenarioSetup {
        functions = functions == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(functions));
        inputs = inputs == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(inputs));
        me = me == null ? "" : me; other = other == null ? "" : other;
        skippedCells = skippedCells == null ? List.of() : List.copyOf(skippedCells);
        maxRequests = maxRequests <= 0 ? DEFAULT_MAX_REQUESTS : Math.min(maxRequests, 20_000);
        waitMillis = Math.clamp(waitMillis, 0, 60_000);
        before = before == null ? "" : before;
    }

    /** {@code names}: scenario parameter/result name → name in the project function, only where they differ. */
    public record Passed(String functionId, Map<String, String> names) {
        public Passed { names = names == null ? Map.of() : Map.copyOf(names); }
        public String name(String scenarioName) { return names.getOrDefault(scenarioName, scenarioName); }
    }

    public static ScenarioSetup empty() { return new ScenarioSetup(null, null, "", "", null, 0, 0, ""); }
    public ScenarioSetup withFunctions(Map<String, Passed> value) { return new ScenarioSetup(value, inputs, me, other, skippedCells, maxRequests, waitMillis, before); }
    public ScenarioSetup withInputs(Map<String, String> value) { return new ScenarioSetup(functions, value, me, other, skippedCells, maxRequests, waitMillis, before); }
    public ScenarioSetup withPeople(String me, String other) { return new ScenarioSetup(functions, inputs, me, other, skippedCells, maxRequests, waitMillis, before); }
    public ScenarioSetup withSkippedCells(List<String> value) { return new ScenarioSetup(functions, inputs, me, other, value, maxRequests, waitMillis, before); }
    public ScenarioSetup withBefore(String functionId) { return new ScenarioSetup(functions, inputs, me, other, skippedCells, maxRequests, waitMillis, functionId); }
    public ScenarioSetup withLimits(int maxRequests, int waitMillis) { return new ScenarioSetup(functions, inputs, me, other, skippedCells, maxRequests, waitMillis, before); }
}
