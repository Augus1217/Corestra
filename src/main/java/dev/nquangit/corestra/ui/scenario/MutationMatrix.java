package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.ui.component.EmptyHint;
import dev.nquangit.corestra.ui.component.FocusRing;
import dev.nquangit.corestra.ui.component.StatusPill;
import dev.nquangit.corestra.ui.component.UiPalette;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.ActionEvent;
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
    private final JTable table = EmptyHint.table(model, "Choose the flow to test first: its steps are listed here.");
    private Set<Scenario.Change> changes = Set.of();
    private Map<String, ScenarioResult> worst = Map.of();

    private final Consumer<String> toggle;
    private final IntConsumer open;

    /** @param toggle switches one cell; @param open shows result number n */
    MutationMatrix(Consumer<String> toggle, IntConsumer open) {
        super(new BorderLayout());
        this.toggle = toggle;
        this.open = open;
        sizeTable();
        table.addPropertyChangeListener("font", event -> sizeTable());
        table.setCellSelectionEnabled(true);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setToolTipText("Click a cell to switch it on or off. After a run a click opens its result; right-click still switches it. With the keyboard: Space switches the cell, Enter opens its result.");
        table.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                act(table.rowAtPoint(event.getPoint()), table.columnAtPoint(event.getPoint()), !SwingUtilities.isRightMouseButton(event));
            }
        });
        key("SPACE", false);
        key("ENTER", true);
        for (int i = 1; i < table.getColumnCount(); i++) table.getColumnModel().getColumn(i).setCellRenderer(new CellRenderer());
        table.getColumnModel().getColumn(0).setPreferredWidth(240);
        JScrollPane pane = new JScrollPane(table);
        pane.setBorder(BorderFactory.createEmptyBorder());
        add(pane, BorderLayout.CENTER);
    }

    /** No heading is cut: below these widths the table scrolls sideways. */
    private void sizeTable() {
        table.setRowHeight(table.getFontMetrics(table.getFont()).getHeight() + 12);
        java.awt.FontMetrics metrics = table.getFontMetrics(table.getTableHeader().getFont());
        for (int i = 1; i < table.getColumnCount(); i++) table.getColumnModel().getColumn(i).setMinWidth(metrics.stringWidth(table.getColumnName(i)) + 16);
    }

    /** Opens the result of the cell when there is one and {@code result} asks for it, else switches the cell. */
    private void act(int row, int column, boolean result) {
        ScenarioPlanner.Cell cell = model.cell(row, column);
        if (cell == null) return;
        ScenarioResult hit = worst.get(cell.key());
        if (hit != null && result) open.accept(hit.number()); else toggle.accept(cell.key());
    }

    private void key(String key, boolean result) {
        table.getInputMap().put(KeyStroke.getKeyStroke(key), "corestra.cell" + key);
        table.getActionMap().put("corestra.cell" + key, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { act(table.getSelectedRow(), table.getSelectedColumn(), result); }
        });
    }

    void show(List<ScenarioPlanner.Cell> cells, List<Scenario.Change> used) {
        changes = Set.copyOf(used);
        int row = table.getSelectedRow(), column = table.getSelectedColumn();
        model.set(cells);
        if (row >= 0 && row < table.getRowCount() && column >= 0) { // the next key acts on the same cell; the view stays where it is
            table.setRowSelectionInterval(row, row);
            table.setColumnSelectionInterval(column, column);
        }
    }

    void results(List<ScenarioResult> rows) {
        Map<String, ScenarioResult> next = new HashMap<>();
        for (ScenarioResult row : rows) if (!row.cell().isBlank()) next.merge(row.cell(), row, (a, b) -> b.verdict().ordinal() < a.verdict().ordinal() ? b : a);
        worst = next;
        table.repaint();
    }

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
        private boolean focused;
        private final StatusPill pill = new StatusPill("", UiPalette.Tone.MUTED) {
            @Override public void paint(Graphics g) { super.paint(g); ring(g, this); }
        };

        CellRenderer() { pill.setOpaque(true); }

        @Override public void paint(Graphics g) { super.paint(g); ring(g, this); }
        private void ring(Graphics g, Component cell) {
            if (focused) FocusRing.paint((Graphics2D) g, 0, 0, cell.getWidth(), cell.getHeight(), 6);
        }

        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focus, int row, int column) {
            focused = focus;
            if (!(value instanceof ScenarioPlanner.Cell cell)) return super.getTableCellRendererComponent(table, "", selected, false, row, column);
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
