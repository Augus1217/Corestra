package dev.nquangit.corestra.scenario;

import java.util.List;
import java.util.Map;

/** For tests of other packages: the values a list is sent as. */
public final class ScenarioPlannerValues {
    private ScenarioPlannerValues() { }
    public static List<String> of(String list, Map<String, String> given) { return ScenarioPlanner.values(list, given); }
    public static List<String> of(String list) { return ScenarioPlanner.values(list, Map.of()); }
}
