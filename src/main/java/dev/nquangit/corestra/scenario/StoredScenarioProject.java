package dev.nquangit.corestra.scenario;

import burp.api.montoya.persistence.PersistedObject;
import burp.api.montoya.persistence.Persistence;
import com.fasterxml.jackson.databind.ObjectMapper;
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
    private static final String WHAT = "Scenarios";
    private static final ObjectMapper JSON = StoredJson.mapper(WHAT);
    private final PersistedObject data;

    /** What one stored text says; {@code raw} null = nothing stored. Never changed, only replaced. */
    private record Content(String raw, Map<String, ProjectFunction> functions, Map<String, ScenarioTest> tests) { }
    private volatile Content content = new Content(null, new LinkedHashMap<>(), new LinkedHashMap<>());
    /** The save under way: its text may be visible in the project before {@link #content} is replaced. */
    private volatile Content storing;

    public StoredScenarioProject(Persistence persistence) {
        data = Objects.requireNonNull(persistence, "persistence").extensionData();
        content();
    }

    /** A project import or Danger Zone writes the stored text directly: read it again when it is not the one seen last. */
    private Content content() {
        for (int i = 0; i < 2; i++) { // a save may end between the first two reads
            String raw = data.getString(STORAGE_KEY);
            Content next = storing, now = content;
            if (next != null && Objects.equals(raw, next.raw())) return next;
            if (Objects.equals(raw, now.raw())) return now;
        }
        return read();
    }

    private synchronized Content read() {
        String raw = data.getString(STORAGE_KEY);
        if (Objects.equals(raw, content.raw())) return content;
        Map<String, ProjectFunction> functions = new LinkedHashMap<>();
        Map<String, ScenarioTest> tests = new LinkedHashMap<>();
        if (raw != null && !raw.isBlank()) try {
            Document document = JSON.readValue(raw, Document.class);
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
        return content = new Content(raw, functions, tests);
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
        Map<String, ScenarioTest> tests = new LinkedHashMap<>(now.tests());
        tests.replaceAll((test, value) -> value.withSetup(value.setup().withFunctions(
                value.setup().functions().entrySet().stream().filter(entry -> !entry.getValue().functionId().equals(id))
                        .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                                (left, right) -> left, LinkedHashMap::new))))); // "before each case" stays, so the page can say it is gone
        store(functions, tests);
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
            String text = functions.isEmpty() && tests.isEmpty() ? null : JSON.writeValueAsString(new Document(new ArrayList<>(functions.values()), new ArrayList<>(tests.values()), null));
            Content next = new Content(text, functions, tests);
            storing = next;
            if (text == null) data.deleteString(STORAGE_KEY); else data.setString(STORAGE_KEY, text);
            content = next;
        } catch (Exception failed) {
            throw new IllegalStateException("the project did not store it" + (failed.getMessage() == null || failed.getMessage().isBlank() ? "" : ": " + failed.getMessage()), failed);
        } finally { storing = null; }
    }

    /** @param setups only read, see {@link #read()} */
    private record Document(List<ProjectFunction> functions, List<ScenarioTest> tests, @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY) Map<String, ScenarioSetup> setups) {
        private Document { functions = functions == null ? List.of() : functions; tests = tests == null ? List.of() : tests; setups = setups == null ? Map.of() : setups; }
    }
}
