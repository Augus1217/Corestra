package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioTest;
import dev.nquangit.corestra.ui.component.UiPalette;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TestListTest {
    @Test
    void testsAreGroupedByFlowAndAFoldDoesNotHideAFinding() {
        TestList tests = new TestList(row -> { });
        TestList.Row swap = row("1", "Swap people", new GroupedList.Outcome("OK", UiPalette.Tone.OK)), twice = row("2", "Twice at once", new GroupedList.Outcome("1 broken", UiPalette.Tone.BAD));
        tests.show(List.of(swap, twice), swap);
        assertEquals(List.of("Bank transfer, 2 tests, open", "Swap people, OK", "Twice at once, 1 broken"), rows(tests));
        tests.foldAll(true);
        assertEquals(List.of("Bank transfer, 2 tests, folded, 1 with a broken rule"), rows(tests));
        tests.foldAll(false);
        TestList.Row done = row("1", "Swap people", new GroupedList.Outcome("2 broken", UiPalette.Tone.BAD));
        tests.show(List.of(done, twice), done);
        assertEquals("Swap people, 2 broken", rows(tests).get(1), "a new result shows at once");
        assertEquals(done, tests.selected());
    }

    private static List<String> rows(TestList tests) {
        return java.util.stream.IntStream.range(0, tests.list.getModel().getSize()).mapToObj(i -> tests.list.getCellRenderer()
                .getListCellRendererComponent(tests.list, tests.list.getModel().getElementAt(i), i, false, false).getAccessibleContext().getAccessibleName()).toList();
    }

    private static TestList.Row row(String id, String name, GroupedList.Outcome pill) {
        return new TestList.Row(new ScenarioTest(id, id, null, null), Scenario.create(id, name), "f", "Bank transfer", name, "as Alice", false, pill);
    }
}
