package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.scenario.FlowCaller;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFlows;
import dev.nquangit.corestra.scenario.ScenarioFolder;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioRun;
import dev.nquangit.corestra.scenario.ScenarioRunner;
import dev.nquangit.corestra.scenario.ScenarioSetup;
import dev.nquangit.corestra.scenario.ScenarioTest;
import dev.nquangit.corestra.ui.component.InlineMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static dev.nquangit.corestra.ui.scenario.ScenariosPanelTest.calling;
import static dev.nquangit.corestra.ui.scenario.ScenariosPanelTest.find;
import static dev.nquangit.corestra.ui.scenario.ScenariosPanelTest.until;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Nothing typed, saved or imported is lost, and what is not saved says so until it is. */
class ScenariosPanelSavingTest {
    @TempDir Path temp;
    private final ScenariosPanelTest.MemoryProject project = new ScenariosPanelTest.MemoryProject();
    private FlowDefinition flow = new FlowDefinition("f", "Act", "", true, List.of(new FlowStep("s1", "Act", true, "",
            new StoredRequestTemplate("GET", "https", "example.test", 443, "/", List.of(), ""), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW)), null, null, null);
    private final ProjectFunction act = new ProjectFunction("fn", "Act", "f", Map.of(), Map.of());
    private volatile FlowCaller caller = (sent, profile, variables) -> new FlowCaller.Called(List.of(), Map.of(), "no answer");
    private Path folder;
    private ScenariosPanel panel;

    @AfterEach void close() throws Exception { answer = null; if (panel != null) SwingUtilities.invokeAndWait(panel::close); }

    /** Presses this button of every dialog that opens; {@link #asked} keeps what the dialogs said. */
    private volatile String answer;
    private final List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
    private void answer(String button) {
        answer = button;
        Thread.ofVirtual().start(() -> {
            while (button.equals(answer)) try {
                Thread.sleep(30);
                SwingUtilities.invokeAndWait(() -> {
                    for (java.awt.Window window : java.awt.Window.getWindows()) if (window instanceof javax.swing.JDialog dialog && dialog.isShowing()) {
                        AbstractButton hit = find(dialog, AbstractButton.class, each -> button.equals(each.getText()));
                        if (hit == null) continue;
                        StringBuilder said = new StringBuilder();
                        find(dialog, javax.swing.text.JTextComponent.class, text -> { said.append(text.getText()).append('\n'); return false; });
                        asked.add(said.toString());
                        hit.doClick();
                    }
                });
            } catch (Exception stopped) { return; }
        });
    }
    private static void needsADisplay() { org.junit.jupiter.api.Assumptions.assumeFalse(java.awt.GraphicsEnvironment.isHeadless()); }

    /** The user's files as path = name / number of steps. */
    private List<String> files() {
        return new ScenarioFolder(folder).list().stream().filter(each -> !each.bundled())
                .map(each -> folder.relativize(each.path()).toString().replace('\\', '/') + "=" + each.scenario().name() + "/" + each.scenario().run().size()).toList();
    }
    private void add(String times) throws Exception { SwingUtilities.invokeAndWait(() -> panel.libraryPage.addBlock(Scenario.Block.repeat(times, List.of()), List.of(0))); }
    private void saved() throws Exception {
        CountDownLatch done = new CountDownLatch(2);
        SwingUtilities.invokeAndWait(() -> { panel.libraryPage.flushThen(done::countDown); panel.testsPage.flushThen(done::countDown); });
        assertTrue(done.await(5, TimeUnit.SECONDS));
        settle();
    }
    /** Keeps the background thread busy until the latch is released. On the EDT. */
    private CountDownLatch hold() {
        CountDownLatch goOn = new CountDownLatch(1);
        panel.behindForTest(() -> { try { goOn.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); } });
        return goOn;
    }
    private String selected() { return find(panel.libraryPage.side, javax.swing.JList.class, any -> true).getSelectedValue() instanceof ScenarioFolder.Entry entry ? entry.scenario().name() : null; }

    @Test
    void anEditAfterAMoveIsSavedInTheNewPlaceWithoutAQuestion() throws Exception {
        file(calling("a", "A"));
        open("a");
        answer("Keep my version");
        add("2");
        saved();
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.moveToGroup("Shop"));
        settle();
        add("3");
        saved();
        assertEquals(List.of("Shop/a.yaml=A/3"), files());
        CountDownLatch goOn = edt(() -> { CountDownLatch held = hold(); panel.libraryPage.moveToGroup("Cart"); return held; });
        add("4"); // while the file is being moved
        goOn.countDown();
        saved();
        assertEquals(List.of("Cart/a.yaml=A/4"), files());
        assertEquals(List.of(), asked);
        assertEquals("A", edt(this::selected));
    }

    @Test
    void anEditWhileTheGroupIsRenamedIsSavedInTheRenamedFolder() throws Exception {
        file(calling("mine", "Mine"));
        ScenarioFolder files = new ScenarioFolder(folder);
        files.move(files.list().stream().filter(each -> !each.bundled()).findFirst().orElseThrow(), "Old");
        open("mine");
        answer("Keep my version");
        CountDownLatch goOn = edt(() -> { // as Rename group does once the name is typed
            panel.behindForTest(() -> { try { new ScenarioFolder(folder).renameGroup("Old", "New"); } catch (java.io.IOException failed) { throw new java.io.UncheckedIOException(failed); } });
            CountDownLatch held = hold();
            panel.libraryPage.reloadFromDisk("mine");
            return held;
        });
        add("2");
        goOn.countDown();
        saved();
        assertEquals(List.of("New/mine.yaml=Mine/2"), files());
        assertEquals(List.of(), asked);
        assertEquals("Mine", edt(this::selected), "the row of the open scenario stays the selected one");
    }

    @Test
    void aFileProblemIsToldInWords() {
        assertEquals("access to mine.yaml was denied. It may be read-only, or open in another program",
                ScenariosPanel.message(new java.nio.file.AccessDeniedException(".corestra.tmp", "mine.yaml", null)));
        assertEquals("mine.yaml is not there any more", ScenariosPanel.message(new java.nio.file.NoSuchFileException("mine.yaml")));
        assertEquals("a.tmp -> mine.yaml: in use", ScenariosPanel.message(new java.nio.file.FileSystemException("a.tmp", "mine.yaml", "in use")));
        assertEquals("NullPointerException", ScenariosPanel.message(new NullPointerException()));
    }

    @Test
    void anEqualCopyIsNeverTakenForTheOpenFile() throws Exception {
        needsADisplay();
        file(calling("mine", "Mine"));
        java.nio.file.Path mine = folder.resolve("mine.yaml");
        Files.copy(mine, folder.resolve("copy.yaml"));
        open("mine");
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.openEntryForTest(panel.libraryPage.entriesForTest().stream().filter(each -> mine.equals(each.path())).findFirst().orElseThrow()));
        Files.delete(mine);
        answer("Keep my version");
        add("2");
        saved();
        assertEquals(1, asked.size(), "the file is gone, so the user is asked");
        assertEquals(List.of("copy.yaml=Mine/1", "mine.yaml=Mine/2"), files().stream().sorted().toList());
    }

    @Test
    void renamingAGroupHereKeepsTheOpenFileAndWhatIsEditedMeanwhile() throws Exception {
        needsADisplay();
        file(calling("mine", "Mine"));
        ScenarioFolder own = new ScenarioFolder(folder);
        ScenarioFolder.Entry moved = own.move(own.list().stream().filter(each -> !each.bundled()).findFirst().orElseThrow(), "Old");
        Files.copy(moved.path(), folder.resolve("copy.yaml"));
        open("mine");
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.openEntryForTest(panel.libraryPage.entriesForTest().stream().filter(each -> moved.path().equals(each.path())).findFirst().orElseThrow()));
        CountDownLatch goOn = edt(this::hold);
        SwingUtilities.invokeLater(() -> panel.libraryPage.renameGroupForTest("New"));
        settleEvents();
        add("2");
        goOn.countDown();
        saved();
        saved();
        assertEquals(2, edt(() -> panel.libraryPage.scenarioForTest().run().size()), "still on screen");
        assertEquals(List.of("New/mine.yaml=Mine/2", "copy.yaml=Mine/1"), files().stream().sorted().toList());
    }
    private static void settleEvents() throws Exception { SwingUtilities.invokeAndWait(() -> { }); }

    /** Files of the folder as listed, without the templates. On the EDT. */
    private List<String> rows() {
        return panel.libraryPage.entriesForTest().stream().filter(each -> !each.bundled())
                .map(each -> folder.relativize(each.path()).toString().replace('\\', '/')).sorted().toList();
    }

    @Test
    void aScenarioClickedWhileARenamedGroupIsReadAgainKeepsItsFile() throws Exception {
        needsADisplay();
        file(calling("a", "A"));
        file(calling("b", "B"));
        ScenarioFolder own = new ScenarioFolder(folder);
        for (ScenarioFolder.Entry each : own.list()) if (!each.bundled()) own.move(each, "Old");
        open("a");
        ScenarioFolder.Entry b = edt(() -> panel.libraryPage.entriesForTest().stream().filter(each -> each.scenario() != null && each.scenario().id().equals("b")).findFirst().orElseThrow());
        CountDownLatch goOn = edt(() -> { panel.libraryPage.renameGroupForTest("New"); return hold(); }); // held before the list is read again
        until(() -> Files.exists(folder.resolve("New/b.yaml")));
        settleEvents();
        until(() -> find(panel, JLabel.class, each -> "Loading scenarios…".equals(each.getText())) != null);
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.switchTo(b));
        goOn.countDown();
        until(() -> rows().equals(List.of("New/a.yaml", "New/b.yaml")) && "B".equals(selected()));
        add("2");
        saved();
        assertEquals(List.of("New/a.yaml=A/1", "New/b.yaml=B/2"), files().stream().sorted().toList());
        assertEquals(List.of(), asked);
        assertEquals(List.of("New/a.yaml", "New/b.yaml"), edt(this::rows));
    }

    @Test
    void aFileRenamedOutsideAndThenMovedHasOneRow() throws Exception {
        needsADisplay();
        file(calling("mine", "Mine"));
        open("mine");
        Files.move(folder.resolve("mine.yaml"), folder.resolve("other.yaml"));
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.moveToGroup("Shop"));
        until(() -> rows().equals(List.of("Shop/other.yaml")));
        assertEquals(List.of("Shop/other.yaml=Mine/1"), files());
    }

    @Test
    void aFileRenamedOutsideHasOneRowAfterTheNextEdit() throws Exception {
        file(calling("mine", "Mine"));
        open("mine");
        Files.move(folder.resolve("mine.yaml"), folder.resolve("other.yaml"));
        add("2");
        saved();
        assertEquals(List.of("other.yaml=Mine/2"), files());
        assertEquals(1, edt(() -> panel.libraryPage.entriesForTest().stream().filter(each -> !each.bundled()).count()));
    }

    @Test
    void anEditOfAFunctionStartsFromTheVersionBeingStored() throws Exception {
        file(calling("mine", "Mine"));
        open("mine");
        ProjectFunction before = project.functions.get("fn"), renamed = new ProjectFunction("fn", "Renamed", "f", Map.of(), Map.of());
        CountDownLatch goOn = edt(this::hold);
        SwingUtilities.invokeAndWait(() -> panel.testsPage.functionsView.save(renamed));
        assertEquals("Renamed", edt(() -> panel.testsPage.functionsView.latest(before).name()));
        goOn.countDown();
        until(() -> "Renamed".equals(project.functions.get("fn").name()));
    }

    @Test
    void twoFilesWithOneIdStayTwo() throws Exception {
        needsADisplay();
        file(calling("x", "First"));
        Files.writeString(folder.resolve("second.yaml"), ScenarioFolder.write(calling("x", "Second")));
        open("x");
        List<ScenarioFolder.Entry> own = edt(() -> panel.libraryPage.entriesForTest().stream().filter(each -> !each.bundled()).toList());
        for (ScenarioFolder.Entry each : own) {
            SwingUtilities.invokeAndWait(() -> panel.libraryPage.switchTo(each));
            settle();
            assertEquals(each.scenario().name(), edt(() -> panel.libraryPage.scenarioForTest().name()));
            add("2");
            saved();
        }
        assertEquals(List.of("first.yaml=First/2", "second.yaml=Second/2"), files());
        assertEquals(List.of("First", "Second"), edt(() -> panel.libraryPage.entriesForTest().stream().filter(each -> !each.bundled()).map(each -> each.scenario().name()).sorted().toList()));
        assertEquals("Second", edt(this::selected));
        assertEquals(1, edt(() -> panel.libraryPage.entriesForTest().stream().filter(each -> each.problem().startsWith("Duplicate")).count()), "a save does not take the warning away");
        answer("Delete scenario");
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.deleteFile(own.getLast()));
        settle();
        settle();
        assertEquals(List.of("first.yaml=First/2"), files());
    }

    @Test
    void textTypedWhileTheFolderLoadsStays() throws Exception {
        file(calling("mine", "Mine"));
        open("mine");
        CountDownLatch goOn = edt(() -> { CountDownLatch held = hold(); panel.libraryPage.reloadFromDisk("mine"); return held; });
        SwingUtilities.invokeAndWait(() -> shows("500").setText("4321"));
        goOn.countDown();
        settle();
        assertNotNull(edt(() -> shows("4321")));
        saved();
        assertEquals(4321, project.setup("mine").maxRequests());
    }

    @Test
    void stayHereSelectsTheOpenScenarioAgainSoTheOtherOneCanBeClickedLater() throws Exception {
        needsADisplay();
        file(calling("a", "A"));
        file(calling("b", "B"));
        open("a");
        project.full = "the project file is full";
        answer("Stay here");
        javax.swing.JList<?> list = edt(this::testList);
        SwingUtilities.invokeAndWait(() -> { shows("500").setText("60"); list.setSelectedValue(test("b"), false); });
        until(() -> !asked.isEmpty());
        settle();
        assertEquals("a", edt(this::openTest));
        assertEquals("a", edt(() -> ((TestList.Row) list.getSelectedValue()).test().id()));
        project.full = null;
        SwingUtilities.invokeAndWait(() -> list.setSelectedValue(test("b"), false));
        until(() -> openTest().equals("b"));
        assertEquals(60, project.setup("a").maxRequests());
    }

    @Test
    void theRowsOfAFolderThatWasLeftOpenNothing() throws Exception {
        file(calling("a", "A"));
        file(calling("b", "B"));
        open("a");
        ScenarioFolder.Entry b = edt(() -> listed("b"));
        Path other = temp.resolve("other");
        new ScenarioFolder(other).save(null, calling("z", "Z"), false);
        CountDownLatch goOn = edt(() -> { CountDownLatch held = hold(); panel.libraryPage.useFolder(other); return held; });
        assertEquals(List.of(), edt(() -> panel.libraryPage.entriesForTest()), "gone at once");
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.switchTo(b)); // a click that was on its way
        goOn.countDown();
        until(() -> panel.libraryPage.scenarioForTest().id().equals("z"));
        settle();
        assertEquals("Z", edt(() -> panel.libraryPage.scenarioForTest().name()));
    }

    @Test
    void aSetupThatCanNeverBeStoredHasAWayOut() throws Exception {
        needsADisplay();
        file(calling("a", "A"));
        file(calling("b", "B"));
        open("a");
        project.full = "the project file is full";
        SwingUtilities.invokeAndWait(() -> { shows("500").setText("60"); shows("60").postActionEvent(); });
        until(() -> notSaved() != null);
        String said = assertThrows(IllegalStateException.class, this::idle).getMessage();
        assertTrue(said.contains("the project file is full") && said.contains("open another test") && said.contains("Continue without saving"), said);
        SwingUtilities.invokeAndWait(() -> { shows("60").setText("500"); shows("500").postActionEvent(); });
        until(() -> notSaved() == null); // put back to what is stored: nothing is left to save
        idle();

        SwingUtilities.invokeAndWait(() -> { shows("500").setText("60"); shows("60").postActionEvent(); });
        until(() -> notSaved() != null);
        answer("Continue without saving");
        SwingUtilities.invokeAndWait(() -> testList().setSelectedValue(test("b"), false));
        until(() -> openTest().equals("b"));
        settle();
        idle();
    }

    @Test
    void onlyWhatWasTypedIsWrittenOverAnImport() throws Exception {
        file(calling("mine", "Mine").withInputs(List.of(new Scenario.Input("card", "1", ""))));
        project.put("mine", setup().withInputs(Map.of("card", "1"))); // the default spelled out: taking the field over would drop it
        open("mine");
        ScenarioSetup imported = setup().withInputs(Map.of("card", "1")).withLimits(777, 5);
        project.put("mine", imported);
        SwingUtilities.invokeAndWait(panel::projectChanged);
        saved();
        assertEquals(imported, project.setup("mine"));
        assertNotNull(edt(() -> shows("777")));

        SwingUtilities.invokeAndWait(() -> shows("777").setText("60"));
        assertTrue(assertThrows(IllegalStateException.class, this::idle).getMessage().contains("still saving"), "typed text is saved before an import may start");
        saved();
        idle();
        project.put("mine", imported.withLimits(888, 9));
        SwingUtilities.invokeAndWait(() -> { shows("1").setText("4242"); panel.projectChanged(); });
        saved();
        assertEquals(imported.withLimits(888, 9).withInputs(Map.of("card", "4242")), project.setup("mine"));
    }

    @Test
    void aRetryThatFailsAgainSaysSoAgain() throws Exception {
        file(calling("mine", "Mine"));
        open("mine");
        project.full = "full for the retry test";
        var log = new dev.nquangit.corestra.diagnostics.CorestraLog();
        dev.nquangit.corestra.diagnostics.CorestraLog.install(log); // each time the user is told is an entry
        try {
        SwingUtilities.invokeAndWait(() -> { shows("500").setText("60"); shows("60").postActionEvent(); });
        until(() -> notSaved() != null);
        assertEquals(1, told(log));
        SwingUtilities.invokeAndWait(() -> { shows("60").setText("61"); shows("61").postActionEvent(); });
        settle();
        assertEquals(1, told(log), "an autosave that fails the same way is not told again");
        SwingUtilities.invokeAndWait(() -> find(panel, AbstractButton.class, button -> "Retry".equals(button.getText())).doClick());
        settle();
        assertEquals(2, told(log));
        assertNotNull(edt(this::notSaved));
        } finally { dev.nquangit.corestra.diagnostics.CorestraLog.install(null); }
    }
    private static int told(dev.nquangit.corestra.diagnostics.CorestraLog log) {
        return log.snapshot().stream().filter(each -> each.message().contains("full for the retry test")).mapToInt(dev.nquangit.corestra.diagnostics.CorestraLog.Entry::count).sum();
    }

    @Test
    void aBatchSavesWhatWasTypedBeforeItOpensAnotherTest() throws Exception {
        file(calling("a", "A"));
        file(calling("b", "B"));
        open("a");
        SwingUtilities.invokeAndWait(() -> { panel.libraryPage.addBlock(Scenario.Block.repeat("5", List.of()), List.of(0)); shows("500").setText("60"); panel.testsPage.startBatch(List.of(test("b"))); });
        until(() -> openTest().equals("b") && !panel.testsPage.running());
        saved();
        assertEquals(60, project.setup("a").maxRequests());
        assertTrue(files().contains("a.yaml=A/2"), files().toString());
    }

    @Test
    void aFunctionThatCannotBeStoredComesBackFilledInWithTheReason() throws Exception {
        needsADisplay();
        file(calling("mine", "Mine"));
        open("mine");
        project.full = "the project file is full";
        ProjectFunction typed = new ProjectFunction("new", "Refund an order", "f", Map.of(), Map.of());
        SwingUtilities.invokeAndWait(() -> panel.testsPage.functionsView.save(typed));
        until(() -> dialogShows("the project file is full"));
        assertTrue(edt(() -> dialogShows("Refund an order")));
        assertTrue(project.functions().stream().noneMatch(each -> each.id().equals("new")));
        project.full = null;
        until(() -> !dialogShows("Reading flow…"));
        answer("Save function");
        until(() -> project.functions.containsKey("new"));
        answer = null;

        project.full = "the project file is full";
        asked.clear();
        answer("Cancel");
        SwingUtilities.invokeAndWait(() -> panel.testsPage.storeAndBind(calling("any", "Any").functions().getFirst(), typed));
        until(() -> !asked.isEmpty());
        assertTrue(asked.getFirst().contains("the project file is full"), asked.getFirst());
        project.full = null;
        SwingUtilities.invokeAndWait(() -> panel.testsPage.storeAndBind(calling("any", "Any").functions().getFirst(), typed));
        until(() -> "new".equals(project.setup("mine").functions().get("act").functionId()));
    }
    /** A request in Repeater gives a function exactly its parameters, so completing a test must not add one. */
    @Test
    void aStoredFunctionGetsNoParameterFromATest() throws Exception {
        needsADisplay();
        flow = new FlowDefinition("f", "Act", "", true, List.of(new FlowStep("s1", "Act", true, "", new StoredRequestTemplate("GET", "https", "example.test", 443, "/pay?amount=1&to=2", List.of(), ""),
                List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW)), null, null, null);
        file(calling("mine", "Mine"));
        open("mine");
        answer("Save function");
        SwingUtilities.invokeAndWait(() -> panel.testsPage.placeValues(new Scenario.Fn("act", List.of("amount"), List.of(), ""), act));
        until(() -> !"fn".equals(project.setup("mine").functions().get("act").functionId()));
        assertEquals(act, project.functions.get("fn"));
        ProjectFunction made = project.functions.get(project.setup("mine").functions().get("act").functionId());
        assertEquals("Act 2", made.name());
        assertEquals(java.util.Set.of("amount"), made.params().keySet());
        assertTrue(asked.stream().anyMatch(said -> said.contains("“Act” stays as it is, because requests in Repeater may call it without amount")), asked.toString());

        // As many parameters as asked for, but another one.
        asked.clear();
        SwingUtilities.invokeAndWait(() -> panel.testsPage.placeValues(new Scenario.Fn("act", List.of("to"), List.of(), ""), made));
        until(() -> project.functions.size() == 3 && !project.setup("mine").functions().get("act").functionId().equals(made.id()));
        assertEquals(made, project.functions.get(made.id()));

        // The scenario gives "sum" as "amount": nothing is missing, so the function itself is edited.
        SwingUtilities.invokeAndWait(() -> panel.testsPage.choose(new Scenario.Fn("act", List.of("sum"), List.of(), ""), made, new ScenarioSetup.Passed(made.id(), Map.of("sum", "amount"))));
        asked.clear();
        SwingUtilities.invokeAndWait(() -> panel.testsPage.placeValues(new Scenario.Fn("act", List.of("sum"), List.of(), ""), made));
        until(() -> !asked.isEmpty());
        settle();
        assertEquals(3, project.functions.size());
        assertEquals(java.util.Set.of("amount"), project.functions.get(made.id()).params().keySet());
        until(() -> new ScenarioSetup.Passed(made.id(), Map.of("sum", "amount")).equals(project.setup("mine").functions().get("act")));
    }

    private static boolean dialogShows(String text) {
        for (java.awt.Window window : java.awt.Window.getWindows()) if (window instanceof javax.swing.JDialog dialog && dialog.isShowing()
                && (find(dialog, javax.swing.text.JTextComponent.class, each -> each.getText().contains(text)) != null
                || find(dialog, JLabel.class, each -> each.getText() != null && each.getText().contains(text)) != null)) return true;
        return false;
    }

    private static ScenarioSetup setup() {
        return ScenarioSetup.empty().withFunctions(Map.of("act", new ScenarioSetup.Passed("fn", Map.of()))).withPeople("", "bob");
    }

    private void file(Scenario scenario) throws Exception {
        folder = temp.resolve("library");
        new ScenarioFolder(folder).save(null, scenario, false);
        project.put(scenario.id(), setup()); // a test with the id of its scenario
    }

    private void open(String wanted) throws Exception {
        project.functions.put("fn", act);
        ScenarioPlanner planner = new ScenarioPlanner(project::function, id -> Optional.of(flow));
        edt(() -> panel = new ScenariosPanel(project, planner, new ScenarioRunner(planner, (sent, profile, variables) -> caller.call(sent, profile, variables)),
                new ScenarioFlows(() -> List.of(flow), List::of, List::of), () -> List.of(new ScenariosPanel.Person("bob", "Bob")), () -> folder, ignored -> { }, null));
        if (wanted == null) return;
        until(() -> panel.libraryLoaded());
        settle();
        SwingUtilities.invokeAndWait(() -> { panel.libraryPage.show(wanted); panel.testsPage.open(wanted); });
        until(() -> panel.libraryPage.scenarioForTest().id().equals(wanted) && openTest().equals(wanted));
        settle();
    }
    private String openTest() { ScenarioTest open = panel.testsPage.testForTest(); return open == null ? "" : open.id(); }
    private TestList.Row test(String id) { return TestList.find(panel.testsPage.rows(), id); }
    private javax.swing.JList<?> testList() { return find(panel.testsPage.side, javax.swing.JList.class, any -> true); }

    private static <T> T edt(Callable<T> task) throws Exception { FutureTask<T> asked = new FutureTask<>(task); SwingUtilities.invokeAndWait(asked); return asked.get(); }

    /** Everything queued behind the page so far is done. */
    private void settle() throws Exception {
        for (int i = 0; i < 2; i++) { CountDownLatch done = new CountDownLatch(1); SwingUtilities.invokeAndWait(() -> panel.behindForTest(done::countDown)); assertTrue(done.await(5, TimeUnit.SECONDS)); SwingUtilities.invokeAndWait(() -> { }); }
    }

    private JTextField shows(String text) { return find(panel, JTextField.class, field -> text.equals(field.getText())); }
    private String notSaved() { InlineMessage message = find(panel, InlineMessage.class, each -> each.isVisible() && each.message().startsWith("Not saved")); return message == null ? null : message.message(); }
    private JLabel status(String start) { return find(panel, JLabel.class, label -> label.getText() != null && label.getText().contains(start)); }
    private ScenarioFolder.Entry listed(String id) {
        return panel.libraryPage.entriesForTest().stream().filter(each -> each.scenario() != null && each.scenario().id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void anImportedSetupIsReadInsteadOfOverwritten() throws Exception {
        file(calling("mine", "Mine"));
        open("mine");
        project.put("mine", setup().withLimits(777, 5)); // a project import writes past this page
        saved();
        assertEquals(777, project.setup("mine").maxRequests());
        assertNotNull(edt(() -> shows("777")), "and the page shows it");
    }

    @Test
    void textTypedInTheSetupStaysWhenAFunctionIsChosenOrThePageCloses() throws Exception {
        file(calling("mine", "Mine").withInputs(List.of(new Scenario.Input("card", "1", ""))));
        open("mine");
        SwingUtilities.invokeAndWait(() -> {
            shows("1").setText("4242");
            panel.testsPage.bind(calling("any", "Any").functions().getFirst(), act);
        });
        assertNotNull(edt(() -> shows("4242")));
        SwingUtilities.invokeAndWait(() -> { shows("4242").setText("5555"); shows("500").setText("4321"); panel.close(); });
        assertEquals(Map.of("card", "5555"), project.setup("mine").inputs());
        assertEquals(4321, project.setup("mine").maxRequests());
    }

    @Test
    void aFailedSaveStaysOnScreenWithItsReasonUntilRetryWorksAndLeavesTheRunVisible() throws Exception {
        file(calling("mine", "Mine"));
        open("mine");
        Path away = temp.resolve("away");
        Files.move(folder, away);
        Files.writeString(folder, "not a folder");
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.addBlock(Scenario.Block.repeat("2", List.of()), List.of(0)));
        until(() -> notSaved() != null);
        assertTrue(edt(this::notSaved).length() > "Not saved: ".length() + 5, edt(this::notSaved));
        assertNull(edt(() -> status("Not saved")), "the status line is for the run");
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.addBlock(Scenario.Block.repeat("3", List.of()), List.of(0)));
        assertNotNull(edt(this::notSaved), "another edit does not take the message away");

        Files.delete(folder);
        Files.move(away, folder);
        SwingUtilities.invokeAndWait(() -> find(panel, AbstractButton.class, button -> "Retry".equals(button.getText())).doClick());
        until(() -> notSaved() == null);
        assertEquals(3, new ScenarioFolder(folder).list().stream().filter(each -> !each.bundled()).findFirst().orElseThrow().scenario().run().size());
    }

    @Test
    void aSetupThatCouldNotBeStoredSaysSoAndRetryStoresIt() throws Exception {
        file(calling("mine", "Mine"));
        open("mine");
        project.full = "the project file is full";
        SwingUtilities.invokeAndWait(() -> { shows("500").setText("60"); shows("60").postActionEvent(); });
        until(() -> notSaved() != null);
        assertTrue(edt(this::notSaved).contains("the project file is full"), edt(this::notSaved));
        assertTrue(assertThrows(IllegalStateException.class, () -> idle()).getMessage().contains("not saved"));
        project.full = null;
        SwingUtilities.invokeAndWait(() -> find(panel, AbstractButton.class, button -> "Retry".equals(button.getText())).doClick());
        until(() -> notSaved() == null);
        assertEquals(60, project.setup("mine").maxRequests());
        settle();
        idle();
    }

    /** The engine refuses to replace a file with one it cannot read, or hands back an entry without a scenario: either way the page says so and goes on. */
    @Test
    void aFileThatCannotBeReadBackIsAFailedSaveAndTheNextSaveWorks() throws Exception {
        file(calling("mine", "Mine"));
        open("mine");
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.addBlock(Scenario.Block.repeat("9".repeat(300_000), List.of()), List.of(0)));
        until(() -> notSaved() != null);
        SwingUtilities.invokeAndWait(() -> { panel.libraryPage.deleteBlock(List.of(0)); panel.libraryPage.addBlock(Scenario.Block.repeat("4", List.of()), List.of(0)); });
        until(() -> notSaved() == null);
        assertEquals("4", new ScenarioFolder(folder).list().stream().filter(each -> !each.bundled()).findFirst().orElseThrow().scenario().run().getFirst().repeat());
    }

    @Test
    void aSlowLoadDoesNotReplaceWhatWasBegunMeanwhile() throws Exception {
        file(calling("mine", "Mine"));
        project.lastRunMillis = 800; // the tests are read before the folder
        open(null);
        Thread.sleep(100);
        String begun = edt(() -> {
            find(panel, AbstractButton.class, button -> "+ New scenario".equals(button.getText())).doClick();
            panel.libraryPage.addBlock(Scenario.Block.repeat("7", List.of()), List.of(0));
            return panel.libraryPage.scenarioForTest().id();
        });
        until(() -> panel.libraryPage.entriesForTest().stream().anyMatch(each -> each.scenario() != null && each.scenario().id().equals("mine")));
        settle();
        assertEquals(begun, edt(() -> panel.libraryPage.scenarioForTest().id()));
        assertEquals("7", edt(() -> panel.libraryPage.scenarioForTest().run().getFirst().repeat()));
    }

    @Test
    void goingBackToAScenarioWhileItIsStillBeingSavedShowsTheLatestVersion() throws Exception {
        file(calling("a", "A"));
        file(calling("b", "B"));
        open("a");
        ScenarioFolder.Entry a = edt(() -> listed("a")), b = edt(() -> listed("b"));
        CountDownLatch behind = edt(this::hold);
        SwingUtilities.invokeAndWait(() -> {
            panel.libraryPage.addBlock(Scenario.Block.repeat("9", List.of()), List.of(0));
            panel.libraryPage.switchTo(b);
            panel.libraryPage.switchTo(a);
        });
        behind.countDown();
        settle();
        settle();
        assertEquals("a", edt(() -> panel.libraryPage.scenarioForTest().id()), "the last click wins");
        assertEquals("9", edt(() -> panel.libraryPage.scenarioForTest().run().getFirst().repeat()));

        SwingUtilities.invokeAndWait(() -> { panel.libraryPage.addBlock(Scenario.Block.repeat("8", List.of()), List.of(0)); panel.libraryPage.switchTo(b); });
        until(() -> panel.libraryPage.scenarioForTest().id().equals("b"));
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.switchTo(a)); // the row as it was listed before both saves
        until(() -> panel.libraryPage.scenarioForTest().id().equals("a"));
        assertEquals("8", edt(() -> panel.libraryPage.scenarioForTest().run().getFirst().repeat()));
    }

    @Test
    void goingBackToATestWhileItIsStillBeingSavedShowsWhatWasTyped() throws Exception {
        file(calling("a", "A"));
        file(calling("b", "B"));
        open("a");
        CountDownLatch behind = edt(this::hold);
        SwingUtilities.invokeAndWait(() -> {
            shows("500").setText("4321");
            testList().setSelectedValue(test("b"), false);
            testList().setSelectedValue(test("a"), false);
        });
        behind.countDown();
        settle();
        settle();
        assertEquals("a", edt(this::openTest), "the last click wins");
        assertNotNull(edt(() -> shows("4321")));
        SwingUtilities.invokeAndWait(() -> { shows("4321").setText("1234"); testList().setSelectedValue(test("b"), false); });
        until(() -> openTest().equals("b"));
        SwingUtilities.invokeAndWait(() -> testList().setSelectedValue(test("a"), false));
        until(() -> openTest().equals("a"));
        assertNotNull(edt(() -> shows("1234")));
        assertEquals(1234, project.setup("a").maxRequests());
    }

    @Test
    void anEqualCopySeenByAReloadThatLandedOnAnotherFileIsStillAnotherFile() throws Exception {
        needsADisplay();
        file(calling("a", "A"));
        file(calling("b", "B"));
        open("a");
        ScenarioFolder.Entry b = edt(() -> listed("b"));
        Files.copy(folder.resolve("b.yaml"), folder.resolve("copy.yaml"));
        CountDownLatch goOn = edt(() -> { CountDownLatch held = hold(); panel.libraryPage.reloadFromDisk("a"); return held; });
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.switchTo(b));
        goOn.countDown();
        settle();
        settle();
        assertEquals(List.of("a.yaml", "b.yaml", "copy.yaml"), edt(this::rows));
        Files.delete(folder.resolve("b.yaml"));
        answer("Keep my version");
        add("2");
        saved();
        assertEquals(List.of("a.yaml=A/1", "b.yaml=B/2", "copy.yaml=B/1"), files().stream().sorted().toList());
        assertEquals(1, asked.size());
    }

    @Test
    void aScenarioMovedHereAndPutBackOutsideIsFoundAgain() throws Exception {
        file(calling("mine", "Mine"));
        open("mine");
        SwingUtilities.invokeAndWait(() -> panel.libraryPage.moveToGroup("Shop"));
        settle();
        settle();
        Files.move(folder.resolve("Shop/mine.yaml"), folder.resolve("mine.yaml"));
        answer("Keep my version");
        add("2");
        saved();
        assertEquals(List.of("mine.yaml=Mine/2"), files());
        assertEquals(List.of(), asked);
    }

    private void idle() throws Exception {
        try { edt(() -> { panel.assertIdle(); return null; }); }
        catch (java.util.concurrent.ExecutionException refused) { throw refused.getCause() instanceof RuntimeException cause ? cause : refused; }
    }

    @Test
    void cleaningAndImportingWaitForARunAndACleanLeavesNothingToWriteBack() throws Exception {
        file(calling("mine", "Mine"));
        CountDownLatch hang = new CountDownLatch(1);
        caller = (sent, profile, variables) -> {
            try { hang.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            return new FlowCaller.Called(List.of(), Map.of(), "no answer");
        };
        open("mine");
        idle();
        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(List.of(test("mine"))));
        assertNotNull(edt(() -> status("Running")));
        assertTrue(assertThrows(IllegalStateException.class, this::idle).getMessage().startsWith("Stop the running scenario test"));
        project.saveRunGate = new CountDownLatch(1);
        hang.countDown();
        until(() -> find(panel, AbstractButton.class, button -> "▶ Test".equals(button.getText())) != null);
        assertThrows(IllegalStateException.class, this::idle, "the results are still on their way into the project");
        project.saveRunGate.countDown();
        settle();
        idle();
        assertEquals(1, project.runs.size());

        SwingUtilities.invokeAndWait(() -> { panel.assertIdle(); panel.clearProject(); });
        project.runs.clear(); project.tests.clear(); project.functions.clear();
        SwingUtilities.invokeAndWait(panel::projectChanged);
        settle();
        SwingUtilities.invokeAndWait(panel::close);
        assertEquals(Map.of(), project.runs);
        assertEquals(Map.of(), project.tests);
    }

    @Test
    void aFunctionBeingTriedAlsoHoldsTheCleanBack() throws Exception {
        file(calling("mine", "Mine"));
        CountDownLatch hang = new CountDownLatch(1);
        caller = (sent, profile, variables) -> {
            try { hang.await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            return new FlowCaller.Called(List.of(), Map.of(), "no answer");
        };
        open("mine");
        SwingUtilities.invokeAndWait(() -> { panel.testsPage.functionsView.refresh(); find(panel.testsPage.functionsView, AbstractButton.class, button -> "▶ Try once".equals(button.getText())).doClick(); });
        assertTrue(assertThrows(IllegalStateException.class, this::idle).getMessage().contains("function"));
        hang.countDown();
        until(() -> !panel.testsPage.functionsView.trying());
        idle();
    }

    @Test
    void stopIsNeutral() throws Exception {
        file(calling("mine", "Mine"));
        caller = (sent, profile, variables) -> {
            try { new CountDownLatch(1).await(); } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            return new FlowCaller.Called(List.of(), Map.of(), "");
        };
        open("mine");
        SwingUtilities.invokeAndWait(() -> panel.testsPage.startBatch(List.of(test("mine"))));
        AbstractButton stop = edt(() -> find(panel, AbstractButton.class, button -> "■ Stop".equals(button.getText())));
        assertFalse(edt(stop::getForeground).equals(dev.nquangit.corestra.ui.component.UiPalette.Tone.BAD.foreground()));
        assertEquals(edt(() -> dev.nquangit.corestra.ui.component.StyledButton.neutral("x").getForeground()), edt(stop::getForeground));
    }
}
