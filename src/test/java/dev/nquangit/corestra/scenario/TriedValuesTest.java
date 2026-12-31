package dev.nquangit.corestra.scenario;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Values of a run written back into a test. */
class TriedValuesTest {
    private static ScenarioResult row(String label, Map<String, String> tried) { return new ScenarioResult(1, label, "", ScenarioResult.Verdict.OBSERVED, List.of("Accepted (200)"), List.of(), List.of(), 0, List.of(), "", tried); }
    private static Map<String, String> two(String a, String one, String b, String other) { Map<String, String> tried = new java.util.LinkedHashMap<>(); tried.put(a, one); tried.put(b, other); return tried; }
    private static Scenario scenario(String values) {
        return Scenario.create("s", "Pay").withInputs(List.of(new Scenario.Input("ids", "1, 2, 3", ""), new Scenario.Input("max", "5", "")))
                .withRun(List.of(Scenario.Block.repeat("2", List.of(Scenario.Block.vary("id", values, List.of(Scenario.Block.call("pay", null, Map.of("id", "{{id}}"))))))));
    }
    private static String values(TriedValues.Changed made) { return ScenarioPlanner.flatten(made.scenario().run()).stream().filter(block -> block.vary() != null).findFirst().orElseThrow().values(); }

    @Test void anInputThatIsTheListGetsTheValuesAndTheScenarioStays() {
        Scenario its = scenario("{{ ids }}");
        TriedValues.Changed made = TriedValues.only(its, ScenarioSetup.empty().withInputs(Map.of("max", "9")), List.of(row("id = 3", Map.of("id", "3")), row("Normal run", Map.of()), row("id = 1", Map.of("id", "1")), row("Again: id = 3", Map.of("id", "3"))));
        assertSame(its, made.scenario()); assertFalse(made.own());
        assertEquals(Map.of("max", "9", "ids", "3, 1"), made.setup().inputs());
        assertEquals(2, TriedValues.count(List.of(row("id = 3", Map.of("id", "3")), row("Normal run", Map.of()), row("Again: id = 3", Map.of("id", "3")), row("id = 1", Map.of("id", "1")))));
    }

    @Test void aListOfTheScenarioItselfChangesOnlyACopy() {
        TriedValues.Changed made = TriedValues.only(scenario("{{ids}}, 7"), ScenarioSetup.empty(), List.of(row("id = 7", Map.of("id", "7"))));
        assertTrue(made.own()); assertEquals("7", values(made)); assertEquals(Map.of(), made.setup().inputs());
        assertThrows(IllegalArgumentException.class, () -> TriedValues.only(scenario("1"), ScenarioSetup.empty(), List.of(row("old = 7", Map.of("old", "7")))));
    }

    @Test void everyValueIsReadBackAsItWasTried() {
        List<String> odd = List.of("a, b", "", " x ", "' OR ''='", "\"q\"", "line\nbreak", "1..5", "long(3)", "[1", "each(f.ids)");
        TriedValues.Changed made = TriedValues.only(scenario("{{ids}}"), ScenarioSetup.empty(), odd.stream().map(value -> row("id = " + ScenarioRunner.shown(Map.of("id", value), "id"), Map.of("id", value))).toList());
        assertEquals(odd, ScenarioPlanner.values(made.setup().inputs().get("ids"), Map.of()));
        assertFalse(LiveList.in(made.setup().inputs().get("ids")));
        assertEquals("\"5\", 5", TriedValues.only(scenario("{{ids}}"), ScenarioSetup.empty(), List.of(row("id = \"5\", Skip 2 Pay", Map.of("id", "5")), row("id = 5, Skip 2 Pay", Map.of("id", "5")))).setup().inputs().get("ids"), "a text is not a number");
    }

    @Test void valuesThatBelongTogetherStayTogetherAndOneInputForTwoListsIsNotTouched() {
        Scenario pairs = scenario("x").withRun(List.of(Scenario.Block.vary("user, password", "a, 1, b, 2", List.of())));
        assertEquals("b, 2, a, 2", values(TriedValues.only(pairs, ScenarioSetup.empty(), List.of(row("", two("user", "b", "password", "2")), row("", two("user", "a", "password", "2"))))));
        Scenario both = scenario("x").withRun(List.of(Scenario.Block.vary("a", "{{ids}}", List.of()), Scenario.Block.vary("b", "{{ids}}", List.of())));
        TriedValues.Changed made = TriedValues.only(both, ScenarioSetup.empty(), List.of(row("", two("a", "1", "b", "2"))));
        assertTrue(made.own()); assertEquals(2, made.lists());
        assertEquals(List.of("1", "2"), made.scenario().run().stream().map(Scenario.Block::values).toList());
    }

    @Test void aListReadFromAFunctionBecomesItsValuesAndTheRestStays() {
        String live = "each(list_orders.ids as other)";
        ScenarioSetup setup = ScenarioSetup.empty().withInputs(Map.of("ids", "0, " + live + ", \"" + live + "\""));
        assertTrue(TriedValues.reads(scenario("{{ids}}"), setup, live)); assertFalse(TriedValues.reads(scenario("{{ids}}"), ScenarioSetup.empty(), live));
        TriedValues.Changed made = TriedValues.keep(scenario("{{ids}}"), setup, live, List.of("8", "a, b"));
        assertFalse(made.own()); assertEquals("0, 8, \"a, b\", \"" + live + "\"", made.setup().inputs().get("ids"));
        made = TriedValues.keep(scenario(live), ScenarioSetup.empty(), live, List.of("8"));
        assertTrue(made.own()); assertEquals("8", values(made)); assertFalse(TriedValues.reads(made.scenario(), made.setup(), live));
        Scenario byDefault = scenario("{{ids}}").withInputs(List.of(new Scenario.Input("ids", live, "")));
        made = TriedValues.keep(byDefault, ScenarioSetup.empty(), live, List.of("8"));
        assertSame(byDefault, made.scenario()); assertEquals(Map.of("ids", "8"), made.setup().inputs());
    }

    @Test void whatALabelSaysBesideTheValuesIsKept() {
        assertEquals("Normal run", TriedValues.rest(row("Normal run", Map.of())));
        assertEquals("", TriedValues.rest(row("id = 10", Map.of("id", "10"))));
        assertEquals("", TriedValues.rest(row("my_id = 10, id = 1", two("my_id", "10", "id", "1"))));
        assertEquals("Again: Skip 2 Pay", TriedValues.rest(row("Again: id = \"5\", n = 2, Skip 2 Pay", two("id", "5", "n", "2"))));
        assertEquals("At the end", TriedValues.rest(row("At the end: id = 10", Map.of("id", "10"))));
        String text = "x".repeat(70) + ", y"; Map<String, String> tried = Map.of("id", text);
        assertEquals("", TriedValues.rest(row("id = " + ScenarioRunner.shown(tried, "id"), tried)));
        assertEquals(List.of("\"5\"", "5", "\"\"", ""), List.of(TriedValues.shown(row("id = \"5\"", Map.of("id", "5")), "id"), TriedValues.shown(row("id = 5", Map.of("id", "5")), "id"), TriedValues.shown(row("id = \"\"", Map.of("id", "")), "id"), TriedValues.shown(row("Normal run", Map.of()), "id")));
    }
}
