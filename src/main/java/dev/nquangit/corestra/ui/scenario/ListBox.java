package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.scenario.LiveList;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ValueFile;
import dev.nquangit.corestra.ui.component.ChooserPopup;
import dev.nquangit.corestra.ui.component.SegmentedControl;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WrapLayout;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.function.IntSupplier;

/**
 * The one control for a list of values, wherever a list may stand: typed or from a file, or read from a function when the test runs
 * ({@link LiveList}). What it holds is always the text of the list.
 */
final class ListBox extends JPanel {
    /** Where a live list can come from. */
    interface Source {
        /** "list_orders.ids": every result of every function that can be named here. */
        List<String> results();
        List<Scenario.Who> people();
        /** Reads the list now, off the UI thread; it sends requests. */
        Read read(LiveList list);
        /** Why it cannot be read now, for example in the Library, where no flow is behind a function; blank = it can. */
        default String cannotRead() { return ""; }
    }
    /** @param problem why there is no value; blank = read */
    record Read(List<String> values, int leftOut, String problem) { }

    private enum From { TYPED, FUNCTION }

    private final Source source;
    private final IntSupplier together;
    private final SegmentedControl<From> from = new SegmentedControl<>();
    private final CardLayout cards = new CardLayout();
    private final JPanel body = new JPanel(cards) {
        @Override public java.awt.Dimension getPreferredSize() { // as high as the card on top, or the short one leaves a hole
            for (java.awt.Component card : getComponents()) if (card.isVisible()) return card.getPreferredSize();
            return super.getPreferredSize();
        }
    };
    private final JTextArea values = new ValuesField.Area("");
    private final JButton insert = StyledButton.neutral("Insert ▾");
    private final JComboBox<String> result = new JComboBox<>();
    private final JComboBox<Scenario.Who> as = new JComboBox<>();
    private final JTextField most = new JTextField(5);
    private final JButton read = StyledButton.neutral("Read now");
    private final WrappedText says = new WrappedText("", 300);
    private final List<Runnable> listeners = new java.util.ArrayList<>();
    /** What the file or the last reading said, until the list changes. */
    private String note = "";
    private boolean filling;
    private final javax.swing.Timer rest = new javax.swing.Timer(250, event -> refresh());
    /** A text this long is counted when the typing rests, and is not wrapped. */
    private static final int LONG = 10_000, WRAPS = 64 * 1024;
    private SwingWorker<?, ?> working;

    /** @param together how many values belong together (names of the For each value) */
    ListBox(String text, Source source, IntSupplier together) {
        super(new BorderLayout(0, 4));
        this.source = source; this.together = together;
        setOpaque(false);
        rest.setRepeats(false);
        from.addSegment(From.TYPED, "Typed or a file", "Values you write, paste or load from a file");
        from.addSegment(From.FUNCTION, "A function", "Values a function gives, read each time the test runs");
        values.setWrapStyleWord(true);
        JPanel typed = new JPanel(new BorderLayout(4, 0));
        typed.setOpaque(false);
        typed.add(new JScrollPane(values), BorderLayout.CENTER);
        JPanel side = new JPanel(new BorderLayout());
        side.setOpaque(false);
        side.add(insert, BorderLayout.NORTH);
        typed.add(side, BorderLayout.EAST);
        JPanel live = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        live.setOpaque(false);
        live.setBorder(BorderFactory.createEmptyBorder(0, -6, 0, 0));
        live.add(result);
        live.add(labelled("as", as));
        live.add(labelled("use at most", most));
        live.add(new JLabel("values"));
        live.add(read);
        body.setOpaque(false);
        body.add(typed, From.TYPED.name());
        body.add(live, From.FUNCTION.name());
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        top.setOpaque(false);
        top.add(from);
        add(top, BorderLayout.NORTH);
        add(body, BorderLayout.CENTER);
        add(says, BorderLayout.SOUTH);
        result.getAccessibleContext().setAccessibleName("Function and result");
        values.getAccessibleContext().setAccessibleName("Values");
        most.setToolTipText(Tooltips.text("Only the first so many values; empty = all"));
        as.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(javax.swing.JList<?> list, Object value, int index, boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list, value instanceof Scenario.Who who ? who.shown() : "", index, selected, focus);
            }
        });
        source.results().forEach(result::addItem);
        source.people().forEach(as::addItem);
        boolean none = source.results().isEmpty();
        from.setSegmentEnabled(From.FUNCTION, !none);
        if (none) from.setToolTipText("No function here gives anything back. Add one with a result first.");
        insert.addActionListener(event -> ChooserPopup.show(insert, "Values", "Added to the list", choices()));
        read.addActionListener(event -> { if (working == null) readNow(); else working.cancel(true); });
        String cannot = source.cannotRead();
        read.setEnabled(cannot.isEmpty());
        if (!cannot.isEmpty()) read.setToolTipText(Tooltips.text(cannot));
        setText(text);
        from.addChangeListener(next -> { cards.show(body, next.name()); changed(); revalidate(); });
        values.getDocument().addDocumentListener(new Documents(this::changed));
        most.getDocument().addDocumentListener(new Documents(this::changed));
        result.addActionListener(event -> changed());
        as.addActionListener(event -> changed());
    }

    void onChange(Runnable listener) { listeners.add(listener); }
    JTextArea area() { return values; }

    void setText(String text) {
        filling = true;
        LiveList live = LiveList.of(text);
        if (live != null) {
            if (((javax.swing.DefaultComboBoxModel<String>) result.getModel()).getIndexOf(live.shown()) < 0) result.insertItemAt(live.shown(), 0); // gone since: stays the choice, and the line below says what is wrong
            result.setSelectedItem(live.shown());
            if (((javax.swing.DefaultComboBoxModel<Scenario.Who>) as.getModel()).getIndexOf(live.as()) < 0) as.addItem(live.as());
            as.setSelectedItem(live.as());
            most.setText(live.limit() > 0 ? String.valueOf(live.limit()) : "");
            from.setSegmentEnabled(From.FUNCTION, true);
        } else values.setText(ScenarioPlanner.onLines(text == null ? "" : text));
        from.setSelected(live != null ? From.FUNCTION : From.TYPED);
        cards.show(body, from.getSelected().name());
        filling = false;
        note = "";
        refresh();
    }

    String getText() {
        if (from.getSelected() == From.TYPED) return values.getText();
        LiveList list = live();
        return list == null ? "" : list.text();
    }

    private LiveList live() {
        int dot = result.getSelectedItem() instanceof String chosen ? chosen.lastIndexOf('.') : -1; // the name of a function may have dots
        return dot < 0 ? null : new LiveList(result.getSelectedItem().toString().substring(0, dot), result.getSelectedItem().toString().substring(dot + 1), as.getSelectedItem() instanceof Scenario.Who who ? who : null, limit());
    }
    /** The number typed, 0 for none, -1 for something else. */
    private int limit() {
        String text = most.getText().strip();
        return text.isEmpty() ? 0 : text.matches("[1-9]\\d{0,4}") ? Integer.parseInt(text) : -1;
    }

    boolean reading() { return working != null; }

    /** What is wrong with the list, or blank. */
    String problem() {
        if (working != null) return "Wait until the values have been read, or stop it";
        if (from.getSelected() == From.FUNCTION) {
            LiveList list = live();
            return list == null ? "Choose the function and what it gives back" : limit() < 0 ? "“Use at most” is a whole number from 1, or empty for all"
                    : LiveList.of(list.text()) == null ? "A list cannot be read from “" + list.function() + "”: its name has brackets that do not match. Rename the function first"
                    : !source.results().contains(list.shown()) ? list.shown() + " does not exist any more. Choose another one" : "";
        }
        String hint = hint();
        return hint.isEmpty() || ScenarioPlanner.counts(hint) ? "" : hint;
    }

    private List<Object> hinted = List.of();
    private String hint = "";
    private String hint() {
        List<Object> now = List.of(values.getText(), together.getAsInt());
        if (!now.equals(hinted)) { hinted = now; hint = values.getText().isBlank() ? "" : ScenarioPlanner.valuesHint(values.getText(), together.getAsInt()); }
        return hint;
    }

    private void changed() {
        if (filling) return;
        note = "";
        if (values.getDocument().getLength() > LONG) rest.restart(); else refresh();
        listeners.forEach(Runnable::run);
    }

    private void refresh() {
        boolean wraps = values.getDocument().getLength() <= WRAPS;
        if (values.getLineWrap() != wraps) values.setLineWrap(wraps);
        String problem = working != null ? "" : problem(), text = problem;
        if (problem.isEmpty()) {
            if (!note.isEmpty()) text = note;
            else if (from.getSelected() == From.FUNCTION) text = "Read each time the test runs, before its first case. That sends the requests of " + live().function() + " once.";
            else text = hint();
        }
        says.setText(text);
        says.setForeground(problem.isEmpty() ? UiPalette.muted() : UiPalette.Tone.WARN.foreground());
        says.setVisible(!text.isEmpty());
        revalidate();
    }

    private List<ChooserPopup.Option> choices() {
        List<ChooserPopup.Option> all = new java.util.ArrayList<>();
        all.add(new ChooserPopup.Option("Load a file…", "one line = one value", false, true, this::load));
        ScenarioForms.READY.forEach((label, list) -> all.add(new ChooserPopup.Option(label, list, false, false, () -> add(list)).inGroup(ScenarioForms.TO_CHANGE.contains(label) ? "Made for you to change" : "Ready sets")));
        for (String name : source.results()) all.add(new ChooserPopup.Option(name, "read when the test runs", false, false, () -> add(new LiveList(name.substring(0, name.lastIndexOf('.')), name.substring(name.lastIndexOf('.') + 1), null, 0).text())).inGroup("From a function"));
        return all;
    }
    private void add(String list) {
        String now = values.getText().strip();
        values.setText(now.isEmpty() ? list : now + (now.contains("\n") ? "\n" : ", ") + list);
        values.requestFocusInWindow();
    }

    private void load() {
        JFileChooser chooser = new JFileChooser(lastFolder);
        chooser.setDialogTitle("Values from a file");
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path file = chooser.getSelectedFile().toPath();
        lastFolder = chooser.getSelectedFile().getParentFile();
        work("Reading " + file.getFileName() + "…", () -> ValueFile.read(file, together.getAsInt()), loaded -> {
            values.setText(loaded.text());
            values.setCaretPosition(0);
            note = loaded.says();
        });
    }
    private static File lastFolder;

    private void readNow() {
        LiveList list = live();
        if (list == null || !problem().isEmpty()) { refresh(); return; }
        work("Reading " + list.shown() + "…", () -> source.read(list), got -> {
            if (!got.problem().isEmpty()) { note = got.problem(); return; }
            String first = String.join(", ", got.values().subList(0, Math.min(5, got.values().size())));
            note = got.values().size() + (got.values().size() == 1 ? " value now: " : " values now: ") + ChooserPopup.clip(first, 120) + (got.values().size() > 5 ? ", …" : "") + (got.leftOut() > 0 ? " · " + got.leftOut() + " more left out" : "");
        });
    }

    private interface Work<T> { T get() throws Exception; }
    private <T> void work(String doing, Work<T> work, java.util.function.Consumer<T> done) {
        if (working != null) return;
        note = doing;
        refresh();
        List<JComponent> held = List.of(from, values, insert, result, as, most);
        held.forEach(part -> part.setEnabled(false));
        read.setText("Stop");
        read.setEnabled(true);
        read.setToolTipText(null);
        SwingWorker<T, Void> worker = new SwingWorker<>() {
            @Override protected T doInBackground() throws Exception { return work.get(); }
            @Override protected void done() {
                working = null;
                held.forEach(part -> part.setEnabled(true));
                read.setText("Read now");
                read.setEnabled(source.cannotRead().isEmpty());
                read.setToolTipText(Tooltips.text(source.cannotRead()));
                from.setSegmentEnabled(From.FUNCTION, !source.results().isEmpty() || from.getSelected() == From.FUNCTION);
                note = "";
                try { done.accept(get()); }
                catch (InterruptedException | java.util.concurrent.CancellationException stopped) { note = "Stopped"; }
                catch (java.util.concurrent.ExecutionException failed) {
                    note = failed.getCause() instanceof java.io.IOException io && io.getMessage() != null ? io.getMessage() : CorestraLog.describe(failed.getCause());
                    CorestraLog.warn(CorestraLog.Area.SCENARIOS, "Values", "The values could not be read", note);
                }
                refresh();
                listeners.forEach(Runnable::run);
            }
        };
        working = worker;
        listeners.forEach(Runnable::run);
        worker.execute();
    }

    /** Nobody waits for a list any more once its dialog has closed. */
    @Override public void removeNotify() { rest.stop(); if (working != null) working.cancel(true); super.removeNotify(); }
    /** Where the typing starts, or null. */
    JTextArea start() { return from.getSelected() == From.TYPED ? values : null; }

    private static JComponent labelled(String label, JComponent field) {
        JPanel pair = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
        pair.setOpaque(false);
        JLabel name = new JLabel(label);
        name.setLabelFor(field);
        pair.add(name);
        pair.add(field);
        return pair;
    }

    private record Documents(Runnable changed) implements javax.swing.event.DocumentListener {
        @Override public void insertUpdate(javax.swing.event.DocumentEvent event) { changed.run(); }
        @Override public void removeUpdate(javax.swing.event.DocumentEvent event) { changed.run(); }
        @Override public void changedUpdate(javax.swing.event.DocumentEvent event) { changed.run(); }
    }
}
