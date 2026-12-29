package dev.nquangit.corestra.ui.component;

import dev.nquangit.corestra.http.diff.DiffIgnoreRules;
import dev.nquangit.corestra.http.diff.ResponseDiff;

import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.font.TextAttribute;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** What differs between two responses, one line each; ignored lines are struck through. */
public final class ResponseDiffTable extends JPanel {
    private final String reference, shown;
    private final LineModel model;
    private final JTable table;

    /** @param reference name of the response the other one is compared with, e.g. "Owner" */
    public ResponseDiffTable(String reference, String shown) {
        super(new BorderLayout());
        this.reference = reference; this.shown = shown;
        model = new LineModel();
        table = EmptyHint.table(model, "No differences.");
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setDefaultRenderer(Object.class, new LineRenderer());
        add(new JScrollPane(table), BorderLayout.CENTER);
    }

    /** null = nothing to show. */
    public void show(ResponseDiff.Result diff) { show(diff, false); }
    /** @param onlyIgnored list only what the ignore rules leave out */
    public void show(ResponseDiff.Result diff, boolean onlyIgnored) {
        model.set(diff == null ? List.of() : lines(diff).stream().filter(line -> !onlyIgnored || line.ignored()).toList());
    }

    /** For row actions. */
    public JTable table() { return table; }

    /** Makes the rule that would ignore the selected line; null when none is selected, it is ignored already, or no rule can. */
    public Supplier<DiffIgnoreRules.Rule> selectedRule() {
        int row = table.getSelectedRow();
        Line line = row < 0 ? null : model.lines.get(table.convertRowIndexToModel(row));
        return line == null || line.ignored() ? null : line.rule();
    }

    /** Table lines: status, body (non-JSON), then changed JSON leaves and headers; unchanged ones are left out. */
    List<Line> lines(ResponseDiff.Result d) {
        List<Line> out = new ArrayList<>();
        if (d.refStatus() != d.otherStatus()) out.add(new Line("Status", "", String.valueOf(d.refStatus()), String.valueOf(d.otherStatus()), "changed", null, null));
        if (!d.json() && !d.bodiesIdentical()) out.add(new Line("Body", "sha256 " + d.refHash() + " → " + d.otherHash(),
                d.refSize() + " bytes", d.otherSize() + " bytes", "changed", d.bodyBy(), null));
        for (ResponseDiff.Field f : d.fields()) {
            if (f.change() != ResponseDiff.Change.SAME) out.add(new Line("JSON", f.path(), f.ref(), f.other(), change(f.change()), f.by(), () -> DiffIgnoreRules.forPath(f.path())));
        }
        for (ResponseDiff.HeaderRow h : d.headers()) {
            if (h.change() != ResponseDiff.Change.SAME) out.add(new Line("Header", h.name(), h.ref(), h.other(), change(h.change()), h.by(),
                    () -> new DiffIgnoreRules.Rule(DiffIgnoreRules.Where.HEADER, h.name(), false)));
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

    /** One table line; {@code by} = whose rule ignores it (struck through), null = counted; {@code rule} = the rule that would, null when none can. */
    record Line(String where, String name, String owner, String shown, String change, DiffIgnoreRules.Origin by, Supplier<DiffIgnoreRules.Rule> rule) {
        boolean ignored() { return by != null; }
        private boolean sameText(Line other) {
            return where.equals(other.where) && name.equals(other.name) && Objects.equals(owner, other.owner)
                    && Objects.equals(shown, other.shown) && change.equals(other.change) && by == other.by;
        }
    }

    private final class LineModel extends AbstractTableModel {
        private final String[] columns = {"Where", "Field", reference, shown, "Change"};
        private List<Line> lines = List.of();

        void set(List<Line> lines) {
            boolean sameRows = lines.size() == this.lines.size(), same = sameRows;
            for (int i = 0; same && i < lines.size(); i++) same = lines.get(i).sameText(this.lines.get(i));
            if (same) return; // a refresh keeps the scroll position
            this.lines = lines;
            if (sameRows && !lines.isEmpty()) fireTableRowsUpdated(0, lines.size() - 1); else fireTableDataChanged(); // the selection stays when only the marks changed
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
                default -> !line.ignored() ? line.change() : line.by() == DiffIgnoreRules.Origin.EVERYWHERE ? "ignored everywhere" : line.change() + " (ignored)";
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
