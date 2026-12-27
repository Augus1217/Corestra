package dev.nquangit.corestra.ui.retry;

import dev.nquangit.corestra.flow.control.StepConditionOperator;
import dev.nquangit.corestra.http.answer.Answer;
import dev.nquangit.corestra.http.answer.AnswerRules;
import dev.nquangit.corestra.http.retry.RetryCondition;
import dev.nquangit.corestra.http.retry.RetryConditionSource;
import dev.nquangit.corestra.ui.component.ConditionGroups;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.JsonPathCompletion;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WidthTrackingPanel;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.util.List;

/** "What does this answer mean?": when a host's answers say accepted or refused, tried live on the answer it was opened on. */
public final class AnswerRuleDialog extends JPanel {
    private static final ConditionDraft EMPTY = new ConditionDraft(true, 1, RetryConditionSource.RESPONSE_JSON_PATH, "", StepConditionOperator.EQUALS, "", false, false);

    private final AnswerRules.Rule existing;
    private final String request, response;
    private final int status;
    private final JTextField host = new JTextField(24), path = new JTextField(24), message = new JTextField(24);
    private final ConditionGroups<ConditionDraft> accepted = groups("Any group is enough; all conditions of a group must match."),
            refused = groups("Any group is enough. In both lists, 401, 429, 3xx and 5xx count only when the group also names the status.");
    private final WrappedText reading = new WrappedText(" ", 560);
    private final Timer later = new Timer(200, event -> showReading());
    private int asked;
    private boolean deleted;

    AnswerRuleDialog(AnswerRules.Rule existing, String request, int status, String response) { this(existing, existing != null, request, status, response); }

    private AnswerRuleDialog(AnswerRules.Rule existing, boolean stored, String request, int status, String response) {
        this.existing = existing;
        this.request = request; this.status = status; this.response = response;
        setLayout(new BorderLayout());
        JPanel fields = new WidthTrackingPanel(null), result = new JPanel(new BorderLayout());
        fields.setLayout(new BoxLayout(fields, BoxLayout.Y_AXIS));
        host.setText(existing == null ? AnswerRules.host(request) : existing.host());
        path.setText(existing == null ? "" : existing.path());
        message.setText(existing == null ? "" : existing.message());
        accepted.setRows(drafts(existing == null ? List.of() : existing.accepted()));
        refused.setRows(drafts(existing == null ? List.of() : existing.refused()));
        String body = response.contains("\r\n\r\n") ? response.substring(response.indexOf("\r\n\r\n") + 4) : response;
        JsonPathCompletion.install(message, () -> body, () -> JsonPathCompletion.Dialect.values()[0]);
        fields.add(line("Host", host, "Requests to this host, whoever sends them"));
        fields.add(line("Path", path, existing == null ? "Regex the path must contain; empty = every path of the host"
                : "Regex the path must contain; empty = every path. Another host or path makes a second rule"));
        fields.add(section("Accepted when")); fields.add(accepted);
        fields.add(section("Refused when")); fields.add(refused);
        fields.add(line("Server's words", message, "JSON path of its message, e.g. error.message; shown with the answer. Optional"));
        result.add(section("This answer reads as"), BorderLayout.NORTH); result.add(reading, BorderLayout.CENTER);
        if (stored) {
            JButton delete = StyledButton.danger("Delete this rule");
            delete.addActionListener(event -> { deleted = true; SwingUtilities.getWindowAncestor(this).dispose(); });
            JPanel row = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 8));
            row.add(delete); fields.add(row);
        }
        for (Component child : fields.getComponents()) ((JComponent) child).setAlignmentX(LEFT_ALIGNMENT);
        reading.setEditable(false); reading.setOpaque(false);
        later.setRepeats(false);
        DocumentListener typed = new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { changed(); }
            @Override public void removeUpdate(DocumentEvent event) { changed(); }
            @Override public void changedUpdate(DocumentEvent event) { changed(); }
        };
        for (JTextField field : List.of(host, path, message)) field.getDocument().addDocumentListener(typed);
        accepted.addChangeListener(rows -> changed());
        refused.addChangeListener(rows -> changed());
        changed();
        JScrollPane scroll = new JScrollPane(fields);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        add(scroll, BorderLayout.CENTER);
        if (status > 0) add(result, BorderLayout.SOUTH); // below the scrolled part: how the answer reads is always in sight
    }

    /** One line per condition, room for the scroll bar and a second line of the reading. */
    @Override public Dimension getPreferredSize() {
        Dimension size = super.getPreferredSize();
        return new Dimension(Math.max(860, size.width + 20), Math.min(620, size.height + reading.getFontMetrics(reading.getFont()).getHeight()));
    }

    /**
     * Asks what an answer means and stores the rule.
     *
     * @return whether the rules changed
     */
    public static boolean ask(Component parent, AnswerRules.Store store, String request, int status, String response) {
        AnswerRules.Rule existing = store.rules().covering(AnswerRules.host(request), AnswerRules.path(request)).orElse(null);
        return edit(parent, store, existing, request, status, response);
    }

    /**
     * Edits {@code start}: a stored rule, a proposed one, or null for a new one.
     *
     * @param status 0 = there is no answer to try it on
     * @return whether the rules changed
     */
    static boolean edit(Component parent, AnswerRules.Store store, AnswerRules.Rule start, String request, int status, String response) {
        AnswerRules.Rule existing = start != null && store.rules().rules().contains(start) ? start : null;
        AnswerRuleDialog form = new AnswerRuleDialog(start, existing != null, request, status, response);
        boolean save = FormDialogs.showForm(parent, form, status > 0 ? "What does this answer mean?" : "How the answers of a server are read", "answers.rule", "Save rule");
        form.later.stop();
        try {
            if (form.deleted) {
                store.remove(existing);
                Toast.show(parent, UiPalette.Tone.INFO, "Answer rule for " + existing.id() + " deleted", "Undo", () -> store.put(existing));
                return true;
            }
            if (!save) return false;
            store.put(form.rule());
            store.askAgain(form.rule().host()); // a rule says more than "by status"
            return true;
        } catch (RuntimeException failed) {
            Toast.error(parent, "The answer rule was not saved: " + failed.getMessage());
            return false;
        }
    }

    /** @throws IllegalArgumentException when a condition is incomplete */
    AnswerRules.Rule rule() {
        return new AnswerRules.Rule(host.getText(), path.getText(), message.getText(), conditions("Accepted when", accepted), conditions("Refused when", refused));
    }

    private static List<RetryCondition> conditions(String where, ConditionGroups<ConditionDraft> groups) {
        try { return GlobalRetryPanel.conditions(groups.getRows().stream().filter(row -> !row.withGroup(1).equals(EMPTY)).toList()); }
        catch (IllegalArgumentException incomplete) { throw new IllegalArgumentException(where + ": " + incomplete.getMessage()); }
    }

    private String problem() {
        try { return rule().problem().orElse(null); } catch (IllegalArgumentException incomplete) { return incomplete.getMessage(); }
    }

    private void changed() {
        FormDialogs.blockOk(this, problem());
        later.start();
    }

    /** Reads the answer off the event thread: it may be large, and a regex may be slow. */
    private void showReading() {
        String problem = problem();
        int mine = ++asked;
        if (problem != null) { reading.setText(problem); return; }
        AnswerRules.Rule rule = rule();
        new SwingWorker<Answer, Void>() {
            @Override protected Answer doInBackground() { return AnswerRules.read(rule, request, status, response); }
            @Override protected void done() {
                if (mine != asked) return;
                try { reading.setText(get().shown() + " → " + switch (get().meaning()) {
                    case ACCEPTED -> "accepted"; case REFUSED -> "refused"; case SESSION_LOST -> "session lost"; case UNCLEAR -> "unclear: " + get().why(); default -> "no answer"; }); }
                catch (Exception failed) { reading.setText("Could not be read: " + (failed.getCause() == null ? failed : failed.getCause()).getMessage()); }
            }
        }.execute();
    }

    private static List<ConditionDraft> drafts(List<RetryCondition> conditions) { return conditions.isEmpty() ? List.of(EMPTY) : conditions.stream().map(ConditionDraft::of).toList(); }

    private static ConditionGroups<ConditionDraft> groups(String caption) {
        return new ConditionGroups<ConditionDraft>(ConditionDraft::group, ConditionDraft::withGroup, RetryConditionEditor::new, () -> EMPTY).caption(caption).maxGroups(RetryCondition.MAX_GROUP);
    }

    private static JComponent line(String name, JTextField field, String hint) {
        JPanel line = new JPanel(new BorderLayout(8, 1));
        JLabel label = new JLabel(name), help = new JLabel(hint);
        label.setLabelFor(field);
        label.setPreferredSize(new Dimension(Math.max(104, label.getPreferredSize().width), label.getPreferredSize().height));
        help.setForeground(UiPalette.muted());
        help.setBorder(BorderFactory.createEmptyBorder(0, 112, 0, 0));
        line.add(label, BorderLayout.WEST); line.add(field, BorderLayout.CENTER); line.add(help, BorderLayout.SOUTH);
        line.setBorder(BorderFactory.createEmptyBorder(4, 0, 4, 0));
        line.setMaximumSize(new Dimension(Integer.MAX_VALUE, line.getPreferredSize().height));
        return line;
    }

    private static JComponent section(String name) {
        JLabel label = new JLabel(name);
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        label.setBorder(BorderFactory.createEmptyBorder(8, 0, 2, 0));
        return label;
    }
}
