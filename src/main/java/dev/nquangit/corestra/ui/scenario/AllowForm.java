package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.scenario.ScenarioRun;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.awt.Component;
import java.util.List;
import java.util.stream.Collectors;

/** Asks why a finding is right for this app. */
final class AllowForm {
    private AllowForm() { }

    /** The reason, blank when none was typed; null = cancelled. */
    static String ask(Component parent, List<ScenarioResult> rows) {
        JTextField reason = new JTextField(40);
        return FormDialogs.showForm(parent, form(rows, reason), "Allowed here", "scenario.allow", rows.size() == 1 ? "Allow" : "Allow " + rows.size() + " findings") ? reason.getText().strip() : null;
    }

    static JComponent form(List<ScenarioResult> rows, JTextField reason) {
        JPanel form = new JPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        WrappedText found = new WrappedText(rows.stream().limit(5).map(row -> ScenarioRun.label(row) + "\n" + row.reasons().getFirst()).collect(Collectors.joining("\n\n"))
                + (rows.size() > 5 ? "\n\n… and " + (rows.size() - 5) + " more" : ""), 460);
        JLabel why = new JLabel("Why this is right for this app (optional)");
        why.setLabelFor(reason);
        WrappedText then = new WrappedText("In this test, the same finding is OK from now on, marked as allowed. Anything else this case finds, or another change of a value, is reported as before.", 460);
        then.setForeground(UiPalette.muted());
        for (JComponent part : List.of(found, why, reason, then)) { part.setAlignmentX(Component.LEFT_ALIGNMENT); form.add(part); form.add(javax.swing.Box.createVerticalStrut(8)); }
        reason.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, reason.getPreferredSize().height));
        return form;
    }
}
