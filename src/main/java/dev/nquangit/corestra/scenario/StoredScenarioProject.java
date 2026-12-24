package dev.nquangit.corestra.scenario;

import burp.api.montoya.persistence.PersistedObject;
import burp.api.montoya.persistence.Persistence;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.nquangit.corestra.persistence.Quarantine;
import dev.nquangit.corestra.persistence.StoredJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Project-scoped JSON store for scenario functions and setups. */
public final class StoredScenarioProject implements ScenarioProject {
    public static final String STORAGE_KEY = "corestra.scenarios";
    private static final String WHAT = "Scenarios";
    private static final ObjectMapper JSON = StoredJson.mapper(WHAT);
    private final PersistedObject data;
    private final Map<String, ProjectFunction> functions = new LinkedHashMap<>();
    private final Map<String, ScenarioSetup> setups = new LinkedHashMap<>();

    private String read;

    public StoredScenarioProject(Persistence persistence) {
        data = Objects.requireNonNull(persistence, "persistence").extensionData();
        load();
    }

    /** A project import or Danger Zone writes the stored text directly: read it again when it is not the one seen last. */
    private void load() {
        String raw = data.getString(STORAGE_KEY);
        if (Objects.equals(raw, read)) return;
        read = raw; functions.clear(); setups.clear();
        if (raw == null || raw.isBlank()) return;
        try {
            Document document = JSON.readValue(raw, Document.class);
            if (document != null) {
                document.functions().forEach(function -> { if (function != null && function.id() != null && !function.id().isBlank()) functions.put(function.id(), function); });
                document.setups().forEach((id, setup) -> { if (id != null && setup != null) setups.put(id, setup); });
            }
        } catch (Exception unreadable) {
            Quarantine.move(data, WHAT, STORAGE_KEY, STORAGE_KEY + ".quarantine", raw, unreadable);
            read = data.getString(STORAGE_KEY);
        }
    }

    @Override public synchronized List<ProjectFunction> functions() { load(); return List.copyOf(functions.values()); }
    @Override public synchronized Optional<ProjectFunction> function(String id) { load(); return Optional.ofNullable(functions.get(id)); }

    @Override public synchronized void saveFunction(ProjectFunction function) {
        Objects.requireNonNull(function, "function");
        if (function.id() == null || function.id().isBlank()) throw new IllegalArgumentException("Function id must not be blank");
        load(); functions.put(function.id(), function); save();
    }

    @Override public synchronized void deleteFunction(String id) {
        load();
        if (functions.remove(id) == null) return;
        setups.replaceAll((scenario, setup) -> setup.withFunctions(
                setup.functions().entrySet().stream().filter(entry -> !entry.getValue().functionId().equals(id))
                        .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                                (left, right) -> left, LinkedHashMap::new)))); // "before each case" stays, so the page can say it is gone
        save();
    }

    @Override public synchronized ScenarioSetup setup(String scenarioId) { load(); return setups.getOrDefault(scenarioId, ScenarioSetup.empty()); }
    @Override public synchronized void saveSetup(String scenarioId, ScenarioSetup setup) {
        if (scenarioId == null || scenarioId.isBlank()) throw new IllegalArgumentException("Scenario id must not be blank");
        load(); setups.put(scenarioId, Objects.requireNonNull(setup)); save();
    }

    /** One entry per scenario, so that a run rewrites only its own results. */
    static final String RUN_KEY = STORAGE_KEY + ".run.";

    @Override public Optional<ScenarioRun> lastRun(String scenarioId) {
        String key = RUN_KEY + scenarioId, raw = data.getString(key);
        if (raw == null || raw.isBlank()) return Optional.empty();
        try { return Optional.ofNullable(JSON.readValue(raw, ScenarioRun.class)); }
        catch (Exception unreadable) {
            Quarantine.move(data, "Scenario results", key, key + ".quarantine", raw, unreadable);
            return Optional.empty();
        }
    }

    @Override public void saveRun(String scenarioId, ScenarioRun run) {
        if (run == null) { data.deleteString(RUN_KEY + scenarioId); return; }
        try { data.setString(RUN_KEY + scenarioId, JSON.writeValueAsString(run.forStorage())); }
        catch (Exception failed) { throw new IllegalStateException("Could not store the results", failed); }
    }

    private void save() {
        try {
            if (functions.isEmpty() && setups.isEmpty()) { data.deleteString(STORAGE_KEY); read = null; return; }
            String text = JSON.writeValueAsString(new Document(new ArrayList<>(functions.values()), new LinkedHashMap<>(setups)));
            data.setString(STORAGE_KEY, text); read = text;
        } catch (Exception failed) { throw new IllegalStateException("Could not save scenarios", failed); }
    }

    private record Document(List<ProjectFunction> functions, Map<String, ScenarioSetup> setups) {
        private Document { functions = functions == null ? List.of() : List.copyOf(functions); setups = setups == null ? Map.of() : Map.copyOf(setups); }
    }
}
