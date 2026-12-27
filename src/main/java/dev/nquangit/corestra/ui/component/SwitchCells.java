package dev.nquangit.corestra.ui.component;

import javax.swing.DefaultCellEditor;
import javax.swing.JCheckBox;
import javax.swing.JTable;
import javax.swing.SwingConstants;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ListSelectionEvent;
import javax.swing.event.TableColumnModelEvent;
import javax.swing.event.TableColumnModelListener;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;
import java.awt.Component;
import java.beans.PropertyChangeListener;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;

/**
 * Boolean table columns that say whether a row is on ("On", "Enabled", "Active") paint a {@link SwitchBox};
 * every other Boolean column (pick columns such as "Add", "Use", "Negate") keeps the check box. Decided per cell from the
 * column name, so models that change their columns later stay right. Such a column is never narrower than its switch,
 * whatever width a screen gives it: the switch grows with Burp's font, a width in pixels does not.
 */
public final class SwitchCells {
    private static final String INSTALLED = "corestra.switchCells";
    private static final Set<String> SWITCH_COLUMNS = Set.of("on", "enabled", "active", "enable", "apply on live target");

    private SwitchCells() {
    }

    public static void install(JTable table) {
        if (table.getClientProperty(INSTALLED) != null) return;
        table.putClientProperty(INSTALLED, Boolean.TRUE);
        TableCellRenderer fallback = table.getDefaultRenderer(Boolean.class);
        SwitchBox box = new SwitchBox();
        box.setHorizontalAlignment(SwingConstants.CENTER);
        box.setOpaque(true);
        table.setDefaultRenderer(Boolean.class, (t, value, selected, focus, row, column) -> {
            if (!isSwitchColumn(t, column)) return fallback.getTableCellRendererComponent(t, value, selected, focus, row, column);
            box.setFont(t.getFont());
            box.setSelected(Boolean.TRUE.equals(value));
            box.setEnabled(t.isEnabled());
            box.setBackground(StatusPill.Renderer.rowBackground(t, row, selected));
            return box;
        });
        // The editor shows between press and release: without its own switch the cell flashed a check box.
        SwitchBox editorSwitch = new SwitchBox();
        JCheckBox editorCheck = new JCheckBox();
        editorCheck.setModel(editorSwitch.getModel()); // one value and one "stop editing", two looks
        for (JCheckBox editor : new JCheckBox[]{editorSwitch, editorCheck}) {
            editor.setHorizontalAlignment(SwingConstants.CENTER);
            editor.setOpaque(true);
        }
        table.setDefaultEditor(Boolean.class, new DefaultCellEditor(editorSwitch) {
            @Override public Component getTableCellEditorComponent(JTable t, Object value, boolean selected, int row, int column) {
                super.getTableCellEditorComponent(t, value, selected, row, column);
                JCheckBox editor = isSwitchColumn(t, column) ? editorSwitch : editorCheck;
                if (editor == editorCheck) editor.updateUI(); // the table only refreshes the switch on a theme change
                editor.setFont(t.getFont());
                editor.setBackground(StatusPill.Renderer.rowBackground(t, row, t.isRowSelected(row)));
                return editor;
            }
        });
        keepRoom(table);
    }

    private static void keepRoom(JTable table) {
        PropertyChangeListener resized = event -> {
            if ("maxWidth".equals(event.getPropertyName()) || "minWidth".equals(event.getPropertyName())) fit(table);
        };
        TableColumnModelListener added = new TableColumnModelListener() {
            @Override public void columnAdded(TableColumnModelEvent event) {
                table.getColumnModel().getColumn(event.getToIndex()).addPropertyChangeListener(resized);
                fit(table);
            }
            @Override public void columnRemoved(TableColumnModelEvent event) { }
            @Override public void columnMoved(TableColumnModelEvent event) { }
            @Override public void columnMarginChanged(ChangeEvent event) { }
            @Override public void columnSelectionChanged(ListSelectionEvent event) { }
        };
        table.getColumnModel().addColumnModelListener(added);
        for (TableColumn column : Collections.list(table.getColumnModel().getColumns())) column.addPropertyChangeListener(resized);
        table.addPropertyChangeListener("font", event -> fit(table));
        fit(table);
    }

    private static void fit(JTable table) {
        int room = SwitchBox.width(table.getFont());
        for (int i = 0; i < table.getColumnCount(); i++) {
            TableColumn column = table.getColumnModel().getColumn(i);
            if (table.getColumnClass(i) != Boolean.class || !isSwitchColumn(table, i)) continue;
            if (column.getMaxWidth() < room) column.setMaxWidth(room);
            if (column.getMinWidth() < room) column.setMinWidth(room);
        }
    }

    static boolean isSwitchColumn(JTable table, int column) {
        String name = table.getColumnName(column);
        return name != null && SWITCH_COLUMNS.contains(name.strip().toLowerCase(Locale.ROOT));
    }
}
