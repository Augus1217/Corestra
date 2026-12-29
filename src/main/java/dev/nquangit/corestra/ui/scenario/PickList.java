package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.ui.component.FilterField;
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
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Rows to tick for one action, in groups. Those that cannot be ticked are listed too, with the reason. */
final class PickList<T> extends JPanel {
    /**
     * @param detail what ticking it leads to, or why it cannot be ticked
     * @param warns  the detail asks for attention
     * @param hint   more than the detail says; blank = nothing more
     * @param doubtful can be ticked, but not by "Select all"
     */
    record Row<T>(T value, String group, String name, String detail, boolean enabled, boolean ticked, boolean warns, String hint, boolean doubtful) {
        Row(T value, String group, String name, String detail, boolean enabled, boolean ticked, boolean warns, String hint) { this(value, group, name, detail, enabled, ticked, warns, hint, false); }
    }

    private final Map<Row<T>, JCheckBox> boxes = new LinkedHashMap<>();
    private final JLabel total = new JLabel();
    private final Map<Row<T>, JLabel> details = new LinkedHashMap<>();
    private final Map<String, JLabel> headings = new LinkedHashMap<>();
    /** Three states; acts on the rows shown. */
    private final JCheckBox all = new JCheckBox();
    private final FilterField filter;
    private final JLabel filteredOut = new JLabel();
    private final CardLayout cards = new CardLayout();
    private final JPanel list = new JPanel(cards);

    private final String able;
    private final Function<List<T>, String> says;

    /** @param able which rows can be ticked, after "all 3"; @param says the line below the list, from what is ticked */
    PickList(String noun, String able, List<Row<T>> candidates, Function<List<T>, String> says) {
        super(new BorderLayout(0, 8));
        this.able = able;
        this.says = says;
        filter = new FilterField("Filter " + noun + "s", this, text -> filter());
        JPanel rows = new JPanel(new ShrinkingGridBagLayout());
        String group = null;
        int y = 0;
        for (Row<T> candidate : candidates) {
            String next = candidate.group();
            if (!next.equals(group)) {
                JLabel heading = new JLabel(group = next);
                heading.setFont(heading.getFont().deriveFont(Font.BOLD));
                headings.put(next, heading);
                rows.add(heading, new GridBagConstraints(0, y++, 2, 1, 1, 0, GridBagConstraints.WEST, GridBagConstraints.HORIZONTAL, new Insets(8, 4, 2, 4), 0, 0));
            }
            JCheckBox box = new JCheckBox(candidate.name(), candidate.ticked()) {
                @Override public Dimension getPreferredSize() { // the other half is for what it does, or why it is not ready
                    Dimension size = super.getPreferredSize();
                    return new Dimension(Math.min(size.width, Math.max(rows.getWidth() / 2, getFontMetrics(getFont()).charWidth('n') * 20)), size.height);
                }
                @Override public String getToolTipText() { return getWidth() < super.getPreferredSize().width ? super.getToolTipText() : null; }
            };
            box.setToolTipText(Tooltips.text(candidate.name()));
            box.setEnabled(candidate.enabled());
            box.addActionListener(event -> count());
            JLabel detail = new JLabel(candidate.detail());
            detail.setForeground(candidate.warns() ? UiPalette.Tone.WARN.foreground() : UiPalette.muted());
            detail.setToolTipText(Tooltips.text(candidate.hint().isBlank() ? candidate.detail() : candidate.hint()));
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
        top.addComponentListener(new java.awt.event.ComponentAdapter() { // laid out for the first time: show what is ticked already
            @Override public void componentResized(java.awt.event.ComponentEvent event) {
                top.removeComponentListener(this);
                boxes.values().stream().filter(JCheckBox::isSelected).findFirst().ifPresent(box -> box.scrollRectToVisible(new java.awt.Rectangle(box.getSize())));
            }
        });
        scroll.setPreferredSize(new Dimension(620, Math.min(420, rows.getPreferredSize().height + 12)));
        list.add(scroll, "rows");
        list.add(GroupedList.filteredOut(filteredOut, filter), "filteredOut");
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

    /** The boxes on screen that "Select all" is for. */
    private List<JCheckBox> shown() { return boxes.entrySet().stream().filter(row -> !row.getKey().doubtful() && row.getValue().isVisible() && row.getValue().isEnabled()).map(Map.Entry::getValue).toList(); }

    private void filter() {
        String text = filter.filter();
        headings.values().forEach(heading -> heading.setVisible(false));
        int hits = 0;
        for (Row<T> candidate : boxes.keySet()) {
            String group = candidate.group();
            boolean hit = (candidate.name() + "\n" + group).toLowerCase(java.util.Locale.ROOT).contains(text);
            boxes.get(candidate).setVisible(hit);
            details.get(candidate).setVisible(hit);
            if (hit) { hits++; headings.get(group).setVisible(true); }
        }
        filter.setCount(hits, boxes.size());
        cards.show(list, hits == 0 ? "filteredOut" : "rows");
        count();
    }

    List<T> chosen() {
        List<T> chosen = new ArrayList<>();
        boxes.forEach((candidate, box) -> { if (box.isSelected()) chosen.add(candidate.value()); });
        return chosen;
    }

    private void count() {
        long hidden = boxes.values().stream().filter(box -> box.isSelected() && !box.isVisible()).count();
        List<JCheckBox> shown = shown();
        long on = shown.stream().filter(JCheckBox::isSelected).count(), ready = boxes.keySet().stream().filter(row -> row.enabled() && !row.doubtful()).count();
        all.setEnabled(!shown.isEmpty());
        all.setSelected(on > 0 && on == shown.size());
        all.putClientProperty("JButton.selectedState", on > 0 && on < shown.size() ? "indeterminate" : null);
        all.setText((all.isSelected() ? "Clear " : "Select ") + (shown.size() == ready ? "all " + ready + (ready < boxes.size() ? " " + able : "") : shown.size() + " shown"));
        total.setText(says.apply(chosen()) + (hidden == 0 ? "" : " " + hidden + " of them hidden by the filter."));
    }
}
