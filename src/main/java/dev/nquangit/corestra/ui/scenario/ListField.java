package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.LiveList;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.Tooltips;

import javax.swing.JButton;
import javax.swing.JPanel;
import java.awt.FlowLayout;
import java.util.function.Consumer;

/**
 * A list in a narrow row: a short one is typed in place, a long one or one that a function gives is a button that says what it is.
 * “List…” opens the whole control ({@link ListBox}).
 */
final class ListField extends JPanel {
    /** A list longer than this is not read in one line any more. */
    private static final int SHORT = 120;

    final ValuesField field;
    private final JButton open = StyledButton.neutral("List…");
    private final String name;
    private final ListBox.Source source;
    private final Consumer<String> save;
    private String text = "";

    /** @param save called with a list set in the dialog; what is typed in {@link #field} is read by its owner */
    ListField(String name, ValuesField field, ListBox.Source source, Consumer<String> save) {
        super(new FlowLayout(FlowLayout.LEADING, 4, 0));
        this.name = name; this.field = field; this.source = source; this.save = save;
        setOpaque(false);
        add(field);
        add(open);
        open.addActionListener(event -> edit());
        field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent event) { typed(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent event) { typed(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent event) { typed(); }
        });
    }

    /** Shows a list; the long text of a long one is not laid out in the one-line field. */
    void show(String list, Consumer<String> fill) {
        text = list;
        boolean typed = inPlace(list);
        fill.accept(typed ? list : "");
        text = list;
        field.setVisible(typed);
        open.setText(typed ? "List…" : states(list) + " ▾");
        open.setToolTipText(typed ? "All values, a file, or a function that gives them" : Tooltips.text(list.length() > 300 ? list.substring(0, 300) + "…" : list));
        open.getAccessibleContext().setAccessibleName(name + ": " + (typed ? "edit the list" : states(list)));
        revalidate();
    }

    String text() { return text; }
    static boolean inPlace(String list) { return list.length() <= SHORT && LiveList.of(list) == null; }
    /** "38 values", "list_orders.ids as other", or what is wrong with it. */
    static String states(String list) {
        LiveList live = LiveList.of(list);
        if (live == null) { String says = ScenarioPlanner.valuesHint(list); return says.isEmpty() ? "Values" : says; } // {{…}} in it: nobody can count them yet
        return live.shown() + live.as().as() + (live.limit() > 0 ? ", at most " + live.limit() : "");
    }

    @Override public void setEnabled(boolean enabled) { super.setEnabled(enabled); field.setEnabled(enabled); open.setEnabled(enabled); }

    private void typed() { if (field.isVisible()) text = field.getText(); }

    private void edit() {
        ListBox box = new ListBox(text, source, () -> 1);
        while (FormDialogs.showForm(this, box, "Values of " + name, "scenario.values", "Use these values")) {
            if (box.problem().isEmpty()) { save.accept(box.getText()); return; }
            MessageDialogs.showMessageDialog(this, box.problem(), "Values of " + name, javax.swing.JOptionPane.WARNING_MESSAGE);
        }
    }
}
