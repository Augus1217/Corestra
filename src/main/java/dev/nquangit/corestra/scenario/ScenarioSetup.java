package dev.nquangit.corestra.scenario;

import com.fasterxml.jackson.annotation.JsonInclude;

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
 * @param maxDeciding  how often the step that decides (the last one that changes something) may be sent in one run; 0 = as often as planned
 * @param mustRefuse   changes the user says the server must refuse ({@link #refusalKey}): accepting one breaks a rule
 * @param allowed      findings the user looked at and accepts as right for this app
 * @param people       person the scenario names → Session profile id; absent = not chosen yet
 * @param recheck      whether a broken rule is tried once more on its own; null = when the lists make more than {@link ScenarioPlanner#LONG_LIST} cases
 */
public record ScenarioSetup(Map<String, Passed> functions, Map<String, String> inputs, String me, String other,
                            List<String> skippedCells, int maxRequests, int waitMillis, String before, List<String> mustRefuse, int maxDeciding,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Allowed> allowed,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> people,
                            @JsonInclude(JsonInclude.Include.NON_NULL) Boolean recheck) {
    public static final int DEFAULT_MAX_REQUESTS = 500, MAX_REQUESTS = 50_000;

    public ScenarioSetup {
        functions = functions == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(functions));
        inputs = inputs == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(inputs));
        me = me == null ? "" : me; other = other == null ? "" : other;
        skippedCells = skippedCells == null ? List.of() : List.copyOf(skippedCells);
        maxRequests = maxRequests <= 0 ? DEFAULT_MAX_REQUESTS : Math.min(maxRequests, MAX_REQUESTS);
        waitMillis = Math.clamp(waitMillis, 0, 60_000);
        before = before == null ? "" : before;
        mustRefuse = mustRefuse == null ? List.of() : List.copyOf(mustRefuse);
        maxDeciding = Math.clamp(maxDeciding, 0, MAX_REQUESTS);
        allowed = allowed == null ? List.of() : List.copyOf(allowed);
        people = people == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(people));
    }

    /** Session profile id of a person; blank = as captured for me, not chosen for everybody else. */
    public String person(Scenario.Who who) { return who == Scenario.Who.ME ? me : who == Scenario.Who.OTHER ? other : people.getOrDefault(who.name(), ""); }
    public ScenarioSetup withPerson(Scenario.Who who, String profileId) {
        String id = profileId == null ? "" : profileId;
        if (who == Scenario.Who.ME) return withPeople(id, other);
        if (who == Scenario.Who.OTHER) return withPeople(me, id);
        Map<String, String> next = new LinkedHashMap<>(people);
        if (id.isBlank()) next.remove(who.name()); else next.put(who.name(), id);
        return new ScenarioSetup(functions, inputs, me, other, skippedCells, maxRequests, waitMillis, before, mustRefuse, maxDeciding, allowed, next, recheck);
    }

    public ScenarioSetup(Map<String, Passed> functions, Map<String, String> inputs, String me, String other, List<String> skippedCells, int maxRequests, int waitMillis, String before) {
        this(functions, inputs, me, other, skippedCells, maxRequests, waitMillis, before, List.of(), 0, List.of(), Map.of(), null);
    }

    /** The entry of {@link #mustRefuse} for a case: its change of a step, or the case itself where no step is changed. */
    public static String refusalKey(String cell, String label) { return cell.isBlank() ? "CASE:" + label : cell; }

    /** {@code names}: scenario parameter/result name → name in the project function, only where they differ. */
    public record Passed(String functionId, Map<String, String> names) {
        public Passed { names = names == null ? Map.of() : Map.copyOf(names); }
        public String name(String scenarioName) { return names.getOrDefault(scenarioName, scenarioName); }
    }

    public static ScenarioSetup empty() { return new ScenarioSetup(null, null, "", "", null, 0, 0, ""); }
    public ScenarioSetup withFunctions(Map<String, Passed> value) { return new ScenarioSetup(value, inputs, me, other, skippedCells, maxRequests, waitMillis, before, mustRefuse, maxDeciding, allowed, people, recheck); }
    public ScenarioSetup withInputs(Map<String, String> value) { return new ScenarioSetup(functions, value, me, other, skippedCells, maxRequests, waitMillis, before, mustRefuse, maxDeciding, allowed, people, recheck); }
    public ScenarioSetup withPeople(String me, String other) { return new ScenarioSetup(functions, inputs, me, other, skippedCells, maxRequests, waitMillis, before, mustRefuse, maxDeciding, allowed, people, recheck); }
    public ScenarioSetup withSkippedCells(List<String> value) { return new ScenarioSetup(functions, inputs, me, other, value, maxRequests, waitMillis, before, mustRefuse, maxDeciding, allowed, people, recheck); }
    public ScenarioSetup withBefore(String functionId) { return new ScenarioSetup(functions, inputs, me, other, skippedCells, maxRequests, waitMillis, functionId, mustRefuse, maxDeciding, allowed, people, recheck); }
    public ScenarioSetup withMustRefuse(List<String> value) { return new ScenarioSetup(functions, inputs, me, other, skippedCells, maxRequests, waitMillis, before, value, maxDeciding, allowed, people, recheck); }
    public ScenarioSetup withMaxDeciding(int value) { return new ScenarioSetup(functions, inputs, me, other, skippedCells, maxRequests, waitMillis, before, mustRefuse, value, allowed, people, recheck); }
    public ScenarioSetup withLimits(int maxRequests, int waitMillis) { return new ScenarioSetup(functions, inputs, me, other, skippedCells, maxRequests, waitMillis, before, mustRefuse, maxDeciding, allowed, people, recheck); }
    public ScenarioSetup withAllowed(List<Allowed> value) { return new ScenarioSetup(functions, inputs, me, other, skippedCells, maxRequests, waitMillis, before, mustRefuse, maxDeciding, value, people, recheck); }
    public ScenarioSetup withRecheck(Boolean value) { return new ScenarioSetup(functions, inputs, me, other, skippedCells, maxRequests, waitMillis, before, mustRefuse, maxDeciding, allowed, people, value); }
}
