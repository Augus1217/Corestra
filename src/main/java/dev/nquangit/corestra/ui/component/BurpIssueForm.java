package dev.nquangit.corestra.ui.component;

import burp.api.montoya.scanner.audit.issues.AuditIssueConfidence;
import burp.api.montoya.scanner.audit.issues.AuditIssueSeverity;

import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.awt.GridLayout;
import java.util.Optional;

/** Asks for the name, severity and confidence of a Burp issue a person creates from a result. */
public record BurpIssueForm(String name, AuditIssueSeverity severity, AuditIssueConfidence confidence) {
    /** Shows the form filled in with {@code suggested}; empty when cancelled. */
    public static Optional<BurpIssueForm> ask(JComponent owner, BurpIssueForm suggested) {
        JTextField name = new JTextField(suggested.name, 40);
        JComboBox<AuditIssueSeverity> severity = EnumLabels.combo(
                AuditIssueSeverity.HIGH, AuditIssueSeverity.MEDIUM, AuditIssueSeverity.LOW, AuditIssueSeverity.INFORMATION);
        severity.setSelectedItem(suggested.severity);
        JComboBox<AuditIssueConfidence> confidence = EnumLabels.combo(AuditIssueConfidence.values());
        confidence.setSelectedItem(suggested.confidence);
        JPanel form = new JPanel(new GridLayout(0, 2, 6, 6));
        form.add(new JLabel("Name"));
        form.add(name);
        form.add(new JLabel("Severity"));
        form.add(severity);
        form.add(new JLabel("Confidence"));
        form.add(confidence);
        if (!FormDialogs.showForm(owner, form, "Create Burp issue")) return Optional.empty();
        return Optional.of(new BurpIssueForm(name.getText().isBlank() ? suggested.name : name.getText().strip(),
                (AuditIssueSeverity) severity.getSelectedItem(), (AuditIssueConfidence) confidence.getSelectedItem()));
    }
}
