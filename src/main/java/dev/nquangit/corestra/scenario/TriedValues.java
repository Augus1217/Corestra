package dev.nquangit.corestra.scenario;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The values of the lists a run tried, read from its cases and written back into a test. */
public final class TriedValues {
    private TriedValues() { }

    /**
     * What a test runs after the change.
     *
     * @param lists how many lists got other values; more than one = every value of one is tried with every value of the others
     * @param own   the values had to be written into the scenario, so the test needs this copy under an id of its own
     */
    public record Changed(Scenario scenario, ScenarioSetup setup, int lists, boolean own) { }

    public static Changed only(Scenario scenario, ScenarioSetup setup, List<ScenarioResult> cases) { return only(scenario, setup, Map.of(), cases); }
    /** The same test on nothing but the values of these cases. Cases without one say nothing. @param read what the lists from functions gave in that run */
    public static Changed only(Scenario scenario, ScenarioSetup setup, Map<String, List<String>> read, List<ScenarioResult> cases) {
        List<ScenarioResult> rows = whole(scenario, setup, read, cases);
        List<Scenario.Block> lists = lists(scenario).stream().filter(list -> !list.oneCase() && rows.stream().anyMatch(row -> row.tried().keySet().containsAll(list.varied()))).toList();
        if (lists.isEmpty()) throw new IllegalArgumentException("The scenario changed since: it has no list any more that these values came from");
        Map<String, String> inputs = new LinkedHashMap<>(setup.inputs());
        boolean[] own = {false};
        Scenario next = scenario.withRun(changed(scenario.run(), list -> {
            if (!lists.contains(list)) return list;
            String values = rows.stream().filter(row -> row.tried().keySet().containsAll(list.varied()))
                    .map(row -> list.varied().stream().map(name -> item(row, name)).collect(Collectors.joining(", "))).distinct().collect(Collectors.joining(", "));
            String input = input(scenario, list);
            if (input != null) { inputs.put(input, values); return list; }
            own[0] = true;
            return list.withValues(values);
        }));
        return new Changed(own[0] ? next : scenario, setup.withInputs(inputs), lists.size(), own[0]);
    }

    /** The cases with their long values, which are not all stored, as the lists of the test still have them. */
    private static List<ScenarioResult> whole(Scenario scenario, ScenarioSetup setup, Map<String, List<String>> read, List<ScenarioResult> rows) {
        if (rows.stream().allMatch(row -> row.tried().values().stream().noneMatch(ScenarioRunner::shortened))) return rows;
        var filled = ScenarioPlanner.filled(scenario, setup, read);
        Map<String, String> known = new LinkedHashMap<>();
        for (Scenario.Block list : lists(filled.scenario())) try {
            for (String value : ScenarioPlanner.values(list.values(), ScenarioPlanner.inputValues(filled.scenario(), filled.setup()))) if (value.length() > 60) known.putIfAbsent(ScenarioRunner.brief(value, 200), value);
        } catch (IllegalArgumentException open) { continue; } // it needs a value of another list
        return rows.stream().map(row -> {
            Map<String, String> tried = new LinkedHashMap<>(row.tried());
            tried.replaceAll((name, value) -> {
                if (!ScenarioRunner.shortened(value)) return value;
                if (!known.containsKey(value)) throw new IllegalArgumentException("“" + value + "” was too long to be stored whole, and no list of the test has it now. Run the test again first");
                return known.get(value);
            });
            return row.withTried(tried);
        }).toList();
    }

    /** How many different values, or sets of values, these cases tried. */
    public static int count(List<ScenarioResult> rows) {
        return (int) rows.stream().filter(row -> !row.tried().isEmpty()).map(row -> row.tried().keySet().stream().map(name -> item(row, name)).toList()).distinct().count();
    }

    /** Whether the test would still read this list ({@link LiveList#text()}) from its function. */
    public static boolean reads(Scenario scenario, ScenarioSetup setup, String live) {
        return Stream.concat(scenario.inputs().stream().map(input -> value(setup, input)), lists(scenario).stream().map(Scenario.Block::values))
                .flatMap(list -> LiveList.all(list).stream()).anyMatch(list -> list.text().equals(live));
    }

    /** The same test with the values that list gave in its place: it is not read again. */
    public static Changed keep(Scenario scenario, ScenarioSetup setup, String live, List<String> values) {
        Map<String, String> inputs = new LinkedHashMap<>(setup.inputs());
        UnaryOperator<String> kept = list -> ScenarioPlanner.splitValues(list).stream().map(String::strip).filter(part -> !part.isEmpty())
                .flatMap(part -> is(part, live) ? values.stream().map(TriedValues::asItem) : Stream.of(part)).collect(Collectors.joining(", "));
        int lists = 0;
        for (Scenario.Input input : scenario.inputs()) if (LiveList.all(value(setup, input)).stream().anyMatch(list -> list.text().equals(live))) { inputs.put(input.name(), kept.apply(value(setup, input))); lists++; }
        List<Scenario.Block> written = lists(scenario).stream().filter(list -> LiveList.all(list.values()).stream().anyMatch(each -> each.text().equals(live))).toList();
        Scenario next = written.isEmpty() ? scenario : scenario.withRun(changed(scenario.run(), list -> written.contains(list) ? list.withValues(kept.apply(list.values())) : list));
        return new Changed(next, setup.withInputs(inputs), lists + written.size(), !written.isEmpty());
    }
    private static boolean is(String part, String live) { LiveList list = LiveList.of(part); return list != null && list.text().equals(live); }
    private static String value(ScenarioSetup setup, Scenario.Input input) { return setup.inputs().getOrDefault(input.name(), input.value()); }

    private static List<Scenario.Block> lists(Scenario scenario) { return ScenarioPlanner.flatten(scenario.run()).stream().filter(block -> block.vary() != null).toList(); }

    private static final Pattern INPUT = Pattern.compile("\\s*\\{\\{\\s*([^{}|]+?)\\s*}}\\s*");
    /** The input that is this list and no other one, or null. */
    private static String input(Scenario scenario, Scenario.Block list) {
        Matcher only = INPUT.matcher(list.values());
        if (!only.matches() || scenario.inputs().stream().noneMatch(input -> input.name().equals(only.group(1)))) return null;
        return lists(scenario).stream().filter(other -> ScenarioPlanner.namesIn(other.values()).contains(only.group(1))).count() == 1 ? only.group(1) : null;
    }

    private static List<Scenario.Block> changed(List<Scenario.Block> blocks, UnaryOperator<Scenario.Block> change) {
        return blocks.stream().map(block -> { Scenario.Block next = block.vary() == null ? block : change.apply(block); return next.blocks().isEmpty() ? next : next.withBlocks(changed(next.blocks(), change)); }).toList();
    }

    /** The value as a list reads it; what was a text in the run, as its label shows, stays one. */
    private static String item(ScenarioResult row, String name) {
        String value = row.tried().get(name);
        if (!isText(row, name) || value.contains("\"") && value.contains("'")) return asItem(value);
        String quote = value.contains("\"") ? "'" : "\""; return quote + ScenarioPlanner.literal(value) + quote;
    }
    /** What was sent is a text: {{name}} in it stands for nothing. One that looks like a list of a function is not one. */
    private static String asItem(String value) { return LiveList.of(value) == null ? ScenarioPlanner.asReadItem(value) : "\"" + value + "\""; }

    /** The value of a case for a table: as it was sent, in quotes where the label has them ("5" and 5 are two values). Empty without one. */
    public static String shown(ScenarioResult row, String name) {
        String value = row.tried().get(name);
        return value == null ? "" : isText(row, name) ? "\"" + value + "\"" : value;
    }

    private static boolean isText(ScenarioResult row, String name) {
        String value = ScenarioRunner.shown(row.tried(), name);
        return row.tried().get(name).isBlank() || at(row.label(), name + " = " + value) < 0 && at(row.label(), name + " = \"" + value + "\"") >= 0;
    }

    /** Where {@code part} stands in a label as a part of its own, or -1. */
    private static int at(String label, String part) {
        for (int at = label.indexOf(part); at >= 0; at = label.indexOf(part, at + 1)) {
            String before = label.substring(0, at), after = label.substring(at + part.length());
            if ((before.isEmpty() || before.endsWith(", ") || before.endsWith(": ")) && (after.isEmpty() || after.startsWith(", "))) return at;
        }
        return -1;
    }

    /** What the label of a case says beside the values it tried: "Skip 2 Pay", "At the end"; empty when that is all. */
    public static String rest(ScenarioResult row) {
        if (row.tried().isEmpty()) return row.label();
        String label = row.label();
        for (String name : row.tried().keySet()) {
            String part = name + " = " + ScenarioRunner.shown(row.tried(), name);
            int at = at(label, part);
            if (at < 0) at = at(label, part = name + " = \"" + ScenarioRunner.shown(row.tried(), name) + "\"");
            if (at >= 0) label = label.substring(0, at) + label.substring(at + part.length());
        }
        return label.replaceAll("(?:, )+(?=, )", "").replaceAll("(^|: ), ", "$1").replaceAll("(?:: |, )$", "");
    }
}
