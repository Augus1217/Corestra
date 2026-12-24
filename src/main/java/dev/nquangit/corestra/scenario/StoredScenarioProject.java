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

    public StoredScenarioProject(Persistence persistence) {
        data = Objects.requireNonNull(persistence, "persistence").extensionData();
        String raw = data.getString(STORAGE_KEY);
        if (raw == null || raw.isBlank()) return;
        try {
            Document document = JSON.readValue(raw, Document.class);
            if (document != null) {
                document.functions().forEach(function -> { if (function != null && function.id() != null && !function.id().isBlank()) functions.put(function.id(), function); });
                document.setups().forEach((id, setup) -> { if (id != null && setup != null) setups.put(id, setup); });
            }
        } catch (Exception unreadable) {
            Quarantine.move(data, WHAT, STORAGE_KEY, STORAGE_KEY + ".quarantine", raw, unreadable);
        }
    }

    @Override public synchronized List<ProjectFunction> functions() { return List.copyOf(functions.values()); }
    @Override public synchronized Optional<ProjectFunction> function(String id) { return Optional.ofNullable(functions.get(id)); }

    @Override public synchronized void saveFunction(ProjectFunction function) {
        Objects.requireNonNull(function, "function");
        if (function.id() == null || function.id().isBlank()) throw new IllegalArgumentException("Function id must not be blank");
        functions.put(function.id(), function); save();
    }

    @Override public synchronized void deleteFunction(String id) {
        if (functions.remove(id) == null) return;
        setups.replaceAll((scenario, setup) -> new ScenarioSetup(
                setup.functions().entrySet().stream().filter(entry -> !entry.getValue().functionId().equals(id))
                        .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                                (left, right) -> left, LinkedHashMap::new)),
                setup.inputs(), setup.me(), setup.other(), setup.skippedCells(), setup.maxRequests(), setup.waitMillis()));
        save();
    }

    @Override public synchronized ScenarioSetup setup(String scenarioId) { return setups.getOrDefault(scenarioId, ScenarioSetup.empty()); }
    @Override public synchronized void saveSetup(String scenarioId, ScenarioSetup setup) {
        if (scenarioId == null || scenarioId.isBlank()) throw new IllegalArgumentException("Scenario id must not be blank");
        setups.put(scenarioId, Objects.requireNonNull(setup)); save();
    }

    private void save() {
        try {
            if (functions.isEmpty() && setups.isEmpty()) { data.deleteString(STORAGE_KEY); return; }
            data.setString(STORAGE_KEY, JSON.writeValueAsString(new Document(new ArrayList<>(functions.values()), new LinkedHashMap<>(setups))));
        } catch (Exception failed) { throw new IllegalStateException("Could not save scenarios", failed); }
    }

    private record Document(List<ProjectFunction> functions, Map<String, ScenarioSetup> setups) {
        private Document { functions = functions == null ? List.of() : List.copyOf(functions); setups = setups == null ? Map.of() : Map.copyOf(setups); }
    }
}
