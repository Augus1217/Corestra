package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioTest;
import dev.nquangit.corestra.ui.component.FilterField;
import org.junit.jupiter.api.Test;

import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BatchPickerTest {
    @Test
    void aLongListIsFilteredAndHiddenTicksStay() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            PickList<BatchPicker.Candidate> picker = BatchPicker.list(IntStream.range(0, 20).mapToObj(i -> candidate("Case " + i, i < 10 ? "Cart" : "Wallet")).toList());
            FilterField filter = ScenariosPanelTest.find(picker, FilterField.class, any -> true);
            JLabel wallet = ScenariosPanelTest.find(picker, JLabel.class, label -> "Wallet".equals(label.getText()));
            JCheckBox nine = box(picker, "Case 9"), twelve = box(picker, "Case 12"), all = box(picker, "Clear all 20");

            filter.setText("case 9");
            assertTrue(nine.isVisible());
            assertFalse(twelve.isVisible());
            assertFalse(wallet.isVisible(), "a heading without a match goes too");
            assertEquals("1 of 20", filter.countText());
            assertEquals(20, picker.chosen().size(), "the filter unticks nothing");
            assertTrue(ScenariosPanelTest.find(picker, JLabel.class, label -> label.getText() != null && label.getText().contains("19 of them hidden by the filter")) != null);

            filter.setText("wallet"); // the group counts as well
            assertTrue(twelve.isVisible());
            assertEquals("Clear 10 shown", all.getText());
            all.doClick();
            assertEquals(10, picker.chosen().size());
            assertEquals("Select 10 shown", all.getText());

            filter.setText("nothing like it");
            assertTrue(ScenariosPanelTest.find(picker, JLabel.class, label -> "20 hidden by the filter".equals(label.getText())).isVisible());
            ScenariosPanelTest.find(picker, javax.swing.JButton.class, button -> "Show all".equals(button.getText())).doClick();
            assertTrue(twelve.isVisible());
            assertTrue(wallet.isVisible());
        });
    }

    @Test
    void selectAllLeavesOutWhatIsDoubtful() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            PickList<String> picker = new PickList<>("scenario", "that fit", List.of(new PickList.Row<>("a", "Ready", "A", "", true, false, false, ""), new PickList.Row<>("b", "Doubtful", "B", "", true, false, false, "", true)), chosen -> "");
            box(picker, "Select all 1 that fit").doClick();
            assertEquals(List.of("a"), picker.chosen());
            box(picker, "B").doClick();
            assertEquals(List.of("a", "b"), picker.chosen());
        });
    }

    @Test
    void aVeryLongNameOrReasonLeavesTheOtherRowsReadable() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            String name = "Pay one order twice with the same voucher while the wallet is topped up by somebody else at the same moment";
            BatchPicker.Candidate waiting = new BatchPicker.Candidate(candidate("Swap people", "Cart").test(), new ScenarioPlanner.Estimate(List.of("Choose a project function for “balance” first: " + name), 0, 0), 100);
            for (float size : new float[]{11, 20}) {
                java.awt.Font usual = javax.swing.UIManager.getFont("Label.font");
                for (String key : List.of("Label.font", "CheckBox.font")) javax.swing.UIManager.put(key, new javax.swing.plaf.FontUIResource(usual.deriveFont(size)));
                try {
                    PickList<BatchPicker.Candidate> picker = BatchPicker.list(List.of(candidate(name, "Cart"), candidate("Refund twice", "Cart"), waiting));
                    picker.setSize(620, 400);
                    layout(picker);
                    JCheckBox longest = box(picker, name), refund = box(picker, "Refund twice");
                    assertEquals(refund.getPreferredSize().width, refund.getWidth(), "font " + size);
                    assertTrue(ScenariosPanelTest.find(picker, JLabel.class, label -> "Cart".equals(label.getText())).getWidth() > 0);
                    JLabel cases = ScenariosPanelTest.find(picker, JLabel.class, label -> label.getText() != null && label.getText().startsWith("2 cases"));
                    assertTrue(cases.getWidth() > 150, "font " + size + ": " + cases.getWidth());
                    assertTrue(longest.getWidth() > 200 && longest.getWidth() < longest.getFontMetrics(longest.getFont()).stringWidth(name));
                    assertTrue(longest.getToolTipText().replace("\n", " ").contains("at the same moment"), "the whole name on hover");
                    assertEquals(null, refund.getToolTipText(), "not where it can be read");
                } finally {
                    for (String key : List.of("Label.font", "CheckBox.font")) javax.swing.UIManager.put(key, null);
                }
            }
        });
    }

    private static void layout(java.awt.Container root) {
        root.doLayout();
        for (java.awt.Component child : root.getComponents()) if (child instanceof java.awt.Container container) layout(container);
    }

    @Test
    void aShortListHasNoFilter() throws Exception {
        SwingUtilities.invokeAndWait(() -> assertEquals(null, ScenariosPanelTest.find(BatchPicker.list(List.of(candidate("One", ""))), FilterField.class, any -> true)));
    }

    private static JCheckBox box(PickList<?> picker, String text) {
        return ScenariosPanelTest.find(picker, JCheckBox.class, box -> text.equals(box.getText()));
    }

    private static BatchPicker.Candidate candidate(String name, String group) {
        return new BatchPicker.Candidate(new TestList.Row(new ScenarioTest(name, name, null, null), Scenario.create(name, name), group, group, name, "", false, null),
                new ScenarioPlanner.Estimate(List.of(), 2, 4, Map.of(), Set.of()), 100);
    }
}
