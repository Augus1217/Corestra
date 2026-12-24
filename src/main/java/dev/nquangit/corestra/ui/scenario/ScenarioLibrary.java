package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.ScenarioFolder;
import dev.nquangit.corestra.ui.component.StatusPill;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.util.UniqueLabels;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Font;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** The scenario files as a list: the user's own first, then the basic templates, each with the outcome of its last run. */
final class ScenarioLibrary {
    record Outcome(String text, UiPalette.Tone tone) { }

    private final DefaultListModel<ScenarioFolder.Entry> model = new DefaultListModel<>();
    final JList<ScenarioFolder.Entry> list = new JList<>(model) {
        @Override public boolean getScrollableTracksViewportWidth() { return true; } // long names are clipped, not scrolled
        @Override public void setFixedCellHeight(int height) { super.setFixedCellHeight(-1); } // group headings make rows differ in height
    };
    private final Map<String, Outcome> outcomes = new HashMap<>();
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

    void outcome(String scenarioId, Outcome outcome) { outcomes.put(scenarioId, outcome); list.repaint(); }

    static String group(ScenarioFolder.Entry entry) {
        return entry.bundled() ? "Basic templates" : entry.group().isBlank() ? "My scenarios" : entry.group();
    }

    private static String name(ScenarioFolder.Entry entry) {
        return entry.scenario() != null ? entry.scenario().name() : entry.path() == null ? "Broken scenario" : entry.path().getFileName().toString();
    }

    private final class Row extends JPanel implements ListCellRenderer<ScenarioFolder.Entry> {
        private final JLabel group = new JLabel();
        private final JLabel name = new JLabel();
        private final JLabel about = new JLabel();
        private final StatusPill pill = new StatusPill("", UiPalette.Tone.MUTED);
        private final JPanel body = new JPanel(new BorderLayout(6, 1));

        Row() {
            super(new BorderLayout());
            group.setBorder(BorderFactory.createEmptyBorder(10, 8, 3, 8));
            body.setBorder(BorderFactory.createEmptyBorder(4, 8, 5, 8));
            body.add(name, BorderLayout.CENTER);
            body.add(pill, BorderLayout.EAST);
            body.add(about, BorderLayout.SOUTH);
            add(group, BorderLayout.NORTH);
            add(body, BorderLayout.CENTER);
        }

        @Override public Component getListCellRendererComponent(JList<? extends ScenarioFolder.Entry> list, ScenarioFolder.Entry entry,
                                                                int index, boolean selected, boolean focus) {
            boolean usable = entry.scenario() != null;
            Font font = list.getFont();
            setBackground(list.getBackground());
            boolean first = index <= 0 || !group(model.get(index - 1)).equals(group(entry));
            group.setVisible(first);
            group.setText(group(entry));
            group.setFont(font.deriveFont(Font.BOLD));
            group.setForeground(UiPalette.muted());
            body.setBackground(selected ? list.getSelectionBackground() : list.getBackground());
            name.setFont(font);
            name.setText(index >= 0 && index < names.size() ? names.get(index) : name(entry));
            name.setForeground(selected ? list.getSelectionForeground() : list.getForeground());
            String detail = entry.problem().isBlank() && usable ? entry.scenario().about() : entry.problem();
            about.setFont(font);
            about.setText(detail.isBlank() ? " " : detail);
            about.setForeground(!entry.problem().isBlank() ? UiPalette.Tone.WARN.foreground() : selected ? list.getSelectionForeground() : UiPalette.muted());
            Outcome outcome = usable ? outcomes.get(entry.scenario().id()) : null;
            pill.setFont(font);
            pill.setVisible(outcome != null);
            if (outcome != null) { pill.setText(outcome.text()); pill.setTone(outcome.tone()); }
            setToolTipText(Tooltips.text(detail));
            return this;
        }
    }
}
