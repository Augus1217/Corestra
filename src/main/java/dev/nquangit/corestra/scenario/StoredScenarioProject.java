package dev.nquangit.corestra.scenario;

import burp.api.montoya.persistence.PersistedObject;
import burp.api.montoya.persistence.Persistence;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.persistence.Quarantine;
import dev.nquangit.corestra.persistence.StoredJson;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Project-scoped JSON store for scenario functions and tests. A change is stored first and only then seen by readers, which never wait for a save. */
public final class StoredScenarioProject implements ScenarioProject {
    public static final String STORAGE_KEY = "corestra.scenarios";
    /** The functions made of steps, as a list of their own: an older Corestra, which does not know them, leaves it alone. */
    public static final String STEPS_KEY = STORAGE_KEY + ".steps";
    private static final String WHAT = "Scenarios";
    private static final ObjectMapper JSON = StoredJson.mapper(WHAT);
    private final PersistedObject data;

    /** What the two stored texts say; null = nothing stored. Never changed, only replaced. */
    private record Content(String raw, String steps, Map<String, ProjectFunction> functions, Map<String, ScenarioTest> tests) { boolean says(String raw, String steps) { return Objects.equals(raw, this.raw) && Objects.equals(steps, this.steps); } }
    private volatile Content content = new Content(null, null, new LinkedHashMap<>(), new LinkedHashMap<>());
    /** The save under way: its text may be visible in the project before {@link #content} is replaced. */
    private volatile Content storing;

    public StoredScenarioProject(Persistence persistence) {
        data = Objects.requireNonNull(persistence, "persistence").extensionData();
        content();
    }

    /** A project import or Danger Zone writes the stored text directly: read it again when it is not the one seen last. */
    private Content content() {
        for (int i = 0; i < 2; i++) { // a save may end between the first two reads
            String raw = data.getString(STORAGE_KEY), steps = data.getString(STEPS_KEY);
            Content next = storing, now = content;
            if (next != null && next.says(raw, steps)) return next;
            if (now.says(raw, steps)) return now;
        }
        return read();
    }

    private synchronized Content read() {
        String raw = data.getString(STORAGE_KEY), steps = data.getString(STEPS_KEY);
        if (content.says(raw, steps)) return content;
        Map<String, ProjectFunction> functions = new LinkedHashMap<>();
        Map<String, ScenarioTest> tests = new LinkedHashMap<>();
        if (raw != null && !raw.isBlank()) try {
            Document document = document(JSON.readTree(raw), raw);
            if (document != null) {
                document.functions().forEach(function -> { if (function != null && function.id() != null && !function.id().isBlank()) functions.put(function.id(), function); });
                document.tests().forEach(test -> { if (test != null && !test.id().isBlank()) tests.put(test.id(), test); });
                // Before tests existed a project had one setup per scenario, under the scenario's id. The test keeps that id, so its last run is still found.
                document.setups().forEach((id, setup) -> {
                    if (id == null || id.isBlank() || setup == null || tests.containsKey(id)) return;
                    if (!setup.equals(ScenarioSetup.empty()) || data.getString(RUN_KEY + id) != null) tests.put(id, new ScenarioTest(id, id, null, setup));
                });
            }
        } catch (Exception unreadable) {
            Quarantine.move(data, WHAT, STORAGE_KEY, STORAGE_KEY + ".quarantine", raw, unreadable);
            raw = data.getString(STORAGE_KEY);
        }
        if (steps != null && !steps.isBlank()) try {
            for (ProjectFunction function : JSON.readValue(steps, ProjectFunction[].class)) if (function != null && function.ofSteps() && function.id() != null && !function.id().isBlank()) functions.put(function.id(), function);
        } catch (Exception unreadable) {
            Quarantine.move(data, WHAT, STEPS_KEY, STEPS_KEY + ".quarantine", steps, unreadable);
            steps = data.getString(STEPS_KEY);
        }
        return content = new Content(raw, steps, functions, tests);
    }

    /** A scenario copy that this version cannot read (a newer Corestra wrote it) costs only that copy, not every test and function; what was stored is set aside first. */
    private Document document(JsonNode root, String raw) throws java.io.IOException {
        try { return JSON.treeToValue(root, Document.class); }
        catch (java.io.IOException unreadable) {
            boolean dropped = false;
            for (JsonNode test : root.path("tests")) if (test instanceof ObjectNode one && one.hasNonNull("scenario")) {
                try { JSON.treeToValue(one.get("scenario"), Scenario.class); }
                catch (java.io.IOException copy) {
                    one.remove("scenario"); dropped = true;
                    CorestraLog.warn(CorestraLog.Area.SCENARIOS, WHAT, "A test lost the scenario copy it kept, because this version cannot read it. It uses the scenario of the library, if it is there. The original is under Project > Danger Zone > Recovered data", CorestraLog.details("Scenario", one.path("scenarioId").asText(), "Problem", copy.getMessage()));
                }
            }
            if (!dropped) throw unreadable;
            Document rest = JSON.treeToValue(root, Document.class);
            String aside = STORAGE_KEY + ".quarantine";
            if (!raw.equals(data.getString(aside))) Quarantine.move(data, WHAT, null, aside, raw, unreadable); // the next save would be without the copy
            return rest;
        }
    }

    /**
     * A document from before tests existed, with each setup that fills something in as the test it becomes when it is read; so two
     * versions can be merged. The other setups stay: only a stored run says whether they are a test.
     */
    public static JsonNode withTests(JsonNode document) {
        if (!(document instanceof ObjectNode) || !(document.get("setups") instanceof ObjectNode setups) || setups.isEmpty()) return document;
        try {
            ObjectNode out = document.deepCopy(), left = JSON.createObjectNode();
            ArrayNode tests = JSON.createArrayNode();
            java.util.Set<String> known = new java.util.HashSet<>();
            for (JsonNode test : document.path("tests")) { tests.add(test); known.add(test.path("id").asText()); }
            for (Map.Entry<String, JsonNode> each : setups.properties()) {
                ScenarioSetup setup = JSON.treeToValue(each.getValue(), ScenarioSetup.class);
                if (setup == null || setup.equals(ScenarioSetup.empty())) left.set(each.getKey(), each.getValue());
                else if (known.add(each.getKey())) tests.add(JSON.<JsonNode>valueToTree(new ScenarioTest(each.getKey(), each.getKey(), null, setup)));
            }
            out.set("tests", tests);
            out.set("setups", left);
            return out;
        } catch (java.io.IOException unreadable) { return document; } // reading it says what is wrong
    }

    @Override public List<ProjectFunction> functions() { return List.copyOf(content().functions().values()); }
    @Override public Optional<ProjectFunction> function(String id) { return Optional.ofNullable(content().functions().get(id)); }

    @Override public void saveFunction(ProjectFunction function) { save(List.of(function), List.of()); }
    @Override public synchronized void save(Collection<ProjectFunction> functions, Collection<ScenarioTest> tests) {
        if (functions.stream().anyMatch(function -> function.id() == null || function.id().isBlank())) throw new IllegalArgumentException("Function id must not be blank");
        if (tests.stream().anyMatch(test -> test.id().isBlank())) throw new IllegalArgumentException("Test id must not be blank");
        Content now = read();
        Map<String, ProjectFunction> allFunctions = new LinkedHashMap<>(now.functions());
        functions.forEach(function -> allFunctions.put(function.id(), function));
        Map<String, ScenarioTest> allTests = new LinkedHashMap<>(now.tests());
        tests.forEach(test -> allTests.put(test.id(), test));
        store(allFunctions, allTests);
    }

    @Override public synchronized void deleteFunction(String id) {
        Content now = read();
        Map<String, ProjectFunction> functions = new LinkedHashMap<>(now.functions());
        if (functions.remove(id) == null) return;
        store(functions, now.tests()); // the tests keep their choice: a deleted function has to be said, an empty one would only leave rules out
    }

    @Override public List<ScenarioTest> tests() { return List.copyOf(content().tests().values()); }
    @Override public Optional<ScenarioTest> test(String id) { return Optional.ofNullable(content().tests().get(id)); }
    @Override public synchronized void deleteTest(String id) {
        Content now = read();
        Map<String, ScenarioTest> tests = new LinkedHashMap<>(now.tests());
        if (tests.remove(id) != null) store(now.functions(), tests);
        saveRun(id, null);
    }

    /** One entry per test, so that a run rewrites only its own results. */
    static final String RUN_KEY = STORAGE_KEY + ".run.";

    @Override public Optional<ScenarioRun> lastRun(String testId) {
        String key = RUN_KEY + testId, raw = data.getString(key);
        if (raw == null || raw.isBlank()) return Optional.empty();
        try { return Optional.ofNullable(JSON.readValue(raw, ScenarioRun.class)); }
        catch (Exception unreadable) {
            Quarantine.move(data, "Scenario results", key, key + ".quarantine", raw, unreadable);
            return Optional.empty();
        }
    }

    @Override public void saveRun(String testId, ScenarioRun run) {
        if (run == null) { data.deleteString(RUN_KEY + testId); return; }
        try { data.setString(RUN_KEY + testId, JSON.writeValueAsString(run.forStorage())); }
        catch (Exception failed) { throw new IllegalStateException("Could not store the results", failed); }
    }

    /** Called with the lock held. */
    private void store(Map<String, ProjectFunction> functions, Map<String, ScenarioTest> tests) {
        try {
            Map<Boolean, List<ProjectFunction>> kinds = functions.values().stream().collect(java.util.stream.Collectors.partitioningBy(ProjectFunction::ofSteps));
            String text = kinds.get(false).isEmpty() && tests.isEmpty() ? null : JSON.writeValueAsString(new Document(kinds.get(false), new ArrayList<>(tests.values()), null)), steps = kinds.get(true).isEmpty() ? null : JSON.writeValueAsString(kinds.get(true));
            Content next = new Content(text, steps, functions, tests), now = content;
            storing = next;
            if (!Objects.equals(steps, now.steps())) put(STEPS_KEY, steps); // first: a test of the other text may use one of them
            if (!Objects.equals(text, now.raw())) put(STORAGE_KEY, text);
            content = next;
        } catch (Exception failed) {
            throw new IllegalStateException("the project did not store it" + (failed.getMessage() == null || failed.getMessage().isBlank() ? "" : ": " + failed.getMessage()), failed);
        } finally { storing = null; }
    }

    private void put(String key, String text) { if (text == null) data.deleteString(key); else data.setString(key, text); }

    /** @param setups only read, see {@link #read()} */
    private record Document(List<ProjectFunction> functions, List<ScenarioTest> tests, @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY) Map<String, ScenarioSetup> setups) {
        private Document { functions = functions == null ? List.of() : functions; tests = tests == null ? List.of() : tests; setups = setups == null ? Map.of() : setups; }
    }
}
