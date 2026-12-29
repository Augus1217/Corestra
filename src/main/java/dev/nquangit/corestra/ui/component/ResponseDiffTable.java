package dev.nquangit.corestra.ui.component;

import dev.nquangit.corestra.http.diff.ResponseDiff;

import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.font.TextAttribute;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** What differs between two responses, one line each; ignored lines are struck through. */
public final class ResponseDiffTable extends JPanel {
    private final String reference, shown;
    private final LineModel model;

    /** @param reference name of the response the other one is compared with, e.g. "Owner" */
    public ResponseDiffTable(String reference, String shown) {
        super(new BorderLayout());
        this.reference = reference; this.shown = shown;
        model = new LineModel();
        JTable table = EmptyHint.table(model, "No differences.");
        table.setDefaultRenderer(Object.class, new LineRenderer());
        add(new JScrollPane(table), BorderLayout.CENTER);
    }

    /** null = nothing to show. */
    public void show(ResponseDiff.Result diff) { model.set(diff == null ? List.of() : lines(diff)); }

    /** Table lines: status, body (non-JSON), then changed JSON leaves and headers; unchanged ones are left out. */
    List<Line> lines(ResponseDiff.Result d) {
        List<Line> out = new ArrayList<>();
        if (d.refStatus() != d.otherStatus()) out.add(new Line("Status", "", String.valueOf(d.refStatus()), String.valueOf(d.otherStatus()), "changed", false));
        if (!d.json() && !d.bodiesIdentical()) out.add(new Line("Body", "sha256 " + d.refHash() + " → " + d.otherHash(),
                d.refSize() + " bytes", d.otherSize() + " bytes", "changed", false));
        for (ResponseDiff.Field f : d.fields()) {
            if (f.change() != ResponseDiff.Change.SAME) out.add(new Line("JSON", f.path(), f.ref(), f.other(), change(f.change()), f.ignored()));
        }
        for (ResponseDiff.HeaderRow h : d.headers()) {
            if (h.change() != ResponseDiff.Change.SAME) out.add(new Line("Header", h.name(), h.ref(), h.other(), change(h.change()), h.ignored()));
        }
        return out;
    }

    private String change(ResponseDiff.Change change) {
        return switch (change) {
            case ADDED -> "only here";
            case REMOVED -> "only " + reference.toLowerCase(java.util.Locale.ROOT);
            case CHANGED -> "changed";
            case SAME -> "same";
        };
    }

    /** One table line; {@code ignored} lines are struck through. */
    record Line(String where, String name, String owner, String shown, String change, boolean ignored) { }

    private final class LineModel extends AbstractTableModel {
        private final String[] columns = {"Where", "Field", reference, shown, "Change"};
        private List<Line> lines = List.of();

        void set(List<Line> lines) {
            if (lines.equals(this.lines)) return; // a refresh keeps the scroll position
            this.lines = lines;
            fireTableDataChanged();
        }
        boolean ignored(int row) { return lines.get(row).ignored(); }
        @Override public int getRowCount() { return lines.size(); }
        @Override public int getColumnCount() { return columns.length; }
        @Override public String getColumnName(int column) { return columns[column]; }
        @Override public Object getValueAt(int row, int column) {
            Line line = lines.get(row);
            return switch (column) {
                case 0 -> line.where();
                case 1 -> line.name();
                case 2 -> line.owner();
                case 3 -> line.shown();
                default -> line.ignored() ? line.change() + " (ignored)" : line.change();
            };
        }
    }

    private final class LineRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focus, int row, int column) {
            super.getTableCellRendererComponent(table, value == null ? "—" : value, selected, focus, row, column);
            boolean grey = model.ignored(table.convertRowIndexToModel(row));
            setFont(grey ? table.getFont().deriveFont(Map.of(TextAttribute.STRIKETHROUGH, TextAttribute.STRIKETHROUGH_ON)) : table.getFont());
            if (!selected) setForeground(grey ? UiPalette.muted() : table.getForeground());
            setToolTipText(Tooltips.text(value == null ? null : value.toString()));
            return this;
        }
    }
}
