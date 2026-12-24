package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.BlockTree;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.scenario.ScenarioSetup;
import dev.nquangit.corestra.ui.component.ChipField;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.SegmentedControl;
import dev.nquangit.corestra.ui.component.StatusPill;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.ThemeBorder;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Edits the selected scenario snapshot or its project setup. */
final class ScenarioInspector extends JPanel {
    interface Actions {
        void scenario(Scenario next, String field, boolean typing);
        void setup(ScenarioSetup next);
        void block(List<Integer> path, Scenario.Block next, String field, boolean typing);
        void rule(int index, Scenario.Rule next, String field, boolean typing);
        void renameFunction(String oldName, String newName, Scenario.Fn replacement);
        void removeFunction(String name);
        void selectResult(int number);
    }

    private static final List<Scenario.Change> CHANGES = List.of(Scenario.Change.SKIP, Scenario.Change.REPEAT,
            Scenario.Change.AGAIN_LATER, Scenario.Change.SWAP, Scenario.Change.BORROW, Scenario.Change.OTHER_PERSON);

    private final Supplier<Scenario> scenario;
    private final Supplier<ScenarioSetup> setup;
    private final ScenarioPlanner planner;
    private final Supplier<List<ScenarioResult>> results;
    private final Actions actions;
    private final JScrollPane scroll = new JScrollPane();
    private final List<Pending> pending = new ArrayList<>();
    private final List<Component> definitionControls = new ArrayList<>();
    private ScenarioCanvas.Selection selection;
    private boolean editing = true;
    private boolean readOnly;

    ScenarioInspector(Supplier<Scenario> scenario, Supplier<ScenarioSetup> setup, ScenarioPlanner planner,
                      Supplier<List<ScenarioResult>> results, Actions actions) {
        super(new BorderLayout());
        this.scenario = Objects.requireNonNull(scenario);
        this.setup = Objects.requireNonNull(setup);
        this.planner = Objects.requireNonNull(planner);
        this.results = Objects.requireNonNull(results);
        this.actions = Objects.requireNonNull(actions);
        setMinimumSize(new Dimension(230, 1));
        setPreferredSize(new Dimension(300, 1));
        scroll.setBorder(new ThemeBorder(0, 1, 0, 0, UiPalette::line));
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        add(scroll, BorderLayout.CENTER);
        rebuild(null);
    }

    void rebuild(ScenarioCanvas.Selection selection) {
        this.selection = selection;
        pending.forEach(Pending::drop);
        pending.clear();
        definitionControls.clear();
        JComponent body;
        if (selection == null) body = scenarioForm();
        else if (selection.rule()) body = ruleForm(selection.path().getFirst());
        else {
            Scenario.Block block = BlockTree.get(scenario.get().run(), selection.path());
            body = block == null ? scenarioForm() : blockForm(block, selection.path());
        }
        scroll.setViewportView(body);
        setEditing(editing);
    }

    void setEditing(boolean editing) {
        this.editing = editing;
        enable(scroll.getViewport().getView(), editing);
        if (selection != null && readOnly) enable(scroll.getViewport().getView(), false);
        else if (readOnly) definitionControls.forEach(component -> enable(component, false));
    }

    void setReadOnly(boolean readOnly) {
        if (this.readOnly == readOnly) return;
        this.readOnly = readOnly;
        rebuild(selection);
    }

    void addFunction() { editFunction(null); }

    /** Saves text typed in the last moments; call before the selection or the block order changes. */
    void commitPending() { List.copyOf(pending).forEach(Pending::commit); }

    /** One typed field: saved after a pause, on Enter and on focus loss, and only when it was really typed in. */
    private static final class Pending {
        private final Timer timer;
        private final Runnable save;
        private boolean typed;

        Pending(Runnable save) {
            this.save = save;
            timer = new Timer(400, event -> commit());
            timer.setRepeats(false);
        }

        void typed() { typed = true; timer.restart(); }
        void drop() { typed = false; timer.stop(); }
        void commit() {
            boolean changed = typed;
            drop();
            if (changed) save.run();
        }
    }

    private Pending pending(javax.swing.text.JTextComponent field, Consumer<String> save) {
        Pending entry = new Pending(() -> save.accept(field.getText()));
        pending.add(entry);
        field.getDocument().addDocumentListener(new Documents(entry::typed));
        field.addFocusListener(new FocusAdapter() { @Override public void focusLost(FocusEvent event) { entry.commit(); } });
        return entry;
    }

    /** The block as it is now; fields outlive single edits, so they must never build on the block they were made from. */
    private Scenario.Block block(List<Integer> path) { return Objects.requireNonNull(BlockTree.get(scenario.get().run(), path)); }
    private Scenario.Rule rule(int index) { return scenario.get().rules().get(index); }

    private static Map<String, String> with(Map<String, String> args, String name, String value) {
        Map<String, String> next = new LinkedHashMap<>(args);
        next.put(name, value);
        return next;
    }

    private JComponent scenarioForm() {
        Scenario current = scenario.get();
        JPanel body = page("Scenario");
        Form form = new Form();
        JTextField name = text(current.name(), value -> actions.scenario(scenario.get().withIdentity(current.id(), value), "name", true), "Scenario name");
        definitionControls.add(name);
        form.add("Name", name);
        JTextArea about = area(current.about(), value -> actions.scenario(scenario.get().withAbout(value), "about", true));
        definitionControls.add(about);
        form.add("About", new JScrollPane(about));
        body.add(form.panel);

        body.add(section("Functions"));
        for (Scenario.Fn fn : current.functions()) {
            JComponent row = row(fn.signature(), fn.about(), () -> editFunction(fn), () -> actions.removeFunction(fn.name()));
            definitionControls.add(row);
            body.add(row);
        }
        JButton addFunction = StyledButton.ghost("+ Add function");
        addFunction.setAlignmentX(Component.LEFT_ALIGNMENT);
        addFunction.addActionListener(event -> editFunction(null));
        definitionControls.add(addFunction);
        body.add(addFunction);

        body.add(section("Inputs"));
        for (int i = 0; i < current.inputs().size(); i++) body.add(inputRow(i, current.inputs().get(i)));
        JButton addInput = StyledButton.ghost("+ Add input");
        addInput.setAlignmentX(Component.LEFT_ALIGNMENT);
        addInput.addActionListener(event -> editInput(null, -1));
        definitionControls.add(addInput);
        body.add(addInput);

        body.add(section("Limits"));
        Form limits = new Form();
        JTextField max = text(String.valueOf(setup.get().maxRequests()), value -> {
            Integer parsed = integer(value);
            if (parsed != null) actions.setup(setup.get().withLimits(parsed, setup.get().waitMillis()));
        }, "Maximum requests");
        JTextField wait = text(String.valueOf(setup.get().waitMillis()), value -> {
            Integer parsed = integer(value);
            if (parsed != null) actions.setup(setup.get().withLimits(setup.get().maxRequests(), parsed));
        }, "Wait milliseconds");
        limits.add("Max requests", max);
        limits.add("Wait ms", wait);
        body.add(limits.panel);
        body.add(Box.createVerticalGlue());
        return body;
    }

    private JComponent inputRow(int index, Scenario.Input input) {
        JPanel row = new JPanel(new BorderLayout(5, 2));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 58));
        JLabel label = new JLabel(input.name());
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        row.add(label, BorderLayout.NORTH);
        JTextField value = text(setup.get().inputs().getOrDefault(input.name(), input.value()), next -> {
            Map<String, String> values = new LinkedHashMap<>(setup.get().inputs());
            values.put(input.name(), next);
            actions.setup(setup.get().withInputs(values));
        }, "Value here for " + input.name());
        row.add(value, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 1, 0));
        JButton edit = StyledButton.ghost("Edit");
        edit.addActionListener(event -> editInput(input, index));
        JButton remove = StyledButton.ghost("×");
        remove.setToolTipText(Tooltips.text("Remove input"));
        remove.addActionListener(event -> {
            List<Scenario.Input> next = new ArrayList<>(scenario.get().inputs());
            next.remove(index);
            actions.scenario(scenario.get().withInputs(next), "inputs", false);
        });
        buttons.add(edit);
        buttons.add(remove);
        definitionControls.add(edit);
        definitionControls.add(remove);
        row.add(buttons, BorderLayout.EAST);
        return row;
    }

    private JComponent blockForm(Scenario.Block block, List<Integer> path) {
        ScenarioSentences.Text words = ScenarioSentences.block(block);
        JPanel body = page(words.title());
        Form form = new Form();
        switch (block.kind()) {
            case CALL -> callFields(form, block, path);
            case REPEAT -> form.add("Times", text(block.repeat(), value -> replace(path, Scenario.Block.repeat(value, block(path).blocks()), "repeat", true), "Repeat times"));
            case VARY -> {
                form.add("Name", text(block.vary(), value -> replace(path, Scenario.Block.vary(value, block(path).values(),
                        block(path).blocks()), "vary.name", true), "Value name"));
                form.add("Values", text(block.values(), value -> replace(path, Scenario.Block.vary(block(path).vary(), value,
                        block(path).blocks()), "vary.values", true), "Values"));
                WrappedText help = new WrappedText("Use commas, 1000..1400 step 25, or rounding(min, rate, unit).", 260);
                help.setForeground(UiPalette.muted());
                form.add("", help);
            }
            case MUTATE -> mutateFields(body, form, block, path);
        }
        body.add(form.panel);
        if (block.kind() == Scenario.Block.Kind.MUTATE) body.add(mutationMatrix(block));
        body.add(Box.createVerticalGlue());
        return body;
    }

    private void callFields(Form form, Scenario.Block block, List<Integer> path) {
        JComboBox<String> function = new JComboBox<>(scenario.get().functions().stream().map(Scenario.Fn::name).toArray(String[]::new));
        function.setSelectedItem(block.call());
        function.addActionListener(event -> {
            String next = Objects.toString(function.getSelectedItem(), "");
            Scenario.Fn fn = scenario.get().function(next);
            Map<String, String> args = new LinkedHashMap<>();
            if (fn != null) fn.params().forEach(param -> args.put(param, block(path).with().getOrDefault(param, "")));
            replace(path, new Scenario.Block(next, null, null, null, null, block(path).as(), args, List.of(), List.of()), "call.function", false);
        });
        form.add("Function", function);
        SegmentedControl<Scenario.Who> who = who(block.as());
        who.addChangeListener(value -> replace(path, block(path).withAs(value), "call.person", false));
        form.add("Person", who);
        Scenario.Fn fn = scenario.get().function(block.call());
        if (fn != null) for (String param : fn.params()) {
            JComboBox<String> value = expression(block.with().getOrDefault(param, ""), ScenarioScope.names(scenario.get(), path));
            commit(value, next -> replace(path, block(path).withArgs(with(block(path).with(), param, next)), "call." + param, true));
            form.add(param, value);
        }
    }

    private void mutateFields(JPanel body, Form form, Scenario.Block block, List<Integer> path) {
        JComboBox<String> function = new JComboBox<>(scenario.get().functions().stream().map(Scenario.Fn::name).toArray(String[]::new));
        function.setSelectedItem(block.mutate());
        function.addActionListener(event -> replace(path, new Scenario.Block(null, Objects.toString(function.getSelectedItem(), ""),
                null, null, null, block(path).as(), block(path).with(), block(path).changes(), List.of()), "mutate.function", false));
        form.add("Function", function);
        SegmentedControl<Scenario.Who> who = who(block.as());
        who.addChangeListener(value -> replace(path, block(path).withAs(value), "mutate.person", false));
        form.add("Person", who);
        Scenario.Fn fn = scenario.get().function(block.mutate());
        if (fn != null) for (String param : fn.params()) {
            JComboBox<String> value = expression(block.with().getOrDefault(param, ""), ScenarioScope.names(scenario.get(), path));
            commit(value, next -> replace(path, block(path).withArgs(with(block(path).with(), param, next)), "mutate." + param, true));
            form.add(param, value);
        }
        ChipField changes = ChipField.toggle(CHANGES.stream().map(ScenarioInspector::change).toList());
        changes.setValues(block.changes().stream().map(ScenarioInspector::change).toList());
        changes.addChangeListener(values -> replace(path, block(path).withChanges(CHANGES.stream()
                .filter(change -> values.contains(change(change))).toList()), "mutate.changes", false));
        form.add("Changes", changes);
    }

    private JComponent mutationMatrix(Scenario.Block block) {
        List<ScenarioPlanner.Cell> cells;
        try {
            cells = planner.cells(block.mutate(), setup.get());
        } catch (RuntimeException unavailable) {
            cells = List.of();
        }
        if (cells.isEmpty()) {
            WrappedText hint = new WrappedText("Choose a flow for " + block.mutate() + " to pick single steps.", 270);
            hint.setForeground(UiPalette.muted());
            hint.setAlignmentX(Component.LEFT_ALIGNMENT);
            return hint;
        }
        MutationModel model = new MutationModel(cells);
        JTable table = new JTable(model);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setRowHeight(table.getFontMetrics(table.getFont()).getHeight() + 10);
        table.getColumnModel().getColumn(0).setPreferredWidth(130);
        for (int i = 1; i < table.getColumnCount(); i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(76);
            table.getColumnModel().getColumn(i).setCellRenderer(new MatrixRenderer());
        }
        table.getTableHeader().setToolTipText("Click a cell to turn it on or off. After a run a click opens the result; right-click still switches the cell.");
        table.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                int row = table.rowAtPoint(event.getPoint());
                int column = table.columnAtPoint(event.getPoint());
                ScenarioPlanner.Cell cell = model.cell(row, column);
                if (cell == null) return;
                ScenarioResult hit = worst(cell.key());
                if (hit != null && !SwingUtilities.isRightMouseButton(event)) actions.selectResult(hit.number());
                else {
                    toggleCell(cell.key());
                    table.repaint();
                }
            }
        });
        JScrollPane pane = new JScrollPane(table);
        pane.setAlignmentX(Component.LEFT_ALIGNMENT);
        pane.setPreferredSize(new Dimension(280, Math.min(230, table.getPreferredSize().height + 28)));
        pane.setBorder(new ThemeBorder(1, 0, 0, 0, UiPalette::line));
        return pane;
    }

    private JComponent ruleForm(int index) {
        Scenario.Rule rule = scenario.get().rules().get(index);
        JPanel body = page(ScenarioSentences.rule(rule));
        if (rule.refuse() != null) {
            Form form = new Form();
            SegmentedControl<Scenario.Who> who = who(rule.refuse());
            who.addChangeListener(value -> actions.rule(index, Scenario.Rule.refused(value), "rule.refuse", false));
            form.add("Person", who);
            body.add(form.panel);
            return body;
        }
        for (int i = 0; i < rule.value().size(); i++) body.add(termRow(index, rule, i));
        JButton add = StyledButton.ghost("+ Add term");
        add.setAlignmentX(Component.LEFT_ALIGNMENT);
        add.addActionListener(event -> {
            Scenario.Rule now = rule(index);
            List<Scenario.Term> terms = new ArrayList<>(now.value());
            String fn = scenario.get().functions().isEmpty() ? "function" : scenario.get().functions().getFirst().name();
            Scenario.Fn declared = scenario.get().function(fn);
            terms.add(new Scenario.Term(fn, declared == null || declared.returns().isEmpty() ? "value" : declared.returns().getFirst(), ""));
            actions.rule(index, copy(terms, now.of(), now.with(), now.measure(), now.must(), now.than(), now.when()), "rule.terms", false);
        });
        body.add(add);
        Form form = new Form();
        Set<String> params = new LinkedHashSet<>();
        for (Scenario.Term term : rule.value()) {
            Scenario.Fn function = scenario.get().function(term.call());
            if (function != null) params.addAll(function.params());
        }
        List<String> ruleNames = new ArrayList<>();
        scenario.get().inputs().forEach(input -> ruleNames.add("{{" + input.name() + "}}"));
        scenario.get().functions().forEach(function -> function.returns().forEach(result ->
                ruleNames.add("{{" + function.name() + "." + result + "}}")));
        for (String param : params) {
            JComboBox<String> argument = expression(rule.with().getOrDefault(param, ""), ruleNames);
            commit(argument, value -> {
                Scenario.Rule now = rule(index);
                actions.rule(index, copy(now.value(), now.of(), with(now.with(), param, value), now.measure(), now.must(), now.than(),
                        now.when()), "rule.arg." + param, true);
            });
            form.add(param, argument);
        }
        SegmentedControl<Scenario.Who> who = who(rule.of());
        who.addChangeListener(value -> {
            Scenario.Rule now = rule(index);
            actions.rule(index, copy(now.value(), value, now.with(), now.measure(), now.must(), now.than(), now.when()), "rule.person", false);
        });
        form.add("Of", who);
        JComboBox<Scenario.Measure> measure = new JComboBox<>(Scenario.Measure.values());
        measure.setSelectedItem(rule.measure());
        measure.setRenderer(new LabelRenderer<Scenario.Measure>(value -> value == Scenario.Measure.END ? "value at the end" : "change"));
        measure.addActionListener(event -> {
            Scenario.Rule now = rule(index);
            actions.rule(index, copy(now.value(), now.of(), now.with(), (Scenario.Measure) measure.getSelectedItem(), now.must(),
                    now.than(), now.when()), "rule.measure", false);
        });
        form.add("Measure", measure);
        JComboBox<Scenario.Compare> compare = new JComboBox<>(Scenario.Compare.values());
        compare.setRenderer(new LabelRenderer<Scenario.Compare>(value -> value.words));
        compare.setSelectedItem(rule.must());
        compare.addActionListener(event -> {
            Scenario.Rule now = rule(index);
            actions.rule(index, copy(now.value(), now.of(), now.with(), now.measure(), (Scenario.Compare) compare.getSelectedItem(),
                    now.than(), now.when()), "rule.compare", false);
        });
        form.add("Must be", compare);
        JComboBox<String> than = expression(rule.than(), List.of("0", Scenario.Rule.NORMAL));
        commit(than, value -> {
            Scenario.Rule now = rule(index);
            actions.rule(index, copy(now.value(), now.of(), now.with(), now.measure(), now.must(), value, now.when()), "rule.than", true);
        });
        form.add("Than", than);
        JComboBox<Scenario.When> when = new JComboBox<>(Scenario.When.values());
        when.setRenderer(new LabelRenderer<Scenario.When>(value -> value.name().toLowerCase()));
        when.setSelectedItem(rule.when());
        when.addActionListener(event -> {
            Scenario.Rule now = rule(index);
            actions.rule(index, copy(now.value(), now.of(), now.with(), now.measure(), now.must(), now.than(),
                    (Scenario.When) when.getSelectedItem()), "rule.when", false);
        });
        form.add("When", when);
        body.add(form.panel);
        body.add(Box.createVerticalGlue());
        return body;
    }

    private JComponent termRow(int ruleIndex, Scenario.Rule rule, int termIndex) {
        Scenario.Term term = rule.value().get(termIndex);
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 3));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        JComboBox<String> result = new JComboBox<>(resultNames());
        result.setSelectedItem(term.call() + "." + term.get());
        result.addActionListener(event -> {
            String value = Objects.toString(result.getSelectedItem(), "");
            int dot = value.indexOf('.');
            if (dot < 1) return;
            replaceTerm(ruleIndex, termIndex, new Scenario.Term(value.substring(0, dot), value.substring(dot + 1),
                    rule(ruleIndex).value().get(termIndex).times()), false);
        });
        row.add(result);
        row.add(new JLabel("times"));
        JTextField times = text(term.times(), value -> {
            Scenario.Term now = rule(ruleIndex).value().get(termIndex);
            replaceTerm(ruleIndex, termIndex, new Scenario.Term(now.call(), now.get(), value), true);
        }, "Times (blank = 1)");
        times.setColumns(7);
        row.add(times);
        JButton remove = StyledButton.ghost("×");
        remove.setToolTipText(Tooltips.text("Remove term"));
        remove.addActionListener(event -> {
            Scenario.Rule now = rule(ruleIndex);
            List<Scenario.Term> terms = new ArrayList<>(now.value());
            terms.remove(termIndex);
            actions.rule(ruleIndex, copy(terms, now.of(), now.with(), now.measure(), now.must(), now.than(), now.when()), "rule.terms", false);
        });
        row.add(remove);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
        return row;
    }

    private void replaceTerm(int ruleIndex, int termIndex, Scenario.Term term, boolean typing) {
        Scenario.Rule rule = rule(ruleIndex);
        List<Scenario.Term> terms = new ArrayList<>(rule.value());
        terms.set(termIndex, term);
        actions.rule(ruleIndex, copy(terms, rule.of(), rule.with(), rule.measure(), rule.must(), rule.than(), rule.when()),
                "rule.term." + termIndex, typing);
    }

    private void replace(List<Integer> path, Scenario.Block block, String field, boolean typing) {
        actions.block(path, block, field, typing);
    }

    private void editFunction(Scenario.Fn current) {
        JTextField name = new JTextField(current == null ? "" : current.name(), 24);
        JTextField params = new JTextField(current == null ? "" : String.join(", ", current.params()), 24);
        JTextField returns = new JTextField(current == null ? "" : String.join(", ", current.returns()), 24);
        JTextField about = new JTextField(current == null ? "" : current.about(), 24);
        Form form = new Form();
        form.add("Name", name);
        form.add("Parameters", params);
        form.add("Returns", returns);
        form.add("About", about);
        focusWhenShown(name);
        while (FormDialogs.showForm(this, form.panel, current == null ? "Add function" : "Edit function", "scenario.function")) {
            String nextName = name.getText().strip();
            if (nextName.isBlank() || scenario.get().functions().stream().anyMatch(fn -> fn != current && fn.name().equals(nextName))) {
                MessageDialogs.showMessageDialog(this, nextName.isBlank() ? "Give the function a name." : "That function name is already used.",
                        "Function", javax.swing.JOptionPane.WARNING_MESSAGE);
                continue;
            }
            Scenario.Fn next = new Scenario.Fn(nextName, names(params.getText()), names(returns.getText()), about.getText().strip());
            if (current == null) {
                List<Scenario.Fn> functions = new ArrayList<>(scenario.get().functions());
                functions.add(next);
                actions.scenario(scenario.get().withFunctions(functions), "functions", false);
            } else actions.renameFunction(current.name(), nextName, next);
            return;
        }
    }

    /** The option pane gives the focus to OK; typing should start in the first field. */
    private static void focusWhenShown(JTextField field) {
        field.addHierarchyListener(event -> {
            if ((event.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0 && field.isShowing()) {
                javax.swing.Timer later = new javax.swing.Timer(120, ignored -> field.requestFocusInWindow()); // after the pane's own focus request
                later.setRepeats(false);
                later.start();
            }
        });
    }

    private void editInput(Scenario.Input current, int index) {
        JTextField name = new JTextField(current == null ? "" : current.name(), 24);
        JTextField value = new JTextField(current == null ? "" : current.value(), 24);
        JTextField about = new JTextField(current == null ? "" : current.about(), 24);
        Form form = new Form();
        form.add("Name", name);
        form.add("Default", value);
        form.add("About", about);
        focusWhenShown(name);
        while (FormDialogs.showForm(this, form.panel, current == null ? "Add input" : "Edit input", "scenario.input")) {
            String nextName = name.getText().strip();
            if (nextName.isBlank() || scenario.get().inputs().stream().anyMatch(input -> input != current && input.name().equals(nextName))) {
                MessageDialogs.showMessageDialog(this, nextName.isBlank() ? "Give the input a name." : "That input name is already used.",
                        "Input", javax.swing.JOptionPane.WARNING_MESSAGE);
                continue;
            }
            List<Scenario.Input> inputs = new ArrayList<>(scenario.get().inputs());
            Scenario.Input next = new Scenario.Input(nextName, value.getText(), about.getText());
            if (current == null) inputs.add(next); else inputs.set(index, next);
            actions.scenario(scenario.get().withInputs(inputs), "inputs", false);
            return;
        }
    }

    private void toggleCell(String key) {
        List<String> skipped = new ArrayList<>(setup.get().skippedCells());
        if (skipped.contains(key)) skipped.remove(key); else skipped.add(key);
        actions.setup(setup.get().withSkippedCells(skipped));
    }

    private ScenarioResult worst(String cell) {
        return results.get().stream().filter(result -> cell.equals(result.cell()))
                .min(java.util.Comparator.comparingInt(result -> result.verdict().ordinal())).orElse(null);
    }

    private String[] resultNames() {
        return scenario.get().functions().stream().flatMap(fn -> fn.returns().stream().map(result -> fn.name() + "." + result)).toArray(String[]::new);
    }

    private JTextField text(String value, Consumer<String> save, String tooltip) {
        JTextField field = new JTextField(value == null ? "" : value);
        field.setToolTipText(Tooltips.text(tooltip));
        Pending entry = pending(field, save);
        field.addActionListener(event -> entry.commit());
        return field;
    }

    private JTextArea area(String value, Consumer<String> save) {
        JTextArea area = new JTextArea(value == null ? "" : value, 4, 20);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        pending(area, save);
        return area;
    }

    private static JComboBox<String> expression(String value, List<String> choices) {
        Set<String> all = new LinkedHashSet<>(choices);
        if (value != null && !value.isBlank()) all.add(value);
        JComboBox<String> combo = new JComboBox<>(all.toArray(String[]::new));
        combo.setEditable(true);
        combo.setSelectedItem(value);
        return combo;
    }

    private void commit(JComboBox<String> combo, Consumer<String> save) {
        if (combo.getEditor().getEditorComponent() instanceof JTextField field) {
            Pending entry = pending(field, save);
            combo.addActionListener(event -> entry.commit());
        }
    }

    private static SegmentedControl<Scenario.Who> who(Scenario.Who selected) {
        SegmentedControl<Scenario.Who> who = new SegmentedControl<Scenario.Who>()
                .addSegment(Scenario.Who.ME, "Me", "Send as me")
                .addSegment(Scenario.Who.OTHER, "Other", "Send as the other person");
        who.setSelected(selected == null ? Scenario.Who.ME : selected);
        return who;
    }

    private static JPanel page(String title) {
        JPanel page = new FitWidthPanel();
        page.setLayout(new BoxLayout(page, BoxLayout.Y_AXIS));
        page.setBorder(BorderFactory.createEmptyBorder(8, 10, 20, 10));
        JLabel heading = section(title);
        heading.setToolTipText(Tooltips.text(title));
        page.add(heading);
        return page;
    }

    private static JLabel section(String text) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        label.setBorder(BorderFactory.createEmptyBorder(6, 0, 5, 0));
        return label;
    }

    private static JComponent row(String title, String detail, Runnable editAction, Runnable removeAction) {
        JPanel row = new JPanel(new BorderLayout(5, 1));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel text = new JPanel(new BorderLayout(0, 1));
        JLabel heading = new JLabel(title);
        heading.setFont(heading.getFont().deriveFont(Font.BOLD));
        text.add(heading, BorderLayout.CENTER);
        if (detail != null && !detail.isBlank()) {
            JLabel muted = new JLabel(detail);
            muted.setForeground(UiPalette.muted());
            text.add(muted, BorderLayout.SOUTH);
        }
        row.add(text, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 1, 0));
        JButton edit = StyledButton.ghost("Edit");
        edit.addActionListener(event -> editAction.run());
        JButton remove = StyledButton.ghost("×");
        remove.setToolTipText(Tooltips.text("Remove function"));
        remove.addActionListener(event -> removeAction.run());
        buttons.add(edit);
        buttons.add(remove);
        row.add(buttons, BorderLayout.EAST);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
        return row;
    }

    private static List<String> names(String commaList) {
        return java.util.Arrays.stream(commaList.split(",")).map(String::strip).filter(value -> !value.isEmpty()).distinct().toList();
    }

    private static Integer integer(String value) {
        try { return Integer.parseInt(value.strip()); } catch (RuntimeException ignored) { return null; }
    }

    private static Scenario.Rule copy(List<Scenario.Term> terms, Scenario.Who who,
                                      Map<String, String> args, Scenario.Measure measure, Scenario.Compare compare,
                                      String than, Scenario.When when) {
        return new Scenario.Rule(terms, who, args, measure, compare, than, when, null);
    }

    private static String change(Scenario.Change change) {
        return switch (change) {
            case SKIP -> "Skip";
            case REPEAT -> "Repeat";
            case AGAIN_LATER -> "Again later";
            case SWAP -> "Swap";
            case BORROW -> "Borrow";
            case OTHER_PERSON -> "Other person";
        };
    }

    private static void enable(Component component, boolean enabled) {
        if (component == null) return;
        component.setEnabled(enabled);
        if (component instanceof Container container) for (Component child : container.getComponents()) enable(child, enabled);
    }

    private final class MutationModel extends AbstractTableModel {
        private final List<String> steps;
        private final Map<String, EnumMap<Scenario.Change, ScenarioPlanner.Cell>> rows = new LinkedHashMap<>();

        MutationModel(List<ScenarioPlanner.Cell> cells) {
            for (ScenarioPlanner.Cell cell : cells) rows.computeIfAbsent(cell.stepLabel(), ignored -> new EnumMap<>(Scenario.Change.class))
                    .put(cell.change(), cell);
            steps = List.copyOf(rows.keySet());
        }

        ScenarioPlanner.Cell cell(int row, int column) {
            return row < 0 || row >= steps.size() || column < 1 || column > CHANGES.size() ? null
                    : rows.get(steps.get(row)).get(CHANGES.get(column - 1));
        }

        @Override public int getRowCount() { return steps.size(); }
        @Override public int getColumnCount() { return CHANGES.size() + 1; }
        @Override public String getColumnName(int column) { return column == 0 ? "Step" : change(CHANGES.get(column - 1)); }
        @Override public Object getValueAt(int row, int column) {
            if (column == 0) return steps.get(row);
            ScenarioPlanner.Cell cell = cell(row, column);
            if (cell == null) return null;
            ScenarioResult hit = worst(cell.key());
            return hit == null ? cell : hit;
        }
    }

    private final class MatrixRenderer extends DefaultTableCellRenderer {
        private final StatusPill pill = new StatusPill("", UiPalette.Tone.MUTED);
        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                                                                  boolean focus, int row, int column) {
            if (value == null) return super.getTableCellRendererComponent(table, "", selected, focus, row, column);
            pill.setFont(table.getFont());
            pill.setOpaque(true);
            pill.setBackground(selected ? table.getSelectionBackground() : table.getBackground());
            if (value instanceof ScenarioResult result) {
                pill.setText(verdict(result.verdict()));
                pill.setTone(tone(result.verdict()));
            } else if (value instanceof ScenarioPlanner.Cell cell) {
                boolean on = !setup.get().skippedCells().contains(cell.key());
                pill.setText(on ? "On" : "Off");
                pill.setTone(on ? UiPalette.Tone.INFO : UiPalette.Tone.MUTED);
            }
            return pill;
        }
    }

    private static String verdict(ScenarioResult.Verdict verdict) {
        return switch (verdict) { case PROVEN -> "Proven"; case CHECK -> "Check"; case NO_ANSWER -> "n/a"; case OK -> "OK"; };
    }

    private static UiPalette.Tone tone(ScenarioResult.Verdict verdict) {
        return switch (verdict) { case PROVEN -> UiPalette.Tone.BAD; case CHECK, NO_ANSWER -> UiPalette.Tone.WARN; case OK -> UiPalette.Tone.OK; };
    }

    private static final class LabelRenderer<T> extends DefaultListCellRenderer {
        private final java.util.function.Function<T, String> label;
        LabelRenderer(java.util.function.Function<T, String> label) { this.label = label; }
        @SuppressWarnings("unchecked")
        @Override public Component getListCellRendererComponent(javax.swing.JList<?> list, Object value, int index,
                                                                 boolean selected, boolean focus) {
            return super.getListCellRendererComponent(list, value == null ? "" : label.apply((T) value), index, selected, focus);
        }
    }

    private static final class Documents implements javax.swing.event.DocumentListener {
        private final Runnable changed;
        Documents(Runnable changed) { this.changed = changed; }
        @Override public void insertUpdate(javax.swing.event.DocumentEvent event) { changed.run(); }
        @Override public void removeUpdate(javax.swing.event.DocumentEvent event) { changed.run(); }
        @Override public void changedUpdate(javax.swing.event.DocumentEvent event) { changed.run(); }
    }

    private static final class Form {
        final JPanel panel = new JPanel(new dev.nquangit.corestra.ui.component.ShrinkingGridBagLayout()) {
            // The page is a BoxLayout: without a limit it stretches the form over the free height.
            @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
        };
        private int row;
        Form() { panel.setAlignmentX(Component.LEFT_ALIGNMENT); }
        void add(String label, Component field) {
            GridBagConstraints left = new GridBagConstraints();
            left.gridx = 0; left.gridy = row; left.anchor = GridBagConstraints.NORTHWEST;
            left.insets = new Insets(3, 0, 3, 8);
            panel.add(new JLabel(label), left);
            GridBagConstraints right = new GridBagConstraints();
            right.gridx = 1; right.gridy = row++; right.weightx = 1; right.fill = GridBagConstraints.HORIZONTAL;
            right.anchor = GridBagConstraints.NORTHWEST; right.insets = new Insets(3, 0, 3, 0);
            panel.add(field, right);
        }
    }
}
