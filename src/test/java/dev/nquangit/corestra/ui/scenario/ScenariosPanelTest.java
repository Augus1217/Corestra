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
import dev.nquangit.corestra.scenario.ScenarioTest;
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
            panel.libraryPage.openForTest(Scenario.create("s", "Smoke"));
            panel.libraryPage.addBlock(Scenario.Block.vary("value", "1, 2", List.of()), List.of(0));
            JTextField name = field(panel.libraryPage.editorForTest(), "Value name");
            javax.swing.JTextArea values = find(panel.libraryPage.editorForTest(), javax.swing.JTextArea.class, area -> area.getText().equals("1, 2"));
            name.setText("amount");
            name.postActionEvent();
            values.setText("5, 6");
            panel.libraryPage.addBlock(Scenario.Block.repeat("2", List.of()), List.of(0));
            ref.set(panel);
        });
        Scenario.Block vary = ref.get().libraryPage.scenarioForTest().run().get(1);
        assertEquals("amount", vary.vary());
        assertEquals("5, 6", vary.values());
        ref.get().close();
    }

    @Test
    void aLimitTypedJustBeforeTestCounts() throws Exception {
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.empty(), id -> Optional.empty());
        MemoryProject project = new MemoryProject();
        project.save(List.of(), List.of(new ScenarioTest("t", "s", Scenario.create("s", "Smoke"), null)));
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        java.util.concurrent.CountDownLatch flushed = new java.util.concurrent.CountDownLatch(1);
        SwingUtilities.invokeAndWait(() -> {
            ScenariosPanel panel = new ScenariosPanel(project, planner,
                    new ScenarioRunner(planner, (flow, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "")),
                    new ScenarioFlows(List::of, List::of, List::of), List::of, () -> folder, ignored -> { }, null);
            panel.testsPage.open("t");
            find(panel, JTextField.class, field -> "500".equals(field.getText())).setText("9000");
            panel.testsPage.flushThen(flushed::countDown);
            ref.set(panel);
        });
        assertEquals(true, flushed.await(5, java.util.concurrent.TimeUnit.SECONDS));
        ref.get().close();
        assertEquals(9000, project.setup("t").maxRequests());
    }

    @Test
    void anotherChoiceInTheSameFormKeepsTextTypedJustBefore() throws Exception {
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.empty(), id -> Optional.empty());
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            ScenariosPanel panel = new ScenariosPanel(new MemoryProject(), planner,
                    new ScenarioRunner(planner, (flow, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "")),
                    new ScenarioFlows(List::of, List::of, List::of), List::of, () -> folder, ignored -> { }, null);
            panel.libraryPage.openForTest(Scenario.create("s", "Smoke"));
            panel.libraryPage.addBlock(Scenario.Block.repeat("2", List.of()), List.of(0));
            javax.swing.JComboBox<?> times = find(panel.libraryPage.editorForTest(), javax.swing.JComboBox.class, box -> true);
            ((JTextField) times.getEditor().getEditorComponent()).setText("7");
            find(panel.libraryPage.editorForTest(), javax.swing.AbstractButton.class, button -> "At the same time".equals(button.getText())).doClick();
            ref.set(panel);
        });
        Scenario.Block repeat = ref.get().libraryPage.scenarioForTest().run().getFirst();
        assertEquals("7", repeat.repeat());
        assertEquals(true, repeat.together());
        ref.get().close();
    }

    @Test
    void aDeletedSessionOrResetFunctionIsShownAsDeletedAndHoldsTheTestBack() throws Exception {
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.empty(), id -> Optional.empty());
        MemoryProject project = new MemoryProject();
        project.saveTest(new ScenarioTest("t", "s", Scenario.create("s", "Smoke"), new ScenarioSetup(Map.of(), Map.of(), "gone", "", List.of(), 500, 0, "deleted")));
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            ScenariosPanel panel = new ScenariosPanel(project, planner,
                    new ScenarioRunner(planner, (flow, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "")),
                    new ScenarioFlows(List::of, List::of, List::of), List::of, () -> folder, ignored -> { }, null);
            panel.testsPage.open("t");
            ref.set(panel);
        });
        for (String shown : List.of("Deleted session", "Deleted function"))
            assertNotNull(find(ref.get(), javax.swing.JComboBox.class, box -> box.getSelectedItem() != null && shown.equals(box.getSelectedItem().toString())), shown);
        assertFalse(find(ref.get(), javax.swing.AbstractButton.class, button -> button.getText() != null && button.getText().endsWith("Test")).isEnabled());
        assertEquals("deleted", project.setup("t").before(), "opening the page changes nothing");
        ref.get().close();
    }

    static <T extends Component> T find(Container root, Class<T> type, java.util.function.Predicate<T> matches) {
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
            panel.libraryPage.openForTest(Scenario.create("s", "Smoke"));
            panel.libraryPage.addBlock(Scenario.Block.repeat("2", List.of()), List.of(0));
            panel.libraryPage.addBlock(Scenario.Block.call("pay", Scenario.Who.ME, Map.of()), List.of(1));
            panel.libraryPage.moveBlock(List.of(1), List.of(0, 0));
            panel.libraryPage.deleteBlock(List.of(0, 0));
            ref.set(panel);
        });

        assertEquals(1, ref.get().libraryPage.scenarioForTest().run().size());
        assertEquals(0, ref.get().libraryPage.scenarioForTest().run().getFirst().blocks().size());
        ref.get().close();
    }

    static Scenario calling(String id, String name) {
        return Scenario.create(id, name).withFunctions(List.of(new Scenario.Fn("act", List.of(), List.of(), "")))
                .withRun(List.of(Scenario.Block.call("act", Scenario.Who.OTHER, Map.of()))).withRules(List.of(Scenario.Rule.refused(Scenario.Who.OTHER)));
    }

    static void until(java.util.concurrent.Callable<Boolean> done) throws Exception {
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
    void severalTestsRunOneAfterAnotherKeepTheirResultsAndAStopEndsAllOfThem() throws Exception {
        ScenarioFolder files = new ScenarioFolder(folder);
        for (String each : List.of("one", "two", "three")) files.save(null, calling(each, "The " + each), false);
        var step = new dev.nquangit.corestra.flow.FlowStep("s1", "Act", true, "", new dev.nquangit.corestra.flow.StoredRequestTemplate("GET", "https", "example.test", 443, "/", List.of(), ""),
                List.of(), List.of(), List.of(), dev.nquangit.corestra.flow.FlowStep.StepErrorStrategy.FAIL_FLOW);
        var flow = new dev.nquangit.corestra.flow.FlowDefinition("f", "Act", "", true, List.of(step), null, null, null);
        MemoryProject project = new MemoryProject();
        for (String each : List.of("one", "two", "three")) project.put(each, readyToRun());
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
        until(() -> panel.libraryLoaded() && panel.testsPage.rows().size() == 3);
        java.util.function.Function<String, TestList.Row> row = id -> TestList.find(panel.testsPage.rows(), id);
        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(List.of(row.apply("one"), row.apply("two"), row.apply("three"))));
        until(() -> project.runs.size() == 3);
        assertEquals(3, calls.get());
        for (ScenarioRun run : project.runs.values()) assertEquals(1, run.rows().size(), run.toString());
        assertEquals("three", panel.testsPage.testForTest().id());

        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(List.of(row.apply("one"), row.apply("two"))));
        until(() -> calls.get() == 4);
        Thread.sleep(450); // the button ignores a second press right after Test
        SwingUtilities.invokeAndWait(() -> find(panel, javax.swing.AbstractButton.class, button -> "■ Stop".equals(button.getText())).doClick());
        until(() -> find(panel, javax.swing.AbstractButton.class, button -> "▶ Test".equals(button.getText())) != null);
        Thread.sleep(200);
        assertEquals(4, calls.get(), "the second test of the batch was not started");
        panel.close();
    }

    /** A new scenario starts in its name; a run that switches the test list off leaves the focus on the results, not on "Open in Library". */
    @Test
    void theFocusStartsInTheNameAndStaysWithTheResults() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
        new ScenarioFolder(folder).save(null, calling("one", "One"), false);
        var step = new dev.nquangit.corestra.flow.FlowStep("s1", "Act", true, "", new dev.nquangit.corestra.flow.StoredRequestTemplate("POST", "https", "example.test", 443, "/", List.of(), ""),
                List.of(), List.of(), List.of(), dev.nquangit.corestra.flow.FlowStep.StepErrorStrategy.FAIL_FLOW);
        var flow = new dev.nquangit.corestra.flow.FlowDefinition("f", "Act", "", true, List.of(step), null, null, null);
        MemoryProject project = new MemoryProject();
        project.put("one", readyToRun());
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.of(new ProjectFunction("fn", "Act", "f", Map.of(), Map.of())), id -> Optional.of(flow));
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        javax.swing.JFrame[] frame = new javax.swing.JFrame[1];
        java.util.function.Supplier<java.awt.Component> owner = () -> java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        SwingUtilities.invokeAndWait(() -> {
            ref.set(new ScenariosPanel(project, planner, new ScenarioRunner(planner, (sent, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "no answer")),
                    new ScenarioFlows(() -> List.of(flow), List::of, List::of), () -> List.of(new ScenariosPanel.Person("bob", "Bob")), () -> folder, ignored -> { }, null));
            javax.swing.JTabbedPane tabs = new javax.swing.JTabbedPane();
            tabs.addTab("Scenarios", ref.get());
            dev.nquangit.corestra.ui.component.OverlayHost host = new dev.nquangit.corestra.ui.component.OverlayHost(tabs);
            host.setTabs(tabs);
            frame[0] = new javax.swing.JFrame();
            frame[0].add(host);
            frame[0].setSize(1200, 700);
            frame[0].setVisible(true);
        });
        ScenariosPanel panel = ref.get();
        try {
            until(() -> panel.libraryLoaded() && panel.testsPage.rows().size() == 1);
            javax.swing.JList<?> list = find(panel, javax.swing.JList.class, javax.swing.JList::isShowing);
            SwingUtilities.invokeAndWait(list::requestFocusInWindow);
            until(() -> owner.get() == list);
            SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(panel.testsPage.rows()));
            until(() -> project.runs.containsKey("one") && !panel.testsPage.running());
            until(() -> owner.get() == panel.testsPage.results.table);

            SwingUtilities.invokeAndWait(() -> panel.showLibrary("one"));
            SwingUtilities.invokeAndWait(() -> find(panel, javax.swing.AbstractButton.class, button -> "+ New scenario".equals(button.getText())).doClick());
            until(() -> owner.get() instanceof JTextField name && LibraryPage.UNTITLED.equals(name.getSelectedText()));
        } finally {
            SwingUtilities.invokeAndWait(frame[0]::dispose);
            panel.close();
        }
    }

    /** Marks of single cases are kept with the test and judge the rows on screen at once; several cases run again in one run. */
    @Test
    void findingsAreAllowedAndSeveralCasesRunAgain() throws Exception {
        Scenario three = calling("one", "One").withRun(List.of(Scenario.Block.vary("n", "1, 2, 3", List.of(Scenario.Block.call("act", Scenario.Who.OTHER, Map.of())))));
        new ScenarioFolder(folder).save(null, three, false);
        var step = new dev.nquangit.corestra.flow.FlowStep("s1", "Act", true, "", new dev.nquangit.corestra.flow.StoredRequestTemplate("POST", "https", "example.test", 443, "/", List.of(), ""),
                List.of(), List.of(), List.of(), dev.nquangit.corestra.flow.FlowStep.StepErrorStrategy.FAIL_FLOW);
        var flow = new dev.nquangit.corestra.flow.FlowDefinition("f", "Act", "", true, List.of(step), null, null, null);
        MemoryProject project = new MemoryProject();
        project.put("one", readyToRun());
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.of(new ProjectFunction("fn", "Act", "f", Map.of(), Map.of())), id -> Optional.of(flow));
        FlowCaller caller = (sent, profile, variables) -> new FlowCaller.Called(List.of(new dev.nquangit.corestra.flow.execution.StepExecutionRecord("s1", "POST / HTTP/1.1\r\n\r\n", "HTTP/1.1 200 OK\r\n\r\n", 200, true, "", 1, 1, Map.of(),
                dev.nquangit.corestra.flow.execution.ExecutionFailureType.NONE)), Map.of(), "");
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> ref.set(new ScenariosPanel(project, planner, new ScenarioRunner(planner, caller),
                new ScenarioFlows(() -> List.of(flow), List::of, List::of), () -> List.of(new ScenariosPanel.Person("bob", "Bob")), () -> folder, ignored -> { }, null)));
        ScenariosPanel panel = ref.get();
        until(() -> panel.libraryLoaded() && panel.testsPage.rows().size() == 1);
        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(panel.testsPage.rows()));
        until(() -> project.runs.containsKey("one") && !panel.testsPage.running());
        java.util.function.Supplier<String> says = () -> panel.testsPage.rows().getFirst().pill().text();
        until(() -> "3 to check".equals(says.get()));
        SwingUtilities.invokeAndWait(() -> panel.testsPage.allow(panel.testsPage.results.rows(), "Bob is staff"));
        until(() -> "OK, 3 allowed".equals(says.get()) && project.setup("one").allowed().size() == 3);
        assertEquals(dev.nquangit.corestra.scenario.ScenarioResult.Verdict.CHECK, project.runs.get("one").rows().getFirst().verdict(), "stored as the run gave it");

        SwingUtilities.invokeAndWait(() -> { panel.testsPage.results.table.setRowSelectionInterval(0, 1); panel.testsPage.results.runAgain(); });
        until(() -> project.runs.get("one").rows().size() == 5 && !panel.testsPage.running());
        assertEquals(List.of("Again: n = 1", "Again: n = 2"), project.runs.get("one").rows().subList(3, 5).stream().map(dev.nquangit.corestra.scenario.ScenarioResult::label).toList());
        until(() -> "OK, 3 allowed".equals(says.get()));
        SwingUtilities.invokeAndWait(() -> assertNotNull(find(panel.testsPage, javax.swing.JLabel.class, label -> label.getText() != null && label.getText().startsWith("Ran again · 2 of 2 cases · 2 requests · 0 broken, 0 to check, 2 allowed"))));

        AtomicReference<String> opened = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            panel.setOpenManual((flows, people, notes) -> opened.set(flows.flows().getFirst().name() + " " + people + " " + notes));
            panel.testsPage.openInManual(panel.testsPage.results.rows().get(1));
        });
        until(() -> opened.get() != null);
        assertEquals("One · n = 2 [bob] []", opened.get());
        SwingUtilities.invokeAndWait(panel::close);
    }

    /** A list that a function gives is read by the run, shown above the results and kept; the page asks for the person only that list needs. */
    @Test
    void aListFromAFunctionIsReadShownAndKept() throws Exception {
        new ScenarioFolder(folder).save(null, calling("one", "One").withInputs(List.of(new Scenario.Input("ids", "1", ""))).withRules(List.of())
                .withRun(List.of(Scenario.Block.vary("n", "{{ids}}", List.of(Scenario.Block.call("act", null, Map.of()))))), false);
        var step = new dev.nquangit.corestra.flow.FlowStep("s1", "Act", true, "", new dev.nquangit.corestra.flow.StoredRequestTemplate("GET", "https", "example.test", 443, "/", List.of(), ""),
                List.of(), List.of(), List.of(), dev.nquangit.corestra.flow.FlowStep.StepErrorStrategy.FAIL_FLOW);
        var flow = new dev.nquangit.corestra.flow.FlowDefinition("f", "Act", "", true, List.of(step), null, null, null);
        MemoryProject project = new MemoryProject();
        project.put("one", readyToRun().withPeople("ann", "bob").withInputs(Map.of("ids", "each(Orders.ids as other)")));
        ProjectFunction act = new ProjectFunction("fn", "Act", "f", Map.of(), Map.of());
        ProjectFunction orders = new ProjectFunction("orders", "Orders", "f", Map.of(), Map.of("ids", ProjectFunction.Slot.variable("ids")));
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.of(id.equals("orders") ? orders : act), id -> Optional.of(flow), id -> false, () -> List.of(act, orders));
        List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
        AtomicReference<String> gives = new AtomicReference<>("[7, 8]");
        FlowCaller caller = (sent, profile, variables) -> {
            asked.add(profile);
            return new FlowCaller.Called(List.of(new dev.nquangit.corestra.flow.execution.StepExecutionRecord("s1", "GET / HTTP/1.1\r\n\r\n", "HTTP/1.1 200 OK\r\n\r\n", 200, true, "", 1, 1, Map.of(),
                    dev.nquangit.corestra.flow.execution.ExecutionFailureType.NONE)), Map.of("ids", gives.get()), "");
        };
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> ref.set(new ScenariosPanel(project, planner, new ScenarioRunner(planner, caller),
                new ScenarioFlows(() -> List.of(flow), List::of, List::of), () -> List.of(new ScenariosPanel.Person("ann", "Ann"), new ScenariosPanel.Person("bob", "Bob")), () -> folder, ignored -> { }, null)));
        ScenariosPanel panel = ref.get();
        until(() -> panel.libraryLoaded() && panel.testsPage.rows().size() == 1);
        SwingUtilities.invokeAndWait(() -> assertNotNull(find(panel.testsPage, javax.swing.JLabel.class, label -> "and the other person".equals(label.getText()))));
        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(panel.testsPage.rows()));
        until(() -> project.runs.containsKey("one") && !panel.testsPage.running());
        assertEquals(List.of("bob", "ann", "ann"), asked);
        assertEquals(Map.of("each(Orders.ids as other)", List.of("7", "8")), project.runs.get("one").lists());
        assertEquals(List.of("n = 7", "n = 8"), project.runs.get("one").rows().stream().map(dev.nquangit.corestra.scenario.ScenarioResult::label).toList());
        until(() -> find(panel.testsPage, javax.swing.text.JTextComponent.class, text -> text.getText().startsWith("Orders.ids as other: 2 values")) != null);

        gives.set("[8, 9]");
        long first = project.runs.get("one").at();
        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(panel.testsPage.rows()));
        until(() -> project.runs.get("one").at() != first && !panel.testsPage.running());
        assertEquals(List.of("7", "8"), project.runs.get("one").listsBefore().lists().get("each(Orders.ids as other)"));
        SwingUtilities.invokeAndWait(panel::close);
    }

    /** What an earlier run found is never lost to a run that was stopped, or to Corestra being closed during one. */
    @Test
    void anUnfinishedRunKeepsTheEarlierRowsAndIsStoredWhenThePanelCloses() throws Exception {
        ScenarioFolder files = new ScenarioFolder(folder);
        Scenario twice = calling("one", "One").withRun(List.of(Scenario.Block.vary("n", "1, 2", List.of(Scenario.Block.call("act", Scenario.Who.OTHER, Map.of())))));
        files.save(null, twice, false);
        var step = new dev.nquangit.corestra.flow.FlowStep("s1", "Act", true, "", new dev.nquangit.corestra.flow.StoredRequestTemplate("GET", "https", "example.test", 443, "/", List.of(), ""),
                List.of(), List.of(), List.of(), dev.nquangit.corestra.flow.FlowStep.StepErrorStrategy.FAIL_FLOW);
        var flow = new dev.nquangit.corestra.flow.FlowDefinition("f", "Act", "", true, List.of(step), null, null, null);
        MemoryProject project = new MemoryProject();
        project.put("one", readyToRun());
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
        until(() -> panel.libraryLoaded() && panel.testsPage.rows().size() == 1);
        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(panel.testsPage.rows()));
        until(() -> project.runs.containsKey("one"));
        assertEquals(2, project.runs.get("one").rows().size());
        long first = project.runs.get("one").at();

        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(panel.testsPage.rows()));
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
        SwingUtilities.invokeAndWait(() -> ref.get().libraryPage.importFiles(List.of(file, broken, file)));
        until(() -> new ScenarioFolder(library).list().stream().filter(entry -> !entry.bundled()).count() == 2);
        var ids = new ScenarioFolder(library).list().stream().filter(entry -> !entry.bundled()).map(entry -> entry.scenario().id()).toList();
        assertEquals(1, ids.stream().filter("shared"::equals).count(), ids.toString());
        ref.get().close();
    }

    static ScenarioSetup readyToRun() { return ScenarioSetup.empty().withFunctions(Map.of("act", new ScenarioSetup.Passed("fn", Map.of()))).withPeople("", "bob"); }

    private static dev.nquangit.corestra.flow.FlowDefinition pay() {
        var step = new dev.nquangit.corestra.flow.FlowStep("s1", "Submit", true, "", new dev.nquangit.corestra.flow.StoredRequestTemplate("POST", "https", "example.test", 443, "/pay", List.of(), ""),
                List.of(), List.of(), List.of(), dev.nquangit.corestra.flow.FlowStep.StepErrorStrategy.FAIL_FLOW);
        return new dev.nquangit.corestra.flow.FlowDefinition("f", "Pay", "", true, List.of(step), null, null, null);
    }

    private ScenariosPanel panel(ScenarioProject project, FlowCaller caller) throws Exception {
        var flow = pay();
        ScenarioPlanner planner = new ScenarioPlanner(project::function, id -> id.equals("f") ? Optional.of(flow) : Optional.empty());
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> ref.set(new ScenariosPanel(project, planner, new ScenarioRunner(planner, caller),
                new ScenarioFlows(() -> List.of(flow), List::of, List::of), () -> List.of(new ScenariosPanel.Person("bob", "Bob")), () -> folder, ignored -> { }, null)));
        until(() -> ref.get().libraryLoaded());
        return ref.get();
    }

    /** What "Test this flow" leads to: tests of library scenarios, no scenario made or changed, nothing sent, and Undo takes all of it back. */
    @Test
    void preparingTestsOfAFlowChangesNoScenarioAndCanBeUndone() throws Exception {
        ScenarioProject project = new dev.nquangit.corestra.scenario.StoredScenarioProject(dev.nquangit.corestra.ui.flowise.FlowisePerformanceTest.persistence());
        ScenariosPanel panel = panel(project, (sent, profile, variables) -> { throw new AssertionError("nothing may be sent"); });
        List<Scenario> library = panel.scenarios();
        SwingUtilities.invokeAndWait(() -> assertNotNull(find(panel.testsPage, javax.swing.text.JTextComponent.class, area -> area.getText().startsWith("A test tries one scenario")), "the first screen says what a test is"));

        java.util.concurrent.FutureTask<java.util.function.Function<dev.nquangit.corestra.flow.FlowDefinition, List<TestPicker.Choice>>> read = new java.util.concurrent.FutureTask<>(panel.testsPage::choices);
        SwingUtilities.invokeAndWait(read);
        List<TestPicker.Choice> choices = read.get().apply(pay());
        assertEquals(library.size(), choices.size(), "every scenario is listed, with a reason when it does not fit");
        List<Scenario> fit = choices.stream().filter(each -> each.fit().kind() != dev.nquangit.corestra.scenario.FlowFit.Kind.NO).map(each -> each.fit().scenario()).toList();
        assertTrue(fit.size() >= 2, choices.toString());

        SwingUtilities.invokeAndWait(() -> panel.testsPage.prepare(pay(), fit));
        until(() -> panel.testsPage.rows().size() == fit.size() && panel.testsPage.testForTest() != null);
        assertEquals(library, panel.scenarios());
        assertTrue(new ScenarioFolder(folder).list().stream().allMatch(ScenarioFolder.Entry::bundled), "no file was made");
        assertEquals(java.util.Set.of("Pay"), panel.testsPage.rows().stream().map(TestList.Row::flow).collect(java.util.stream.Collectors.toSet()));
        assertFalse(project.functions().isEmpty());

        SwingUtilities.invokeAndWait(() -> find(panel.testsPage.side, javax.swing.JList.class, any -> true).getActionMap().get(find(panel.testsPage.side, javax.swing.JList.class, any -> true)
                .getInputMap().get(javax.swing.KeyStroke.getKeyStroke("ctrl Z"))).actionPerformed(null));
        until(() -> panel.testsPage.rows().isEmpty() && project.tests().isEmpty());
        assertEquals(List.of(), project.functions());
        SwingUtilities.invokeAndWait(panel::close);
    }

    private static dev.nquangit.corestra.scenario.ScenarioResult observed(int number, String value) {
        return new dev.nquangit.corestra.scenario.ScenarioResult(number, "n = " + value, "", dev.nquangit.corestra.scenario.ScenarioResult.Verdict.OBSERVED, List.of("Accepted (200)"), List.of(), List.of(), 0, List.of(), "", Map.of("n", value));
    }

    @Test
    void chosenValuesBecomeATestBesideTheOldOneAndUndoTakesItBack() throws Exception {
        Scenario written = calling("one", "One").withRun(List.of(Scenario.Block.vary("n", "1, 2, 3", List.of(Scenario.Block.call("act", Scenario.Who.OTHER, Map.of())))));
        Scenario fed = written.withIdentity("two", "Two").withInputs(List.of(new Scenario.Input("list", "1, 2, 3", ""))).withRun(List.of(written.run().getFirst().withValues("{{list}}")));
        ScenarioFolder files = new ScenarioFolder(folder);
        files.save(null, written, false); files.save(null, fed, false);
        MemoryProject project = new MemoryProject();
        project.put("one", readyToRun()); project.put("two", readyToRun());
        ScenariosPanel panel = panel(project, (sent, profile, variables) -> { throw new AssertionError("nothing may be sent"); });
        List<Scenario> library = panel.scenarios();
        until(() -> panel.testsPage.rows().size() == 2);

        for (String old : List.of("one", "two")) {
            SwingUtilities.invokeAndWait(() -> { panel.testsPage.open(old); panel.testsPage.newTest(List.of(observed(1, "2"), observed(3, "a, b"))); });
            until(() -> project.tests.size() == 3 && !panel.testsPage.testForTest().id().equals(old));
            ScenarioTest made = panel.testsPage.testForTest();
            assertFalse(panel.testsPage.running()); assertEquals(project.tests.get(made.id()), made);
            assertEquals(project.setup(old).functions(), made.setup().functions());
            if (old.equals("two")) { assertEquals("two", made.scenarioId()); assertEquals(Map.of("list", "2, \"a, b\""), made.setup().inputs()); }
            else {
                assertFalse(made.scenarioId().equals("one")); assertEquals("One · 2 values", made.scenario().name());
                assertEquals("2, \"a, b\"", made.scenario().run().getFirst().values());
            }
            SwingUtilities.invokeAndWait(() -> undo(panel));
            until(() -> project.tests.size() == 2 && panel.testsPage.rows().size() == 2);
            assertEquals(old, panel.testsPage.testForTest().id());
        }
        assertEquals(library, panel.scenarios(), "a test never writes the Library");
        SwingUtilities.invokeAndWait(panel::close);
    }

    @Test
    void aListThatWasReadCanBeKeptInTheTest() throws Exception {
        String live = "each(act.ids)";
        Scenario written = calling("one", "One").withRun(List.of(Scenario.Block.vary("n", live, List.of(Scenario.Block.call("act", Scenario.Who.OTHER, Map.of())))));
        Scenario fed = written.withIdentity("two", "Two").withInputs(List.of(new Scenario.Input("list", "1", ""))).withRun(List.of(written.run().getFirst().withValues("{{list}}")));
        ScenarioFolder files = new ScenarioFolder(folder);
        files.save(null, written, false); files.save(null, fed, false);
        MemoryProject project = new MemoryProject();
        project.put("one", readyToRun()); project.put("two", readyToRun().withInputs(Map.of("list", live)));
        for (String each : List.of("one", "two")) project.runs.put(each, new ScenarioRun(5, new ScenarioRunner.Summary(ScenarioRunner.End.DONE, 2, 3, ""), List.of(observed(1, "7"), observed(2, "8")), Map.of(), "", Map.of(live, List.of("7", "8"))));
        ScenariosPanel panel = panel(project, (sent, profile, variables) -> { throw new AssertionError("nothing may be sent"); });
        List<Scenario> library = panel.scenarios();
        until(() -> panel.testsPage.rows().size() == 2 && panel.testsPage.rows().stream().allMatch(row -> row.pill() != null && "Observed".equals(row.pill().text())));
        java.util.function.Supplier<javax.swing.AbstractButton> keep = () -> find(panel.testsPage.results.lists, javax.swing.AbstractButton.class, each -> "Keep these values".equals(each.getText()));

        for (String id : List.of("one", "two")) {
            ScenarioTest before = project.tests.get(id);
            SwingUtilities.invokeAndWait(() -> { panel.testsPage.open(id); assertTrue(panel.testsPage.results.lists.isVisible()); keep.get().doClick(); });
            until(() -> keep.get() == null);
            ScenarioTest now = project.tests.get(id);
            if (id.equals("one")) { assertFalse(now.scenarioId().equals("one")); assertEquals("7, 8", now.scenario().run().getFirst().values()); }
            else { assertEquals("two", now.scenarioId()); assertEquals("7, 8", now.setup().inputs().get("list")); }
            SwingUtilities.invokeAndWait(() -> undo(panel));
            until(() -> keep.get() != null);
            assertEquals(before.scenarioId(), project.tests.get(id).scenarioId()); assertEquals(before.setup(), project.tests.get(id).setup());
        }
        assertEquals(library, panel.scenarios());
        SwingUtilities.invokeAndWait(panel::close);
    }

    @Test
    void aRunThatOnlyObservesSaysHowTheServerAnswered() {
        java.util.function.BiFunction<Integer, String, dev.nquangit.corestra.scenario.ScenarioResult> row = (status, answer) -> new dev.nquangit.corestra.scenario.ScenarioResult(status, "n", "", dev.nquangit.corestra.scenario.ScenarioResult.Verdict.OBSERVED, List.of("x"), List.of(),
                List.of(new dev.nquangit.corestra.scenario.ScenarioResult.Sent("1 Pay", "me", status, "", "", "", false, "", answer, 1, 1, "", "")), 0);
        var rows = List.of(row.apply(403, "refused: 403"), row.apply(200, "accepted: 200"), row.apply(200, "accepted: 200"), row.apply(500, "unclear: 500"));
        assertEquals("2 accepted, 1 refused, 1 unclear", TestsPage.counts(rows));
        var outcome = TestsPage.outcome(new ScenarioRun(1, new ScenarioRunner.Summary(ScenarioRunner.End.DONE, 4, 4, ""), rows, Map.of()));
        assertEquals("Observed", outcome.text()); assertEquals(dev.nquangit.corestra.ui.component.UiPalette.Tone.MUTED, outcome.tone());
    }

    /** The results stay readable by the scenario they were judged by; the next run takes the newest one. */
    @Test
    void anEditedScenarioReachesItsTestsAndARunKeepsTheOneItUsed() throws Exception {
        new ScenarioFolder(folder).save(null, calling("one", "One"), false);
        MemoryProject project = new MemoryProject();
        project.functions.put("fn", new ProjectFunction("fn", "Act", "f", Map.of(), Map.of()));
        project.put("one", readyToRun());
        ScenariosPanel panel = panel(project, (sent, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "no answer"));
        until(() -> panel.testsPage.rows().size() == 1 && !panel.testsPage.rows().getFirst().needs());
        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(panel.testsPage.rows()));
        until(() -> project.runs.containsKey("one") && !panel.testsPage.running());
        assertEquals("One", project.tests.get("one").scenario().name());
        assertEquals(List.of("1 test"), panel.libraryPage.entriesForTest().stream().filter(each -> !each.bundled()).map(panel.libraryPage.listForTest()::shown).map(GroupedList.Outcome::text).toList());

        SwingUtilities.invokeAndWait(() -> { panel.libraryPage.show("one"); });
        until(() -> panel.libraryPage.scenarioForTest().id().equals("one"));
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.addBlock(Scenario.Block.call("act", Scenario.Who.ME, Map.of()), List.of(1)));
        until(() -> panel.testsPage.rows().getFirst().detail().endsWith("scenario changed since"));
        assertEquals(1, project.tests.get("one").scenario().run().size(), "the results are still read with the scenario they were judged by");
        until(() -> new ScenarioFolder(folder).list().stream().anyMatch(each -> !each.bundled() && each.scenario().run().size() == 2));

        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(panel.testsPage.rows()));
        until(() -> !panel.testsPage.running() && project.tests.get("one").scenario().run().size() == 2);
        until(() -> !panel.testsPage.rows().getFirst().detail().endsWith("scenario changed since"));

        // its file goes: the test keeps its copy, and can put it back
        ScenarioFolder own = new ScenarioFolder(folder);
        for (ScenarioFolder.Entry each : own.list()) if (!each.bundled()) java.nio.file.Files.delete(each.path());
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.reloadFromDisk(null));
        until(() -> panel.scenario("one") == null);
        until(() -> find(panel.testsPage, javax.swing.AbstractButton.class, each -> "Add to Library".equals(each.getText())).getParent().isVisible());
        assertFalse(panel.testsPage.rows().getFirst().needs(), "it still runs");
        SwingUtilities.invokeAndWait(() -> find(panel.testsPage, javax.swing.AbstractButton.class, each -> "Add to Library".equals(each.getText())).doClick());
        until(() -> panel.scenario("one") != null);
        assertEquals(2, panel.scenario("one").run().size());
        SwingUtilities.invokeAndWait(panel::close);
    }

    @Test
    void aDeletedTestComesBackWithItsResults() throws Exception {
        new ScenarioFolder(folder).save(null, calling("one", "One"), false);
        MemoryProject project = new MemoryProject();
        project.functions.put("fn", new ProjectFunction("fn", "Act", "f", Map.of(), Map.of()));
        project.put("one", readyToRun());
        ScenariosPanel panel = panel(project, (sent, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "no answer"));
        until(() -> panel.testsPage.rows().size() == 1 && !panel.testsPage.rows().getFirst().needs());
        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(panel.testsPage.rows()));
        until(() -> project.runs.containsKey("one") && !panel.testsPage.running());
        SwingUtilities.invokeAndWait(() -> { find(panel.testsPage, JTextField.class, field -> "500".equals(field.getText())).setText("77"); panel.testsPage.delete(panel.testsPage.rows().getFirst()); });
        until(() -> project.tests.isEmpty() && panel.testsPage.rows().isEmpty());
        assertEquals(Map.of(), project.runs);
        javax.swing.JList<?> list = find(panel.testsPage.side, javax.swing.JList.class, any -> true);
        SwingUtilities.invokeAndWait(() -> list.getActionMap().get(list.getInputMap().get(javax.swing.KeyStroke.getKeyStroke("ctrl Z"))).actionPerformed(null));
        until(() -> panel.testsPage.testForTest() != null && panel.testsPage.rows().size() == 1);
        assertEquals(77, project.setup("one").maxRequests(), "with what was typed just before");
        assertEquals(1, project.runs.get("one").rows().size());
        SwingUtilities.invokeAndWait(panel::close);
    }

    /** Everybody the scenario names is chosen under Run as; a rename in the scenario keeps the choice, and a deleted session says whose it was. */
    @Test
    void theScenariosOwnPeopleAreChosenUnderRunAs() throws Exception {
        Scenario.Who maker = Scenario.Who.of("maker"), checker = Scenario.Who.of("checker");
        Scenario two = Scenario.create("one", "One").withFunctions(List.of(new Scenario.Fn("act", List.of(), List.of(), ""))).withPeople(List.of(new Scenario.Person("maker", "Creates"), new Scenario.Person("checker", "Approves")))
                .withRun(List.of(Scenario.Block.call("act", checker, Map.of()), Scenario.Block.call("act", maker, Map.of()))).withRules(List.of(Scenario.Rule.refused(maker)));
        new ScenarioFolder(folder).save(null, two, false);
        MemoryProject project = new MemoryProject();
        project.functions.put("fn", new ProjectFunction("fn", "Act", "f", Map.of(), Map.of()));
        project.put("one", readyToRun().withPeople("", "").withPerson(checker, "gone"));
        ScenariosPanel panel = panel(project, (sent, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "no answer"));
        until(() -> panel.testsPage.rows().size() == 1);
        SwingUtilities.invokeAndWait(() -> panel.testsPage.open("one"));
        java.util.function.Function<String, javax.swing.JComboBox<?>> choice = name -> {
            javax.swing.JLabel label = find(panel.testsPage, javax.swing.JLabel.class, each -> name.equals(each.getText()) && each.getLabelFor() instanceof javax.swing.JComboBox);
            return label == null ? null : (javax.swing.JComboBox<?>) label.getLabelFor();
        };
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("Not chosen", String.valueOf(choice.apply("maker").getSelectedItem()));
            assertEquals("Creates", choice.apply("maker").getToolTipText());
            assertEquals("Deleted session", String.valueOf(choice.apply("checker").getSelectedItem()));
            assertEquals(null, find(panel.testsPage, javax.swing.JComboBox.class, box -> box.getItemCount() > 0 && "As captured".equals(String.valueOf(box.getItemAt(0)))), "nothing is sent as me");
            choice.apply("maker").setSelectedIndex(1);
        });
        until(() -> project.setup("one").person(maker).equals("bob") && panel.testsPage.rows().getFirst().detail().equals("The session chosen for checker was deleted; choose another"));

        SwingUtilities.invokeAndWait(() -> { panel.libraryPage.show("one"); });
        until(() -> panel.libraryPage.scenarioForTest().id().equals("one"));
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.formsForTest().renamePerson("maker", new Scenario.Person("author", "Writes")));
        until(() -> "bob".equals(project.setup("one").person(Scenario.Who.of("author"))));
        SwingUtilities.invokeAndWait(() -> assertEquals("Bob", String.valueOf(choice.apply("author").getSelectedItem())));
        SwingUtilities.invokeAndWait(panel::close);
    }

    /** A step that decides which was only guessed does not hold the test back, but the user reads it before pressing Test. */
    @Test
    void whatThePlannerOnlyGuessedIsShownAboveThePlan() throws Exception {
        new ScenarioFolder(folder).save(null, calling("one", "One"), false);
        java.util.function.Function<String, dev.nquangit.corestra.flow.FlowStep> step = name -> new dev.nquangit.corestra.flow.FlowStep(name, name, true, "", new dev.nquangit.corestra.flow.StoredRequestTemplate("POST", "https", "example.test", 443, "/", List.of(), ""),
                List.of(), List.of(), List.of(), dev.nquangit.corestra.flow.FlowStep.StepErrorStrategy.FAIL_FLOW);
        var flow = new dev.nquangit.corestra.flow.FlowDefinition("f", "Act", "", true, List.of(step.apply("Pay"), step.apply("Track")), null, null, null);
        MemoryProject project = new MemoryProject();
        project.functions.put("fn", new ProjectFunction("fn", "Act", "f", Map.of(), Map.of()));
        project.put("one", readyToRun());
        ScenarioPlanner planner = new ScenarioPlanner(project::function, id -> Optional.of(flow));
        AtomicReference<ScenariosPanel> ref = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> ref.set(new ScenariosPanel(project, planner, new ScenarioRunner(planner, (sent, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "no answer")),
                new ScenarioFlows(() -> List.of(flow), List::of, List::of), () -> List.of(new ScenariosPanel.Person("bob", "Bob")), () -> folder, ignored -> { }, null)));
        until(() -> ref.get().testsPage.rows().size() == 1);
        SwingUtilities.invokeAndWait(() -> ref.get().testsPage.open("one"));
        java.util.function.Supplier<dev.nquangit.corestra.ui.component.InlineMessage> note = () -> find(ref.get().testsPage, dev.nquangit.corestra.ui.component.InlineMessage.class, each -> each.isVisible() && each.message().contains("nobody said which one counts"));
        until(() -> note.get() != null && note.get().message().contains("2 Track"));
        assertTrue(find(ref.get(), javax.swing.AbstractButton.class, button -> "▶ Test".equals(button.getText())).isEnabled());

        SwingUtilities.invokeAndWait(() -> {
            project.functions.put("fn", new ProjectFunction("fn", "Act", "f", Map.of(), Map.of(), "Pay"));
            ref.get().testsPage.open("one");
        });
        until(() -> note.get() == null);
        SwingUtilities.invokeAndWait(ref.get()::close);
    }

    /** Lines pasted into a value of a test are a list, and the field says how many; a stored value with line breaks stays as it is until it is edited. */
    @Test
    void linesPastedIntoAValueAreAList() throws Exception {
        Scenario each = calling("one", "One").withInputs(List.of(new Scenario.Input("amounts", "1", ""), new Scenario.Input("memo", "", "")))
                .withRun(List.of(Scenario.Block.vary("n", "{{ amounts }}", List.of(Scenario.Block.call("act", Scenario.Who.OTHER, Map.of())))));
        new ScenarioFolder(folder).save(null, each, false);
        MemoryProject project = new MemoryProject();
        project.functions.put("fn", new ProjectFunction("fn", "Act", "f", Map.of(), Map.of()));
        project.put("one", readyToRun().withInputs(Map.of("memo", "a\nb")));
        ScenariosPanel panel = panel(project, (sent, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "no answer"));
        until(() -> panel.testsPage.rows().size() == 1);
        SwingUtilities.invokeAndWait(() -> panel.testsPage.open("one"));
        java.util.function.Function<String, ValuesField> field = name -> (ValuesField) find(panel.testsPage, javax.swing.JLabel.class, label -> name.equals(label.getText()) && label.getLabelFor() instanceof ValuesField).getLabelFor();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("a\nb", field.apply("memo").getText());
            assertNotNull(find(panel.testsPage, javax.swing.JLabel.class, label -> label.isVisible() && "sent as one text".equals(label.getText())));
            field.apply("amounts").selectAll();
            field.apply("amounts").replaceSelection("500\n1,000\n5000\n");
            assertEquals("500, \"1,000\", 5000", field.apply("amounts").getText());
            assertNotNull(find(panel.testsPage, javax.swing.JLabel.class, label -> label.isVisible() && "3 values".equals(label.getText())));
            field.apply("amounts").postActionEvent();
        });
        until(() -> "500, \"1,000\", 5000".equals(project.setup("one").inputs().get("amounts")));
        assertEquals("a\nb", project.setup("one").inputs().get("memo"), "nobody typed in it");
        until(() -> panel.testsPage.rows().getFirst().detail().contains("3 cases"));
        SwingUtilities.invokeAndWait(panel::close);
    }

    private static void undo(ScenariosPanel panel) {
        javax.swing.JList<?> list = find(panel.testsPage.side, javax.swing.JList.class, any -> true);
        list.getActionMap().get(list.getInputMap().get(javax.swing.KeyStroke.getKeyStroke("ctrl Z"))).actionPerformed(null);
    }

    private ScenariosPanel threeTests(MemoryProject project) throws Exception {
        for (String id : List.of("one", "two", "three")) { new ScenarioFolder(folder).save(null, calling(id, "The " + id), false); project.put(id, readyToRun()); }
        project.functions.put("fn", new ProjectFunction("fn", "Act", "f", Map.of(), Map.of()));
        ScenariosPanel panel = panel(project, (sent, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "no answer"));
        until(() -> panel.testsPage.rows().size() == 3 && panel.testsPage.rows().stream().noneMatch(TestList.Row::needs));
        return panel;
    }

    /** Deleting and its Undo are about one test; what the user does with another one meanwhile is left alone. */
    @Test
    void deletingAndUndoLeaveTheTestTheUserWentOnWithAlone() throws Exception {
        MemoryProject project = new MemoryProject();
        ScenariosPanel panel = threeTests(project);
        SwingUtilities.invokeAndWait(() -> panel.testsPage.open("one"));
        SwingUtilities.invokeAndWait(() -> { panel.testsPage.delete(TestList.find(panel.testsPage.rows(), "one")); panel.testsPage.open("two"); }); // before the delete is stored
        until(() -> panel.testsPage.rows().size() == 2);
        assertEquals("two", panel.testsPage.testForTest().id());

        SwingUtilities.invokeAndWait(() -> { find(panel.testsPage, JTextField.class, field -> "500".equals(field.getText())).setText("77"); undo(panel); });
        until(() -> panel.testsPage.rows().size() == 3 && "one".equals(panel.testsPage.testForTest().id()));
        assertEquals(77, project.setup("two").maxRequests(), "typed in the other test just before");
        SwingUtilities.invokeAndWait(panel::close);
    }

    @Test
    void undoOfPreparingKeepsWhatWasWorkedOnSince() throws Exception {
        MemoryProject project = new MemoryProject();
        ScenariosPanel panel = panel(project, (sent, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "no answer"));
        List<Scenario> two = panel.scenarios().stream().filter(each -> List.of("basic.same-time", "basic.break-the-flow").contains(each.id())).toList();
        SwingUtilities.invokeAndWait(() -> panel.testsPage.prepare(pay(), two));
        until(() -> panel.testsPage.rows().size() == 2 && panel.testsPage.testForTest() != null);
        String changed = panel.testsPage.testForTest().id();
        SwingUtilities.invokeAndWait(() -> { find(panel.testsPage, JTextField.class, field -> "500".equals(field.getText())).setText("77"); undo(panel); });
        until(() -> panel.testsPage.rows().size() == 1);
        assertEquals(java.util.Set.of(changed), project.tests.keySet());
        assertEquals(77, project.setup(changed).maxRequests());
        assertEquals(1, project.functions.size(), "it still uses the function");
        SwingUtilities.invokeAndWait(panel::close);
    }

    @Test
    void testsTakeOverTheNewestScenarioBeforeItsFileGoes() throws Exception {
        MemoryProject project = new MemoryProject();
        ScenariosPanel panel = threeTests(project);
        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(List.of(TestList.find(panel.testsPage.rows(), "one"))));
        until(() -> project.runs.containsKey("one") && !panel.testsPage.running());
        Scenario edited = panel.scenario("one").withRun(List.of());
        java.util.concurrent.atomic.AtomicBoolean gone = new java.util.concurrent.atomic.AtomicBoolean();
        SwingUtilities.invokeAndWait(() -> panel.keepCopy(edited, () -> gone.set(true)));
        until(gone::get);
        assertEquals(edited, project.tests.get("one").scenario());
        until(() -> project.runs.get("one").summary().doubtful());
        assertTrue(project.runs.get("one").summary().warnings().getLast().startsWith("The scenario was changed after this run"));
        project.full = "full";
        gone.set(false);
        SwingUtilities.invokeAndWait(() -> panel.keepCopy(edited.withRules(List.of()), () -> gone.set(true)));
        SwingUtilities.invokeAndWait(() -> { });
        Thread.sleep(200);
        assertFalse(gone.get(), "a file whose tests could not take it over stays");
        project.full = null;
        SwingUtilities.invokeAndWait(panel::close);
    }

    /** "Run with many values…": what it made is stored although another test runs, and a check changed later is about other results. */
    @Test
    void aTestMadeFromARequestIsStoredDuringARunAndKnowsWhatItWasJudgedBy() throws Exception {
        MemoryProject project = new MemoryProject();
        new ScenarioFolder(folder).save(null, calling("one", "One"), false);
        project.put("one", readyToRun());
        project.save(List.of(new ProjectFunction("fn", "Act", "f", Map.of(), Map.of())), List.of());
        java.util.concurrent.CountDownLatch hang = new java.util.concurrent.CountDownLatch(1);
        ScenariosPanel panel = panel(project, (sent, profile, variables) -> {
            try { hang.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            return new FlowCaller.Called(List.of(), Map.of(), "no answer");
        });
        until(() -> panel.testsPage.rows().size() == 1);
        SwingUtilities.invokeAndWait(() -> { panel.testsPage.manyValues(made -> () -> { throw new AssertionError("the flow stays"); }); panel.testsPage.startBatch(panel.testsPage.rows()); });
        assertTrue(panel.testsPage.running());
        Scenario own = calling("own", "Own");
        ScenarioTest test = new ScenarioTest("made", "own", own, readyToRun());
        SwingUtilities.invokeAndWait(() -> panel.testsPage.made(new ManyValuesDialog.Made(pay(), null, new ProjectFunction("fn", "Act", "f", Map.of(), Map.of()), test, true), panel.testsPage));
        until(() -> project.tests.containsKey("made") && panel.testsPage.rows().size() == 2);
        hang.countDown();
        until(() -> !panel.testsPage.running());

        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(List.of(TestList.find(panel.testsPage.rows(), "made"))));
        until(() -> project.runs.containsKey("made") && !panel.testsPage.running());
        until(() -> !TestList.find(panel.testsPage.rows(), "made").detail().contains("changed since"));
        SwingUtilities.invokeAndWait(() -> panel.testsPage.made(new ManyValuesDialog.Made(null, null, null, project.tests.get("made").withScenario(own.withRules(List.of())), false), panel.testsPage));
        until(() -> TestList.find(panel.testsPage.rows(), "made").detail().endsWith("settings changed since"));
        SwingUtilities.invokeAndWait(panel::close);
    }

    /** The results of one flow are not those of the flow chosen since. */
    @Test
    void resultsOfOtherSettingsAreSaid() throws Exception {
        MemoryProject project = new MemoryProject();
        ScenariosPanel panel = threeTests(project);
        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(List.of(TestList.find(panel.testsPage.rows(), "one"))));
        until(() -> project.runs.containsKey("one") && !panel.testsPage.running());
        until(() -> !TestList.find(panel.testsPage.rows(), "one").detail().contains("changed since"));
        project.put("one", project.setup("one").withBefore("fn"));
        SwingUtilities.invokeAndWait(panel::projectChanged);
        until(() -> TestList.find(panel.testsPage.rows(), "one").detail().endsWith("settings changed since"));
        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(List.of(TestList.find(panel.testsPage.rows(), "one"))));
        until(() -> !panel.testsPage.running() && !TestList.find(panel.testsPage.rows(), "one").detail().contains("changed since"));
        SwingUtilities.invokeAndWait(panel::close);
    }

    @Test
    void aTestBeingDeletedDoesNotStart() throws Exception {
        MemoryProject project = new MemoryProject();
        ScenariosPanel panel = threeTests(project);
        SwingUtilities.invokeAndWait(() -> panel.testsPage.open("one"));
        SwingUtilities.invokeAndWait(() -> { TestList.Row one = TestList.find(panel.testsPage.rows(), "one"); panel.testsPage.delete(one); panel.testsPage.delete(one); panel.testsPage.startBatch(List.of(one)); });
        until(() -> panel.testsPage.rows().size() == 2);
        SwingUtilities.invokeAndWait(() -> { });
        assertFalse(panel.testsPage.running());
        assertFalse(project.tests.containsKey("one"));
        assertTrue(project.runs.isEmpty());
        SwingUtilities.invokeAndWait(panel::close);
    }

    @Test
    void aFlowNamesItsTestsAndADeletedFunctionIsSaid() throws Exception {
        MemoryProject project = new MemoryProject();
        ScenariosPanel panel = threeTests(project);
        assertEquals(List.of(), panel.testsOfFlow("other"));
        assertTrue(panel.testsOfFlow("f").getFirst().endsWith(", with every request in Repeater or Intruder that calls it"), panel.testsOfFlow("f").toString());
        assertTrue(panel.testsOfFlow("f").getLast().startsWith("3 scenario tests: The "), panel.testsOfFlow("f").toString());
        project.functions.clear();
        SwingUtilities.invokeAndWait(panel::projectChanged);
        until(() -> panel.testsPage.rows().stream().allMatch(TestList.Row::needs));
        assertEquals("Choose another flow for act: its function was deleted", panel.testsPage.rows().getFirst().detail());
        SwingUtilities.invokeAndWait(() -> assertNotNull(find(panel.testsPage, javax.swing.AbstractButton.class, each -> each.getText() != null && each.getText().startsWith("Deleted function"))));
        SwingUtilities.invokeAndWait(panel::close);
    }

    @Test
    void anUncheckedRuleIsNeverAPlainOk() {
        java.util.function.Function<ScenarioRunner.Summary, String> says = summary -> TestsPage.outcome(new ScenarioRun(1, summary, List.of(), Map.of())).text();
        List<String> left = List.of("Not checked: the rules that read balance, because no flow was chosen for it");
        assertEquals("OK", says.apply(new ScenarioRunner.Summary(ScenarioRunner.End.DONE, 1, 1, "")));
        assertEquals("Partly checked", says.apply(new ScenarioRunner.Summary(ScenarioRunner.End.DONE, 1, 1, "", left)));
        assertEquals("Stopped", says.apply(new ScenarioRunner.Summary(ScenarioRunner.End.STOPPED, 1, 1, "", left)));
        assertEquals("In doubt", says.apply(new ScenarioRunner.Summary(ScenarioRunner.End.DONE, 1, 1, "", List.of(left.getFirst(), "x"))));
    }

    @Test
    void settingsFoldBesideTheResultsAndSayWhatTheyHide() throws Exception {
        MemoryProject project = new MemoryProject();
        ScenariosPanel panel = threeTests(project);
        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(List.of(TestList.find(panel.testsPage.rows(), "one"))));
        until(() -> project.runs.containsKey("one") && !panel.testsPage.running());
        java.util.function.Function<String, javax.swing.AbstractButton> button = text -> find(panel.testsPage, javax.swing.AbstractButton.class, each -> each.getText() != null && each.getText().startsWith(text));
        JTextField limit = find(panel.testsPage, JTextField.class, field -> "500".equals(field.getText()));
        until(() -> button.apply("▸ Other person") != null);
        SwingUtilities.invokeAndWait(() -> {
            assertEquals("▸ Other person Bob · 1 function · stops after 500 requests · Change", button.apply("▸ Other person").getText());
            assertEquals("act = Pay", button.apply("▸ Other person").getToolTipText());
            find(panel.testsPage, dev.nquangit.corestra.ui.component.SegmentedControl.class, each -> each.values().size() == 3).setSelected(TestsPage.View.PLAN);
            assertNotNull(button.apply("▸ Other person"), "on every page, once there is a result");
            button.apply("▸ Other person").doClick();
            assertNotNull(button.apply("▾ Settings"));
            assertFalse(limit.getParent().getParent().getParent().isVisible());
            button.apply("▸ More").doClick();
            assertTrue(limit.getParent().getParent().getParent().isVisible());
            panel.testsPage.open("two");
            panel.testsPage.open("one");
            assertNotNull(button.apply("▾ Settings"), "opened by the user before");
            button.apply("▾ Settings").doClick();
            assertNotNull(button.apply("▸ Other person"));
        });
        project.functions.clear();
        project.put("one", project.setup("one").withFunctions(Map.of()));
        SwingUtilities.invokeAndWait(panel::projectChanged);
        until(() -> button.apply("▾ Settings") != null); // something is missing now
        SwingUtilities.invokeAndWait(panel::close);
    }

    /** Tests by id; a test made with {@link #put} has the id of its scenario. */
    static final class MemoryProject implements ScenarioProject {
        final Map<String, ScenarioTest> tests = new java.util.concurrent.ConcurrentHashMap<>();
        final Map<String, ProjectFunction> functions = new java.util.concurrent.ConcurrentHashMap<>();
        final Map<String, ScenarioRun> runs = new java.util.concurrent.ConcurrentHashMap<>();
        volatile String full;
        volatile long lastRunMillis;
        volatile java.util.concurrent.CountDownLatch saveRunGate;
        void put(String id, ScenarioSetup setup) { tests.put(id, tests.getOrDefault(id, new ScenarioTest(id, id, null, setup)).withSetup(setup)); }
        ScenarioSetup setup(String id) { return tests.get(id).setup(); }
        @Override public List<ProjectFunction> functions() { return List.copyOf(functions.values()); }
        @Override public Optional<ProjectFunction> function(String id) { return Optional.ofNullable(functions.get(id)); }
        @Override public void saveFunction(ProjectFunction function) { save(List.of(function), List.of()); }
        @Override public void deleteFunction(String id) { functions.remove(id); }
        @Override public List<ScenarioTest> tests() { return List.copyOf(tests.values()); }
        @Override public Optional<ScenarioTest> test(String id) { return Optional.ofNullable(tests.get(id)); }
        @Override public void save(java.util.Collection<ProjectFunction> functions, java.util.Collection<ScenarioTest> tests) {
            if (full != null) throw new IllegalStateException(full);
            functions.forEach(each -> this.functions.put(each.id(), each));
            tests.forEach(each -> this.tests.put(each.id(), each));
        }
        @Override public void deleteTest(String id) { tests.remove(id); runs.remove(id); }
        @Override public Optional<ScenarioRun> lastRun(String id) {
            try { Thread.sleep(lastRunMillis); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            return Optional.ofNullable(runs.get(id));
        }
        @Override public void saveRun(String id, ScenarioRun run) {
            if (saveRunGate != null) try { saveRunGate.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            if (run == null) runs.remove(id); else runs.put(id, run);
        }
    }
}
