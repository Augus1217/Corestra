package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.ScenarioFolder;
import dev.nquangit.corestra.ui.component.StatusPill;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.util.UniqueLabels;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The scenario files as a list: the user's own first, then the basic templates. Each row shows what the scenario does
 * (picture), and whether it still needs functions, is running, or how its last run ended.
 */
final class ScenarioLibrary {
    record Outcome(String text, UiPalette.Tone tone) { }

    private final DefaultListModel<ScenarioFolder.Entry> model = new DefaultListModel<>();
    final JList<ScenarioFolder.Entry> list = new JList<>(model) {
        @Override public boolean getScrollableTracksViewportWidth() { return true; } // long names are clipped, not scrolled
        @Override public String getToolTipText(java.awt.event.MouseEvent event) { // a hint would cover the menu or picker opened over the row
            return javax.swing.MenuSelectionManager.defaultManager().getSelectedPath().length > 0 ? null : super.getToolTipText(event);
        }
        @Override public void setFixedCellHeight(int height) { super.setFixedCellHeight(-1); } // group headings make rows differ in height
    };
    private final Map<String, Outcome> outcomes = new HashMap<>();
    private Map<String, List<String>> missing = Map.of();
    private String running;
    private List<String> names = List.of();
    private boolean filling;

    ScenarioLibrary(Consumer<ScenarioFolder.Entry> open) {
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new Row());
        list.addListSelectionListener(event -> {
            if (!filling && !event.getValueIsAdjusting() && list.getSelectedValue() != null) open.accept(list.getSelectedValue());
        });
    }

    ScenarioFolder.Entry selected() { return list.getSelectedValue(); }

    /** Fills the list and selects {@code current} (null = nothing) without opening it again. */
    void show(List<ScenarioFolder.Entry> entries, ScenarioFolder.Entry current) {
        List<ScenarioFolder.Entry> order = new ArrayList<>(entries.stream().filter(entry -> !entry.bundled()).toList());
        entries.stream().filter(ScenarioFolder.Entry::bundled).forEach(order::add);
        names = new ArrayList<>(UniqueLabels.of(order.stream().filter(entry -> !entry.bundled()).map(ScenarioLibrary::name).toList()));
        order.stream().filter(ScenarioFolder.Entry::bundled).map(ScenarioLibrary::name).forEach(names::add);
        filling = true;
        try {
            if (!order.equals(Collections.list(model.elements()))) { model.clear(); model.addAll(order); }
            int at = order.indexOf(current);
            if (at < 0) list.clearSelection();
            else { list.setSelectedIndex(at); list.ensureIndexIsVisible(at); }
        } finally { filling = false; }
    }

    void forget(String scenarioId) { outcomes.remove(scenarioId); list.repaint(); }
    void outcome(String scenarioId, Outcome outcome) { outcomes.put(scenarioId, outcome); list.repaint(); }

    /** {@code missing}: scenario id → names of its functions no project function is chosen for; {@code running}: id, or null. */
    void state(Map<String, List<String>> missing, String running) {
        if (this.missing.equals(missing) && java.util.Objects.equals(this.running, running)) return;
        this.missing = Map.copyOf(missing);
        this.running = running;
        list.repaint();
    }

    /** What the row says at its right edge, or null. Missing functions come before an old result: Test is held back by them. */
    Outcome shown(ScenarioFolder.Entry entry) {
        if (entry.scenario() == null) return null;
        String id = entry.scenario().id();
        if (id.equals(running)) return new Outcome("Running…", UiPalette.Tone.INFO);
        return missing.getOrDefault(id, List.of()).isEmpty() ? outcomes.get(id) : new Outcome("Not set up", UiPalette.Tone.MUTED);
    }

    /** Everything the row leaves out or clips. */
    String hint(ScenarioFolder.Entry entry) {
        List<String> lines = new ArrayList<>(List.of(name(entry)));
        if (!entry.problem().isBlank()) lines.add(entry.problem());
        if (entry.scenario() == null) return String.join("\n", lines);
        if (!entry.scenario().about().isBlank()) lines.add(entry.scenario().about());
        lines.add(ScenarioKind.of(entry.scenario()).words + ".");
        List<String> needed = missing.getOrDefault(entry.scenario().id(), List.of());
        if (!needed.isEmpty()) lines.add("Not set up: choose a function for " + String.join(", ", needed) + ".");
        return String.join("\n", lines);
    }

    static String group(ScenarioFolder.Entry entry) {
        return entry.bundled() ? "Basic templates" : entry.group().isBlank() ? "My scenarios" : entry.group();
    }

    private static String name(ScenarioFolder.Entry entry) {
        return entry.scenario() != null ? entry.scenario().name() : entry.path() == null ? "Broken scenario" : entry.path().getFileName().toString();
    }

    private final class Row extends JPanel implements ListCellRenderer<ScenarioFolder.Entry> {
        private final JLabel group = new JLabel();
        private final JLabel count = new JLabel();
        private final JPanel heading = new JPanel(new BorderLayout(6, 0));
        private final JLabel picture = new JLabel();
        private final JLabel name = new JLabel();
        private final JLabel about = new JLabel();
        private final StatusPill pill = new StatusPill("", UiPalette.Tone.MUTED);
        private final JPanel body = new JPanel(new BorderLayout(8, 0));
        private boolean chosen;

        Row() {
            super(new BorderLayout());
            heading.setOpaque(false);
            heading.setBorder(BorderFactory.createEmptyBorder(12, 10, 4, 10));
            heading.add(group, BorderLayout.WEST);
            heading.add(new JComponent() {
                @Override protected void paintComponent(Graphics g) {
                    g.setColor(UiPalette.hairline());
                    g.drawLine(0, getHeight() / 2, getWidth(), getHeight() / 2);
                }
            }, BorderLayout.CENTER);
            heading.add(count, BorderLayout.EAST);
            JPanel second = new JPanel(new BorderLayout(6, 0)) {
                @Override public Dimension getPreferredSize() { // as high with a pill as without, so rows do not jump when a run ends
                    Dimension size = super.getPreferredSize();
                    return new Dimension(size.width, Math.max(size.height, pill.getPreferredSize().height));
                }
            };
            second.setOpaque(false);
            second.add(about, BorderLayout.CENTER);
            second.add(pill, BorderLayout.EAST); // beside the description: the name gets the whole width
            JPanel texts = new JPanel(new BorderLayout(0, 1));
            texts.setOpaque(false);
            texts.add(name, BorderLayout.NORTH);
            texts.add(second, BorderLayout.CENTER);
            body.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 8));
            body.add(picture, BorderLayout.WEST);
            body.add(texts, BorderLayout.CENTER);
            add(heading, BorderLayout.NORTH);
            add(body, BorderLayout.CENTER);
        }

        @Override public Component getListCellRendererComponent(JList<? extends ScenarioFolder.Entry> list, ScenarioFolder.Entry entry,
                                                                int index, boolean selected, boolean focus) {
            Font font = list.getFont();
            Color text = list.getForeground();
            chosen = selected;
            setBackground(list.getBackground());
            String title = group(entry);
            heading.setVisible(index <= 0 || !group(model.get(index - 1)).equals(title));
            group.setText(title);
            group.setFont(font.deriveFont(Font.BOLD));
            group.setForeground(UiPalette.Tone.MUTED.foreground());
            count.setText(String.valueOf(Collections.list(model.elements()).stream().filter(other -> group(other).equals(title)).count()));
            count.setFont(font);
            count.setForeground(UiPalette.Tone.MUTED.foreground());
            body.setBackground(selected ? UiPalette.selectionBackground() : list.getBackground());
            picture.setIcon(ScenarioKind.of(entry.scenario()).icon(Math.round(list.getFontMetrics(font).getHeight() * 1.8f)));
            name.setFont(font.deriveFont(Font.BOLD));
            name.setText(index >= 0 && index < names.size() ? names.get(index) : name(entry));
            name.setForeground(text);
            String detail = !entry.problem().isBlank() || entry.scenario() == null ? entry.problem() : entry.scenario().about();
            if (detail.isBlank()) detail = ScenarioKind.of(entry.scenario()).words;
            about.setFont(font);
            about.setText(detail);
            about.setForeground(!entry.problem().isBlank() ? UiPalette.Tone.WARN.foreground() : UiPalette.Tone.MUTED.foreground());
            Outcome outcome = shown(entry);
            pill.setFont(font);
            pill.setVisible(outcome != null);
            if (outcome != null) { pill.setText(outcome.text()); pill.setTone(outcome.tone()); }
            setToolTipText(Tooltips.text(hint(entry)));
            getAccessibleContext().setAccessibleName(name.getText() + (outcome == null ? "" : ", " + outcome.text()));
            return this;
        }

        @Override public void paint(Graphics g) {
            super.paint(g);
            if (!chosen) return;
            g.setColor(UiPalette.selectionBar());
            g.fillRect(0, body.getY(), 3, body.getHeight());
        }
    }
}
