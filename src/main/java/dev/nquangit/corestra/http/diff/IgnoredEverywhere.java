package dev.nquangit.corestra.http.diff;

import burp.api.montoya.persistence.PersistedObject;
import dev.nquangit.corestra.diagnostics.CorestraLog;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/** The project's list "Ignored in every comparison": used by each comparison beside its own {@link DiffIgnoreRules}. */
public final class IgnoredEverywhere {
    /** Project extension-data key; no document = empty list. */
    public static final String STORAGE_KEY = "corestra.compare.ignore";
    /** Who reads the list, for texts. */
    public static final String REACH = "Manual Testing Compare, Shadow replay, Access Testing (Vs owner, Retest), the Watch response diff and Scenarios";
    private static final String WHAT = "Ignored in every comparison";

    private final PersistedObject data;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private String read;
    private List<DiffIgnoreRules.Rule> rules = List.of();

    /** @param data project extension data; null keeps the list in memory (tests) */
    public IgnoredEverywhere(PersistedObject data) { this.data = data; }

    public synchronized List<DiffIgnoreRules.Rule> rules() {
        if (data == null) return rules;
        String raw = data.getString(STORAGE_KEY);
        if (!Objects.equals(raw, read)) {
            rules = DiffIgnoreRules.load(data, STORAGE_KEY, WHAT);
            read = data.getString(STORAGE_KEY);
        }
        return rules;
    }

    /** Validates and stores the whole list, then tells the open views; an unchanged list does nothing. */
    public void save(List<DiffIgnoreRules.Rule> next) {
        List<DiffIgnoreRules.Rule> clean = next.stream().map(rule -> new DiffIgnoreRules.Rule(rule.where(), rule.pattern(), false).validated()).distinct().toList();
        synchronized (this) {
            if (clean.equals(rules())) return;
            if (data == null) rules = clean; else DiffIgnoreRules.save(data, STORAGE_KEY, clean);
        }
        CorestraLog.info(CorestraLog.Area.EXTENSION, WHAT, clean.size() + (clean.size() == 1 ? " rule" : " rules"),
                clean.stream().map(rule -> rule.where() + " " + rule.pattern()).collect(Collectors.joining("\n")));
        changed();
    }

    /** Runs after a change, on the thread that made it (the EDT). */
    public void onChange(Runnable listener) { listeners.add(Objects.requireNonNull(listener)); }

    /** Tells the open views to read their rules again; also after an import or cleanup wrote the documents itself. */
    public void changed() {
        for (Runnable listener : listeners) {
            try { listener.run(); }
            catch (RuntimeException failed) { CorestraLog.error(CorestraLog.Area.EXTENSION, WHAT, "A view could not refresh", CorestraLog.describe(failed)); }
        }
    }
}
