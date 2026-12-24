package dev.nquangit.corestra.ui.scenario;

import burp.api.montoya.MontoyaApi;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.scenario.BlockTree;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFolder;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioProject;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.scenario.ScenarioRunner;
import dev.nquangit.corestra.scenario.ScenarioSetup;
import dev.nquangit.corestra.ui.component.ChooserPopup;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.MenuGroup;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.StatusPill;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.ThemeBorder;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WrapLayout;
import dev.nquangit.corestra.util.UniqueLabels;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JSplitPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Swing screen for composing, setting up and running portable test scenarios. */
public final class ScenariosPanel extends JPanel implements AutoCloseable {
    /** One selectable project person. IDs remain internal; only {@link #name()} is displayed. */
    public record Person(String id, String name) { }

    private final ScenarioProject project;
    private final ScenarioPlanner planner;
    private final ScenarioRunner runner;
    private final Supplier<List<FlowDefinition>> flows;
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
    private final Timer setupSave = new Timer(300, event -> saveSetupAsync());
    private final Timer drain = new Timer(100, this::drainRunEvents);
    private final JButton chooser = StyledButton.neutral("No scenarios ▾");
    private final JButton create = StyledButton.neutral("+ New");
    private final JButton more = StyledButton.icon("⋯", "Scenario actions");
    private final JButton undo = StyledButton.ghost("Undo");
    private final JButton redo = StyledButton.ghost("Redo");
    private final StyledButton run = StyledButton.primary("▶ Test");
    private final JComboBox<PersonItem> me = new JComboBox<>();
    private final JComboBox<PersonItem> other = new JComboBox<>();
    private final JLabel status = new JLabel("Loading scenarios…");
    private final JPanel setupStrip = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 4));
    private final ResultsView results;
    private final ScenarioCanvas canvas;
    private final ScenarioInspector inspector;
    private final JSplitPane editorSplit;
    private final JSplitPane resultsSplit;
    private final List<Component> setupControls = new ArrayList<>();
    private ScenarioFolder folder;
    private List<ScenarioFolder.Entry> entries = List.of();
    private ScenarioFolder.Entry entry;
    private Scenario scenario = Scenario.create(UUID.randomUUID().toString(), "New scenario");
    private ScenarioSetup setup = ScenarioSetup.empty();
    private ScenarioCanvas.Selection selection;
    private ScenarioPlanner.Estimate estimate = new ScenarioPlanner.Estimate(List.of("Loading"), 0, 0);
    private Thread runThread;
    private ScenarioRunner.Progress progress;
    private boolean dirty;
    private boolean setupDirty;
    private boolean saveFailed;
    private boolean running;
    private boolean resultsOpened;
    private boolean fillingPeople;
    private boolean closed;
    private long runButtonChangedAt;

    /**
     * Creates the Scenarios workspace. Folder and engine work is kept off Swing's event-dispatch thread.
     */
    public ScenariosPanel(ScenarioProject project, ScenarioPlanner planner, ScenarioRunner runner,
                          Supplier<List<FlowDefinition>> flows, Supplier<List<Person>> people,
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
        results = new ResultsView(api);
        canvas = new ScenarioCanvas(() -> scenario, this::bundled, this::select,
                this::deleteBlock, this::moveBlock, this::addBlock, this::deleteRule, this::moveRule, this::addRule);
        inspector = new ScenarioInspector(() -> scenario, () -> setup, planner, results::rows, inspectorActions());
        JButton addFunction = canvas.addFunctionButton();
        if (addFunction != null) addFunction.addActionListener(event -> addDeclaredFunction());
        editorSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, canvas, inspector);
        editorSplit.setResizeWeight(1);
        placeOnFirstLayout(editorSplit, 0.75);
        resultsSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, editorSplit, results);
        resultsSplit.setResizeWeight(1);
        placeOnFirstLayout(resultsSplit, 0.93);
        results.setMinimumSize(new Dimension(1, 42));

        JPanel north = new JPanel(new BorderLayout());
        north.add(toolbar(), BorderLayout.NORTH);
        setupStrip.setBorder(new ThemeBorder(0, 0, 1, 0, UiPalette::line));
        north.add(setupStrip, BorderLayout.SOUTH);
        add(north, BorderLayout.NORTH);
        add(resultsSplit, BorderLayout.CENTER);
        bindKeys();
        refreshPeople();
        rebuildSetupStrip();
        updateActions();
        addComponentListener(new java.awt.event.ComponentAdapter() {
            // Sessions, flows and functions change on other tabs.
            @Override public void componentShown(java.awt.event.ComponentEvent event) {
                if (running) return;
                refreshPeople();
                rebuildSetupStrip();
                scheduleEstimate();
            }
        });
        reloadFromDisk(null);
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

    private JPanel toolbar() {
        JPanel bar = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 5));
        bar.setBorder(new ThemeBorder(0, 0, 1, 0, UiPalette::line));
        chooser.addActionListener(event -> showChooser());
        create.addActionListener(event -> newScenario());
        more.addActionListener(event -> scenarioMenu().show(more, 0, more.getHeight()));
        undo.addActionListener(event -> undo());
        redo.addActionListener(event -> redo());
        run.addActionListener(event -> toggleRun());
        me.addActionListener(event -> peopleChanged());
        other.addActionListener(event -> peopleChanged());
        status.setForeground(UiPalette.muted());
        status.setToolTipText(Tooltips.text("Loading scenario"));
        bar.add(chooser);
        bar.add(create);
        bar.add(more);
        bar.add(undo);
        bar.add(redo);
        bar.add(run);
        bar.add(new JLabel("Run as"));
        bar.add(me);
        bar.add(new JLabel("Other"));
        bar.add(other);
        bar.add(status);
        return bar;
    }

    private void bindKeys() {
        getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_Z,
                menuMask()), "scenario.undo");
        getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_Y,
                menuMask()), "scenario.redo");
        getActionMap().put("scenario.undo", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { if (!textFocus()) undo(); }
        });
        getActionMap().put("scenario.redo", new AbstractAction() {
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

    private ScenarioInspector.Actions inspectorActions() {
        return new ScenarioInspector.Actions() {
            @Override public void scenario(Scenario next, String field, boolean typing) { edit(next, "scenario." + field, typing, true); }
            @Override public void setup(ScenarioSetup next) { changeSetup(next, false); }
            @Override public void block(List<Integer> path, Scenario.Block next, String field, boolean typing) {
                edit(scenario.withRun(BlockTree.replace(scenario.run(), path, next)), "block." + path + "." + field, typing, true);
            }
            @Override public void rule(int index, Scenario.Rule next, String field, boolean typing) {
                List<Scenario.Rule> rules = new ArrayList<>(scenario.rules());
                rules.set(index, next);
                edit(scenario.withRules(rules), "rule." + index + "." + field, typing, true);
            }
            @Override public void renameFunction(String oldName, String newName, Scenario.Fn replacement) {
                renameDeclaredFunction(oldName, newName, replacement);
            }
            @Override public void removeFunction(String name) { removeDeclaredFunction(name); }
            @Override public void selectResult(int number) { results.selectResult(number); openResults(); }
        };
    }

    private void showChooser() {
        List<ChooserPopup.Option> options = new ArrayList<>();
        for (ScenarioFolder.Entry candidate : entries) {
            Scenario value = candidate.scenario();
            String label = value == null ? candidate.path() == null ? "Broken scenario" : candidate.path().getFileName().toString() : value.name();
            options.add(new ChooserPopup.Option(label, candidate.problem(), candidate == entry, false,
                    value == null ? null : () -> switchTo(candidate), null, List.of()).inGroup(candidate.group()));
        }
        ChooserPopup.show(chooser, "Scenarios", folderPath.get().toString(), options);
    }

    private JPopupMenu scenarioMenu() {
        List<MenuGroup.Entry> items = new ArrayList<>();
        items.add(menu(MenuGroup.CREATE, "Duplicate", this::duplicate));
        items.add(menu(MenuGroup.EDIT, "Rename…", this::rename));
        items.add(menu(MenuGroup.DELETE, "Delete…", this::deleteScenario));
        items.add(menu(MenuGroup.CREATE, "Import file…", this::importFile));
        items.add(menu(MenuGroup.CLIPBOARD, "Export file…", this::exportFile));
        items.add(menu(MenuGroup.EDIT, "Scenario folder…", this::chooseFolder));
        items.add(menu(MenuGroup.EDIT, "Reload from disk", () -> flushThen(() -> reloadFromDisk(scenario.id()))));
        JPopupMenu popup = MenuGroup.popup(items);
        boolean file = entry != null && !entry.bundled();
        for (Component component : popup.getComponents()) if (component instanceof JMenuItem item) {
            if ((item.getText().startsWith("Delete") || item.getText().startsWith("Rename")) && !file) item.setEnabled(false);
        }
        return popup;
    }

    private static MenuGroup.Entry menu(MenuGroup group, String label, Runnable action) {
        JMenuItem item = new JMenuItem(label);
        item.addActionListener(event -> action.run());
        return new MenuGroup.Entry(group, item);
    }

    private void rebuildSetupStrip() {
        setupStrip.removeAll();
        setupControls.clear();
        if (bundled()) {
            JLabel info = new JLabel("Basic template, read-only");
            info.setForeground(UiPalette.muted());
            setupStrip.add(info);
            JButton duplicate = StyledButton.neutral("Duplicate to edit");
            duplicate.addActionListener(event -> duplicate());
            setupStrip.add(duplicate);
            setupControls.add(duplicate);
        }
        Map<String, ProjectFunction> projectFunctions = new LinkedHashMap<>();
        project.functions().forEach(function -> projectFunctions.put(function.id(), function));
        java.util.Set<String> flowIds = safeFlows().stream().map(FlowDefinition::id).collect(java.util.stream.Collectors.toSet());
        for (Scenario.Fn function : scenario.functions()) {
            ScenarioSetup.Passed passed = setup.functions().get(function.name());
            ProjectFunction bound = passed == null ? null : projectFunctions.get(passed.functionId());
            JButton button = bound == null ? StyledButton.neutral(function.name() + " → choose…")
                    : flowIds.contains(bound.flowId()) ? StyledButton.success(function.name() + " → " + bound.name())
                    : StyledButton.neutral(function.name() + " → " + bound.name() + " (flow missing)");
            if (bound == null || !flowIds.contains(bound.flowId())) button.setIcon(new ToneDot(UiPalette.Tone.WARN));
            button.setToolTipText(Tooltips.text(bound == null ? "Choose the project function for " + function.signature()
                    : function.signature() + " uses " + bound.name()));
            button.addActionListener(event -> chooseFunction(function, bound));
            setupStrip.add(button);
            setupControls.add(button);
        }
        setupStrip.revalidate();
        setupStrip.repaint();
        setupControls.forEach(component -> component.setEnabled(!running));
    }

    private void chooseFunction(Scenario.Fn required, ProjectFunction current) {
        List<ProjectFunction> functions = project.functions();
        List<String> labels = UniqueLabels.of(functions.stream().map(ProjectFunction::name).toList());
        List<ChooserPopup.Option> options = new ArrayList<>();
        for (int i = 0; i < functions.size(); i++) {
            ProjectFunction candidate = functions.get(i);
            String label = labels.get(i);
            options.add(new ChooserPopup.Option(label, signature(candidate), candidate == current, false,
                    () -> pick(required, candidate)).inGroup("Project functions"));
        }
        options.add(new ChooserPopup.Option("New function from a flow…", "Connect a Flowise flow", false, true,
                () -> FunctionDialog.show(this, null, required, safeFlows()).ifPresent(function -> {
                    project.saveFunction(function);
                    bind(required, function);
                })).inGroup("Actions"));
        if (current != null) options.add(new ChooserPopup.Option("Edit…", current.name(), false, true,
                () -> FunctionDialog.show(this, current, required, safeFlows()).ifPresent(function -> {
                    project.saveFunction(function);
                    bind(required, function);
                })).inGroup("Actions"));
        if (current != null) options.add(new ChooserPopup.Option("Clear", "Remove this binding", false, true,
                () -> clearBinding(required.name())).inGroup("Actions"));
        ChooserPopup.show(setupStrip, "Choose " + required.name(), required.signature(), options);
    }

    private List<FlowDefinition> safeFlows() {
        try { return List.copyOf(flows.get()); } catch (RuntimeException failure) { return List.of(); }
    }

    private static String signature(ProjectFunction function) {
        return function.name() + "(" + String.join(", ", function.params().keySet()) + ")"
                + (function.returns().isEmpty() ? "" : " → " + String.join(", ", function.returns().keySet()));
    }

    /** A function with too few parameters or results is completed first; what it already has stays for the other scenarios. */
    private void pick(Scenario.Fn required, ProjectFunction function) {
        if (function.params().size() >= required.params().size() && function.returns().size() >= required.returns().size()) bind(required, function);
        else FunctionDialog.show(this, function, required, safeFlows()).ifPresent(completed -> {
            project.saveFunction(completed);
            bind(required, completed);
        });
    }

    private void bind(Scenario.Fn required, ProjectFunction function) {
        Map<String, String> names = mapping(required, function);
        if (names == null) return;
        Map<String, ScenarioSetup.Passed> bindings = new LinkedHashMap<>(setup.functions());
        bindings.put(required.name(), new ScenarioSetup.Passed(function.id(), names));
        changeSetup(setup.withFunctions(bindings), true);
        rebuildSetupStrip();
        scheduleEstimate(); // the function itself may have changed while the binding stayed the same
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
        Map<String, ScenarioSetup.Passed> bindings = new LinkedHashMap<>(setup.functions());
        bindings.remove(name);
        changeSetup(setup.withFunctions(bindings), true);
        rebuildSetupStrip();
    }

    private void refreshPeople() {
        List<Person> values;
        try { values = List.copyOf(people.get()); } catch (RuntimeException failure) { values = List.of(); }
        List<String> labels = UniqueLabels.of(values.stream().map(Person::name).toList());
        fillingPeople = true;
        me.removeAllItems();
        other.removeAllItems();
        me.addItem(new PersonItem("", "As captured"));
        other.addItem(new PersonItem("", "Not chosen"));
        for (int i = 0; i < values.size(); i++) {
            Person person = values.get(i);
            PersonItem item = new PersonItem(person.id(), labels.get(i));
            me.addItem(item);
            other.addItem(item);
        }
        selectPerson(me, setup.me());
        selectPerson(other, setup.other());
        fillingPeople = false;
    }

    private static void selectPerson(JComboBox<PersonItem> combo, String id) {
        for (int i = 0; i < combo.getItemCount(); i++) if (combo.getItemAt(i).id.equals(id)) {
            combo.setSelectedIndex(i);
            return;
        }
        combo.setSelectedIndex(0);
    }

    private void peopleChanged() {
        if (fillingPeople || running) return;
        PersonItem mine = (PersonItem) me.getSelectedItem();
        PersonItem theirs = (PersonItem) other.getSelectedItem();
        changeSetup(setup.withPeople(mine == null ? "" : mine.id, theirs == null ? "" : theirs.id), true);
    }

    private void select(ScenarioCanvas.Selection selected) {
        inspector.commitPending();
        selection = selected;
        canvas.setSelection(selected);
        inspector.rebuild(selected);
    }

    private void edit(Scenario next, String field, boolean typing, boolean rebuildInspector) {
        if (running || bundled() || next.equals(scenario)) return;
        history().record(scenario, field, typing);
        scenario = next;
        dirty = true;
        saveFailed = false;
        autosave.restart();
        canvas.rebuild(selection);
        wireCanvasActions();
        if (rebuildInspector && !typing) inspector.rebuild(selection);
        rebuildSetupStrip();
        scheduleEstimate();
        updateActions();
    }

    private void wireCanvasActions() {
        JButton addFunction = canvas.addFunctionButton();
        if (addFunction != null && addFunction.getActionListeners().length == 0) addFunction.addActionListener(event -> addDeclaredFunction());
    }

    private void changeSetup(ScenarioSetup next, boolean refreshInspector) {
        if (running || next.equals(setup)) return;
        setup = next;
        setupDirty = true;
        setupSave.restart();
        scheduleEstimate();
        if (refreshInspector) inspector.rebuild(selection);
        updateStatus();
    }

    void addBlock(Scenario.Block block, List<Integer> path) {
        if (running || bundled()) return;
        inspector.commitPending();
        edit(scenario.withRun(BlockTree.insert(scenario.run(), path, block)), "blocks", false, false);
        selection = new ScenarioCanvas.Selection(false, path);
        canvas.rebuild(selection);
        wireCanvasActions();
        inspector.rebuild(selection);
    }

    void moveBlock(List<Integer> from, List<Integer> to) {
        if (running || bundled()) return;
        inspector.commitPending();
        BlockTree.Moved moved = BlockTree.move(scenario.run(), from, to);
        if (moved == null || moved.blocks().equals(scenario.run())) return;
        edit(scenario.withRun(moved.blocks()), "blocks", false, false);
        selection = new ScenarioCanvas.Selection(false, moved.path());
        canvas.rebuild(selection);
        wireCanvasActions();
        inspector.rebuild(selection);
    }

    void deleteBlock(List<Integer> path) {
        if (running || bundled() || BlockTree.get(scenario.run(), path) == null) return;
        inspector.commitPending();
        edit(scenario.withRun(BlockTree.remove(scenario.run(), path)), "blocks", false, false);
        select(null);
    }

    private void addRule(Scenario.Rule rule, int before) {
        if (running || bundled()) return;
        inspector.commitPending();
        List<Scenario.Rule> rules = new ArrayList<>(scenario.rules());
        int at = Math.clamp(before, 0, rules.size());
        rules.add(at, rule);
        edit(scenario.withRules(rules), "rules", false, false);
        select(new ScenarioCanvas.Selection(true, List.of(at)));
    }

    private void moveRule(int from, int before) {
        if (running || bundled() || from < 0 || from >= scenario.rules().size()) return;
        inspector.commitPending();
        List<Scenario.Rule> rules = new ArrayList<>(scenario.rules());
        Scenario.Rule rule = rules.remove(from);
        int at = Math.clamp(before - (before > from ? 1 : 0), 0, rules.size());
        rules.add(at, rule);
        edit(scenario.withRules(rules), "rules", false, false);
        select(new ScenarioCanvas.Selection(true, List.of(at)));
    }

    private void deleteRule(int index) {
        if (running || bundled() || index < 0 || index >= scenario.rules().size()) return;
        inspector.commitPending();
        List<Scenario.Rule> rules = new ArrayList<>(scenario.rules());
        rules.remove(index);
        edit(scenario.withRules(rules), "rules", false, false);
        select(null);
    }

    private void addDeclaredFunction() {
        select(null);
        inspector.addFunction();
    }

    private void renameDeclaredFunction(String oldName, String newName, Scenario.Fn replacement) {
        if (running || bundled()) return;
        ScenarioRefactor.Renamed renamed = ScenarioRefactor.function(scenario, setup, oldName, newName);
        List<Scenario.Fn> functions = new ArrayList<>(renamed.scenario().functions());
        for (int i = 0; i < functions.size(); i++) if (functions.get(i).name().equals(newName)) functions.set(i, replacement);
        setup = renamed.setup();
        setupDirty = true;
        setupSave.restart();
        edit(renamed.scenario().withFunctions(functions), "functions", false, true);
    }

    private void removeDeclaredFunction(String name) {
        boolean used = usesFunction(scenario.run(), name) || scenario.rules().stream().flatMap(rule -> rule.value().stream())
                .anyMatch(term -> term.call().equals(name)) || setup.functions().containsKey(name);
        if (used && MessageDialogs.showConfirmDialog(this, "“" + name + "” is used by this scenario. Remove its declaration?",
                "Remove function", javax.swing.JOptionPane.OK_CANCEL_OPTION) != javax.swing.JOptionPane.OK_OPTION) return;
        List<Scenario.Fn> functions = scenario.functions().stream().filter(function -> !function.name().equals(name)).toList();
        edit(scenario.withFunctions(functions), "functions", false, true);
    }

    private static boolean usesFunction(List<Scenario.Block> blocks, String name) {
        for (Scenario.Block block : blocks) if (name.equals(block.function()) || usesFunction(block.blocks(), name)) return true;
        return false;
    }

    private void scheduleEstimate() {
        long generation = estimateGeneration.incrementAndGet();
        Scenario snapshot = scenario;
        ScenarioSetup setupSnapshot = setup;
        background.execute(() -> {
            ScenarioPlanner.Estimate next;
            try { next = planner.estimate(snapshot, setupSnapshot); }
            catch (RuntimeException failure) { next = new ScenarioPlanner.Estimate(List.of(message(failure)), 0, 0); }
            ScenarioPlanner.Estimate value = next;
            SwingUtilities.invokeLater(() -> {
                if (closed || generation != estimateGeneration.get() || scenario != snapshot || setup != setupSnapshot) return;
                estimate = value;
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
        chooser.setEnabled(!running);
        create.setEnabled(!running);
        more.setEnabled(!running);
        me.setEnabled(!running);
        other.setEnabled(!running);
        canvas.setEditing(!running);
        inspector.setEditing(!running);
        setupControls.forEach(component -> component.setEnabled(!running));
        updateStatus();
    }

    private void updateStatus() {
        String text;
        if (saveFailed) text = "Not saved";
        else if (running) text = progress == null ? "Running…" : "Running · " + progress.cases() + " cases · "
                + progress.requests() + " requests · " + progress.running();
        else if (!estimate.problems().isEmpty()) text = "Not ready: " + estimate.problems().getFirst();
        else text = "Ready · " + estimate.cases() + " cases, about " + estimate.requests() + " requests";
        status.setText(text);
        status.setToolTipText(Tooltips.text(!estimate.problems().isEmpty() ? String.join("\n", estimate.problems()) : text));
    }

    private void toggleRun() {
        long now = System.currentTimeMillis();
        if (now - runButtonChangedAt < 400) return;
        if (running) stopRun(); else flushThen(this::startRun);
    }

    private void startRun() {
        if (running || !estimate.problems().isEmpty()) return;
        long id = runGeneration.incrementAndGet();
        Scenario snapshot = scenario;
        ScenarioSetup setupSnapshot = setup;
        running = true;
        progress = null;
        runButtonChangedAt = System.currentTimeMillis();
        run.setText("■ Stop");
        run.setDanger(true);
        results.begin(snapshot.name());
        openResults();
        updateActions();
        runThread = new Thread(() -> {
            ScenarioRunner.Summary summary;
            try {
                summary = runner.run(snapshot, setupSnapshot,
                        result -> runEvents.add(new RunEvent.Result(id, result)),
                        value -> runEvents.add(new RunEvent.Progress(id, value)));
            } catch (RuntimeException failure) {
                summary = new ScenarioRunner.Summary(Thread.currentThread().isInterrupted() ? ScenarioRunner.End.STOPPED
                        : ScenarioRunner.End.FAILED, 0, 0, message(failure));
            }
            runEvents.add(new RunEvent.End(id, summary));
        }, "corestra-scenario-run");
        runThread.setDaemon(true);
        runThread.start();
        CorestraLog.info(CorestraLog.Area.SCENARIOS, scenario.name(), "Scenario run started", "");
    }

    private void stopRun() {
        Thread thread = runThread;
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
            inspector.repaint();
        }
        if (ended != null) endRun(ended);
        else if (running) updateStatus();
    }

    private void endRun(ScenarioRunner.Summary summary) {
        running = false;
        runThread = null;
        runButtonChangedAt = System.currentTimeMillis();
        run.setText("▶ Test");
        run.setDanger(false);
        results.finish(summary);
        long proven = results.rows().stream().filter(row -> row.verdict() == ScenarioResult.Verdict.PROVEN).count();
        long check = results.rows().stream().filter(row -> row.verdict() == ScenarioResult.Verdict.CHECK).count();
        String prefix = switch (summary.end()) {
            case DONE -> "Done";
            case STOPPED -> "Stopped";
            case REQUEST_LIMIT -> "Request limit";
            case FAILED -> "Failed";
        };
        String done = prefix + " · " + summary.cases() + " cases · " + summary.requests() + " requests · "
                + proven + " proven, " + check + " to check" + (summary.note().isBlank() || summary.note().equals(prefix) ? "" : " · " + summary.note());
        updateActions();
        status.setText(done);
        status.setToolTipText(Tooltips.text(done));
        CorestraLog.info(CorestraLog.Area.SCENARIOS, scenario.name(), "Scenario run " + prefix.toLowerCase(), summary.note());
    }

    private void openResults() {
        if (resultsOpened) return;
        resultsOpened = true;
        SwingUtilities.invokeLater(() -> resultsSplit.setDividerLocation(0.55));
    }

    private void undo() {
        inspector.commitPending();
        if (running || bundled() || !history().canUndo()) return;
        scenario = history().undo(scenario);
        changedByHistory();
    }

    private void redo() {
        inspector.commitPending();
        if (running || bundled() || !history().canRedo()) return;
        scenario = history().redo(scenario);
        changedByHistory();
    }

    private void changedByHistory() {
        dirty = true;
        autosave.restart();
        selection = null;
        canvas.rebuild(null);
        wireCanvasActions();
        inspector.rebuild(null);
        rebuildSetupStrip();
        scheduleEstimate();
        updateActions();
    }

    private ScenarioHistory<Scenario> history() {
        return histories.computeIfAbsent(scenario.id(), ignored -> new ScenarioHistory<>(100));
    }

    private void newScenario() {
        Scenario fresh = Scenario.create(UUID.randomUUID().toString(), "New scenario");
        flushThen(() -> {
            open(null, fresh);
            autosave.restart();
        });
    }

    private void duplicate() {
        Scenario copy = scenario.withIdentity(UUID.randomUUID().toString(), scenario.name() + " (copy)");
        flushThen(() -> {
            ScenarioSetup same = setup; // the copy keeps its functions, people and inputs
            open(null, copy);
            changeSetup(same, true);
            rebuildSetupStrip();
            refreshPeople();
            dirty = true;
            autosave.restart();
            updateActions();
        });
    }

    private void rename() {
        String name = MessageDialogs.showInputDialog(this, "Scenario name", scenario.name());
        if (name == null || name.isBlank()) return;
        edit(scenario.withIdentity(scenario.id(), name.strip()), "name", false, true);
    }

    private void deleteScenario() {
        if (entry == null || entry.bundled()) return;
        if (MessageDialogs.showConfirmDialog(this, "Delete “" + scenario.name() + "” from the scenario folder?",
                "Delete scenario", javax.swing.JOptionPane.OK_CANCEL_OPTION) != javax.swing.JOptionPane.OK_OPTION) return;
        ScenarioFolder.Entry target = entry;
        background.execute(() -> {
            try {
                folder.delete(target);
                SwingUtilities.invokeLater(() -> reloadFromDisk(null));
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> ioError("Could not delete scenario", failure));
            }
        });
    }

    private void importFile() {
        JFileChooser chooser = new JFileChooser();
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path path = chooser.getSelectedFile().toPath();
        background.execute(() -> {
            try {
                Scenario imported = ScenarioFolder.read(Files.readString(path));
                Scenario copy = imported.withIdentity(UUID.randomUUID().toString(), imported.name());
                folder.save(null, copy, false);
                SwingUtilities.invokeLater(() -> reloadFromDisk(copy.id()));
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> ioError("Could not import scenario", failure));
            }
        });
    }

    private void exportFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new java.io.File(fileName(scenario.name()) + ".yaml"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path path = chooser.getSelectedFile().toPath();
        Scenario snapshot = scenario;
        background.execute(() -> {
            try {
                Files.writeString(path, ScenarioFolder.write(snapshot));
                SwingUtilities.invokeLater(() -> Toast.success(this, "Scenario exported"));
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> ioError("Could not export scenario", failure));
            }
        });
    }

    private void chooseFolder() {
        JFileChooser chooser = new JFileChooser(folderPath.get().toFile());
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path next = chooser.getSelectedFile().toPath();
        flushThen(() -> {
            setFolder.accept(next);
            folder = new ScenarioFolder(next);
            reloadFromDisk(null);
        });
    }

    private static String fileName(String name) {
        String clean = name.strip().replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
        return clean.isBlank() ? "scenario" : clean;
    }

    private void switchTo(ScenarioFolder.Entry next) {
        if (next == entry || next.scenario() == null) return;
        flushThen(() -> open(next, next.scenario()));
    }

    private void open(ScenarioFolder.Entry nextEntry, Scenario next) {
        if (!next.id().equals(scenario.id())) results.clear(); // rows of another scenario would read as this one's
        entry = nextEntry;
        scenario = next;
        setup = project.setup(next.id());
        setupDirty = false;
        dirty = nextEntry == null;
        saveFailed = false;
        selection = null;
        estimate = new ScenarioPlanner.Estimate(List.of("Checking scenario"), 0, 0);
        chooser.setText(next.name() + " ▾");
        refreshPeople();
        canvas.rebuild(null);
        wireCanvasActions();
        inspector.rebuild(null);
        inspector.setReadOnly(bundled());
        rebuildSetupStrip();
        scheduleEstimate();
        updateActions();
    }

    private boolean bundled() { return entry != null && entry.bundled(); }

    private void reloadFromDisk(String preferId) {
        long generation = loadGeneration.incrementAndGet();
        status.setText("Loading scenarios…");
        ScenarioFolder source = folder;
        background.execute(() -> {
            try {
                List<ScenarioFolder.Entry> loaded = source.list();
                SwingUtilities.invokeLater(() -> {
                    if (closed || source != folder || generation != loadGeneration.get()) return;
                    entries = List.copyOf(loaded);
                    ScenarioFolder.Entry chosen = entries.stream().filter(candidate -> candidate.scenario() != null
                            && Objects.equals(candidate.scenario().id(), preferId)).findFirst()
                            .orElseGet(() -> entries.stream().filter(candidate -> candidate.scenario() != null).findFirst().orElse(null));
                    if (chosen != null) open(chosen, chosen.scenario());
                    else open(null, Scenario.create(UUID.randomUUID().toString(), "New scenario"));
                });
            } catch (RuntimeException failure) {
                SwingUtilities.invokeLater(() -> {
                    if (closed || generation != loadGeneration.get()) return;
                    ioError("Could not load the scenario folder", failure);
                    open(null, Scenario.create(UUID.randomUUID().toString(), "New scenario"));
                });
            }
        });
    }

    private void saveAsync(boolean overwrite, Runnable after) {
        autosave.stop();
        if (!dirty || bundled()) {
            if (after != null) after.run();
            return;
        }
        Scenario snapshot = scenario;
        ScenarioFolder.Entry previous = entry;
        ScenarioFolder source = folder;
        background.execute(() -> {
            try {
                ScenarioFolder.Entry saved = source.save(previous, snapshot, overwrite);
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    if (scenario == snapshot && source == folder) {
                        entry = saved;
                        dirty = false;
                        saveFailed = false;
                        replaceEntry(saved);
                        updateStatus();
                    }
                    if (after != null) {
                        if (scenario == snapshot) after.run();
                        else saveAsync(false, after);
                    }
                });
            } catch (ScenarioFolder.Changed changed) {
                handleChanged(snapshot, previous, source, after);
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> {
                    if (closed) return;
                    saveFailed = true;
                    ioError("Could not save scenario", failure);
                    updateStatus();
                    if (after != null && MessageDialogs.showConfirmDialog(this, "“" + snapshot.name()
                            + "” could not be saved: " + message(failure) + "\nContinue without saving?", "Not saved",
                            javax.swing.JOptionPane.OK_CANCEL_OPTION) == javax.swing.JOptionPane.OK_OPTION) after.run();
                });
            }
        });
    }

    private void handleChanged(Scenario snapshot, ScenarioFolder.Entry previous, ScenarioFolder source, Runnable after) {
        AtomicInteger choice = new AtomicInteger(1);
        try {
            SwingUtilities.invokeAndWait(() -> choice.set(MessageDialogs.showOptionDialog(this,
                    "This scenario changed on disk.", "Scenario changed", javax.swing.JOptionPane.DEFAULT_OPTION,
                    javax.swing.JOptionPane.WARNING_MESSAGE, null, new Object[]{"Keep my version", "Load the file"}, "Keep my version")));
        } catch (Exception failure) {
            Thread.currentThread().interrupt();
        }
        if (choice.get() == 0) {
            try {
                ScenarioFolder.Entry saved = source.save(previous, snapshot, true);
                SwingUtilities.invokeLater(() -> {
                    if (scenario == snapshot && source == folder) { entry = saved; dirty = false; saveFailed = false; replaceEntry(saved); }
                    if (after != null) after.run();
                });
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> {
                    saveFailed = true;
                    ioError("Could not save scenario", failure);
                    updateStatus();
                });
            }
        } else {
            try {
                List<ScenarioFolder.Entry> loaded = source.list();
                SwingUtilities.invokeLater(() -> {
                    if (source != folder) return;
                    entries = List.copyOf(loaded);
                    entries.stream().filter(candidate -> candidate.scenario() != null
                                    && candidate.scenario().id().equals(snapshot.id())).findFirst()
                            .ifPresent(candidate -> open(candidate, candidate.scenario()));
                    if (after != null) after.run();
                });
            } catch (RuntimeException failure) {
                SwingUtilities.invokeLater(() -> ioError("Could not reload scenario", failure));
            }
        }
    }

    private void replaceEntry(ScenarioFolder.Entry saved) {
        List<ScenarioFolder.Entry> next = new ArrayList<>(entries);
        int at = -1;
        for (int i = 0; i < next.size(); i++) if (next.get(i).scenario() != null
                && next.get(i).scenario().id().equals(saved.scenario().id())) { at = i; break; }
        if (at < 0) next.add(saved); else next.set(at, saved);
        entries = List.copyOf(next);
    }

    private void saveSetupAsync() {
        setupSave.stop();
        String id = scenario.id();
        ScenarioSetup snapshot = setup;
        background.execute(() -> {
            try {
                project.saveSetup(id, snapshot);
                SwingUtilities.invokeLater(() -> {
                    if (scenario.id().equals(id) && setup == snapshot) {
                        setupDirty = false;
                        if (!dirty) saveFailed = false;
                        updateStatus();
                    }
                });
            }
            catch (RuntimeException failure) { SwingUtilities.invokeLater(() -> {
                saveFailed = true;
                ioError("Could not save scenario setup", failure);
                updateStatus();
            }); }
        });
    }

    private void flushThen(Runnable after) {
        inspector.commitPending();
        setupSave.stop();
        saveSetupAsync();
        saveAsync(false, after);
    }

    private void ioError(String title, Throwable failure) {
        String problem = title + ": " + message(failure);
        Toast.error(this, problem);
        CorestraLog.report(CorestraLog.Area.SCENARIOS, "Scenarios", problem);
    }

    private static String message(Throwable failure) {
        return failure.getMessage() == null || failure.getMessage().isBlank() ? failure.getClass().getSimpleName() : failure.getMessage();
    }

    /** Test seam: opens an in-memory editable scenario without touching disk. */
    void openForTest(Scenario value) { loadGeneration.incrementAndGet(); open(null, value); dirty = false; }
    /** Test seam: current immutable snapshot. */
    Scenario scenarioForTest() { return scenario; }

    /** Stops the run, timers, pending drag, autosave and background work. */
    @Override public void close() {
        if (closed) return;
        closed = true;
        stopRun();
        autosave.stop();
        setupSave.stop();
        drain.stop();
        canvas.close();
        inspector.commitPending();
        autosave.stop();
        setupSave.stop();
        Future<?> setupFlush = background.submit(() -> {
            try { if (setupDirty) project.saveSetup(scenario.id(), setup); }
            catch (RuntimeException failure) { CorestraLog.report(CorestraLog.Area.SCENARIOS, "Scenarios", "Could not save setup: " + message(failure)); }
        });
        Future<?> scenarioFlush = background.submit(() -> {
            if (!dirty || bundled()) return;
            try { folder.save(entry, scenario, false); }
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

    private record PersonItem(String id, String label) { @Override public String toString() { return label; } }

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
