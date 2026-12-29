package dev.nquangit.corestra.ui.manual;

import dev.nquangit.corestra.http.diff.DiffIgnoreRules;
import dev.nquangit.corestra.http.diff.DiffIgnoreRules.Origin;
import dev.nquangit.corestra.http.diff.DiffIgnoreRules.Rule;
import dev.nquangit.corestra.http.diff.IgnoredEverywhere;
import dev.nquangit.corestra.http.diff.ResponseDiff;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.EmptyHint;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.RowActions;
import dev.nquangit.corestra.ui.component.SegmentedControl;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UndoSlot;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Ignore rules of a comparison: built-ins (read-only), the tool's own and those of every comparison, with hit counts when known. */
public final class ManualIgnoreRulesDialog {
    private ManualIgnoreRulesDialog() { }

    /** What the user left in the two lists. */
    public record Lists(List<Rule> own, List<Rule> everywhere) { }

    /** Editor for one list of rules, with its own title and note; returns the edited user rules, or empty when cancelled. */
    public static Optional<List<Rule>> show(Component parent, List<Rule> rules, int[] hits, String title, String note) {
        Model model = new Model(null);
        for (int i = 0; i < rules.size(); i++) model.rows.add(new Row(rules.get(i), rules.get(i).builtIn() ? Origin.BUILT_IN : Origin.HERE, hit(hits, i)));
        return show(parent, model, hits.length > 0, title, note) ? Optional.of(model.rules(Origin.HERE)) : Optional.empty();
    }

    /**
     * Editor for both lists of one comparison; a rule can be moved between them. Empty when cancelled.
     *
     * @param hits per rule of {@code rules}; an empty array when they are not counted
     * @param tool its name after "Only in", e.g. "Compare"; null = it has no list of its own
     */
    public static Optional<Lists> show(Component parent, DiffIgnoreRules rules, int[] hits, String tool, String title, String note) {
        Model model = new Model(tool == null ? "" : tool);
        for (int i = 0; i < rules.rules().size(); i++) model.rows.add(new Row(rules.rules().get(i), rules.origin(i), hit(hits, i)));
        String reach = "Everywhere = " + IgnoredEverywhere.REACH + ".";
        return show(parent, model, hits.length > 0, title, note + " " + reach)
                ? Optional.of(new Lists(model.rules(Origin.HERE), model.rules(Origin.EVERYWHERE))) : Optional.empty();
    }

    /**
     * Adds a rule to a list and offers Undo; a field no rule can name is said, not dropped.
     *
     * @param where the list in words, e.g. "Compare" or "every comparison"
     */
    public static void add(Component anchor, UndoSlot undo, Supplier<Rule> rule, String where, Supplier<List<Rule>> read, Consumer<List<Rule>> write) {
        try {
            Rule added = rule.get().validated();
            List<Rule> next = new ArrayList<>(read.get());
            if (next.contains(added)) { Toast.show(anchor, "Already ignored in " + where + ": " + added.pattern()); return; }
            next.add(added);
            write.accept(next);
            undo.offer(anchor, "Ignored in " + where + ": " + added.pattern(), () -> {
                List<Rule> without = new ArrayList<>(read.get());
                without.remove(added);
                write.accept(without);
            });
        } catch (RuntimeException failed) { Toast.error(anchor, "Not ignored: " + failed.getMessage()); }
    }

    /**
     * Lists what the ignore rules left out of a comparison; nothing can be changed here.
     *
     * @param notListed why nothing may be found although something was left out; null = no such reason
     */
    public static void showLeftOut(Component parent, String title, ResponseDiff.Result diff, String left, String right, String notListed) {
        DefaultTableModel model = new DefaultTableModel(new Object[]{"Field", left, right, "Ignored by"}, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
        if (diff.bodyBy() != null) model.addRow(new Object[]{"Body", diff.refSize() + " bytes", diff.otherSize() + " bytes", by(diff.bodyBy())});
        for (ResponseDiff.Field field : diff.fields()) if (field.ignored() && field.change() != ResponseDiff.Change.SAME)
            model.addRow(new Object[]{field.path(), field.ref() == null ? "—" : field.ref(), field.other() == null ? "—" : field.other(), by(field.by())});
        JTable table = EmptyHint.table(model, notListed != null ? notListed : diff.truncated() ? "Only the first " + ResponseDiff.MAX_FIELDS + " fields can be listed, and none of them is ignored." : "No field is ignored any more: the rules changed.");
        fullTextInTooltip(table);
        RowActions.on(table).copy("Copy field", row -> String.valueOf(model.getValueAt(row, 0)))
                .copyValue("Copy value of " + right, row -> String.valueOf(model.getValueAt(row, 2))).install();
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(760, 220));
        MessageDialogs.showMessageDialog(parent, scroll, title, JOptionPane.PLAIN_MESSAGE);
    }

    private static String by(Origin origin) {
        return switch (origin) { case BUILT_IN -> "Built-in"; case HERE -> "Only here"; case EVERYWHERE -> "Everywhere"; };
    }

    private static void fullTextInTooltip(JTable table) {
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable owner, Object value, boolean selected, boolean focus, int row, int column) {
                super.getTableCellRendererComponent(owner, value, selected, focus, row, column);
                setToolTipText(owner.getFontMetrics(owner.getFont()).stringWidth(String.valueOf(value)) + 8 < owner.getColumnModel().getColumn(column).getWidth() ? null : Tooltips.text(String.valueOf(value)));
                return this;
            }
        });
    }

    private static Integer hit(int[] hits, int rule) { return rule < hits.length ? (Integer) hits[rule] : null; }

    private static boolean show(Component parent, Model model, boolean counted, String title, String note) {
        model.counted = counted;
        JTable table = EmptyHint.table(model, "No rules.");
        actions(table, model).install();
        JPanel content = new JPanel(new BorderLayout(0, 4));
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(760, 220));
        content.add(scroll, BorderLayout.CENTER);
        content.add(new WrappedText("Right-click to add, duplicate" + (model.movable() ? ", move" : "") + " or remove; double-click to edit. Built-in rules cannot be changed. " + note), BorderLayout.SOUTH);
        return FormDialogs.showForm(parent, content, title);
    }

    /** Add, edit, duplicate, move, remove with Undo; rows are addressed by index: these tables have no sorter. */
    static RowActions actions(JTable table, Model model) {
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        fullTextInTooltip(table);
        for (int column = 0; column < table.getColumnCount(); column++) { // the pattern gets the room
            if (column == 1) { table.getColumnModel().getColumn(column).setPreferredWidth(600); continue; }
            int width = 24 + table.getFontMetrics(table.getFont()).stringWidth(column == 0 ? "Body regex" : column == 2 && model.movable() ? "Only in " + model.tool : model.getColumnName(column));
            table.getColumnModel().getColumn(column).setMinWidth(width);
            table.getColumnModel().getColumn(column).setPreferredWidth(width);
        }
        UndoSlot undo = new UndoSlot();
        Supplier<Row> selected = () -> table.getSelectedRow() < 0 ? null : model.rows.get(table.getSelectedRow());
        java.util.function.BooleanSupplier fixed = () -> selected.get() == null || selected.get().scope() == Origin.BUILT_IN;
        RowActions actions = RowActions.on(table)
                .add("Add rule…", () -> edit(table, null, model).ifPresent(model::add))
                .edit("Edit…", () -> { if (!fixed.getAsBoolean()) edit(table, selected.get(), model).ifPresent(row -> model.set(table.getSelectedRow(), row)); })
                .hiddenWhen(fixed)
                .item("Duplicate…", () -> edit(table, new Row(selected.get().rule(),
                        selected.get().scope() == Origin.BUILT_IN ? model.ownScope() : selected.get().scope(), null), model).ifPresent(model::add));
        if (model.movable()) actions.item("Ignore everywhere", () -> {
                    Row row = selected.get();
                    model.set(table.getSelectedRow(), new Row(row.rule(), row.scope() == Origin.HERE ? Origin.EVERYWHERE : Origin.HERE, row.hits()));
                })
                .shownAs(() -> !fixed.getAsBoolean() && selected.get().scope() == Origin.EVERYWHERE ? "Ignore only in " + model.tool : "Ignore everywhere")
                .hiddenWhen(fixed);
        return actions.remove(() -> {
                    if (fixed.getAsBoolean()) return;
                    int at = table.getSelectedRow();
                    Row row = selected.get();
                    model.remove(at);
                    undo.offer(table, "Removed ignore rule " + row.rule().pattern(), () -> model.insert(Math.min(at, model.rows.size()), row));
                })
                .undo(undo);
    }

    /** The edited row, or empty when cancelled. */
    static Optional<Row> edit(Component parent, Row current, Model model) {
        JComboBox<DiffIgnoreRules.Where> where = new JComboBox<>(DiffIgnoreRules.Where.values());
        JTextField pattern = new JTextField(40);
        if (current != null) { where.setSelectedItem(current.rule().where()); pattern.setText(current.rule().pattern()); }
        else { where.setSelectedItem(DiffIgnoreRules.Where.JSON_PATH); pattern.setText("$."); }
        SegmentedControl<Origin> scope = new SegmentedControl<Origin>().addSegment(Origin.HERE, "Only in " + model.tool, null)
                .addSegment(Origin.EVERYWHERE, "Everywhere", "Also in " + IgnoredEverywhere.REACH);
        scope.setSelected(current == null ? model.ownScope() : current.scope());
        JPanel form = new JPanel(new BorderLayout(4, 4));
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        row.add(new JLabel("Where")); row.add(where); row.add(new JLabel("Pattern")); row.add(pattern);
        form.add(row, BorderLayout.NORTH);
        form.add(new WrappedText("JSON key and Body regex are regular expressions; JSON path is exact ($.a.b, [*] for any element); "
                + "Header is a comma-separated list of names."), BorderLayout.CENTER);
        if (model.movable()) {
            JPanel ignored = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            ignored.add(new JLabel("Ignored")); ignored.add(scope);
            form.add(ignored, BorderLayout.SOUTH);
        }
        while (FormDialogs.showForm(parent, form, current == null ? "Add ignore rule" : "Edit ignore rule")) {
            try {
                return Optional.of(new Row(new Rule((DiffIgnoreRules.Where) where.getSelectedItem(), pattern.getText(), false).validated(), scope.getSelected(), null));
            } catch (RuntimeException invalid) {
                MessageDialogs.showMessageDialog(parent, invalid.getMessage(), "Ignore rule", JOptionPane.ERROR_MESSAGE);
            }
        }
        return Optional.empty();
    }

    /** One table line; {@code hits} null = not counted yet. */
    record Row(Rule rule, Origin scope, Integer hits) { }

    static class Model extends AbstractTableModel {
        final List<Row> rows = new ArrayList<>();
        /** The tool with its own list; "" = only the shared one is edited; null = only the tool's. */
        final String tool;
        boolean counted;

        Model(String tool) { this.tool = tool; }

        boolean movable() { return tool != null && !tool.isEmpty(); }
        Origin ownScope() { return "".equals(tool) ? Origin.EVERYWHERE : Origin.HERE; }
        List<Rule> rules(Origin scope) { return rows.stream().filter(row -> row.scope() == scope).map(Row::rule).toList(); }
        void add(Row row) { insert(rows.size(), row); }
        void insert(int at, Row row) { rows.add(at, row); fireTableRowsInserted(at, at); }
        void set(int at, Row row) { rows.set(at, row); fireTableRowsUpdated(at, at); }
        void remove(int at) { rows.remove(at); fireTableRowsDeleted(at, at); }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return counted ? 4 : 3; }
        @Override public String getColumnName(int column) { return new String[]{"Where", "Pattern", "Ignored", "Hits in this flow"}[column]; }
        @Override public Object getValueAt(int at, int column) {
            Row row = rows.get(at);
            return switch (column) {
                case 0 -> row.rule().where().toString();
                case 1 -> row.rule().pattern();
                case 2 -> switch (row.scope()) {
                    case BUILT_IN -> "Built-in";
                    case HERE -> movable() ? "Only in " + tool : "Project";
                    case EVERYWHERE -> "Everywhere";
                };
                default -> row.hits() == null ? "after save" : row.hits();
            };
        }
    }
}
