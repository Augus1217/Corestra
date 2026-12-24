package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.FlowCaller;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFlows;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ScenariosPanelTest {
    @TempDir Path folder;

    @Test
    void editingASecondFieldKeepsTheFirstAndTypedTextSurvivesASelectionChange() throws Exception {
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.empty(), id -> Optional.empty());
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            ScenariosPanel panel = new ScenariosPanel(new MemoryProject(), planner,
                    new ScenarioRunner(planner, (flow, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "")),
                    new ScenarioFlows(List::of, List::of, List::of), List::of, () -> folder, ignored -> { }, null);
            panel.openForTest(Scenario.create("s", "Smoke"));
            panel.addBlock(Scenario.Block.vary("value", "1, 2", List.of()), List.of(0));
            JTextField name = field(panel.editorForTest(), "Value name");
            JTextField values = field(panel.editorForTest(), "Values");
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

    @Test
    void aLimitTypedJustBeforeTestCounts() throws Exception {
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.empty(), id -> Optional.empty());
        MemoryProject project = new MemoryProject();
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        java.util.concurrent.CountDownLatch flushed = new java.util.concurrent.CountDownLatch(1);
        SwingUtilities.invokeAndWait(() -> {
            ScenariosPanel panel = new ScenariosPanel(project, planner,
                    new ScenarioRunner(planner, (flow, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "")),
                    new ScenarioFlows(List::of, List::of, List::of), List::of, () -> folder, ignored -> { }, null);
            panel.openForTest(Scenario.create("s", "Smoke"));
            find(panel, JTextField.class, field -> "500".equals(field.getText())).setText("9000");
            panel.flushThen(flushed::countDown);
            ref.set(panel);
        });
        assertEquals(true, flushed.await(5, java.util.concurrent.TimeUnit.SECONDS));
        ref.get().close();
        assertEquals(9000, project.setup("s").maxRequests());
    }

    @Test
    void anotherChoiceInTheSameFormKeepsTextTypedJustBefore() throws Exception {
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.empty(), id -> Optional.empty());
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            ScenariosPanel panel = new ScenariosPanel(new MemoryProject(), planner,
                    new ScenarioRunner(planner, (flow, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "")),
                    new ScenarioFlows(List::of, List::of, List::of), List::of, () -> folder, ignored -> { }, null);
            panel.openForTest(Scenario.create("s", "Smoke"));
            panel.addBlock(Scenario.Block.repeat("2", List.of()), List.of(0));
            javax.swing.JComboBox<?> times = find(panel.editorForTest(), javax.swing.JComboBox.class, box -> true);
            ((JTextField) times.getEditor().getEditorComponent()).setText("7");
            find(panel.editorForTest(), javax.swing.AbstractButton.class, button -> "At the same time".equals(button.getText())).doClick();
            ref.set(panel);
        });
        Scenario.Block repeat = ref.get().scenarioForTest().run().getFirst();
        assertEquals("7", repeat.repeat());
        assertEquals(true, repeat.together());
        ref.get().close();
    }

    @Test
    void aDeletedSessionOrResetFunctionIsShownAsDeletedAndHoldsTheTestBack() throws Exception {
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.empty(), id -> Optional.empty());
        MemoryProject project = new MemoryProject();
        project.saveSetup("s", new ScenarioSetup(Map.of(), Map.of(), "gone", "", List.of(), 500, 0, "deleted"));
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            ScenariosPanel panel = new ScenariosPanel(project, planner,
                    new ScenarioRunner(planner, (flow, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "")),
                    new ScenarioFlows(List::of, List::of, List::of), List::of, () -> folder, ignored -> { }, null);
            panel.openForTest(Scenario.create("s", "Smoke"));
            ref.set(panel);
        });
        for (String shown : List.of("Deleted session", "Deleted function"))
            assertNotNull(find(ref.get(), javax.swing.JComboBox.class, box -> box.getSelectedItem() != null && shown.equals(box.getSelectedItem().toString())), shown);
        assertFalse(find(ref.get(), javax.swing.AbstractButton.class, button -> button.getText() != null && button.getText().endsWith("Test")).isEnabled());
        assertEquals("deleted", project.setup("s").before(), "opening the page changes nothing");
        ref.get().close();
    }

    private static <T extends Component> T find(Container root, Class<T> type, java.util.function.Predicate<T> matches) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child) && matches.test(type.cast(child))) return type.cast(child);
            T found = child instanceof Container container ? find(container, type, matches) : null;
            if (found != null) return found;
        }
        return null;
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
            ScenariosPanel panel = new ScenariosPanel(project, planner, runner, new ScenarioFlows(List::of, List::of, List::of), List::of,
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
