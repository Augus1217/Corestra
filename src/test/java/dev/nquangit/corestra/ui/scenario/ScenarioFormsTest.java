package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.BlockTree;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFlows;
import dev.nquangit.corestra.ui.component.SwitchBox;
import org.junit.jupiter.api.Test;

import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScenarioFormsTest {
    private static final Scenario.Fn PAY = new Scenario.Fn("pay", List.of(), List.of("total"), "");

    @Test
    void aRemovedFunctionOrResultIsShownAsTheOneInUse() throws Exception {
        Scenario.Rule rule = new Scenario.Rule(List.of(new Scenario.Term("wallet", "money", "")), Scenario.Who.ME, Map.of(),
                Scenario.Measure.END, Scenario.Compare.AT_MOST, "0", Scenario.When.ALWAYS, null);
        AtomicReference<Scenario> scenario = new AtomicReference<>(Scenario.create("s", "S").withFunctions(List.of(PAY))
                .withRun(List.of(Scenario.Block.call("refund", Scenario.Who.ME, Map.of("id", "7")), Scenario.Block.mutate("order", List.of(Scenario.Change.SKIP))))
                .withRules(List.of(rule)));
        Scenario before = scenario.get();
        SwingUtilities.invokeAndWait(() -> {
            ScenarioForms forms = forms(scenario);
            for (var each : Map.of("refund (removed)", new ScenarioCanvas.Selection(false, List.of(0)), "order (removed)", new ScenarioCanvas.Selection(false, List.of(1)),
                    "wallet.money (removed)", new ScenarioCanvas.Selection(true, List.of(0))).entrySet()) {
                JComboBox<?> box = ScenariosPanelTest.find(forms.form(each.getValue()), JComboBox.class, any -> true);
                assertEquals(each.getKey(), box.getSelectedItem());
                box.setSelectedItem(each.getKey());
                assertEquals(before, scenario.get(), "looking at it, or choosing the same again, changes nothing");
            }
            JComboBox<?> box = ScenariosPanelTest.find(forms.form(new ScenarioCanvas.Selection(false, List.of(0))), JComboBox.class, any -> true);
            box.setSelectedItem("pay");
            assertEquals("pay", scenario.get().run().getFirst().call());
            box = ScenariosPanelTest.find(forms.form(new ScenarioCanvas.Selection(true, List.of(0))), JComboBox.class, any -> true);
            box.setSelectedItem("pay.total");
            assertEquals("pay", scenario.get().rules().getFirst().value().getFirst().call());
            assertEquals("total", scenario.get().rules().getFirst().value().getFirst().get());
            box = ScenariosPanelTest.find(forms.form(new ScenarioCanvas.Selection(false, List.of(0))), JComboBox.class, any -> true);
            assertEquals(1, box.getItemCount(), "nothing is removed any more");
        });
    }

    @Test
    void aValueNotChosenYetIsNotShownAsRemoved() throws Exception {
        Scenario.Rule rule = new Scenario.Rule(List.of(new Scenario.Term("", "", "")), null, null, null, Scenario.Compare.IS_NOT, "", null, null);
        AtomicReference<Scenario> scenario = new AtomicReference<>(Scenario.create("s", "S").withFunctions(List.of(PAY)).withRules(List.of(rule)));
        SwingUtilities.invokeAndWait(() -> {
            JComboBox<?> box = ScenariosPanelTest.find(forms(scenario).form(new ScenarioCanvas.Selection(true, List.of(0))), JComboBox.class, any -> true);
            assertNull(box.getSelectedItem());
            assertEquals(1, box.getItemCount());
            box.setSelectedItem("pay.total");
            assertEquals("pay", scenario.get().rules().getFirst().value().getFirst().call());
        });
    }

    @Test
    void aBlankNameSaysThatItIsNotSaved() throws Exception {
        AtomicReference<Scenario> scenario = new AtomicReference<>(Scenario.create("s", "Refund twice"));
        SwingUtilities.invokeAndWait(() -> {
            JComponent intro = forms(scenario).intro();
            JTextField name = ScenariosPanelTest.find(intro, JTextField.class, field -> "Refund twice".equals(field.getText()));
            javax.swing.JTextArea problem = ScenariosPanelTest.find(intro, javax.swing.JTextArea.class, area -> area.getText().contains("needs a name"));
            assertFalse(problem.isVisible());
            name.setText("  ");
            name.postActionEvent();
            assertEquals("Refund twice", scenario.get().name());
            assertTrue(problem.isVisible());
            assertTrue(problem.getText().contains("“Refund twice”"), problem.getText());
            assertEquals("error", name.getClientProperty("JComponent.outline"));
            name.setText("Refund three times");
            name.postActionEvent();
            assertEquals("Refund three times", scenario.get().name());
            assertFalse(problem.isVisible());
            assertNull(name.getClientProperty("JComponent.outline"));
            name.setText("");
            name.postActionEvent();
            assertTrue(problem.getText().contains("“Refund three times”"), "names what is stored now");
        });
    }

    @Test
    void anEndedSessionCanBeTheRefusalAndASumWithoutSpacesStaysAText() throws Exception {
        Scenario.Block pay = Scenario.Block.call("pay", null, java.util.Map.of("amount", "{{amount}}*2"));
        AtomicReference<Scenario> scenario = new AtomicReference<>(new Scenario("scenario", 1, "s", "S", "", List.of(new Scenario.Fn("pay", List.of("amount"), List.of(), "")), List.of(), List.of(pay), List.of()));
        SwingUtilities.invokeAndWait(() -> {
            ScenarioCanvas.Selection call = new ScenarioCanvas.Selection(false, List.of(0));
            JComponent form = forms(scenario).form(call);
            assertTrue(ScenariosPanelTest.find(form, javax.swing.JTextArea.class, area -> area.getText().contains("stays a text")).isVisible());
            assertNull(ScenariosPanelTest.find(form, SwitchBox.class, box -> true), "only where a refusal is judged");
            scenario.set(scenario.get().withRun(List.of(pay.withAllow("0"))));
            ScenariosPanelTest.find(forms(scenario).form(call), SwitchBox.class, box -> box.getText().contains("ended session")).doClick();
            assertTrue(scenario.get().run().getFirst().endRefused());
            assertEquals("0", scenario.get().run().getFirst().allow());
        });
    }

    @Test
    void aCallKeepsItsNameAndAWrongOneIsNotSaved() throws Exception {
        Scenario.Fn order = new Scenario.Fn("order", List.of(), List.of("id"), ""), pay = new Scenario.Fn("pay", List.of("id"), List.of(), "");
        AtomicReference<Scenario> scenario = new AtomicReference<>(Scenario.create("s", "S").withFunctions(List.of(order, pay)).withRun(List.of(
                Scenario.Block.call("order", null, java.util.Map.of()), Scenario.Block.call("pay", null, java.util.Map.of("id", "{{order.id}}")))));
        SwingUtilities.invokeAndWait(() -> {
            JComponent form = forms(scenario).form(new ScenarioCanvas.Selection(false, List.of(0)));
            JTextField name = ScenariosPanelTest.find(form, JTextField.class, field -> "field:Name".equals(field.getName()));
            javax.swing.JTextArea means = ScenariosPanelTest.find(form, javax.swing.JTextArea.class, area -> !area.isVisible() && area.getText().isEmpty());
            name.setText("pay");
            name.postActionEvent();
            assertNull(scenario.get().run().getFirst().name());
            assertTrue(means.isVisible() && means.getText().contains("already the name of a function, so it is not saved"), means.getText());
            name.setText("a");
            assertNull(scenario.get().run().getFirst().name(), "not while it is typed");
            name.postActionEvent();
            assertEquals("a", scenario.get().run().getFirst().name());
            assertEquals("{{a.id}}", scenario.get().run().getLast().with().get("id"));
            assertTrue(means.getText().contains("{{a.id}}. It does not change {{order.id}}"), means.getText());
            JComboBox<?> function = ScenariosPanelTest.find(form, JComboBox.class, box -> "order".equals(box.getSelectedItem()));
            function.setSelectedItem("pay");
            assertEquals("a", scenario.get().run().getFirst().name(), "another function keeps the name");
        });
    }

    @Test
    void onlyACallInARepeatCanSayWhenItMustBeBlocked() throws Exception {
        Scenario.Fn guess = new Scenario.Fn("guess", List.of(), List.of(), "");
        Scenario.Block call = Scenario.Block.call("guess", null, java.util.Map.of());
        AtomicReference<Scenario> scenario = new AtomicReference<>(Scenario.create("s", "S").withFunctions(List.of(guess)).withRun(List.of(call, Scenario.Block.repeat("10", List.of(call)), Scenario.Block.repeat("10", List.of(call)).withTogether(true))));
        SwingUtilities.invokeAndWait(() -> {
            java.util.function.Function<List<Integer>, SwitchBox> box = path -> ScenariosPanelTest.find(forms(scenario).form(new ScenarioCanvas.Selection(false, path)), SwitchBox.class, any -> any.getText().startsWith("Must be blocked"));
            assertNull(box.apply(List.of(0)));
            assertNull(box.apply(List.of(2, 0)), "calls at the same time have no order");
            box.apply(List.of(1, 0)).doClick();
            Scenario.Block now = scenario.get().run().get(1).blocks().getFirst();
            assertEquals("5", now.blockedAfter());
            assertEquals("As me, must be blocked after 5 refused tries", ScenarioSentences.block(now).detail());
            JComboBox<?> text = ScenariosPanelTest.find(forms(scenario).form(new ScenarioCanvas.Selection(false, List.of(1, 0))), JComboBox.class, combo -> "field:Or it contains".equals(combo.getName()));
            text.setSelectedItem("too many");
            assertEquals("too many", scenario.get().run().get(1).blocks().getFirst().blockedText());
            box.apply(List.of(1, 0)).doClick();
            assertEquals(call, scenario.get().run().get(1).blocks().getFirst(), "off = nothing is left behind");
        });
    }

    @Test
    void readySetsAreValuesTheScenarioCanRead() throws Exception {
        for (String set : List.of(ScenarioForms.BROKEN_NUMBERS, ScenarioForms.BROKEN_IDS, ScenarioForms.BROKEN_DATES, ScenarioForms.OTHER_TYPES))
            assertTrue(dev.nquangit.corestra.scenario.ScenarioPlanner.valuesHint(set).matches("\\d+ values"), set);
        AtomicReference<Scenario> scenario = new AtomicReference<>(Scenario.create("s", "S").withRun(List.of(Scenario.Block.vary("n", ScenarioForms.OTHER_TYPES, List.of()))));
        SwingUtilities.invokeAndWait(() -> {
            JComponent form = forms(scenario).form(new ScenarioCanvas.Selection(false, List.of(0)));
            javax.swing.JTextArea count = ScenariosPanelTest.find(form, javax.swing.JTextArea.class, area -> area.getText().equals("10 values"));
            javax.swing.JTextArea values = ScenariosPanelTest.find(form, javax.swing.JTextArea.class, area -> area.getText().equals(ScenarioForms.OTHER_TYPES));
            values.setText("1, \"open");
            assertTrue(count.getText().contains("quote is not closed"));
        });
    }

    /** Few people are segments, many a list, and one the scenario lost is never shown as somebody else. */
    @Test
    void theScenariosOwnPeopleAreChoicesWhereverSomebodyIsChosen() throws Exception {
        Scenario.Who maker = Scenario.Who.of("maker"), checker = Scenario.Who.of("checker");
        Scenario.Rule sum = new Scenario.Rule(List.of(new Scenario.Term("pay", "total", ""), new Scenario.Term("pay", "total", "", checker)), null, null, null, null, "0", null, null);
        AtomicReference<Scenario> scenario = new AtomicReference<>(Scenario.create("s", "S").withFunctions(List.of(PAY)).withPeople(List.of(new Scenario.Person("maker", "Creates"), new Scenario.Person("checker", "")))
                .withRun(List.of(Scenario.Block.call("pay", null, Map.of()), Scenario.Block.mutate("pay", List.of(Scenario.Change.SKIP)))).withRules(List.of(Scenario.Rule.refused(Scenario.Who.OTHER))));
        SwingUtilities.invokeAndWait(() -> {
            java.util.function.Function<ScenarioCanvas.Selection, dev.nquangit.corestra.ui.component.SegmentedControl<Scenario.Who>> people = card -> segments(forms(scenario).form(card));
            for (ScenarioCanvas.Selection card : List.of(new ScenarioCanvas.Selection(false, List.of(0)), new ScenarioCanvas.Selection(false, List.of(1)), new ScenarioCanvas.Selection(true, List.of(0)))) {
                assertEquals(List.of(Scenario.Who.ME, Scenario.Who.OTHER, maker, checker), people.apply(card).values());
                people.apply(card).setSelected(maker);
            }
            assertEquals(List.of(maker, maker), scenario.get().run().stream().map(Scenario.Block::as).toList());
            assertEquals(maker, scenario.get().rules().getFirst().refuse());
            scenario.set(scenario.get().withRules(List.of(sum)));
            assertEquals(Scenario.Who.ME, people.apply(new ScenarioCanvas.Selection(true, List.of(0))).getSelected());
            people.apply(new ScenarioCanvas.Selection(true, List.of(0))).setSelected(maker);
            assertEquals(List.of(maker, checker), scenario.get().rules().getFirst().value().stream().map(Scenario.Term::of).toList());

            scenario.set(scenario.get().withRules(List.of(new Scenario.Rule(List.of(new Scenario.Term("pay", "total", "", checker)), null, null, null, null, "0", null, null))));
            assertEquals(checker, people.apply(new ScenarioCanvas.Selection(true, List.of(0))).getSelected(), "a file may name the person at the value itself");
            people.apply(new ScenarioCanvas.Selection(true, List.of(0))).setSelected(maker);
            assertEquals(maker, scenario.get().rules().getFirst().person(scenario.get().rules().getFirst().value().getFirst()));

            scenario.set(scenario.get().withPeople(List.of(new Scenario.Person("checker", ""))));
            JComboBox<?> gone = ScenariosPanelTest.find(forms(scenario).form(new ScenarioCanvas.Selection(false, List.of(0))), JComboBox.class, box -> "field:Person".equals(box.getName()));
            assertEquals(maker, gone.getSelectedItem());
            assertEquals("maker (removed)", shown(gone));
            gone.setSelectedItem(checker);
            assertEquals(checker, scenario.get().run().getFirst().as());

            scenario.set(scenario.get().withPeople(java.util.stream.Stream.of("maker", "checker", "releaser").map(name -> new Scenario.Person(name, "")).toList()));
            JComboBox<?> many = ScenariosPanelTest.find(forms(scenario).form(new ScenarioCanvas.Selection(false, List.of(0))), JComboBox.class, box -> "field:Person".equals(box.getName()));
            assertEquals(5, many.getItemCount());
            assertEquals("checker", shown(many));
        });
    }
    @SuppressWarnings("unchecked")
    private static dev.nquangit.corestra.ui.component.SegmentedControl<Scenario.Who> segments(java.awt.Container form) {
        return ScenariosPanelTest.find(form, dev.nquangit.corestra.ui.component.SegmentedControl.class, each -> each.getSelected() instanceof Scenario.Who);
    }
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String shown(JComboBox box) {
        return ((javax.swing.JLabel) box.getRenderer().getListCellRendererComponent(new javax.swing.JList<>(), box.getSelectedItem(), -1, false, false)).getText();
    }

    @Test
    void aPersonIsListedAndCannotTakeANameThatIsUsed() throws Exception {
        Scenario.Person maker = new Scenario.Person("maker", "Creates the request");
        AtomicReference<Scenario> scenario = new AtomicReference<>(Scenario.create("s", "S").withPeople(List.of(maker, new Scenario.Person("checker", ""))));
        SwingUtilities.invokeAndWait(() -> {
            ScenarioForms forms = forms(scenario);
            javax.swing.AbstractButton chip = ScenariosPanelTest.find(forms.intro(), javax.swing.AbstractButton.class, button -> "maker".equals(button.getText()));
            assertEquals("Creates the request", chip.getToolTipText());
            assertEquals("", forms.personProblem(maker, "maker"));
            assertEquals("", forms.personProblem(null, "releaser"));
            assertTrue(forms.personProblem(maker, "checker").startsWith("Another person"));
            assertTrue(forms.personProblem(null, "Me").contains("is taken"));
            assertFalse(forms.personProblem(null, " ").isEmpty());
        });
    }

    /** Having to be accepted and having to be refused, or blocked, exclude each other; the one that is chosen says what it means. */
    @Test
    void aCallCanHaveToBeAccepted() throws Exception {
        Scenario.Block call = Scenario.Block.call("pay", null, Map.of()).withAllow("0").withEndRefused(true);
        AtomicReference<Scenario> scenario = new AtomicReference<>(Scenario.create("s", "S").withFunctions(List.of(PAY, new Scenario.Fn("buy", List.of(), List.of(), ""))).withRun(List.of(Scenario.Block.repeat("9", List.of(call)))));
        ScenarioCanvas.Selection card = new ScenarioCanvas.Selection(false, List.of(0, 0));
        SwingUtilities.invokeAndWait(() -> {
            java.util.function.Supplier<Scenario.Block> now = () -> scenario.get().run().getFirst().blocks().getFirst();
            press(forms(scenario).form(card), "Must be accepted");
            assertTrue(now.get().mustAccept());
            assertNull(now.get().allow());
            assertFalse(now.get().endRefused());
            JComponent form = forms(scenario).form(card);
            assertTrue(ScenariosPanelTest.find(form, javax.swing.JTextArea.class, area -> area.getText().equals("If it is not accepted, the case has no verdict.")) != null);
            SwitchBox blocked = ScenariosPanelTest.find(form, SwitchBox.class, box -> box.getText().startsWith("Must be blocked"));
            assertFalse(blocked.isEnabled());
            assertTrue(blocked.getToolTipText().contains("Must be accepted"), blocked.getToolTipText());
            assertNull(ScenariosPanelTest.find(form, SwitchBox.class, box -> box.getText().startsWith("An ended session")));
            ScenariosPanelTest.find(form, JComboBox.class, box -> "field:Function".equals(box.getName())).setSelectedItem("buy");
            assertTrue(now.get().mustAccept(), "another function keeps it");
            press(forms(scenario).form(card), "Must be refused");
            assertFalse(now.get().mustAccept());
            assertEquals("0", now.get().allow());

            scenario.set(scenario.get().withRun(List.of(Scenario.Block.repeat("9", List.of(call.withAllow(null).withEndRefused(false).withBlocked("5", null))))));
            javax.swing.AbstractButton must = ScenariosPanelTest.find(forms(scenario).form(card), javax.swing.AbstractButton.class, button -> "Must be accepted".equals(button.getText()));
            assertFalse(must.isEnabled());
            assertTrue(must.getToolTipText().contains("turn that off first"), must.getToolTipText());
            scenario.set(scenario.get().withRun(List.of(Scenario.Block.repeat("9", List.of(call)).withTogether(true))));
            assertNull(ScenariosPanelTest.find(forms(scenario).form(new ScenarioCanvas.Selection(false, List.of(0))), javax.swing.AbstractButton.class, button -> "Must be accepted".equals(button.getText())), "a burst is counted");
        });
    }
    private static void press(java.awt.Container form, String text) { ScenariosPanelTest.find(form, javax.swing.AbstractButton.class, button -> text.equals(button.getText())).doClick(); }

    @Test
    void howManyCallsAtTheSameTimeMayBeAcceptedIsKept() throws Exception {
        AtomicReference<Scenario> scenario = new AtomicReference<>(Scenario.create("s", "S").withFunctions(List.of(PAY)).withRun(List.of(
                Scenario.Block.repeat("2", List.of(Scenario.Block.call("pay", null, Map.of()), Scenario.Block.call("pay", Scenario.Who.OTHER, Map.of()))).withTogether(true).withAllow("1"))));
        SwingUtilities.invokeAndWait(() -> {
            JComponent form = forms(scenario).form(new ScenarioCanvas.Selection(false, List.of(0)));
            JComboBox<?> times = ScenariosPanelTest.find(form, JComboBox.class, box -> "2".equals(box.getSelectedItem()));
            times.setSelectedItem("3");
            assertNull(ScenariosPanelTest.find(form, SwitchBox.class, box -> true));
        });
        assertEquals("3", scenario.get().run().getFirst().repeat());
        assertEquals("1", scenario.get().run().getFirst().allow());
        assertEquals("Repeat 3 times at the same time", ScenarioSentences.block(scenario.get().run().getFirst()).title());
        assertEquals("At the same time", ScenarioSentences.block(scenario.get().run().getFirst().withRepeat("1")).title());
    }

    @Test
    void theStepThatDecidesIsSuggestedAndKept() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            FlowDefinition flow = new FlowDefinition("f", "Flow", "", true, List.of(step("a", "Submit"), step("b", "Track")), dev.nquangit.corestra.flow.FlowRuleSet.empty(), null, null);
            ScenarioFlows flows = new ScenarioFlows(() -> List.of(flow), List::of, List::of);
            FunctionDialog.Editor fresh = new FunctionDialog.Editor(null, null, List.of(flow), flows, List.of(), null);
            assertEquals("The last one that changes something: 2 Track", String.valueOf(fresh.decides.getSelectedItem()));
            assertEquals("", fresh.value().decides());
            fresh.decides.setSelectedIndex(1);
            assertEquals("a", fresh.value().decides());
            fresh.cancel();
            ProjectFunction gone = new ProjectFunction("p", "Pay", "f", java.util.Map.of(), java.util.Map.of(), "deleted");
            FunctionDialog.Editor old = new FunctionDialog.Editor(gone, null, List.of(flow), flows, List.of(), null);
            assertEquals("A step that is off or was deleted", String.valueOf(old.decides.getSelectedItem()));
            assertEquals("deleted", old.value().decides(), "never another one silently");
            old.cancel();
        });
    }

    /** A request in Repeater calls a function by its name and gives all its parameters. */
    @Test
    void aNameIsUsedOnceAndWhatStopsRequestsInRepeaterIsSaid() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            FlowDefinition other = new FlowDefinition("o", "Other", "", true, List.of(step("c", "Read")), dev.nquangit.corestra.flow.FlowRuleSet.empty(), null, null);
            FlowDefinition flow = new FlowDefinition("f", "Pay", "", true, List.of(step("a", "Submit")), dev.nquangit.corestra.flow.FlowRuleSet.empty(), null, null);
            ScenarioFlows flows = new ScenarioFlows(() -> List.of(other, flow), List::of, List::of);
            ProjectFunction pay = new ProjectFunction("p", "Pay", "f", java.util.Map.of(), java.util.Map.of());
            FunctionDialog.Editor fresh = new FunctionDialog.Editor(null, null, flows.all(), flows, List.of(pay), "f");
            fresh.cancel();
            assertEquals("f", fresh.value().flowId(), "the flow it was asked for, not the first one");
            assertEquals("Pay 2", fresh.name.getText());
            fresh.name.setText(" Pay ");
            assertTrue(fresh.problem().startsWith("Another function is named “Pay”"), fresh.problem());
            assertFalse(fresh.callers.isVisible(), "nothing calls a new one yet");

            FunctionDialog.Editor stored = new FunctionDialog.Editor(pay, null, flows.all(), flows, List.of(pay, new ProjectFunction("q", "Pay", "o", java.util.Map.of(), java.util.Map.of())), null);
            stored.cancel();
            assertFalse(stored.callers.isVisible());
            assertFalse(String.valueOf(stored.problem()).startsWith("Another"), "a name that was already used twice does not hold up another edit");
            stored.name.setText("Buy");
            assertTrue(stored.callers.getText().endsWith("run the other function of that name from then on."), stored.callers.getText());
            stored = new FunctionDialog.Editor(pay, null, flows.all(), flows, List.of(pay), null);
            stored.cancel();
            stored.name.setText("Buy");
            assertTrue(stored.callers.isVisible());
            assertTrue(stored.callers.getText().contains("until they use the new name"));
            stored.name.setText("Pay");
            assertFalse(stored.callers.isVisible());
            stored.params.add(stored.new Row("amount", ProjectFunction.Slot.variable("amount"), false));
            stored.rebuildRows();
            assertTrue(stored.callers.getText().contains("until they give amount a value"), stored.callers.getText());
        });
    }

    /** Adding or removing a row builds all rows again; it once put every choice that was not saved yet back, without a word. */
    @Test
    void aChoiceStaysWhenAnotherRowIsAddedOrRemoved() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            FlowDefinition flow = new FlowDefinition("f", "Flow", "", true, List.of(step("a", "Submit")), dev.nquangit.corestra.flow.FlowRuleSet.empty(), null, null);
            ProjectFunction.Slot x = ProjectFunction.Slot.variable("x"), y = ProjectFunction.Slot.variable("y");
            ProjectFunction pay = new ProjectFunction("p", "Pay", "f", new java.util.LinkedHashMap<>(java.util.Map.of("amount", x)), java.util.Map.of());
            FunctionDialog.Editor editor = new FunctionDialog.Editor(pay, new Scenario.Fn("send", List.of("value"), List.of(), ""), List.of(flow), new ScenarioFlows(() -> List.of(flow), List::of, List::of), List.of(), null);
            editor.cancel();
            var first = new dev.nquangit.corestra.scenario.FunctionSlots.Choice(x, "Variable x", "1", "x"); var second = new dev.nquangit.corestra.scenario.FunctionSlots.Choice(y, "Variable y", "2", "y");
            editor.choices = new FunctionDialog.Choices(List.of(first, second), List.of(), List.of());
            editor.rebuildRows();
            editor.params.forEach(row -> row.combo.setSelectedItem(second)); // the new one, and the stored one changed
            editor.rebuildRows();
            assertEquals(List.of(y, y), List.copyOf(editor.params.stream().map(row -> row.choice().slot()).toList()));
            editor.params.removeLast(); editor.rebuildRows();
            assertEquals(java.util.Map.of("value", y), editor.params.stream().collect(java.util.stream.Collectors.toMap(row -> row.name, row -> row.choice().slot())));
        });
    }

    private static dev.nquangit.corestra.flow.FlowStep step(String id, String name) {
        return new dev.nquangit.corestra.flow.FlowStep(id, name, true, "", new dev.nquangit.corestra.flow.StoredRequestTemplate("POST", "https", "api.test", 443, "/", List.of(), ""), List.of(), List.of(), List.of(), dev.nquangit.corestra.flow.FlowStep.StepErrorStrategy.FAIL_FLOW);
    }

    private static ScenarioForms forms(AtomicReference<Scenario> scenario) {
        return new ScenarioForms(new javax.swing.JPanel(), scenario::get, new ScenarioForms.Actions() {
            @Override public void scenario(Scenario next, String field, boolean typing) { scenario.set(next); }
            @Override public void block(List<Integer> path, Scenario.Block next, String field, boolean typing) {
                scenario.set(scenario.get().withRun(BlockTree.replace(scenario.get().run(), path, next)));
            }
            @Override public void rule(int index, Scenario.Rule next, String field, boolean typing) { scenario.set(scenario.get().withRules(List.of(next))); }
            @Override public void nameCall(List<Integer> path, String name) { scenario.set(ScenarioRefactor.call(scenario.get(), path, name)); }
            @Override public void renameFunction(String oldName, String newName, Scenario.Fn replacement) { }
            @Override public void removeFunction(String name) { }
            @Override public void renamePerson(String oldName, Scenario.Person person) { scenario.set(ScenarioRefactor.person(scenario.get(), oldName, person)); }
            @Override public void removePerson(String name) { scenario.set(scenario.get().withPeople(scenario.get().people().stream().filter(each -> !each.name().equals(name)).toList())); }
        });
    }
}
