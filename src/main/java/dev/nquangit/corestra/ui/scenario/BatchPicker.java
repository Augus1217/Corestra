package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.ScenarioFolder;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Which scenarios to test one after another. Those that are not ready are listed too, with the reason. */
final class BatchPicker extends JPanel {
    /** @param limit the scenario stops at this many requests */
    record Candidate(ScenarioFolder.Entry entry, ScenarioPlanner.Estimate estimate, int limit) {
        boolean ready() { return estimate.problems().isEmpty(); }
        boolean cutShort() { return ready() && estimate.requests() > limit; }
    }

    private final Map<Candidate, JCheckBox> boxes = new LinkedHashMap<>();
    private final JLabel total = new JLabel();

    BatchPicker(List<Candidate> candidates) {
        super(new BorderLayout(0, 8));
        JPanel rows = new JPanel(new GridBagLayout());
        String group = null;
        int y = 0;
        for (Candidate candidate : candidates) {
            String next = ScenarioLibrary.group(candidate.entry());
            if (!next.equals(group)) {
                JLabel heading = new JLabel(group = next);
                heading.setFont(heading.getFont().deriveFont(Font.BOLD));
                rows.add(heading, new GridBagConstraints(0, y++, 2, 1, 1, 0, GridBagConstraints.WEST, GridBagConstraints.NONE, new Insets(8, 4, 2, 4), 0, 0));
            }
            JCheckBox box = new JCheckBox(candidate.entry().scenario().name(), candidate.ready());
            box.setEnabled(candidate.ready());
            box.addActionListener(event -> count());
            String about = candidate.ready() ? cases(candidate.estimate().cases()) + ", about " + candidate.estimate().requests() + " requests" + (candidate.cutShort() ? ", but it stops after " + candidate.limit() : "") : candidate.estimate().problems().getFirst();
            JLabel detail = new JLabel(about);
            detail.setForeground(candidate.ready() && !candidate.cutShort() ? UiPalette.muted() : UiPalette.Tone.WARN.foreground());
            detail.setToolTipText(Tooltips.text(String.join("\n", candidate.estimate().problems())));
            detail.setMinimumSize(new Dimension(0, detail.getPreferredSize().height));
            rows.add(box, new GridBagConstraints(0, y, 1, 1, 0, 0, GridBagConstraints.WEST, GridBagConstraints.NONE, new Insets(1, 4, 1, 12), 0, 0));
            rows.add(detail, new GridBagConstraints(1, y++, 1, 1, 1, 0, GridBagConstraints.WEST, GridBagConstraints.HORIZONTAL, new Insets(1, 0, 1, 4), 0, 0));
            boxes.put(candidate, box);
        }
        JPanel top = new FitWidthPanel();
        top.setLayout(new BorderLayout());
        top.add(rows, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(top);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setPreferredSize(new Dimension(620, Math.min(420, rows.getPreferredSize().height + 12)));
        add(scroll, BorderLayout.CENTER);
        add(total, BorderLayout.SOUTH);
        count();
    }

    List<ScenarioFolder.Entry> chosen() {
        List<ScenarioFolder.Entry> chosen = new ArrayList<>();
        boxes.forEach((candidate, box) -> { if (box.isSelected()) chosen.add(candidate.entry()); });
        return chosen;
    }

    private void count() {
        long requests = boxes.entrySet().stream().filter(each -> each.getValue().isSelected()).mapToLong(each -> Math.min(each.getKey().estimate().requests(), each.getKey().limit())).sum();
        int chosen = chosen().size();
        total.setText(chosen == 0 ? "Nothing chosen." : chosen + (chosen == 1 ? " scenario" : " scenarios, one after another") + ", about " + requests + " requests. Stop ends all of them.");
    }

    private static String cases(long count) { return count + (count == 1 ? " case" : " cases"); }

    /** Empty when cancelled or nothing was chosen. */
    static List<ScenarioFolder.Entry> ask(Component parent, List<Candidate> candidates) {
        BatchPicker picker = new BatchPicker(candidates);
        return FormDialogs.showForm(parent, picker, "Test several scenarios", "scenario.batch") ? picker.chosen() : List.of();
    }
}
