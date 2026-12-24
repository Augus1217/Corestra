package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.ui.component.EmptyHint;
import dev.nquangit.corestra.ui.component.StatusPill;
import dev.nquangit.corestra.ui.component.UiPalette;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Steps of the changed flow × ways to change it: a cell is one kind of case, on or off, and shows its verdict after a run. */
final class MutationMatrix extends JPanel {
    private final Model model = new Model();
    private final JTable table = EmptyHint.table(model, "Choose a function for the changed flow first.");
    private Set<Scenario.Change> changes = Set.of();
    private Map<String, ScenarioResult> worst = Map.of();

    /** @param toggle switches one cell; @param open shows result number n */
    MutationMatrix(Consumer<String> toggle, IntConsumer open) {
        super(new BorderLayout());
        table.setRowHeight(table.getFontMetrics(table.getFont()).getHeight() + 12);
        table.setCellSelectionEnabled(true);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setToolTipText("Click a cell to switch it on or off. After a run a click opens its result; right-click still switches it.");
        table.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                ScenarioPlanner.Cell cell = model.cell(table.rowAtPoint(event.getPoint()), table.columnAtPoint(event.getPoint()));
                if (cell == null || !table.isEnabled()) return;
                ScenarioResult hit = worst.get(cell.key());
                if (hit != null && !SwingUtilities.isRightMouseButton(event)) open.accept(hit.number()); else toggle.accept(cell.key());
            }
        });
        for (int i = 1; i < table.getColumnCount(); i++) table.getColumnModel().getColumn(i).setCellRenderer(new CellRenderer());
        table.getColumnModel().getColumn(0).setPreferredWidth(240);
        JScrollPane pane = new JScrollPane(table);
        pane.setBorder(BorderFactory.createEmptyBorder());
        add(pane, BorderLayout.CENTER);
    }

    void show(List<ScenarioPlanner.Cell> cells, List<Scenario.Change> used) {
        changes = Set.copyOf(used);
        model.set(cells);
    }

    void results(List<ScenarioResult> rows) {
        Map<String, ScenarioResult> next = new HashMap<>();
        for (ScenarioResult row : rows) if (!row.cell().isBlank()) next.merge(row.cell(), row, (a, b) -> b.verdict().ordinal() < a.verdict().ordinal() ? b : a);
        worst = next;
        table.repaint();
    }

    void setEditing(boolean on) { table.setEnabled(on); }

    private final class Model extends AbstractTableModel {
        private final Map<String, EnumMap<Scenario.Change, ScenarioPlanner.Cell>> rows = new LinkedHashMap<>();
        private List<String> steps = List.of();

        void set(List<ScenarioPlanner.Cell> cells) {
            rows.clear();
            for (ScenarioPlanner.Cell cell : cells) rows.computeIfAbsent(cell.stepLabel(), ignored -> new EnumMap<>(Scenario.Change.class)).put(cell.change(), cell);
            steps = List.copyOf(rows.keySet());
            fireTableDataChanged();
        }

        ScenarioPlanner.Cell cell(int row, int column) {
            return row < 0 || row >= steps.size() || column < 1 ? null : rows.get(steps.get(row)).get(ScenarioForms.CHANGES.get(column - 1));
        }

        @Override public int getRowCount() { return steps.size(); }
        @Override public int getColumnCount() { return ScenarioForms.CHANGES.size() + 1; }
        @Override public String getColumnName(int column) { return column == 0 ? "Step" : ScenarioForms.change(ScenarioForms.CHANGES.get(column - 1)); }
        @Override public Object getValueAt(int row, int column) { return column == 0 ? steps.get(row) : cell(row, column); }
    }

    private final class CellRenderer extends DefaultTableCellRenderer {
        private final StatusPill pill = new StatusPill("", UiPalette.Tone.MUTED);

        CellRenderer() { pill.setOpaque(true); }

        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focus, int row, int column) {
            if (!(value instanceof ScenarioPlanner.Cell cell)) return super.getTableCellRendererComponent(table, "", selected, focus, row, column);
            pill.setFont(table.getFont());
            pill.setBackground(selected ? table.getSelectionBackground() : table.getBackground());
            ScenarioResult hit = worst.get(cell.key());
            boolean used = changes.contains(cell.change());
            pill.setText(hit != null ? ResultsView.verdict(hit.verdict()) : !used ? "Not used" : cell.on() ? "On" : "Off");
            pill.setTone(hit != null ? ResultsView.tone(hit.verdict()) : used && cell.on() ? UiPalette.Tone.INFO : UiPalette.Tone.MUTED);
            return pill;
        }
    }
}
