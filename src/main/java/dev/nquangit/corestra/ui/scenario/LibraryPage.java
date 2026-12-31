package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.scenario.BlockTree;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFolder;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioSetup;
import dev.nquangit.corestra.ui.component.ChooserPopup;
import dev.nquangit.corestra.ui.component.Drawer;
import dev.nquangit.corestra.ui.component.InlineMessage;
import dev.nquangit.corestra.ui.component.MenuGroup;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.RowActions;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.ThemeBorder;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import burp.api.montoya.MontoyaApi;

/**
 * The Library page: the scenarios all projects share, as files. Here they are read, edited, grouped and shared; nothing of this
 * project is in them, and tests ({@link TestsPage}) only read them. Editing happens in a drawer.
 */
final class LibraryPage extends JPanel {
    static final String UNTITLED = "Untitled scenario";
    private static final String FOLDED_PREF = "corestra.scenarios.collapsed";
    /** Tests named under "Used by"; the others are counted. */
    private static final int NAMED = 8;

    private final ScenariosPanel shell;
    private final Supplier<Path> folderPath;
    private final Consumer<Path> setFolder;
    private final ExecutorService background;
    private final AtomicLong loadGeneration = new AtomicLong();
    private final Map<String, ScenarioHistory<Scenario>> histories = new HashMap<>();
    private final Timer autosave = new Timer(600, event -> saveAsync(false, null));
    /** Tests hear of typing a moment later: each one checks again whether it can run. */
    private final Timer typed = new Timer(300, event -> changed());
    /** The list with its buttons, for the left of the tab. */
    final JPanel side = new JPanel(new BorderLayout());
    private final StyledButton edit = StyledButton.neutral("Edit");
    private final StyledButton use = StyledButton.primary("Use in a test…");
    private final JButton undo = StyledButton.ghost("Undo");
    private final JButton redo = StyledButton.ghost("Redo");
    private final JLabel saved = new JLabel();
    private final JLabel title = new JLabel(" ");
    private final JLabel about = new JLabel(" ");
    private final JLabel status = new JLabel("Loading scenarios…");
    /** What a test has to give, one line each. */
    private final JPanel asks = new JPanel();
    private final JPanel users = ScenariosPanel.wrap();
    private final ScenarioLibrary library = new ScenarioLibrary(this::switchTo);
    private final RowActions libraryActions;
    private final StyledButton create = StyledButton.neutral("+ New scenario");
    private final ScenarioCanvas plan;
    private final JPanel editor = new JPanel(new BorderLayout());
    private final ScenarioCanvas canvas;
    private final ScenarioForms forms;
    private Drawer.Handle drawer;
    private ScenarioFolder folder;
    private List<ScenarioFolder.Entry> entries = List.of();
    /** The folder {@link #entries} were read from. */
    private ScenarioFolder listed;
    private boolean loaded;
    /** The open scenario as it is listed. */
    private ScenarioFolder.Entry entry;
    private OpenFile file = new OpenFile(null, List.of());
    private Scenario scenario = Scenario.create(UUID.randomUUID().toString(), UNTITLED);
    private ScenarioCanvas.Selection selection;
    private boolean dirty;
    /** Why the scenario file is not saved; blank = it is, or a save is on its way. */
    private String fileProblem = "";
    /** On the page and in the editor drawer, which covers most of the page. */
    private final List<InlineMessage> notSaved = List.of(new InlineMessage(UiPalette.Tone.BAD, "", "Retry", this::saveAgain), new InlineMessage(UiPalette.Tone.BAD, "", "Retry", this::saveAgain));
    /** What could not be saved, and the reason the user was told: each autosave fails the same way. */
    private final Map<String, String> told = new HashMap<>();
    /** Counts clicks in the list: only the last one is opened once everything is saved. */
    private long switches;
    private boolean closed;

    LibraryPage(ScenariosPanel shell, Supplier<Path> folder, Consumer<Path> setFolder, ExecutorService background, MontoyaApi api) {
        super(new BorderLayout());
        this.shell = shell;
        this.folderPath = Objects.requireNonNull(folder);
        this.setFolder = Objects.requireNonNull(setFolder);
        this.background = background;
        this.folder = new ScenarioFolder(Objects.requireNonNull(folder.get()));
        autosave.setRepeats(false);
        typed.setRepeats(false);
        plan = new ScenarioCanvas(() -> scenario, selected -> { if (selected != null) openEditor(selected); }, null);
        forms = new ScenarioForms(editor, () -> scenario, formActions());
        canvas = new ScenarioCanvas(() -> scenario, this::select, canvasActions());
        editor.add(notSaved.get(1), BorderLayout.NORTH);
        editor.add(canvas, BorderLayout.CENTER);
        editor.setFocusable(true);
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
                .add("Use in a test…", () -> onSelected(this::useInTest)).group(MenuGroup.RUN).hiddenWhen(() -> brokenSelected() || library.selected() == null)
                .add("Reload from disk", () -> flushThen(() -> reloadFromDisk(scenario.id()))).group(MenuGroup.EDIT)
                .remove("Delete…", () -> { if (brokenSelected()) deleteFile(library.selected()); else if (!templateSelected()) onSelected(() -> deleteFile(entry)); }).hiddenWhen(this::templateSelected)
                .install();
        create.setHorizontalAlignment(javax.swing.SwingConstants.LEFT);
        create.addActionListener(event -> newScenario());
        JPanel sideTop = new JPanel(new BorderLayout());
        sideTop.setOpaque(false);
        sideTop.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 0));
        sideTop.add(new dev.nquangit.corestra.ui.component.TableHeaderBar("Scenarios", null, null, () -> libraryActions.menu()), BorderLayout.NORTH);
        JPanel createRow = new JPanel(new BorderLayout(0, 4));
        createRow.setOpaque(false);
        createRow.setBorder(BorderFactory.createEmptyBorder(2, 2, 4, 8));
        createRow.add(create, BorderLayout.NORTH);
        createRow.add(library.filter, BorderLayout.CENTER);
        sideTop.add(createRow, BorderLayout.CENTER); // above the list, so it is there however far the list is scrolled
        side.add(sideTop, BorderLayout.NORTH);
        if (api != null) library.rememberFolds(api.persistence().preferences().getString(FOLDED_PREF), value -> api.persistence().preferences().setString(FOLDED_PREF, value));
        side.add(library.view, BorderLayout.CENTER);
        JPanel top = new JPanel(new BorderLayout());
        top.add(head(), BorderLayout.NORTH);
        top.add(notSaved.get(0), BorderLayout.SOUTH);
        add(top, BorderLayout.NORTH);
        add(plan, BorderLayout.CENTER);
        bindKeys();
        refresh();
        reloadFromDisk(null);
    }

    /** What the scenario is, what a test of it has to give, and which tests of this project use it. */
    private JComponent head() {
        edit.addActionListener(event -> { if (bundled()) duplicate(true); else openEditor(null); });
        use.addActionListener(event -> useInTest());
        undo.addActionListener(event -> undo());
        redo.addActionListener(event -> redo());
        saved.setForeground(UiPalette.muted());
        status.setForeground(UiPalette.muted());
        asks.setLayout(new javax.swing.BoxLayout(asks, javax.swing.BoxLayout.Y_AXIS));
        JPanel rows = new JPanel();
        rows.setLayout(new javax.swing.BoxLayout(rows, javax.swing.BoxLayout.Y_AXIS));
        rows.add(ScenariosPanel.row("A test gives", asks));
        rows.add(ScenariosPanel.row("Used by", users));
        rows.setBorder(BorderFactory.createCompoundBorder(new ThemeBorder(1, 0, 1, 0, UiPalette::line), BorderFactory.createEmptyBorder(4, 6, 4, 6)));
        JPanel last = new JPanel(new BorderLayout());
        last.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        last.add(status, BorderLayout.CENTER);
        JPanel head = new JPanel(new BorderLayout());
        head.add(ScenariosPanel.titleRow(title, about, edit, use), BorderLayout.NORTH);
        head.add(rows, BorderLayout.CENTER);
        head.add(last, BorderLayout.SOUTH);
        return head;
    }

    private void useInTest() {
        String problem = unfinished();
        if (problem.isEmpty()) flushThen(() -> shell.newTest(null, scenario.id())); else Toast.warn(this, "Not finished yet: " + problem);
    }

    private String unfinished() {
        return ScenarioPlanner.problems(scenario).stream().findFirst().orElseGet(() -> ScenarioPlanner.people(scenario).stream().filter(who -> who.named() && scenario.people().stream().noneMatch(person -> person.name().equals(who.name())))
                .map(who -> "“" + who + "” is used, but the scenario has no such person").findFirst().orElse(""));
    }

    /** The scenario with this id as it is now, also while its last edits are being saved; null = not in the library. */
    Scenario scenario(String id) {
        if (scenario.id().equals(id)) return scenario;
        return entries.stream().map(ScenarioFolder.Entry::scenario).filter(each -> each != null && each.id().equals(id)).findFirst().orElse(null);
    }

    /** Every scenario that can be read, the user's own first. */
    List<Scenario> scenarios() {
        java.util.Set<String> seen = new java.util.HashSet<>();
        return java.util.stream.Stream.concat(entries.stream().filter(each -> !each.bundled()), entries.stream().filter(ScenarioFolder.Entry::bundled))
                .map(ScenarioFolder.Entry::scenario).filter(each -> each != null && seen.add(each.id())).map(each -> scenario(each.id())).toList();
    }

    /** False until the folder was read once: before that a missing scenario says nothing. */
    boolean loaded() { return loaded; }

    /** Opens the scenario with this id. */
    void show(String id) {
        entries.stream().filter(each -> each.scenario() != null && each.scenario().id().equals(id)).findFirst().ifPresent(this::switchTo);
    }

    /** Puts a scenario that only a test still has back into the folder. */
    void add(Scenario copy) {
        ScenarioFolder source = folder;
        background.execute(() -> {
            try {
                ScenarioFolder.Entry made = source.create(copy, "");
                SwingUtilities.invokeLater(() -> {
                    if (closed || source != folder) return;
                    replaceEntry(null, made);
                    changed();
                    Toast.success(this, "Added “" + copy.name() + "” to the library");
                });
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> ioError("Could not add “" + copy.name() + "” to the library", failure));
            }
        });
    }

    /** The tests of this project changed. */
    void testsChanged() {
        Map<String, Long> used = new HashMap<>();
        shell.tests().forEach(test -> used.merge(test.scenarioId(), 1L, Long::sum));
        library.used(used);
        fillUsers();
    }

    private void fillUsers() {
        users.removeAll();
        List<TestList.Row> tests = shell.testsOf(scenario.id());
        for (TestList.Row test : tests.subList(0, Math.min(NAMED, tests.size()))) {
            JButton open = StyledButton.neutral(ChooserPopup.clip(test.title(), 60));
            open.setToolTipText(Tooltips.text("Open this test" + (test.pill() == null ? "" : ": " + test.pill().text())));
            open.addActionListener(event -> shell.openTest(test.test().id()));
            users.add(open);
        }
        if (tests.size() > NAMED) users.add(new JLabel("and " + (tests.size() - NAMED) + " more, under Tests"));
        if (tests.isEmpty()) users.add(new JLabel("No test of this project yet"));
        users.revalidate();
        users.repaint();
    }

    /** The scenario in the library, or the list, is not what the tests last saw. */
    private void changed() {
        typed.stop();
        if (!closed) shell.libraryChanged();
    }

    /** Everything on the page about the open scenario, except the cards of the editor. */
    private void refresh() {
        title.setText(scenario.name().isBlank() ? UNTITLED : scenario.name());
        about.setText(scenario.about().isBlank() ? " " : scenario.about().replaceAll("\\s+", " "));
        about.setToolTipText(Tooltips.text(scenario.about()));
        asks.removeAll();
        for (Scenario.Fn fn : scenario.functions()) asks.add(line(fn.signature() + (fn.optional() ? ", optional" : ""), fn.about()));
        if (ScenarioPlanner.usesOther(scenario)) asks.add(line("Two people", "the one who starts, and the other person"));
        for (Scenario.Person person : scenario.people()) asks.add(line(person.name(), "a person the test chooses" + (person.about().isBlank() ? "" : " · " + person.about())));
        for (Scenario.Input input : scenario.inputs()) asks.add(line(input.name(), (input.value().isBlank() ? "no value yet" : input.value() + " unless the test says otherwise") + (input.about().isBlank() ? "" : " · " + input.about())));
        if (asks.getComponentCount() == 0) asks.add(new JLabel("Nothing yet. Edit the scenario to say which flows it needs."));
        asks.revalidate();
        asks.repaint();
        fillUsers();
        plan.rebuild(null);
        updateActions();
    }

    private static JComponent line(String name, String text) {
        JLabel label = new JLabel(name);
        JLabel more = new JLabel(text.replaceAll("\\s+", " "));
        more.setForeground(UiPalette.muted());
        more.setToolTipText(Tooltips.text(text));
        more.setMinimumSize(new Dimension(0, more.getPreferredSize().height));
        JPanel line = new JPanel(new BorderLayout(8, 0));
        line.setBorder(BorderFactory.createEmptyBorder(3, 5, 3, 0));
        line.add(label, BorderLayout.WEST);
        line.add(more, BorderLayout.CENTER);
        line.setAlignmentX(LEFT_ALIGNMENT);
        return line;
    }

    private boolean templateSelected() { return library.selected() == null || library.selected().bundled(); }

    /** A file that cannot be read: it can only be deleted here, or repaired outside and reloaded. */
    private boolean brokenSelected() { return library.selected() != null && library.selected().scenario() == null; }

    /** A right-click selects a row while the previous scenario is still being saved: wait for it, then act on the row. */
    private void onSelected(Runnable action) {
        ScenarioFolder.Entry target = library.selected();
        if (target == null || library.same(target, entry)) { action.run(); return; }
        if (target.scenario() != null) flushThen(() -> { if (openListed(target)) action.run(); });
    }

    private void openEditor(ScenarioCanvas.Selection selected) {
        if (closed) return;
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
            @Override public void nameCall(List<Integer> path, String name) {
                Scenario next = ScenarioRefactor.call(scenario, path, name);
                // Its own values change too when it reads what it gave in the round before: then the open form is old.
                edit(next, "block." + path + ".name", BlockTree.get(next.run(), path).with().equals(BlockTree.get(scenario.run(), path).with()));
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
            @Override public void renamePerson(String oldName, Scenario.Person person) {
                if (bundled()) return;
                if (!person.name().equals(oldName)) shell.personRenamed(scenario.id(), oldName, person.name());
                edit(ScenarioRefactor.person(scenario, oldName, person), "people", false);
            }
            @Override public void removePerson(String name) { removeDeclaredPerson(name); }
        };
    }

    ScenarioForms.Actions formsForTest() { return formActions(); }

    private ScenarioCanvas.Actions canvasActions() {
        return new ScenarioCanvas.Actions() {
            @Override public void removeBlock(List<Integer> path) { deleteBlock(path); }
            @Override public void moveBlock(List<Integer> from, List<Integer> to) { LibraryPage.this.moveBlock(from, to); }
            @Override public void removeRule(int index) { deleteRule(index); }
            @Override public void moveRule(int from, int before) { LibraryPage.this.moveRule(from, before); }
            @Override public void chooseStep(Component anchor, List<Integer> at) { LibraryPage.this.chooseStep(anchor, at); }
            @Override public void chooseCheck(Component anchor, int index) { LibraryPage.this.chooseCheck(anchor, index); }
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
        options.add(option("Different calls at the same time", "Release several calls together, such as two ways to spend one balance", () -> addBlock(Scenario.Block.repeat("1", List.of()).withTogether(true), at)).inGroup("Around other steps"));
        options.add(option("For each value", "One case per value: your own list, or a ready set of broken numbers, ids and texts", () -> addBlock(Scenario.Block.vary("value", "1, 2", List.of()), at)).inGroup("Around other steps"));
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
        for (Scenario.Person person : scenario.people())
            options.add(option(person.name() + " must be refused", "The last call made as " + person.name() + " in a case may not be accepted", () -> addRule(Scenario.Rule.refused(Scenario.Who.of(person.name())), index)).inGroup("Access"));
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
        if (bundled() || next.equals(scenario)) return;
        history().record(scenario, field, typing);
        scenario = next;
        dirty = true;
        autosave.restart();
        if (typing) canvas.refreshTitles();
        else rebuildEditor();
        refresh();
        if (typing) typed.start(); else changed();
    }

    /** An edit that moves cards; {@code then} is the card open afterwards. */
    private void restructure(Scenario next, ScenarioCanvas.Selection then) {
        if (bundled() || next.equals(scenario)) return;
        selection = then;
        edit(next, "blocks", false);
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

    /** Tests keep what they chose for the function, under its new name. */
    private void renameDeclaredFunction(String oldName, String newName, Scenario.Fn replacement) {
        if (bundled()) return;
        Scenario before = scenario;
        Scenario renamed = ScenarioRefactor.function(scenario, ScenarioSetup.empty(), oldName, newName).scenario();
        List<Scenario.Fn> functions = new ArrayList<>(renamed.functions());
        for (int i = 0; i < functions.size(); i++) if (functions.get(i).name().equals(newName)) functions.set(i, replacement);
        shell.functionRenamed(before, oldName, newName);
        edit(renamed.withFunctions(functions), "functions", false);
    }

    private void removeDeclaredFunction(String name) {
        boolean used = usesFunction(scenario.run(), name) || scenario.rules().stream().flatMap(rule -> rule.value().stream()).anyMatch(term -> term.call().equals(name));
        long tests = shell.tests().stream().filter(test -> test.scenarioId().equals(scenario.id()) && test.setup().functions().containsKey(name)).count();
        if ((used || tests > 0) && !MessageDialogs.confirm(editor, "“" + name + "” is used by " + (used ? "this scenario" : "") + (used && tests > 0 ? " and by " : "")
                + (tests == 0 ? "" : tests == 1 ? "1 test" : tests + " tests") + ". Remove its declaration?", "Remove function", "Remove function", "Keep")) return;
        List<Scenario.Fn> functions = scenario.functions().stream().filter(function -> !function.name().equals(name)).toList();
        edit(scenario.withFunctions(functions), "functions", false);
    }

    private void removeDeclaredPerson(String name) {
        Scenario.Who who = Scenario.Who.of(name);
        long steps = stepsAs(scenario.run(), who);
        long checks = scenario.rules().stream().filter(rule -> rule.refuse() == who || rule.value().stream().anyMatch(term -> rule.person(term) == who)).count();
        long tests = shell.tests().stream().filter(test -> test.scenarioId().equals(scenario.id()) && test.setup().people().containsKey(name)).count();
        List<String> uses = new ArrayList<>();
        if (steps > 0) uses.add(steps == 1 ? "1 step" : steps + " steps");
        if (checks > 0) uses.add(checks == 1 ? "1 check" : checks + " checks");
        if (tests > 0) uses.add(tests == 1 ? "1 test" : tests + " tests");
        if (!uses.isEmpty() && !MessageDialogs.confirm(editor, "“" + name + "” is used by " + (uses.size() == 1 ? "" : String.join(", ", uses.subList(0, uses.size() - 1)) + " and ") + uses.getLast()
                + ". Remove this person? Steps and checks keep the name until you choose somebody else.", "Remove person", "Remove person", "Keep")) return;
        edit(scenario.withPeople(scenario.people().stream().filter(person -> !person.name().equals(name)).toList()), "people", false);
    }

    private static long stepsAs(List<Scenario.Block> blocks, Scenario.Who who) { return blocks.stream().mapToLong(block -> (block.as() == who ? 1 : 0) + stepsAs(block.blocks(), who)).sum(); }

    private static boolean usesFunction(List<Scenario.Block> blocks, String name) {
        for (Scenario.Block block : blocks) if (name.equals(block.function()) || usesFunction(block.blocks(), name)) return true;
        return false;
    }

    private void updateActions() {
        undo.setEnabled(!bundled() && history().canUndo());
        redo.setEnabled(!bundled() && history().canRedo());
        edit.setText(bundled() ? "Duplicate to edit" : "Edit");
        String problem = unfinished();
        use.setEnabled(problem.isEmpty());
        use.setToolTipText(problem.isEmpty() ? null : Tooltips.text("Not finished yet: " + problem));
        updateStatus();
    }

    private void updateStatus() {
        boolean failed = !fileProblem.isBlank();
        for (InlineMessage message : notSaved) { message.setMessage("Not saved: " + fileProblem); message.setVisible(failed); }
        saved.setText(failed ? "Not saved" : dirty ? "Saving…" : "Saved");
        saved.setForeground(failed ? UiPalette.Tone.BAD.foreground() : UiPalette.muted());
        String problem = unfinished(), where = bundled() ? "Comes with Corestra" : entry == null || entry.path() == null ? "Not saved to a file yet" : entry.path().toString();
        status.setText(problem.isEmpty() ? "Shared by all projects · holds no host, account or token · " + where : "Not finished yet: " + problem);
        status.setForeground(problem.isEmpty() ? UiPalette.muted() : UiPalette.Tone.WARN.foreground());
        status.setToolTipText(Tooltips.text(where));
    }

    private void undo() {
        forms.commitPending();
        if (canvas.dragging() || bundled() || !history().canUndo()) return;
        scenario = history().undo(scenario);
        changedByHistory();
    }

    private void redo() {
        forms.commitPending();
        if (canvas.dragging() || bundled() || !history().canRedo()) return;
        scenario = history().redo(scenario);
        changedByHistory();
    }

    private void changedByHistory() {
        dirty = true;
        autosave.restart();
        selection = null;
        forms.reset();
        canvas.rebuild(null);
        refresh();
        changed();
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
            SwingUtilities.invokeLater(forms::startWithName); // after the editor's own focus request
        });
    }

    private void duplicate(boolean thenEdit) {
        Scenario copy = scenario.withIdentity(UUID.randomUUID().toString(), scenario.name() + " (copy)");
        flushThen(() -> {
            String group = bundled() || entry == null ? "" : entry.group();
            ScenarioFolder source = folder;
            background.execute(() -> {
                try {
                    ScenarioFolder.Entry made = source.create(copy, group);
                    SwingUtilities.invokeLater(() -> {
                        if (closed || source != folder) return;
                        replaceEntry(null, made);
                        flushThen(() -> { // something may have been typed meanwhile
                            open(made, copy);
                            replaceEntry(null, made);
                            changed();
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
        if (bundled()) return;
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
                        if (!library.same(from, target)) replaceEntry(target, moved); // renamed outside since that row was shown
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
        if (chosen == null || chosen.bundled()) return;
        boolean open = library.same(chosen, entry);
        String name = open ? scenario.name() : String.valueOf(chosen.path().getFileName());
        if (chosen.scenario() != null && shell.testing(chosen.scenario().id())) { Toast.warn(this, "A test of “" + name + "” is running. Stop it or wait, then delete the scenario"); return; }
        List<TestList.Row> tests = chosen.scenario() == null ? List.of() : shell.testsOf(chosen.scenario().id());
        String consequence = tests.isEmpty() ? "" : " " + (tests.size() == 1 ? "A test of this project uses it: " : tests.size() + " tests of this project use it: ")
                + String.join(", ", tests.stream().limit(5).map(test -> test.title()).toList()) + (tests.size() > 5 ? "…" : "")
                + (stays(chosen, chosen.scenario()) ? ". Another file has the same id, so they use that one from now on." : ". Tests keep a copy, so they still run.");
        if (!MessageDialogs.confirm(this, "Delete “" + name + "” from the scenario folder?" + consequence,
                "Delete scenario", "Delete scenario", "Keep")) return;
        ScenarioFolder.Entry target = open ? entry : chosen; // the open one may have been saved while the question was shown
        ScenarioFolder source = folder;
        Scenario now = open ? scenario : chosen.scenario();
        Runnable delete = () -> background.execute(() -> {
            try {
                source.delete(target);
                SwingUtilities.invokeLater(() -> {
                    if (closed || source != folder) return;
                    if (target.scenario() != null) histories.remove(target.scenario().id());
                    if (!open) { flushThen(() -> reloadFromDisk(scenario.id())); return; }
                    openNone();
                    reloadFromDisk(null);
                });
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> ioError("Could not delete scenario", failure));
            }
        });
        if (now != null && shell.testing(now.id())) Toast.warn(this, "A test of “" + name + "” has started meanwhile, so it was not deleted"); // the next one of several
        else if (now == null || stays(chosen, now)) delete.run(); else shell.keepCopy(now, delete); // another file with this id goes on being the scenario of its tests
    }

    /** Whether another file has the id of this one. */
    private boolean stays(ScenarioFolder.Entry gone, Scenario its) { return entries.stream().anyMatch(each -> !library.same(each, gone) && each.scenario() != null && each.scenario().id().equals(its.id())); }

    private void importFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setMultiSelectionEnabled(true);
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        importFiles(java.util.Arrays.stream(chooser.getSelectedFiles()).map(java.io.File::toPath).toList());
    }

    /** Copies the files into the scenario folder. An id not used here yet stays, so the tests of an imported project still find it. */
    void importFiles(List<Path> paths) {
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
                } catch (IOException | RuntimeException failure) { failed.add(path.getFileName() + ": " + ScenariosPanel.message(failure)); }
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
        Path path = ScenariosPanel.askFile(this, ScenariosPanel.fileName(scenario.name()) + ".yaml", "Export scenario");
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

    void switchTo(ScenarioFolder.Entry next) {
        long mine = ++switches;
        if (library.same(next, entry)) return;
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
            if (!library.same(now, entry)) open(now, now.scenario());
            return true;
        }
        selectOpenAgain();
        return false;
    }

    /** The same file as it is listed now: a save may have replaced {@code known} since it was clicked. */
    private ScenarioFolder.Entry newest(ScenarioFolder.Entry known) {
        return entries.stream().filter(each -> each.scenario() != null && library.same(known, each)).findFirst().orElse(known);
    }

    /** Marks the open scenario in the list again, but not while a menu is open: its items are about the row it was opened on. */
    private void selectOpenAgain() {
        javax.swing.MenuSelectionManager menus = javax.swing.MenuSelectionManager.defaultManager();
        if (menus.getSelectedPath().length == 0) { library.show(entries, entry); return; }
        menus.addChangeListener(new javax.swing.event.ChangeListener() {
            @Override public void stateChanged(javax.swing.event.ChangeEvent event) {
                if (menus.getSelectedPath().length > 0) return;
                menus.removeChangeListener(this);
                SwingUtilities.invokeLater(LibraryPage.this::selectOpenAgain); // after the chosen item has run
            }
        });
    }

    private void open(ScenarioFolder.Entry nextEntry, Scenario next) {
        canvas.cancelDrag();
        boolean another = !next.id().equals(scenario.id());
        ScenarioFolder.Entry left = entry;
        if (!another && !library.same(left, nextEntry) && entries.stream().anyMatch(each -> library.same(each, left)))
            histories.remove(next.id()); // two files with one id: Undo must not bring the text of the other one
        entry = nextEntry;
        file = new OpenFile(nextEntry, entries);
        scenario = next;
        dirty = nextEntry == null;
        fileProblem = "";
        told.clear();
        selection = null;
        if (bundled() && drawer != null) drawer.dispose();
        library.show(entries, entry);
        forms.reset();
        canvas.rebuild(null);
        refresh();
        changed();
    }

    private boolean bundled() { return entry != null && entry.bundled(); }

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
                    && each.scenario().id().equals(known.scenario().id()) && listed.stream().noneMatch(row -> ScenarioLibrary.sameFile(row, each))).toList();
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
        // Opened, begun or changed while the folder was read: the user goes on with it.
        java.util.function.BooleanSupplier movedOn = () -> keepOpen || scenario != before;
        background.execute(() -> {
            try {
                ScenarioFolder.Entry known = fileBefore.now(source);
                List<ScenarioFolder.Entry> read = source.list();
                SwingUtilities.invokeLater(() -> {
                    if (closed || source != folder || generation != loadGeneration.get()) return;
                    entries = List.copyOf(read);
                    loaded = true;
                    if (file == fileBefore) { entry = known; file.listed = entries; }
                    else if (entry != null && entries.contains(newest(entry))) file.listed = entries;
                    else if (entry != null) reloadFromDisk(scenario.id(), true); // opened from an old row meanwhile
                    if (movedOn.getAsBoolean()) { library.show(entries, entry); updateActions(); changed(); return; }
                    ScenarioFolder.Entry chosen = entries.stream().filter(candidate -> candidate.scenario() != null
                            && Objects.equals(candidate.scenario().id(), preferId)).min(java.util.Comparator.comparing(candidate -> !library.same(candidate, entry)))
                            .orElseGet(() -> entries.stream().filter(candidate -> candidate.scenario() != null).min(java.util.Comparator.comparing(ScenarioFolder.Entry::bundled)
                                    .thenComparing(each -> each.scenario().run().isEmpty())).orElse(null)); // their own before a template
                    if (chosen != null) open(chosen, chosen.scenario());
                    else open(null, Scenario.create(UUID.randomUUID().toString(), UNTITLED));
                });
            } catch (RuntimeException failure) {
                SwingUtilities.invokeLater(() -> {
                    if (closed || generation != loadGeneration.get()) return;
                    loaded = true;
                    ioError("Could not load the scenario folder", failure);
                    if (movedOn.getAsBoolean()) { updateActions(); return; }
                    open(null, Scenario.create(UUID.randomUUID().toString(), UNTITLED));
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
                        if (scenario == snapshot) after.run();
                        else flushThen(after);
                    }
                });
            } catch (ScenarioFolder.Changed changed) {
                handleChanged(snapshot, target, base, source, after);
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> {
                    if (!closed && fileNotSaved(snapshot, target, ScenariosPanel.message(failure), after != null)) after.run();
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
        String what = named(snapshot);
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
                    if (after != null) after.run();
                });
            } catch (IOException | RuntimeException failure) {
                SwingUtilities.invokeLater(() -> { if (!closed && fileNotSaved(snapshot, target, ScenariosPanel.message(failure), after != null)) after.run(); });
            }
        } else {
            try {
                List<ScenarioFolder.Entry> loaded = source.list();
                SwingUtilities.invokeLater(() -> {
                    if (source != folder) return;
                    entries = List.copyOf(loaded);
                    ScenarioFolder.Entry onDisk = entries.stream().filter(candidate -> candidate.scenario() != null
                            && library.same(candidate, previous)).findFirst().orElse(null);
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
        String problem = next.stream().filter(each -> before != null && library.same(each, before) || library.same(each, saved)).map(ScenarioFolder.Entry::problem).findFirst().orElse("");
        next.removeIf(each -> before != null && library.same(each, before) || library.same(each, saved));
        // A save does not take away that another file has the same id.
        boolean twin = !problem.isBlank() && next.stream().anyMatch(each -> each.scenario() != null && each.scenario().id().equals(saved.scenario().id()));
        next.add(twin ? new ScenarioFolder.Entry(saved.path(), saved.group(), saved.scenario(), problem, saved.stamp()) : saved);
        next.sort(ScenarioFolder.ORDER); // a new or renamed scenario goes to its place, so no group shows up twice
        entries = List.copyOf(next);
        if (entries.stream().anyMatch(each -> library.same(each, entry))) file.listed = entries;
        library.show(entries, entry);
    }

    void flushThen(Runnable after) {
        forms.commitPending();
        saveAsync(false, after);
    }

    private void ioError(String title, Throwable failure) { ScenariosPanel.ioError(this, title, failure); }

    /** The page is left: text typed a moment ago is taken over, and the editor closes. */
    void leave() {
        forms.commitPending();
        if (typed.isRunning()) changed();
        if (drawer != null && drawer.isOpen()) drawer.dispose();
    }

    /** Test seam: opens an in-memory editable scenario without touching disk. */
    void openForTest(Scenario value) { loadGeneration.incrementAndGet(); loaded = true; open(null, value); dirty = false; }
    /** Test seam: opens a scenario of the folder, as a click in the list does once everything is saved. */
    void openEntryForTest(ScenarioFolder.Entry chosen) { open(chosen, chosen.scenario()); }
    /** Test seam: the content of the editor drawer. */
    JPanel editorForTest() { return editor; }
    /** Test seam: Rename group… once the name is typed. */
    void renameGroupForTest(String name) { renameGroup(entry.group(), name); }
    /** Test seam: the scenarios as listed now. */
    List<ScenarioFolder.Entry> entriesForTest() { return entries; }
    /** Test seam: current immutable snapshot. */
    Scenario scenarioForTest() { return scenario; }

    ScenarioLibrary listForTest() { return library; }

    /** Stops timers and a pending drag; the returned task writes the last edits, on the background thread. */
    Runnable close() {
        forms.commitPending();
        closed = true;
        autosave.stop();
        typed.stop();
        canvas.close();
        plan.close();
        return () -> {
            if (!dirty || bundled()) return;
            try { folder.save(file.now(folder), scenario, false); }
            catch (IOException | RuntimeException failure) { CorestraLog.report(CorestraLog.Area.SCENARIOS, "Scenarios", "Could not save scenario: " + ScenariosPanel.message(failure)); }
        };
    }
}
