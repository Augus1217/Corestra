package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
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

    private static ScenarioForms forms(AtomicReference<Scenario> scenario) {
        return new ScenarioForms(new javax.swing.JPanel(), scenario::get, new ScenarioForms.Actions() {
            @Override public void scenario(Scenario next, String field, boolean typing) { scenario.set(next); }
            @Override public void block(List<Integer> path, Scenario.Block next, String field, boolean typing) {
                List<Scenario.Block> run = new java.util.ArrayList<>(scenario.get().run());
                run.set(path.getFirst(), next);
                scenario.set(scenario.get().withRun(run));
            }
            @Override public void rule(int index, Scenario.Rule next, String field, boolean typing) { scenario.set(scenario.get().withRules(List.of(next))); }
            @Override public void renameFunction(String oldName, String newName, Scenario.Fn replacement) { }
            @Override public void removeFunction(String name) { }
        });
    }
}
