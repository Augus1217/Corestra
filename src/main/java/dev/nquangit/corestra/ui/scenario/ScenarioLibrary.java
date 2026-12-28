package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.ScenarioFolder;
import dev.nquangit.corestra.ui.component.FilterField;
import dev.nquangit.corestra.ui.component.StatusPill;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WrapLayout;
import dev.nquangit.corestra.util.UniqueLabels;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * The scenario files as a list: the user's own first, then the basic templates. Each row shows what the scenario does
 * (picture), and whether it still needs functions, is running, or how its last run ended. A group folds with a click on
 * its heading, or with ← → Space Enter once the heading is selected (← on a scenario goes to its heading).
 */
final class ScenarioLibrary {
    record Outcome(String text, UiPalette.Tone tone) { }

    private record Heading(String key, String title, int count, boolean folded) { }

    /** Headings and scenarios, as shown. */
    private final DefaultListModel<Object> model = new DefaultListModel<>();
    final JList<Object> list = new JList<>(model) {
        /** The left button went down on a heading: the drag, release and click that follow belong to it too. */
        private boolean onHeading;
        @Override protected void processMouseEvent(java.awt.event.MouseEvent event) {
            int id = event.getID();
            if (id == java.awt.event.MouseEvent.MOUSE_PRESSED) {
                Heading heading = javax.swing.SwingUtilities.isLeftMouseButton(event) && !event.isPopupTrigger() ? headingAt(event.getPoint()) : null;
                onHeading = heading != null;
                if (onHeading) {
                    requestFocusInWindow();
                    fold(heading, !heading.folded(), false); // the open scenario stays the selected one
                    return;
                }
            }
            if (onHeading && (id == java.awt.event.MouseEvent.MOUSE_RELEASED || id == java.awt.event.MouseEvent.MOUSE_CLICKED)) return;
            super.processMouseEvent(event);
        }
        @Override protected void processMouseMotionEvent(java.awt.event.MouseEvent event) {
            if (!onHeading || event.getID() != java.awt.event.MouseEvent.MOUSE_DRAGGED) super.processMouseMotionEvent(event);
        }
        @Override public boolean getScrollableTracksViewportWidth() { return true; } // long names are clipped, not scrolled
        @Override public String getToolTipText(java.awt.event.MouseEvent event) { // a hint would cover the menu or picker opened over the row
            return javax.swing.MenuSelectionManager.defaultManager().getSelectedPath().length > 0 ? null : super.getToolTipText(event);
        }
        @Override public void setFixedCellHeight(int height) { super.setFixedCellHeight(-1); } // group headings make rows differ in height
    };
    /** Above the list, from {@link FilterField#FROM} scenarios on. */
    final FilterField filter = new FilterField("Filter scenarios", list, text -> refilter());
    private final java.awt.CardLayout cards = new java.awt.CardLayout();
    private final JLabel filteredOut = new JLabel();
    /** The list, or what to do when the filter hides all of it. */
    final JPanel view = new JPanel(cards);
    private final Map<String, Outcome> outcomes = new HashMap<>();
    private Map<String, List<String>> missing = Map.of();
    private String running;
    private List<ScenarioFolder.Entry> entries = List.of();
    private ScenarioFolder.Entry current;
    /** The scenario opened last; {@link #current} is null while its successor is still being read. */
    private ScenarioFolder.Entry last;
    /** Names of the user's own scenarios as shown, unique; by file. */
    private Map<java.nio.file.Path, String> names = Map.of();
    private final Set<String> folded = new LinkedHashSet<>();
    private Consumer<String> saveFolded = value -> { };
    private boolean filling;
    private boolean begun;
    /** A row was to be shown before the list had a size; scrolling then would push the rows above it out of sight. */
    private boolean revealLater;

    ScenarioLibrary(Consumer<ScenarioFolder.Entry> open) {
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new Row());
        list.addListSelectionListener(event -> {
            if (!filling && !event.getValueIsAdjusting() && selected() != null) open.accept(selected());
        });
        list.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent event) { if (revealLater) reveal(); }
        });
        key("LEFT", () -> {
            if (list.getSelectedValue() instanceof Heading heading) fold(heading, true, true);
            else if (selected() != null) select(headingOf(selected()));
        });
        key("RIGHT", () -> { if (list.getSelectedValue() instanceof Heading heading) fold(heading, false, true); });
        key("SPACE", this::toggleSelected);
        filter.setVisible(false);
        JScrollPane scroll = new JScrollPane(list);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        view.add(scroll, "rows");
        view.add(filteredOut(filteredOut, filter), "filteredOut");
    }

    /** What a list shows when its filter matches nothing. */
    static JPanel filteredOut(JLabel hidden, FilterField field) {
        javax.swing.JButton showAll = StyledButton.neutral("Show all");
        showAll.addActionListener(event -> field.setText(""));
        JPanel panel = new JPanel(new WrapLayout(java.awt.FlowLayout.CENTER, 8, 12));
        panel.add(hidden);
        panel.add(showAll);
        return panel;
    }

    /** While the list is filtered every match is shown, and folding waits. */
    boolean filtering() { return !filter.filter().isEmpty(); }

    private boolean matches(ScenarioFolder.Entry entry) {
        return Stream.of(names.getOrDefault(entry.path(), name(entry)), group(entry), entry.problem(), entry.scenario() == null ? "" : entry.scenario().about())
                .anyMatch(text -> text.toLowerCase(java.util.Locale.ROOT).contains(filter.filter()));
    }

    private void refilter() { fill(); select(current); }

    private void key(String key, Runnable action) {
        list.getInputMap().put(javax.swing.KeyStroke.getKeyStroke(key), "corestra.group" + key);
        list.getActionMap().put("corestra.group" + key, new javax.swing.AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent event) { if (list.isEnabled()) action.run(); }
        });
    }

    /** Reads the folded groups and keeps them across restarts. */
    void rememberFolds(String stored, Consumer<String> save) {
        if (stored != null) stored.lines().filter(key -> !key.isBlank()).forEach(folded::add);
        saveFolded = save;
    }

    /** The selected scenario; null when nothing or a group heading is selected. */
    ScenarioFolder.Entry selected() { return list.getSelectedValue() instanceof ScenarioFolder.Entry entry ? entry : null; }
    boolean headingSelected() { return list.getSelectedValue() instanceof Heading; }
    boolean anyFolded() { return entries.stream().anyMatch(entry -> folded.contains(key(entry))); }
    boolean allFolded() { return entries.stream().allMatch(entry -> folded.contains(key(entry))); }

    /** Folds or opens the group whose heading is selected; false when none is. */
    boolean toggleSelected() {
        if (!(list.getSelectedValue() instanceof Heading heading)) return false;
        fold(heading, !heading.folded(), true);
        return true;
    }

    /** A new scenario was begun: its group opens once it has a file and so a row. */
    void begun() { begun = true; }

    void foldAll(boolean fold) {
        if (fold) entries.forEach(entry -> folded.add(key(entry))); else folded.clear();
        foldsChanged();
        select(current);
    }

    /** @param stay the heading keeps the selection (keys); otherwise the open scenario gets it back */
    private void fold(Heading heading, boolean fold, boolean stay) {
        if (filtering()) return;
        if (fold ? folded.add(heading.key()) : folded.remove(heading.key())) foldsChanged();
        select(stay ? headingOf(heading.key()) : current, stay); // with the mouse the view stays under the pointer
    }

    private void foldsChanged() { saveFolded.accept(String.join("\n", folded)); fill(); }

    /** The same file, or the same template: a save gives a file a new entry, and two files can have one scenario id. */
    static boolean same(ScenarioFolder.Entry a, ScenarioFolder.Entry b) {
        return java.util.Objects.equals(a, b) || a != null && b != null && a.path() != null && a.path().equals(b.path());
    }

    /** Fills the list and selects {@code current} (null = nothing) without opening it again. */
    void show(List<ScenarioFolder.Entry> entries, ScenarioFolder.Entry current) {
        boolean seen = this.current != null && indexOf(this.current) >= 0;
        List<ScenarioFolder.Entry> own = entries.stream().filter(entry -> !entry.bundled()).toList();
        this.entries = Stream.concat(own.stream(), entries.stream().filter(ScenarioFolder.Entry::bundled)).toList();
        List<String> unique = UniqueLabels.of(own.stream().map(ScenarioLibrary::name).toList());
        names = new HashMap<>();
        for (int i = 0; i < own.size(); i++) names.put(own.get(i).path(), unique.get(i));
        // Another scenario was opened, so its group opens too; at the start the groups stay as the user left them.
        ScenarioFolder.Entry before = last;
        boolean another = begun || before != null && current != null && !same(before, current)
                && (!id(before).equals(id(current)) || entries.stream().anyMatch(entry -> same(entry, before))); // else it was only moved
        if (current != null && another && folded.remove(key(current))) saveFolded.accept(String.join("\n", folded));
        if (current != null) { begun = false; last = current; }
        this.current = current;
        filter.setVisible(this.entries.size() >= FilterField.FROM);
        if (filtering() && (!filter.isVisible() || current != null && (another || seen) && !matches(current))) filter.setText(""); // never hides what was just opened or renamed
        fill();
        select(current);
    }

    private void fill() {
        List<Object> rows = new ArrayList<>();
        String group = null;
        boolean filtering = filtering();
        List<ScenarioFolder.Entry> shown = filtering ? entries.stream().filter(this::matches).toList() : entries;
        for (ScenarioFolder.Entry entry : shown) {
            String key = key(entry);
            boolean closed = !filtering && folded.contains(key);
            if (!key.equals(group)) {
                group = key;
                rows.add(new Heading(key, group(entry), (int) shown.stream().filter(other -> key(other).equals(key)).count(), closed));
            }
            if (!closed) rows.add(entry);
        }
        filter.setCount(shown.size(), entries.size());
        filteredOut.setText(entries.size() + " hidden by the filter");
        cards.show(view, filtering && shown.isEmpty() ? "filteredOut" : "rows");
        if (rows.equals(Collections.list(model.elements()))) return;
        filling = true;
        try { model.clear(); model.addAll(rows); } finally { filling = false; }
    }

    /** Selects a row without opening it; a scenario in a folded group is stood for by its heading. */
    private void select(Object row) { select(row, true); }
    private void select(Object row, boolean reveal) {
        filling = true;
        try {
            int at = row instanceof ScenarioFolder.Entry entry ? indexOf(entry) : model.indexOf(row);
            if (at < 0 && !filtering() && row instanceof ScenarioFolder.Entry entry) at = model.indexOf(headingOf(entry));
            if (at < 0) list.clearSelection();
            else { list.setSelectedIndex(at); if (reveal) reveal(); }
        } finally { filling = false; }
    }

    private int indexOf(ScenarioFolder.Entry entry) {
        for (int i = 0; i < model.size(); i++) if (model.get(i) instanceof ScenarioFolder.Entry each && same(each, entry)) return i;
        return -1;
    }

    private void reveal() {
        revealLater = list.getVisibleRect().height == 0;
        if (!revealLater && list.getSelectedIndex() >= 0) list.ensureIndexIsVisible(list.getSelectedIndex());
    }

    private Heading headingOf(ScenarioFolder.Entry entry) { return headingOf(key(entry)); }
    private Heading headingOf(String key) {
        return Collections.list(model.elements()).stream().filter(row -> row instanceof Heading heading && heading.key().equals(key)).map(Heading.class::cast).findFirst().orElse(null);
    }

    private Heading headingAt(java.awt.Point point) {
        int at = list.isEnabled() ? list.locationToIndex(point) : -1;
        return at >= 0 && list.getCellBounds(at, at).contains(point) && model.get(at) instanceof Heading heading ? heading : null;
    }

    private static String key(ScenarioFolder.Entry entry) { return entry.bundled() ? "templates" : "group:" + entry.group(); }
    private static String id(ScenarioFolder.Entry entry) { return entry.scenario() == null ? String.valueOf(entry.path()) : entry.scenario().id(); }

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

    /** What a folded group hides that the user should not miss: a run going on, else broken rules. */
    Outcome hidden(String key) {
        List<Outcome> shown = entries.stream().filter(entry -> key(entry).equals(key)).map(this::shown).filter(java.util.Objects::nonNull).toList();
        long bad = shown.stream().filter(outcome -> outcome.tone() == UiPalette.Tone.BAD).count();
        return shown.stream().filter(outcome -> outcome.tone() == UiPalette.Tone.INFO).findFirst()
                .orElse(bad == 0 ? null : new Outcome(bad + " with a broken rule", UiPalette.Tone.BAD));
    }

    private final class Row extends JPanel implements ListCellRenderer<Object> {
        private final StatusPill inside = new StatusPill("", UiPalette.Tone.MUTED);
        private Color bar;
        private final JLabel group = new JLabel();
        private final JLabel count = new JLabel();
        private final JPanel heading = new JPanel(new BorderLayout(6, 0));
        private final JPanel facts = new JPanel(new BorderLayout(6, 0));
        private final JLabel picture = new JLabel();
        private final JLabel name = new JLabel();
        private final JLabel about = new JLabel();
        private final StatusPill pill = new StatusPill("", UiPalette.Tone.MUTED);
        private final JPanel body = new JPanel(new BorderLayout(8, 0));
        Row() {
            super(new BorderLayout());
            heading.setBorder(BorderFactory.createEmptyBorder(8, 10, 6, 10));
            heading.add(group, BorderLayout.WEST);
            heading.add(new JComponent() {
                @Override protected void paintComponent(Graphics g) {
                    g.setColor(UiPalette.hairline());
                    g.drawLine(0, getHeight() / 2, getWidth(), getHeight() / 2);
                }
            }, BorderLayout.CENTER);
            facts.setOpaque(false);
            facts.add(inside, BorderLayout.CENTER);
            facts.add(count, BorderLayout.EAST);
            heading.add(facts, BorderLayout.EAST);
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

        @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
            Font font = list.getFont();
            Color text = list.getForeground();
            boolean isHeading = value instanceof Heading;
            heading.setVisible(isHeading);
            body.setVisible(!isHeading);
            setBackground(list.getBackground());
            bar = selected ? UiPalette.selectionBar() : null;
            if (value instanceof Heading row) {
                Color ink = selected ? text : UiPalette.Tone.MUTED.foreground();
                heading.setBorder(BorderFactory.createEmptyBorder(8, 10, 6, dev.nquangit.corestra.ui.component.RowMore.covers(list, index) ? dev.nquangit.corestra.ui.component.RowMore.ROOM : 10));
                heading.setBackground(selected ? UiPalette.selectionBackground() : list.getBackground());
                group.setText(row.title());
                group.setFont(font.deriveFont(Font.BOLD));
                group.setForeground(ink);
                group.setIcon(new dev.nquangit.corestra.ui.component.Chevron(row.folded(), Math.max(6, list.getFontMetrics(font).getHeight() / 2)));
                count.setText(String.valueOf(row.count()));
                count.setFont(font);
                count.setForeground(ink);
                Outcome missed = row.folded() ? hidden(row.key()) : null;
                inside.setFont(font);
                inside.setVisible(missed != null);
                if (missed != null) { inside.setText(missed.text()); inside.setTone(missed.tone()); }
                java.awt.Insets edges = heading.getInsets();
                int room = list.getWidth() - edges.left - edges.right - facts.getPreferredSize().width - 12; // both gaps of the heading
                group.setPreferredSize(null);
                Dimension whole = group.getPreferredSize();
                boolean clipped = list.getWidth() > 0 && whole.width > room;
                if (clipped) group.setPreferredSize(new Dimension(Math.max(0, room), whole.height));
                setToolTipText(clipped ? Tooltips.text(row.title()) : null);
                getAccessibleContext().setAccessibleName(row.title() + ", " + row.count() + (row.count() == 1 ? " scenario, " : " scenarios, ") + (row.folded() ? "folded" : "open")
                        + (missed == null ? "" : ", " + missed.text()));
                return this;
            }
            ScenarioFolder.Entry entry = (ScenarioFolder.Entry) value;
            body.setBackground(selected ? UiPalette.selectionBackground() : list.getBackground());
            picture.setIcon(ScenarioKind.of(entry.scenario()).icon(Math.round(list.getFontMetrics(font).getHeight() * 1.8f)));
            name.setFont(font.deriveFont(Font.BOLD));
            name.setText(names.getOrDefault(entry.path(), name(entry)));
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
            if (bar == null) return;
            g.setColor(bar);
            g.fillRect(0, 0, 3, getHeight());
        }
    }
}
