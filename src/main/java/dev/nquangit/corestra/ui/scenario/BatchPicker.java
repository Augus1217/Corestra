package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.ScenarioFolder;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.ui.component.FilterField;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.ShrinkingGridBagLayout;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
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
    private final Map<Candidate, JLabel> details = new LinkedHashMap<>();
    private final Map<String, JLabel> headings = new LinkedHashMap<>();
    /** Three states; acts on the rows shown. */
    private final JCheckBox all = new JCheckBox();
    private final FilterField filter = new FilterField("Filter scenarios", this, text -> filter());
    private final JLabel filteredOut = new JLabel();
    private final CardLayout cards = new CardLayout();
    private final JPanel list = new JPanel(cards);

    BatchPicker(List<Candidate> candidates) {
        super(new BorderLayout(0, 8));
        JPanel rows = new JPanel(new ShrinkingGridBagLayout());
        String group = null;
        int y = 0;
        for (Candidate candidate : candidates) {
            String next = ScenarioLibrary.group(candidate.entry());
            if (!next.equals(group)) {
                JLabel heading = new JLabel(group = next);
                heading.setFont(heading.getFont().deriveFont(Font.BOLD));
                headings.put(next, heading);
                rows.add(heading, new GridBagConstraints(0, y++, 2, 1, 1, 0, GridBagConstraints.WEST, GridBagConstraints.HORIZONTAL, new Insets(8, 4, 2, 4), 0, 0));
            }
            JCheckBox box = new JCheckBox(candidate.entry().scenario().name(), candidate.ready()) {
                @Override public Dimension getPreferredSize() { // the other half is for what it does, or why it is not ready
                    Dimension size = super.getPreferredSize();
                    return new Dimension(Math.min(size.width, Math.max(rows.getWidth() / 2, getFontMetrics(getFont()).charWidth('n') * 20)), size.height);
                }
                @Override public String getToolTipText() { return getWidth() < super.getPreferredSize().width ? super.getToolTipText() : null; }
            };
            box.setToolTipText(Tooltips.text(candidate.entry().scenario().name()));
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
            details.put(candidate, detail);
        }
        JPanel top = new FitWidthPanel();
        top.setLayout(new BorderLayout());
        top.add(rows, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(top);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setPreferredSize(new Dimension(620, Math.min(420, rows.getPreferredSize().height + 12)));
        list.add(scroll, "rows");
        list.add(ScenarioLibrary.filteredOut(filteredOut, filter), "filteredOut");
        filteredOut.setText(candidates.size() + " hidden by the filter");
        JPanel head = new JPanel(new BorderLayout(0, 4));
        if (candidates.size() >= FilterField.FROM) head.add(filter, BorderLayout.NORTH);
        head.add(all, BorderLayout.WEST);
        all.addActionListener(event -> {
            boolean on = !shown().stream().allMatch(JCheckBox::isSelected);
            shown().forEach(box -> box.setSelected(on));
            count();
        });
        add(head, BorderLayout.NORTH);
        add(list, BorderLayout.CENTER);
        add(total, BorderLayout.SOUTH);
        count();
    }

    /** The boxes on screen that can be ticked. */
    private List<JCheckBox> shown() { return boxes.values().stream().filter(box -> box.isVisible() && box.isEnabled()).toList(); }

    private void filter() {
        String text = filter.filter();
        headings.values().forEach(heading -> heading.setVisible(false));
        int hits = 0;
        for (Candidate candidate : boxes.keySet()) {
            String group = ScenarioLibrary.group(candidate.entry());
            boolean hit = (candidate.entry().scenario().name() + "\n" + group).toLowerCase(java.util.Locale.ROOT).contains(text);
            boxes.get(candidate).setVisible(hit);
            details.get(candidate).setVisible(hit);
            if (hit) { hits++; headings.get(group).setVisible(true); }
        }
        filter.setCount(hits, boxes.size());
        cards.show(list, hits == 0 ? "filteredOut" : "rows");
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
        long hidden = boxes.values().stream().filter(box -> box.isSelected() && !box.isVisible()).count();
        List<JCheckBox> shown = shown();
        long on = shown.stream().filter(JCheckBox::isSelected).count(), ready = boxes.values().stream().filter(JCheckBox::isEnabled).count();
        all.setEnabled(!shown.isEmpty());
        all.setSelected(on > 0 && on == shown.size());
        all.putClientProperty("JButton.selectedState", on > 0 && on < shown.size() ? "indeterminate" : null);
        all.setText((all.isSelected() ? "Clear " : "Select ") + (shown.size() == ready ? "all " + ready + (ready < boxes.size() ? " that are ready" : "") : shown.size() + " shown"));
        total.setText(chosen == 0 ? "Nothing chosen." : chosen + (chosen == 1 ? " scenario" : " scenarios, one after another") + (hidden == 0 ? "" : " (" + hidden + " of them hidden by the filter)") + ", about " + requests + " requests. Stop ends all of them.");
    }

    private static String cases(long count) { return count + (count == 1 ? " case" : " cases"); }

    /** Empty when cancelled or nothing was chosen. */
    static List<ScenarioFolder.Entry> ask(Component parent, List<Candidate> candidates) {
        BatchPicker picker = new BatchPicker(candidates);
        return FormDialogs.showForm(parent, picker, "Test several scenarios", "scenario.batch") ? picker.chosen() : List.of();
    }
}
