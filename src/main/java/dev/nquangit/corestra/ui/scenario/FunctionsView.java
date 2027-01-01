package dev.nquangit.corestra.ui.scenario;

import burp.api.montoya.MontoyaApi;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.scenario.FunctionSlots;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.ScenarioFlows;
import dev.nquangit.corestra.scenario.ScenarioProject;
import dev.nquangit.corestra.scenario.ScenarioRunner;
import dev.nquangit.corestra.ui.component.EmptyHint;
import dev.nquangit.corestra.ui.component.MenuGroup;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.RowActions;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.TableHeaderBar;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.BorderFactory;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.event.HierarchyEvent;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** The project's functions (flows with a name, called by scenario tests and by requests in Repeater or Intruder): add, edit, delete, and try one on its own. */
public final class FunctionsView extends JPanel {
    private final ScenarioProject project;
    private ScenarioRunner runner;
    private final ScenarioFlows flows;
    private final Supplier<List<ScenariosPanel.Person>> people;
    private final TryOnce.Source source;
    private final Function<String, List<String>> usedBy;
    private final BiConsumer<Runnable, Consumer<RuntimeException>> change;
    private final Model model = new Model();
    private final JTable table = EmptyHint.table(model, "No functions yet.");
    private final TryOnce once;
    private final Map<String, Map<String, String>> lastArguments = new HashMap<>();
    final SentView sent;
    private final Map<String, ProjectFunction> storing = new HashMap<>();
    private ProjectFunction shown;
    private Map<String, FunctionSlots.NotGiven> shownLeft = Map.of();
    private boolean filling;

    /**
     * @param usedBy names of the tests that use a function
     * @param busy   a test is running
     * @param change runs a change of the project's functions off the EDT, then tells the page, and hands over null or why it failed
     */
    FunctionsView(ScenarioProject project, ScenarioRunner runner, ScenarioFlows flows, Supplier<List<ScenariosPanel.Person>> people,
                  Function<String, List<String>> usedBy, BooleanSupplier busy, BiConsumer<Runnable, Consumer<RuntimeException>> change, MontoyaApi api) {
        super(new BorderLayout());
        this.project = project;
        this.runner = runner;
        this.flows = flows;
        this.people = people;
        this.usedBy = usedBy;
        this.change = change;
        source = new TryOnce.Source(() -> this.runner, people, busy, flows::notGiven, api);
        once = new TryOnce(source, this::selected, () -> selected() == null ? "" : selected().id(), () -> selected() == null ? "function" : selected().name());
        sent = once.sent;
        source.left().listen(() -> once.result.setVisible(shown != null || once.unclean()));
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(table.getFontMetrics(table.getFont()).getHeight() + 8);
        table.getSelectionModel().addListSelectionListener(event -> { if (!event.getValueIsAdjusting() && !filling) showSelected(); });
        RowActions actions = RowActions.on(table).add("New function from a flow…", this::create).add("New function made of steps…", this::createSteps).edit("Edit…", this::edit)
                .remove("Delete…", this::delete).install();
        JPanel top = new JPanel(new BorderLayout());
        StyledButton[] plus = new StyledButton[1];
        TableHeaderBar bar = new TableHeaderBar("Functions of this project", "New function", () -> MenuGroup.popup(List.of(entry("From a flow…", this::create), entry("Made of steps…", this::createSteps))).show(plus[0], 0, plus[0].getHeight()), actions::menu);
        plus[0] = bar.addButton();
        top.add(bar, BorderLayout.NORTH);
        top.add(EmptyHint.wrap(table, "A function is one of your flows with a name, such as transfer(amount) or checkBalance(), or several of those one after another. Scenario tests and requests in Repeater or Intruder call it.",
                EmptyHint.action("+ New function", this::create), EmptyHint.action("+ Made of steps", this::createSteps)), BorderLayout.CENTER);
        WrappedText callers = new WrappedText("Requests in Repeater or Intruder call a function by its name. They are not listed here.", 320);
        callers.setForeground(UiPalette.muted());
        callers.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        top.add(callers, BorderLayout.SOUTH);

        JPanel form = new JPanel(new BorderLayout(0, 4));
        form.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        form.add(once.arguments, BorderLayout.NORTH);
        form.add(once.result, BorderLayout.CENTER);
        JScrollPane requests = new JScrollPane(sent.list);
        requests.setPreferredSize(new Dimension(200, 90));
        JSplitPane evidence = new JSplitPane(JSplitPane.VERTICAL_SPLIT, requests, sent.messages);
        evidence.setBorder(BorderFactory.createEmptyBorder());
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(form, BorderLayout.NORTH);
        bottom.add(evidence, BorderLayout.CENTER);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, top, bottom);
        split.setBorder(BorderFactory.createEmptyBorder());
        ScenariosPanel.placeOnFirstLayout(split, 0.38);
        add(split, BorderLayout.CENTER);
        // Flows, people and tests change elsewhere.
        addHierarchyListener(event -> { if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing()) refresh(); });
        flowsChanged.setRepeats(false);
        refresh();
    }

    private static MenuGroup.Entry entry(String label, Runnable run) {
        JMenuItem item = new JMenuItem(label); item.addActionListener(event -> run.run());
        return new MenuGroup.Entry(MenuGroup.CREATE, item);
    }

    private final javax.swing.Timer flowsChanged = new javax.swing.Timer(250, event -> refreshShown());
    /** Flows changed, which may give a row another flow name; it can be open over any tab. Comes with every selection of a step too. */
    public void flowsChanged() { if (isShowing()) flowsChanged.start(); }
    /** Reads again when it is on screen and shows something else than the project holds now. */
    void refreshShown() { if (isShowing() && !model.current()) refresh(); }

    /** Reads functions and people again; an unchanged function keeps its values and its last answer on screen. */
    void refresh() {
        String keep = selected() != null ? selected().id() : shown == null ? "" : shown.id();
        filling = true;
        try {
            model.set(project.functions());
            int row = model.rows.isEmpty() ? -1 : 0;
            for (int i = 0; i < model.rows.size(); i++) if (model.rows.get(i).id().equals(keep)) row = i;
            if (row >= 0) table.setRowSelectionInterval(row, row);
            once.fillPeople();
        } finally { filling = false; }
        showSelected();
    }

    private ProjectFunction selected() {
        int row = table.getSelectedRow();
        return row < 0 || row >= model.rows.size() ? null : model.rows.get(row);
    }

    /** For Try once in the dialog, which must not run beside the one here. */
    TryOnce.Source trial() { return new TryOnce.Source(source.runner(), source.people(), () -> source.busy().getAsBoolean() || trying(), source.notGiven(), source.api(), source.left()); }

    private void create() { FunctionDialog.show(this, null, null, flows, project.functions(), "", null, "", trial()).ifPresent(this::save); }

    /** A function made of calls of the ones that are there. */
    private void createSteps() {
        if (project.functions().isEmpty()) { Toast.info(this, "Its steps call functions, and there is none yet. Make one from a flow first"); return; }
        StepsEditor.show(this, null, project.functions(), "", "", trial()).ifPresent(this::save);
    }

    /** Asks for the function a flow becomes; {@code shown} runs before it is stored. Sends nothing. */
    void create(java.awt.Component anchor, String flowId, Runnable shown) {
        FunctionDialog.show(anchor, null, null, flows, project.functions(), "", flowId, "", trial()).ifPresent(function -> { shown.run(); save(function); });
    }

    /** Selects a function, for example one picked in the command palette. */
    void select(String id) {
        refresh();
        for (int i = 0; i < model.rows.size(); i++) if (model.rows.get(i).id().equals(id)) {
            table.setRowSelectionInterval(i, i);
            table.scrollRectToVisible(table.getCellRect(i, 0, true));
        }
    }

    private void edit() {
        ProjectFunction function = selected();
        if (function != null) FunctionDialog.show(this, latest(function), null, flows, project.functions(), "", null, "", trial()).ifPresent(this::save);
    }

    /** Stores off the EDT; {@code after} gets null, or why it failed. */
    void store(ProjectFunction function, Consumer<RuntimeException> after) {
        storing.put(function.id(), function);
        change.accept(() -> project.saveFunction(function), failure -> {
            storing.remove(function.id(), function);
            after.accept(failure);
        });
    }

    /** The version being stored right now, if any: an edit that starts from the older one would undo it. */
    ProjectFunction latest(ProjectFunction function) { return storing.getOrDefault(function.id(), function); }

    void setRunner(ScenarioRunner runner) { this.runner = runner; }

    void save(ProjectFunction function) {
        store(function, failure -> {
            if (failure != null) {
                failed("Could not store the function “" + function.name() + "”", failure);
                FunctionDialog.show(this, function, null, flows, project.functions(), "Not stored: " + ScenariosPanel.message(failure), null, "", trial()).ifPresent(this::save);
                return;
            }
            select(function.id());
        });
    }

    private void failed(String what, RuntimeException failure) {
        String problem = what + ": " + ScenariosPanel.message(failure);
        Toast.error(this, problem);
        CorestraLog.report(CorestraLog.Area.FUNCTIONS, "Functions", problem);
    }

    private void delete() {
        ProjectFunction function = selected();
        if (function == null) return;
        List<String> users = new java.util.ArrayList<>(usedBy.apply(function.id())); users.addAll(calledBy(function.id(), project.functions()));
        String consequence = users.isEmpty() ? "No scenario test and no other function uses it." : "Used by " + String.join(", ", users) + ". These cannot run until you choose something else there.";
        if (!MessageDialogs.confirm(this, "Delete “" + function.name() + "”? " + consequence + "\n\n" + FunctionDialog.callsWithout(function, project.functions(), "are stopped from then on") + " Corestra cannot list them.\n\n" + (function.ofSteps() ? "The functions it calls are kept." : "Its flow is kept."),
                "Delete function", "Delete function", "Keep")) return;
        change.accept(() -> project.deleteFunction(function.id()), failure -> {
            if (failure != null) failed("Could not delete the function “" + function.name() + "”", failure);
            refresh();
        });
    }

    /** The functions made of steps in which one is called. */
    private static List<String> calledBy(String id, List<ProjectFunction> functions) {
        return functions.stream().filter(each -> each.ofSteps() && each.steps().calls().contains(id)).map(each -> "function " + each.name()).toList();
    }

    private void showSelected() {
        ProjectFunction function = selected();
        Map<String, FunctionSlots.NotGiven> left = function == null ? Map.of() : flows.notGiven(function);
        boolean same = function != null && function.equals(shown);
        if (same && left.equals(shownLeft)) return;
        keepArguments();
        shown = function;
        shownLeft = left;
        if (!same) once.clear(function); // only the flow was edited
        once.arguments.setVisible(function != null);
        once.result.setVisible(function != null || once.unclean());
        Map<String, ArgumentField> fields = new LinkedHashMap<>();
        if (function != null) {
            Map<String, String> last = lastArguments.getOrDefault(function.id(), Map.of());
            for (String param : function.params().keySet()) fields.put(param, new ArgumentField(param, last.getOrDefault(param, ""), left.get(param), 12));
        }
        once.show(fields);
    }

    private void keepArguments() {
        Map<String, String> values = new LinkedHashMap<>();
        once.fields.forEach((name, field) -> values.put(name, field.getText()));
        if (shown != null && !values.isEmpty()) lastArguments.put(shown.id(), values);
    }

    boolean trying() { return once.trying(); }

    void close() { once.close(); }

    private final class Model extends AbstractTableModel {
        private List<ProjectFunction> rows = List.of();
        /** Flow and tests of each row, as text. */
        private List<List<String>> about = List.of();

        void set(List<ProjectFunction> functions) {
            about = about(functions);
            rows = List.copyOf(functions);
            fireTableDataChanged();
        }
        /** Whether the project still holds what is shown. */
        boolean current() { List<ProjectFunction> now = project.functions(); return rows.equals(now) && about.equals(about(now)) && shownPeople().equals(ScenariosPanel.choices(people, "As captured")); }
        private List<ScenariosPanel.Person> shownPeople() { return java.util.stream.IntStream.range(0, once.as.getItemCount()).mapToObj(once.as::getItemAt).toList(); }

        private List<List<String>> about(List<ProjectFunction> functions) {
            Map<String, FlowDefinition> byId = new HashMap<>();
            for (FlowDefinition flow : flows.all()) byId.putIfAbsent(flow.id(), flow);
            Map<String, String> names = new HashMap<>(); functions.forEach(function -> names.put(function.id(), function.name()));
            return functions.stream().map(function -> {
                FlowDefinition flow = byId.get(function.flowId());
                List<String> tests = new java.util.ArrayList<>(usedBy.apply(function.id())); tests.addAll(calledBy(function.id(), functions));
                return List.of(function.ofSteps() ? "Steps: " + String.join(", ", function.steps().calls().stream().map(called -> names.getOrDefault(called, "(deleted)")).toList()) : flow == null ? "(flow missing)" : flows.label(flow) + function.part(flow), tests.isEmpty() ? "No test" : String.join(", ", tests));
            }).toList();
        }
        private boolean twice(ProjectFunction function) { return rows.stream().filter(each -> each.name().equals(function.name())).count() > 1; }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return 3; }
        @Override public String getColumnName(int column) { return new String[]{"Function", "Made of", "Used by"}[column]; }
        @Override public Object getValueAt(int row, int column) {
            ProjectFunction function = rows.get(row);
            return switch (column) {
                case 0 -> ScenariosPanel.signature(function) + (twice(function) ? " · name used twice, rename one" : "");
                default -> about.get(row).get(column - 1);
            };
        }
    }
}
