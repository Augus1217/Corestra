package dev.nquangit.corestra.ui.retry;

import dev.nquangit.corestra.http.answer.AnswerRules;
import dev.nquangit.corestra.http.retry.RetryCondition;
import dev.nquangit.corestra.ui.component.EmptyHint;
import dev.nquangit.corestra.ui.component.RowActions;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.UndoSlot;

import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Project › Answer rules: how the answers of each server are read. */
public final class AnswerRulesPage extends JPanel {
    public static final String NAME = "Answer rules";
    private final AnswerRules.Store store;
    private final DefaultTableModel model = new DefaultTableModel(new Object[]{"Host", "Path", "Accepted when", "Refused when", "Server's words"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JTable table = EmptyHint.table(model, "");
    { table.addMouseMotionListener(new java.awt.event.MouseAdapter() { // the whole text of a cut cell
        @Override public void mouseMoved(java.awt.event.MouseEvent event) {
            int row = table.rowAtPoint(event.getPoint()), column = table.columnAtPoint(event.getPoint());
            String text = row < 0 || column < 0 ? "" : String.valueOf(table.getValueAt(row, column));
            table.setToolTipText(text.isEmpty() || table.getFontMetrics(table.getFont()).stringWidth(text) + 12 < table.getColumnModel().getColumn(column).getWidth() ? null : dev.nquangit.corestra.ui.component.Tooltips.text(text));
        }
    }); }
    private final UndoSlot removed = new UndoSlot();
    /** What each row stands for: a rule, or null for a host read by status only. */
    private final List<AnswerRules.Rule> rows = new ArrayList<>();

    public AnswerRulesPage(AnswerRules.Store store) {
        super(new BorderLayout(0, 4));
        this.store = store;
        setName("answerRules");
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        RowActions actions = RowActions.on(table)
                .add("Add rule", () -> { if (AnswerRuleDialog.edit(this, store, null, "", 0, "")) reload(); })
                .edit(() -> { if (AnswerRuleDialog.edit(this, store, selected() == null ? new AnswerRules.Rule(host(), "", "", List.of(), List.of()) : selected(), "", 0, "")) reload(); })
                .remove("Delete", this::delete)
                .undo(removed)
                .install();
        add(actions.headerBar("Servers"), BorderLayout.NORTH);
        add(EmptyHint.wrap(table, "Without a rule the HTTP status decides: 2xx accepted, 4xx refused. Add a rule for a server that says “refused” in a 200 answer.",
                EmptyHint.action("+ Add rule", () -> { if (AnswerRuleDialog.edit(this, store, null, "", 0, "")) reload(); })), BorderLayout.CENTER);
        addHierarchyListener(event -> { if ((event.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing()) reload(); });
        reload();
    }

    void reload() {
        String chosen = table.getSelectedRow() < 0 || rows.isEmpty() ? null : id(table.convertRowIndexToModel(table.getSelectedRow()));
        TreeMap<String, AnswerRules.Rule> all = new TreeMap<>();
        store.byStatus().forEach(name -> all.put(name, new AnswerRules.Rule(name, "", "", List.of(), List.of())));
        store.rules().rules().forEach(rule -> all.put(rule.id(), rule));
        rows.clear(); model.setRowCount(0);
        all.values().forEach(rule -> {
            boolean status = rule.accepted().isEmpty() && rule.refused().isEmpty();
            rows.add(status ? null : rule);
            model.addRow(status ? new Object[]{rule.host(), "", "HTTP status only", "", ""} : new Object[]{rule.host(), rule.path(), words(rule.accepted()), words(rule.refused()), rule.message()});
        });
        for (int i = 0; i < model.getRowCount(); i++) if (id(i).equals(chosen)) { table.setRowSelectionInterval(i, i); break; }
    }

    /** One host can have a rule per path. */
    private String id(int row) { return rows.get(row) == null ? "status " + model.getValueAt(row, 0) : rows.get(row).id(); }
    private AnswerRules.Rule selected() { return rows.get(table.convertRowIndexToModel(table.getSelectedRow())); }
    private String host() { return String.valueOf(model.getValueAt(table.convertRowIndexToModel(table.getSelectedRow()), 0)); }

    private void delete() {
        AnswerRules.Rule rule = selected(); String host = host();
        try {
            if (rule == null) store.askAgain(host); else store.remove(rule);
            removed.offer(this, "Answers of " + (rule == null ? host : rule.id()) + " are read by status" + (rule == null ? ", and you may be asked again" : ""),
                    () -> { if (rule == null) store.keepByStatus(host); else store.put(rule); reload(); });
        } catch (RuntimeException failed) { Toast.error(this, "Not deleted: " + failed.getMessage()); }
        reload();
    }

    private static String words(List<RetryCondition> conditions) {
        return conditions.stream().filter(RetryCondition::enabled).collect(Collectors.groupingBy(RetryCondition::group, java.util.TreeMap::new, Collectors.mapping(condition -> condition.describe().replaceFirst("^json\\[(.+?)] ", "$1 ").replaceFirst(" ~ /\\^([A-Za-z0-9]+)/$", " starts with $1"), Collectors.joining(" and "))))
                .values().stream().collect(Collectors.joining(" or "));
    }
}
