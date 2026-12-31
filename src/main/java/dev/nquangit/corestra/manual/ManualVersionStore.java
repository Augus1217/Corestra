package dev.nquangit.corestra.manual;

import burp.api.montoya.persistence.PersistedObject;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.persistence.BackgroundSave;
import dev.nquangit.corestra.persistence.Quarantine;
import dev.nquangit.corestra.persistence.StoredJson;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Numbered versions of the requests (text and target) of each manual flow. The first one is kept by itself before the first
 * hand edit; a number is never used twice. Rules, order, on/off and variables are not part of a version. Saved in the background.
 */
public final class ManualVersionStore implements AutoCloseable {
    /** Project extension-data key; a malformed document is moved to {@code STORAGE_KEY + ".quarantine"}. */
    public static final String STORAGE_KEY = "corestra.manual.versions";
    private static final String WHAT = "Manual Testing versions";
    private static final ObjectMapper JSON = StoredJson.mapper(WHAT);

    /** The requests of a flow at one moment, by step id; {@code later} = those that joined it afterwards, at their own first edit. */
    public record Version(int number, String name, long savedAtMillis, Map<String, StoredRequestTemplate> requests, Set<String> later) {
        /** Freezes the requests. */
        public Version {
            name = name == null ? "" : name.strip();
            requests = Collections.unmodifiableMap(new LinkedHashMap<>(requests));
            later = later == null ? Set.of() : Set.copyOf(later);
        }
        /** "v2" or "v2 · its name". */
        public String label() { return "v" + number + (name.isEmpty() ? "" : " · " + name); }
    }

    /** The versions of one flow, oldest first, the last number given, and the version each request was last saved as or restored to. */
    public record History(int last, List<Version> versions, Map<String, Integer> bases) {
        /** Freezes the lists. */
        public History { versions = List.copyOf(versions); bases = Map.copyOf(bases); }
        /** The version with this number. */
        public Optional<Version> version(int number) { return versions.stream().filter(v -> v.number() == number).findFirst(); }
        /** The version the request counts from; empty for a request newer than every version. */
        public Optional<Version> base(String stepId) { return Optional.ofNullable(bases.get(stepId)).flatMap(this::version); }
    }

    private static final History NONE = new History(0, List.of(), Map.of());

    /** Stored form: {@code requests} holds each different request once, versions point into it. */
    private record StoredHistory(int last, List<StoredRequestTemplate> requests, List<StoredVersion> versions, Map<String, Integer> bases) { }
    private record StoredVersion(int number, String name, long savedAtMillis, Map<String, Integer> requests, Set<String> later) { }

    private final PersistedObject data;
    private final Map<String, History> flows = new LinkedHashMap<>();
    private final BackgroundSave<Map<String, History>> saves = new BackgroundSave<>(WHAT, this::write, 1_000L);

    /** Reads the stored versions. */
    public ManualVersionStore(PersistedObject data) {
        this.data = Objects.requireNonNull(data, "data");
        String raw = data.getString(STORAGE_KEY);
        if (raw == null || raw.isBlank()) return;
        try {
            Map<String, History> loaded = new LinkedHashMap<>();
            JSON.readValue(raw, new TypeReference<LinkedHashMap<String, StoredHistory>>() { }).forEach((flow, stored) -> {
                List<Version> versions = new ArrayList<>();
                for (StoredVersion version : stored.versions()) {
                    Map<String, StoredRequestTemplate> requests = new LinkedHashMap<>();
                    version.requests().forEach((step, at) -> requests.put(step, stored.requests().get(at)));
                    versions.add(new Version(version.number(), version.name(), version.savedAtMillis(), requests, version.later()));
                }
                loaded.put(flow, new History(stored.last(), versions, stored.bases()));
            });
            flows.putAll(loaded);
        } catch (Exception malformed) {
            Quarantine.move(data, WHAT, STORAGE_KEY, STORAGE_KEY + ".quarantine", raw, malformed);
        }
    }

    /** The versions of a flow; empty before its first edit. */
    public synchronized History history(String flowId) { return flows.getOrDefault(flowId, NONE); }

    /** Call with the flow as it is before a hand edit of {@code stepId}: keeps the first version, once. */
    public synchronized void keepFirst(FlowDefinition flow, String stepId) {
        History now = history(flow.id());
        if (now.versions().isEmpty()) { save(flow); return; }
        if (now.versions().stream().anyMatch(v -> v.requests().containsKey(stepId))) return;
        FlowStep step = flow.steps().stream().filter(s -> s.id().equals(stepId)).findFirst().orElseThrow();
        List<Version> versions = new ArrayList<>(now.versions());
        Version oldest = versions.getFirst();
        Map<String, StoredRequestTemplate> requests = new LinkedHashMap<>(oldest.requests());
        requests.put(stepId, step.requestTemplate());
        Set<String> later = new HashSet<>(oldest.later());
        later.add(stepId);
        versions.set(0, new Version(oldest.number(), oldest.name(), oldest.savedAtMillis(), requests, later));
        put(flow.id(), new History(now.last(), versions, with(now.bases(), Map.of(stepId, oldest.number()))));
    }

    /** Saves every request of the flow as the next version. */
    public synchronized Version save(FlowDefinition flow) {
        History now = history(flow.id());
        Map<String, StoredRequestTemplate> requests = new LinkedHashMap<>();
        Map<String, Integer> bases = new LinkedHashMap<>();
        int number = now.last() + 1;
        flow.steps().forEach(s -> { requests.put(s.id(), s.requestTemplate()); bases.put(s.id(), number); });
        Version saved = new Version(number, "", System.currentTimeMillis(), requests, Set.of());
        List<Version> versions = new ArrayList<>(now.versions());
        versions.add(saved);
        put(flow.id(), new History(number, versions, with(now.bases(), bases)));
        return saved;
    }

    /** Says which version these requests now count from. */
    public synchronized void setBases(String flowId, Map<String, Integer> bases) {
        History now = history(flowId);
        put(flowId, new History(now.last(), now.versions(), with(now.bases(), bases)));
    }

    /** Names a version; blank takes the name away. */
    public synchronized void rename(String flowId, int number, String name) {
        History now = history(flowId);
        put(flowId, new History(now.last(), now.versions().stream().map(v -> v.number() == number
                ? new Version(number, name, v.savedAtMillis(), v.requests(), v.later()) : v).toList(), now.bases()));
    }

    /**
     * Deletes a version, never the first one; requests that counted from it count from the newest one before it that holds them.
     *
     * @return puts it back
     */
    public synchronized Runnable delete(String flowId, int number) {
        History now = history(flowId);
        Version gone = now.version(number).orElseThrow();
        if (gone.equals(now.versions().getFirst())) throw new IllegalArgumentException("The first version cannot be deleted");
        List<Version> left = now.versions().stream().filter(v -> v.number() != number).toList();
        Map<String, Integer> moved = new LinkedHashMap<>(), bases = new LinkedHashMap<>(now.bases());
        now.bases().forEach((step, base) -> {
            if (base != number) return;
            left.stream().filter(v -> v.number() < number && v.requests().containsKey(step)).reduce((a, b) -> b)
                    .ifPresentOrElse(v -> { moved.put(step, v.number()); bases.put(step, v.number()); }, () -> { moved.put(step, null); bases.remove(step); });
        });
        put(flowId, new History(now.last(), left, bases));
        return () -> bringBack(flowId, gone, moved);
    }

    private synchronized void bringBack(String flowId, Version gone, Map<String, Integer> moved) {
        History now = history(flowId);
        if (now.versions().isEmpty() || now.version(gone.number()).isPresent()) return; // the flow is gone, or it is back
        List<Version> versions = new ArrayList<>(now.versions());
        versions.add(gone);
        versions.sort(Comparator.comparingInt(Version::number));
        Map<String, Integer> bases = new LinkedHashMap<>(now.bases());
        moved.forEach((step, base) -> { if (Objects.equals(bases.get(step), base)) bases.put(step, gone.number()); });
        put(flowId, new History(now.last(), versions, bases));
    }

    /**
     * Drops the versions of a flow the user deleted. A flow that is only missing keeps them: an undone import or a restored
     * document brings it back.
     */
    public synchronized void remove(String flowId) {
        if (flows.remove(flowId) != null) saves.accept(Map.copyOf(flows));
    }

    /** Drops everything. */
    public synchronized void clear() {
        if (flows.isEmpty()) return;
        flows.clear();
        saves.accept(Map.of());
    }

    private void put(String flowId, History history) {
        flows.put(flowId, history);
        saves.accept(Map.copyOf(flows));
    }

    private static Map<String, Integer> with(Map<String, Integer> old, Map<String, Integer> changes) {
        Map<String, Integer> all = new LinkedHashMap<>(old);
        all.putAll(changes);
        return all;
    }

    /** The background writer, for its problem listener and Retry. */
    public BackgroundSave<?> saves() { return saves; }

    /** Writes what is pending now. */
    public void flush() { saves.flush(); }

    @Override public void close() { saves.close(); }

    private void write(Map<String, History> all) {
        if (all.isEmpty()) { data.deleteString(STORAGE_KEY); return; }
        Map<String, StoredHistory> stored = new LinkedHashMap<>();
        all.forEach((flow, history) -> {
            Map<StoredRequestTemplate, Integer> places = new LinkedHashMap<>();
            List<StoredVersion> versions = new ArrayList<>();
            for (Version version : history.versions()) {
                Map<String, Integer> requests = new LinkedHashMap<>();
                version.requests().forEach((step, request) -> {
                    places.putIfAbsent(request, places.size());
                    requests.put(step, places.get(request));
                });
                versions.add(new StoredVersion(version.number(), version.name(), version.savedAtMillis(), requests, version.later()));
            }
            stored.put(flow, new StoredHistory(history.last(), List.copyOf(places.keySet()), versions, history.bases()));
        });
        try { data.setString(STORAGE_KEY, JSON.writeValueAsString(stored)); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException("Could not write the versions", e); }
    }
}
