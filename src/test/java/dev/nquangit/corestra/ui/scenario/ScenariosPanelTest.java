package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.FlowCaller;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFlows;
import dev.nquangit.corestra.scenario.ScenarioFolder;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioProject;
import dev.nquangit.corestra.scenario.ScenarioRun;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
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

    private static Scenario calling(String id, String name) {
        return Scenario.create(id, name).withFunctions(List.of(new Scenario.Fn("act", List.of(), List.of(), "")))
                .withRun(List.of(Scenario.Block.call("act", Scenario.Who.OTHER, Map.of()))).withRules(List.of(Scenario.Rule.refused(Scenario.Who.OTHER)));
    }

    private static void until(java.util.concurrent.Callable<Boolean> done) throws Exception {
        long end = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < end) {
            java.util.concurrent.FutureTask<Boolean> asked = new java.util.concurrent.FutureTask<>(done);
            SwingUtilities.invokeAndWait(asked);
            if (asked.get()) return;
            Thread.sleep(30);
        }
        org.junit.jupiter.api.Assertions.fail("Timed out");
    }

    @Test
    void severalScenariosRunOneAfterAnotherKeepTheirResultsAndAStopEndsAllOfThem() throws Exception {
        ScenarioFolder files = new ScenarioFolder(folder);
        ScenarioFolder.Entry first = files.save(null, calling("one", "One"), false), second = files.save(null, calling("two", "Two"), false), third = files.save(null, calling("three", "Three"), false);
        var step = new dev.nquangit.corestra.flow.FlowStep("s1", "Act", true, "", new dev.nquangit.corestra.flow.StoredRequestTemplate("GET", "https", "example.test", 443, "/", List.of(), ""),
                List.of(), List.of(), List.of(), dev.nquangit.corestra.flow.FlowStep.StepErrorStrategy.FAIL_FLOW);
        var flow = new dev.nquangit.corestra.flow.FlowDefinition("f", "Act", "", true, List.of(step), null, null, null);
        MemoryProject project = new MemoryProject();
        project.setup = ScenarioSetup.empty().withFunctions(Map.of("act", new ScenarioSetup.Passed("fn", Map.of()))).withPeople("", "bob");
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.of(new ProjectFunction("fn", "Act", "f", Map.of(), Map.of())), id -> Optional.of(flow));
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.CountDownLatch hang = new java.util.concurrent.CountDownLatch(1);
        FlowCaller caller = (sent, profile, variables) -> {
            if (calls.incrementAndGet() == 4) try { hang.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            return new FlowCaller.Called(List.of(), Map.of(), "no answer");
        };
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> ref.set(new ScenariosPanel(project, planner, new ScenarioRunner(planner, caller),
                new ScenarioFlows(() -> List.of(flow), List::of, List::of), () -> List.of(new ScenariosPanel.Person("bob", "Bob")), () -> folder, ignored -> { }, null)));
        ScenariosPanel panel = ref.get();
        until(() -> panel.scenarioForTest().functions().size() == 1);
        SwingUtilities.invokeAndWait(() -> panel.startBatch(List.of(first, second, third)));
        until(() -> project.runs.size() == 3);
        assertEquals(3, calls.get());
        for (ScenarioRun run : project.runs.values()) assertEquals(1, run.rows().size(), run.toString());
        assertEquals("Three", panel.scenarioForTest().name());

        SwingUtilities.invokeAndWait(() -> panel.startBatch(List.of(first, second)));
        until(() -> calls.get() == 4);
        Thread.sleep(450); // the button ignores a second press right after Test
        SwingUtilities.invokeAndWait(() -> find(panel, javax.swing.AbstractButton.class, button -> "■ Stop".equals(button.getText())).doClick());
        until(() -> find(panel, javax.swing.AbstractButton.class, button -> "▶ Test".equals(button.getText())) != null);
        Thread.sleep(200);
        assertEquals(4, calls.get(), "the second scenario of the batch was not started");
        panel.close();
    }

    /** What an earlier run found is never lost to a run that was stopped, or to Corestra being closed during one. */
    @Test
    void anUnfinishedRunKeepsTheEarlierRowsAndIsStoredWhenThePanelCloses() throws Exception {
        ScenarioFolder files = new ScenarioFolder(folder);
        Scenario twice = calling("one", "One").withRun(List.of(Scenario.Block.vary("n", "1, 2", List.of(Scenario.Block.call("act", Scenario.Who.OTHER, Map.of())))));
        ScenarioFolder.Entry entry = files.save(null, twice, false);
        var step = new dev.nquangit.corestra.flow.FlowStep("s1", "Act", true, "", new dev.nquangit.corestra.flow.StoredRequestTemplate("GET", "https", "example.test", 443, "/", List.of(), ""),
                List.of(), List.of(), List.of(), dev.nquangit.corestra.flow.FlowStep.StepErrorStrategy.FAIL_FLOW);
        var flow = new dev.nquangit.corestra.flow.FlowDefinition("f", "Act", "", true, List.of(step), null, null, null);
        MemoryProject project = new MemoryProject();
        project.setup = ScenarioSetup.empty().withFunctions(Map.of("act", new ScenarioSetup.Passed("fn", Map.of()))).withPeople("", "bob");
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.of(new ProjectFunction("fn", "Act", "f", Map.of(), Map.of())), id -> Optional.of(flow));
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        FlowCaller caller = (sent, profile, variables) -> {
            if (calls.incrementAndGet() == 4) try { new java.util.concurrent.CountDownLatch(1).await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            return new FlowCaller.Called(List.of(), Map.of(), "no answer");
        };
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> ref.set(new ScenariosPanel(project, planner, new ScenarioRunner(planner, caller),
                new ScenarioFlows(() -> List.of(flow), List::of, List::of), () -> List.of(new ScenariosPanel.Person("bob", "Bob")), () -> folder, ignored -> { }, null)));
        ScenariosPanel panel = ref.get();
        until(() -> panel.scenarioForTest().functions().size() == 1);
        SwingUtilities.invokeAndWait(() -> panel.startBatch(List.of(entry)));
        until(() -> project.runs.containsKey("one"));
        assertEquals(2, project.runs.get("one").rows().size());
        long first = project.runs.get("one").at();

        SwingUtilities.invokeAndWait(() -> panel.startBatch(List.of(entry)));
        until(() -> calls.get() == 4);
        SwingUtilities.invokeAndWait(panel::close);
        ScenarioRun kept = project.runs.get("one");
        assertTrue(kept.at() >= first);
        assertEquals(ScenarioRunner.End.STOPPED, kept.summary().end());
        assertEquals(List.of("n = 1", "n = 2"), kept.rows().stream().map(dev.nquangit.corestra.scenario.ScenarioResult::label).toList());
        assertEquals(List.of(false, true), kept.rows().stream().map(ScenarioRun::earlier).toList());
        assertTrue(kept.summary().warnings().getLast().contains("did not reach 1 case"), kept.summary().toString());
    }

    @Test
    void anImportKeepsAFreeIdAndGivesATakenOneANewId() throws Exception {
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.empty(), id -> Optional.empty());
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        Path library = folder.resolve("library"), file = folder.resolve("shared.yaml"), broken = folder.resolve("broken.yaml");
        java.nio.file.Files.writeString(file, ScenarioFolder.write(calling("shared", "Shared")));
        java.nio.file.Files.writeString(broken, "nope: 1");
        SwingUtilities.invokeAndWait(() -> ref.set(new ScenariosPanel(new MemoryProject(), planner,
                new ScenarioRunner(planner, (flow, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "")),
                new ScenarioFlows(List::of, List::of, List::of), List::of, () -> library, ignored -> { }, null)));
        SwingUtilities.invokeAndWait(() -> ref.get().importFiles(List.of(file, broken, file)));
        until(() -> new ScenarioFolder(library).list().stream().filter(entry -> !entry.bundled()).count() == 2);
        var ids = new ScenarioFolder(library).list().stream().filter(entry -> !entry.bundled()).map(entry -> entry.scenario().id()).toList();
        assertEquals(1, ids.stream().filter("shared"::equals).count(), ids.toString());
        ref.get().close();
    }

    /** A question about a flow makes one scenario and one function, finds them again, and Undo leaves nothing behind. */
    @Test
    void aQuestionMakesOneScenarioOpensItAgainAndCanBeUndone() throws Exception {
        var step = new dev.nquangit.corestra.flow.FlowStep("s1", "Submit", true, "", new dev.nquangit.corestra.flow.StoredRequestTemplate("POST", "https", "example.test", 443, "/pay", List.of(), ""),
                List.of(), List.of(), List.of(), dev.nquangit.corestra.flow.FlowStep.StepErrorStrategy.FAIL_FLOW);
        var flow = new dev.nquangit.corestra.flow.FlowDefinition("f", "Pay", "", true, List.of(step), null, null, null);
        ScenarioProject project = new dev.nquangit.corestra.scenario.StoredScenarioProject(dev.nquangit.corestra.ui.flowise.FlowisePerformanceTest.persistence());
        ScenarioPlanner planner = new ScenarioPlanner(project::function, id -> Optional.of(flow));
        java.util.concurrent.atomic.AtomicInteger shown = new java.util.concurrent.atomic.AtomicInteger();
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> ref.set(new ScenariosPanel(project, planner, new ScenarioRunner(planner, (sent, profile, variables) -> { throw new AssertionError("nothing may be sent"); }),
                new ScenarioFlows(() -> List.of(flow), List::of, List::of), List::of, () -> folder, ignored -> { }, null)));
        ScenariosPanel panel = ref.get();
        until(() -> !panel.scenarioForTest().functions().isEmpty()); // the first template is open
        String before = panel.scenarioForTest().id();
        java.util.concurrent.Callable<List<javax.swing.JMenuItem>> items = () -> {
            var menu = panel.testMenu(flow, shown::incrementAndGet); menu.setSelected(true);
            return java.util.stream.IntStream.range(0, menu.getItemCount()).mapToObj(menu::getItem).toList();
        };
        for (int time = 1; time <= 2; time++) {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    assertEquals(List.of("Can another person use my requests? (no request holds an id or a value of an earlier step)", "Can it be done twice at the same time?",
                            "Can a used value be used again? (no request that changes something sends an earlier value, except a session)"), items.call().stream().map(javax.swing.JMenuItem::getText).toList());
                    assertEquals(List.of(false, true, false), items.call().stream().map(Component::isEnabled).toList());
                    items.call().get(1).doClick();
                } catch (Exception failed) { throw new AssertionError(failed); }
            });
            int asked = time;
            until(() -> shown.get() == asked && panel.scenarioForTest().name().equals("Pay: at the same time"));
            Thread.sleep(100);
            assertEquals(1, project.functions().size());
            assertEquals(1, new ScenarioFolder(folder).list().stream().filter(entry -> !entry.bundled()).count());
        }
        until(() -> find(panel, javax.swing.JLabel.class, label -> label.getText() != null && label.getText().startsWith("Ready · Submit is sent up to 10 times")) != null);

        // its function was deleted while the scenario is open: asking again binds it and leaves the rest of the setup alone
        String id = panel.scenarioForTest().id();
        SwingUtilities.invokeAndWait(() -> { project.deleteFunction(project.functions().getFirst().id()); project.saveSetup(id, project.setup(id).withLimits(77, 5)); panel.reopenForTest(); });
        SwingUtilities.invokeAndWait(() -> panel.ask(flow, dev.nquangit.corestra.scenario.FlowQuestion.AT_ONCE));
        until(() -> project.functions().size() == 1);
        java.util.concurrent.CountDownLatch flushed = new java.util.concurrent.CountDownLatch(1);
        Thread.sleep(200);
        SwingUtilities.invokeAndWait(() -> panel.flushThen(flushed::countDown));
        assertTrue(flushed.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(project.functions().getFirst().id(), project.setup(id).functions().get("action").functionId());
        assertEquals(77, project.setup(id).maxRequests());

        SwingUtilities.invokeAndWait(() -> {
            var entry = new ScenarioFolder(folder).list().stream().filter(each -> !each.bundled()).findFirst().orElseThrow();
            panel.undoQuestionForTest(entry, project.functions().getFirst(), before);
        });
        until(() -> panel.scenarioForTest().id().equals(before));
        assertEquals(List.of(), project.functions());
        assertTrue(new ScenarioFolder(folder).list().stream().allMatch(ScenarioFolder.Entry::bundled));

        // Undo while another scenario is open and has something typed in it
        ScenarioFolder.Entry other = new ScenarioFolder(folder).save(null, calling("other", "Other"), false);
        SwingUtilities.invokeAndWait(() -> panel.ask(flow, dev.nquangit.corestra.scenario.FlowQuestion.AT_ONCE));
        until(() -> panel.scenarioForTest().id().equals(id));
        SwingUtilities.invokeAndWait(() -> {
            var entry = new ScenarioFolder(folder).list().stream().filter(each -> each.scenario().id().equals(id)).findFirst().orElseThrow();
            panel.openEntryForTest(other);
            find(panel, JTextField.class, field -> "500".equals(field.getText())).setText("9000");
            panel.undoQuestionForTest(entry, project.functions().getFirst(), before);
        });
        until(() -> project.setup("other").maxRequests() == 9000);
        assertEquals("other", panel.scenarioForTest().id());
        panel.close();
    }

    private static final class MemoryProject implements ScenarioProject {
        private ScenarioSetup setup = ScenarioSetup.empty();
        @Override public List<ProjectFunction> functions() { return List.of(); }
        @Override public Optional<ProjectFunction> function(String id) { return Optional.empty(); }
        @Override public void saveFunction(ProjectFunction function) { }
        @Override public void deleteFunction(String id) { }
        @Override public ScenarioSetup setup(String scenarioId) { return setup; }
        @Override public void saveSetup(String scenarioId, ScenarioSetup setup) { this.setup = setup; }
        final Map<String, ScenarioRun> runs = new java.util.concurrent.ConcurrentHashMap<>();
        @Override public Optional<ScenarioRun> lastRun(String scenarioId) { return Optional.ofNullable(runs.get(scenarioId)); }
        @Override public void saveRun(String scenarioId, ScenarioRun run) { if (run == null) runs.remove(scenarioId); else runs.put(scenarioId, run); }
    }
}
