package dev.nquangit.corestra.ui.scenario;

import burp.api.montoya.MontoyaApi;

import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.scenario.BlockTree;
import dev.nquangit.corestra.scenario.FlowQuestion;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFlows;
import dev.nquangit.corestra.scenario.ScenarioFolder;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioProject;
import dev.nquangit.corestra.scenario.ScenarioReport;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.scenario.ScenarioRun;
import dev.nquangit.corestra.scenario.ScenarioRunner;
import dev.nquangit.corestra.scenario.ScenarioSetup;
import dev.nquangit.corestra.ui.component.ChooserPopup;
import dev.nquangit.corestra.ui.component.Drawer;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.InlineMessage;
import dev.nquangit.corestra.ui.component.MenuGroup;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.RowActions;
import dev.nquangit.corestra.ui.component.SegmentedControl;
import dev.nquangit.corestra.ui.component.StableSidebarSplitPane;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.ThemeBorder;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.ViewRail;
import dev.nquangit.corestra.ui.component.WrapLayout;
import dev.nquangit.corestra.util.UniqueLabels;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The Scenarios tab: the library on the left; the chosen scenario's setup for this project, its plan and its results on the
 * right. Editing happens in a drawer over the results, the project's functions live in a rail view.
 */
public final class ScenariosPanel extends JPanel implements AutoCloseable {
    /** One selectable project person. IDs remain internal; only {@link #name()} is displayed. */
    public record Person(String id, String name) { @Override public String toString() { return name; } }
    private enum View { PLAN, STEPS, RESULTS }
    /** Characters of requests and responses kept for scenarios that are not open; the oldest runs lose theirs first, never their results. */
    private static final long KEPT_TEXT = 64L * 1024 * 1024;
    private static final String FUNCTIONS_VIEW = "Functions";

    private final ScenarioProject project;
    private final ScenarioPlanner planner;
    private final ScenarioRunner runner;
    private final ScenarioFlows flows;
    private final Supplier<List<Person>> people;
    private final Supplier<Path> folderPath;
    private final Consumer<Path> setFolder;
    private final ExecutorService background = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "corestra-scenario-io");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicLong estimateGeneration = new AtomicLong();
    private final AtomicLong runGeneration = new AtomicLong();
    private final AtomicLong loadGeneration = new AtomicLong();
    private final ConcurrentLinkedQueue<RunEvent> runEvents = new ConcurrentLinkedQueue<>();
    private final Map<String, ScenarioHistory<Scenario>> histories = new HashMap<>();
    private final Timer autosave = new Timer(600, event -> saveAsync(false, null));
    private final Timer setupSave = new Timer(300, event -> saveSetupAsync(null));
    private final Timer drain = new Timer(100, this::drainRunEvents);
    private final StyledButton edit = StyledButton.neutral("Edit");
    private final JButton undo = StyledButton.ghost("Undo");
    private final JButton redo = StyledButton.ghost("Redo");
    private final JLabel saved = new JLabel();
    private final StyledButton run = StyledButton.primary("▶ Test");
    private final JComboBox<Person> me = new JComboBox<>();
    private final JComboBox<Person> other = new JComboBox<>();
    private final JComboBox<Person> before = new JComboBox<>();
    private final JLabel otherLabel = new JLabel("and the other person");
    private final JTextField maxRequests = new JTextField(5);
    /** Blank = as often as planned. */
    private final JTextField maxDeciding = new JTextField(4);
    private final JLabel decidingLabel = new JLabel();
    private final JTextField waitMillis = new JTextField(5);
    private final JLabel title = new JLabel(" ");
    private final JLabel about = new JLabel(" ");
    private final JLabel status = new JLabel("Loading scenarios…");
    private final JPanel functionChips = wrap();
    private final JPanel inputFields = wrap();
    private final JComponent inputRow;
    private final SegmentedControl<View> view = new SegmentedControl<View>()
            .addSegment(View.PLAN, "Plan", "What this scenario does and checks. Click a step to edit it.")
            .addSegment(View.STEPS, "Steps", "Which steps of the changed flow are skipped, repeated, swapped… and what came out")
            .addSegment(View.RESULTS, "Results", "Every case of the last run");
    private final CardLayout pages = new CardLayout();
    private final JPanel page = new JPanel(pages);
    private final ScenarioLibrary library = new ScenarioLibrary(this::switchTo);
    private final RowActions libraryActions;
    private static final String UNTITLED = "Untitled scenario";
    private static final String FOLDED_PREF = "corestra.scenarios.collapsed";
    private final StyledButton create = StyledButton.neutral("+ New scenario");
    private final ResultsView results;
    private final MutationMatrix matrix = new MutationMatrix(this::toggleCell, this::openResult);
    private final ScenarioCanvas plan;
    private final JPanel editor = new JPanel(new BorderLayout());
    private final ScenarioCanvas canvas;
    private final ScenarioForms forms;
    private final FunctionsView functionsView;
    /** The text fields of the setup, and what takes over the text typed in each. */
    private final Map<JTextField, Runnable> setupFields = new LinkedHashMap<>();
    /** Last run by scenario id, the one looked at longest ago first. */
    private final Map<String, ScenarioRun> kept = new LinkedHashMap<>(8, 0.75f, true);
    /** Scenarios still to test after the running one, and how the ones before it went; null = a single test. */
    private Batch batch;
    private Drawer.Handle drawer;
    private ViewRail rail;
    private final List<Component> setupControls = new ArrayList<>();
    private ScenarioFolder folder;
    private List<ScenarioFolder.Entry> entries = List.of();
    /** The folder {@link #entries} were read from. */
    private ScenarioFolder listed;
    /** The open scenario as it is listed. */
    private ScenarioFolder.Entry entry;
    private OpenFile file = new OpenFile(null, List.of());
    private Scenario scenario = Scenario.create(UUID.randomUUID().toString(), UNTITLED);
    private ScenarioSetup setup = ScenarioSetup.empty();
    private ScenarioCanvas.Selection selection;
    private ScenarioPlanner.Estimate estimate = new ScenarioPlanner.Estimate(List.of("Loading"), 0, 0);
    private Thread runThread;
    private ScenarioRunner.Progress progress;
    private boolean dirty;
    private boolean setupDirty;
    /** Why the scenario file, and what this project fills in, are not saved; blank = they are, or a save is on its way. */
    private String fileProblem = "", setupProblem = "";
    /** On the page and in the editor drawer, which covers most of the page. */
    private final List<InlineMessage> notSaved = List.of(new InlineMessage(UiPalette.Tone.BAD, "", "Retry", this::saveAgain), new InlineMessage(UiPalette.Tone.BAD, "", "Retry", this::saveAgain));
    /** What could not be saved, and the reason the user was told: each autosave fails the same way. */
    private final Map<String, String> told = new HashMap<>();
    /** Counts clicks in the list: only the last one is opened once everything is saved. */
    private long switches;
    /** Writes to the project that are queued or under way. */
    private final AtomicInteger writes = new AtomicInteger();
    private boolean running;
    private String runningOnly;
    /** The scenario of the running or last run, and what was known of it before. */
    private Scenario tested;
    private ScenarioRun earlier;
    private boolean fillingPeople;
    private boolean closed;
    private long runButtonChangedAt;

    /**
     * Creates the Scenarios workspace. Folder and engine work is kept off Swing's event-dispatch thread.
     */
    public ScenariosPanel(ScenarioProject project, ScenarioPlanner planner, ScenarioRunner runner,
                          ScenarioFlows flows, Supplier<List<Person>> people,
                          Supplier<Path> folder, Consumer<Path> setFolder, MontoyaApi api) {
        super(new BorderLayout());
        this.project = Objects.requireNonNull(project);
        this.planner = Objects.requireNonNull(planner);
        this.runner = Objects.requireNonNull(runner);
        this.flows = Objects.requireNonNull(flows);
        this.people = Objects.requireNonNull(people);
        this.folderPath = Objects.requireNonNull(folder);
        this.setFolder = Objects.requireNonNull(setFolder);
        this.folder = new ScenarioFolder(Objects.requireNonNull(folder.get()));
        autosave.setRepeats(false);
        setupSave.setRepeats(false);
        drain.setRepeats(true);
        drain.start();
        results = new ResultsView(api, this::runAgain, this::saveReport, new ResultsView.MustRefuse() {
            @Override public boolean is(ScenarioResult row) { return setup.mustRefuse().contains(refusalKey(row)); }
            @Override public void toggle(ScenarioResult row) { toggleMustRefuse(row); }
        });
        plan = new ScenarioCanvas(() -> scenario, selected -> { if (selected != null) openEditor(selected); }, null);
        forms = new ScenarioForms(editor, () -> scenario, formActions());
        canvas = new ScenarioCanvas(() -> scenario, this::select, canvasActions());
        editor.add(notSaved.get(1), BorderLayout.NORTH);
        editor.add(canvas, BorderLayout.CENTER);
        editor.setFocusable(true);
        functionsView = new FunctionsView(project, runner, flows, people, this::usedBy, () -> running, this::changeFunctions, api);
        inputRow = row("Inputs", inputFields);
        libraryActions = RowActions.on(library.list)
                .add("New scenario", this::newScenario)
                .add("Import file…", this::importFile)
                .edit("Edit", () -> { if (!library.toggleSelected()) onSelected(() -> openEditor(null)); }).hiddenWhen(() -> brokenSelected() || library.headingSelected())
                .add("Duplicate", () -> onSelected(() -> duplicate(false))).hiddenWhen(() -> library.selected() == null || brokenSelected())
                .item("Rename…", () -> onSelected(this::rename)).hiddenWhen(() -> templateSelected() || brokenSelected())
                .item("Move to group…", () -> onSelected(this::chooseGroup)).hiddenWhen(() -> templateSelected() || brokenSelected())
                .item("Rename group…", () -> onSelected(this::renameGroup)).hiddenWhen(() -> templateSelected() || brokenSelected() || library.selected().group().isBlank())
                .item("Export file…", () -> onSelected(this::exportFile)).group(MenuGroup.CLIPBOARD).hiddenWhen(() -> brokenSelected() || library.headingSelected())
                .add("Collapse all groups", () -> library.foldAll(true)).group(MenuGroup.EDIT).hiddenWhen(() -> library.filtering() || library.allFolded())
                .add("Expand all groups", () -> library.foldAll(false)).group(MenuGroup.EDIT).hiddenWhen(() -> library.filtering() || !library.anyFolded())
                .add("Scenario folder…", this::chooseFolder).group(MenuGroup.EDIT)
                .add("Test several…", this::chooseBatch).group(MenuGroup.RUN)
                .add("Reload from disk", () -> flushThen(() -> reloadFromDisk(scenario.id()))).group(MenuGroup.EDIT)
                .remove("Delete…", () -> { if (brokenSelected()) deleteFile(library.selected()); else if (!templateSelected()) onSelected(() -> deleteFile(entry)); }).hiddenWhen(this::templateSelected)
                .install();
        JPanel side = new JPanel(new BorderLayout());
        create.setHorizontalAlignment(javax.swing.SwingConstants.LEFT);
        create.addActionListener(event -> newScenario());
        JPanel sideTop = new JPanel(new BorderLayout());
        sideTop.setOpaque(false);
        sideTop.add(new dev.nquangit.corestra.ui.component.TableHeaderBar("Scenarios", null, null, () -> library.list.isEnabled() ? libraryActions.menu() : new javax.swing.JPopupMenu()), BorderLayout.NORTH);
        JPanel createRow = new JPanel(new BorderLayout(0, 4));
        createRow.setOpaque(false);
        createRow.setBorder(BorderFactory.createEmptyBorder(2, 8, 4, 8));
        createRow.add(create, BorderLayout.NORTH);
        createRow.add(library.filter, BorderLayout.CENTER);
        sideTop.add(createRow, BorderLayout.CENTER); // above the list, so it is there however far the list is scrolled
        side.add(sideTop, BorderLayout.NORTH);
        if (api != null) library.rememberFolds(api.persistence().preferences().getString(FOLDED_PREF), value -> api.persistence().preferences().setString(FOLDED_PREF, value));
        side.add(library.view, BorderLayout.CENTER);

        page.add(plan, View.PLAN.name());
        page.add(matrix, View.STEPS.name());
        page.add(results, View.RESULTS.name());
        view.addChangeListener(value -> pages.show(page, value.name()));
        view.setSelected(View.PLAN);
        JPanel main = new JPanel(new BorderLayout());
        StableSidebarSplitPane split = new StableSidebarSplitPane(side, main, 250).rememberWidth("sidebar.scenarios");
        JPanel top = new JPanel(new BorderLayout());
        top.add(head(split.collapseButton()), BorderLayout.NORTH);
        top.add(answerQuestion, BorderLayout.CENTER);
        top.add(notSaved.get(0), BorderLayout.SOUTH);
        main.add(top, BorderLayout.NORTH);
        main.add(page, BorderLayout.CENTER);
        add(split, BorderLayout.CENTER);
        bindKeys();
        refreshPeople();
        rebuildSetup();
        updateActions();
        addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentShown(java.awt.event.ComponentEvent event) { projectChanged(); }
        });
        reloadFromDisk(null);
    }

    private final dev.nquangit.corestra.ui.retry.AnswerQuestion answerQuestion = new dev.nquangit.corestra.ui.retry.AnswerQuestion();

    /** Asks before anything is sent, from the answers saved with the flows this scenario calls. */
    private void offerAnswerQuestion() {
        java.util.Set<String> used = setup.functions().values().stream().map(ScenarioSetup.Passed::functionId).collect(java.util.stream.Collectors.toSet());
        java.util.Set<String> ids = project.functions().stream().filter(function -> used.contains(function.id())).map(ProjectFunction::flowId).collect(java.util.stream.Collectors.toSet());
        List<FlowDefinition> called = safeFlows().stream().filter(flow -> ids.contains(flow.id())).toList();
        answerQuestion.offer(() -> called.stream().flatMap(flow -> dev.nquangit.corestra.http.answer.AnswerGuess.samples(flow).stream()).toList());
    }

    /** Lets the user say what the answers of a server mean, from any request shown here. */
    public void setAnswerRules(dev.nquangit.corestra.http.answer.AnswerRules.Store rules) {
        answerQuestion.setStore(rules, () -> {
            if (!results.rows().isEmpty() && !running) Toast.show(this, UiPalette.Tone.INFO, "The results on screen were judged before; test again to judge them this way", null, null);
        });
        offerAnswerQuestion();
        results.sent.meaning = sent -> {
            if (dev.nquangit.corestra.ui.retry.AnswerRuleDialog.ask(this, rules, sent.request(), sent.status(), sent.response()))
                Toast.show(this, UiPalette.Tone.INFO, "Answers are read this way from now on. The results on screen were judged before", "Run this case again", results::runAgain);
        };
        functionsView.sent.meaning = sent -> dev.nquangit.corestra.ui.retry.AnswerRuleDialog.ask(functionsView, rules, sent.request(), sent.status(), sent.response());
    }

    private static String refusalKey(ScenarioResult row) { return ScenarioSetup.refusalKey(row.cell(), ScenarioRun.label(row)); }

    private void toggleMustRefuse(ScenarioResult row) {
        if (running) { Toast.warn(this, "Wait for this run, or stop it first"); return; }
        List<String> next = new ArrayList<>(setup.mustRefuse());
        boolean on = !next.remove(refusalKey(row));
        if (on) next.add(refusalKey(row));
        changeSetup(setup.withMustRefuse(next));
        Toast.show(this, UiPalette.Tone.INFO, on ? "From now on accepting this breaks a rule" : "Accepting this no longer breaks a rule", "Run this case again", results::runAgain);
    }

    /** Adds the project's functions as a view of this tab. */
    public void setViewRail(ViewRail rail) {
        this.rail = rail;
        rail.addView(FUNCTIONS_VIEW, ViewRail.Icon.FUNCTION, "Functions: your flows as scenario building blocks", functionsView, this, null);
        rail.setCount(FUNCTIONS_VIEW, project.functions().size());
    }

    /** Sessions, flows, functions, or the whole project (import, clean-up) changed outside this page. */
    public void projectChanged() {
        if (rail != null) rail.setCount(FUNCTIONS_VIEW, project.functions().size());
        if (running) return;
        commitSetupFields();
        if (!setupDirty) setup = project.setup(scenario.id());
        refreshPeople();
        rebuildSetup();
        refreshPlan();
        scheduleEstimate();
    }

    /** Refuses with a reason while a run, a function being tried or a save would write into a project that is being cleaned or imported. */
    public void assertIdle() {
        if (running) throw new IllegalStateException("Stop the active scenario run and wait for it to finish first");
        if (functionsView.trying()) throw new IllegalStateException("Stop the function being tried in Scenarios, or wait for it, first");
        commitSetupFields(); // typed there and not taken over yet: it is saved first
        if (!setupProblem.isBlank()) throw new IllegalStateException("The setup of the scenario “" + scenario.name() + "” is not saved (" + setupProblem
                + "). Press Retry in Scenarios, or open another scenario there and choose “Continue without saving”");
        if (setupDirty || writes.get() > 0) throw new IllegalStateException("Scenarios is still saving. Try again in a moment");
    }

    /** The project's data is being deleted: forgets runs and setup, so that nothing here writes them back. The files in the folder stay. */
    public void clearProject() {
        List.copyOf(kept.keySet()).forEach(library::forget);
        kept.clear();
        setup = ScenarioSetup.empty();
        results.clear();
        view.setSelected(View.PLAN);
        rebuildSetup();
        refreshPlan();
        scheduleEstimate();
        updateActions();
    }

    /** Runs {@code task}, which writes to the project, on the background thread. */
    private void writeProject(Runnable task) {
        writes.incrementAndGet();
        background.execute(() -> { try { task.run(); } finally { writes.decrementAndGet(); } });
    }

    /** A proportional divider location is ignored until the split pane has a size. */
    static void placeOnFirstLayout(JSplitPane split, double share) {
        split.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent event) {
                if (split.getWidth() <= 0 || split.getHeight() <= 0) return;
                split.removeComponentListener(this);
                split.setDividerLocation(share);
            }
        });
    }

    /** Title, what this project fills in, and the switch between plan and results. */
    private JComponent head(JComponent collapse) {
        run.addActionListener(event -> toggleRun());
        edit.addActionListener(event -> { if (bundled()) duplicate(true); else openEditor(null); });
        undo.addActionListener(event -> undo());
        redo.addActionListener(event -> redo());
        me.addActionListener(event -> peopleChanged());
        other.addActionListener(event -> peopleChanged());
        before.addActionListener(event -> {
            if (!fillingPeople && !running && before.getSelectedItem() instanceof Person chosen) changeSetup(setup.withBefore(chosen.id()));
        });
        before.setToolTipText("A function that puts things back, such as emptying the cart, so that one case does not change the next. "
                + "Only functions without parameters are listed. It runs as the first person under Run as.");
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() + 2f));
        about.setForeground(UiPalette.muted());
        saved.setForeground(UiPalette.muted());
        JPanel names = new JPanel(new BorderLayout(0, 2));
        names.add(title, BorderLayout.NORTH);
        names.add(about, BorderLayout.SOUTH);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(edit);
        buttons.add(run);
        JPanel first = new JPanel(new BorderLayout(6, 0));
        first.setBorder(BorderFactory.createEmptyBorder(7, 6, 5, 2));
        JPanel fold = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        fold.add(collapse);
        first.add(fold, BorderLayout.WEST);
        first.add(names, BorderLayout.CENTER);
        first.add(buttons, BorderLayout.EAST);

        JPanel people = wrap();
        people.add(me);
        people.add(otherLabel);
        people.add(other);
        JPanel limits = wrap();
        limits.add(new JLabel("Stop after"));
        limits.add(maxRequests);
        limits.add(decidingLabel);
        limits.add(maxDeciding);
        limits.add(new JLabel("times (blank = as planned), wait"));
        limits.add(waitMillis);
        limits.add(new JLabel("ms before values are read again"));
        decidingLabel.setLabelFor(maxDeciding);
        maxDeciding.setToolTipText(Tooltips.text("The step that decides is the last one that changes something, for example the payment. The run stops before it would be sent once more than this."));
        for (JTextField field : limitFields()) takesOver(field, this::limitsChanged);
        JPanel reset = wrap();
        reset.add(before);
        reset.add(new JLabel("runs before each case, to put things back"));
        JPanel setupRows = new JPanel();
        setupRows.setLayout(new javax.swing.BoxLayout(setupRows, javax.swing.BoxLayout.Y_AXIS));
        for (JComponent line : List.of(row("Functions", functionChips), row("Run as", people), inputRow, row("Reset", reset), row("Limits", limits))) setupRows.add(line);
        setupRows.setBorder(BorderFactory.createCompoundBorder(new ThemeBorder(1, 0, 1, 0, UiPalette::line), BorderFactory.createEmptyBorder(4, 6, 4, 6)));

        JPanel last = new JPanel(new BorderLayout(10, 0));
        last.setBorder(BorderFactory.createEmptyBorder(5, 6, 5, 6));
        last.add(view, BorderLayout.WEST);
        last.add(status, BorderLayout.CENTER);
        JPanel head = new JPanel(new BorderLayout());
        head.add(first, BorderLayout.NORTH);
        head.add(setupRows, BorderLayout.CENTER);
        head.add(last, BorderLayout.SOUTH);
        return head;
    }

    private static JPanel wrap() {
        return new JPanel(new WrapLayout(FlowLayout.LEFT, 5, 2)) {
            @Override public void setBounds(int x, int y, int width, int height) {
                boolean resized = width != getWidth();
                super.setBounds(x, y, width, height);
                if (resized) SwingUtilities.invokeLater(this::revalidate); // the height was asked for at the old width
            }
        };
    }

    private static JComponent row(String label, JComponent content) {
        JPanel row = new JPanel(new BorderLayout(4, 0));
        JLabel name = new JLabel(label);
        name.setForeground(UiPalette.muted());
        name.setVerticalAlignment(JLabel.TOP);
        name.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        name.setPreferredSize(new Dimension(Math.max(74, name.getPreferredSize().width), Math.max(24, name.getPreferredSize().height)));
        row.add(name, BorderLayout.WEST);
        row.add(content, BorderLayout.CENTER);
        return row;
    }

    private List<JTextField> limitFields() { return List.of(maxRequests, maxDeciding, waitMillis); }

    /** {@code save} runs for text the user typed, on Enter, when the field is left, and before anything that needs the setup. */
    private void takesOver(JTextField field, Runnable save) {
        setupFields.put(field, save);
        field.addActionListener(event -> commitSetupFields());
        field.addFocusListener(new java.awt.event.FocusAdapter() {
            @Override public void focusLost(java.awt.event.FocusEvent event) { if (!event.isTemporary()) commitSetupFields(); }
        });
    }

    private static final String FILLED = "corestra.filled";
    private static void fill(JTextField field, String text) {
        field.putClientProperty(FILLED, text);
        if (!text.equals(field.getText())) field.setText(text);
    }
    /** Typed since the field was filled, and not taken over yet. */
    private static boolean typed(JTextField field) { return !field.getText().equals(field.getClientProperty(FILLED)); }
    private List<String> typedTexts() { return setupFields.keySet().stream().filter(ScenariosPanel::typed).map(JTextField::getText).toList(); }

    private boolean templateSelected() { return library.selected() == null || library.selected().bundled(); }

    /** A file that cannot be read: it can only be deleted here, or repaired outside and reloaded. */
    private boolean brokenSelected() { return library.selected() != null && library.selected().scenario() == null; }

    /** A right-click selects a row while the previous scenario is still being saved: wait for it, then act on the row. */
    private void onSelected(Runnable action) {
        ScenarioFolder.Entry target = library.selected();
        if (running) return;
        if (target == null || ScenarioLibrary.same(target, entry)) { action.run(); return; }
        if (target.scenario() != null) flushThen(() -> { if (openListed(target)) action.run(); });
    }

    private void openEditor(ScenarioCanvas.Selection selected) {
        if (bundled()) {
            Toast.show(this, UiPalette.Tone.INFO, "Basic templates stay as they are", "Duplicate to edit", () -> duplicate(true));
            return;
        }
        drawer = Drawer.open(this, new Drawer.Spec("Edit scenario").body(editor).key("scenario.editor").width(0.6, 460, 1000)
                .header(saved, undo, redo)
                .footerText("Saved automatically · Esc or a click outside closes")
                .onClosed(forms::commitPending));
        if (selected != null || selection == null) select(selected);
    }

    private void bindKeys() {
        editor.getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_Z,
                menuMask()), "scenario.undo");
        editor.getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_Y,
                menuMask()), "scenario.redo");
        editor.getActionMap().put("scenario.undo", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { if (!textFocus()) undo(); }
        });
        editor.getActionMap().put("scenario.redo", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { if (!textFocus()) redo(); }
        });
    }

    private static int menuMask() {
        try { return java.awt.Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx(); }
        catch (java.awt.HeadlessException ignored) { return InputEvent.CTRL_DOWN_MASK; }
    }

    private static boolean textFocus() {
        Component focus = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        return focus instanceof javax.swing.text.JTextComponent;
    }

    private ScenarioForms.Actions formActions() {
        return new ScenarioForms.Actions() {
            @Override public void scenario(Scenario next, String field, boolean typing) { edit(next, "scenario." + field, typing); }
            @Override public void block(List<Integer> path, Scenario.Block next, String field, boolean typing) {
                edit(scenario.withRun(BlockTree.replace(scenario.run(), path, next)), "block." + path + "." + field, typing);
            }
            @Override public void rule(int index, Scenario.Rule next, String field, boolean typing) {
                List<Scenario.Rule> rules = new ArrayList<>(scenario.rules());
                rules.set(index, next);
                edit(scenario.withRules(rules), "rule." + index + "." + field, typing);
            }
            @Override public void renameFunction(String oldName, String newName, Scenario.Fn replacement) {
                renameDeclaredFunction(oldName, newName, replacement);
            }
            @Override public void removeFunction(String name) { removeDeclaredFunction(name); }
        };
    }

    private ScenarioCanvas.Actions canvasActions() {
        return new ScenarioCanvas.Actions() {
            @Override public void removeBlock(List<Integer> path) { deleteBlock(path); }
            @Override public void moveBlock(List<Integer> from, List<Integer> to) { ScenariosPanel.this.moveBlock(from, to); }
            @Override public void removeRule(int index) { deleteRule(index); }
            @Override public void moveRule(int from, int before) { ScenariosPanel.this.moveRule(from, before); }
            @Override public void chooseStep(Component anchor, List<Integer> at) { ScenariosPanel.this.chooseStep(anchor, at); }
            @Override public void chooseCheck(Component anchor, int index) { ScenariosPanel.this.chooseCheck(anchor, index); }
            @Override public JComponent form(ScenarioCanvas.Selection selected) { return forms.form(selected); }
            @Override public JComponent intro() { return forms.intro(); }
        };
    }

    private void chooseStep(Component anchor, List<Integer> at) {
        forms.commitPending();
        List<ChooserPopup.Option> options = new ArrayList<>();
        for (Scenario.Fn fn : scenario.functions())
            options.add(option(fn.signature(), fn.about(), () -> addBlock(call(fn, at), at)).inGroup("Call a function"));
        options.add(option("New function…", "Declare one more function this scenario needs", forms::addFunction).inGroup("Call a function"));
        options.add(option("Repeat", "Run steps several times, one after another", () -> addBlock(Scenario.Block.repeat("10", List.of()), at)).inGroup("Around other steps"));
        options.add(option("Repeat at the same time", "Release one call many times at once", () -> addBlock(Scenario.Block.repeat("10", List.of()).withTogether(true), at)).inGroup("Around other steps"));
        options.add(option("For each value", "One case per value, such as amounts just past a rounding edge", () -> addBlock(Scenario.Block.vary("value", "1, 2", List.of()), at)).inGroup("Around other steps"));
        options.add(option("Every order", "One case per sequence of the steps inside, to find a loop that pays", () -> addBlock(Scenario.Block.orders("3", List.of()), at)).inGroup("Around other steps"));
        for (Scenario.Fn fn : scenario.functions())
            options.add(option("Change the flow of " + fn.name(), "Skip, repeat, swap… its steps, one case per change", () -> addBlock(Scenario.Block
                    .mutate(fn.name(), ScenarioForms.CHANGES.stream().filter(change -> change != Scenario.Change.OTHER_PERSON).toList())
                    .withArgs(call(fn, at).with()), at)).inGroup("Break a flow"));
        ChooserPopup.show(anchor, "Add a step", "Drag cards to move them later", options);
    }

    private void chooseCheck(Component anchor, int index) {
        forms.commitPending();
        List<ChooserPopup.Option> options = new ArrayList<>();
        boolean changes = ScenarioPlanner.mutation(scenario) != null;
        for (Scenario.Fn fn : scenario.functions()) for (String result : fn.returns()) {
            String name = fn.name() + "." + result;
            options.add(option(name + " must not grow", "Its change is at most 0", () -> addRule(Scenario.Rule.change(fn.name(), result, Scenario.Compare.AT_MOST, "0", Scenario.When.ALWAYS), index)).inGroup("A value"));
            options.add(option(name + " must not shrink", "Its change is at least 0", () -> addRule(Scenario.Rule.change(fn.name(), result, Scenario.Compare.AT_LEAST, "0", Scenario.When.ALWAYS), index)).inGroup("A value"));
            options.add(option(name + " must not become…", "The text it must not end as, such as COMPLETED", () -> addRule(new Scenario.Rule(List.of(new Scenario.Term(fn.name(), result, "")), null, null, null, Scenario.Compare.IS_NOT, "", null, null), index)).inGroup("A value"));
            options.add(option(name + ": what one gains, the other loses", "The change of both people together is at most 0", () -> addRule(new Scenario.Rule(List.of(new Scenario.Term(fn.name(), result, "", Scenario.Who.ME),
                    new Scenario.Term(fn.name(), result, "", Scenario.Who.OTHER)), null, null, null, Scenario.Compare.AT_MOST, "0", null, null), index)).inGroup("A value"));
            if (changes) options.add(option(name + " as in the normal run", "Compared with the unchanged flow", () -> addRule(Scenario.Rule.change(fn.name(), result, Scenario.Compare.AT_MOST, Scenario.Rule.NORMAL, Scenario.When.ALWAYS), index)).inGroup("A value"));
        }
        options.add(option("The other person must be refused", "Every success as the other person is marked to check", () -> addRule(Scenario.Rule.refused(Scenario.Who.OTHER), index)).inGroup("Access"));
        options.add(option("New function…", "A check reads a value a function returns, such as a balance", forms::addFunction).inGroup("More"));
        ChooserPopup.show(anchor, "Add a check", "", options);
    }

    private static ChooserPopup.Option option(String label, String detail, Runnable pick) { return new ChooserPopup.Option(label, detail, false, false, pick); }

    /** A call with every argument that has an obvious source already filled in. */
    private Scenario.Block call(Scenario.Fn fn, List<Integer> at) {
        List<String> names = ScenarioScope.names(scenario, at);
        Map<String, String> args = new LinkedHashMap<>();
        for (String param : fn.params()) args.put(param, names.contains("{{" + param + "}}") ? "{{" + param + "}}"
                : names.stream().filter(name -> name.endsWith("." + param + "}}")).reduce((first, last) -> last).orElse(""));
        return Scenario.Block.call(fn.name(), Scenario.Who.ME, args);
    }

    private void rebuildSetup() {
        functionChips.removeAll();
        setupControls.clear();
        Map<String, ProjectFunction> projectFunctions = new LinkedHashMap<>();
        project.functions().forEach(function -> projectFunctions.put(function.id(), function));
        java.util.Set<String> flowIds = safeFlows().stream().map(FlowDefinition::id).collect(java.util.stream.Collectors.toSet());
        for (Scenario.Fn function : scenario.functions()) {
            ScenarioSetup.Passed passed = setup.functions().get(function.name());
            ProjectFunction bound = passed == null ? null : projectFunctions.get(passed.functionId());
            JButton button = bound == null ? StyledButton.neutral(function.name() + " → choose…")
                    : flowIds.contains(bound.flowId()) ? StyledButton.neutral(function.name() + " → " + bound.name())
                    : StyledButton.neutral(function.name() + " → " + bound.name() + " (flow missing)");
            if (bound == null || !flowIds.contains(bound.flowId())) button.setIcon(new ToneDot(UiPalette.Tone.WARN));
            button.setToolTipText(Tooltips.text(bound == null ? "Choose the project function for " + function.signature()
                    : function.signature() + " uses " + bound.name()));
            button.addActionListener(event -> chooseFunction(button, function, bound));
            functionChips.add(button);
            setupControls.add(button);
        }
        if (scenario.functions().isEmpty()) functionChips.add(new JLabel("None yet. Edit the scenario to add one."));
        functionChips.revalidate();
        functionChips.repaint();
        inputFields.removeAll();
        setupFields.keySet().retainAll(limitFields());
        for (Scenario.Input input : scenario.inputs()) {
            String value = setup.inputs().getOrDefault(input.name(), input.value());
            JTextField field = new JTextField(Math.clamp(value.length() + 1, 6, 24));
            fill(field, value);
            field.setToolTipText(Tooltips.text(input.about() + (input.value().isBlank() ? "" : "\nScenario default: " + input.value())));
            takesOver(field, () -> inputChanged(input, field.getText()));
            JLabel name = new JLabel(input.name());
            name.setLabelFor(field);
            inputFields.add(name);
            inputFields.add(field);
            setupControls.add(field);
        }
        inputFields.revalidate();
        inputRow.setVisible(!scenario.inputs().isEmpty());
        fillLimits();
        setupControls.addAll(List.of(maxRequests, maxDeciding, waitMillis, me, other, before));
        fillBefore(projectFunctions);
        boolean two = ScenarioPlanner.usesOther(scenario);
        otherLabel.setVisible(two);
        other.setVisible(two);
        setupControls.forEach(component -> component.setEnabled(!running));
        offerAnswerQuestion();
    }

    private void fillBefore(Map<String, ProjectFunction> functions) {
        fillingPeople = true;
        before.removeAllItems();
        before.addItem(new Person("", "Nothing"));
        List<ProjectFunction> usable = functions.values().stream().filter(function -> function.params().isEmpty() || function.id().equals(setup.before())).toList();
        List<String> labels = UniqueLabels.of(usable.stream().map(ProjectFunction::name).toList());
        for (int i = 0; i < usable.size(); i++) before.addItem(new Person(usable.get(i).id(), labels.get(i)));
        selectPerson(before, setup.before(), "Deleted function");
        fillingPeople = false;
    }

    private void inputChanged(Scenario.Input input, String text) {
        Map<String, String> inputs = new LinkedHashMap<>(setup.inputs());
        if (text.equals(input.value())) inputs.remove(input.name()); else inputs.put(input.name(), text);
        changeSetup(setup.withInputs(inputs));
    }

    private void limitsChanged() {
        try { // what was not typed stays as it is stored now
            int most = typed(maxRequests) ? Integer.parseInt(maxRequests.getText().strip()) : setup.maxRequests();
            int wait = typed(waitMillis) ? Integer.parseInt(waitMillis.getText().strip()) : setup.waitMillis();
            String times = typed(maxDeciding) ? maxDeciding.getText().strip() : deciding(setup);
            int deciding = times.isEmpty() ? 0 : Integer.parseInt(times);
            boolean none = !times.isEmpty() && deciding < 1; // 0 is stored for "no limit", the opposite of what was typed
            changeSetup(setup.withLimits(most, wait).withMaxDeciding(none ? setup.maxDeciding() : deciding));
            if (none || setup.maxDeciding() != deciding)
                Toast.warn(this, none ? "Not changed: this limit goes from 1 to 20000, and empty means no limit" : "This limit goes up to 20000; now " + setup.maxDeciding());
            if (setup.maxRequests() != most || setup.waitMillis() != wait)
                Toast.warn(this, "Limits go from 1 to 20000 requests and from 0 to 60000 ms; now " + setup.maxRequests() + " requests, " + setup.waitMillis() + " ms");
        }
        catch (NumberFormatException notANumber) { Toast.warn(this, "Limits are whole numbers"); }
        fillLimits(); // also when it was out of range
    }

    private static String deciding(ScenarioSetup setup) { return setup.maxDeciding() == 0 ? "" : String.valueOf(setup.maxDeciding()); }

    private void fillLimits() {
        fill(maxRequests, String.valueOf(setup.maxRequests()));
        fill(maxDeciding, deciding(setup));
        fill(waitMillis, String.valueOf(setup.waitMillis()));
    }

    /**
     * Takes over what was typed in the setup fields, and only that, on top of the setup as it is stored now: an import may have
     * written past this page. Buttons and menus take no focus, so a typed text may still wait for this.
     */
    private void commitSetupFields() {
        if (running || typedTexts().isEmpty()) return;
        ScenarioSetup stored = setupDirty ? setup : project.setup(scenario.id());
        boolean old = !stored.equals(setup);
        setup = stored;
        List.copyOf(setupFields.entrySet()).forEach(field -> {
            if (!typed(field.getKey())) return;
            field.getValue().run();
            field.getKey().putClientProperty(FILLED, field.getKey().getText());
        });
        if (old) rebuildSetup();
    }

    private void toggleCell(String key) {
        if (running) { Toast.warn(this, "Wait for this run, or stop it first"); return; }
        Scenario.Block changed = ScenarioPlanner.mutation(scenario);
        if (changed == null || !changed.changes().contains(Scenario.Change.valueOf(key.substring(0, key.indexOf(':'))))) {
            Toast.info(this, "This kind of change is not used by the scenario. Add it in the editor.");
            return;
        }
        List<String> skipped = new ArrayList<>(setup.skippedCells());
        if (!skipped.remove(key)) skipped.add(key);
        changeSetup(setup.withSkippedCells(skipped));
        refreshPlan();
    }

    private void openResult(int number) {
        view.setSelected(View.RESULTS);
        results.selectResult(number);
        results.table.requestFocusInWindow(); // the Steps table that had it is gone
    }

    /** Texts, plan and step matrix of the scenario as it is now. */
    private void refreshPlan() {
        title.setText(scenario.name().isBlank() ? UNTITLED : scenario.name());
        about.setText(scenario.about().isBlank() ? " " : scenario.about().replaceAll("\\s+", " "));
        about.setToolTipText(Tooltips.text(scenario.about()));
        plan.rebuild(null);
        Scenario.Block changed = ScenarioPlanner.mutation(scenario);
        view.setSegmentEnabled(View.STEPS, changed != null);
        if (changed == null && view.getSelected() == View.STEPS) view.setSelected(View.PLAN);
        List<ScenarioPlanner.Cell> cells;
        try { cells = changed == null ? List.of() : planner.cells(changed.mutate(), setup); } catch (RuntimeException failure) { cells = List.of(); ioError("Could not list the steps of the flow", failure); }
        matrix.show(cells, changed == null ? List.of() : changed.changes());
        matrix.results(results.rows());
    }

    /** Names of the scenarios that pass this function. */
    private List<String> usedBy(String functionId) {
        List<String> names = new ArrayList<>();
        for (ScenarioFolder.Entry candidate : entries) {
            Scenario value = candidate.scenario();
            if (value == null) continue;
            ScenarioSetup used = value.id().equals(scenario.id()) ? setup : project.setup(value.id());
            Map<String, ScenarioSetup.Passed> passed = used.functions();
            if (used.before().equals(functionId) || value.functions().stream().map(fn -> passed.get(fn.name())).anyMatch(p -> p != null && functionId.equals(p.functionId()))) names.add(value.name());
        }
        return names;
    }

    /** Scenario id → its functions this project has not chosen a function for. */
    private Map<String, List<String>> missingFunctions() {
        java.util.Set<String> existing = project.functions().stream().map(ProjectFunction::id).collect(java.util.stream.Collectors.toSet());
        Map<String, List<String>> missing = new HashMap<>();
        for (ScenarioFolder.Entry candidate : entries) {
            if (candidate.scenario() == null) continue;
            boolean open = candidate.scenario().id().equals(scenario.id());
            Map<String, ScenarioSetup.Passed> passed = (open ? setup : project.setup(candidate.scenario().id())).functions();
            missing.put(candidate.scenario().id(), (open ? scenario : candidate.scenario()).functions().stream().map(Scenario.Fn::name)
                    .filter(name -> passed.get(name) == null || !existing.contains(passed.get(name).functionId())).toList());
        }
        return missing;
    }

    private void chooseFunction(Component anchor, Scenario.Fn required, ProjectFunction current) {
        List<ProjectFunction> functions = project.functions();
        List<String> labels = UniqueLabels.of(functions.stream().map(ProjectFunction::name).toList());
        List<ChooserPopup.Option> options = new ArrayList<>();
        for (int i = 0; i < functions.size(); i++) {
            ProjectFunction candidate = functions.get(i);
            String label = labels.get(i);
            options.add(new ChooserPopup.Option(label, signature(candidate), candidate == current, false,
                    () -> pick(required, candidate)).inGroup("Project functions"));
        }
        options.add(new ChooserPopup.Option("New function from a flow…", "Connect a flow of Flowise or Manual Testing", false, true,
                () -> FunctionDialog.show(this, null, required, flows).ifPresent(function -> storeAndBind(required, function))).inGroup("Actions"));
        if (current != null) options.add(new ChooserPopup.Option("Edit…", current.name(), false, true,
                () -> FunctionDialog.show(this, functionsView.latest(current), required, flows).ifPresent(function -> storeAndBind(required, function))).inGroup("Actions"));
        if (current != null) options.add(new ChooserPopup.Option("Clear", "Remove this binding", false, true,
                () -> clearBinding(required.name())).inGroup("Actions"));
        ChooserPopup.show(anchor, "Choose " + required.name(), required.signature(), options);
    }

    private List<FlowDefinition> safeFlows() {
        try { return flows.all(); } catch (RuntimeException failure) { ioError("Could not read the flows", failure); return List.of(); }
    }

    static String signature(ProjectFunction function) {
        return function.name() + "(" + String.join(", ", function.params().keySet()) + ")"
                + (function.returns().isEmpty() ? "" : " → " + String.join(", ", function.returns().keySet()));
    }

    /** A function with too few parameters or results is completed first; what it already has stays for the other scenarios. */
    private void pick(Scenario.Fn required, ProjectFunction chosen) {
        ProjectFunction function = functionsView.latest(chosen);
        if (function.params().size() >= required.params().size() && function.returns().size() >= required.returns().size()) bind(required, function);
        else FunctionDialog.show(this, function, required, flows).ifPresent(completed -> storeAndBind(required, completed));
    }

    void storeAndBind(Scenario.Fn required, ProjectFunction function) {
        String id = scenario.id();
        functionsView.store(function, failure -> {
            if (failure != null) {
                ioError("Could not store the function “" + function.name() + "”", failure);
                FunctionDialog.show(this, function, required, flows, "Not stored: " + message(failure)).ifPresent(again -> storeAndBind(required, again));
            } else if (scenario.id().equals(id) && !running) bind(required, function);
            else Toast.info(this, "Stored the function “" + function.name() + "”. It is not chosen for " + required.name() + " yet"); // the user went on meanwhile
        });
    }

    /** Changes the project's functions off the EDT; {@code after} gets null, or why it failed. */
    private void changeFunctions(Runnable change, Consumer<RuntimeException> after) {
        writeProject(() -> {
            RuntimeException failure = null;
            try { change.run(); } catch (RuntimeException failed) { failure = failed; }
            RuntimeException why = failure;
            SwingUtilities.invokeLater(() -> {
                if (closed) return;
                after.accept(why);
                if (why == null) projectChanged();
            });
        });
    }

    void bind(Scenario.Fn required, ProjectFunction function) {
        Map<String, String> names = mapping(required, function);
        if (names == null) return;
        commitSetupFields();
        Map<String, ScenarioSetup.Passed> bindings = new LinkedHashMap<>(setup.functions());
        bindings.put(required.name(), new ScenarioSetup.Passed(function.id(), names));
        changeSetup(setup.withFunctions(bindings));
        projectChanged(); // the function itself may have changed while the binding stayed the same
    }

    private Map<String, String> mapping(Scenario.Fn required, ProjectFunction function) {
        List<String> requiredNames = new ArrayList<>(required.params());
        requiredNames.addAll(required.returns());
        boolean same = required.params().stream().allMatch(function.params()::containsKey)
                && required.returns().stream().allMatch(function.returns()::containsKey);
        if (same) return Map.of();
        if (required.params().size() <= 1 && function.params().size() == required.params().size()
                && required.returns().size() <= 1 && function.returns().size() == required.returns().size()) { // nothing to choose
            Map<String, String> only = new LinkedHashMap<>();
            required.params().forEach(name -> only.put(name, function.params().keySet().iterator().next()));
            required.returns().forEach(name -> only.put(name, function.returns().keySet().iterator().next()));
            return only;
        }
        JPanel form = new JPanel(new java.awt.GridBagLayout());
        Map<String, JComboBox<String>> fields = new LinkedHashMap<>();
        int row = 0;
        for (String name : requiredNames) {
            List<String> choices = required.params().contains(name) ? new ArrayList<>(function.params().keySet())
                    : new ArrayList<>(function.returns().keySet());
            JComboBox<String> combo = new JComboBox<>(choices.toArray(String[]::new));
            if (choices.contains(name)) combo.setSelectedItem(name);
            java.awt.GridBagConstraints left = new java.awt.GridBagConstraints();
            left.gridx = 0; left.gridy = row; left.anchor = java.awt.GridBagConstraints.WEST; left.insets = new java.awt.Insets(3, 3, 3, 8);
            form.add(new JLabel(name), left);
            java.awt.GridBagConstraints right = new java.awt.GridBagConstraints();
            right.gridx = 1; right.gridy = row++; right.weightx = 1; right.fill = java.awt.GridBagConstraints.HORIZONTAL;
            form.add(combo, right);
            fields.put(name, combo);
        }
        if (!FormDialogs.showForm(this, form, "Map function names", "scenario.functionMapping")) return null;
        Map<String, String> names = new LinkedHashMap<>();
        for (Map.Entry<String, JComboBox<String>> field : fields.entrySet()) {
            if (field.getValue().getSelectedItem() == null) {
                Toast.warn(this, "Connect every name");
                return null;
            }
            String target = field.getValue().getSelectedItem().toString();
            if (!field.getKey().equals(target)) names.put(field.getKey(), target);
        }
        return names;
    }

    private void clearBinding(String name) {
        commitSetupFields();
        Map<String, ScenarioSetup.Passed> bindings = new LinkedHashMap<>(setup.functions());
        bindings.remove(name);
        changeSetup(setup.withFunctions(bindings));
        rebuildSetup();
        refreshPlan();
    }

    /** The people of the project by unique name, after "nobody in particular". */
    static List<Person> choices(Supplier<List<Person>> people, String none) {
        List<Person> values;
        try { values = List.copyOf(people.get()); } catch (RuntimeException failure) {
            values = List.of();
            CorestraLog.report(CorestraLog.Area.SCENARIOS, "Scenarios", "Could not list the sessions: " + message(failure));
        }
        List<String> labels = UniqueLabels.of(values.stream().map(Person::name).toList());
        List<Person> choices = new ArrayList<>(List.of(new Person("", none)));
        for (int i = 0; i < values.size(); i++) choices.add(new Person(values.get(i).id(), labels.get(i)));
        return choices;
    }

    private void refreshPeople() {
        fillingPeople = true;
        me.removeAllItems();
        other.removeAllItems();
        choices(people, "As captured").forEach(me::addItem);
        choices(people, "Not chosen").forEach(other::addItem);
        selectPerson(me, setup.me(), GONE);
        selectPerson(other, setup.other(), GONE);
        fillingPeople = false;
    }

    private static void selectPerson(JComboBox<Person> combo, String id, String gone) {
        for (int i = 0; i < combo.getItemCount(); i++) if (combo.getItemAt(i).id().equals(id)) {
            combo.setSelectedIndex(i);
            return;
        }
        combo.addItem(new Person(id, gone)); // never shown as "As captured": that is not who would be sent
        combo.setSelectedIndex(combo.getItemCount() - 1);
    }

    private static final String GONE = "Deleted session";

    /** The planner's estimate, plus what only this page knows: a chosen person that no longer exists. */
    private ScenarioPlanner.Estimate estimate(Scenario scenario, ScenarioSetup setup, java.util.Set<String> known) {
        ScenarioPlanner.Estimate value = planner.estimate(scenario, setup);
        if (known.contains(setup.me()) && (!ScenarioPlanner.usesOther(scenario) || known.contains(setup.other()))) return value;
        List<String> problems = new ArrayList<>(value.problems());
        problems.add("The session chosen under Run as was deleted; choose another");
        return new ScenarioPlanner.Estimate(problems, value.cases(), value.requests(), value.deciding(), value.again());
    }

    private java.util.Set<String> knownPeople() {
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (int i = 0; i < me.getItemCount(); i++) if (!me.getItemAt(i).name().equals(GONE)) ids.add(me.getItemAt(i).id());
        return ids;
    }

    private void peopleChanged() {
        if (fillingPeople || running) return;
        Person mine = (Person) me.getSelectedItem(), theirs = (Person) other.getSelectedItem();
        changeSetup(setup.withPeople(mine == null ? "" : mine.id(), theirs == null ? "" : theirs.id()));
    }

    private void select(ScenarioCanvas.Selection selected) {
        forms.commitPending();
        selection = selected;
        rebuildEditor();
    }

    /** Builds the cards and the open form again from the scenario as it is now. */
    private void rebuildEditor() {
        forms.commitPending(); // text typed next to the control that caused this
        forms.reset();
        canvas.rebuild(selection);
        SwingUtilities.invokeLater(() -> { // the card that had the focus is gone: keep Ctrl+Z working
            Component owner = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
            if (editor.isShowing() && (owner == null || !SwingUtilities.isDescendingFrom(owner, editor))) editor.requestFocusInWindow();
        });
    }

    private void edit(Scenario next, String field, boolean typing) {
        if (running || bundled() || next.equals(scenario)) return;
        if (!typing) commitSetupFields(); // the fields are built again below
        history().record(scenario, field, typing);
        scenario = next;
        dirty = true;
        autosave.restart();
        if (typing) canvas.refreshTitles();
        else {
            rebuildEditor();
            rebuildSetup();
        }
        refreshPlan();
        scheduleEstimate();
        updateActions();
    }

    /** An edit that moves cards; {@code then} is the card open afterwards. */
    private void restructure(Scenario next, ScenarioCanvas.Selection then) {
        if (running || bundled() || next.equals(scenario)) return;
        selection = then;
        edit(next, "blocks", false);
    }

    private void changeSetup(ScenarioSetup next) {
        if (running || next.equals(setup)) return;
        setup = next;
        setupDirty = true;
        setupSave.restart();
        scheduleEstimate();
        updateStatus();
    }

    void addBlock(Scenario.Block block, List<Integer> path) {
        forms.commitPending();
        restructure(scenario.withRun(BlockTree.insert(scenario.run(), path, block)), new ScenarioCanvas.Selection(false, path));
    }

    void moveBlock(List<Integer> from, List<Integer> to) {
        forms.commitPending();
        BlockTree.Moved moved = BlockTree.move(scenario.run(), from, to);
        if (moved != null) restructure(scenario.withRun(moved.blocks()), new ScenarioCanvas.Selection(false, moved.path()));
    }

    void deleteBlock(List<Integer> path) {
        forms.commitPending();
        if (BlockTree.get(scenario.run(), path) != null) restructure(scenario.withRun(BlockTree.remove(scenario.run(), path)), null);
    }

    private void addRule(Scenario.Rule rule, int before) {
        forms.commitPending();
        List<Scenario.Rule> rules = new ArrayList<>(scenario.rules());
        int at = Math.clamp(before, 0, rules.size());
        rules.add(at, rule);
        restructure(scenario.withRules(rules), new ScenarioCanvas.Selection(true, List.of(at)));
    }

    private void moveRule(int from, int before) {
        forms.commitPending();
        if (from < 0 || from >= scenario.rules().size()) return;
        List<Scenario.Rule> rules = new ArrayList<>(scenario.rules());
        Scenario.Rule rule = rules.remove(from);
        int at = Math.clamp(before - (before > from ? 1 : 0), 0, rules.size());
        rules.add(at, rule);
        restructure(scenario.withRules(rules), new ScenarioCanvas.Selection(true, List.of(at)));
    }

    private void deleteRule(int index) {
        forms.commitPending();
        if (index < 0 || index >= scenario.rules().size()) return;
        List<Scenario.Rule> rules = new ArrayList<>(scenario.rules());
        rules.remove(index);
        restructure(scenario.withRules(rules), null);
    }

    private void renameDeclaredFunction(String oldName, String newName, Scenario.Fn replacement) {
        if (running || bundled()) return;
        commitSetupFields();
        ScenarioRefactor.Renamed renamed = ScenarioRefactor.function(scenario, setup, oldName, newName);
        List<Scenario.Fn> functions = new ArrayList<>(renamed.scenario().functions());
        for (int i = 0; i < functions.size(); i++) if (functions.get(i).name().equals(newName)) functions.set(i, replacement);
        Map<String, ScenarioSetup.Passed> bindings = new LinkedHashMap<>(setup.functions());
        bindings.putAll(renamed.setup().functions()); // the old name stays bound, so undoing the rename needs no new choice
        setup = renamed.setup().withFunctions(bindings);
        setupDirty = true;
        setupSave.restart();
        edit(renamed.scenario().withFunctions(functions), "functions", false);
    }

    private void removeDeclaredFunction(String name) {
        boolean used = usesFunction(scenario.run(), name) || scenario.rules().stream().flatMap(rule -> rule.value().stream())
                .anyMatch(term -> term.call().equals(name)) || setup.functions().containsKey(name);
        if (used && !MessageDialogs.confirm(editor, "“" + name + "” is used by this scenario. Remove its declaration?",
                "Remove function", "Remove function", "Keep")) return;
        List<Scenario.Fn> functions = scenario.functions().stream().filter(function -> !function.name().equals(name)).toList();
        edit(scenario.withFunctions(functions), "functions", false);
    }

    private static boolean usesFunction(List<Scenario.Block> blocks, String name) {
        for (Scenario.Block block : blocks) if (name.equals(block.function()) || usesFunction(block.blocks(), name)) return true;
        return false;
    }

    private void scheduleEstimate() {
        long generation = estimateGeneration.incrementAndGet();
        Scenario snapshot = scenario;
        ScenarioSetup setupSnapshot = setup;
        java.util.Set<String> known = knownPeople();
        background.execute(() -> {
            ScenarioPlanner.Estimate next;
            List<String> names = List.of();
            try {
                next = estimate(snapshot, setupSnapshot, known);
                if (next.problems().isEmpty()) names = runner.cases(snapshot, setupSnapshot, 500);
            } catch (RuntimeException failure) { next = new ScenarioPlanner.Estimate(List.of(message(failure)), 0, 0); }
            ScenarioPlanner.Estimate value = next;
            List<String> cases = names;
            SwingUtilities.invokeLater(() -> {
                if (closed || generation != estimateGeneration.get() || scenario != snapshot || setup != setupSnapshot) return;
                estimate = value;
                results.plan(cases, value.cases());
                updateActions();
            });
        });
    }

    private void updateActions() {
        boolean ready = estimate.problems().isEmpty();
        run.setEnabled(running || ready);
        run.setToolTipText(Tooltips.text(running ? "Stop this run" : ready ? "Run this scenario" : String.join("\n", estimate.problems())));
        undo.setEnabled(!running && !bundled() && history().canUndo());
        redo.setEnabled(!running && !bundled() && history().canRedo());
        library.list.setEnabled(!running);
        create.setEnabled(!running);
        create.setToolTipText(running ? "A run is going on. Stop it or wait" : null);
        library.state(missingFunctions(), running ? scenario.id() : null);
        edit.setText(bundled() ? "Duplicate to edit" : "Edit");
        edit.setEnabled(!running);
        canvas.setEditing(!running);
        decidingLabel.setText("requests, or when " + (estimate.deciding().size() == 1 ? estimate.deciding().keySet().iterator().next() : "a step that decides") + " was sent");
        setupControls.forEach(component -> component.setEnabled(!running));
        updateStatus();
    }

    private boolean overDeciding() { return setup.maxDeciding() > 0 && estimate.deciding().values().stream().anyMatch(times -> times > setup.maxDeciding()); }

    /** The step that moves the money comes first: how often it is sent is what a tester has to agree to. */
    private String deciding() {
        return estimate.deciding().entrySet().stream().map(step -> step.getKey() + " is sent up to " + step.getValue() + (step.getValue() == 1 ? " time" : " times")
                + (estimate.again().contains(step.getKey()) ? ", or more" : "")
                + (setup.maxDeciding() > 0 && step.getValue() > setup.maxDeciding() ? " (stops at " + setup.maxDeciding() + ")" : "") + " · ").collect(java.util.stream.Collectors.joining());
    }

    private void updateStatus() {
        String text;
        String reason = String.join("; ", java.util.stream.Stream.of(fileProblem, setupProblem.isBlank() ? "" : "what this project fills in: " + setupProblem).filter(part -> !part.isBlank()).toList());
        boolean failed = !reason.isBlank();
        for (InlineMessage message : notSaved) { message.setMessage("Not saved: " + reason); message.setVisible(failed); }
        saved.setText(failed ? "Not saved" : dirty || setupDirty ? "Saving…" : "Saved");
        saved.setForeground(failed ? UiPalette.Tone.BAD.foreground() : UiPalette.muted());
        boolean ready = estimate.problems().isEmpty();
        status.setIcon(new ToneDot(running ? UiPalette.Tone.INFO : ready ? UiPalette.Tone.OK : UiPalette.Tone.WARN));
        if (running) text = (batch == null ? "" : "Scenario " + batch.started + " of " + batch.total + " · ") + (progress == null ? "Running…" : "Running · " + progress.cases() + " cases · "
                + progress.requests() + " requests · " + progress.running());
        else if (!estimate.problems().isEmpty()) text = "Not ready: " + estimate.problems().getFirst();
        else text = "Ready · " + deciding() + estimate.cases() + (estimate.cases() == 1 ? " case, about " : " cases, about ") + estimate.requests() + " requests"
                + (estimate.requests() > setup.maxRequests() ? ", but it stops after " + setup.maxRequests() : "");
        if (!running && ready && (estimate.requests() > setup.maxRequests() || overDeciding())) status.setIcon(new ToneDot(UiPalette.Tone.WARN));
        status.setText(text);
        status.setToolTipText(Tooltips.text(!estimate.problems().isEmpty() ? String.join("\n", estimate.problems()) : estimate.deciding().isEmpty() || running ? text
                : text + "\nAfter a sign-in in the middle, the request that found the session ended is sent once more"
                + (estimate.again().isEmpty() ? "" : "\n“Or more”: an If/Then rule can send it again, or an answer says how often to repeat")));
    }

    private void toggleRun() {
        long now = System.currentTimeMillis();
        if (now - runButtonChangedAt < 400) return;
        if (running) stopRun(); else flushThen(() -> testNow(null));
    }

    /** The estimate on screen may be older than a value committed by this very click. */
    private void testNow(String only) {
        if (functionsView.trying()) { Toast.warn(this, "A function is being tried; wait for it or stop it"); return; }
        estimate = estimate(scenario, setup, knownPeople());
        updateActions();
        if (estimate.problems().isEmpty()) startRun(only); else Toast.warn(this, estimate.problems().getFirst());
    }

    /** One case once more, with the scenario and setup as they are now; the rows already there stay. */
    private void runAgain(String label) {
        if (running) Toast.warn(this, "Wait for this run, or stop it first"); else flushThen(() -> testNow(label));
    }

    private void startRun(String only) {
        if (running) return;
        int offset = only == null ? 0 : results.rows().stream().mapToInt(ScenarioResult::number).max().orElse(0);
        long id = runGeneration.incrementAndGet();
        Scenario snapshot = scenario;
        ScenarioSetup setupSnapshot = setup;
        running = true;
        tested = snapshot;
        runningOnly = only;
        progress = null;
        if (batch == null || batch.started == 1) runButtonChangedAt = System.currentTimeMillis(); // between two of a batch the button stays Stop
        run.setText("■ Stop");
        run.setRunning(true);
        if (only == null) {
            earlier = kept.get(snapshot.id()); // stays known until this run has ended
            results.begin(snapshot.name(), snapshot.about(), earlier == null ? Map.of() : earlier.known());
            matrix.results(List.of());
        }
        view.setSelected(View.RESULTS);
        if (drawer != null && drawer.isOpen() && !drawer.isPinned()) drawer.dispose(); // it would cover the results
        updateActions();
        runThread = new Thread(() -> {
            ScenarioRunner.Summary summary;
            try {
                summary = runner.run(snapshot, setupSnapshot, only,
                        result -> runEvents.add(new RunEvent.Result(id, only == null ? result : new ScenarioResult(offset + result.number(), ScenarioRun.AGAIN + result.label(),
                                result.cell(), result.verdict(), result.reasons(), result.values(), result.sent(), result.focus()))),
                        value -> runEvents.add(new RunEvent.Progress(id, value)));
            } catch (Throwable failure) { // whatever it was, the page must not stay on "Running"
                summary = new ScenarioRunner.Summary(Thread.currentThread().isInterrupted() ? ScenarioRunner.End.STOPPED
                        : ScenarioRunner.End.FAILED, 0, 0, message(failure));
            }
            runEvents.add(new RunEvent.End(id, summary));
        }, "corestra-scenario-run");
        runThread.setDaemon(true);
        runThread.start();
        CorestraLog.info(CorestraLog.Area.SCENARIOS, scenario.name(), only == null ? "Scenario run started" : "Case run again: " + only, "");
    }

    private void stopRun() {
        Thread thread = runThread;
        if (batch != null) batch.stopped = true; // also when the running scenario has just ended by itself
        if (thread != null) {
            thread.interrupt();
            run.setText("Stopping…");
        }
    }

    private void drainRunEvents(ActionEvent ignored) {
        long current = runGeneration.get();
        List<ScenarioResult> added = new ArrayList<>();
        RunEvent event;
        ScenarioRunner.Summary ended = null;
        while ((event = runEvents.poll()) != null) {
            if (event.id() != current) continue;
            if (event instanceof RunEvent.Result result) added.add(result.value());
            else if (event instanceof RunEvent.Progress update) progress = update.value();
            else if (event instanceof RunEvent.End end) ended = end.value();
        }
        if (!added.isEmpty()) {
            results.add(added);
            matrix.results(results.rows());
        }
        if (ended != null) endRun(ended);
        else if (running) updateStatus();
    }

    private void endRun(ScenarioRunner.Summary summary) {
        running = false;
        runThread = null;
        runButtonChangedAt = System.currentTimeMillis();
        run.setText("▶ Test");
        run.setRunning(false);
        ScenarioRunner.Summary ofThisRun = summary;
        if (runningOnly != null && results.summary() != null) { // the rows are still those of the whole run, so is what is said about them
            ScenarioRunner.Summary whole = results.summary();
            java.util.Set<String> doubts = new java.util.LinkedHashSet<>(whole.warnings());
            if (summary.end() == ScenarioRunner.End.FAILED) doubts.add("Running “" + runningOnly + "” again did not finish: " + summary.note());
            doubts.addAll(summary.warnings());
            summary = new ScenarioRunner.Summary(whole.end(), whole.cases(), whole.requests(), whole.note(), List.copyOf(doubts));
        }
        long now = System.currentTimeMillis();
        List<ScenarioResult> judged = new ScenarioRun(now, summary, results.rows(), Map.of()).judged();
        long proven = count(judged, ScenarioResult.Verdict.PROVEN), check = count(judged, ScenarioResult.Verdict.CHECK), unanswered = count(judged, ScenarioResult.Verdict.NO_ANSWER);
        ScenarioRun ended = ended(summary, now);
        earlier = null;
        results.finish(ended.summary(), now);
        keep(tested.id(), ended);
        storeRun(tested.id(), ended);
        library.outcome(tested.id(), outcome(ended));
        String prefix = switch (summary.end()) {
            case DONE -> "Done";
            case STOPPED -> "Stopped";
            case REQUEST_LIMIT -> summary.note().isBlank() ? "Request limit reached" : summary.note();
            case FAILED -> "Failed";
        };
        String done = prefix + " · " + summary.cases() + (summary.cases() == 1 ? " case · " : " cases · ") + count(summary.requests()) + " · "
                + proven + " broken, " + check + " to check" + (unanswered > 0 ? ", " + unanswered + " without a verdict" : "")
                + (results.changed() > 0 ? " · " + results.changed() + " not as before" : "");
        if (runningOnly != null) done = (ofThisRun.end() == ScenarioRunner.End.DONE ? "Ran again" : "Ran again, not finished") + " · " + runningOnly + " · " + count(ofThisRun.requests())
                + (results.rows().isEmpty() ? "" : " · " + ResultsView.verdict(results.rows().getLast().verdict()));
        if (runningOnly != null && !results.rows().isEmpty()) results.selectResult(results.rows().getLast().number());
        updateActions();
        status.setText(done);
        status.setIcon(new ToneDot(proven > 0 ? UiPalette.Tone.BAD : check + unanswered + summary.warnings().size() > 0 || summary.end() != ScenarioRunner.End.DONE ? UiPalette.Tone.WARN : UiPalette.Tone.OK));
        status.setToolTipText(Tooltips.text(done));
        CorestraLog.info(CorestraLog.Area.SCENARIOS, tested.name(), "Scenario run " + prefix.toLowerCase(), String.join("\n", java.util.stream.Stream.concat(java.util.stream.Stream.of(summary.note()), summary.warnings().stream()).filter(line -> !line.isBlank()).toList()));
        List<ScenarioResult> rows = results.rows();
        answerQuestion.offer(() -> rows.stream().flatMap(row -> row.sent().stream()).filter(sent -> !sent.dropped())
                .map(sent -> new dev.nquangit.corestra.http.answer.AnswerGuess.Sample(sent.request(), sent.status(), sent.response())).toList());
        if (batch != null) nextOfBatch();
    }

    /** The run as it is kept: one that ended early keeps the earlier rows of the cases it did not reach. */
    private ScenarioRun ended(ScenarioRunner.Summary summary, long now) {
        ScenarioRun run = new ScenarioRun(now, summary, results.rows(), results.before());
        if (runningOnly != null || summary.end() == ScenarioRunner.End.DONE || earlier == null) return run;
        ScenarioRun whole = run.over(earlier, java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", java.util.Locale.ENGLISH).format(java.time.Instant.ofEpochMilli(earlier.at()).atZone(java.time.ZoneId.systemDefault())));
        int left = whole.rows().size() - run.rows().size();
        if (left == 0) return run;
        List<String> said = new ArrayList<>(summary.warnings());
        said.add("This run did not reach " + left + (left == 1 ? " case; its row is" : " cases; their rows are") + " from an earlier run");
        results.replaceRows(whole.rows());
        return new ScenarioRun(now, new ScenarioRunner.Summary(summary.end(), summary.cases(), summary.requests(), summary.note(), said), whole.rows(), run.before());
    }

    private static long count(List<ScenarioResult> rows, ScenarioResult.Verdict verdict) { return rows.stream().filter(row -> row.verdict() == verdict).count(); }

    /** What the list says about a run. */
    static ScenarioLibrary.Outcome outcome(ScenarioRun run) {
        List<ScenarioResult> judged = run.judged();
        long proven = count(judged, ScenarioResult.Verdict.PROVEN), check = count(judged, ScenarioResult.Verdict.CHECK);
        return proven > 0 ? new ScenarioLibrary.Outcome(proven + " broken", UiPalette.Tone.BAD)
                : check > 0 ? new ScenarioLibrary.Outcome(check + " to check", UiPalette.Tone.WARN)
                : count(judged, ScenarioResult.Verdict.NO_ANSWER) > 0 ? new ScenarioLibrary.Outcome("No verdict", UiPalette.Tone.WARN)
                : !run.summary().warnings().isEmpty() ? new ScenarioLibrary.Outcome("In doubt", UiPalette.Tone.WARN)
                : run.summary().end() == ScenarioRunner.End.DONE ? new ScenarioLibrary.Outcome("OK", UiPalette.Tone.OK) : new ScenarioLibrary.Outcome("Stopped", UiPalette.Tone.MUTED);
    }

    private void keep(String id, ScenarioRun run) {
        kept.put(id, run);
        long size = kept.values().stream().mapToLong(ScenarioRun::textSize).sum();
        for (String old : List.copyOf(kept.keySet())) {
            if (size <= KEPT_TEXT || old.equals(id)) break;
            ScenarioRun full = kept.get(old);
            size -= full.textSize();
            kept.replace(old, full.withoutTexts());
        }
    }

    private void storeRun(String id, ScenarioRun run) {
        writeProject(() -> {
            try { project.saveRun(id, run); }
            catch (RuntimeException failure) { SwingUtilities.invokeLater(() -> ioError("The results stay on screen, but could not be stored with the project", failure)); }
        });
    }

    /** Lists every scenario with its number of cases, or why it cannot run yet; the ready ones are ticked. */
    private void chooseBatch() {
        if (running) return;
        flushThen(() -> {
            List<ScenarioFolder.Entry> all = entries.stream().filter(candidate -> candidate.scenario() != null)
                    .sorted(java.util.Comparator.comparing(ScenarioFolder.Entry::bundled)).toList();
            java.util.Set<String> known = knownPeople();
            background.execute(() -> {
                List<BatchPicker.Candidate> candidates = new ArrayList<>();
                for (ScenarioFolder.Entry candidate : all) {
                    ScenarioPlanner.Estimate value;
                    int limit = 0;
                    try {
                        ScenarioSetup its = project.setup(candidate.scenario().id());
                        limit = its.maxRequests();
                        value = estimate(candidate.scenario(), its, known);
                    }
                    catch (RuntimeException failure) { value = new ScenarioPlanner.Estimate(List.of(message(failure)), 0, 0); }
                    candidates.add(new BatchPicker.Candidate(candidate, value, limit));
                }
                SwingUtilities.invokeLater(() -> { if (!closed && !running) startBatch(BatchPicker.ask(this, candidates)); });
            });
        });
    }

    void startBatch(List<ScenarioFolder.Entry> chosen) {
        if (chosen.isEmpty() || running) return;
        if (functionsView.trying()) { Toast.warn(this, "A function is being tried; wait for it or stop it"); return; }
        flushThen(() -> { // the first one may take the place of a scenario just edited
            batch = new Batch(chosen);
            nextOfBatch();
        });
    }

    /** Opens and tests the next scenario of the batch; after the last one, or a Stop, says how all of them went. */
    private void nextOfBatch() {
        while (!batch.stopped && !batch.waiting.isEmpty()) {
            ScenarioFolder.Entry next = newest(batch.waiting.poll());
            batch.started++;
            if (!ScenarioLibrary.same(next, entry)) open(next, next.scenario());
            estimate = estimate(scenario, setup, knownPeople());
            if (estimate.problems().isEmpty()) { batch.tested.add(next); startRun(null); return; }
            batch.skipped.add(scenario.name() + " (" + estimate.problems().getFirst() + ")");
        }
        Batch done = batch;
        batch = null;
        done.waiting.forEach(left -> done.skipped.add(left.scenario().name()));
        List<String> lines = done.tested.stream().map(tested -> tested.scenario().name() + ": " + outcome(kept.get(tested.scenario().id())).text()).toList();
        long found = done.tested.stream().filter(tested -> found(tested) > 0).count();
        String text = (done.stopped ? "Stopped after " : "Tested ") + done.tested.size() + (done.tested.size() == 1 ? " scenario: " : " scenarios: ") + found + " with findings"
                + (done.skipped.isEmpty() ? "" : ". Not tested: " + String.join(", ", done.skipped));
        done.tested.stream().filter(tested -> found(tested) > 0).max(java.util.Comparator.comparingInt(ScenariosPanel.this::found)).filter(best -> !ScenarioLibrary.same(best, entry)).ifPresent(best -> open(best, best.scenario()));
        if (done.skipped.isEmpty()) Toast.success(this, text); else Toast.warn(this, text);
        CorestraLog.info(CorestraLog.Area.SCENARIOS, "Scenarios", text, String.join("\n", lines));
    }

    /** 2 = a rule broken, 1 = something to check, 0 = neither. */
    private int found(ScenarioFolder.Entry tested) {
        List<ScenarioResult> rows = kept.get(tested.scenario().id()).rows();
        return count(rows, ScenarioResult.Verdict.PROVEN) > 0 ? 2 : count(rows, ScenarioResult.Verdict.CHECK) > 0 ? 1 : 0;
    }

    private static final class Batch {
        final java.util.ArrayDeque<ScenarioFolder.Entry> waiting;
        final List<ScenarioFolder.Entry> tested = new ArrayList<>();
        final List<String> skipped = new ArrayList<>();
        final int total;
        int started;
        boolean stopped;
        Batch(List<ScenarioFolder.Entry> chosen) { waiting = new java.util.ArrayDeque<>(chosen); total = chosen.size(); }
    }

    private static String count(int requests) { return requests + (requests == 1 ? " request" : " requests"); }

    private void undo() {
        forms.commitPending();
        if (canvas.dragging() || running || bundled() || !history().canUndo()) return;
        commitSetupFields();
        scenario = history().undo(scenario);
        changedByHistory();
    }

    private void redo() {
        forms.commitPending();
        if (canvas.dragging() || running || bundled() || !history().canRedo()) return;
        commitSetupFields();
        scenario = history().redo(scenario);
        changedByHistory();
    }

    private void changedByHistory() {
        dirty = true;
        autosave.restart();
        selection = null;
        forms.reset();
        canvas.rebuild(null);
        rebuildSetup();
        refreshPlan();
        scheduleEstimate();
        updateActions();
    }

    private ScenarioHistory<Scenario> history() {
        return histories.computeIfAbsent(scenario.id(), ignored -> new ScenarioHistory<>(100));
    }

    private void newScenario() {
        Scenario fresh = Scenario.create(UUID.randomUUID().toString(), UNTITLED);
        flushThen(() -> {
            // One that was begun and never touched is used again, so pressing twice leaves no empty files behind.
            ScenarioFolder.Entry untouched = entries.stream().filter(each -> !each.bundled() && each.scenario() != null
                    && each.scenario().equals(Scenario.create(each.scenario().id(), UNTITLED))).findFirst().orElse(null);
            library.begun();
            open(untouched, untouched == null ? fresh : untouched.scenario());
            if (untouched == null) autosave.restart();
            openEditor(null);
        });
    }

    /** "Test this flow": the questions this flow can be asked. Filled when it opens, because that reads every request of the flow. */
    public JMenu testMenu(FlowDefinition flow, Runnable show) {
        JMenu menu = new JMenu("Test this flow");
        menu.addMenuListener(new javax.swing.event.MenuListener() {
            @Override public void menuSelected(javax.swing.event.MenuEvent event) {
                if (menu.getItemCount() > 0) return;
                FlowDefinition sent = flows.resolve(flow.id()).orElse(flow);
                for (FlowQuestion question : FlowQuestion.values()) {
                    String why = question.whyNot(sent);
                    if (why.isEmpty() && question == FlowQuestion.OTHER_PERSON && choices(people, "").size() < 2) why = "add a second user under Authentication first";
                    JMenuItem item = new JMenuItem(question.text() + (why.isEmpty() ? "" : " (" + why + ")"));
                    item.setEnabled(why.isEmpty());
                    item.setToolTipText("Opens a scenario for this question. Nothing is sent until you press Test.");
                    item.addActionListener(chosen -> { show.run(); ask(sent, question); });
                    menu.add(item);
                }
            }
            @Override public void menuDeselected(javax.swing.event.MenuEvent event) { }
            @Override public void menuCanceled(javax.swing.event.MenuEvent event) { }
        });
        return menu;
    }

    /** Opens the scenario that puts {@code question} to {@code flow}, and makes it when there is none yet. Sends nothing. */
    void ask(FlowDefinition flow, FlowQuestion question) {
        if (running) { Toast.warn(this, "A run is going on, so nothing was opened. Stop it or wait, then ask again"); return; }
        flushThen(() -> {
            ScenarioFolder source = folder;
            String back = scenario.id();
            writeProject(() -> {
                String id = question.scenarioId(flow);
                ProjectFunction made = null;
                try {
                    ScenarioFolder.Entry found = source.list().stream().filter(each -> each.scenario() != null && each.problem().isBlank() && each.scenario().id().equals(id)).findFirst().orElse(null);
                    ScenarioSetup before = found == null ? ScenarioSetup.empty() : project.setup(id);
                    boolean unbound = found != null && found.scenario().function(FlowQuestion.ACTION) != null && !before.functions().containsKey(FlowQuestion.ACTION);
                    if (found == null || unbound) { // the file may come from another project, or its function was deleted
                        FlowQuestion.Draft draft = question.draft(flow, project.functions());
                        if (project.function(draft.function().id()).isEmpty()) project.saveFunction(made = draft.function());
                        Map<String, ScenarioSetup.Passed> functions = new LinkedHashMap<>(before.functions()); functions.putAll(draft.setup().functions());
                        project.saveSetup(id, before.equals(ScenarioSetup.empty()) ? draft.setup() : before.withFunctions(functions));
                        if (found == null) {
                            project.saveRun(id, null); // of a scenario deleted earlier
                            ScenarioFolder.Entry fresh = source.create(draft.scenario(), "");
                            ProjectFunction function = made;
                            SwingUtilities.invokeLater(() -> { forget(id); show(source, fresh, false, () -> Toast.show(this, UiPalette.Tone.OK, "Nothing was sent. Made the scenario “" + ChooserPopup.clip(fresh.scenario().name(), 40) + "”"
                                    + (function == null ? "" : " and the function “" + ChooserPopup.clip(function.name(), 25) + "”"), "Undo", () -> takeBack(source, fresh, function, back))); });
                            return;
                        }
                    }
                    String also = made == null ? "" : ". Made the function “" + ChooserPopup.clip(made.name(), 25) + "” for it";
                    SwingUtilities.invokeLater(() -> show(source, found, unbound, () -> Toast.info(this, "This was asked before, so its scenario was opened" + also)));
                } catch (IOException | RuntimeException failure) {
                    if (made != null) project.deleteFunction(made.id());
                    SwingUtilities.invokeLater(() -> ioError("Could not make a scenario for “" + flow.name() + "”", failure));
                }
            });
        });
    }

    /** @param bound its setup was changed in the project just now */
    private void show(ScenarioFolder source, ScenarioFolder.Entry next, boolean bound, Runnable after) {
        if (closed || source != folder) return;
        boolean same = scenario.id().equals(next.scenario().id());
        if (!same) replaceEntry(null, next); else if (bound) setup = project.setup(scenario.id()); // or the one on screen would be saved over it
        flushThen(() -> { // something may have been typed meanwhile
            if (same) open(entry, scenario); else open(next, next.scenario());
            projectChanged();
            updateActions();
            after.run();
        });
    }

    /** What was known of a deleted scenario; a new one for the same question has the same id. */
    private void forget(String id) { kept.remove(id); histories.remove(id); library.forget(id); }

    /** Undo of {@link #ask}: the scenario goes, and its function unless another scenario uses it by now. */
    private void takeBack(ScenarioFolder source, ScenarioFolder.Entry made, ProjectFunction function, String back) {
        if (running) { Toast.warn(this, "Not undone: a run is going on. Stop it or wait, then delete the scenario"); return; }
        if (closed || source != folder) return;
        String id = made.scenario().id();
        boolean open = scenario.id().equals(id), used = function != null && usedBy(function.id()).stream().anyMatch(name -> !name.equals(open ? scenario.name() : made.scenario().name()));
        ScenarioFolder.Entry target = open && entry != null ? entry : made;
        if (open) { if (drawer != null) drawer.dispose(); autosave.stop(); setupSave.stop(); dirty = false; setupDirty = false; }
        writeProject(() -> {
            try {
                source.delete(target);
                project.saveRun(id, null);
                project.saveSetup(id, ScenarioSetup.empty());
                if (function != null && !used) project.deleteFunction(function.id());
                SwingUtilities.invokeLater(() -> { forget(id);
                    Runnable last = () -> { projectChanged(); reloadFromDisk(open ? back : scenario.id()); };
                    if (open) last.run(); else flushThen(last); }); // what is typed is saved before the page is filled again
            } catch (IOException | RuntimeException failure) { SwingUtilities.invokeLater(() -> ioError("Could not undo “" + made.scenario().name() + "”", failure)); }
        });
    }

    private void duplicate(boolean thenEdit) {
        Scenario copy = scenario.withIdentity(UUID.randomUUID().toString(), scenario.name() + " (copy)");
        flushThen(() -> {
            ScenarioSetup same = setup; // the copy keeps its functions, people and inputs
            String group = bundled() || entry == null ? "" : entry.group();
            ScenarioFolder source = folder;
            writeProject(() -> {
                try {
                    project.saveSetup(copy.id(), same);
                    ScenarioFolder.Entry made = source.create(copy, group);
                    SwingUtilities.invokeLater(() -> {
                        if (closed || source != folder) return;
                        replaceEntry(null, made);
                        flushThen(() -> { // something may have been typed meanwhile
                            open(made, copy);
                            replaceEntry(null, made);
                            updateActions();
                            if (thenEdit) openEditor(null);
                        });
                    });
                } catch (IOException | RuntimeException failure) {
                    SwingUtilities.invokeLater(() -> ioError("Could not duplicate “" + scenario.name() + "”", failure));
                }
            });
        });
    }

    private void rename() {
        String name = MessageDialogs.showInputDialog(this, "Scenario name", scenario.name());
        if (name == null || name.isBlank()) return;
        edit(scenario.withIdentity(scenario.id(), name.strip()), "name", false);
    }

    /** Groups are the sub-folders of the scenario folder. */
    private void chooseGroup() {
        String current = entry == null ? "" : entry.group();
        List<ChooserPopup.Option> options = new ArrayList<>();
        options.add(new ChooserPopup.Option("My scenarios", "No group", current.isBlank(), false, () -> moveToGroup("")));
        for (String group : groups()) options.add(new ChooserPopup.Option(group, "", group.equals(current), false, () -> moveToGroup(group)));
        options.add(new ChooserPopup.Option("New group…", "Becomes a folder in the scenario folder", false, true, this::newGroup));
        ChooserPopup.show(library.list, "Move to group", scenario.name(), options);
    }

    private List<String> groups() {
        return entries.stream().filter(candidate -> !candidate.bundled()).map(ScenarioFolder.Entry::group)
                .filter(group -> !group.isBlank()).distinct().toList();
    }

    private void newGroup() {
        String typed = askGroupName("");
        if (typed != null) moveToGroup(groups().stream().filter(typed::equalsIgnoreCase).findFirst().orElse(typed));
    }

    /** Asks until the name can be a group; null = cancelled. */
    private String askGroupName(String name) {
        String problem = "";
        do {
            name = MessageDialogs.showInputDialog(this, problem.isEmpty() ? "Group name" : problem + ".\nGroup name", name);
            if (name == null) return null;
            problem = ScenarioFolder.groupProblem(name);
        } while (!problem.isEmpty());
        return name.strip();
    }

    private void renameGroup() {
        if (entry == null || entry.group().isBlank()) return;
        String old = entry.group();
        renameGroup(old, askGroupName(old));
    }

    private void renameGroup(String old, String next) {
        if (next == null || next.equals(old)) return;
        flushThen(() -> {
            ScenarioFolder source = folder;
            OpenFile inGroup = file;
            background.execute(() -> {
                try {
                    source.renameGroup(old, next);
                    inGroup.onDisk = source.afterRename(inGroup.onDisk, old, next); // edits made meanwhile are saved to the new place
                    SwingUtilities.invokeLater(() -> {
                        if (closed || source != folder) return;
                        reloadFromDisk(scenario.id(), true);
                        Toast.success(this, "Group renamed to " + next);
                    });
                } catch (IOException | RuntimeException failure) {
                    SwingUtilities.invokeLater(() -> ioError("Could not rename the group “" + old + "”", failure));
                }
            });
        });
    }

    void moveToGroup(String group) {
        if (running || bundled()) return;
        flushThen(() -> {
            ScenarioFolder.Entry target = entry;
            OpenFile moving = file;
            ScenarioFolder source = folder;
            if (target == null || target.group().equals(group)) return;
            background.execute(() -> {
                try {
                    ScenarioFolder.Entry from = moving.now(source), moved = source.move(from, group);
                    moving.onDisk = moved; // edits typed meanwhile stay and are saved to the new place
                    SwingUtilities.invokeLater(() -> {
                        if (closed || source != folder) return;
                        if (file == moving) entry = moved;
                        if (!ScenarioLibrary.same(from, target)) replaceEntry(target, moved); // renamed outside since that row was shown
                        replaceEntry(from, moved);
                        Toast.success(this, "Moved to " + ScenarioLibrary.group(moved));
                    });
                } catch (IOException | RuntimeException failure) {
                    SwingUtilities.invokeLater(() -> ioError("Could not move “" + target.scenario().name() + "”", failure));
                }
            });
        });
    }

    void deleteFile(ScenarioFolder.Entry chosen) {
        if (running || chosen == null || chosen.bundled()) return;
        boolean open = ScenarioLibrary.same(chosen, entry);
        String name = open ? scenario.name() : String.valueOf(chosen.path().getFileName());
        if (!MessageDialogs.confirm(this, "Delete “" + name + "” from the scenario folder?",
                "Delete scenario", "Delete scenario", "Keep")) return;
        ScenarioFolder.Entry target = open ? entry : chosen; // the open one may have been saved while the question was shown
        String id = target.scenario() == null || entries.stream().anyMatch(each -> !ScenarioLibrary.same(each, target) && each.scenario() != null
                && each.scenario().id().equals(target.scenario().id())) ? null : target.scenario().id(); // another file with this id still uses what is known of it
        writeProject(() -> {
            try {
                folder.delete(target);
                if (id != null) project.saveRun(id, null);
                SwingUtilities.invokeLater(() -> {
                    if (id != null) forget(id);
                    if (!open) { flushThen(() -> reloadFromDisk(scenario.id())); return; }
                    openNone();
                    reloadFromDisk(null);
                });
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> ioError("Could not delete scenario", failure));
            }
        });
    }

    private void importFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setMultiSelectionEnabled(true);
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        importFiles(java.util.Arrays.stream(chooser.getSelectedFiles()).map(java.io.File::toPath).toList());
    }

    /** Copies the files into the scenario folder. An id not used here yet stays, so functions chosen in an imported project still fit. */
    void importFiles(List<Path> paths) {
        if (running) { Toast.warn(this, "Wait for this run, or stop it first"); return; }
        flushThen(() -> {
            ScenarioFolder source = folder;
            background.execute(() -> {
                java.util.Set<String> used = new java.util.HashSet<>();
                source.list().forEach(known -> { if (known.scenario() != null) used.add(known.scenario().id()); });
                List<String> failed = new ArrayList<>();
                String last = null;
                int added = 0;
                for (Path path : paths) try {
                    Scenario imported = ScenarioFolder.read(Files.readString(path));
                    if (imported.id().isBlank() || !used.add(imported.id())) imported = imported.withIdentity(UUID.randomUUID().toString(), imported.name());
                    source.save(null, imported, false);
                    last = imported.id();
                    added++;
                } catch (IOException | RuntimeException failure) { failed.add(path.getFileName() + ": " + message(failure)); }
                String open = last;
                int count = added;
                SwingUtilities.invokeLater(() -> {
                    if (closed || source != folder) return;
                    if (count > 0) {
                        flushThen(() -> reloadFromDisk(open));
                        Toast.success(this, count == 1 ? "Imported 1 scenario" : "Imported " + count + " scenarios");
                    }
                    if (!failed.isEmpty()) ioError("Could not import " + (failed.size() == 1 ? "one file" : failed.size() + " files"), new IOException(String.join("; ", failed)));
                });
            });
        });
    }

    private void exportFile() {
        Path path = askFile(fileName(scenario.name()) + ".yaml", "Export scenario");
        if (path == null) return;
        Scenario snapshot = scenario;
        background.execute(() -> {
            try {
                Files.writeString(path, ScenarioFolder.write(snapshot));
                SwingUtilities.invokeLater(() -> Toast.success(this, "Exported to " + path.getFileName()));
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> ioError("Could not export scenario", failure));
            }
        });
    }

    /** Where to write a file; a file already there is only replaced after a yes. Null = cancelled. */
    private Path askFile(String suggested, String title) {
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new java.io.File(suggested));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return null;
        java.io.File file = chooser.getSelectedFile();
        return file.exists() && !MessageDialogs.confirm(this, "Replace “" + file.getName() + "”?", title, "Replace file", "Cancel") ? null : file.toPath();
    }

    private void saveReport() {
        Path file = askFile(fileName(scenario.name()) + "-results.md", "Save report");
        if (file == null) return;
        String name = scenario.name(), about = scenario.about();
        List<ScenarioResult> rows = results.rows();
        ScenarioRunner.Summary summary = results.summary();
        background.execute(() -> {
            try {
                Files.writeString(file, ScenarioReport.run(name, about, summary, rows));
                SwingUtilities.invokeLater(() -> Toast.success(this, "Report saved to " + file.getFileName()));
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> ioError("Could not save the report", failure));
            }
        });
    }

    private void chooseFolder() {
        JFileChooser chooser = new JFileChooser(folderPath.get().toFile());
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        useFolder(chooser.getSelectedFile().toPath());
    }

    void useFolder(Path next) {
        flushThen(() -> {
            setFolder.accept(next);
            folder = new ScenarioFolder(next);
            openNone(); // the open one belongs to the old folder
            reloadFromDisk(null);
        });
    }

    /** Until the folder has been read. */
    private void openNone() {
        open(null, Scenario.create(UUID.randomUUID().toString(), UNTITLED));
        dirty = false;
    }

    private static String fileName(String name) {
        String clean = name.strip().replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
        return clean.isBlank() ? "scenario" : clean;
    }

    void switchTo(ScenarioFolder.Entry next) {
        long mine = ++switches;
        if (ScenarioLibrary.same(next, entry) || running) return;
        if (next.scenario() == null) { // keep the one that works on screen
            Toast.warn(this, next.problem());
            SwingUtilities.invokeLater(this::selectOpenAgain);
            return;
        }
        flushThen(() -> {
            if (mine == switches) openListed(next); // else another row was clicked while this one waited for the save
        });
    }

    /** Opens the row, unless its folder was left or its file has gone while the click waited for a save. */
    private boolean openListed(ScenarioFolder.Entry clicked) {
        ScenarioFolder.Entry now = newest(clicked);
        if (listed == folder && entries.contains(now)) {
            if (!ScenarioLibrary.same(now, entry)) open(now, now.scenario());
            return true;
        }
        selectOpenAgain();
        return false;
    }

    /** The same file as it is listed now: a save may have replaced {@code known} since it was clicked. */
    private ScenarioFolder.Entry newest(ScenarioFolder.Entry known) {
        return entries.stream().filter(each -> each.scenario() != null && ScenarioLibrary.same(known, each)).findFirst().orElse(known);
    }

    /** Marks the open scenario in the list again, but not while a menu is open: its items are about the row it was opened on. */
    private void selectOpenAgain() {
        javax.swing.MenuSelectionManager menus = javax.swing.MenuSelectionManager.defaultManager();
        if (menus.getSelectedPath().length == 0) { library.show(entries, entry); return; }
        menus.addChangeListener(new javax.swing.event.ChangeListener() {
            @Override public void stateChanged(javax.swing.event.ChangeEvent event) {
                if (menus.getSelectedPath().length > 0) return;
                menus.removeChangeListener(this);
                SwingUtilities.invokeLater(ScenariosPanel.this::selectOpenAgain); // after the chosen item has run
            }
        });
    }

    private void open(ScenarioFolder.Entry nextEntry, Scenario next) {
        canvas.cancelDrag();
        boolean another = !next.id().equals(scenario.id());
        ScenarioFolder.Entry left = entry;
        if (!another && !ScenarioLibrary.same(left, nextEntry) && entries.stream().anyMatch(each -> ScenarioLibrary.same(each, left)))
            histories.remove(next.id()); // two files with one id: Undo must not bring the text of the other one
        entry = nextEntry;
        file = new OpenFile(nextEntry, entries);
        scenario = next;
        setup = project.setup(next.id());
        setupDirty = false;
        dirty = nextEntry == null;
        fileProblem = setupProblem = "";
        told.clear();
        selection = null;
        estimate = new ScenarioPlanner.Estimate(List.of("Checking scenario"), 0, 0);
        if (another) { // rows of another scenario would read as this one's
            ScenarioRun earlier = kept.get(next.id());
            if (earlier == null) results.clear(); else results.restore(next.name(), next.about(), earlier);
            view.setSelected(earlier == null ? View.PLAN : View.RESULTS);
        }
        if (bundled() && drawer != null) drawer.dispose();
        library.show(entries, entry);
        refreshPeople();
        forms.reset();
        canvas.rebuild(null);
        rebuildSetup();
        refreshPlan();
        scheduleEstimate();
        updateActions();
    }

    private boolean bundled() { return entry != null && entry.bundled(); }

    /** Scenarios whose stored run was looked up; used on the background thread only. */
    private final java.util.Set<String> restored = new java.util.HashSet<>();

    /**
     * The file the open scenario is saved to: the one answer to "which file is it, and what did Corestra last know of it". Saves
     * and moves keep it up to date on the background thread, so one that was asked for earlier still meets the right file.
     */
    private static final class OpenFile {
        /** As last read or written here; null = no file yet. */
        volatile ScenarioFolder.Entry onDisk;
        /** The files that were known when this one was last seen in its place. */
        volatile List<ScenarioFolder.Entry> listed;
        OpenFile(ScenarioFolder.Entry onDisk, List<ScenarioFolder.Entry> listed) { this.onDisk = onDisk; this.listed = listed; }

        /**
         * One that was moved outside is found again by its content, when only one new file can be it: an equal copy that was
         * already {@code listed} is another file and must not be written over. Background thread.
         */
        ScenarioFolder.Entry now(ScenarioFolder source) {
            ScenarioFolder.Entry known = onDisk;
            if (known == null || known.bundled() || known.scenario() == null || Files.exists(known.path())) return known;
            List<ScenarioFolder.Entry> equal = source.list().stream().filter(each -> !each.bundled() && each.stamp() == known.stamp() && each.scenario() != null
                    && each.scenario().id().equals(known.scenario().id()) && listed.stream().noneMatch(row -> ScenarioLibrary.same(row, each))).toList();
            return equal.size() == 1 ? onDisk = equal.getFirst() : known;
        }
    }

    void reloadFromDisk(String preferId) { reloadFromDisk(preferId, false); }

    /** @param keepOpen reads only the list again; the open scenario stays as it is on screen */
    private void reloadFromDisk(String preferId, boolean keepOpen) {
        long generation = loadGeneration.incrementAndGet();
        status.setText("Loading scenarios…");
        ScenarioFolder source = folder;
        if (listed != source) { // rows of another folder cannot be opened any more
            listed = source;
            entries = List.of();
            library.show(entries, entry);
        }
        OpenFile fileBefore = file;
        Scenario before = scenario;
        ScenarioSetup setupBefore = setup;
        List<String> typedBefore = typedTexts();
        // Opened, begun, changed or typed while the folder was read: the user goes on with it.
        java.util.function.BooleanSupplier movedOn = () -> keepOpen || scenario != before || setupDirty && setup != setupBefore || !typedTexts().isEmpty() && !typedTexts().equals(typedBefore);
        background.execute(() -> {
            try {
                ScenarioFolder.Entry known = fileBefore.now(source);
                List<ScenarioFolder.Entry> loaded = source.list();
                Map<String, ScenarioRun> stored = new LinkedHashMap<>();
                for (ScenarioFolder.Entry each : loaded) if (each.scenario() != null && restored.add(each.scenario().id()))
                    project.lastRun(each.scenario().id()).ifPresent(earlier -> stored.put(each.scenario().id(), earlier));
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    stored.forEach((id, earlier) -> { if (!kept.containsKey(id)) { keep(id, earlier); library.outcome(id, outcome(earlier)); } });
                    if (source != folder || generation != loadGeneration.get()) return;
                    entries = List.copyOf(loaded);
                    if (file == fileBefore) { entry = known; file.listed = entries; }
                    else if (entry != null && !entries.contains(newest(entry))) reloadFromDisk(scenario.id(), true); // opened from an old row meanwhile
                    if (running || movedOn.getAsBoolean()) { library.show(entries, entry); updateActions(); return; }
                    ScenarioFolder.Entry chosen = entries.stream().filter(candidate -> candidate.scenario() != null
                            && Objects.equals(candidate.scenario().id(), preferId)).min(java.util.Comparator.comparing(candidate -> !ScenarioLibrary.same(candidate, entry)))
                            .orElseGet(() -> entries.stream().filter(candidate -> candidate.scenario() != null).min(java.util.Comparator.comparing(ScenarioFolder.Entry::bundled)
                                    .thenComparing(each -> each.scenario().run().isEmpty())).orElse(null)); // their own before a template
                    if (chosen != null) open(chosen, chosen.scenario());
                    else open(null, Scenario.create(UUID.randomUUID().toString(), UNTITLED));
                });
            } catch (RuntimeException failure) {
                SwingUtilities.invokeLater(() -> {
                    if (closed || generation != loadGeneration.get()) return;
                    ioError("Could not load the scenario folder", failure);
                    if (running || movedOn.getAsBoolean()) { updateActions(); return; }
                    open(null, Scenario.create(UUID.randomUUID().toString(), UNTITLED));
                });
            }
        });
    }

    /** What followed a save may be too late: a run that started meanwhile owns the page. */
    private void ifIdle(Runnable after) {
        if (!running) { after.run(); return; }
        Toast.warn(this, "A run has started meanwhile, so nothing was opened or changed. Stop it or wait, then try again");
        selectOpenAgain();
    }

    private void saveAsync(boolean overwrite, Runnable after) {
        autosave.stop();
        if (!dirty || bundled()) {
            if (after != null) ifIdle(after);
            return;
        }
        Scenario snapshot = scenario;
        OpenFile target = file;
        ScenarioFolder.Entry row = entry;
        ScenarioFolder source = folder;
        background.execute(() -> {
            ScenarioFolder.Entry base = target.now(source);
            try {
                ScenarioFolder.Entry saved = write(source, target, base, snapshot, overwrite);
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    if (source == folder) {
                        if (file == target) { entry = saved; fileProblem = ""; told.remove(named(snapshot)); }
                        if (scenario == snapshot) dirty = false;
                        replaceEntry(row, saved); // the file may have been renamed outside since that row was shown
                        updateStatus();
                    }
                    if (after != null) {
                        if (scenario == snapshot && (!setupDirty || !setupProblem.isBlank())) ifIdle(after); // not saved, and the user said to go on
                        else flushThen(after);
                    }
                });
            } catch (ScenarioFolder.Changed changed) {
                handleChanged(snapshot, target, base, source, after);
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> {
                    if (!closed && fileNotSaved(snapshot, target, message(failure), after != null)) after.run();
                });
            }
        });
    }

    private static String named(Scenario snapshot) { return "“" + snapshot.name() + "”"; }

    /** Saves the file; one that cannot be read back is a failed save, and the next save may replace it. Background thread. */
    private static ScenarioFolder.Entry write(ScenarioFolder source, OpenFile target, ScenarioFolder.Entry base, Scenario snapshot, boolean overwrite) throws IOException {
        ScenarioFolder.Entry saved = source.save(base, snapshot, overwrite);
        boolean readable = saved.scenario() != null;
        target.onDisk = readable ? saved : new ScenarioFolder.Entry(saved.path(), saved.group(), snapshot, saved.problem(), saved.stamp());
        if (!readable) throw new IOException("the file cannot be read back: " + saved.problem());
        return saved;
    }

    /** Shows why the file is not saved until a save works. True = the user goes on without it; only asked when something waits for the save. */
    private boolean fileNotSaved(Scenario snapshot, OpenFile target, String reason, boolean waiting) {
        if (file == target) fileProblem = reason;
        updateStatus();
        return notSaved(named(snapshot), reason, waiting);
    }

    private boolean notSaved(String what, String reason, boolean waiting) {
        if (waiting) {
            CorestraLog.report(CorestraLog.Area.SCENARIOS, "Scenarios", "Could not save " + what + ": " + reason);
            boolean goOn = MessageDialogs.confirm(this, what + " could not be saved: " + reason + "\nContinue without saving?", "Not saved", "Continue without saving", "Stay here");
            if (!goOn) selectOpenAgain(); // the row clicked was not opened
            return goOn;
        }
        if (!reason.equals(told.put(what, reason))) ioError("Could not save " + what, new IOException(reason));
        return false;
    }

    private void saveAgain() {
        told.clear(); // the user asked, so the user is told how it went
        saveSetupAsync(null);
        saveAsync(false, null);
    }

    private void handleChanged(Scenario snapshot, OpenFile target, ScenarioFolder.Entry previous, ScenarioFolder source, Runnable after) {
        AtomicInteger choice = new AtomicInteger(-1);
        try {
            SwingUtilities.invokeAndWait(() -> choice.set(MessageDialogs.showOptionDialog(this,
                    "“" + snapshot.name() + "” was changed outside Corestra while you were editing it.\nKeep my version replaces the file; Load the file drops the edits made here.", "Scenario changed", javax.swing.JOptionPane.DEFAULT_OPTION,
                    javax.swing.JOptionPane.WARNING_MESSAGE, null, new Object[]{"Keep my version", "Load the file"}, "Keep my version")));
        } catch (Exception failure) {
            Thread.currentThread().interrupt();
        }
        if (choice.get() < 0) { // closed without a choice: neither version is thrown away, and the next save asks again
            SwingUtilities.invokeLater(() -> {
                if (closed) return;
                if (file == target) fileProblem = "the file was changed outside Corestra and differs from your edits";
                updateStatus();
                selectOpenAgain();
                Toast.warn(this, "Not saved: the file and your edits differ. You are asked again at the next save.");
            });
            return;
        }
        if (choice.get() == 0) {
            try {
                ScenarioFolder.Entry saved = write(source, target, previous, snapshot, true);
                SwingUtilities.invokeLater(() -> {
                    if (source == folder) {
                        if (file == target) { entry = saved; fileProblem = ""; }
                        if (scenario == snapshot) dirty = false;
                        replaceEntry(previous, saved);
                        updateStatus();
                    }
                    if (after != null) ifIdle(after);
                });
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> { if (!closed && fileNotSaved(snapshot, target, message(failure), after != null)) after.run(); });
            }
        } else {
            try {
                List<ScenarioFolder.Entry> loaded = source.list();
                SwingUtilities.invokeLater(() -> {
                    if (source != folder) return;
                    entries = List.copyOf(loaded);
                    ScenarioFolder.Entry onDisk = entries.stream().filter(candidate -> candidate.scenario() != null
                            && ScenarioLibrary.same(candidate, previous)).findFirst().orElse(null);
                    if (onDisk == null) { // nothing to load: do not lose the only version left
                        entry = null;
                        file = new OpenFile(null, entries);
                        dirty = true;
                        Toast.warn(this, "The file is gone or cannot be read, so your version is saved as a new file");
                        saveAsync(false, after);
                        return;
                    }
                    open(onDisk, onDisk.scenario());
                    if (after != null) after.run();
                });
            } catch (RuntimeException failure) {
                SwingUtilities.invokeLater(() -> ioError("Could not reload scenario", failure));
            }
        }
    }

    /** @param before the row this one takes the place of, when the file was somewhere else; null = none */
    private void replaceEntry(ScenarioFolder.Entry before, ScenarioFolder.Entry saved) {
        if (saved.scenario() == null) { reloadFromDisk(scenario.id()); return; } // moved or copied, but not readable now: the list says why
        List<ScenarioFolder.Entry> next = new ArrayList<>(entries);
        String problem = next.stream().filter(each -> before != null && ScenarioLibrary.same(each, before) || ScenarioLibrary.same(each, saved)).map(ScenarioFolder.Entry::problem).findFirst().orElse("");
        next.removeIf(each -> before != null && ScenarioLibrary.same(each, before) || ScenarioLibrary.same(each, saved));
        // A save does not take away that another file has the same id.
        boolean twin = !problem.isBlank() && next.stream().anyMatch(each -> each.scenario() != null && each.scenario().id().equals(saved.scenario().id()));
        next.add(twin ? new ScenarioFolder.Entry(saved.path(), saved.group(), saved.scenario(), problem, saved.stamp()) : saved);
        next.sort(ScenarioFolder.ORDER); // a new or renamed scenario goes to its place, so no group shows up twice
        entries = List.copyOf(next);
        library.show(entries, entry);
    }

    /** Stores what this project fills in; {@code after} (may be null) follows once it is stored, or the user goes on without. */
    private void saveSetupAsync(Runnable after) {
        setupSave.stop();
        if (!setupDirty) {
            if (after != null) after.run();
            return;
        }
        String id = scenario.id(), name = scenario.name();
        ScenarioSetup snapshot = setup;
        writeProject(() -> {
            try {
                if (!project.setup(id).equals(snapshot)) project.saveSetup(id, snapshot); // put back to what is stored = nothing left to save
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    if (scenario.id().equals(id)) {
                        setupProblem = "";
                        told.remove("the setup of “" + name + "”");
                        if (setup == snapshot) setupDirty = false;
                        updateStatus();
                    }
                    if (after != null) saveSetupAsync(after); // changed again meanwhile = stored again first
                });
            }
            catch (RuntimeException failure) { SwingUtilities.invokeLater(() -> {
                if (closed) return;
                String reason = message(failure);
                if (scenario.id().equals(id)) setupProblem = reason;
                updateStatus();
                if (notSaved("the setup of “" + name + "”", reason, after != null)) after.run();
            }); }
        });
    }

    void flushThen(Runnable after) {
        forms.commitPending();
        commitSetupFields();
        if (!setupDirty && !running && !project.setup(scenario.id()).equals(setup)) projectChanged(); // an import wrote past this page: saving would undo it
        saveSetupAsync(() -> saveAsync(false, after));
    }

    private void ioError(String title, Throwable failure) {
        String problem = title + ": " + message(failure);
        Toast.error(this, problem);
        CorestraLog.report(CorestraLog.Area.SCENARIOS, "Scenarios", problem);
    }

    /** Why something failed, in words. The message of a file exception is often only a path. */
    static String message(Throwable failure) {
        if (failure instanceof java.nio.file.FileSystemException file) {
            String path = file.getOtherFile() != null ? file.getOtherFile() : file.getFile();
            if (file instanceof java.nio.file.AccessDeniedException) return "access to " + path + " was denied. It may be read-only, or open in another program";
            if (file instanceof java.nio.file.NoSuchFileException) return path + " is not there any more";
            if (file.getReason() == null) return file.getClass().getSimpleName() + ": " + path;
        }
        return failure.getMessage() == null || failure.getMessage().isBlank() ? failure.getClass().getSimpleName() : failure.getMessage();
    }

    /** Test seam: opens an in-memory editable scenario without touching disk. */
    void openForTest(Scenario value) { loadGeneration.incrementAndGet(); open(null, value); dirty = false; }
    /** Test seam: opens a scenario of the folder, as a click in the list does once everything is saved. */
    void openEntryForTest(ScenarioFolder.Entry chosen) { open(chosen, chosen.scenario()); }
    void reopenForTest() { open(entry, scenario); }
    /** Test seam: Undo of a question, which otherwise sits in a toast. */
    void undoQuestionForTest(ScenarioFolder.Entry made, ProjectFunction function, String back) { takeBack(folder, made, function, back); }
    /** Test seam: the content of the editor drawer. */
    JPanel editorForTest() { return editor; }
    /** Test seam: runs {@code task} on the background thread, behind everything queued so far. */
    void behindForTest(Runnable task) { background.execute(task); }
    /** Test seam: Rename group… once the name is typed. */
    void renameGroupForTest(String name) { renameGroup(entry.group(), name); }
    /** Test seam: the scenarios as listed now. */
    List<ScenarioFolder.Entry> entriesForTest() { return entries; }
    /** Test seam: the Functions rail view. */
    FunctionsView functionsForTest() { return functionsView; }
    /** Test seam: current immutable snapshot. */
    Scenario scenarioForTest() { return scenario; }

    /** Stops the run, timers, pending drag, autosave and background work. */
    @Override public void close() {
        if (closed) return;
        forms.commitPending();
        commitSetupFields();
        closed = true;
        stopRun();
        if (running) { // what it found so far is stored; its thread has nobody to report to any more
            drainRunEvents(null);
            ScenarioRunner.Summary so = runningOnly != null && results.summary() != null ? results.summary()
                    : new ScenarioRunner.Summary(ScenarioRunner.End.STOPPED, results.rows().size(), progress == null ? 0 : progress.requests(), "Corestra was closed during this run");
            if (running && !results.rows().isEmpty()) {
                ScenarioRun unfinished = ended(so, System.currentTimeMillis());
                background.execute(() -> {
                    try { project.saveRun(tested.id(), unfinished); }
                    catch (RuntimeException failure) { CorestraLog.report(CorestraLog.Area.SCENARIOS, tested.name(), "Could not store the unfinished run: " + message(failure)); }
                });
            }
        }
        autosave.stop();
        setupSave.stop();
        drain.stop();
        canvas.close();
        plan.close();
        functionsView.close();
        Future<?> setupFlush = background.submit(() -> {
            try { if (setupDirty) project.saveSetup(scenario.id(), setup); }
            catch (RuntimeException failure) { CorestraLog.report(CorestraLog.Area.SCENARIOS, "Scenarios", "Could not save setup: " + message(failure)); }
        });
        Future<?> scenarioFlush = background.submit(() -> {
            if (!dirty || bundled()) return;
            try { folder.save(file.now(folder), scenario, false); }
            catch (IOException | RuntimeException failure) { CorestraLog.report(CorestraLog.Area.SCENARIOS, "Scenarios", "Could not save scenario: " + message(failure)); }
        });
        try {
            // Bounded: a "changed on disk" question may be waiting for this very thread.
            setupFlush.get(2, java.util.concurrent.TimeUnit.SECONDS);
            scenarioFlush.get(2, java.util.concurrent.TimeUnit.SECONDS);
        }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
        catch (Exception failure) { CorestraLog.report(CorestraLog.Area.SCENARIOS, "Scenarios", "Last edits may not be saved: " + message(failure)); }
        background.shutdownNow();
    }

    private record ToneDot(UiPalette.Tone tone) implements Icon {
        @Override public void paintIcon(Component component, Graphics graphics, int x, int y) {
            graphics.setColor(tone.foreground());
            graphics.fillOval(x + 1, y + 1, 7, 7);
        }
        @Override public int getIconWidth() { return 9; }
        @Override public int getIconHeight() { return 9; }
    }

    private sealed interface RunEvent {
        long id();
        record Result(long id, ScenarioResult value) implements RunEvent { }
        record Progress(long id, ScenarioRunner.Progress value) implements RunEvent { }
        record End(long id, ScenarioRunner.Summary value) implements RunEvent { }
    }
}
