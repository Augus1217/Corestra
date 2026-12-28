package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioTest;

import javax.swing.Icon;
import java.util.List;
import java.util.function.Consumer;

/** The tests of this project, grouped by the flow they are about. */
final class TestList extends GroupedList<TestList.Row> {
    /**
     * @param test     as stored
     * @param scenario what it runs: the scenario as it is in the library now, else the copy the test keeps; null when there is neither
     * @param flowId   blank while no flow is chosen
     * @param detail   who it runs as and how it went, or what it still needs
     * @param pill     null = nothing to say yet
     */
    record Row(ScenarioTest test, Scenario scenario, String flowId, String flow, String name, String detail, boolean needs, Outcome pill) {
        /** Names the test wherever its group is not shown. */
        String title() { return flowId.isEmpty() ? name + " · no flow chosen" : name + " on " + flow; }
    }

    TestList(Consumer<Row> open) { super("test", open); }

    @Override String key(Row row) { return "flow:" + row.flowId(); }
    @Override String title(Row row) { return row.flow(); }
    @Override String name(Row row) { return row.name(); }
    @Override String detail(Row row) { return row.detail(); }
    @Override boolean warns(Row row) { return row.needs(); }
    @Override Icon icon(Row row, int size) { return ScenarioKind.of(row.scenario()).icon(size); }
    @Override Outcome shown(Row row) { return row.pill(); }
    @Override boolean same(Row a, Row b) { return a != null && b != null && a.test().id().equals(b.test().id()); }
    @Override String hint(Row row) {
        return String.join("\n", java.util.stream.Stream.of(row.title(), row.detail(), row.pill() == null ? "" : row.pill().text(),
                row.scenario() == null ? "" : row.scenario().about()).filter(line -> !line.isBlank()).toList());
    }
    /** The row of a test, or null. */
    static Row find(List<Row> rows, String testId) { return rows.stream().filter(row -> row.test().id().equals(testId)).findFirst().orElse(null); }
}
