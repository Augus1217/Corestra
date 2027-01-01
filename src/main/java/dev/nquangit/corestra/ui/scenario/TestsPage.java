package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.scenario.Allowed;
import dev.nquangit.corestra.scenario.CaseFlow;
import dev.nquangit.corestra.scenario.LiveList;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFlows;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioProject;
import dev.nquangit.corestra.scenario.ScenarioReport;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.scenario.ScenarioRun;
import dev.nquangit.corestra.scenario.ScenarioRunner;
import dev.nquangit.corestra.scenario.ScenarioSetup;
import dev.nquangit.corestra.ui.component.ChooserPopup;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.InlineMessage;
import dev.nquangit.corestra.ui.component.MenuGroup;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.RowActions;
import dev.nquangit.corestra.ui.component.SegmentedControl;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.SwitchBox;
import dev.nquangit.corestra.ui.component.ThemeBorder;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.util.UniqueLabels;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import burp.api.montoya.MontoyaApi;
import dev.nquangit.corestra.scenario.FlowFit;
import dev.nquangit.corestra.scenario.FunctionSteps;
import dev.nquangit.corestra.scenario.ScenarioTest;
import dev.nquangit.corestra.scenario.TriedValues;
import dev.nquangit.corestra.scenario.FunctionSlots;
import dev.nquangit.corestra.ui.component.EmptyStateCard;
import dev.nquangit.corestra.ui.component.UndoSlot;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * The Tests page: scenarios of the library used on this project's flows. A test says which flow each function of the scenario is,
 * who runs it, its values and what is switched off; it runs the newest scenario and never changes it.
 */
final class TestsPage extends JPanel {
    enum View { PLAN, STEPS, RESULTS }
    /** Characters of requests and responses kept for tests that are not open; the oldest runs lose theirs first, never their results. */
    private static final long KEPT_TEXT = 64L * 1024 * 1024;
    private static final String FOLDED_PREF = "corestra.scenarios.tests.collapsed";
    private static final String NONE = "none", OPEN = "open";
    /** Stands in while no test is open, or its scenario is nowhere. */
    private static final ScenarioPlanner.Estimate CHECKING = new ScenarioPlanner.Estimate(List.of("Checking the test"), 0, 0);
    private static final Scenario NOTHING = Scenario.create("none", "Scenario not found");

    private final ScenariosPanel shell;
    private final ScenarioProject project;
    private final ScenarioPlanner planner;
    private final ScenarioRunner runner;
    private final ScenarioFlows flows;
    private final Supplier<List<ScenariosPanel.Person>> people;
    private final ExecutorService background;
    private final AtomicLong estimateGeneration = new AtomicLong(), rowsGeneration = new AtomicLong(), runGeneration = new AtomicLong();
    private final ConcurrentLinkedQueue<RunEvent> runEvents = new ConcurrentLinkedQueue<>();
    private final Timer setupSave = new Timer(300, event -> saveSetupAsync(null));
    private final Timer drain = new Timer(100, this::drainRunEvents);
    /** The list with its buttons, for the left of the tab. */
    final JPanel side = new JPanel(new BorderLayout());
    private final StyledButton run = StyledButton.primary("▶ Test");
    private final StyledButton openScenario = StyledButton.neutral("Open in Library");
    private final JComboBox<ScenariosPanel.Person> me = new JComboBox<>();
    private final JComboBox<ScenariosPanel.Person> other = new JComboBox<>();
    private final JComboBox<ScenariosPanel.Person> before = new JComboBox<>();
    private final JLabel otherLabel = new JLabel("and the other person");
    /** The people the scenario names itself, beside me and the other person. */
    private final Map<Scenario.Who, JComboBox<ScenariosPanel.Person>> named = new LinkedHashMap<>();
    private final JPanel peopleRow = ScenariosPanel.wrap();
    /** What {@link #peopleRow} was built for. */
    private List<?> peopleShown = List.of();
    private final JTextField maxRequests = new JTextField(5);
    /** Blank = as often as planned. */
    private final JTextField maxDeciding = new JTextField(4);
    private final JLabel decidingLabel = new JLabel();
    private final SwitchBox recheck = new SwitchBox("Run a broken rule once more", false);
    private final JPanel setupRows = new JPanel();
    /** Folds everything a test fills in; the closed one says it in one line. */
    private final StyledButton settings = StyledButton.ghost("▾ Settings");
    private final StyledButton more = StyledButton.ghost("▸ More");
    /** The rows behind {@link #more}. */
    private final List<JComponent> rare = new ArrayList<>();
    /** What the user chose, by test; absent = not chosen. */
    private final Map<String, Boolean> settingsShown = new HashMap<>();
    private boolean moreShown;
    /** Something was missing since the test was opened or run. */
    private boolean openForMissing;
    /** By function: says that a value of the same name is in other steps too. */
    private final Map<String, JButton> elsewhere = new HashMap<>();
    private final JTextField waitMillis = new JTextField(5);
    private final JLabel title = new JLabel(" ");
    private final JLabel about = new JLabel(" ");
    private final JLabel status = new JLabel(" ");
    /** One line per function of the scenario: which flow it is here. */
    private final JPanel functionRows = new JPanel();
    private final JPanel inputFields = ScenariosPanel.wrap();
    private final JComponent inputRow = ScenariosPanel.row("Values", inputFields);
    private final SegmentedControl<View> view = new SegmentedControl<View>()
            .addSegment(View.PLAN, "Plan", "What the scenario does and checks. It is changed in the library, not here")
            .addSegment(View.STEPS, "Steps", "Which steps of the flow are skipped, repeated, swapped… and what came out")
            .addSegment(View.RESULTS, "Results", "Every case of the last run");
    private final CardLayout pages = new CardLayout();
    private final JPanel page = new JPanel(pages);
    private final TestList list = new TestList(this::switchTo);
    private final RowActions actions;
    private final UndoSlot removed = new UndoSlot();
    private final StyledButton create = StyledButton.neutral("+ New test");
    final ResultsView results;
    private final MutationMatrix matrix = new MutationMatrix(this::toggleCell, this::openResult);
    private final ScenarioCanvas plan;
    final FunctionsView functionsView;
    private final ManyValuesDialog manyValues;
    private final InlineMessage onlyCopy = new InlineMessage(UiPalette.Tone.WARN, "This scenario is not in the library. The test uses the copy it kept when it was last prepared, run or changed.", "Add to Library", () -> shell().add(scenario()));
    private final InlineMessage fromRepeater = new InlineMessage(UiPalette.Tone.INFO, "Made with “Run with many values…”. It belongs to this project only and is not in the library.", "Change what it runs…", () -> onSelected(this::changeMade));
    private final InlineMessage gone = new InlineMessage(UiPalette.Tone.BAD, "The scenario of this test is not in the library, and the test has no copy of it. Import its file, or choose the scenario folder it is in.", "Open Library", () -> shell().showLibrary(null));
    private final InlineMessage changedSettings = new InlineMessage(UiPalette.Tone.INFO, "These results are from before the settings changed: other people, values, flows or places. Test again to judge what is set now.", null, null);
    private final InlineMessage changedSince = new InlineMessage(UiPalette.Tone.INFO, "The scenario changed since this run. Test again to judge with it as it is now.", null, null);
    /** What the planner says about a test that can start, such as a step that decides which it only guessed. */
    private final InlineMessage remarks = new InlineMessage(UiPalette.Tone.INFO, "", null, null);
    private final InlineMessage cleanUpLeft = new InlineMessage(UiPalette.Tone.WARN, "", "▶ Run clean-up now", this::cleanUp);
    private volatile Thread cleaning;
    private final InlineMessage notSaved = new InlineMessage(UiPalette.Tone.BAD, "", "Retry", this::saveAgain);
    /** The text fields of the setup, and what takes over the text typed in each. */
    private final Map<JTextField, Runnable> setupFields = new LinkedHashMap<>();
    /** Last run by test id, the one looked at longest ago first. */
    private final Map<String, ScenarioRun> kept = new LinkedHashMap<>(8, 0.75f, true);
    /** Tests whose stored run was looked up. */
    private final Set<String> restored = ConcurrentHashMap.newKeySet();
    /** Tests still to run after the running one, and how the ones before it went; null = a single test. */
    private Batch batch;
    private final List<Component> setupControls = new ArrayList<>();
    private List<TestList.Row> rows = List.of();
    /** The open test as it is stored; null = none. */
    private ScenarioTest test;
    private Scenario scenario = NOTHING;
    private ScenarioSetup setup = ScenarioSetup.empty();
    private ScenarioPlanner.Estimate estimate = new ScenarioPlanner.Estimate(List.of("Choose a test"), 0, 0);
    private Thread runThread;
    private ScenarioRunner.Progress progress;
    private boolean setupDirty;
    /** Why this test is not saved; blank = it is, or a save is on its way. */
    private String setupProblem = "";
    /** What could not be saved, and the reason the user was told: each save fails the same way. */
    private final Map<String, String> told = new HashMap<>();
    /** Counts clicks in the list: only the last one is opened once everything is saved. */
    private long switches;
    /** Writes to the project that are queued or under way. */
    private final AtomicInteger writes = new AtomicInteger();
    private volatile boolean running;
    /** The cases that are run again; null = a whole run. */
    private List<String> runningOnly;
    /** The last number before their rows. */
    private int rowsBefore;
    /** The test of the running or last run, and what was known of it before. */
    private ScenarioTest tested;
    private ScenarioRun earlier;
    private boolean fillingPeople;
    private boolean closed;
    private long runButtonChangedAt;

    TestsPage(ScenariosPanel shell, ScenarioProject project, ScenarioPlanner planner, ScenarioRunner runner, ScenarioFlows flows,
              Supplier<List<ScenariosPanel.Person>> people, ExecutorService background, MontoyaApi api) {
        super(new CardLayout());
        this.shell = shell;
        this.project = Objects.requireNonNull(project);
        this.planner = Objects.requireNonNull(planner);
        this.runner = Objects.requireNonNull(runner);
        this.flows = Objects.requireNonNull(flows);
        this.people = Objects.requireNonNull(people);
        this.background = background;
        setupSave.setRepeats(false);
        drain.setRepeats(true);
        drain.start();
        results = new ResultsView(api, new ResultsView.Host() {
            @Override public ScenarioSetup setup() { return setup; }
            @Override public void again(List<String> labels) { runAgain(labels); }
            @Override public void mustRefuse(List<ScenarioResult> rows, boolean on) { TestsPage.this.mustRefuse(rows, on); }
            @Override public void allow(List<ScenarioResult> rows) { TestsPage.this.allow(rows); }
            @Override public void noLongerAllowed(List<ScenarioResult> rows) { TestsPage.this.noLongerAllowed(rows); }
            @Override public void saveReport() { TestsPage.this.saveReport(); }
            @Override public void openInManual(ScenarioResult row) { TestsPage.this.openInManual(row); }
            @Override public void newTest(List<ScenarioResult> rows) { TestsPage.this.newTest(rows); }
            @Override public void saveCsv(String csv, int rows) { save(() -> csv, "-results.csv", "Save as CSV", rows == 1 ? "1 row" : String.format(java.util.Locale.ENGLISH, "%,d rows", rows)); }
            @Override public boolean reads(String list) { return test != null && TriedValues.reads(scenario, setup, list); }
            @Override public void keep(String list, List<String> values) { keepValues(list, values); }
        });
        plan = new ScenarioCanvas(() -> scenario, selected -> { if (selected != null) readOnly(); }, null);
        plan.inside = this::inside;
        manyValues = new ManyValuesDialog(project, flows, people, how -> lists(() -> NOTHING, how), this::made);
        functionsView = new FunctionsView(project, runner, flows, people, this::usedBy, () -> running || cleaning != null, this::changeFunctions, api);
        functionRows.setLayout(new javax.swing.BoxLayout(functionRows, javax.swing.BoxLayout.Y_AXIS));
        actions = RowActions.on(list.list)
                .add("New test…", () -> shell.newTest(null, null))
                .item("Test", () -> onSelected(() -> testNow(null))).group(MenuGroup.RUN).hiddenWhen(list::headingSelected)
                .add("Test several…", this::chooseBatch).group(MenuGroup.RUN).hiddenWhen(() -> rows.size() < 2)
                .add("Duplicate", () -> onSelected(this::duplicate)).hiddenWhen(() -> list.selected() == null)
                .item("Open in Library", () -> onSelected(() -> shell.showLibrary(scenario.id()))).hiddenWhen(list::headingSelected)
                .add("Collapse all groups", () -> list.foldAll(true)).group(MenuGroup.EDIT).hiddenWhen(() -> list.filtering() || list.allFolded())
                .add("Expand all groups", () -> list.foldAll(false)).group(MenuGroup.EDIT).hiddenWhen(() -> list.filtering() || !list.anyFolded())
                .remove("Delete", () -> { if (list.selected() != null) delete(list.selected()); }).hiddenWhen(list::headingSelected)
                .undo(removed)
                .install();
        list.list.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent event) { if (running) Toast.info(TestsPage.this, BUSY); }
        });
        create.setHorizontalAlignment(javax.swing.SwingConstants.LEFT);
        create.addActionListener(event -> shell.newTest(null, null));
        JPanel sideTop = new JPanel(new BorderLayout());
        sideTop.setOpaque(false);
        sideTop.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 0));
        sideTop.add(new dev.nquangit.corestra.ui.component.TableHeaderBar("Tests of this project", null, null, () -> list.list.isEnabled() ? actions.menu() : busyMenu()), BorderLayout.NORTH);
        JPanel createRow = new JPanel(new BorderLayout(0, 4));
        createRow.setOpaque(false);
        createRow.setBorder(BorderFactory.createEmptyBorder(2, 2, 4, 8));
        createRow.add(create, BorderLayout.NORTH);
        createRow.add(list.filter, BorderLayout.CENTER);
        sideTop.add(createRow, BorderLayout.CENTER); // above the list, so it is there however far the list is scrolled
        side.add(sideTop, BorderLayout.NORTH);
        side.add(list.view, BorderLayout.CENTER);
        if (api != null) list.rememberFolds(api.persistence().preferences().getString(FOLDED_PREF), value -> api.persistence().preferences().setString(FOLDED_PREF, value));

        page.add(plan, View.PLAN.name());
        page.add(matrix, View.STEPS.name());
        page.add(results, View.RESULTS.name());
        view.addChangeListener(value -> { pages.show(page, value.name()); updateSettings(); });
        view.setSelected(View.PLAN);
        JPanel notes = new JPanel();
        notes.setLayout(new javax.swing.BoxLayout(notes, javax.swing.BoxLayout.Y_AXIS));
        for (JComponent note : List.of(answerQuestion, onlyCopy, fromRepeater, gone, changedSince, changedSettings, cleanUpLeft, remarks, notSaved)) { note.setAlignmentX(LEFT_ALIGNMENT); notes.add(note); }
        JPanel top = new JPanel(new BorderLayout());
        top.add(head(), BorderLayout.NORTH);
        top.add(notes, BorderLayout.CENTER);
        JPanel open = new JPanel(new BorderLayout());
        open.add(top, BorderLayout.NORTH);
        open.add(page, BorderLayout.CENTER);
        StyledButton first = StyledButton.primary("+ New test"), browse = StyledButton.neutral("Look through the library");
        first.addActionListener(event -> shell.newTest(null, null));
        browse.addActionListener(event -> shell.showLibrary(null));
        add(EmptyStateCard.create("No tests yet", "A test tries one scenario of the library on one of your flows, for example swapping people on a bank transfer. "
                + "Choose the flow, tick scenarios, and fill in what they ask for. Nothing is sent until you press Test.\n"
                + "You can also right-click a flow in Flowise or Manual Testing and choose “Test this flow…”.", first, browse), NONE);
        add(open, OPEN);
        refreshPeople();
        rebuildSetup();
        updateActions();
        refreshRows();
    }

    private static final String BUSY = "A test is running. Stop it, or wait to open another one";
    private static javax.swing.JPopupMenu busyMenu() {
        javax.swing.JPopupMenu menu = new javax.swing.JPopupMenu();
        menu.add(BUSY).setEnabled(false);
        return menu;
    }

    // The messages above are built before the constructor has set these.
    private ScenariosPanel shell() { return shell; }
    private Scenario scenario() { return scenario; }

    /** The steps of the function a call of the plan uses, when it is made of steps. */
    private List<String> inside(Scenario.Block block) {
        ScenarioSetup.Passed passed = block.call() == null ? null : setup.functions().get(block.function());
        ProjectFunction function = passed == null ? null : project.function(passed.functionId()).filter(ProjectFunction::ofSteps).orElse(null);
        if (function == null) return List.of();
        List<String> lines = new ArrayList<>(); FunctionSteps.Step decides = runner.made().deciding(function); Map<String, String> names = names();
        inside(function.steps().run(), "", decides, names, lines);
        if (!function.steps().always().isEmpty()) { lines.add("Always at the end:"); inside(function.steps().always(), "", null, names, lines); }
        return lines;
    }
    private void inside(List<FunctionSteps.Step> steps, String number, FunctionSteps.Step decides, Map<String, String> names, List<String> lines) {
        for (int i = 0; i < steps.size(); i++) {
            FunctionSteps.Step step = steps.get(i); ProjectFunction called = project.function(step.call()).orElse(null);
            String its = number + (i + 1), about = ScenarioSentences.about(step, step.as().isBlank() ? "" : names.getOrDefault(step.as(), "a session that was deleted"), called, step == decides);
            lines.add("     ".repeat((int) number.chars().filter(each -> each == '.').count()) + its + "  " + ScenarioSentences.step(step, called == null ? "(deleted)" : called.name()) + (about.isEmpty() ? "" : " · " + Character.toLowerCase(about.charAt(0)) + about.substring(1)));
            inside(step.steps(), its + ".", decides, names, lines);
        }
    }

    private void readOnly() {
        Toast.show(this, UiPalette.Tone.INFO, "A test does not change its scenario", "Open in Library", () -> shell.showLibrary(scenario.id()));
    }

    /** The scenario of a test as it is in the library now, else the copy the test keeps; null when there is neither. */
    private Scenario scenarioOf(ScenarioTest each) {
        Scenario now = shell.scenario(each.scenarioId());
        return now == null ? each.scenario() : now;
    }

    /** What is stored with the test: the scenario its results were judged by, or the newest one while it has no results. */
    private ScenarioTest asStored(ScenarioTest each, ScenarioSetup its) {
        Scenario now = shell.scenario(each.scenarioId());
        ScenarioTest next = each.withSetup(its);
        return now == null || each.scenario() != null && kept.containsKey(each.id()) ? next : next.withScenario(now);
    }

    private boolean changedSinceRun(ScenarioTest each) {
        Scenario now = shell.scenario(each.scenarioId());
        return now != null && each.scenario() != null && kept.containsKey(each.id()) && !now.equals(each.scenario());
    }

    /** Whether the results on screen are about other people, values, flows or places than the ones chosen now. */
    private boolean settingsChangedSinceRun(ScenarioTest each) {
        ScenarioRun last = kept.get(each.id());
        Scenario its = scenarioOf(each);
        return last != null && its != null && !last.used().isEmpty() && !changedSinceRun(each)
                && !same(last.used(), ScenarioRun.settings(its, test != null && test.id().equals(each.id()) ? setup : each.setup(), project::function), its);
    }
    /** A scenario of a test alone has no newer version in the Library to be compared with, so its run keeps a mark of its steps and checks. */
    private String usedBy(Scenario its, ScenarioSetup how) { String used = ScenarioRun.settings(its, how, project::function); return shell.scenario(its.id()) != null ? used : used + ownMark(its); }
    private static boolean same(String used, String now, Scenario its) { return used.equals(now) || used.equals(now + ownMark(its)); }
    private static String ownMark(Scenario its) { return "\nsteps and checks " + Integer.toHexString(List.of(its.functions(), its.run(), its.rules()).toString().hashCode()); }

    /** The scenarios were read again, or one of them was edited. */
    void libraryChanged() {
        if (closed) return;
        if (!running && test != null) {
            Scenario next = Objects.requireNonNullElse(scenarioOf(test), NOTHING);
            if (!next.equals(scenario)) {
                commitSetupFields();
                scenario = next;
                rebuildSetup();
                refreshPlan();
                scheduleEstimate();
            }
        }
        updateActions();
        refreshRows();
    }

    /** What the list says about a test, apart from its run. */
    private record About(ScenarioTest test, Scenario scenario, String flowId, String flow, List<String> problems, long cases, long requests, ScenarioRun stored) { }

    /** Reads every test again, off the EDT, and shows the list; the first time it also opens a test. */
    void refreshRows() {
        long generation = rowsGeneration.incrementAndGet();
        List<ScenarioTest> all = tests();
        Map<String, Scenario> scenarios = new HashMap<>();
        for (ScenarioTest each : all) { Scenario its = scenarioOf(each); if (its != null) scenarios.put(each.id(), its); }
        Map<String, String> names = names();
        background.execute(() -> {
            if (generation != rowsGeneration.get()) return; // a newer one is queued
            List<About> found = new ArrayList<>();
            Map<String, String> labels = new HashMap<>();
            try {
                List<ProjectFunction> functions = project.functions();
                flows.all().forEach(flow -> labels.put(flow.id(), flows.label(flow)));
                for (ScenarioTest each : all) {
                    Scenario its = scenarios.get(each.id());
                    ScenarioPlanner.Estimate value;
                    try { value = its == null ? new ScenarioPlanner.Estimate(List.of("Its scenario is not in the library"), 0, 0) : estimate(its, each.setup(), names.keySet()); }
                    catch (RuntimeException failure) { value = new ScenarioPlanner.Estimate(List.of(ScenariosPanel.message(failure)), 0, 0); }
                    String flowId = its == null ? "" : FlowFit.flowOf(its, each.setup(), functions);
                    ScenarioRun stored = restored.add(each.id()) ? project.lastRun(each.id()).orElse(null) : null;
                    found.add(new About(each, its, flowId, flowId.isEmpty() ? "No flow chosen" : labels.getOrDefault(flowId, functions.stream().filter(function -> function.id().equals(flowId)).findFirst().map(ProjectFunction::name).orElseGet(() -> functions.stream().filter(function -> function.flowId().equals(flowId)).findFirst().map(ProjectFunction::name).orElse("Flow") + " (deleted)")), value.problems(), value.cases(), value.requests(), stored));
                }
            } catch (RuntimeException failure) { SwingUtilities.invokeLater(() -> ioError("Could not read the tests of this project", failure)); return; }
            SwingUtilities.invokeLater(() -> {
                if (closed) return;
                for (About each : found) if (each.stored() != null) kept.putIfAbsent(each.test().id(), each.stored());
                trimKept(test == null ? "" : test.id());
                if (generation == rowsGeneration.get()) show(found, names);
            });
        });
    }

    private void show(List<About> found, Map<String, String> names) {
        List<About> sorted = found.stream().sorted(java.util.Comparator.comparing((About each) -> each.flowId().isEmpty()).thenComparing(About::flow, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(About::flowId).thenComparing(each -> each.scenario() == null ? "" : each.scenario().name(), String.CASE_INSENSITIVE_ORDER).thenComparing(each -> each.test().id())).toList();
        List<TestList.Row> next = new ArrayList<>();
        for (int from = 0, to; from < sorted.size(); from = to) { // names are unique within a flow
            String flowId = sorted.get(from).flowId();
            for (to = from; to < sorted.size() && sorted.get(to).flowId().equals(flowId); ) to++;
            List<String> labels = UniqueLabels.of(sorted.subList(from, to).stream().map(each -> each.scenario() == null ? NOTHING.name() : each.scenario().name()).toList());
            for (int i = from; i < to; i++) next.add(row(sorted.get(i), labels.get(i - from), names));
        }
        rows = List.copyOf(next);
        TestList.Row opened = test == null ? null : TestList.find(rows, test.id());
        if (opened == null && !running) {
            if (rows.isEmpty()) openNone(); else { open(rows.getFirst().test()); opened = rows.getFirst(); }
        }
        list.show(rows, opened);
        refreshTitle();
        shell.testsChanged();
    }

    private TestList.Row row(About each, String name, Map<String, String> names) {
        ScenarioRun last = kept.get(each.test().id());
        boolean now = running && tested.id().equals(each.test().id()), needs = !each.problems().isEmpty();
        String who = who(each, names);
        String detail = needs && !now ? each.problems().getFirst() + (each.problems().size() == 1 ? "" : " · " + (each.problems().size() - 1) + " more") : last == null ? who + " · " + each.cases() + (each.cases() == 1 ? " case, about " : " cases, about ") + each.requests() + " requests"
                : who + " · " + last.summary().cases() + (last.summary().cases() == 1 ? " case · " : " cases · ") + when(last.at()) + (changedSinceRun(each.test()) ? " · scenario changed since" : settingsChangedSinceRun(each.test()) ? " · settings changed since" : "");
        GroupedList.Outcome pill = now ? new GroupedList.Outcome("Running", UiPalette.Tone.INFO)
                : needs && last == null ? null // the whole line is for what is missing
                : last == null ? new GroupedList.Outcome("Not run", UiPalette.Tone.MUTED) : outcome(judged(each.test()));
        return new TestList.Row(each.test(), each.scenario(), each.flowId(), each.flow(), name, detail, needs && !now, pill);
    }

    private static String who(About each, Map<String, String> names) {
        ScenarioSetup its = each.test().setup();
        Scenario asked = each.scenario() == null ? null : ScenarioPlanner.asked(each.scenario(), its);
        List<Scenario.Who> used = asked == null ? List.of() : ScenarioPlanner.people(asked);
        if (used.stream().anyMatch(Scenario.Who::named)) return used.stream().map(who -> who.name() + " " + (its.person(who).isBlank() ? who == Scenario.Who.ME ? "as captured" : "nobody" : names.getOrDefault(its.person(who), GONE))).collect(Collectors.joining(", "));
        String mine = its.me().isBlank() ? "as captured" : names.getOrDefault(its.me(), GONE);
        if (asked != null && ScenarioPlanner.usesOther(asked)) return mine + " ↔ " + (its.other().isBlank() ? "nobody" : names.getOrDefault(its.other(), GONE));
        return its.me().isBlank() ? mine : "as " + mine;
    }

    /** People by id, as shown. */
    private Map<String, String> names() {
        Map<String, String> names = new HashMap<>();
        ScenariosPanel.choices(people, "").forEach(person -> names.put(person.id(), person.name()));
        return names;
    }

    static String when(long at) {
        java.time.ZonedDateTime time = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault());
        return time.format(java.time.format.DateTimeFormatter.ofPattern(time.toLocalDate().equals(java.time.LocalDate.now()) ? "HH:mm" : "d MMM", java.util.Locale.ENGLISH));
    }

    /** The tests of this project, with what was changed on this page a moment ago. */
    List<ScenarioTest> tests() {
        return project.tests().stream().map(each -> test != null && setupDirty && each.id().equals(test.id()) ? each.withSetup(setup) : each).toList();
    }
    /** The rows as listed now. */
    List<TestList.Row> rows() { return rows; }
    boolean running() { return running; }

    /** A right-click selects a row while the test before it is still being saved: wait for it, then act on the row. */
    private void onSelected(Runnable action) {
        TestList.Row target = list.selected();
        if (running || target == null) return;
        if (test != null && target.test().id().equals(test.id())) flushThen(action); else flushThen(() -> { if (open(target.test().id())) action.run(); });
    }

    private void switchTo(TestList.Row next) {
        long mine = ++switches;
        if (running || test != null && next.test().id().equals(test.id())) return;
        flushThen(() -> { if (mine == switches) open(next.test().id()); }); // else another row was clicked while this one waited for the save
    }

    /** Opens the test as it is stored now; false when it is gone. */
    boolean open(String id) {
        ScenarioTest next = project.test(id).orElse(null);
        if (next == null) { refreshRows(); return false; }
        open(next);
        TestList.Row row = TestList.find(rows, id);
        if (row != null) list.show(rows, row);
        return true;
    }

    private void open(ScenarioTest next) {
        boolean another = test == null || !test.id().equals(next.id());
        test = next;
        scenario = Objects.requireNonNullElse(scenarioOf(next), NOTHING);
        setup = next.setup();
        setupDirty = false;
        setupProblem = "";
        told.clear();
        estimate = CHECKING;
        if (another) openForMissing = false;
        if (another) { // rows of another test would read as this one's
            ScenarioRun last = kept.get(next.id());
            if (last == null) results.clear(); else results.restore(scenario.name(), scenario.about(), last);
            view.setSelected(last == null ? View.PLAN : View.RESULTS);
        }
        ((CardLayout) getLayout()).show(this, OPEN);
        refreshPeople();
        rebuildSetup();
        refreshPlan();
        scheduleEstimate();
        updateActions();
    }

    private void openNone() {
        test = null;
        scenario = NOTHING;
        setup = ScenarioSetup.empty();
        setupDirty = false;
        setupProblem = "";
        results.clear();
        ((CardLayout) getLayout()).show(this, NONE);
        rebuildSetup();
        updateActions();
    }

    /** Asks for a flow and scenarios, and prepares a test for each. Sends nothing, and changes no scenario. */
    void create(String flowId, String scenarioId) {
        if (running) { Toast.warn(this, "A test is running. Stop it or wait, then try again"); return; }
        List<FlowDefinition> all = safeFlows();
        if (all.isEmpty()) {
            Toast.show(this, UiPalette.Tone.WARN, "A test needs a flow, and this project has none yet. Send a request to Flowise or Manual Testing first", "Open Flowise", shell::openFlowise);
            return;
        }
        if (!shell.libraryLoaded()) { Toast.warn(this, "The scenarios are still being read. Try again in a moment"); return; }
        flushThen(() -> {
            List<String> labels = UniqueLabels.of(all.stream().map(flows::label).toList());
            List<TestPicker.FlowItem> items = new ArrayList<>();
            for (int i = 0; i < all.size(); i++) items.add(new TestPicker.FlowItem(all.get(i), labels.get(i)));
            TestPicker.Chosen chosen = TestPicker.ask(this, new TestPicker(items, flowId, scenarioId, choices()));
            if (chosen != null) prepare(chosen.flow(), chosen.scenarios());
        });
    }

    /** How each scenario of the library fits a flow; to be asked off the EDT. */
    java.util.function.Function<FlowDefinition, List<TestPicker.Choice>> choices() {
        List<Scenario> scenarios = shell.scenarios();
        FlowFit fit = fit();
        List<ScenarioTest> all = filled();
        return flow -> scenarios.stream().map(each -> new TestPicker.Choice(fit.fit(each, flow),
                all.stream().filter(other -> other.scenarioId().equals(each.id()) && fit.flowOf(other).equals(flow.id())).count())).toList();
    }

    private FlowFit fit() { return new FlowFit(planner, project.functions(), filled(), names().size() > 1); }
    /** The tests with the scenario each would run. */
    private List<ScenarioTest> filled() { return tests().stream().map(each -> each.withScenario(scenarioOf(each))).toList(); }

    void prepare(FlowDefinition flow, List<Scenario> scenarios) {
        FlowFit fit = fit();
        Set<String> known = project.functions().stream().map(ProjectFunction::id).collect(Collectors.toSet());
        writeProject(() -> {
            try {
                FlowFit.Prepared made = fit.prepare(scenarios, flow);
                project.save(made.functions(), made.tests());
                SwingUtilities.invokeLater(() -> {
                    if (closed || made.tests().isEmpty()) return;
                    projectChanged();
                    if (!running) flushThen(() -> { list.begun(); open(made.tests().getFirst().id()); });
                    int count = made.tests().size();
                    removed.offer(this, "Prepared " + (count == 1 ? "1 test" : count + " tests") + ". Nothing was sent", () -> takeBack(made.tests(),
                            made.functions().stream().filter(function -> !known.contains(function.id())).toList()));
                });
            } catch (RuntimeException failure) { SwingUtilities.invokeLater(() -> ioError("Could not prepare tests of “" + flow.name() + "”", failure)); }
        });
    }

    /** Undo of {@link #prepare}: the tests go, and the functions made for them. What was changed or run since stays. */
    private void takeBack(List<ScenarioTest> made, List<ProjectFunction> functions) { takeBack(made, functions, () -> { }); }
    /** @param also runs when all of them went */
    private void takeBack(List<ScenarioTest> made, List<ProjectFunction> functions, Runnable also) {
        if (running) { Toast.warn(this, "Not undone: a test is running. Stop it or wait, then delete the tests"); return; }
        flushThen(() -> { made.forEach(each -> deleting.add(each.id())); Set<String> judged = Set.copyOf(kept.keySet()); writeProject(() -> {
            try {
                long worked = 0;
                for (ScenarioTest each : made) {
                    ScenarioTest now = project.test(each.id()).orElse(null);
                    if (now == null) continue;
                    if (now.equals(each) && !judged.contains(each.id()) && project.lastRun(each.id()).isEmpty()) project.deleteTest(each.id()); else worked++;
                }
                for (ProjectFunction each : functions) if (project.function(each.id()).filter(each::equals).isPresent() && project.tests().stream().noneMatch(test -> uses(test, each.id()))) project.deleteFunction(each.id());
                long stay = worked;
                SwingUtilities.invokeLater(() -> {
                    made.forEach(each -> deleting.remove(each.id()));
                    projectChanged();
                    if (stay == 0) {
                        try { also.run(); } catch (RuntimeException refused) { Toast.warn(this, "The flow in Manual Testing stays: " + ScenariosPanel.message(refused)); }
                    }
                    if (stay > 0) Toast.info(this, (stay == 1 ? "1 test stays, because it was" : stay + " tests stay, because they were") + " changed or run since. Delete " + (stay == 1 ? "it" : "them") + " from the list if you want");
                });
            } catch (RuntimeException failure) { SwingUtilities.invokeLater(() -> { made.forEach(each -> deleting.remove(each.id())); ioError("Could not undo", failure); projectChanged(); }); }
        }); });
    }

    /** "Run with many values…": stores what the dialog made, opens the test, and starts it when asked. */
    void made(ManyValuesDialog.Made made, java.awt.Component anchor) {
        Runnable takeFlow;
        try { takeFlow = made.flow() == null ? () -> { } : keepFlow.apply(made); }
        catch (RuntimeException refused) { MessageDialogs.showMessageDialog(anchor, "Nothing was made: " + ScenariosPanel.message(refused), ManyValuesDialog.MENU, javax.swing.JOptionPane.WARNING_MESSAGE); return; }
        shell.showTests();
        writeProject(() -> {
            try {
                project.save(made.flow() == null ? List.of() : List.of(made.main()), List.of(made.test()));
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    projectChanged();
                    if (made.flow() != null && made.run()) Toast.info(this, "Made a test, a function, and a flow in Manual Testing under “" + ManyValuesDialog.GROUP + "”");
                    else if (made.flow() != null) removed.offer(this, "Made a test, a function and a flow in Manual Testing. Nothing was sent", () -> takeBack(List.of(made.test()), List.of(made.main()), takeFlow));
                    if (running) { refreshRows(); Toast.warn(this, "Another test is running. “" + made.test().scenario().name() + "” is in the list; start it when that one has ended"); return; }
                    flushThen(() -> { list.begun(); if (open(made.test().id()) && made.run()) testNow(null); });
                });
            } catch (RuntimeException failure) { SwingUtilities.invokeLater(() -> { try { takeFlow.run(); } catch (RuntimeException also) { failure.addSuppressed(also); } ioError("Could not store the test", failure); }); }
        });
    }
    private java.util.function.Function<ManyValuesDialog.Made, Runnable> keepFlow = made -> { throw new IllegalStateException("Manual Testing is not ready yet"); };
    /** @param keep stores the flow of a test made from one request, and returns what takes it back */
    ManyValuesDialog manyValues(java.util.function.Function<ManyValuesDialog.Made, Runnable> keep) { keepFlow = keep; return manyValues; }

    private static boolean uses(ScenarioTest each, String functionId) {
        return each.setup().before().equals(functionId) || each.setup().functions().values().stream().anyMatch(passed -> functionId.equals(passed.functionId()));
    }

    private void duplicate() {
        ScenarioTest copy = new ScenarioTest(UUID.randomUUID().toString(), test.scenarioId(), scenarioOf(test), setup);
        store(List.of(copy), "Could not duplicate the test", () -> { projectChanged(); flushThen(() -> { list.begun(); open(copy.id()); }); });
    }

    /** A test beside this one, on nothing but the values of these cases. It is not run, and the Library stays as it is. */
    void newTest(List<ScenarioResult> chosen) {
        if (running) { Toast.warn(this, WAIT); return; }
        flushThen(() -> {
            if (test == null) return;
            String old = test.id();
            int values = TriedValues.count(chosen);
            TriedValues.Changed made;
            try { made = TriedValues.only(scenario, setup, kept.containsKey(old) ? kept.get(old).lists() : Map.of(), chosen); }
            catch (IllegalArgumentException refused) { Toast.warn(this, refused.getMessage()); return; }
            Scenario its = made.own() ? copyOf(made.scenario(), made.scenario().name() + " · " + several(values)) : made.scenario();
            ScenarioTest next = new ScenarioTest(UUID.randomUUID().toString(), its.id(), its, made.setup());
            store(List.of(next), "Could not make the test", () -> {
                projectChanged();
                flushThen(() -> { list.begun(); open(next.id()); });
                removed.offer(this, "New test with " + several(values) + ". Nothing was sent" + (made.lists() < 2 ? "" : ". It has " + made.lists() + " lists, so every value of one is tried with every value of the others"), () -> {
                    if (!running && test != null && test.id().equals(next.id())) flushThen(() -> { open(old); takeBack(List.of(next), List.of()); }); else takeBack(List.of(next), List.of());
                });
            });
        });
    }
    private static String several(int values) { return values == 1 ? "1 value" : String.format(java.util.Locale.ENGLISH, "%,d values", values); }
    /** Under an id of its own the Library does not replace it. */
    private static Scenario copyOf(Scenario scenario, String name) { return scenario.withIdentity(UUID.randomUUID().toString(), name); }

    /** Writes the values a list gave into this test, which then does not read the list again. */
    void keepValues(String text, List<String> values) {
        if (running) { Toast.warn(this, WAIT); return; }
        flushThen(() -> {
            if (test == null || !TriedValues.reads(scenario, setup, text)) return;
            ScenarioTest before = test.withSetup(setup);
            TriedValues.Changed made = TriedValues.keep(scenario, setup, text, values);
            Scenario its = made.own() ? copyOf(made.scenario(), made.scenario().name()) : null;
            ScenarioTest next = its == null ? before.withSetup(made.setup()) : new ScenarioTest(before.id(), its.id(), its, made.setup());
            store(List.of(next), "Could not keep the values", () -> {
                projectChanged();
                removed.offer(this, "The test keeps " + several(values.size()) + (its == null ? "" : ", in a copy of the scenario of its own") + ". The list is not read again", () -> flushThen(() -> {
                    ScenarioTest now = project.test(next.id()).orElse(null);
                    if (running || now == null || !now.scenarioId().equals(next.scenarioId()) || !now.setup().inputs().equals(next.setup().inputs())) { Toast.warn(this, "Not undone: the test was changed or deleted since, or is running"); return; }
                    store(List.of(new ScenarioTest(now.id(), before.scenarioId(), before.scenario(), now.setup().withInputs(before.setup().inputs()))), "Could not undo", this::projectChanged);
                }));
            });
        });
    }

    private void store(List<ScenarioTest> changed, String problem, Runnable after) {
        writeProject(() -> {
            try {
                project.save(List.of(), changed);
                SwingUtilities.invokeLater(() -> { if (!closed) after.run(); });
            } catch (RuntimeException failure) { SwingUtilities.invokeLater(() -> ioError(problem, failure)); }
        });
    }

    /** Tests whose deletion is not stored yet: they do not start any more, or their results would bring them back. */
    private final Set<String> deleting = new java.util.HashSet<>();

    /** The test and its results go; both can be taken back. */
    void delete(TestList.Row row) {
        String id = row.test().id();
        if (running || !deleting.add(id)) return;
        boolean open = test != null && test.id().equals(id);
        if (open) { commitSetupFields(); setupSave.stop(); }
        ScenarioTest last = open ? asStored(test, setup) : row.test();
        if (open) setupDirty = false;
        int at = rows.indexOf(row);
        ScenarioTest next = rows.size() < 2 ? null : rows.get(at + 1 < rows.size() ? at + 1 : Math.max(0, at - 1)).test();
        writeProject(() -> {
            try {
                ScenarioRun stored = project.lastRun(id).orElse(null);
                project.deleteTest(id);
                SwingUtilities.invokeLater(() -> {
                    deleting.remove(id);
                    if (closed) return;
                    ScenarioRun result = kept.remove(id);
                    if (test != null && test.id().equals(id)) { if (next == null) openNone(); else open(next.id()); } // else another one was opened meanwhile
                    projectChanged();
                    removed.offer(this, "Deleted the test “" + ChooserPopup.clip(row.title(), 60) + "”", () -> writeProject(() -> {
                        try {
                            project.saveTest(last);
                            if (stored != null) project.saveRun(id, stored);
                            SwingUtilities.invokeLater(() -> { if (result != null) kept.put(id, result); projectChanged(); if (!running) flushThen(() -> open(id)); });
                        } catch (RuntimeException failure) { SwingUtilities.invokeLater(() -> ioError("Could not bring the test back", failure)); }
                    }));
                });
            } catch (RuntimeException failure) { SwingUtilities.invokeLater(() -> { deleting.remove(id); ioError("Could not delete the test", failure); projectChanged(); }); }
        });
    }

    /** The file of this scenario is about to go: its tests take it over as it is now. {@code after} runs once they have. */
    void keepCopy(Scenario now, Runnable after) {
        List<ScenarioTest> older = tests().stream().filter(each -> each.scenarioId().equals(now.id()) && !now.equals(each.scenario())).toList();
        if (older.isEmpty()) { after.run(); return; }
        List<String> judged = older.stream().filter(each -> each.scenario() != null).map(ScenarioTest::id).toList(); // nothing else would say so once the file is gone
        writeProject(() -> {
                try { // the results first: if the rest fails, they still say what judged them
                    for (String id : judged) { ScenarioRun stored = project.lastRun(id).orElse(null); if (stored != null) project.saveRun(id, stored.doubted(OLDER)); } // the stored one: it may hold more than the one in memory
                    project.save(List.of(), older.stream().map(each -> each.withScenario(now)).toList());
                }
                catch (RuntimeException failure) { SwingUtilities.invokeLater(() -> { projectChanged(); ioError("Could not keep the scenario with its tests, so it was not deleted", failure); }); return; }
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    for (String id : judged) if (kept.containsKey(id)) {
                        kept.replace(id, kept.get(id).doubted(OLDER));
                        if (!running && test != null && test.id().equals(id)) results.restore(now.name(), now.about(), kept.get(id));
                    }
                    projectChanged();
                    after.run();
                });
        });
    }
    private static final String OLDER = "The scenario was changed after this run. Test again to judge with it as it is now";

    /** Whether a run judges by this scenario right now. */
    boolean testing(String scenarioId) { return running && tested.scenarioId().equals(scenarioId); }

    /** What stops working without this flow, for the question before it is deleted. */
    List<String> testsOfFlow(String flowId) {
        List<ProjectFunction> stopped = project.functions().stream().filter(function -> runner.made().flows(function).stream().anyMatch(each -> each.flowId().equals(flowId))).toList(); // also those made of steps that call one
        Set<String> calling = stopped.stream().map(ProjectFunction::id).collect(Collectors.toSet());
        List<String> functions = stopped.stream().map(ProjectFunction::name).toList();
        List<String> names = calling.isEmpty() ? List.of() : tests().stream().filter(each -> calling.stream().anyMatch(id -> uses(each, id))).map(this::nameOf).toList();
        List<String> out = new ArrayList<>();
        if (!functions.isEmpty()) out.add((functions.size() == 1 ? "Function " : "Functions ") + few(functions) + ", with every request in Repeater or Intruder that calls " + (functions.size() == 1 ? "it" : "them"));
        if (!names.isEmpty()) out.add((names.size() == 1 ? "1 scenario test: " : names.size() + " scenario tests: ") + few(names));
        return out;
    }
    private static String few(List<String> names) {
        return String.join(", ", names.subList(0, Math.min(3, names.size()))) + (names.size() > 3 ? ", …" : "");
    }

    /** Every test of the scenario keeps what it chose for the function. The old name stays too, so undoing the rename needs no new choice. */
    void functionRenamed(Scenario before, String oldName, String newName) {
        renamed(before.id(), "function", setup -> {
            ScenarioSetup next = ScenarioRefactor.function(before, setup, oldName, newName).setup();
            Map<String, ScenarioSetup.Passed> functions = new LinkedHashMap<>(setup.functions());
            functions.putAll(next.functions());
            return next.withFunctions(functions);
        });
    }

    /** The same for who a person of the scenario is. */
    void personRenamed(String scenarioId, String oldName, String newName) {
        renamed(scenarioId, "person", setup -> {
            ScenarioSetup next = ScenarioRefactor.person(setup, oldName, newName);
            return next.people().containsKey(oldName) ? next.withPerson(Scenario.Who.of(newName), next.people().get(oldName)) : next;
        });
    }

    private void renamed(String scenarioId, String what, java.util.function.UnaryOperator<ScenarioSetup> rename) {
        commitSetupFields();
        List<ScenarioTest> changed = new ArrayList<>();
        for (ScenarioTest each : tests()) if (each.scenarioId().equals(scenarioId) && !each.setup().equals(ScenarioSetup.empty())) {
            ScenarioSetup next = rename.apply(each.setup());
            if (next.equals(each.setup())) continue;
            if (test != null && each.id().equals(test.id())) { setup = next; setupDirty = true; setupSave.restart(); }
            else changed.add(each.withSetup(next));
        }
        if (!changed.isEmpty()) store(changed, "Could not rename the " + what + " in the tests that use it", this::refreshRows);
    }

    private final dev.nquangit.corestra.ui.retry.AnswerQuestion answerQuestion = new dev.nquangit.corestra.ui.retry.AnswerQuestion();

    /** Asks before anything is sent, from the answers saved with the flows this test calls. */
    private void offerAnswerQuestion() {
        java.util.Set<String> used = setup.functions().values().stream().map(ScenarioSetup.Passed::functionId).collect(java.util.stream.Collectors.toSet());
        java.util.Set<String> ids = project.functions().stream().filter(function -> used.contains(function.id())).map(ProjectFunction::flowId).collect(java.util.stream.Collectors.toSet());
        List<FlowDefinition> called = safeFlows().stream().filter(flow -> ids.contains(flow.id())).toList();
        answerQuestion.offer(() -> called.stream().flatMap(flow -> dev.nquangit.corestra.http.answer.AnswerGuess.samples(flow).stream()).toList());
    }

    /** Lets the user say what the answers of a server mean, from any request shown here. */
    void setAnswerRules(dev.nquangit.corestra.http.answer.AnswerRules.Store rules) {
        answerQuestion.setStore(rules, () -> {
            if (!results.rows().isEmpty() && !running) Toast.show(this, UiPalette.Tone.INFO, "The results on screen were judged before; test again to judge them this way", null, null);
        });
        offerAnswerQuestion();
        results.sent.meaning = sent -> {
            String id = test == null ? "" : test.id();
            if (dev.nquangit.corestra.ui.retry.AnswerRuleDialog.ask(this, rules, sent.request(), sent.status(), sent.response()))
                Toast.show(this, UiPalette.Tone.INFO, "Answers are read this way from now on. The results on screen were judged before", "Run this case again", () -> { if (sameTest(id)) results.runAgain(); });
        };
        functionsView.sent.meaning = sent -> dev.nquangit.corestra.ui.retry.AnswerRuleDialog.ask(functionsView, rules, sent.request(), sent.status(), sent.response());
    }

    private void mustRefuse(List<ScenarioResult> rows, boolean on) {
        if (running) { Toast.warn(this, WAIT); return; }
        Set<String> keys = rows.stream().map(Allowed::key).collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        List<String> next = new ArrayList<>(setup.mustRefuse());
        next.removeAll(keys);
        if (on) next.addAll(keys);
        int allowed = setup.allowed().size(); String id = test.id();
        ScenarioSetup changed = setup.withMustRefuse(next);
        if (on) changed = changed.withAllowed(setup.allowed().stream().filter(each -> !keys.contains(each.key())).toList());
        changeSetup(changed);
        judgeAgain();
        Toast.show(this, UiPalette.Tone.INFO, (on ? "From now on accepting this breaks a rule" : "Accepting this no longer breaks a rule") + (setup.allowed().size() < allowed ? ". It is not allowed any more" : ""),
                rows.size() == 1 ? "Run this case again" : "Run them again", () -> {
                    if (sameTest(id)) runAgain(rows.stream().map(ScenarioRun::label).distinct().toList());
                });
    }
    /** A toast outlives the choice of a test: its button never runs another one. */
    private boolean sameTest(String id) {
        boolean same = test != null && test.id().equals(id);
        if (!same) Toast.warn(this, "Open that test again to run its case");
        return same;
    }
    private static final String WAIT = "Wait for this test, or stop it first";

    /** Takes what these cases found as right for this app, from now on and in the results on screen. */
    private void allow(List<ScenarioResult> rows) {
        if (running) { Toast.warn(this, WAIT); return; }
        String reason = AllowForm.ask(this, rows);
        if (reason != null && !running) allow(rows, reason);
    }

    void allow(List<ScenarioResult> rows, String reason) {
        Set<String> keys = rows.stream().map(Allowed::key).collect(Collectors.toSet());
        List<Allowed> next = new ArrayList<>(setup.allowed());
        for (ScenarioResult row : rows) if (Allowed.of(row, next).isEmpty()) next.add(Allowed.of(row, reason)); // other values of the same change may have found the same
        judgeWith(setup.withAllowed(next).withMustRefuse(setup.mustRefuse().stream().filter(key -> !keys.contains(key)).toList()),
                rows.size() == 1 ? "Allowed in this test: “" + ChooserPopup.clip(ScenarioRun.label(rows.getFirst()), 60) + "”. Another finding of this case is still reported" : "Allowed in this test: " + rows.size() + " findings. Other findings of these cases are still reported");
    }

    private void noLongerAllowed(List<ScenarioResult> rows) {
        if (running) { Toast.warn(this, WAIT); return; }
        List<Allowed> next = new ArrayList<>(setup.allowed());
        for (ScenarioResult row : rows) {
            if (Allowed.of(row, next).isEmpty()) next.removeIf(each -> each.key().equals(Allowed.key(row)));
            for (var one = Allowed.of(row, next); one.isPresent(); one = Allowed.of(row, next)) next.remove(one.get()); // an Undo may have brought a second one back
        }
        judgeWith(setup.withAllowed(next), "No longer allowed in this test: " + (rows.size() == 1 ? "“" + ChooserPopup.clip(ScenarioRun.label(rows.getFirst()), 60) + "”" : rows.size() + " cases"));
    }

    /** Makes a new manual flow of a case, with the scenario and settings as they are now. */
    void openInManual(ScenarioResult row) {
        commitSetupFields();
        Scenario its = scenario; ScenarioSetup now = setup;
        boolean changed = changedSinceRun(test) || settingsChangedSinceRun(test); Map<String, List<String>> lists = kept.containsKey(test.id()) ? kept.get(test.id()).lists() : Map.of();
        background.execute(() -> {
            try {
                CaseFlow made = runner.caseFlow(its, now, lists, ScenarioRun.label(row), row.path());
                var copy = made.toManual(flows);
                List<String> notes = new ArrayList<>(made.left());
                if (changed) notes.addFirst("The scenario or the settings changed after this run. This flow is made from what they are now");
                SwingUtilities.invokeLater(() -> {
                    try { shell.openManual.open(copy, made.people(), notes); }
                    catch (RuntimeException refused) { Toast.warn(this, ScenariosPanel.message(refused)); }
                });
            } catch (RuntimeException failed) { SwingUtilities.invokeLater(() -> Toast.warn(this, "No manual flow was made. " + ScenariosPanel.message(failed))); }
        });
    }

    private void judgeWith(ScenarioSetup next, String said) {
        ScenarioSetup old = setup; String id = test.id();
        changeSetup(next);
        judgeAgain();
        Toast.show(this, UiPalette.Tone.INFO, said, "Undo", () -> {
            if (running || test == null || !test.id().equals(id)) { Toast.warn(this, "Open that test again to change what is allowed"); return; }
            changeSetup(setup.withAllowed(undone(old.allowed(), next.allowed(), setup.allowed())).withMustRefuse(undone(old.mustRefuse(), next.mustRefuse(), setup.mustRefuse()))); // what was said since stays
            judgeAgain();
        });
    }

    /** {@code now} without the step from {@code before} to {@code after}. */
    static <T> List<T> undone(List<T> before, List<T> after, List<T> now) {
        Set<T> added = new java.util.HashSet<>(after), back = new java.util.LinkedHashSet<>(before);
        before.forEach(added::remove); after.forEach(back::remove); now.forEach(back::remove);
        return java.util.stream.Stream.concat(now.stream().filter(each -> !added.contains(each)), back.stream()).toList();
    }

    private void judgeAgain() {
        results.judgeAgain();
        matrix.results(results.judged());
        refreshRows();
    }

    private ScenarioRun judged(ScenarioTest each) { return kept.get(each.id()).judgedBy((test != null && test.id().equals(each.id()) ? setup : each.setup()).allowed()); }


    /** Sessions, flows, functions, or the whole project (import, clean-up) changed outside this page. */
    void projectChanged() {
        shell.countFunctions(project.functions().size());
        functionsView.refreshShown();
        if (running) return;
        commitSetupFields();
        if (test != null && !setupDirty) {
            ScenarioTest stored = project.test(test.id()).orElse(null);
            if (stored != null) { test = stored; setup = stored.setup(); scenario = Objects.requireNonNullElse(scenarioOf(stored), NOTHING); }
        }
        refreshPeople();
        rebuildSetup();
        refreshPlan();
        scheduleEstimate();
        refreshRows();
    }

    /** Refuses with a reason while a run, a function being tried or a save would write into a project that is being cleaned or imported. */
    void assertIdle() {
        if (running) throw new IllegalStateException("Stop the running scenario test and wait for it to finish first");
        if (functionsView.trying()) throw new IllegalStateException("Stop the function being tried in Functions, or wait for it, first");
        if (cleaning != null) throw new IllegalStateException("A clean-up is running in Scenarios. Wait for it first");
        commitSetupFields(); // typed there and not taken over yet: it is saved first
        if (!setupProblem.isBlank()) throw new IllegalStateException("The test “" + title.getText() + "” is not saved (" + setupProblem
                + "). Press Retry in Scenarios, or open another test there and choose “Continue without saving”");
        if (setupDirty || writes.get() > 0) throw new IllegalStateException("Scenarios is still saving. Try again in a moment");
    }

    /** The project's data is being deleted: forgets tests and runs, so that nothing here writes them back. The scenarios stay. */
    void clearProject() {
        kept.clear();
        restored.clear();
        removed.clear();
        setupSave.stop();
        rows = List.of();
        list.show(rows, null);
        openNone();
        shell.testsChanged();
    }

    /** Runs {@code task}, which writes to the project, on the background thread. */
    private void writeProject(Runnable task) {
        writes.incrementAndGet();
        background.execute(() -> { try { task.run(); } finally { writes.decrementAndGet(); } });
    }

    /** Title, what this test fills in, and the switch between plan and results. */
    private JComponent head() {
        run.addActionListener(event -> toggleRun());
        openScenario.addActionListener(event -> shell.showLibrary(scenario.id()));
        openScenario.setToolTipText("Shows the scenario. It is shared by all projects, and this test does not change it");
        me.addActionListener(event -> peopleChanged());
        other.addActionListener(event -> peopleChanged());
        before.addActionListener(event -> {
            if (!fillingPeople && !running && before.getSelectedItem() instanceof ScenariosPanel.Person chosen) changeSetup(setup.withBefore(chosen.id()));
        });
        before.setToolTipText("A function that puts things back, such as emptying the cart, so that one case does not change the next. "
                + "Only functions without parameters are listed. It runs as the first person under Run as.");
        JPanel limits = ScenariosPanel.wrap();
        limits.add(together(new JLabel("Stop after"), maxRequests, new JLabel("requests,")));
        limits.add(together(decidingLabel, maxDeciding, new JLabel("times (blank = as planned),")));
        limits.add(together(new JLabel("and wait"), waitMillis, new JLabel("ms before values are read again")));
        limits.add(recheck);
        recheck.setToolTipText(Tooltips.text("A value that breaks a rule is run once more on its own. Not broken again: it reads Check, with both runs. Until you choose, this is on when the lists make more than 50 cases."));
        recheck.addActionListener(event -> changeSetup(setup.withRecheck(recheck.isSelected())));
        decidingLabel.setLabelFor(maxDeciding);
        maxDeciding.setToolTipText(Tooltips.text("The step that decides is the last one that changes something, for example the payment, or the one chosen in the function. The run stops before it would be sent once more than this."));
        for (JTextField field : limitFields()) takesOver(field, this::limitsChanged);
        JPanel reset = ScenariosPanel.wrap();
        reset.add(before);
        reset.add(new JLabel("runs before each case, to put things back"));
        setupRows.setLayout(new javax.swing.BoxLayout(setupRows, javax.swing.BoxLayout.Y_AXIS));
        rare.addAll(List.of(ScenariosPanel.row("Reset", reset), ScenariosPanel.row("Limits", limits)));
        more.addActionListener(event -> { moreShown = !moreShown; updateSettings(); });
        settings.addActionListener(event -> { if (test != null) settingsShown.put(test.id(), !setupRows.isVisible()); updateSettings(); });
        for (JComponent line : List.of(functionRows, ScenariosPanel.row("Run as", peopleRow), inputRow, ScenariosPanel.row("", more), rare.get(0), rare.get(1))) setupRows.add(line);
        for (JButton fold : List.of(settings, more)) fold.setHorizontalAlignment(javax.swing.SwingConstants.LEFT);
        JPanel filled = new JPanel(new BorderLayout());
        filled.setBorder(BorderFactory.createCompoundBorder(new ThemeBorder(1, 0, 1, 0, UiPalette::line), BorderFactory.createEmptyBorder(2, 6, 2, 6)));
        filled.add(settings, BorderLayout.NORTH);
        filled.add(setupRows, BorderLayout.CENTER);

        JPanel last = new JPanel(new BorderLayout(10, 0));
        last.setBorder(BorderFactory.createEmptyBorder(5, 6, 5, 6));
        last.add(view, BorderLayout.WEST);
        last.add(status, BorderLayout.CENTER);
        JPanel head = new JPanel(new BorderLayout());
        head.add(ScenariosPanel.titleRow(title, about, openScenario, run), BorderLayout.NORTH);
        head.add(filled, BorderLayout.CENTER);
        head.add(last, BorderLayout.SOUTH);
        return head;
    }

    /** Stays on one line when the row wraps. */
    /** A choice behind its name; a narrow window never parts them. */
    private static JComponent named(JLabel name, JComponent choice) {
        JPanel pair = new JPanel(new BorderLayout(5, 0));
        pair.add(name, BorderLayout.WEST);
        pair.add(choice, BorderLayout.CENTER);
        return pair;
    }

    private static JComponent together(JComponent... parts) {
        JPanel group = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 5, 0));
        for (JComponent part : parts) group.add(part);
        return group;
    }

    /** Folds what is set for a test: all of it once there are results, unless something is missing; what is rarely changed always. */
    private void updateSettings() {
        boolean missing = estimate != CHECKING && !estimate.problems().isEmpty();
        if (missing && !openForMissing && test != null) settingsShown.remove(test.id()); // folded while it was complete
        openForMissing |= missing; // and stays open: the user is at work in it
        moreShown |= missing && estimate.problems().stream().anyMatch(problem -> problem.contains("before each case") || problem.startsWith("Before each case") || problem.endsWith("clear the limit"));
        boolean results = test != null && (kept.containsKey(test.id()) || view.getSelected() == View.RESULTS);
        boolean shown = settingsShown.getOrDefault(test == null ? "" : test.id(), !results || openForMissing), rarely = moreShown;
        String limits = "stops after " + setup.maxRequests() + " requests", often = setup.maxDeciding() > 0 ? ", or " + setup.maxDeciding() + " that decide" : "";
        List<String> line = shown ? List.of() : settingsInShort(limits + often, 20), whole = shown ? line : settingsInShort(limits + often, 200);
        settings.setText(shown ? "▾ Settings" : "▸ " + String.join(" · ", line) + " · Change");
        settings.setToolTipText(shown ? null : Tooltips.text((line.equals(whole) ? "" : String.join(" · ", whole) + "\n") + scenario.functions().stream().map(fn -> fn.name() + " = " + (setup.functions().get(fn.name()) == null ? "not used" : flowOf(setup.functions().get(fn.name())))).collect(Collectors.joining("\n"))));
        more.setText(rarely ? "▾ More" : "▸ More · " + (setup.before().isBlank() ? "nothing runs before each case" : before.getSelectedItem() + " runs before each case") + " · " + limits + often);
        setupRows.setVisible(shown);
        rare.forEach(row -> row.setVisible(rarely));
    }

    /** What Test would send, in one line: who, which flows, which values, and where it stops; names no longer than {@code longest}, so “Change” stays in sight. */
    private List<String> settingsInShort(String limits, int longest) {
        long used = scenario.functions().stream().filter(fn -> setup.functions().containsKey(fn.name())).count();
        String values = scenario.inputs().stream().map(input -> { String value = setup.inputs().getOrDefault(input.name(), input.value()); return input.name() + " " + (LiveList.of(value) == null ? value : ListField.states(value)); }).collect(Collectors.joining(", "));
        List<Scenario.Who> persons = ScenarioPlanner.people(ScenarioPlanner.asked(scenario, setup));
        String who = persons.stream().map(one -> (one == Scenario.Who.ME ? "" : one == Scenario.Who.OTHER ? (one == persons.getFirst() ? "Other person " : "other person ") : one + " ")
                + ChooserPopup.clip(String.valueOf((one == Scenario.Who.ME ? me : one == Scenario.Who.OTHER ? other : named.getOrDefault(one, other)).getSelectedItem()), longest)).collect(Collectors.joining(", "));
        return java.util.stream.Stream.of(who,
                used + (used == 1 ? " function" : " functions"), ChooserPopup.clip(values, 2 * longest), setup.before().isBlank() ? "" : ChooserPopup.clip(String.valueOf(before.getSelectedItem()), longest) + " runs before each case", limits).filter(part -> !part.isBlank()).toList();
    }

    private String flowOf(ScenarioSetup.Passed passed) { return project.function(passed.functionId()).flatMap(function -> function.ofSteps() ? Optional.of(function.name() + ", " + steps(function)) : flows.resolve(function.flowId()).map(flow -> flows.label(flow) + function.part(flow))).orElse("deleted"); }
    private static String steps(ProjectFunction function) { int all = function.steps().all().size(); return all == 1 ? "1 step" : all + " steps"; }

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
        if (!text.equals(field.getText())) { field.setText(text); field.setCaretPosition(0); } // a long list shows its start
        field.putClientProperty(FILLED, field.getText()); // not the text: a field shows lines in its own way
    }
    /** Typed since the field was filled, and not taken over yet. */
    private static boolean typed(JTextField field) { return !field.getText().equals(field.getClientProperty(FILLED)); }
    private List<String> typedTexts() { return setupFields.keySet().stream().filter(TestsPage::typed).map(JTextField::getText).toList(); }

    /** One choice for everybody the scenario sends as; me only when it does. */
    private void showPeople() {
        List<Scenario.Who> used = ScenarioPlanner.people(ScenarioPlanner.asked(scenario, setup));
        List<?> now = List.of(used, scenario.people());
        if (now.equals(peopleShown)) return;
        peopleShown = now;
        named.clear();
        peopleRow.removeAll();
        for (Scenario.Who who : used) {
            if (who == Scenario.Who.ME) peopleRow.add(used.stream().anyMatch(Scenario.Who::named) ? named(new JLabel("me"), me) : me);
            else if (who == Scenario.Who.OTHER) {
                otherLabel.setText(used.contains(Scenario.Who.ME) ? "and the other person" : "The other person");
                peopleRow.add(named(otherLabel, other));
            } else {
                JComboBox<ScenariosPanel.Person> choice = new JComboBox<>();
                JLabel name = new JLabel(who.name());
                name.setLabelFor(choice);
                String about = scenario.people().stream().filter(person -> person.name().equals(who.name())).map(Scenario.Person::about).findFirst().orElse("");
                for (JComponent part : List.of(name, choice)) part.setToolTipText(Tooltips.text(about));
                choice.addActionListener(event -> peopleChanged());
                named.put(who, choice);
                peopleRow.add(named(name, choice));
            }
        }
        peopleRow.revalidate();
        peopleRow.repaint();
        refreshPeople();
    }

    private void rebuildSetup() {
        showPeople();
        functionRows.removeAll();
        elsewhere.clear();
        setupControls.clear();
        Map<String, ProjectFunction> projectFunctions = new LinkedHashMap<>();
        project.functions().forEach(function -> projectFunctions.put(function.id(), function));
        Map<String, FlowDefinition> byId = new HashMap<>();
        safeFlows().forEach(flow -> byId.put(flow.id(), flow));
        FlowFit fit = scenario.functions().isEmpty() ? null : fit();
        for (Scenario.Fn function : scenario.functions()) functionRows.add(functionRow(function, projectFunctions, byId, fit));
        functionRows.revalidate();
        functionRows.repaint();
        inputFields.removeAll();
        setupFields.keySet().retainAll(limitFields());
        for (Scenario.Input input : scenario.inputs()) {
            String value = setup.inputs().getOrDefault(input.name(), input.value());
            boolean many = isList(scenario, input.name());
            ValuesField field = new ValuesField("", Math.clamp(value.length() + 1, 6, 24), many);
            ListField list = many ? new ListField(input.name(), field, lists(), next -> { inputChanged(input, next); rebuildSetup(); }) : null;
            if (list == null) fill(field, value); else list.show(value, text -> fill(field, text));
            field.setToolTipText(Tooltips.text(input.about() + (input.value().isBlank() ? "" : "\nThe scenario says: " + input.value())));
            takesOver(field, () -> inputChanged(input, field.getText()));
            JLabel name = new JLabel(input.name());
            name.setLabelFor(field);
            inputFields.add(name);
            inputFields.add(list == null ? field : list);
            inputFields.add(howMany(input.name(), field));
            setupControls.add(list == null ? field : list);
        }
        inputFields.revalidate();
        inputRow.setVisible(!scenario.inputs().isEmpty());
        fillLimits();
        setupControls.addAll(List.of(maxRequests, maxDeciding, waitMillis, recheck, me, other, before));
        setupControls.addAll(named.values());
        fillBefore(projectFunctions);
        setupControls.forEach(component -> component.setEnabled(!running));
        offerAnswerQuestion();
    }

    private void changeMade() { manyValues.change(this, test.withSetup(setup)); }

    /** What a list of a test can be read from: every function of the project, called as somebody of this test. */
    private ListBox.Source lists() { return lists(() -> scenario, () -> setup); }
    private ListBox.Source lists(Supplier<Scenario> its, Supplier<ScenarioSetup> how) {
        return new ListBox.Source() {
            @Override public List<String> results() { // what reads a whole list comes first
                return java.util.stream.Stream.of(true, false).flatMap(whole -> project.functions().stream().flatMap(function -> function.returns().entrySet().stream().filter(result -> !result.getKey().contains(".") && FunctionSlots.every(result.getValue()) == whole)
                        .map(result -> function.name() + "." + result.getKey())).distinct().sorted(String.CASE_INSENSITIVE_ORDER)).distinct().toList();
            }
            @Override public List<Scenario.Who> people() {
                return java.util.stream.Stream.of(List.of(Scenario.Who.ME, Scenario.Who.OTHER), ScenarioPlanner.people(its.get())).flatMap(List::stream).distinct().toList();
            }
            @Override public ListBox.Read read(dev.nquangit.corestra.scenario.LiveList list) { return TestsPage.this.read(list, its.get(), how.get()); }
        };
    }

    /** Sends the requests of a live list once and gives its values; off the UI thread. */
    /** Lists that are read now for a dialog. */
    private final java.util.concurrent.atomic.AtomicInteger reading = new java.util.concurrent.atomic.AtomicInteger();
    private ListBox.Read read(dev.nquangit.corestra.scenario.LiveList list, Scenario its, ScenarioSetup how) {
        if (running) return new ListBox.Read(List.of(), 0, "A test is running. Stop it or wait, then read the list");
        if (functionsView.trying()) return new ListBox.Read(List.of(), 0, "A function is being tried; wait for it or stop it");
        ScenarioRunner.ListRead got;
        reading.incrementAndGet();
        try { got = runner.readList(list, its, how); } finally { reading.decrementAndGet(); }
        CorestraLog.info(CorestraLog.Area.SCENARIOS, list.shown(), got.problem().isEmpty() ? "Read " + got.values().size() + " values" : "Not read: " + got.problem(), "");
        return new ListBox.Read(got.values(), got.leftOut() + got.over(), got.problem());
    }

    /** Behind an input that reads as several values: how many cases they make, or that they are sent as one text. */
    private JLabel howMany(String input, ValuesField field) {
        JLabel note = new JLabel();
        note.setForeground(UiPalette.muted());
        note.setBorder(javax.swing.BorderFactory.createEmptyBorder(0, 0, 0, 8)); // the next value starts right behind it
        boolean list = isList(scenario, input);
        Runnable show = () -> {
            String says = field.says();
            note.setText(!says.matches("\\d+ values") ? "" : list ? says : "sent as one text");
            if (note.getText().isEmpty() && field.getText().contains("\n")) note.setText("⏎ = line break");
            note.setToolTipText(!note.getText().equals("sent as one text") ? null : Tooltips.text("No “For each value” of this scenario uses " + input + ", so it is not a list here"));
            note.setVisible(!note.getText().isEmpty());
            inputFields.revalidate();
        };
        field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent event) { show.run(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent event) { show.run(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent event) { show.run(); }
        });
        show.run();
        return note;
    }

    /** Whether the scenario reads this input as a list: the values of a “For each value”, or the texts a value may end as. */
    static boolean isList(Scenario scenario, String input) {
        java.util.regex.Pattern used = java.util.regex.Pattern.compile("\\{\\{\\s*" + java.util.regex.Pattern.quote(input) + "\\s*}}");
        return scenario.rules().stream().anyMatch(rule -> rule.refuse() == null && rule.must().text() && used.matcher(rule.than()).find()) || isList(scenario.run(), used);
    }
    private static boolean isList(List<Scenario.Block> blocks, java.util.regex.Pattern used) {
        return blocks.stream().anyMatch(block -> block.vary() != null && used.matcher(block.values()).find() || isList(block.blocks(), used));
    }

    /** Which flow is this function here, and where its values go; while nothing is chosen, what other tests chose. */
    private JComponent functionRow(Scenario.Fn fn, Map<String, ProjectFunction> functions, Map<String, FlowDefinition> byId, FlowFit fit) {
        ScenarioSetup.Passed passed = setup.functions().get(fn.name());
        ProjectFunction bound = passed == null ? null : functions.get(passed.functionId());
        FlowDefinition flow = bound == null ? null : byId.get(bound.flowId());
        JPanel content = ScenariosPanel.wrap();
        boolean gone = bound == null && passed != null && passed.functionId() != null && !passed.functionId().isBlank();
        JButton button = StyledButton.neutral(gone ? "Deleted function  ▾" : bound != null ? ChooserPopup.clip(bound.ofSteps() ? bound.name() + " · " + steps(bound) : flow == null ? bound.name() + " (flow deleted)" : chosen(fn, passed, bound, flow, 48), 90) + "  ▾"
                : fn.optional() ? "Not used  ▾" : (fn.params().isEmpty() && fn.returns().isEmpty() ? "Choose a flow…" : "Choose a flow and its values…") + "  ▾");
        List<String> open = flow == null && (bound == null || !bound.ofSteps()) ? List.of() : java.util.stream.Stream.concat(fn.params().stream().filter(name -> !bound.params().containsKey(passed.name(name))),
                fn.returns().stream().filter(name -> !bound.returns().containsKey(passed.name(name)))).toList();
        if (!open.isEmpty() || flow == null && !(bound != null && bound.ofSteps()) && !(bound == null && fn.optional() && !gone)) button.setIcon(new ScenariosPanel.ToneDot(UiPalette.Tone.WARN));
        button.setToolTipText(Tooltips.text(String.join("\n", java.util.stream.Stream.of(fn.signature(), fn.about(), flow == null ? "" : flows.label(flow) + bound.part(flow), flow == null ? "" : places(fn, passed, bound, flow)).filter(line -> !line.isBlank()).toList())));
        button.addActionListener(event -> chooseFunction(button, fn, bound));
        content.add(button);
        setupControls.add(button);
        if (!open.isEmpty()) { // the flow is chosen, but not where these values are in it
            List<String> to = open.stream().filter(fn.params()::contains).toList(), from = open.stream().filter(name -> !to.contains(name)).toList();
            JButton set = StyledButton.neutral("Choose where " + String.join(", and where ", java.util.stream.Stream.of(to.isEmpty() ? "" : String.join(" and ", to) + (to.size() == 1 ? " goes" : " go"),
                    from.isEmpty() ? "" : String.join(" and ", from) + (from.size() == 1 ? " is read" : " are read")).filter(part -> !part.isEmpty()).toList()) + "…");
            set.addActionListener(event -> placeValues(fn, bound));
            content.add(set);
            setupControls.add(set);
        } else if (flow != null && !fn.params().isEmpty()) {
            JButton also = StyledButton.ghost("");
            also.setVisible(false); // until every request of the flow was looked through
            also.setToolTipText("The value goes into one step only. If the server goes by the other one, change where it goes");
            also.addActionListener(event -> placeValues(fn, bound));
            content.add(also);
            setupControls.add(also);
            elsewhere.put(fn.name(), also);
        }
        FlowFit.Known known = bound == null ? fit.suggestions(fn).stream().findFirst().orElse(null) : null;
        if (known != null) {
            FlowDefinition its = byId.get(known.function().flowId());
            JButton take = StyledButton.neutral("Use " + ChooserPopup.clip(its == null ? known.function().name() : chosen(fn, known.passed(), known.function(), its, 30), 60));
            take.addActionListener(event -> choose(fn, known.function(), known.passed()));
            content.add(take);
            setupControls.add(take);
            if (known.tests() > 0) { JLabel also = new JLabel(known.tests() == 1 ? "as another test does" : "as " + known.tests() + " other tests do"); also.setForeground(UiPalette.muted()); content.add(also); }
        } else if (bound == null && !fn.about().isBlank()) {
            JLabel says = new JLabel(ChooserPopup.clip(fn.about(), 110)); says.setForeground(UiPalette.muted()); content.add(says);
        }
        return ScenariosPanel.row(ChooserPopup.clip(fn.name(), 24), content);
    }

    /** "available of Bank accounts", or "Bank transfer · amount"; a flow name longer than {@code longest} is cut, so the part of the flow stays in sight. */
    private String chosen(Scenario.Fn fn, ScenarioSetup.Passed passed, ProjectFunction function, FlowDefinition flow, int longest) {
        String name = ChooserPopup.clip(flows.label(flow), longest) + function.part(flow);
        String reads = String.join(", ", fn.returns().stream().map(result -> function.returns().get(passed.name(result))).filter(Objects::nonNull).map(slot -> last(slot.selector())).toList());
        String takes = String.join(", ", fn.params().stream().map(param -> function.params().get(passed.name(param))).filter(Objects::nonNull).map(slot -> last(slot.selector())
                + (slot.isVariable() || flow.steps().size() < 2 ? "" : " in " + stepName(slot, flow))).toList());
        return (reads.isEmpty() ? name : reads + " of " + name) + (takes.isEmpty() ? "" : " · sets " + takes);
    }
    private static String last(String selector) { return selector.isBlank() ? "the body" : selector.replaceFirst("^pointer:/", ""); }

    private static String places(Scenario.Fn fn, ScenarioSetup.Passed passed, ProjectFunction function, FlowDefinition flow) {
        List<String> lines = new ArrayList<>();
        fn.params().forEach(name -> lines.add(name + " goes to " + place(function.params().get(passed.name(name)), flow)));
        fn.returns().forEach(name -> lines.add(name + " is read from " + place(function.returns().get(passed.name(name)), flow)));
        return String.join("\n", lines);
    }
    private static String place(ProjectFunction.Slot slot, FlowDefinition flow) {
        if (slot == null) return "nowhere yet";
        if (slot.isVariable()) return "variable " + slot.selector();
        return stepName(slot, flow) + " · "
                + slot.kind().replaceFirst("^REQUEST_", "").replace('_', ' ').toLowerCase(java.util.Locale.ROOT) + " " + last(slot.selector());
    }

    private static String stepName(ProjectFunction.Slot slot, FlowDefinition flow) {
        return flow.steps().stream().filter(step -> step.id().equals(slot.stepId())).map(dev.nquangit.corestra.flow.FlowStep::name).findFirst().orElse("a deleted step");
    }

    /** Asks where the values of a function go. Other tests may use the same function: a place they rely on only changes there when the user says so. */
    void placeValues(Scenario.Fn required, ProjectFunction current) { placeValues(required, current, ""); }
    private void placeValues(Scenario.Fn required, ProjectFunction current, String failed) {
        ProjectFunction latest = failed.isEmpty() ? functionsView.latest(current) : current;
        ScenarioSetup.Passed chosen = setup.functions().get(required.name());
        Map<String, String> names = chosen != null && latest.id().equals(chosen.functionId()) ? chosen.names() : Map.of();
        // A value the scenario already gives under another name of this function is not a new one.
        Scenario.Fn asked = new Scenario.Fn(required.name(), required.params().stream().map(name -> names.getOrDefault(name, name)).toList(),
                required.returns().stream().map(name -> names.getOrDefault(name, name)).toList(), required.about(), required.optional());
        // Requests in Repeater may call a stored function as it is, so one more parameter makes a new function.
        boolean own = project.function(latest.id()).filter(stored -> !stored.params().keySet().containsAll(asked.params())).isPresent();
        String note = own ? "“" + latest.name() + "” stays as it is, because requests in Repeater may call it without " + String.join(", ", asked.params().stream().filter(name -> !latest.params().containsKey(name)).toList()) + ". This is a new function for this test." : "";
        FunctionDialog.show(this, own ? latest.copy(project.functions()) : latest, asked, flows, project.functions(), failed, null, note, functionsView.trial()).ifPresent(function -> {
            ProjectFunction before = project.function(function.id()).orElse(null);
            if (function.ofSteps() && !(function.params().keySet().containsAll(asked.params()) && function.returns().keySet().containsAll(asked.returns()))) Toast.warn(this, function.name() + " does not have everything this test asks for: " + required.signature());
            if (before == null) { storeAndBind(required, function); return; }
            List<String> others = tests().stream().filter(each -> !each.id().equals(test.id()) && uses(each, function.id())).map(this::nameOf).toList();
            boolean same = Objects.equals(before.steps(), function.steps()) && before.flowId().equals(function.flowId()) && before.from().equals(function.from()) && before.to().equals(function.to()) && before.decides().equals(function.decides()) && function.params().entrySet().containsAll(before.params().entrySet()) && function.returns().entrySet().containsAll(before.returns().entrySet());
            if (others.isEmpty() || same) { storeAndBind(required, function); return; }
            String all = others.size() == 1 ? "Both tests" : "All " + (others.size() + 1) + " tests";
            int answer = MessageDialogs.showOptionDialog(this, "“" + function.name() + "” is also used by " + String.join(", ", others) + ".\nWhich tests should use the change?", "Function used by other tests",
                    javax.swing.JOptionPane.DEFAULT_OPTION, javax.swing.JOptionPane.QUESTION_MESSAGE, null, new Object[]{"Only this test", all, "Cancel"}, "Only this test");
            if (answer == 0) storeAndBind(required, function.ofSteps() ? function.copy(project.functions()) : new ProjectFunction(UUID.randomUUID().toString(), dev.nquangit.corestra.util.Duplicates.copyName(function.name(), project.functions().stream().map(ProjectFunction::name).toList()),
                    function.flowId(), function.params(), function.returns(), function.decides(), function.from(), function.to()));
            else if (answer == 1) storeAndBind(required, function);
        });
    }

    private void fillBefore(Map<String, ProjectFunction> functions) {
        fillingPeople = true;
        before.removeAllItems();
        before.addItem(new ScenariosPanel.Person("", "Nothing"));
        List<ProjectFunction> usable = functions.values().stream().filter(function -> function.params().isEmpty() || function.id().equals(setup.before())).toList();
        List<String> labels = UniqueLabels.of(usable.stream().map(ProjectFunction::name).toList());
        for (int i = 0; i < usable.size(); i++) before.addItem(new ScenariosPanel.Person(usable.get(i).id(), labels.get(i)));
        selectPerson(before, setup.before(), "Deleted function");
        fillingPeople = false;
    }

    private void inputChanged(Scenario.Input input, String text) {
        Map<String, String> inputs = new LinkedHashMap<>(setup.inputs());
        if (text.equals(input.value())) inputs.remove(input.name()); else inputs.put(input.name(), text);
        changeSetup(setup.withInputs(inputs));
        showPeople(); // a list may be read as somebody nobody else asks for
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
                Toast.warn(this, none ? "Not changed: this limit goes from 1 to " + ScenarioSetup.MAX_REQUESTS + ", and empty means no limit" : "This limit goes up to " + ScenarioSetup.MAX_REQUESTS + "; now " + setup.maxDeciding());
            if (setup.maxRequests() != most || setup.waitMillis() != wait)
                Toast.warn(this, "Limits go from 1 to " + ScenarioSetup.MAX_REQUESTS + " requests and from 0 to 60000 ms; now " + setup.maxRequests() + " requests, " + setup.waitMillis() + " ms");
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
        if (test == null) return;
        ScenarioSetup stored = setupDirty ? setup : project.test(test.id()).map(ScenarioTest::setup).orElse(setup);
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
        if (running) { Toast.warn(this, "Wait for this test, or stop it first"); return; }
        Scenario.Block changed = ScenarioPlanner.mutation(scenario);
        if (changed == null || !changed.changes().contains(Scenario.Change.valueOf(key.substring(0, key.indexOf(':'))))) {
            Toast.info(this, "The scenario does not make this kind of change.");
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
        refreshTitle();
        plan.rebuild(null);
        Scenario.Block changed = ScenarioPlanner.mutation(scenario);
        view.setSegmentEnabled(View.STEPS, changed != null);
        if (changed == null && view.getSelected() == View.STEPS) view.setSelected(View.PLAN);
        List<ScenarioPlanner.Cell> cells;
        try { cells = changed == null ? List.of() : planner.cells(changed.mutate(), setup); } catch (RuntimeException failure) { cells = List.of(); ioError("Could not list the steps of the flow", failure); }
        matrix.show(cells, changed == null ? List.of() : changed.changes());
        matrix.results(results.judged());
    }

    private void refreshTitle() {
        TestList.Row row = test == null ? null : TestList.find(rows, test.id());
        title.setText(row == null ? scenario.name() : row.title());
        about.setText(scenario.about().isBlank() ? " " : scenario.about().replaceAll("\\s+", " "));
        about.setToolTipText(Tooltips.text(scenario.about()));
    }

    /** Names of the tests that use this function. */
    private List<String> usedBy(String functionId) {
        List<ScenarioTest> all = tests();
        return all.stream().filter(each -> uses(each, functionId)).map(this::nameOf).toList();
    }
    private String nameOf(ScenarioTest each) {
        TestList.Row row = TestList.find(rows, each.id());
        Scenario its = scenarioOf(each);
        return row != null ? row.title() : its == null ? NOTHING.name() : its.name();
    }

    private void chooseFunction(Component anchor, Scenario.Fn required, ProjectFunction current) {
        List<ProjectFunction> functions = project.functions();
        List<FlowDefinition> all = safeFlows();
        List<ChooserPopup.Option> options = new ArrayList<>();
        for (FlowFit.Known known : fit().suggestions(required)) if (known.tests() > 0) options.add(new ChooserPopup.Option(known.function().ofSteps() ? known.function().name() + " · " + steps(known.function()) : chosen(required, known.passed(), known.function(), flows.resolve(known.function().flowId()).orElseThrow(), 200),
                known.tests() == 1 ? "in 1 test" : "in " + known.tests() + " tests", false, false, () -> choose(required, known.function(), known.passed())).inGroup("As in other tests"));
        List<String> labels = UniqueLabels.of(all.stream().map(flows::label).toList());
        for (int i = 0; i < all.size(); i++) {
            FlowDefinition flow = all.get(i);
            options.add(new ChooserPopup.Option(labels.get(i), flow.steps().size() == 1 ? "1 step" : flow.steps().size() + " steps", current != null && current.whole() && current.flowId().equals(flow.id()), false,
                    () -> chooseFlow(required, flow)).inGroup("Flows"));
        }
        List<String> names = UniqueLabels.of(functions.stream().map(ProjectFunction::name).toList());
        for (int i = 0; i < functions.size(); i++) {
            ProjectFunction candidate = functions.get(i);
            options.add(new ChooserPopup.Option(names.get(i), candidate.ofSteps() ? "made of " + steps(candidate) : all.stream().filter(flow -> flow.id().equals(candidate.flowId())).findFirst().map(flow -> flows.label(flow) + candidate.part(flow)).orElse("(flow deleted)"), candidate == current, false,
                    () -> pick(required, candidate)).inGroup("Functions already set up"));
        }
        if (current != null) options.add(new ChooserPopup.Option("Its steps, and where its values go…", current.name(), false, true,
                () -> placeValues(required, current)).inGroup("Actions"));
        if (setup.functions().containsKey(required.name()) || !ScenarioPlanner.noLongerAsked(scenario, setup).isEmpty()) options.add(new ChooserPopup.Option(required.optional() ? "Do not use" : "Clear", required.optional() ? "Rules that need it are not checked" : "Choose nothing for now", false, true,
                () -> clearBinding(required.name())).inGroup("Actions"));
        ChooserPopup.show(anchor, "Choose a flow for " + required.name(), required.about().isBlank() ? required.signature() : required.about(), options);
    }

    /** Uses the flow, and asks only for the values that have no place of the same name in it. */
    void chooseFlow(Scenario.Fn required, FlowDefinition flow) {
        String id = test.id();
        FlowFit fit = fit();
        background.execute(() -> { // reads every request of the flow
            ProjectFunction made;
            try { made = fit.forFlow(required, flow); }
            catch (RuntimeException failure) { SwingUtilities.invokeLater(() -> ioError("Could not read the flow “" + flow.name() + "”", failure)); return; }
            SwingUtilities.invokeLater(() -> {
                if (closed || running || test == null || !test.id().equals(id)) return;
                boolean complete = made.params().keySet().containsAll(required.params()) && made.returns().keySet().containsAll(required.returns());
                if (complete) storeAndBind(required, made); else placeValues(required, made);
            });
        });
    }

    /** A choice that is replaced goes also under the name its function had before a rename. */
    private void dropOldNames(Map<String, ScenarioSetup.Passed> bindings, ScenarioSetup.Passed replaced) {
        if (replaced != null) bindings.entrySet().removeIf(each -> replaced.equals(each.getValue()) && scenario.functions().stream().noneMatch(fn -> fn.name().equals(each.getKey())));
    }

    void choose(Scenario.Fn required, ProjectFunction function, ScenarioSetup.Passed passed) {
        commitSetupFields();
        String before = FlowFit.flowOf(scenario, setup, project.functions());
        Map<String, ScenarioSetup.Passed> bindings = new LinkedHashMap<>(setup.functions());
        ScenarioSetup.Passed replaced = bindings.get(required.name());
        if (replaced == null && required.optional()) bindings.keySet().removeAll(ScenarioPlanner.noLongerAsked(scenario, setup)); // this answers what became of them
        dropOldNames(bindings, replaced);
        bindings.put(required.name(), passed);
        ScenarioSetup next = setup.withFunctions(bindings);
        if (required.name().equals(FlowFit.subject(scenario)) && !function.flowId().equals(before)) { // other steps: what was switched off means nothing there
            FlowDefinition flow = flows.resolve(function.flowId()).orElse(null);
            if (flow != null) next = FlowFit.withSteps(scenario, next, function.of(flow));
        }
        changeSetup(next);
        projectChanged(); // the function itself may have changed while the choice stayed the same
    }

    private List<FlowDefinition> safeFlows() {
        try { return flows.all(); } catch (RuntimeException failure) { ioError("Could not read the flows", failure); return List.of(); }
    }

    /** A function with too few parameters or results is completed first; what it already has stays for the other scenarios. */
    private void pick(Scenario.Fn required, ProjectFunction chosen) {
        ProjectFunction function = functionsView.latest(chosen);
        if (function.params().size() >= required.params().size() && function.returns().size() >= required.returns().size()) bind(required, function);
        else placeValues(required, function);
    }

    void storeAndBind(Scenario.Fn required, ProjectFunction function) {
        String id = test.id();
        functionsView.store(function, failure -> {
            if (failure != null) {
                ioError("Could not store the function “" + function.name() + "”", failure);
                placeValues(required, function, "Not stored: " + ScenariosPanel.message(failure));
            } else if (test != null && test.id().equals(id) && !running) bind(required, function);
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
        if (names != null) choose(required, function, new ScenarioSetup.Passed(function.id(), names));
    }

    private Map<String, String> mapping(Scenario.Fn required, ProjectFunction function) {
        ScenarioSetup.Passed chosen = setup.functions().get(required.name());
        if (chosen != null && !chosen.names().isEmpty() && required.params().stream().map(chosen::name).allMatch(function.params()::containsKey)
                && required.returns().stream().map(chosen::name).allMatch(function.returns()::containsKey)) return chosen.names(); // edited, or a copy of it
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
        bindings.keySet().removeAll(ScenarioPlanner.noLongerAsked(scenario, setup));
        dropOldNames(bindings, bindings.remove(name));
        changeSetup(setup.withFunctions(bindings));
        rebuildSetup();
        refreshPlan();
    }

    private void refreshPeople() {
        fillingPeople = true;
        me.removeAllItems();
        other.removeAllItems();
        ScenariosPanel.choices(people, "As captured").forEach(me::addItem);
        ScenariosPanel.choices(people, "Not chosen").forEach(other::addItem);
        selectPerson(me, setup.me(), GONE);
        selectPerson(other, setup.other(), GONE);
        named.forEach((who, choice) -> {
            choice.removeAllItems();
            ScenariosPanel.choices(people, "Not chosen").forEach(choice::addItem);
            selectPerson(choice, setup.person(who), GONE);
        });
        fillingPeople = false;
    }

    private static void selectPerson(JComboBox<ScenariosPanel.Person> combo, String id, String gone) {
        for (int i = 0; i < combo.getItemCount(); i++) if (combo.getItemAt(i).id().equals(id)) {
            combo.setSelectedIndex(i);
            return;
        }
        combo.addItem(new ScenariosPanel.Person(id, gone)); // never shown as "As captured": that is not who would be sent
        combo.setSelectedIndex(combo.getItemCount() - 1);
    }

    private static final String GONE = "Deleted session";

    /** The planner's estimate, plus what only this page knows: a chosen person that no longer exists. */
    private ScenarioPlanner.Estimate estimate(Scenario scenario, ScenarioSetup setup, Set<String> known) {
        ScenarioPlanner.Estimate value = planner.estimate(scenario, setup);
        List<Scenario.Who> gone = ScenarioPlanner.people(ScenarioPlanner.asked(scenario, setup)).stream().filter(who -> !known.contains(setup.person(who))).toList();
        if (gone.isEmpty()) return value;
        List<String> problems = new ArrayList<>(value.problems());
        problems.add("The session chosen " + (gone.getFirst().named() ? "for " + gone.getFirst() : "under Run as") + " was deleted; choose another");
        return new ScenarioPlanner.Estimate(problems, value.cases(), value.requests(), value.deciding(), value.again(), value.notes());
    }

    /** What the open test would do now, or why it cannot run. */
    private ScenarioPlanner.Estimate estimateNow() {
        return test == null ? new ScenarioPlanner.Estimate(List.of("Choose a test"), 0, 0) : scenario == NOTHING
                ? new ScenarioPlanner.Estimate(List.of(shell.libraryLoaded() ? "Its scenario is not in the library" : "The scenarios are still being read"), 0, 0) : estimate(scenario, setup, names().keySet());
    }

    private void peopleChanged() {
        if (fillingPeople || running) return;
        ScenariosPanel.Person mine = (ScenariosPanel.Person) me.getSelectedItem(), theirs = (ScenariosPanel.Person) other.getSelectedItem();
        ScenarioSetup next = setup.withPeople(mine == null ? "" : mine.id(), theirs == null ? "" : theirs.id());
        for (var choice : named.entrySet()) if (choice.getValue().getSelectedItem() instanceof ScenariosPanel.Person person) next = next.withPerson(choice.getKey(), person.id());
        changeSetup(next);
    }

    private void changeSetup(ScenarioSetup next) {
        if (running || test == null || next.equals(setup)) return;
        setup = next;
        setupDirty = true;
        setupSave.restart();
        scheduleEstimate();
        updateStatus();
        refreshRows();
    }

    private void scheduleEstimate() {
        long generation = estimateGeneration.incrementAndGet();
        Scenario snapshot = scenario;
        ScenarioSetup setupSnapshot = setup;
        if (test == null || scenario == NOTHING) { estimate = estimateNow(); results.plan(List.of(), 0); updateActions(); return; }
        Set<String> known = names().keySet();
        FlowFit fit = fit();
        background.execute(() -> {
            ScenarioPlanner.Estimate next;
            List<String> names = List.of();
            Map<String, String> also = new HashMap<>();
            try {
                next = estimate(snapshot, setupSnapshot, known);
                if (next.problems().isEmpty()) names = runner.cases(snapshot, setupSnapshot, 500);
                for (Scenario.Fn fn : snapshot.functions()) also.put(fn.name(), String.join("; ", fit.elsewhere(fn, setupSnapshot.functions().get(fn.name()))));
            } catch (RuntimeException failure) { next = new ScenarioPlanner.Estimate(List.of(ScenariosPanel.message(failure)), 0, 0); }
            ScenarioPlanner.Estimate value = next;
            List<String> cases = names;
            SwingUtilities.invokeLater(() -> {
                if (closed || generation != estimateGeneration.get() || scenario != snapshot || setup != setupSnapshot) return;
                estimate = value;
                elsewhere.forEach((function, note) -> {
                    String says = also.getOrDefault(function, "");
                    note.setText(ChooserPopup.clip(says, 60) + ". Change…");
                    note.setVisible(!says.isEmpty());
                });
                results.plan(cases, value.cases());
                updateActions();
            });
        });
    }

    private void updateActions() {
        updateSettings();
        boolean ready = estimate.problems().isEmpty();
        run.setEnabled(running || ready);
        run.setToolTipText(Tooltips.text(running ? "Stop this run" : ready ? "Sends the requests of this test" : String.join("\n", estimate.problems())));
        java.awt.Component focused = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        list.list.setEnabled(!running);
        create.setEnabled(!running);
        create.setToolTipText(running ? "A test is running. Stop it or wait" : null);
        boolean known = scenario != NOTHING;
        openScenario.setEnabled(known && shell.scenario(scenario.id()) != null);
        boolean alone = test != null && known && shell.libraryLoaded() && shell.scenario(scenario.id()) == null, made = alone && ManyValuesDialog.madeHere(test, project::function);
        onlyCopy.setVisible(alone && !made);
        fromRepeater.setVisible(made && !running);
        gone.setVisible(test != null && !known && shell.libraryLoaded());
        changedSince.setVisible(!running && test != null && changedSinceRun(test));
        changedSettings.setVisible(!running && test != null && settingsChangedSinceRun(test));
        recheck.setSelected(setup.recheck() == null ? estimate.cases() > ScenarioPlanner.LONG_LIST : setup.recheck());
        results.refreshLists();
        decidingLabel.setText("or when " + (estimate.deciding().size() == 1 ? estimate.deciding().keySet().iterator().next() : "a step that decides") + " was sent");
        setupControls.forEach(component -> component.setEnabled(!running));
        if (running && focused != null && !focused.isEnabled() && SwingUtilities.isDescendingFrom(focused, shell))
            SwingUtilities.invokeLater(results.table::requestFocusInWindow); // else Swing gives it to "Open in Library"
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
        notSaved.setMessage("Not saved: " + setupProblem);
        notSaved.setVisible(!setupProblem.isBlank());
        boolean ready = estimate.problems().isEmpty();
        ScenarioRun lastRun = test == null ? null : kept.get(test.id()); List<ScenarioRunner.CleanUp> left = lastRun == null ? List.of() : lastRun.summary().cleanUp();
        cleanUpLeft.setMessage(cleaning != null ? "Cleaning up…" : "Not cleaned up: " + ChooserPopup.clip(left.stream().map(ScenarioRunner.CleanUp::shown).distinct().collect(Collectors.joining("; ")), 300));
        cleanUpLeft.setAction(cleaning != null ? "■ Stop" : "▶ Run clean-up now");
        cleanUpLeft.setVisible(!running && !left.isEmpty());
        remarks.setMessage(String.join("\n", estimate.notes()));
        remarks.setVisible(!running && ready && test != null && !estimate.notes().isEmpty() && (view.getSelected() != View.RESULTS || results.rows().isEmpty())); // about a run to come, not the one on screen
        status.setIcon(new ScenariosPanel.ToneDot(running ? UiPalette.Tone.INFO : ready ? UiPalette.Tone.OK : UiPalette.Tone.WARN));
        if (running) text = (batch == null ? "" : "Test " + batch.started + " of " + batch.total + " · ") + (progress == null ? "Running…" : "Running · " + progress.cases() + (progress.cases() == 1 ? " case · " : " cases · ")
                + count(progress.requests()) + " · " + progress.running());
        else if (!estimate.problems().isEmpty()) text = "Not ready: " + estimate.problems().getFirst();
        else if (java.util.stream.Stream.concat(scenario.inputs().stream().map(input -> setup.inputs().getOrDefault(input.name(), input.value())), ScenarioPlanner.flatten(scenario.run()).stream().map(Scenario.Block::values)).anyMatch(value -> value != null && LiveList.in(value)))
            text = "Ready · one case for each value the function gives"; // counted when Test has read it
        else text = "Ready · " + deciding() + estimate.cases() + (estimate.cases() == 1 ? " case, about " : " cases, about ") + count(estimate.requests())
                + (estimate.requests() > setup.maxRequests() ? ", but it stops after " + setup.maxRequests() : "");
        if (!running && ready && (estimate.requests() > setup.maxRequests() || overDeciding())) status.setIcon(new ScenariosPanel.ToneDot(UiPalette.Tone.WARN));
        status.setText(text);
        status.setToolTipText(Tooltips.text(!estimate.problems().isEmpty() ? String.join("\n", estimate.problems()) : estimate.deciding().isEmpty() || running ? text
                : text + "\nAfter a sign-in in the middle, the request that found the session ended is sent once more" + (estimate.cases() > 1 ? "\nIncludes one more run in the end, which shows whether something was used up; it is left out when a later case went through" : "")
                + (estimate.again().isEmpty() ? "" : "\n“Or more”: an If/Then rule can send it again, or an answer says how often to repeat")));
    }

    /** Makes the clean-up that is left from the last run of this test; what does not work stays there. While it runs: stops it. */
    private void cleanUp() {
        if (cleaning != null) { cleaning.interrupt(); return; }
        String id = test.id(), named = title.getText(), why = busy(); ScenarioRun run = kept.get(id);
        if (running || run == null || !why.isEmpty()) { if (!why.isEmpty()) Toast.warn(this, why); return; }
        cleaning = new Thread(() -> {
            ScenarioRunner.Tried done = TryOnce.cleanUp(runner, run.summary().cleanUp());
            SwingUtilities.invokeLater(() -> {
                cleaning = null;
                if (closed) return;
                CorestraLog.info(CorestraLog.Area.SCENARIOS, named, done.problem().isBlank() ? "Cleaned up" : "Clean-up: " + done.problem(), TryOnce.way(done.path()));
                if (done.problem().isBlank()) Toast.info(this, "Cleaned up with " + count(done.sent().size())); else Toast.warn(this, "Clean-up: " + done.problem());
                ScenarioRun now = kept.get(id);
                if (now != null) { now = new ScenarioRun(now.at(), now.summary().withCleanUp(done.cleanUp()), now.rows(), now.before(), now.used(), now.lists(), now.listsBefore()); keep(id, now); storeRun(id, now); }
                updateStatus();
            });
        }, "corestra-scenario-try");
        cleaning.setDaemon(true);
        cleaning.start();
        updateStatus();
    }

    /** What else sends requests just now, or blank. */
    private String busy() {
        return reading.get() > 0 ? "A list is being read; wait for it or stop it" : functionsView.trying() ? "A function is being tried; wait for it or stop it" : cleaning != null ? "The clean-up is running; wait for it" : "";
    }

    private void toggleRun() {
        long now = System.currentTimeMillis();
        if (now - runButtonChangedAt < 400) return;
        if (running) stopRun(); else flushThen(() -> testNow(null));
    }

    /** What the run under way is about. */
    private String usedNow = "";

    /** The estimate on screen may be older than a value committed by this very click. */
    private void testNow(List<String> only) {
        if (!busy().isEmpty()) { Toast.warn(this, busy()); return; }
        if (test == null || deleting.contains(test.id())) { Toast.warn(this, "This test is being deleted"); return; }
        estimate = estimateNow();
        updateActions();
        if (estimate.problems().isEmpty()) startRun(only); else Toast.warn(this, estimate.problems().getFirst());
    }

    /** These cases once more, with the scenario and setup as they are now; the rows already there stay. */
    private void runAgain(List<String> labels) {
        if (running) Toast.warn(this, WAIT); else flushThen(() -> testNow(labels));
    }

    /** The cases that are run again, in words. */
    private static String named(List<String> labels) {
        return "“" + String.join("”, “", labels.subList(0, Math.min(3, labels.size()))) + "”" + (labels.size() > 3 ? " and " + (labels.size() - 3) + " more" : "");
    }

    /** What the lists of this run gave, as its thread reported it. */
    private Map<String, List<String>> readNow = Map.of();

    private void startRun(List<String> only) {
        if (running || test == null) return;
        int offset = rowsBefore = only == null ? 0 : results.rows().stream().mapToInt(ScenarioResult::number).max().orElse(0);
        long id = runGeneration.incrementAndGet();
        Scenario snapshot = scenario;
        ScenarioSetup setupSnapshot = setup;
        running = true;
        openForMissing = false;
        usedNow = usedBy(snapshot, setupSnapshot);
        if (only == null || test.scenario() == null) test = test.withScenario(snapshot); // the results are judged by this one
        tested = test;
        // Chosen cases run again with the values they had; a whole run reads its lists anew.
        Map<String, List<String>> lists = new LinkedHashMap<>(only == null || !kept.containsKey(tested.id()) ? Map.of() : kept.get(tested.id()).lists());
        ScenarioTest judgedBy = tested.withSetup(setup);
        writeProject(() -> {
            try { if (!project.test(judgedBy.id()).equals(java.util.Optional.of(judgedBy))) project.saveTest(judgedBy); }
            catch (RuntimeException failure) { SwingUtilities.invokeLater(() -> ioError("Could not store the scenario of this test", failure)); }
        });
        runningOnly = only;
        progress = null;
        if (batch == null || batch.started == 1) runButtonChangedAt = System.currentTimeMillis(); // between two of a batch the button stays Stop
        run.setText("■ Stop");
        run.setRunning(true);
        if (only == null) {
            earlier = kept.get(tested.id()); // stays known until this run has ended
            results.begin(snapshot.name(), snapshot.about(), earlier == null ? Map.of() : earlier.known());
            matrix.results(List.of());
            readNow = Map.of();
        }
        view.setSelected(View.RESULTS);
        updateActions();
        refreshRows();
        java.util.concurrent.atomic.AtomicBoolean told = new java.util.concurrent.atomic.AtomicBoolean();
        runThread = new Thread(() -> {
            ScenarioRunner.Summary summary;
            try {
                summary = runner.run(snapshot, setupSnapshot, only, lists,
                        result -> {
                            if (!lists.isEmpty() && !told.getAndSet(true)) runEvents.add(new RunEvent.Read(id, new LinkedHashMap<>(lists))); // read before the first case
                            runEvents.add(new RunEvent.Result(id, only == null ? result : result.named(offset + result.number(), ScenarioRun.AGAIN + result.label())));
                        },
                        value -> runEvents.add(new RunEvent.Progress(id, value)));
            } catch (Throwable failure) { // whatever it was, the page must not stay on "Running"
                summary = new ScenarioRunner.Summary(Thread.currentThread().isInterrupted() ? ScenarioRunner.End.STOPPED
                        : ScenarioRunner.End.FAILED, 0, 0, ScenariosPanel.message(failure));
            }
            runEvents.add(new RunEvent.End(id, summary));
        }, "corestra-scenario-run");
        runThread.setDaemon(true);
        runThread.start();
        CorestraLog.info(CorestraLog.Area.SCENARIOS, title.getText(), only == null ? "Scenario run started" : "Run again: " + String.join(", ", only), "");
    }

    private void stopRun() {
        Thread thread = runThread;
        if (batch != null) batch.stopped = true; // also when the running test has just ended by itself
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
            else if (event instanceof RunEvent.Read read && runningOnly == null) { readNow = read.lists(); results.showLists(readNow, earlier == null ? null : earlier.lastLists()); }
            else if (event instanceof RunEvent.End end) ended = end.value();
        }
        if (!added.isEmpty()) {
            results.add(added);
            matrix.results(results.judged());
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
            Set<String> doubts = new java.util.LinkedHashSet<>(whole.warnings());
            if (summary.end() == ScenarioRunner.End.FAILED) doubts.add("Running " + named(runningOnly) + " again did not finish: " + summary.note());
            doubts.addAll(summary.warnings());
            ScenarioRun others = kept.get(tested.id());
            String apart = named(runningOnly) + (runningOnly.size() == 1 ? " was" : " were") + " run again with other settings than the other cases";
            doubts.remove(apart);
            if (others != null && !others.used().isEmpty() && !same(usedNow, others.used(), Objects.requireNonNullElse(tested.scenario(), NOTHING))) doubts.add(apart);
            summary = new ScenarioRunner.Summary(whole.end(), whole.cases(), whole.requests(), whole.note(), List.copyOf(doubts), summary.cleanUp());
        }
        if (kept.containsKey(tested.id()) && !kept.get(tested.id()).summary().cleanUp().isEmpty()) // of an earlier run, and still there
            summary = summary.withCleanUp(java.util.stream.Stream.concat(kept.get(tested.id()).summary().cleanUp().stream(), summary.cleanUp().stream()).distinct().toList());
        long now = System.currentTimeMillis();
        List<ScenarioResult> judged = new ScenarioRun(now, summary, results.judged(), Map.of()).judged();
        ScenarioRun ended = ended(summary, now);
        earlier = null;
        results.finish(ended.summary(), now);
        results.showLists(ended.lists(), ended.listsBefore());
        keep(tested.id(), ended);
        storeRun(tested.id(), ended);
        String prefix = switch (summary.end()) {
            case DONE -> judged.stream().anyMatch(row -> row.verdict() == ScenarioResult.Verdict.OBSERVED) ? "Observed" : "Done";
            case STOPPED -> "Stopped";
            case REQUEST_LIMIT -> summary.note().isBlank() ? "Request limit reached" : summary.note();
            case FAILED -> "Failed";
        };
        String done = prefix + " · " + summary.cases() + (summary.cases() == 1 ? " case · " : " cases · ") + count(summary.requests()) + " · "
                + counts(judged)
                + (summary.partly() ? ". Some rules were not checked" : "") + (results.changed() > 0 ? " · " + results.changed() + " not as before" : "");
        if (runningOnly != null) {
            List<ScenarioResult> again = results.judged().stream().filter(row -> row.number() > rowsBefore && runningOnly.contains(ScenarioRun.label(row))).toList();
            boolean one = runningOnly.size() == 1;
            done = (ofThisRun.end() == ScenarioRunner.End.DONE ? "Ran again" : "Ran again, not finished") + " · " + (one ? runningOnly.getFirst() : again.size() + " of " + runningOnly.size() + " cases") + " · " + count(ofThisRun.requests())
                    + (again.isEmpty() ? "" : " · " + (one ? ScenarioReport.words(again.getLast()) : counts(again)));
            if (!results.rows().isEmpty()) results.selectResult(ResultOrder.ordered(again).stream().findFirst().orElse(results.rows().getLast()).number()); // the worst of them
        }
        libraryChanged(); // it may have been edited meanwhile
        updateSettings();
        status.setText(done);
        GroupedList.Outcome outcome = outcome(ended.judgedBy(setup.allowed()));
        status.setIcon(new ScenariosPanel.ToneDot(outcome.tone() == UiPalette.Tone.MUTED && !OBSERVED.equals(outcome) ? UiPalette.Tone.WARN : outcome.tone()));
        status.setToolTipText(Tooltips.text(done));
        CorestraLog.info(CorestraLog.Area.SCENARIOS, title.getText(), "Scenario run " + prefix.toLowerCase(), String.join("\n", java.util.stream.Stream.concat(java.util.stream.Stream.of(summary.note()), summary.warnings().stream()).filter(line -> !line.isBlank()).toList()));
        List<ScenarioResult> rows = results.rows();
        answerQuestion.offer(() -> rows.stream().flatMap(row -> row.sent().stream()).filter(sent -> !sent.dropped())
                .map(sent -> new dev.nquangit.corestra.http.answer.AnswerGuess.Sample(sent.request(), sent.status(), sent.response())).toList());
        if (batch != null) nextOfBatch();
    }

    /** The run as it is kept: one that ended early keeps the earlier rows of the cases it did not reach. */
    private ScenarioRun ended(ScenarioRunner.Summary summary, long now) {
        ScenarioRun partOf = runningOnly == null ? null : kept.get(tested.id()); // most rows are still those of that run
        ScenarioRun run = new ScenarioRun(now, summary, results.rows(), results.before(), partOf == null ? usedNow : partOf.used(), partOf == null ? readNow : partOf.lists(), partOf != null ? partOf.listsBefore() : earlier == null ? null : earlier.lastLists());
        if (runningOnly != null || summary.end() == ScenarioRunner.End.DONE || earlier == null) return run;
        ScenarioRun whole = run.over(earlier, java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", java.util.Locale.ENGLISH).format(java.time.Instant.ofEpochMilli(earlier.at()).atZone(java.time.ZoneId.systemDefault()))
                + (earlier.used().isEmpty() || same(usedNow, earlier.used(), Objects.requireNonNullElse(tested.scenario(), NOTHING)) ? "" : ", with other settings"));
        int left = whole.rows().size() - run.rows().size();
        if (left == 0) return run;
        List<String> said = new ArrayList<>(summary.warnings());
        said.add("This run did not reach " + left + (left == 1 ? " case; its row is" : " cases; their rows are") + " from an earlier run");
        results.replaceRows(whole.rows());
        return new ScenarioRun(now, summary.withWarnings(said), whole.rows(), run.before(), run.used(), run.lists(), run.listsBefore());
    }

    static String counts(List<ScenarioResult> judged) {
        List<ScenarioResult> observed = judged.stream().filter(row -> row.verdict() == ScenarioResult.Verdict.OBSERVED).toList();
        if (observed.isEmpty()) return verdicts(judged);
        Map<String, Long> answers = observed.stream().map(ResultsView::about).map(about -> about == null ? "not sent" : about.answer().isBlank() ? "no answer" : about.answer().split(": ", 2)[0])
                .collect(Collectors.groupingBy(word -> word, java.util.LinkedHashMap::new, Collectors.counting()));
        List<String> parts = new ArrayList<>();
        for (String first : List.of("accepted", "refused")) if (answers.containsKey(first)) parts.add(String.format(java.util.Locale.ENGLISH, "%,d ", answers.remove(first)) + first);
        answers.forEach((word, times) -> parts.add(String.format(java.util.Locale.ENGLISH, "%,d ", times) + word));
        long unanswered = count(judged, ScenarioResult.Verdict.NO_ANSWER);
        if (observed.size() + unanswered < judged.size()) parts.add(verdicts(judged)); // cases the user wants refused are judged all the same
        else if (unanswered > 0) parts.add(unanswered + " without a verdict");
        return String.join(", ", parts);
    }

    private static String verdicts(List<ScenarioResult> judged) {
        long unanswered = count(judged, ScenarioResult.Verdict.NO_ANSWER), allowed = judged.stream().filter(Allowed::is).count();
        return count(judged, ScenarioResult.Verdict.PROVEN) + " broken, " + count(judged, ScenarioResult.Verdict.CHECK) + " to check" + (unanswered > 0 ? ", " + unanswered + " without a verdict" : "") + (allowed > 0 ? ", " + allowed + " allowed" : "");
    }

    private static long count(List<ScenarioResult> rows, ScenarioResult.Verdict verdict) { return rows.stream().filter(row -> row.verdict() == verdict).count(); }

    private static final GroupedList.Outcome PARTLY = new GroupedList.Outcome("Partly checked", UiPalette.Tone.MUTED), OBSERVED = new GroupedList.Outcome("Observed", UiPalette.Tone.MUTED);

    /** What the list says about a run, given as the user judges it. */
    static GroupedList.Outcome outcome(ScenarioRun run) {
        List<ScenarioResult> judged = run.judged();
        long proven = count(judged, ScenarioResult.Verdict.PROVEN), check = count(judged, ScenarioResult.Verdict.CHECK);
        return proven > 0 ? new GroupedList.Outcome(proven + " broken", UiPalette.Tone.BAD)
                : check > 0 ? new GroupedList.Outcome(check + " to check", UiPalette.Tone.WARN)
                : count(judged, ScenarioResult.Verdict.NO_ANSWER) > 0 ? new GroupedList.Outcome("No verdict", UiPalette.Tone.WARN)
                : run.summary().doubtful() ? new GroupedList.Outcome("In doubt", UiPalette.Tone.WARN)
                : run.summary().end() != ScenarioRunner.End.DONE ? new GroupedList.Outcome("Stopped", UiPalette.Tone.MUTED)
                : run.summary().partly() ? PARTLY : count(judged, ScenarioResult.Verdict.OBSERVED) > 0 ? OBSERVED : new GroupedList.Outcome(judged.stream().anyMatch(Allowed::is) ? "OK, " + judged.stream().filter(Allowed::is).count() + " allowed" : "OK", UiPalette.Tone.OK);
    }

    private void keep(String id, ScenarioRun run) { kept.put(id, run); trimKept(id); }

    /** @param open its texts stay */
    private void trimKept(String open) {
        long size = kept.values().stream().mapToLong(ScenarioRun::textSize).sum();
        for (String old : List.copyOf(kept.keySet())) {
            if (size <= KEPT_TEXT) break;
            if (old.equals(open)) continue;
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

    /** Lists every test with its number of cases, or why it cannot run yet; the ready ones are ticked. */
    private void chooseBatch() {
        if (running) return;
        flushThen(() -> {
            List<TestList.Row> all = rows;
            Set<String> known = names().keySet();
            background.execute(() -> {
                List<BatchPicker.Candidate> candidates = new ArrayList<>();
                for (TestList.Row each : all) {
                    ScenarioSetup its = project.test(each.test().id()).map(ScenarioTest::setup).orElse(each.test().setup());
                    ScenarioPlanner.Estimate value;
                    try { value = each.scenario() == null ? new ScenarioPlanner.Estimate(List.of("Its scenario is not in the library"), 0, 0) : estimate(each.scenario(), its, known); }
                    catch (RuntimeException failure) { value = new ScenarioPlanner.Estimate(List.of(ScenariosPanel.message(failure)), 0, 0); }
                    candidates.add(new BatchPicker.Candidate(each, value, its.maxRequests()));
                }
                SwingUtilities.invokeLater(() -> { if (!closed && !running) startBatch(BatchPicker.ask(this, candidates)); });
            });
        });
    }

    void startBatch(List<TestList.Row> chosen) {
        if (chosen.isEmpty() || running) return;
        if (!busy().isEmpty()) { Toast.warn(this, busy()); return; }
        flushThen(() -> { // the first one may take the place of a test just edited
            batch = new Batch(chosen);
            nextOfBatch();
        });
    }

    /** Opens and runs the next test of the batch; after the last one, or a Stop, says how all of them went. */
    private void nextOfBatch() {
        while (!batch.stopped && !batch.waiting.isEmpty()) {
            TestList.Row next = batch.waiting.poll();
            batch.started++;
            if (deleting.contains(next.test().id()) || !next.test().id().equals(test == null ? "" : test.id()) && !open(next.test().id())) { batch.skipped.add(next.name() + " (deleted)"); continue; }
            estimate = estimateNow();
            if (estimate.problems().isEmpty()) { batch.tested.add(next); startRun(null); return; }
            batch.skipped.add(next.name() + " (" + estimate.problems().getFirst() + ")");
        }
        Batch done = batch;
        batch = null;
        done.waiting.forEach(left -> done.skipped.add(left.name()));
        List<String> lines = done.tested.stream().map(each -> each.title() + ": " + outcome(judged(each.test())).text()).toList();
        long found = done.tested.stream().filter(each -> found(each) > 0).count();
        List<GroupedList.Outcome> others = done.tested.stream().filter(each -> found(each) == 0).map(each -> outcome(judged(each.test()))).toList();
        long partly = others.stream().filter(PARTLY::equals).count(), observed = others.stream().filter(OBSERVED::equals).count(), unclear = others.stream().filter(its -> its.tone() != UiPalette.Tone.OK).count() - partly - observed;
        String text = (done.stopped ? "Stopped after " : "Ran ") + done.tested.size() + (done.tested.size() == 1 ? " test: " : " tests: ") + found + " with findings"
                + (unclear == 0 ? "" : ", " + unclear + " without a clear answer") + (partly == 0 ? "" : ", " + partly + " only partly checked") + (observed == 0 ? "" : ", " + observed + " only observed")
                + (done.skipped.isEmpty() ? "" : ". Not run: " + String.join(", ", done.skipped));
        done.tested.stream().filter(each -> found(each) > 0).max(java.util.Comparator.comparingInt(this::found)).filter(best -> !best.test().id().equals(test.id())).ifPresent(best -> open(best.test().id()));
        if (done.skipped.isEmpty() && unclear + partly == 0) Toast.success(this, text); else Toast.warn(this, text);
        CorestraLog.info(CorestraLog.Area.SCENARIOS, "Scenarios", text, String.join("\n", lines));
    }

    /** 2 = a rule broken, 1 = something to check, 0 = neither. */
    private int found(TestList.Row each) {
        List<ScenarioResult> found = judged(each.test()).rows();
        return count(found, ScenarioResult.Verdict.PROVEN) > 0 ? 2 : count(found, ScenarioResult.Verdict.CHECK) > 0 ? 1 : 0;
    }

    private static final class Batch {
        final java.util.ArrayDeque<TestList.Row> waiting;
        final List<TestList.Row> tested = new ArrayList<>();
        final List<String> skipped = new ArrayList<>();
        final int total;
        int started;
        boolean stopped;
        Batch(List<TestList.Row> chosen) { waiting = new java.util.ArrayDeque<>(chosen); total = chosen.size(); }
    }

    private static String count(long requests) { return requests + (requests == 1 ? " request" : " requests"); }

    private void saveReport() {
        String name = title.getText(), about = scenario.about();
        List<ScenarioResult> rows = results.judged();
        ScenarioRunner.Summary summary = results.summary();
        save(() -> ScenarioReport.run(name, about, summary, rows), "-results.md", "Save report", "Report");
    }

    private void save(java.util.function.Supplier<String> text, String ending, String title, String what) {
        Path file = ScenariosPanel.askFile(this, ScenariosPanel.fileName(this.title.getText()) + ending, title);
        if (file == null) return;
        background.execute(() -> {
            try {
                Files.writeString(file, text.get());
                SwingUtilities.invokeLater(() -> Toast.success(this, what + " saved to " + file.getFileName()));
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> ioError("Could not save " + file.getFileName(), failure));
            }
        });
    }

    private boolean notSaved(String what, String reason, boolean waiting) {
        if (waiting) {
            CorestraLog.report(CorestraLog.Area.SCENARIOS, "Scenarios", "Could not save " + what + ": " + reason);
            boolean goOn = MessageDialogs.confirm(this, what + " could not be saved: " + reason + "\nContinue without saving?", "Not saved", "Continue without saving", "Stay here");
            if (!goOn && test != null) list.show(rows, TestList.find(rows, test.id())); // the row clicked was not opened
            return goOn;
        }
        if (!reason.equals(told.put(what, reason))) ioError("Could not save " + what, new IOException(reason));
        return false;
    }

    private void saveAgain() {
        told.clear(); // the user asked, so the user is told how it went
        saveSetupAsync(null);
    }

    /** Stores what this test fills in; {@code after} (may be null) follows once it is stored, or the user goes on without. */
    private void saveSetupAsync(Runnable after) {
        setupSave.stop();
        if (!setupDirty || test == null) {
            if (after != null) after.run();
            return;
        }
        String id = test.id(), name = title.getText();
        ScenarioSetup snapshot = setup;
        ScenarioTest next = asStored(test, snapshot);
        writeProject(() -> {
            try {
                ScenarioTest stored = project.test(id).orElse(null); // deleted meanwhile: it does not come back
                if (stored != null && !stored.setup().equals(snapshot)) project.saveTest(next);
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    if (test != null && test.id().equals(id)) {
                        setupProblem = "";
                        told.remove("the test “" + name + "”");
                        test = test.withSetup(snapshot); // a run may have given it another scenario meanwhile
                        if (setup == snapshot) setupDirty = false;
                        updateActions();
                    }
                    if (after != null) saveSetupAsync(after); // changed again meanwhile = stored again first
                });
            }
            catch (RuntimeException failure) { SwingUtilities.invokeLater(() -> {
                if (closed) return;
                String reason = ScenariosPanel.message(failure);
                if (test != null && test.id().equals(id)) setupProblem = reason;
                updateStatus();
                if (notSaved("the test “" + name + "”", reason, after != null)) after.run();
            }); }
        });
    }

    void flushThen(Runnable after) {
        commitSetupFields();
        if (!setupDirty && !running && test != null && project.test(test.id()).map(stored -> !stored.setup().equals(setup)).orElse(false)) projectChanged(); // an import wrote past this page: saving would undo it
        saveSetupAsync(() -> {
            if (!running) { after.run(); return; } // what followed the save is too late: the run that started meanwhile owns the page
            Toast.warn(this, "A test has started meanwhile, so nothing was opened or changed. Stop it or wait, then try again");
        });
    }

    private void ioError(String title, Throwable failure) { ScenariosPanel.ioError(this, title, failure); }

    /** Test seam: the open test with what is on screen. */
    ScenarioTest testForTest() { return test == null ? null : test.withSetup(setup); }

    /** Stops the run and the timers; the returned task writes what is not stored yet, on the background thread. */
    Runnable close() {
        commitSetupFields();
        closed = true;
        stopRun();
        ScenarioRun unfinished = null;
        if (running) { // what it found so far is stored; its thread has nobody to report to any more
            drainRunEvents(null);
            ScenarioRunner.Summary so = runningOnly != null && results.summary() != null ? results.summary()
                    : new ScenarioRunner.Summary(ScenarioRunner.End.STOPPED, results.rows().size(), progress == null ? 0 : progress.requests(), "Corestra was closed during this run");
            if (running && !results.rows().isEmpty()) unfinished = ended(so, System.currentTimeMillis());
        }
        setupSave.stop();
        drain.stop();
        plan.close();
        if (cleaning != null) cleaning.interrupt();
        functionsView.close();
        ScenarioRun run = unfinished;
        String of = run == null ? "" : tested.id();
        ScenarioTest edited = setupDirty && test != null ? asStored(test, setup) : null;
        return () -> {
            try { if (run != null) project.saveRun(of, run); }
            catch (RuntimeException failure) { CorestraLog.report(CorestraLog.Area.SCENARIOS, "Scenarios", "Could not store the unfinished run: " + ScenariosPanel.message(failure)); }
            try { if (edited != null) project.saveTest(edited); }
            catch (RuntimeException failure) { CorestraLog.report(CorestraLog.Area.SCENARIOS, "Scenarios", "Could not save the test: " + ScenariosPanel.message(failure)); }
        };
    }

    private sealed interface RunEvent {
        long id();
        record Result(long id, ScenarioResult value) implements RunEvent { }
        record Progress(long id, ScenarioRunner.Progress value) implements RunEvent { }
        /** What the lists of functions gave when the run started ({@link ScenarioRun#lists()}). */
        record Read(long id, Map<String, List<String>> lists) implements RunEvent { }
        record End(long id, ScenarioRunner.Summary value) implements RunEvent { }
    }
}
