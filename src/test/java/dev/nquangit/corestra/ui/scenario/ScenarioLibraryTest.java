package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFolder;
import dev.nquangit.corestra.ui.component.UiPalette;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScenarioLibraryTest {
    @Test
    void everyBundledTemplateGetsThePictureOfWhatItDoes() {
        Map<String, ScenarioKind> kinds = new ScenarioFolder(Path.of("no-such-folder")).list().stream()
                .collect(Collectors.toMap(entry -> entry.scenario().name(), entry -> ScenarioKind.of(entry.scenario())));
        assertEquals(Map.of("Break the flow", ScenarioKind.FLOW, "Swap people", ScenarioKind.PEOPLE, "Odd amounts", ScenarioKind.VALUES,
                "Currency rounding", ScenarioKind.VALUES, "Same request at once", ScenarioKind.TOGETHER, "Find a loop that pays", ScenarioKind.ORDERS), kinds);
        assertEquals(ScenarioKind.BROKEN, ScenarioKind.of(null));
        assertEquals(ScenarioKind.EMPTY, ScenarioKind.of(Scenario.create("s", "New")));
    }

    @Test
    void missingFunctionsHideAnOldResultAndRunningHidesBoth() {
        ScenarioLibrary library = new ScenarioLibrary(entry -> { });
        ScenarioFolder.Entry entry = new ScenarioFolder.Entry(Path.of("s.yaml"), "", Scenario.create("s", "Mine"), "", 0);
        assertNull(library.shown(entry));
        library.outcome("s", new ScenarioLibrary.Outcome("2 proven", UiPalette.Tone.BAD));
        library.state(Map.of("s", List.of()), null);
        assertEquals("2 proven", library.shown(entry).text());
        library.state(Map.of("s", List.of("transfer", "balance")), null);
        assertEquals("Not set up", library.shown(entry).text());
        assertTrue(library.hint(entry).contains("transfer, balance"), library.hint(entry));
        library.state(Map.of("s", List.of("transfer")), "s");
        assertEquals("Running…", library.shown(entry).text());
    }

    @Test
    void aRowKeepsItsHeightWhenAResultAppears() {
        ScenarioLibrary library = new ScenarioLibrary(entry -> { });
        ScenarioFolder.Entry entry = new ScenarioFolder.Entry(Path.of("s.yaml"), "", Scenario.create("s", "Mine"), "", 0);
        library.show(List.of(entry), null);
        int before = height(library, entry);
        library.outcome("s", new ScenarioLibrary.Outcome("OK", UiPalette.Tone.OK));
        assertEquals(before, height(library, entry));
    }

    private static int height(ScenarioLibrary library, ScenarioFolder.Entry entry) {
        return library.list.getCellRenderer().getListCellRendererComponent(library.list, entry, 0, false, false).getPreferredSize().height;
    }
}
