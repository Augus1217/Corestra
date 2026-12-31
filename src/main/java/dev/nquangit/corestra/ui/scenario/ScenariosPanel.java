package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFlows;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioProject;
import dev.nquangit.corestra.scenario.ScenarioRunner;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.SegmentedControl;
import dev.nquangit.corestra.ui.component.StableSidebarSplitPane;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.ViewRail;
import dev.nquangit.corestra.ui.component.WrapLayout;
import dev.nquangit.corestra.util.UniqueLabels;

import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Supplier;
import burp.api.montoya.MontoyaApi;
import dev.nquangit.corestra.scenario.ScenarioTest;

/**
 * The Scenarios tab. On the left the tests of this project or the library of scenarios, on the right the open one. The library
 * is shared by all projects and only changed on its own page; a test uses a scenario and says what this project gives it.
 */
public final class ScenariosPanel extends JPanel implements AutoCloseable {
    /** One selectable project person. IDs remain internal; only {@link #name()} is displayed. */
    public record Person(String id, String name) { @Override public String toString() { return name; } }
    enum Page { TESTS, LIBRARY }
    public static final String FUNCTIONS_VIEW = "Functions";

    private final ExecutorService background = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "corestra-scenario-io");
        thread.setDaemon(true);
        return thread;
    });
    private final SegmentedControl<Page> shown = new SegmentedControl<Page>()
            .addSegment(Page.TESTS, "Tests", "Scenarios used on the flows of this project, with their results")
            .addSegment(Page.LIBRARY, "Library", "The scenarios themselves, shared by all projects");
    private final JPanel sides = new JPanel(new CardLayout()), mains = new JPanel(new CardLayout());
    final TestsPage testsPage;
    final LibraryPage libraryPage;
    private ViewRail rail;
    private Runnable openFlowise = () -> { };
    OpenManual openManual = (flows, people, notes) -> { };
    private boolean closed;

    /**
     * Creates the Scenarios workspace. Folder and engine work is kept off Swing's event-dispatch thread.
     */
    public ScenariosPanel(ScenarioProject project, ScenarioPlanner planner, ScenarioRunner runner,
                          ScenarioFlows flows, Supplier<List<Person>> people,
                          Supplier<Path> folder, Consumer<Path> setFolder, MontoyaApi api) {
        super(new BorderLayout());
        testsPage = new TestsPage(this, project, planner, runner, flows, people, background, api);
        libraryPage = new LibraryPage(this, folder, setFolder, background, api);
        sides.add(testsPage.side, Page.TESTS.name());
        sides.add(libraryPage.side, Page.LIBRARY.name());
        mains.add(testsPage, Page.TESTS.name());
        mains.add(libraryPage, Page.LIBRARY.name());
        JPanel side = new JPanel(new BorderLayout());
        StableSidebarSplitPane split = new StableSidebarSplitPane(side, mains, 280).rememberWidth("sidebar.scenarios");
        JPanel top = new JPanel(new BorderLayout(6, 0));
        top.setBorder(BorderFactory.createEmptyBorder(6, 8, 2, 4));
        top.add(shown, BorderLayout.WEST);
        JPanel fold = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        fold.add(split.collapseButton());
        top.add(fold, BorderLayout.EAST);
        side.add(top, BorderLayout.NORTH);
        side.add(sides, BorderLayout.CENTER);
        shown.addChangeListener(this::turned);
        shown.setSelected(Page.TESTS);
        add(split, BorderLayout.CENTER);
        addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentShown(java.awt.event.ComponentEvent event) { projectChanged(); }
        });
    }

    /** Runs "Try once" of the Functions view: like the runner of the tests, but logged as Functions. */
    public void setFunctionRunner(ScenarioRunner runner) { testsPage.functionsView.setRunner(runner); }

    private void turned(Page page) {
        if (page == Page.TESTS) libraryPage.leave();
        ((CardLayout) sides.getLayout()).show(sides, page.name());
        ((CardLayout) mains.getLayout()).show(mains, page.name());
    }

    void showPage(Page page) { if (shown.getSelected() != page) shown.setSelected(page); }

    /** @param scenarioId the scenario to open there; null = the one that is open */
    void showLibrary(String scenarioId) {
        showPage(Page.LIBRARY);
        if (scenarioId != null) libraryPage.show(scenarioId);
    }

    void openTest(String id) {
        showPage(Page.TESTS);
        testsPage.flushThen(() -> testsPage.open(id));
    }

    /** Asks which flow and scenarios to test; both may be null. */
    void newTest(String flowId, String scenarioId) {
        showPage(Page.TESTS);
        testsPage.create(flowId, scenarioId);
    }

    /**
     * "Run with many values…" of a request in Repeater.
     *
     * @param sender whose session a request has
     * @param capture a request as a flow of Manual Testing with one step, not stored
     * @param key    the key of this project in the calls of a request
     * @param keep   stores such a flow in the group with that name, and returns what takes it back
     */
    public ManyValuesDialog manyValues(java.util.function.Function<burp.api.montoya.http.message.requests.HttpRequest, ManyValuesDialog.Sender> sender,
                                       java.util.function.Function<burp.api.montoya.http.message.HttpRequestResponse, FlowDefinition> capture, KeepFlow keep, java.util.function.Supplier<String> key, Runnable showTab) {
        showScenarios = showTab;
        ManyValuesDialog dialog = testsPage.manyValues(made -> keep.keep(made.flow(), made.pair(), ManyValuesDialog.GROUP));
        dialog.connect(sender, capture, key);
        return dialog;
    }
    public interface KeepFlow { Runnable keep(FlowDefinition flow, burp.api.montoya.http.message.HttpRequestResponse pair, String group); }
    private Runnable showScenarios = () -> { };
    void showTests() { showScenarios.run(); showPage(Page.TESTS); }

    /** "Test this flow…": shows this tab and asks which scenarios to try. Sends nothing and changes no scenario. */
    public void testFlow(FlowDefinition flow, Runnable showTab) {
        showTab.run();
        newTest(flow.id(), null);
    }

    /** Shows the tab where flows are made. */
    public void setOpenFlowise(Runnable open) { openFlowise = java.util.Objects.requireNonNull(open); }

    /** Opens a new manual flow. */
    public interface OpenManual {
        /**
         * @param people Session profile ids to send it as; blank = as captured
         * @param notes  what the user has to know about it
         */
        void open(dev.nquangit.corestra.manual.ManualFlowImporter.Result flows, List<String> people, List<String> notes);
    }
    public void setOpenManual(OpenManual open) { openManual = java.util.Objects.requireNonNull(open); }

    /** The tests and functions that stop working without this flow, one line each; empty = none. */
    public List<String> testsOfFlow(String flowId) { return testsPage.testsOfFlow(flowId); }

    // What one page asks the other. Null-safe, because the first one is built before the second.
    Scenario scenario(String id) { return libraryPage == null ? null : libraryPage.scenario(id); }
    List<Scenario> scenarios() { return libraryPage.scenarios(); }
    boolean libraryLoaded() { return libraryPage != null && libraryPage.loaded(); }
    void add(Scenario copy) { libraryPage.add(copy); }
    void keepCopy(Scenario now, Runnable after) { testsPage.keepCopy(now, after); }
    boolean testing(String scenarioId) { return testsPage.testing(scenarioId); }
    void openFlowise() { openFlowise.run(); }
    void libraryChanged() { testsPage.libraryChanged(); }
    void functionRenamed(Scenario before, String oldName, String newName) { testsPage.functionRenamed(before, oldName, newName); }
    void personRenamed(String scenarioId, String oldName, String newName) { testsPage.personRenamed(scenarioId, oldName, newName); }
    List<ScenarioTest> tests() { return testsPage.tests(); }
    List<TestList.Row> testsOf(String scenarioId) { return testsPage.rows().stream().filter(row -> row.test().scenarioId().equals(scenarioId)).toList(); }
    void testsChanged() { if (libraryPage != null) libraryPage.testsChanged(); }
    void countFunctions(int count) { if (rail != null) rail.setCount(FUNCTIONS_VIEW, count); }

    /** Lets the user say what the answers of a server mean, from any request shown here. */
    public void setAnswerRules(dev.nquangit.corestra.http.answer.AnswerRules.Store rules) { testsPage.setAnswerRules(rules); }

    /** Adds the project's functions as a view over every tab: tests call them, and so do requests in Repeater. Returns the view. */
    public FunctionsView setViewRail(ViewRail rail) {
        this.rail = rail;
        rail.addView(FUNCTIONS_VIEW, ViewRail.Icon.FUNCTION, "Functions: your flows with a name, for Scenarios and Repeater", testsPage.functionsView);
        testsPage.projectChanged();
        return testsPage.functionsView;
    }

    /** "Make a function of this flow…": asks for its name and values over the flow, then shows it in Functions. Sends nothing. */
    public void makeFunction(FlowDefinition flow, Component anchor) { testsPage.functionsView.create(anchor, flow.id(), () -> rail.show(FUNCTIONS_VIEW)); }

    /** Opens the functions with this one selected. */
    public void showFunction(String id) {
        rail.show(FUNCTIONS_VIEW);
        testsPage.functionsView.select(id);
    }

    /** Sessions, flows, functions, or the whole project (import, clean-up) changed outside this page. */
    public void projectChanged() { testsPage.projectChanged(); }

    /** A flow changed or another one was selected: names shown in Functions, which may be open over any tab, follow. */
    public void flowsChanged() { testsPage.functionsView.flowsChanged(); }
    /** The same for the people a function can be tried as; any thread. */
    public void peopleChanged() { SwingUtilities.invokeLater(this::flowsChanged); }

    /** Refuses with a reason while a run, a function being tried or a save would write into a project that is being cleaned or imported. */
    public void assertIdle() { testsPage.assertIdle(); }

    /** The project's data is being deleted: forgets tests and runs, so that nothing here writes them back. The scenarios stay. */
    public void clearProject() { testsPage.clearProject(); }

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

    /** The first line of a page: what is open, and what can be done with it. */
    static JComponent titleRow(JLabel title, JLabel about, JComponent... actions) {
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() + 2f));
        about.setForeground(UiPalette.muted());
        for (JLabel label : List.of(title, about)) label.setMinimumSize(new Dimension(0, label.getMinimumSize().height));
        JPanel names = new JPanel(new BorderLayout(0, 2));
        names.add(title, BorderLayout.NORTH);
        names.add(about, BorderLayout.SOUTH);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        for (JComponent action : actions) buttons.add(action);
        JPanel row = new JPanel(new BorderLayout(6, 0));
        row.setBorder(BorderFactory.createEmptyBorder(7, 10, 5, 2));
        row.add(names, BorderLayout.CENTER);
        row.add(buttons, BorderLayout.EAST);
        return row;
    }

    static JPanel wrap() {
        return new JPanel(new WrapLayout(FlowLayout.LEFT, 5, 2)) {
            @Override public void setBounds(int x, int y, int width, int height) {
                boolean resized = width != getWidth();
                super.setBounds(x, y, width, height);
                if (resized) SwingUtilities.invokeLater(this::revalidate); // the height was asked for at the old width
            }
        };
    }

    static JComponent row(String label, JComponent content) {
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

    public static String signature(ProjectFunction function) {
        return function.name() + "(" + String.join(", ", function.params().keySet()) + ")"
                + (function.returns().isEmpty() ? "" : " → " + String.join(", ", function.returns().keySet()));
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

    /** Where to write a file; a file already there is only replaced after a yes. Null = cancelled. */
    static Path askFile(Component parent, String suggested, String title) {
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new java.io.File(suggested));
        if (chooser.showSaveDialog(parent) != JFileChooser.APPROVE_OPTION) return null;
        java.io.File file = chooser.getSelectedFile();
        return file.exists() && !MessageDialogs.confirm(parent, "Replace “" + file.getName() + "”?", title, "Replace file", "Cancel") ? null : file.toPath();
    }


    static String fileName(String name) {
        String clean = name.strip().replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
        return clean.isBlank() ? "scenario" : clean;
    }

    static void ioError(Component anchor, String title, Throwable failure) {
        String problem = title + ": " + message(failure);
        Toast.error(anchor, problem);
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

    /** Test seam: runs {@code task} on the background thread, behind everything queued so far. */
    void behindForTest(Runnable task) { background.execute(task); }

    /** Stops the run, timers, a pending drag and background work, after the last edits are written. */
    @Override public void close() {
        if (closed) return;
        closed = true;
        List<Future<?>> last = List.of(background.submit(testsPage.close()), background.submit(libraryPage.close()));
        try { // bounded: a "changed on disk" question may be waiting for this very thread
            for (Future<?> each : last) each.get(2, java.util.concurrent.TimeUnit.SECONDS);
        }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
        catch (Exception failure) { CorestraLog.report(CorestraLog.Area.SCENARIOS, "Scenarios", "Last edits may not be saved: " + message(failure)); }
        background.shutdownNow();
    }

    record ToneDot(UiPalette.Tone tone) implements Icon {
        @Override public void paintIcon(Component component, Graphics graphics, int x, int y) {
            graphics.setColor(tone.foreground());
            graphics.fillOval(x + 1, y + 1, 7, 7);
        }
        @Override public int getIconWidth() { return 9; }
        @Override public int getIconHeight() { return 9; }
    }
}
