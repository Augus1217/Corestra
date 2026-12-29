package dev.nquangit.corestra.ui.flowise;

import dev.nquangit.corestra.ui.component.FormDialogs;

import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.util.List;

/**
 * The foldable "⚙ From flow settings" group at the end of a step's rule table. A click on its heading, or ← → on the
 * keyboard, folds it; {@link #toggleHeading()} serves Space and Enter. Each table remembers its own fold.
 */
final class SharedRows {
    private final JTable table;
    private final String key;
    private final Runnable refresh;
    private boolean folded;
    private boolean pressed;

    SharedRows(JTable table, String name, Runnable refresh) {
        this.table = table;
        this.key = "flowSettingsRows." + name;
        this.refresh = refresh;
        folded = "folded".equals(FormDialogs.read(key));
        bind("LEFT", () -> { if (!folded && inGroup(table.getSelectedRow())) fold(true); });
        bind("RIGHT", () -> { if (folded && heading(table.getSelectedRow())) fold(false); });
    }

    boolean folded() { return folded; }

    /** Adds the heading and, unless folded, {@code rows}; nothing without rows. */
    void add(DefaultTableModel model, List<RuleRowRenderer.Row> rows) {
        if (rows.isEmpty()) return;
        long skipped = rows.stream().filter(row -> !row.enabled()).count();
        model.addRow(new Object[]{RuleRowRenderer.Row.heading(rows.size(), folded, folded && skipped > 0 ? skipped + " skipped here" : null)});
        if (!folded) rows.forEach(row -> model.addRow(new Object[]{row}));
    }

    /** Folds or opens the group when its heading is the one selected row; false = another row is. */
    boolean toggleHeading() {
        if (table.getSelectedRowCount() != 1 || !heading(table.getSelectedRow())) return false;
        fold(!folded);
        return true;
    }

    boolean headingSelected() { return table.getSelectedRowCount() == 1 && heading(table.getSelectedRow()); }

    /** Takes a left click on the heading, with its drag and release, so it selects no row and never reaches "edit"; true = handled. */
    boolean mouse(MouseEvent event) {
        int id = event.getID();
        if (id == MouseEvent.MOUSE_PRESSED) {
            pressed = SwingUtilities.isLeftMouseButton(event) && heading(table.rowAtPoint(event.getPoint()));
            if (pressed) {
                table.requestFocusInWindow();
                fold(!folded);
            }
            return pressed;
        }
        return pressed && (id == MouseEvent.MOUSE_RELEASED || id == MouseEvent.MOUSE_CLICKED || id == MouseEvent.MOUSE_DRAGGED);
    }

    /** A selected rule of the step stays selected; for one that is hidden now the heading stands in. */
    private void fold(boolean fold) {
        int selected = table.getSelectedRow();
        folded = fold;
        FormDialogs.write(key, fold ? "folded" : "open");
        refresh.run();
        for (int row = 0; row <= selected && row < table.getRowCount(); row++) if (heading(row)) table.setRowSelectionInterval(row, row);
    }

    private boolean heading(int row) {
        return row >= 0 && row < table.getRowCount() && table.getValueAt(row, 0) instanceof RuleRowRenderer.Row shown && shown.header();
    }

    private boolean inGroup(int row) {
        return row >= 0 && row < table.getRowCount() && table.getValueAt(row, 0) instanceof RuleRowRenderer.Row shown && shown.shared();
    }

    private void bind(String stroke, Runnable action) {
        table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(stroke), "corestra.fold" + stroke);
        table.getActionMap().put("corestra.fold" + stroke, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { action.run(); }
        });
    }
}
