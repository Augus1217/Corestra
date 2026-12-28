package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.ScenarioFolder;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.util.UniqueLabels;

import javax.swing.Icon;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * The scenarios all projects share: the user's own files first, then the basic templates. A row says what the scenario does, and
 * whether tests of this project use it; how a test went is only shown with the test.
 */
final class ScenarioLibrary extends GroupedList<ScenarioFolder.Entry> {
    /** Names of the user's own scenarios as shown, unique; by file. */
    private Map<java.nio.file.Path, String> names = Map.of();
    private Map<String, Long> used = Map.of();

    ScenarioLibrary(Consumer<ScenarioFolder.Entry> open) { super("scenario", open); }

    @Override void show(List<ScenarioFolder.Entry> entries, ScenarioFolder.Entry current) {
        List<ScenarioFolder.Entry> own = entries.stream().filter(entry -> !entry.bundled()).toList();
        List<String> unique = UniqueLabels.of(own.stream().map(ScenarioLibrary::plainName).toList());
        names = new HashMap<>();
        for (int i = 0; i < own.size(); i++) names.put(own.get(i).path(), unique.get(i));
        super.show(Stream.concat(own.stream(), entries.stream().filter(ScenarioFolder.Entry::bundled)).toList(), current);
    }

    /** Scenario id → number of tests in this project. */
    void used(Map<String, Long> tests) {
        if (used.equals(tests)) return;
        used = Map.copyOf(tests);
        list.repaint();
    }

    /** The same file, or the same template: a save gives a file a new entry, and two files can have one scenario id. */
    static boolean sameFile(ScenarioFolder.Entry a, ScenarioFolder.Entry b) {
        return java.util.Objects.equals(a, b) || a != null && b != null && a.path() != null && a.path().equals(b.path());
    }
    @Override boolean same(ScenarioFolder.Entry a, ScenarioFolder.Entry b) { return sameFile(a, b); }
    @Override boolean another(ScenarioFolder.Entry before, ScenarioFolder.Entry current, List<ScenarioFolder.Entry> rows) {
        return !same(before, current) && (!id(before).equals(id(current)) || rows.stream().anyMatch(entry -> same(entry, before))); // else it was only moved
    }

    @Override String key(ScenarioFolder.Entry entry) { return entry.bundled() ? "templates" : "group:" + entry.group(); }
    private static String id(ScenarioFolder.Entry entry) { return entry.scenario() == null ? String.valueOf(entry.path()) : entry.scenario().id(); }
    @Override String title(ScenarioFolder.Entry entry) { return group(entry); }
    static String group(ScenarioFolder.Entry entry) {
        return entry.bundled() ? "Basic templates" : entry.group().isBlank() ? "My scenarios" : entry.group();
    }
    @Override String name(ScenarioFolder.Entry entry) { return entry.bundled() ? plainName(entry) : names.getOrDefault(entry.path(), plainName(entry)); }
    private static String plainName(ScenarioFolder.Entry entry) {
        return entry.scenario() != null ? entry.scenario().name() : entry.path() == null ? "Broken scenario" : entry.path().getFileName().toString();
    }
    @Override String detail(ScenarioFolder.Entry entry) {
        String detail = warns(entry) ? entry.problem() : entry.scenario().about();
        return detail.isBlank() ? ScenarioKind.of(entry.scenario()).words : detail;
    }
    @Override String searched(ScenarioFolder.Entry entry) { return entry.scenario() == null ? "" : entry.scenario().about(); }
    @Override boolean warns(ScenarioFolder.Entry entry) { return !entry.problem().isBlank() || entry.scenario() == null; }
    @Override Icon icon(ScenarioFolder.Entry entry, int size) { return ScenarioKind.of(entry.scenario()).icon(size); }

    @Override Outcome shown(ScenarioFolder.Entry entry) {
        long tests = entry.scenario() == null ? 0 : used.getOrDefault(entry.scenario().id(), 0L);
        return tests == 0 ? null : new Outcome(tests == 1 ? "1 test" : tests + " tests", UiPalette.Tone.MUTED);
    }

    @Override String hint(ScenarioFolder.Entry entry) {
        List<String> lines = new ArrayList<>(List.of(plainName(entry)));
        if (!entry.problem().isBlank()) lines.add(entry.problem());
        if (entry.scenario() == null) return String.join("\n", lines);
        if (!entry.scenario().about().isBlank()) lines.add(entry.scenario().about());
        lines.add(ScenarioKind.of(entry.scenario()).words + ".");
        if (shown(entry) != null) lines.add("Used by " + shown(entry).text() + " of this project.");
        return String.join("\n", lines);
    }
}
