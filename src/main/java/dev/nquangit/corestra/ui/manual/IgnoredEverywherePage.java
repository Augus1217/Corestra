package dev.nquangit.corestra.ui.manual;

import dev.nquangit.corestra.http.diff.DiffIgnoreRules;
import dev.nquangit.corestra.http.diff.IgnoredEverywhere;
import dev.nquangit.corestra.ui.component.EmptyHint;
import dev.nquangit.corestra.ui.component.RowActions;
import dev.nquangit.corestra.ui.component.Toast;

import javax.swing.JPanel;
import javax.swing.JTable;
import java.awt.BorderLayout;
import java.util.List;

/** Project › Ignored fields: the rules every comparison leaves out, saved as they are edited. */
public final class IgnoredEverywherePage extends JPanel {
    public static final String NAME = "Ignored fields";
    public static final String DESCRIPTION = "Fields left out of every comparison, such as a server time or a request id: "
            + IgnoredEverywhere.REACH + ". Each of them says how many fields it left out. Requests, extraction and Access verdicts do not read this list.";

    private final IgnoredEverywhere store;
    private final ManualIgnoreRulesDialog.Model model = new ManualIgnoreRulesDialog.Model("") {
        @Override public int getColumnCount() { return 2; } // every rule here is ignored everywhere
    };
    private final JTable table = EmptyHint.table(model, "");
    private boolean filling;

    public IgnoredEverywherePage(IgnoredEverywhere store) {
        super(new BorderLayout(0, 4));
        this.store = store;
        setName("ignoredEverywhere");
        add(ManualIgnoreRulesDialog.actions(table, model).install().headerBar("Ignored in every comparison"), BorderLayout.NORTH);
        add(EmptyHint.wrap(table, "Nothing is ignored everywhere. Right-click a changed field in a comparison and choose “Ignore everywhere”, or add a rule here.",
                EmptyHint.action("+ Add rule", () -> ManualIgnoreRulesDialog.edit(table, null, model).ifPresent(model::add))), BorderLayout.CENTER);
        model.addTableModelListener(event -> { if (!filling) save(); });
        store.onChange(this::reload);
        reload();
    }

    private void save() {
        try { store.save(model.rules(DiffIgnoreRules.Origin.EVERYWHERE)); }
        catch (RuntimeException failed) {
            Toast.error(this, "Not saved: " + failed.getMessage());
        }
        javax.swing.SwingUtilities.invokeLater(this::reload); // a rule entered twice is stored once
    }

    private void reload() {
        List<DiffIgnoreRules.Rule> rules = store.rules();
        if (rules.equals(model.rules(DiffIgnoreRules.Origin.EVERYWHERE))) return; // the edit made here
        filling = true;
        try {
            model.rows.clear();
            rules.forEach(rule -> model.rows.add(new ManualIgnoreRulesDialog.Row(rule, DiffIgnoreRules.Origin.EVERYWHERE, null)));
            model.fireTableDataChanged();
        } finally { filling = false; }
    }
}
