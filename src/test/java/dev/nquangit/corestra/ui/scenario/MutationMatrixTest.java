package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.ui.component.UiPalette;
import org.junit.jupiter.api.Test;

import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MutationMatrixTest {
    @Test
    void spaceSwitchesTheCellEnterOpensItsResultAndTheCellStaysFocused() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            List<String> toggled = new ArrayList<>();
            List<Integer> opened = new ArrayList<>();
            MutationMatrix[] matrix = new MutationMatrix[1];
            matrix[0] = new MutationMatrix(key -> { toggled.add(key); matrix[0].show(cells(false), List.of(Scenario.Change.SKIP)); }, opened::add);
            matrix[0].show(cells(true), List.of(Scenario.Change.SKIP));
            JTable table = ScenariosPanelTest.find(matrix[0], JTable.class, any -> true);
            table.changeSelection(1, 1, false, false);

            press(table, "SPACE");
            assertEquals(List.of("SKIP:b"), toggled);
            assertEquals(1, table.getSelectedRow(), "the next key acts on the same cell");
            assertEquals(1, table.getSelectedColumn());
            press(table, "ENTER");
            assertEquals(2, toggled.size(), "as a click: a cell without a result is switched");

            matrix[0].results(List.of(new ScenarioResult(7, "Skip B", "SKIP:b", ScenarioResult.Verdict.PROVEN, List.of(), List.of(), List.of(), 0)));
            press(table, "ENTER");
            assertEquals(List.of(7), opened);
            press(table, "SPACE");
            assertEquals(3, toggled.size(), "Space still switches it");
        });
    }

    @Test
    void theColumnHeadingsAreWholeAtALargeFont() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            MutationMatrix matrix = new MutationMatrix(key -> { }, number -> { });
            JTable table = ScenariosPanelTest.find(matrix, JTable.class, any -> true);
            table.getTableHeader().setFont(table.getTableHeader().getFont().deriveFont(30f));
            table.setFont(table.getFont().deriveFont(30f));
            java.awt.FontMetrics metrics = table.getFontMetrics(table.getTableHeader().getFont());
            for (int i = 1; i < table.getColumnCount(); i++)
                assertTrue(table.getColumnModel().getColumn(i).getMinWidth() > metrics.stringWidth(table.getColumnName(i)), table.getColumnName(i));
            assertTrue(table.getRowHeight() > metrics.getHeight());
        });
    }

    @Test
    void theFocusedCellHasTheRing() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            MutationMatrix matrix = new MutationMatrix(key -> { }, number -> { });
            matrix.show(cells(true), List.of(Scenario.Change.SKIP));
            JTable table = ScenariosPanelTest.find(matrix, JTable.class, any -> true);
            for (int column : new int[]{1, 2}) { // a pill, and a cell with nothing to change
                assertTrue(ringed(table, column, true));
                assertFalse(ringed(table, column, false));
            }
        });
    }

    private static boolean ringed(JTable table, int column, boolean focus) {
        Component cell = table.getCellRenderer(0, column).getTableCellRendererComponent(table, table.getValueAt(0, column), false, focus, 0, column);
        cell.setSize(120, 30);
        BufferedImage image = new BufferedImage(120, 30, BufferedImage.TYPE_INT_ARGB);
        cell.paint(image.createGraphics());
        return image.getRGB(60, 1) == UiPalette.selectionBar().getRGB();
    }

    private static List<ScenarioPlanner.Cell> cells(boolean on) {
        return List.of(new ScenarioPlanner.Cell(Scenario.Change.SKIP, "a", "1 A", true), new ScenarioPlanner.Cell(Scenario.Change.SKIP, "b", "2 B", on));
    }

    private static void press(JTable table, String key) {
        Object name = table.getInputMap().get(KeyStroke.getKeyStroke(key));
        if (name != null && table.isEnabled()) table.getActionMap().get(name).actionPerformed(new ActionEvent(table, 0, key));
    }
}
