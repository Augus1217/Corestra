package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFlows;
import dev.nquangit.corestra.scenario.ScenarioResult;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Parts of the Scenarios page that were cut at a large font or beside a long text. */
class ScenarioSizesTest {
    @Test
    void theResultsBarWrapsAndTheNumberColumnFollowsTheFont() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ResultsView view = new ResultsView(null, label -> { }, () -> { }, new ResultsView.MustRefuse() {
                @Override public boolean is(ScenarioResult row) { return false; }
                @Override public void toggle(ScenarioResult row) { }
            });
            JTable table = ScenariosPanelTest.find(view, JTable.class, any -> "#".equals(any.getColumnName(0)));
            table.setFont(table.getFont().deriveFont(40f));
            int four = table.getFontMetrics(table.getFont()).stringWidth("9999");
            assertTrue(table.getColumnModel().getColumn(0).getPreferredWidth() > four, "1,000 cases and more");
            assertTrue(table.getColumnModel().getColumn(2).getMinWidth() > table.getFontMetrics(table.getFont()).stringWidth("Rule broken"));
            assertTrue(table.getRowHeight() > table.getFontMetrics(table.getFont()).getHeight());

            JButton save = ScenariosPanelTest.find(view, JButton.class, button -> "Save report…".equals(button.getText()));
            Container bar = save.getParent();
            bar.setSize(save.getPreferredSize().width + 40, 1000);
            assertTrue(bar.getPreferredSize().height > 2 * save.getPreferredSize().height, "a second row, not a cut button");
        });
    }

    @Test
    void aLongHintDoesNotCutTheNameOfTheResult() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            FlowDefinition flow = new FlowDefinition("f", "Flow", "", true, List.of(), dev.nquangit.corestra.flow.FlowRuleSet.empty(), null, null);
            FunctionDialog.Editor editor = new FunctionDialog.Editor(null, new Scenario.Fn("order", List.of(), List.of("transactionReference"), ""),
                    List.of(flow), new ScenarioFlows(() -> List.of(flow), List::of, List::of));
            editor.rebuildRows(); // no saved response: nothing to choose from
            JLabel name = ScenariosPanelTest.find(editor.panel, JLabel.class, label -> "transactionReference *".equals(label.getText()));
            JPanel row = (JPanel) name.getParent();
            row.setSize(520, row.getMaximumSize().height);
            layout(row);
            assertTrue(name.getWidth() >= name.getFontMetrics(name.getFont()).stringWidth(name.getText()), "cut to " + name.getWidth());
            row.setSize(520, row.getMaximumSize().height);
            layout(row);
            for (Component part : row.getComponents()) {
                assertTrue(part.getX() + part.getWidth() <= 520 && part.getY() + part.getHeight() <= row.getHeight(), part + " in " + row.getSize());
            }
            editor.cancel();
        });
    }

    private static void layout(Container root) {
        root.doLayout();
        for (Component child : root.getComponents()) if (child instanceof Container container) layout(container);
    }
}
