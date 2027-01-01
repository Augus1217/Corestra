package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.control.StepConditionOperator;
import dev.nquangit.corestra.flow.execution.ExecutionFailureType;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import dev.nquangit.corestra.scenario.FlowCaller;
import dev.nquangit.corestra.scenario.FunctionSteps;
import dev.nquangit.corestra.scenario.FunctionSteps.Step;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioRunner;
import dev.nquangit.corestra.scenario.ScenarioTest;
import dev.nquangit.corestra.scenario.ScenarioSetup;
import dev.nquangit.corestra.scenario.ScenarioRun;
import dev.nquangit.corestra.scenario.Scenario;
import org.junit.jupiter.api.Test;

import javax.swing.JComboBox;
import javax.swing.JMenuItem;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** The editor of functions made of steps, on a small shop: create_order, approve and cancel. */
public class StepsEditorTest {
    final Map<String, FlowDefinition> flows = new LinkedHashMap<>();
    final List<ProjectFunction> functions = new ArrayList<>();
    final List<String> sent = new ArrayList<>();
    volatile int cancelSays = 200;

    public StepsEditorTest() {
        function("create_order", List.of("amount"), List.of("id", "status")); function("approve", List.of("order"), List.of()); function("cancel", List.of("order"), List.of());
    }
    private void function(String name, List<String> params, List<String> gives) {
        flows.put(name, new FlowDefinition(name, name, "", true, List.of(new FlowStep(name, name, true, "", new StoredRequestTemplate("POST", "https", "shop.test", 443, "/" + name, List.of(), ""), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW)), dev.nquangit.corestra.flow.FlowRuleSet.empty(), null, null));
        Map<String, ProjectFunction.Slot> in = new LinkedHashMap<>(), out = new LinkedHashMap<>();
        params.forEach(each -> in.put(each, ProjectFunction.Slot.variable(each))); gives.forEach(each -> out.put(each, ProjectFunction.Slot.variable(each)));
        functions.add(new ProjectFunction(name, name, name, in, out));
    }
    static Step create() { return Step.call("create_order", "order", Map.of("amount", "{{amount}}")); }
    static Step approve() { return Step.call("approve", "ok", Map.of("order", "{{order.id}}")).as("dana").onlyIf(List.of(new FunctionSteps.Test("{{order.status}}", StepConditionOperator.EQUALS, "PENDING")), false, false); }
    static ProjectFunction fresh() {
        return new ProjectFunction("fresh", "fresh_order", List.of("amount"), Map.of("id", "{{order.id}}"), new FunctionSteps(List.of(create(), approve()), List.of(Step.call("cancel", "undo", Map.of("order", "{{order.id}}")))));
    }
    TryOnce.Source trial() {
        FlowCaller caller = (flow, who, variables) -> {
            FlowStep step = flow.steps().getFirst(); sent.add(step.name() + "/" + who); int status = step.name().equals("cancel") ? cancelSays : 200;
            Map<String, String> found = step.name().equals("create_order") ? Map.of("id", "101", "status", "PENDING") : Map.of(), values = new HashMap<>(variables); values.putAll(found);
            return new FlowCaller.Called(List.of(new StepExecutionRecord(step.id(), "POST /" + step.name() + " HTTP/1.1\r\n\r\n", "HTTP/1.1 " + status + " X\r\n\r\n", status, true, "", 1, 1, found, ExecutionFailureType.NONE)), values, "");
        };
        ScenarioPlanner planner = new ScenarioPlanner(id -> functions.stream().filter(each -> each.id().equals(id)).findFirst(), id -> Optional.ofNullable(flows.get(id)));
        ScenarioRunner runner = new ScenarioRunner(planner, caller, (who, record) -> dev.nquangit.corestra.http.answer.Answer.byStatus(record.responseStatusCode()), id -> id.equals("dana") ? "Dana" : "Alice");
        return new TryOnce.Source(() -> runner, () -> List.of(new ScenariosPanel.Person("alice", "Alice"), new ScenariosPanel.Person("dana", "Dana")), () -> false, function -> Map.of(), null);
    }
    private static boolean has(StepsEditor editor, Object at, String name) throws Exception { List<String> names = onEdt(() -> editor.names(at)); return names.contains(name); }
    private static void says(StepsEditor editor, String part) throws Exception { String said = onEdt(editor.problem::getText); assertTrue(said.contains(part), said); }
    private static boolean ready(StepsEditor editor) throws Exception { return onEdt(editor::ready); }
    private StepsEditor open(ProjectFunction function) throws Exception { return onEdt(() -> new StepsEditor(function, functions, trial())); }

    static <T> T onEdt(Callable<T> work) throws Exception {
        Object[] out = new Object[1]; Throwable[] failed = new Throwable[1];
        SwingUtilities.invokeAndWait(() -> { try { out[0] = work.call(); } catch (Throwable thrown) { failed[0] = thrown; } });
        if (failed[0] instanceof Error error) throw error; if (failed[0] instanceof Exception exception) throw exception;
        @SuppressWarnings("unchecked") T value = (T) out[0];
        return value;
    }
    private static Stream<Component> all(Container root) { return Arrays.stream(root.getComponents()).flatMap(each -> Stream.concat(Stream.of(each), each instanceof Container inside ? all(inside) : Stream.empty())); }
    private static JMenuItem item(StepsEditor editor, StepsEditor.Node node, String text) {
        return Arrays.stream(editor.shown.get(node).menu().getComponents()).filter(JMenuItem.class::isInstance).map(JMenuItem.class::cast).filter(each -> each.getText().startsWith(text)).findFirst().orElse(null);
    }
    private static void click(StepsEditor editor, StepsEditor.Node node, String text) throws Exception { onEdt(() -> { item(editor, node, text).doClick(); return null; }); }

    @Test void whatIsStoredComesBackAsItIs() throws Exception {
        StepsEditor editor = open(fresh());
        assertEquals(fresh(), onEdt(editor::value));
        assertEquals("order = create_order(amount = {{amount}})", onEdt(() -> editor.shown.get(editor.run.getFirst()).title.getText()));
        assertEquals("As Dana · only if order.status = PENDING · its answer decides", onEdt(() -> editor.shown.get(editor.run.getLast()).detail.getText()));
        assertTrue(ready(editor));
    }

    @Test void aNewNameOfACallIsFollowedEverywhere() throws Exception {
        StepsEditor editor = open(fresh());
        onEdt(() -> { editor.open(editor.run.getFirst()); return null; });
        JTextField name = onEdt(() -> all(editor.shown.get(editor.run.getFirst())).filter(JTextField.class::isInstance).map(JTextField.class::cast).filter(each -> each.getText().equals("order")).findFirst().orElseThrow());
        onEdt(() -> { name.setText("o"); return null; });
        assertEquals("order", onEdt(() -> editor.run.getFirst().step.name()), "half a name is not taken over");
        onEdt(() -> { name.setText("made"); name.postActionEvent(); return null; });
        ProjectFunction now = onEdt(editor::value);
        assertEquals("{{made.id}}", now.steps().run().getLast().with().get("order"));
        assertEquals("{{made.status}}", now.steps().run().getLast().onlyIf().getFirst().value());
        assertEquals("{{made.id}}", now.steps().always().getFirst().with().get("order"));
        assertEquals("{{made.id}}", now.returns().get("id").selector());
        assertEquals(List.of(), trial().runner().get().made().problems(now));
    }

    @Test void aNameThatIsTakenIsRefusedWithTheReason() throws Exception {
        StepsEditor editor = open(fresh());
        onEdt(() -> { editor.open(editor.run.getLast()); return null; });
        JTextField name = onEdt(() -> all(editor.shown.get(editor.run.getLast())).filter(JTextField.class::isInstance).map(JTextField.class::cast).filter(each -> each.getText().equals("ok")).findFirst().orElseThrow());
        onEdt(() -> { name.setText("order"); return null; });
        assertFalse(ready(editor));
        says(editor, "“order” is used twice");
        onEdt(() -> { name.setText("fine"); return null; });
        assertTrue(ready(editor));
        assertEquals("fine", onEdt(() -> editor.run.getLast().step.name()));
    }

    @Test void onlyWhatIsThereBeforeAStepCanBeRead() throws Exception {
        StepsEditor editor = open(fresh());
        assertEquals(List.of("{{amount}}"), onEdt(() -> editor.names(editor.run.getFirst())));
        assertEquals(List.of("{{amount}}", "{{order.id}}", "{{order.status}}", "{{order.answer}}", "{{order.http-status}}"), onEdt(() -> editor.names(editor.run.getLast())));
        assertTrue(has(editor, editor.always, "{{ok.answer}}"));
        click(editor, editor.run.getLast(), "Call it for each");
        StepsEditor.Node loop = editor.run.getLast();
        assertFalse(has(editor, loop, "{{item}}"));
        assertTrue(has(editor, loop.inside, "{{item}}"));
        assertTrue(has(editor, loop.inside.getFirst(), "{{item}}"));
        assertFalse(has(editor, null, "{{item}}"), "the value of a loop is gone after it");
    }

    @Test void stepsAreMovedCopiedPutIntoALoopAndTakenOutOfIt() throws Exception {
        StepsEditor editor = open(fresh());
        StepsEditor.Node order = editor.run.getFirst();
        click(editor, order, "Duplicate");
        assertEquals(List.of("order", "create_order2", "ok").size(), editor.run.size());
        assertNotEquals("order", onEdt(() -> editor.run.get(1).step.name()), "two calls never share a name");
        StepsEditor.Node copy = editor.run.get(1);
        click(editor, copy, "Move down");
        assertSame(copy, editor.run.get(2));
        click(editor, copy, "Repeat it until");
        StepsEditor.Node loop = editor.run.get(2);
        assertEquals(FunctionSteps.Kind.REPEAT, loop.step.kind()); assertEquals(List.of(copy), loop.inside);
        assertFalse(ready(editor)); // it does not say until when
        click(editor, loop, "Remove the loop");
        assertEquals(List.of(order, editor.run.get(1), copy), editor.run);
        click(editor, copy, "Remove");
        assertEquals(2, editor.run.size());
        click(editor, order, "Undo");
        assertEquals(List.of(order, editor.run.get(1), copy), editor.run);
    }

    @Test void theAnswerThatDecidesIsOneOnlyAndNeverCleanUp() throws Exception {
        StepsEditor editor = open(fresh());
        assertNull(onEdt(() -> item(editor, editor.always.getFirst(), "Its answer decides")));
        click(editor, editor.run.getFirst(), "Its answer decides"); click(editor, editor.run.getLast(), "Its answer decides");
        ProjectFunction now = onEdt(editor::value);
        assertEquals(List.of(false, true), now.steps().run().stream().map(Step::decides).toList());
    }

    @Test void nothingIsSaidToBeMissingBeforeItIsAskedFor() throws Exception {
        StepsEditor editor = open(null);
        assertEquals(" ", onEdt(editor.problem::getText));
        assertFalse(ready(editor));
        says(editor, "Give the function a name");
        onEdt(() -> { editor.name.setText("x"); editor.add(editor.run, new StepsEditor.Node(Step.call("create_order", "order", Map.of("amount", "5")))); return null; });
        assertEquals(" ", onEdt(editor.problem::getText), "once said, it is kept up to date");
    }

    @Test void argumentsAreTypedIntoTheCardOfTheCall() throws Exception {
        StepsEditor editor = open(fresh());
        onEdt(() -> { editor.open(editor.run.getFirst()); return null; });
        JComboBox<?> amount = onEdt(() -> all(editor.shown.get(editor.run.getFirst())).filter(JComboBox.class::isInstance).map(each -> (JComboBox<?>) each).filter(JComboBox::isEditable).findFirst().orElseThrow());
        JTextField field = (JTextField) amount.getEditor().getEditorComponent();
        onEdt(() -> { field.setText("7"); return null; });
        assertEquals("7", onEdt(editor::value).steps().run().getFirst().with().get("amount"));
        assertEquals("order = create_order(amount = 7)", onEdt(() -> editor.shown.get(editor.run.getFirst()).title.getText()));
        onEdt(() -> { field.setText("\"\""); return null; });
        assertEquals("", onEdt(editor::value).steps().run().getFirst().with().get("amount"), "two quotes are an empty text");
        onEdt(() -> { field.setText(""); return null; });
        assertFalse(onEdt(editor::value).steps().run().getFirst().with().containsKey("amount"), "nothing typed = not given");
    }

    @Test void tryOnceShowsTheWayAndEverySender() throws Exception {
        StepsEditor editor = open(fresh());
        onEdt(() -> { editor.once.fields.get("amount").setText("5"); editor.once.as.setSelectedIndex(1); editor.once.button.doClick(); return null; });
        for (long until = System.nanoTime() + 20_000_000_000L; onEdt(editor.once::trying); Thread.sleep(10)) assertTrue(System.nanoTime() < until);
        assertEquals(List.of("create_order/alice", "approve/dana", "cancel/alice"), sent);
        String shown = onEdt(() -> all(editor.once.result).filter(dev.nquangit.corestra.ui.component.WrappedText.class::isInstance).filter(Component::isVisible).map(each -> ((dev.nquangit.corestra.ui.component.WrappedText) each).getText()).reduce("", (a, b) -> a + "\n" + b));
        assertTrue(shown.contains("id = 101"), shown); assertTrue(shown.contains("PENDING"), shown); assertTrue(shown.contains("ok as Dana: accepted (200)"), shown);
        assertEquals(3, onEdt(() -> editor.once.sent.list.getModel().getSize()));
    }

    private static JTextField field(StepsEditor editor, StepsEditor.Node node, String text) throws Exception { return onEdt(() -> all(editor.shown.get(node)).filter(JTextField.class::isInstance).map(JTextField.class::cast).filter(each -> each.getText().equals(text)).findFirst().orElseThrow()); }

    @Test void aCopyOfALoopReadsWhatItMadeItself() throws Exception {
        ProjectFunction loop = new ProjectFunction("l", "l", List.of(), Map.of(), new FunctionSteps(List.of(Step.each("1, 2", "amount", 5, List.of(create(), approve()))), List.of()));
        StepsEditor editor = open(loop); click(editor, editor.run.getFirst(), "Duplicate");
        Step copy = onEdt(editor::value).steps().run().getLast(); String order = copy.steps().getFirst().name();
        assertNotEquals("order", order); assertNotEquals("amount", copy.item());
        assertEquals("{{" + copy.item() + "}}", copy.steps().getFirst().with().get("amount"));
        assertEquals("{{" + order + ".id}}", copy.steps().getLast().with().get("order")); assertEquals("{{" + order + ".status}}", copy.steps().getLast().onlyIf().getFirst().value());
        assertEquals(List.of(), trial().runner().get().made().problems(onEdt(editor::value)));
    }

    @Test void aNameBeingTypedOutlivesEveryButton() throws Exception {
        StepsEditor editor = open(fresh()); StepsEditor.Node node = editor.run.getFirst();
        onEdt(() -> { editor.open(node); return null; });
        for (String button : List.of("Only if", "Duplicate", "Call it for each")) {
            String before = node.step.name(), next = before + "x";
            if (editor.open != node) onEdt(() -> { editor.open(node); return null; });
            JTextField name = field(editor, node, before); onEdt(() -> { name.setText(next); return null; });
            click(editor, node, button); assertEquals(next, onEdt(() -> node.step.name()), button);
        }
    }

    @Test void whatCannotBeTakenOverStaysOnScreenAndIsNotStored() throws Exception {
        StepsEditor editor = open(new ProjectFunction("l", "l", List.of("amount"), Map.of(), new FunctionSteps(List.of(create(), Step.each("1, 2", "n", 10, List.of(approve()))), List.of())));
        StepsEditor.Node loop = editor.run.getLast(), first = editor.run.getFirst();
        onEdt(() -> { editor.open(loop); return null; });
        JTextField rounds = field(editor, loop, "10"); onEdt(() -> { rounds.setText("500"); return null; });
        onEdt(() -> { editor.open(first); return null; });
        JTextField name = field(editor, first, "order"); onEdt(() -> { name.setText("ok"); return null; });
        onEdt(() -> { editor.open(loop); return null; });
        assertFalse(ready(editor)); says(editor, "“ok” is used twice"); says(editor, "\"500\" is not a number");
        assertSame(first, editor.open, "the step to correct is shown"); JTextField again = field(editor, first, "ok");
        onEdt(() -> { again.setText("made"); return null; });
        assertFalse(ready(editor)); assertSame(loop, editor.open); JTextField wrong = field(editor, loop, "500");
        onEdt(() -> { wrong.setText("50"); return null; });
        assertTrue(ready(editor)); assertEquals(50, onEdt(editor::value).steps().run().getLast().atMost());
    }

    @Test void whatComesBackFitsWhatChangedSince() throws Exception {
        StepsEditor editor = open(fresh()); StepsEditor.Node order = editor.run.getFirst(), ok = editor.run.getLast();
        click(editor, ok, "Remove"); onEdt(() -> { editor.open(order); return null; });
        JTextField name = field(editor, order, "order"); onEdt(() -> { name.setText("made"); name.postActionEvent(); return null; });
        onEdt(() -> { editor.panel.getActionMap().get("steps.undo").actionPerformed(null); return null; });
        assertEquals("{{made.id}}", onEdt(editor::value).steps().run().getLast().with().get("order"));
        click(editor, ok, "Repeat it until"); StepsEditor.Node loop = editor.run.getLast(); onEdt(() -> { editor.add(loop.inside, new StepsEditor.Node(Step.wait("1"))); return null; });
        click(editor, ok, "Remove"); click(editor, loop, "Remove the loop");
        onEdt(() -> { editor.panel.getActionMap().get("steps.undo").actionPerformed(null); return null; });
        assertTrue(editor.run.contains(ok));
    }

    private static String shown(TryOnce once) throws Exception { return onEdt(() -> all(once.result).filter(dev.nquangit.corestra.ui.component.WrappedText.class::isInstance).filter(Component::isVisible).map(each -> ((dev.nquangit.corestra.ui.component.WrappedText) each).getText()).reduce("", (a, b) -> a + "\n" + b)); }
    private static void wait(TryOnce once) throws Exception { for (long until = System.nanoTime() + 20_000_000_000L; onEdt(once::trying); Thread.sleep(10)) assertTrue(System.nanoTime() < until); }

    @Test void whatIsLeftToCleanUpOutlivesTheEditorAndTheNextTry() throws Exception {
        TryOnce.Source trial = trial(); cancelSays = 500;
        StepsEditor editor = onEdt(() -> new StepsEditor(fresh(), functions, trial));
        onEdt(() -> { editor.once.fields.get("amount").setText("5"); editor.once.button.doClick(); return null; }); wait(editor.once);
        assertTrue(shown(editor.once).contains("Not cleaned up: fresh_order: undo (order = 101)"), shown(editor.once));
        onEdt(() -> { editor.once.fields.get("amount").setText(""); editor.once.clear(null); editor.close(); return null; });
        TryOnce other = onEdt(() -> new TryOnce(trial, () -> null, () -> "", () -> "")); assertTrue(shown(other).contains("undo (order = 101)"));
        cancelSays = 200; sent.clear();
        onEdt(() -> { all(other.result).filter(javax.swing.AbstractButton.class::isInstance).map(javax.swing.AbstractButton.class::cast).findFirst().orElseThrow().doClick(); return null; }); wait(other);
        assertEquals(1, sent.size()); assertFalse(onEdt(other::unclean)); assertTrue(shown(other).contains("Cleaned up."));
    }

    // --- in the Scenarios tab -----------------------------------------------------------------------------------------

    /** A test that makes an order with the function of steps and cancels it twice. */
    ScenariosPanel panel(ScenariosPanelTest.MemoryProject project, java.nio.file.Path folder) throws Exception {
        functions.add(fresh()); project.save(functions, List.of());
        Scenario scenario = new Scenario("scenario", 1, "s", "Cancel twice", "", List.of(new Scenario.Fn("make", List.of("amount"), List.of("id"), ""), new Scenario.Fn("cancel", List.of("order"), List.of(), "")), List.of(new Scenario.Input("amount", "5", "")),
                List.of(Scenario.Block.call("make", Scenario.Who.ME, Map.of("amount", "{{amount}}")), Scenario.Block.call("cancel", Scenario.Who.ME, Map.of("order", "{{make.id}}"))), List.of());
        project.saveTest(new ScenarioTest("t", "s", scenario, new ScenarioSetup(Map.of("make", new ScenarioSetup.Passed("fresh", Map.of()), "cancel", new ScenarioSetup.Passed("cancel", Map.of())), Map.of(), "alice", "dana", List.of(), 500, 0, "")));
        ScenarioRunner runner = trial().runner().get(); List<ScenariosPanel.Person> people = trial().people().get();
        return onEdt(() -> {
            ScenarioPlanner planner = new ScenarioPlanner(project::function, id -> Optional.ofNullable(flows.get(id)));
            ScenariosPanel panel = new ScenariosPanel(project, planner, runner, new dev.nquangit.corestra.scenario.ScenarioFlows(() -> List.copyOf(flows.values()), List::of, List::of), () -> people, () -> folder, ignored -> { }, null);
            panel.testsPage.open("t");
            return panel;
        });
    }
    private static <T> T await(Callable<T> what) throws Exception {
        for (long until = System.nanoTime() + 20_000_000_000L; ; Thread.sleep(20)) { T found = onEdt(what); if (found != null) return found; assertTrue(System.nanoTime() < until, "nothing came"); }
    }
    private static String texts(Container root) { return all(root).map(each -> each instanceof javax.swing.JLabel label ? label.getText() : each instanceof javax.swing.text.JTextComponent text ? text.getText() : each instanceof javax.swing.AbstractButton button ? button.getText() : "").filter(java.util.Objects::nonNull).reduce("", (a, b) -> a + "\n" + b); }

    @Test void aTestShowsWhatIsInsideAndWhichWayItWent(@org.junit.jupiter.api.io.TempDir java.nio.file.Path folder) throws Exception {
        ScenariosPanelTest.MemoryProject project = new ScenariosPanelTest.MemoryProject(); ScenariosPanel panel = panel(project, folder);
        String page = onEdt(() -> texts(panel.testsPage));
        for (String part : List.of("fresh_order · 3 steps", "1  order = create_order(amount = {{amount}}) · gives id, status", "2  ok = approve(order = {{order.id}}) · as Dana · only if order.status = PENDING · its answer decides", "Always at the end:", "1  undo = cancel(order = {{order.id}})")) assertTrue(page.contains(part), part + " in " + page);
        await(() -> all(panel.testsPage).filter(javax.swing.AbstractButton.class::isInstance).map(javax.swing.AbstractButton.class::cast).filter(each -> "▶ Test".equals(each.getText()) && each.isEnabled()).findFirst().orElse(null)).doClick();
        ScenarioRun run = await(() -> project.runs.get("t"));
        assertEquals(List.of("make (amount = 5)", "order: accepted (200)", "If order.status (PENDING) = PENDING: yes", "ok as Dana: accepted (200)", "Clean-up: undo: accepted (200)"), run.rows().getFirst().path().stream().map(dev.nquangit.corestra.scenario.ScenarioResult.Turn::text).toList());
        await(() -> texts(panel.testsPage).contains("› ok as Dana: accepted (200)") ? true : null);
        panel.close();
    }

    private static void clean(ScenariosPanel panel) throws Exception { onEdt(() -> { all(panel.testsPage).filter(javax.swing.AbstractButton.class::isInstance).map(javax.swing.AbstractButton.class::cast).filter(each -> "▶ Run clean-up now".equals(each.getText()) && each.getParent().isVisible()).findFirst().orElseThrow().doClick(); return null; }); }

    @Test void cleanUpThatStopLeftOutIsOfferedUntilItIsMade(@org.junit.jupiter.api.io.TempDir java.nio.file.Path folder) throws Exception {
        ScenariosPanelTest.MemoryProject project = new ScenariosPanelTest.MemoryProject();
        project.runs.put("t", new ScenarioRun(1, new ScenarioRunner.Summary(ScenarioRunner.End.STOPPED, 1, 2, "", List.of(), List.of(new ScenarioRunner.CleanUp("fresh", "fresh_order", List.of(new ScenarioRunner.CleanUp.Part(List.of(Step.call("cancel", "undo", Map.of("order", "{{order.id}}"))), Map.of("order.id", "101"), true)), "alice", "undo (order = 101)"))), List.of(), Map.of()));
        ScenariosPanel panel = panel(project, folder);
        await(() -> texts(panel.testsPage).contains("Not cleaned up: undo (order = 101)") ? true : null);
        cancelSays = 500; clean(panel); await(() -> sent.size() == 1 ? true : null); await(() -> texts(panel.testsPage).contains("Not cleaned up: undo (order = 101)") ? true : null);
        assertEquals(1, project.runs.get("t").summary().cleanUp().size()); cancelSays = 200; sent.clear();
        onEdt(() -> { all(panel.testsPage).filter(javax.swing.AbstractButton.class::isInstance).map(javax.swing.AbstractButton.class::cast).filter(each -> "▶ Run clean-up now".equals(each.getText()) && each.getParent().isVisible()).findFirst().orElseThrow().doClick(); return null; });
        await(() -> project.runs.get("t").summary().cleanUp().isEmpty() ? true : null);
        assertEquals(List.of("cancel/alice"), sent);
        panel.close();
    }
}
