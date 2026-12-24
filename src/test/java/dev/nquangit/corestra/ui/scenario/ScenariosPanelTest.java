package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.FlowCaller;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioProject;
import dev.nquangit.corestra.scenario.ScenarioRunner;
import dev.nquangit.corestra.scenario.ScenarioSetup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScenariosPanelTest {
    @TempDir Path folder;

    @Test
    void editingASecondFieldKeepsTheFirstAndTypedTextSurvivesASelectionChange() throws Exception {
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.empty(), id -> Optional.empty());
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            ScenariosPanel panel = new ScenariosPanel(new MemoryProject(), planner,
                    new ScenarioRunner(planner, (flow, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "")),
                    List::of, List::of, () -> folder, ignored -> { }, null);
            panel.openForTest(Scenario.create("s", "Smoke"));
            panel.addBlock(Scenario.Block.vary("value", "1, 2", List.of()), List.of(0));
            JTextField name = field(panel, "Value name");
            JTextField values = field(panel, "Values");
            name.setText("amount");
            name.postActionEvent();
            values.setText("5, 6");
            panel.addBlock(Scenario.Block.repeat("2", List.of()), List.of(0));
            ref.set(panel);
        });
        Scenario.Block vary = ref.get().scenarioForTest().run().get(1);
        assertEquals("amount", vary.vary());
        assertEquals("5, 6", vary.values());
        ref.get().close();
    }

    private static JTextField field(Container root, String tooltip) {
        for (Component child : root.getComponents()) {
            if (child instanceof JTextField text && tooltip.equals(text.getToolTipText())) return text;
            if (child instanceof Container container) {
                JTextField found = field(container, tooltip);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test
    void constructsAndEditsBlocksThroughThePanelSeam() throws Exception {
        ScenarioProject project = new MemoryProject();
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.empty(), id -> Optional.empty());
        FlowCaller caller = (flow, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "");
        ScenarioRunner runner = new ScenarioRunner(planner, caller);
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();

        SwingUtilities.invokeAndWait(() -> {
            ScenariosPanel panel = new ScenariosPanel(project, planner, runner, List::of, List::of,
                    () -> folder, ignored -> { }, null);
            panel.openForTest(Scenario.create("s", "Smoke"));
            panel.addBlock(Scenario.Block.repeat("2", List.of()), List.of(0));
            panel.addBlock(Scenario.Block.call("pay", Scenario.Who.ME, Map.of()), List.of(1));
            panel.moveBlock(List.of(1), List.of(0, 0));
            panel.deleteBlock(List.of(0, 0));
            ref.set(panel);
        });

        assertEquals(1, ref.get().scenarioForTest().run().size());
        assertEquals(0, ref.get().scenarioForTest().run().getFirst().blocks().size());
        ref.get().close();
    }

    private static final class MemoryProject implements ScenarioProject {
        private ScenarioSetup setup = ScenarioSetup.empty();
        @Override public List<ProjectFunction> functions() { return List.of(); }
        @Override public Optional<ProjectFunction> function(String id) { return Optional.empty(); }
        @Override public void saveFunction(ProjectFunction function) { }
        @Override public void deleteFunction(String id) { }
        @Override public ScenarioSetup setup(String scenarioId) { return setup; }
        @Override public void saveSetup(String scenarioId, ScenarioSetup setup) { this.setup = setup; }
    }
}
