package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.BlockTree;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.ui.component.ChipField;
import dev.nquangit.corestra.ui.component.ChooserPopup;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.SegmentedControl;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.SwitchBox;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.Insets;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** The fields of the scenario editor: its name, functions and inputs, and the form of the selected card. */
final class ScenarioForms {
    interface Actions {
        void scenario(Scenario next, String field, boolean typing);
        void block(List<Integer> path, Scenario.Block next, String field, boolean typing);
        void nameCall(List<Integer> path, String name);
        void rule(int index, Scenario.Rule next, String field, boolean typing);
        void renameFunction(String oldName, String newName, Scenario.Fn replacement);
        void removeFunction(String name);
        void renamePerson(String oldName, Scenario.Person person);
        void removePerson(String name);
    }

    static final List<Scenario.Change> CHANGES = List.of(Scenario.Change.SKIP, Scenario.Change.REPEAT,
            Scenario.Change.AGAIN_LATER, Scenario.Change.SWAP, Scenario.Change.BORROW, Scenario.Change.OTHER_PERSON);

    private final Supplier<Scenario> scenario;
    private final Actions actions;
    private final Component parent;
    private final List<Pending> pending = new ArrayList<>();
    private JTextField scenarioName;

    /** @param parent where dialogs open */
    ScenarioForms(Component parent, Supplier<Scenario> scenario, Actions actions) {
        this.parent = Objects.requireNonNull(parent);
        this.scenario = Objects.requireNonNull(scenario);
        this.actions = Objects.requireNonNull(actions);
    }

    /** Call before the fields are built again: the old ones must not save any more. */
    void reset() {
        pending.forEach(Pending::drop);
        pending.clear();
    }

    /** The fields of the selected card. */
    JComponent form(ScenarioCanvas.Selection selection) {
        if (selection.rule()) return ruleForm(selection.path().getFirst());
        Scenario.Block block = BlockTree.get(scenario.get().run(), selection.path());
        return block == null || block.kind() == null ? new JPanel() : blockForm(block, selection.path());
    }

    void addFunction() { editFunction(null); }

    /** Saves text typed in the last moments; call before the selection or the block order changes. */
    void commitPending() { List.copyOf(pending).forEach(Pending::commit); }

    /** One typed field: saved after a pause, on Enter and on focus loss, and only when it was really typed in. */
    private static final class Pending {
        private final Timer timer;
        private final Runnable save;
        private boolean typed;
        /** Whether a pause in typing saves too. */
        private boolean pauses = true;

        Pending(Runnable save) {
            this.save = save;
            timer = new Timer(400, event -> commit());
            timer.setRepeats(false);
        }

        void typed() { typed = true; if (pauses) timer.restart(); }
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

    /** The caret in the name of a new scenario, all of it selected: typing replaces "Untitled scenario". */
    void startWithName() {
        if (scenarioName == null) return;
        scenarioName.requestFocusInWindow();
        scenarioName.selectAll();
    }

    /** What the scenario is and what it needs from a project. */
    JComponent intro() {
        Scenario current = scenario.get();
        JPanel body = column();
        Form form = new Form();
        WrappedText nameless = new WrappedText("A scenario needs a name.", 300);
        nameless.setForeground(UiPalette.Tone.BAD.foreground());
        nameless.setVisible(false);
        JTextField[] name = new JTextField[1];
        name[0] = text(current.name(), value -> {
            boolean blank = value.isBlank();
            if (blank) nameless.setText("A scenario needs a name. It is still saved as “" + scenario.get().name() + "”.");
            nameless.setVisible(blank);
            name[0].putClientProperty("JComponent.outline", blank ? "error" : null);
            if (!blank) actions.scenario(scenario.get().withIdentity(current.id(), value.strip()), "name", true);
        }, "Scenario name");
        scenarioName = name[0];
        form.add("Name", name[0]);
        form.add("", nameless);
        JTextArea about = area(current.about(), value -> actions.scenario(scenario.get().withAbout(value), "about", true));
        form.add("About", new JScrollPane(about));
        JPanel functions = chips();
        for (Scenario.Fn fn : current.functions())
            functions.add(chip(fn.signature(), fn.about(), () -> editFunction(fn), () -> actions.removeFunction(fn.name())));
        JButton addFunction = StyledButton.ghost("+ Function");
        addFunction.setToolTipText(Tooltips.text("Declare a function this scenario needs. Every project connects it to one of its own flows."));
        addFunction.addActionListener(event -> editFunction(null));
        functions.add(addFunction);
        form.add("Functions", functions);
        JPanel people = chips();
        for (Scenario.Person person : current.people())
            people.add(chip(person.name(), person.about(), () -> editPerson(person), () -> actions.removePerson(person.name())));
        JButton addPerson = StyledButton.ghost("+ Person");
        addPerson.setToolTipText(Tooltips.text("Somebody besides me and the other person, by the part they play, such as maker or checker. Every test chooses who that is."));
        addPerson.addActionListener(event -> editPerson(null));
        people.add(addPerson);
        form.add("People", people);
        JPanel inputs = chips();
        for (int i = 0; i < current.inputs().size(); i++) {
            Scenario.Input input = current.inputs().get(i);
            int index = i;
            inputs.add(chip(input.name() + (input.value().isBlank() ? "" : " = " + input.value()), input.about(), () -> editInput(input, index), () -> {
                List<Scenario.Input> next = new ArrayList<>(scenario.get().inputs());
                next.remove(index);
                actions.scenario(scenario.get().withInputs(next), "inputs", false);
            }));
        }
        JButton addInput = StyledButton.ghost("+ Input");
        addInput.setToolTipText(Tooltips.text("A value set per project, such as an amount or a rate"));
        addInput.addActionListener(event -> editInput(null, -1));
        inputs.add(addInput);
        form.add("Inputs", inputs);
        body.add(form.panel);
        return body;
    }

    private static JPanel chips() {
        JPanel row = new JPanel(new dev.nquangit.corestra.ui.component.WrapLayout(FlowLayout.LEFT, 4, 2));
        row.setOpaque(false);
        return row;
    }

    private static JComponent chip(String text, String about, Runnable edit, Runnable remove) {
        JPanel chip = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        chip.setOpaque(false);
        JButton open = StyledButton.neutral(text);
        open.setToolTipText(Tooltips.text(about.isBlank() ? "Edit" : about));
        open.addActionListener(event -> edit.run());
        JButton close = StyledButton.ghost("×");
        close.setToolTipText(Tooltips.text("Remove"));
        close.addActionListener(event -> remove.run());
        chip.add(open);
        chip.add(close);
        return chip;
    }

    private JComponent blockForm(Scenario.Block block, List<Integer> path) {
        Form form = new Form();
        switch (block.kind()) {
            case CALL -> callFields(form, block, path);
            case REPEAT -> {
                form.add("Times", commit(expression(block.repeat(), ScenarioScope.names(scenario.get(), path)),
                        value -> replace(path, block(path).withRepeat(value), "repeat", true)));
                SegmentedControl<Boolean> together = new SegmentedControl<Boolean>()
                        .addSegment(false, "One after another", "The next round starts when the last one ended")
                        .addSegment(true, "At the same time", "All requests leave together as one batch (as close together as Burp can send them), to find limits that are checked too late. Function calls only: one of them, or different ones.");
                together.setSelected(block.together());
                together.addChangeListener(value -> replace(path, block(path).withTogether(value), "together", false));
                form.add("How", together);
                if (block.together()) {
                    SegmentedControl<Boolean> prepare = new SegmentedControl<Boolean>()
                            .addSegment(false, "For each call", "Every call gets its own order or transfer first. Finds limits and balances that are checked too late.")
                            .addSegment(true, "Once for all", "The steps before the last request that changes something run once; then every call sends that request with the same values. Finds one order or transfer that is carried out twice.");
                    prepare.setSelected(block.prepareOnce());
                    prepare.addChangeListener(value -> replace(path, block(path).withPrepareOnce(value), "prepare", false));
                    form.add("Prepare", prepare);
                    allowed(form, block, path);
                    if (block.blocks().size() > 1) {
                        WrappedText help = new WrappedText("All of these leave together, " + block.repeat() + " × each. Say how many may be accepted in all, or let a check of a value decide.", 300);
                        help.setForeground(UiPalette.muted());
                        form.add("", help);
                    }
                }
            }
            case VARY -> {
                form.add("Name", text(block.vary(), value -> replace(path, block(path).withVary(value), "vary.name", true),
                        "Value name"));
                ListBox values = new ListBox(block.values(), lists(), () -> block(path).varied().size());
                Pending entry = new Pending(() -> replace(path, block(path).withValues(values.getText()), "vary.values", true));
                pending.add(entry);
                values.onChange(entry::typed);
                values.area().addFocusListener(new FocusAdapter() { @Override public void focusLost(FocusEvent event) { entry.commit(); } });
                form.add("Values", values);
                SwitchBox one = new SwitchBox("All of them in one case", block.oneCase());
                one.addActionListener(event -> replace(path, block(path).withOneCase(one.isSelected()), "vary.one", false));
                form.add("", one);
                WrappedText help = new WrappedText(block.oneCase()
                        ? "The steps inside run once for each value, one after the other, and the case is judged at the end. At most 200 values."
                        : "One case per value. " + LIST_HELP + " Use {{" + String.join("}} and {{", block.varied()) + "}} in the steps inside. Several names, such as user, password, take the values two by two.", 300);
                help.setForeground(UiPalette.muted());
                form.add("", help);
            }
            case ORDERS -> {
                form.add("Longest", commit(expression(block.orders(), List.of("2", "3", "4")),
                        value -> replace(path, Scenario.Block.orders(value, block(path).blocks()), "orders", true)));
                WrappedText help = new WrappedText("One case per sequence of the steps inside, each usable more than once. With a check on the balance this finds loops that leave a gain.", 300);
                help.setForeground(UiPalette.muted());
                form.add("", help);
            }
            case MUTATE -> mutateFields(form, block, path);
        }
        return form.panel;
    }

    private static final String LIST_HELP = "Separate with commas or new lines; of several lines pasted, each is one value. null, true, [] and {} go into a JSON body as that type; in quotes they are a text. 1000..1400 step 25 is a range, long(5000) a text of that length, rounding(min, rate, unit) amounts just past a rounding edge, {{price}} * 2 + 1 a calculation (a space on both sides of + - * /).";

    /** The lists of the scenario itself: its own functions, whose flows only a test knows. */
    private ListBox.Source lists() {
        return new ListBox.Source() {
            @Override public List<String> results() { return List.of(resultNames()); }
            @Override public List<Scenario.Who> people() {
                Set<Scenario.Who> all = new LinkedHashSet<>(List.of(Scenario.Who.ME, Scenario.Who.OTHER));
                scenario.get().people().stream().filter(person -> !person.name().isBlank()).forEach(person -> all.add(Scenario.Who.of(person.name())));
                return List.copyOf(all);
            }
            @Override public ListBox.Read read(dev.nquangit.corestra.scenario.LiveList list) { throw new IllegalStateException(cannotRead()); }
            @Override public String cannotRead() { return "A scenario names its functions only. A test knows the flows behind them: read the list there."; }
        };
    }

    static final String BROKEN_NUMBERS = "0, -1, -0.01, 0.001, 1.5, 1e3, 1e999, 2147483648, 9223372036854775808, 99999999999999999999, 007, 0x10, \"1,000\", \"1 \", NaN, Infinity, -Infinity, abc, null, \"\"";
    static final String BROKEN_IDS = "00000000-0000-0000-0000-000000000000, ffffffff-ffff-ffff-ffff-ffffffffffff, 123e4567-e89b-12d3-a456-42661417400, 123e4567-e89b-12d3-a456-42661417400z, not-an-id, 0, -1, 99999999999999999999, \"1,2\", \"*\", ../1, undefined, null, \"\"";
    static final String ODD_TEXTS = "\" \", \"null\", \"undefined\", long(300), long(5000), \"a, b\", 'say \"hi\"', \"it's\", \"<b>x</b>\", \"{{7*7}}\", \"%00\", \"Tiếng Việt\", \"👍\", null, \"\"";
    static final String BROKEN_DATES = "0000-00-00, 2025-02-29, 2025-13-01, 31/12/2025, 1970-01-01, 9999-12-31, 2025-01-01T25:00:00Z, 0, -1, now, null, \"\"";
    static final String OTHER_TYPES = "null, true, false, [], {}, [1], {\"a\": 1}, 1, \"1\", \"true\"";

    /** Lists to start from, by name; the first ones are made to be changed. */
    static final Map<String, String> READY = new LinkedHashMap<>();
    static final Set<String> TO_CHANGE = Set.of("A range", "Where rounding pays", "Around a limit");
    static {
        READY.put("A range", "1000..1400 step 25"); READY.put("Where rounding pays", "rounding(1000, 25200, 0.01)"); READY.put("Around a limit", "99, 100, 101");
        READY.put("Broken numbers", BROKEN_NUMBERS); READY.put("Broken ids", BROKEN_IDS); READY.put("Odd texts", ODD_TEXTS); READY.put("Broken dates", BROKEN_DATES); READY.put("Other JSON types", OTHER_TYPES);
    }

    private void callFields(Form form, Scenario.Block block, List<Integer> path) {
        form.add("Function", used(functionNames(), block.call(), next -> {
            Scenario.Fn fn = scenario.get().function(next);
            Map<String, String> args = new LinkedHashMap<>();
            if (fn != null) fn.params().forEach(param -> args.put(param, block(path).with().getOrDefault(param, "")));
            replace(path, Scenario.Block.call(next, block(path).as(), args).withAllow(block(path).allow()).withMustAccept(block(path).mustAccept()).withEndRefused(block(path).endRefused()).withName(block(path).name()).withBlocked(block(path).blockedAfter(), block(path).blockedText()), "call.function", false);
        }));
        form.add("Person", who(block.as(), value -> replace(path, block(path).withAs(value), "call.person", false)));
        allowed(form, block, path);
        Scenario.Fn fn = scenario.get().function(block.call());
        if (fn != null) for (String param : fn.params()) {
            JComboBox<String> value = commit(expression(block.with().getOrDefault(param, ""), ScenarioScope.names(scenario.get(), path)),
                    next -> replace(path, block(path).withArgs(with(block(path).with(), param, next)), "call." + param, true));
            form.add(param, value);
            sumHint(form, value);
        }
        blocked(form, block, path);
        nameField(form, block, path);
    }

    /** After how many refused tries of one case the server must block; offered where a case makes several tries one after another. */
    private void blocked(Form form, Scenario.Block block, List<Integer> path) {
        List<Scenario.Block> around = new ArrayList<>();
        for (int depth = 1; depth < path.size(); depth++) around.add(block(path.subList(0, depth)));
        boolean tries = around.stream().anyMatch(each -> each.kind() == Scenario.Block.Kind.REPEAT) && around.stream().noneMatch(each -> each.together() || each.kind() == Scenario.Block.Kind.ORDERS);
        boolean set = block.blockedAfter() != null || block.blockedText() != null;
        if (!tries && !set) return;
        SwitchBox must = new SwitchBox("Must be blocked after refused tries", set);
        must.setToolTipText(Tooltips.text("For guessing a code, a coupon or a password. OK = the server blocked in time (429, 423, or the text below); never blocked = Check, because a server may block without saying so."));
        must.addActionListener(event -> replace(path, block(path).withBlocked(must.isSelected() ? "5" : null, null), "call.blocked", false));
        form.add("", must);
        if (block.mustAccept() && !set) {
            must.setEnabled(false);
            must.setToolTipText(Tooltips.text("This call “Must be accepted” (above), so its tries cannot be refused until it is blocked"));
        }
        if (!set) return;
        List<String> names = ScenarioScope.names(scenario.get(), path);
        form.add("Refused tries", commit(expression(Objects.requireNonNullElse(block.blockedAfter(), ""), names), next -> replace(path, block(path).withBlocked(next, block(path).blockedText()), "call.blocked.after", true)));
        form.add("Or it contains", commit(expression(Objects.requireNonNullElse(block.blockedText(), ""), names), next -> replace(path, block(path).withBlocked(block(path).blockedAfter(), next), "call.blocked.text", true)));
        WrappedText help = new WrappedText("Blocked = the answer is 429 or 423, or it contains this text (optional). An accepted try is judged by “Accepted” above. For a limit on requests that are accepted until then, such as sending an SMS, use “At most…” there.", 300);
        help.setForeground(UiPalette.muted());
        form.add("", help);
    }

    /** The name is saved on Enter or when the field is left: every place that reads the call follows it, which half a name must not do. */
    private void nameField(Form form, Scenario.Block block, List<Integer> path) {
        WrappedText means = new WrappedText("", 300);
        JTextField name = new JTextField(Objects.requireNonNullElse(block.name(), ""));
        name.setToolTipText(Tooltips.text("Optional. Tells two calls of one function apart: each keeps its own results, and the results of a test show the name."));
        Consumer<String> say = typed -> {
            String problem = typed.isBlank() ? "" : dev.nquangit.corestra.scenario.ScenarioPlanner.nameProblem(scenario.get(), block(path), typed.strip());
            means.setText(!problem.isEmpty() ? problem + ", so it is not saved" : !typed.strip().equals(Objects.requireNonNullElse(block(path).name(), "")) ? "Press Enter to use this name"
                    : dev.nquangit.corestra.scenario.ScenarioPlanner.nameMeans(scenario.get(), block(path)));
            means.setForeground(problem.isEmpty() ? UiPalette.muted() : UiPalette.Tone.WARN.foreground());
            means.setVisible(!means.getText().isEmpty());
        };
        Pending entry = pending(name, typed -> {
            String problem = typed.isBlank() ? "" : dev.nquangit.corestra.scenario.ScenarioPlanner.nameProblem(scenario.get(), block(path), typed.strip());
            if (problem.isEmpty()) actions.nameCall(path, typed.strip());
            else dev.nquangit.corestra.ui.component.Toast.warn(name, problem + ", so it was not saved"); // the card may be gone by now
            say.accept(typed);
        });
        entry.pauses = false;
        name.addActionListener(event -> entry.commit());
        name.getDocument().addDocumentListener(new Documents(() -> say.accept(name.getText())));
        form.add("Name", name);
        form.add("", means);
        say.accept(name.getText());
    }

    private enum Allowed { ANY, MUST, NONE, SOME }

    /** Whether this call has to be accepted, or how many of the calls of this block, or of all calls at the same time, may be in one case. */
    private void allowed(Form form, Scenario.Block block, List<Integer> path) {
        Allowed now = block.mustAccept() ? Allowed.MUST : block.allow() == null ? Allowed.ANY : block.allow().strip().equals("0") ? Allowed.NONE : Allowed.SOME;
        SegmentedControl<Allowed> choice = new SegmentedControl<Allowed>()
                .addSegment(Allowed.ANY, "Not judged", "Only the checks decide");
        boolean blocks = block.blockedAfter() != null || block.blockedText() != null;
        if (block.call() != null) choice.addSegment(Allowed.MUST, "Must be accepted", blocks && now != Allowed.MUST ? "Not together with “Must be blocked after refused tries” (below): turn that off first" : "For a call that prepares the case, or shows that the request works at all");
        choice.addSegment(Allowed.NONE, "Must be refused", "Accepted once = Rule broken")
                .addSegment(Allowed.SOME, "At most…", "More accepted calls than this in one case are marked to check, or broken when a value proves it");
        choice.setSelected(now);
        if (blocks && now != Allowed.MUST) choice.setSegmentEnabled(Allowed.MUST, false);
        choice.addChangeListener(value -> replace(path, block(path).withAllow(switch (value) { case ANY, MUST -> null; case NONE -> "0"; case SOME -> "1"; })
                .withMustAccept(value == Allowed.MUST).withEndRefused(value != Allowed.MUST && block(path).endRefused()), "call.allow", false));
        form.add("Accepted", choice);
        if (now == Allowed.MUST) {
            WrappedText help = new WrappedText("If it is not accepted, the case has no verdict.", 300);
            help.setForeground(UiPalette.muted());
            form.add("", help);
        }
        if (block.call() != null && (now == Allowed.NONE || now == Allowed.SOME || block.endRefused())) {
            SwitchBox ended = new SwitchBox("An ended session counts as refused", block.endRefused());
            ended.setToolTipText(Tooltips.text("For a logout or a changed password: the old session has to stop working. Corestra then does not sign in again at this call. The session must have worked earlier in the case."));
            ended.addActionListener(event -> replace(path, block(path).withEndRefused(ended.isSelected()), "call.ended", false));
            form.add("", ended);
        }
        if (now != Allowed.SOME) return;
        form.add("At most", commit(expression(block.allow(), ScenarioScope.names(scenario.get(), path)), next -> replace(path, block(path).withAllow(next.strip()), "call.allow.times", true)));
    }

    /** Says under the field why {@code {{amount}}*2} is not calculated. */
    private static void sumHint(Form form, JComboBox<String> value) {
        WrappedText hint = new WrappedText("", 300);
        hint.setForeground(UiPalette.Tone.WARN.foreground());
        Runnable show = () -> {
            String now = value.getEditor().getEditorComponent() instanceof JTextField field ? field.getText() : String.valueOf(value.getSelectedItem());
            String says = dev.nquangit.corestra.scenario.ScenarioPlanner.calculation(now);
            hint.setText(says);
            hint.setVisible(!says.isEmpty());
        };
        if (value.getEditor().getEditorComponent() instanceof JTextField field) field.getDocument().addDocumentListener(new Documents(show));
        form.add("", hint);
        show.run();
    }

    private static JLabel hint(String text) {
        JLabel hint = new JLabel(text);
        hint.setForeground(UiPalette.muted());
        hint.setToolTipText(Tooltips.text(text));
        return hint;
    }

    private void mutateFields(Form form, Scenario.Block block, List<Integer> path) {
        form.add("Function", used(functionNames(), block.mutate(), next -> replace(path, Scenario.Block.mutate(next,
                block(path).changes()).withAs(block(path).as()).withArgs(block(path).with()), "mutate.function", false)));
        form.add("Person", who(block.as(), value -> replace(path, block(path).withAs(value), "mutate.person", false)));
        Scenario.Fn fn = scenario.get().function(block.mutate());
        if (fn != null) for (String param : fn.params()) {
            JComboBox<String> value = commit(expression(block.with().getOrDefault(param, ""), ScenarioScope.names(scenario.get(), path)),
                    next -> replace(path, block(path).withArgs(with(block(path).with(), param, next)), "mutate." + param, true));
            form.add(param, value);
            sumHint(form, value);
        }
        ChipField changes = ChipField.toggle(CHANGES.stream().map(ScenarioForms::change).toList());
        changes.setValues(block.changes().stream().map(ScenarioForms::change).toList());
        changes.addChangeListener(values -> replace(path, block(path).withChanges(CHANGES.stream()
                .filter(change -> values.contains(change(change))).toList()), "mutate.changes", false));
        form.add("Changes", changes);
    }

    private JComponent ruleForm(int index) {
        Scenario.Rule rule = scenario.get().rules().get(index);
        JPanel body = column();
        if (rule.refuse() != null) {
            Form form = new Form();
            form.add("Person", who(rule.refuse(), value -> actions.rule(index, Scenario.Rule.refused(value), "rule.refuse", false)));
            if (rule.refuse() != Scenario.Who.OTHER) {
                WrappedText help = new WrappedText("The last call made as " + rule.refuse().shown() + " in a case must be refused.", 300);
                help.setForeground(UiPalette.muted());
                form.add("", help);
            }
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
            actions.rule(index, copy(terms, now.of(), now.with(), now.measure(), now.must(), now.than(), now.when(), now.fee()), "rule.terms", false);
        });
        boolean text = rule.must().text();
        if (!text) body.add(add);
        Form form = new Form();
        Set<String> params = new LinkedHashSet<>();
        for (Scenario.Term term : rule.value()) {
            Scenario.Fn function = scenario.get().function(term.call());
            if (function != null) params.addAll(function.params());
        }
        List<String> ruleNames = ScenarioScope.names(scenario.get(), List.of(scenario.get().run().size())); // a check comes after every step
        for (String param : params) {
            JComboBox<String> argument = expression(rule.with().getOrDefault(param, ""), ruleNames);
            commit(argument, value -> {
                Scenario.Rule now = rule(index);
                actions.rule(index, copy(now.value(), now.of(), with(now.with(), param, value), now.measure(), now.must(), now.than(),
                        now.when(), now.fee()), "rule.arg." + param, true);
            });
            form.add(param, argument);
        }
        if (rule.value().size() < 2) form.add("Of", who(rule.value().isEmpty() ? rule.of() : rule.person(rule.value().getFirst()), value -> { // else every value has its own
            Scenario.Rule now = rule(index);
            actions.rule(index, copy(now.value().stream().map(term -> new Scenario.Term(term.call(), term.get(), term.times(), null)).toList(), value, now.with(), now.measure(), now.must(), now.than(), now.when(), now.fee()), "rule.person", false);
        }));
        JComboBox<Scenario.Measure> measure = new JComboBox<>(Scenario.Measure.values());
        measure.setSelectedItem(rule.measure());
        measure.setRenderer(new LabelRenderer<Scenario.Measure>(value -> value == Scenario.Measure.END ? "value at the end" : "change since before the case"));
        measure.addActionListener(event -> {
            Scenario.Rule now = rule(index);
            actions.rule(index, copy(now.value(), now.of(), now.with(), (Scenario.Measure) measure.getSelectedItem(), now.must(),
                    now.than(), now.when(), now.fee()), "rule.measure", false);
        });
        if (!text) form.add("Measure", measure);
        JComboBox<Scenario.Compare> compare = new JComboBox<>(Scenario.Compare.values());
        compare.setRenderer(new LabelRenderer<Scenario.Compare>(value -> value.words));
        compare.setSelectedItem(rule.must());
        compare.addActionListener(event -> {
            Scenario.Rule now = rule(index);
            actions.rule(index, copy(now.value(), now.of(), now.with(), now.measure(), (Scenario.Compare) compare.getSelectedItem(),
                    now.than(), now.when(), now.fee()), "rule.compare", false);
        });
        form.add("Must be", compare);
        JComboBox<String> than = expression(rule.than(), text ? ruleNames : limits(ruleNames));
        commit(than, value -> {
            Scenario.Rule now = rule(index);
            actions.rule(index, copy(now.value(), now.of(), now.with(), now.measure(), now.must(), value, now.when(), now.fee()), "rule.than", true);
        });
        form.add(text ? "Texts" : "Than", than);
        if (text) form.add("", hint("Separate them with commas, for example COMPLETED, PAID. Upper and lower case are the same."));
        if (hasFee(rule)) {
            JComboBox<String> fee = expression(rule.fee(), ruleNames);
            commit(fee, value -> {
                Scenario.Rule now = rule(index);
                actions.rule(index, copy(now.value(), now.of(), now.with(), now.measure(), now.must(), now.than(), now.when(), value), "rule.fee", true);
            });
            form.add("Fee", fee);
            form.add("", hint("What may get lost between the two. Losing more is marked to check; blank = nothing."));
        }
        JComboBox<Scenario.When> when = new JComboBox<>(Scenario.When.values());
        when.setRenderer(new LabelRenderer<Scenario.When>(value -> switch (value) { case ALWAYS -> "always"; case ACCEPTED -> "only when the server accepted it"; case REFUSED -> "only when the server refused it"; }));
        when.setSelectedItem(rule.when());
        when.addActionListener(event -> {
            Scenario.Rule now = rule(index);
            actions.rule(index, copy(now.value(), now.of(), now.with(), now.measure(), now.must(), now.than(),
                    (Scenario.When) when.getSelectedItem(), now.fee()), "rule.when", false);
        });
        when.setToolTipText(Tooltips.text("Accepted: at least one call of the case went through. Refused: every call was refused. The status decides, or your answer rule for that request."));
        form.add("When", when);
        body.add(form.panel);
        return body;
    }

    private JComponent termRow(int ruleIndex, Scenario.Rule rule, int termIndex) {
        Scenario.Term term = rule.value().get(termIndex);
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 3));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.add(used(resultNames(), term.call().isBlank() ? "" : term.call() + "." + term.get(), value -> {
            int dot = value.indexOf('.');
            if (dot < 1) return;
            replaceTerm(ruleIndex, termIndex, new Scenario.Term(value.substring(0, dot), value.substring(dot + 1),
                    rule(ruleIndex).value().get(termIndex).times(), rule(ruleIndex).value().get(termIndex).of()), false);
        }));
        if (rule.value().size() > 1) {
            row.add(new JLabel("of"));
            row.add(who(rule.person(term), value -> {
                Scenario.Term now = rule(ruleIndex).value().get(termIndex);
                replaceTerm(ruleIndex, termIndex, new Scenario.Term(now.call(), now.get(), now.times(), value), false);
            }));
        }
        if (!rule.must().text()) row.add(new JLabel("times"));
        JTextField times = text(term.times(), value -> {
            Scenario.Term now = rule(ruleIndex).value().get(termIndex);
            replaceTerm(ruleIndex, termIndex, new Scenario.Term(now.call(), now.get(), value, now.of()), true);
        }, "Times (blank = 1)");
        times.setColumns(7);
        if (!rule.must().text() || !term.times().isBlank()) row.add(times);
        JButton remove = StyledButton.ghost("×");
        remove.setToolTipText(Tooltips.text("Remove term"));
        remove.addActionListener(event -> {
            Scenario.Rule now = rule(ruleIndex);
            List<Scenario.Term> terms = new ArrayList<>(now.value());
            terms.remove(termIndex);
            actions.rule(ruleIndex, copy(terms, now.of(), now.with(), now.measure(), now.must(), now.than(), now.when(), now.fee()), "rule.terms", false);
        });
        if (rule.value().size() > 1) row.add(remove);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
        return row;
    }

    private void replaceTerm(int ruleIndex, int termIndex, Scenario.Term term, boolean typing) {
        Scenario.Rule rule = rule(ruleIndex);
        List<Scenario.Term> terms = new ArrayList<>(rule.value());
        terms.set(termIndex, term);
        actions.rule(ruleIndex, copy(terms, rule.of(), rule.with(), rule.measure(), rule.must(), rule.than(), rule.when(), rule.fee()),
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
        SwitchBox optional = new SwitchBox("A test may leave it out; the rules that need it are then not checked", current != null && current.optional());
        Form form = new Form();
        form.add("Name", name);
        form.add("Parameters", params);
        form.add("Returns", returns);
        form.add("About", about);
        form.add("Optional", optional);
        focusWhenShown(name);
        while (FormDialogs.showForm(parent, form.panel, current == null ? "Add function" : "Edit function", "scenario.function")) {
            String nextName = name.getText().strip();
            if (nextName.isBlank() || scenario.get().functions().stream().anyMatch(fn -> fn != current && fn.name().equals(nextName))) {
                MessageDialogs.showMessageDialog(parent, nextName.isBlank() ? "Give the function a name." : "That function name is already used.",
                        "Function", javax.swing.JOptionPane.WARNING_MESSAGE);
                continue;
            }
            Scenario.Fn next = new Scenario.Fn(nextName, names(params.getText()), names(returns.getText()), about.getText().strip(), optional.isSelected());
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

    private void editPerson(Scenario.Person current) {
        JTextField name = new JTextField(current == null ? "" : current.name(), 24);
        JTextField about = new JTextField(current == null ? "" : current.about(), 24);
        Form form = new Form();
        form.add("Name", name);
        form.add("About", about);
        focusWhenShown(name);
        while (FormDialogs.showForm(parent, form.panel, current == null ? "Add person" : "Edit person", "scenario.person")) {
            Scenario.Person next = new Scenario.Person(name.getText().strip(), about.getText().strip());
            String problem = personProblem(current, next.name());
            if (!problem.isEmpty()) {
                MessageDialogs.showMessageDialog(parent, problem, "Person", javax.swing.JOptionPane.WARNING_MESSAGE);
                continue;
            }
            if (current == null) {
                List<Scenario.Person> people = new ArrayList<>(scenario.get().people());
                people.add(next);
                actions.scenario(scenario.get().withPeople(people), "people", false);
            } else actions.renamePerson(current.name(), next);
            return;
        }
    }

    /** Blank, or why the person cannot have this name; {@code current} null = a new one. */
    String personProblem(Scenario.Person current, String name) {
        if (name.isBlank()) return "Give the person a name.";
        if (name.equalsIgnoreCase("me") || name.equalsIgnoreCase("other")) return "“" + name + "” is taken: every scenario has me and the other person.";
        return scenario.get().people().stream().anyMatch(each -> each != current && each.name().equals(name)) ? "Another person already has that name." : "";
    }

    private void editInput(Scenario.Input current, int index) {
        JTextField name = new JTextField(current == null ? "" : current.name(), 24);
        ListBox list = current == null || TestsPage.isList(scenario.get(), current.name()) ? new ListBox(current == null ? "" : current.value(), lists(), () -> 1) : null;
        ValuesField one = new ValuesField(current == null ? "" : current.value(), 24, false);
        WrappedText many = new WrappedText((list == null ? "One value." : "One value, or a list for “For each value”.") + " Empty = each test fills it in", 300);
        many.setForeground(UiPalette.muted());
        JTextField about = new JTextField(current == null ? "" : current.about(), 24);
        Form form = new Form();
        form.add("Name", name);
        form.add("Default", list == null ? one : list);
        form.add("", many);
        form.add("About", about);
        focusWhenShown(name);
        while (FormDialogs.showForm(parent, form.panel, current == null ? "Add input" : "Edit input", "scenario.input")) {
            String nextName = name.getText().strip();
            if (nextName.isBlank() || scenario.get().inputs().stream().anyMatch(input -> input != current && input.name().equals(nextName))) {
                MessageDialogs.showMessageDialog(parent, nextName.isBlank() ? "Give the input a name." : "That input name is already used.",
                        "Input", javax.swing.JOptionPane.WARNING_MESSAGE);
                continue;
            }
            if (list != null && list.reading()) { MessageDialogs.showMessageDialog(parent, list.problem(), "Input", javax.swing.JOptionPane.WARNING_MESSAGE); continue; }
            List<Scenario.Input> inputs = new ArrayList<>(scenario.get().inputs());
            Scenario.Input next = new Scenario.Input(nextName, list == null ? one.getText() : list.getText(), about.getText());
            if (current == null) inputs.add(next); else inputs.set(index, next);
            actions.scenario(scenario.get().withInputs(inputs), "inputs", false);
            return;
        }
    }

    /**
     * The choices with the one in use selected. One that was removed from the scenario stays the selected one and says so:
     * a combo that fell back to its first item would name something the scenario does not use.
     */
    private static JComboBox<String> used(String[] choices, String current, Consumer<String> pick) {
        JComboBox<String> box = new JComboBox<>(choices);
        String gone = List.of(choices).contains(current) || current.isBlank() ? null : current + " (removed)";
        if (gone != null) {
            box.insertItemAt(gone, 0);
            box.putClientProperty("JComponent.outline", "error");
            box.setToolTipText(Tooltips.text("“" + current + "” is no longer in this scenario. Choose another one, or add it again under Functions."));
        }
        box.setSelectedItem(gone != null ? gone : current);
        if (current.isBlank()) box.setSelectedIndex(-1);
        box.addActionListener(event -> {
            if (box.getSelectedItem() instanceof String next && !next.equals(gone)) pick.accept(next);
        });
        return box;
    }

    private String[] functionNames() { return scenario.get().functions().stream().map(Scenario.Fn::name).toArray(String[]::new); }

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
        return area(new JTextArea(value == null ? "" : value, 2, 20), save);
    }

    private JTextArea area(JTextArea area, Consumer<String> save) {
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        pending(area, save);
        return area;
    }

    private static List<String> limits(List<String> names) {
        List<String> all = new ArrayList<>(List.of("0", Scenario.Rule.NORMAL));
        all.addAll(names);
        return all;
    }

    private static JComboBox<String> expression(String value, List<String> choices) {
        Set<String> all = new LinkedHashSet<>(choices);
        if (value != null && !value.isBlank()) all.add(value);
        JComboBox<String> combo = new JComboBox<>(all.toArray(String[]::new));
        combo.setEditable(true);
        combo.setSelectedItem(value);
        return combo;
    }

    private JComboBox<String> commit(JComboBox<String> combo, Consumer<String> save) {
        if (combo.getEditor().getEditorComponent() instanceof JTextField field) {
            Pending entry = pending(field, save);
            combo.addActionListener(event -> entry.commit());
        }
        return combo;
    }

    /** Me, the other person and the scenario's own people: segments while they are few and short, else a list. One the scenario no longer has stays the selected one and says so. */
    private JComponent who(Scenario.Who chosen, Consumer<Scenario.Who> pick) {
        Scenario.Who selected = chosen == null ? Scenario.Who.ME : chosen;
        Set<Scenario.Who> all = new LinkedHashSet<>(List.of(Scenario.Who.ME, Scenario.Who.OTHER));
        Map<Scenario.Who, String> about = new LinkedHashMap<>();
        for (Scenario.Person person : scenario.get().people()) if (!person.name().isBlank()) { all.add(Scenario.Who.of(person.name())); about.put(Scenario.Who.of(person.name()), person.about()); }
        boolean gone = all.add(selected);
        java.util.function.Function<Scenario.Who, String> label = who -> who == Scenario.Who.ME ? "Me" : who == Scenario.Who.OTHER ? "Other" : who.name();
        if (!gone && all.size() <= 4 && all.stream().mapToInt(who -> who.name().length()).sum() <= 30) {
            SegmentedControl<Scenario.Who> segments = new SegmentedControl<>();
            for (Scenario.Who who : all) segments.addSegment(who, label.apply(who), about.getOrDefault(who, "").isBlank() ? "Send as " + who.shown() : about.get(who));
            segments.setSelected(selected);
            segments.addChangeListener(pick);
            return segments;
        }
        JComboBox<Scenario.Who> box = new JComboBox<>(all.toArray(Scenario.Who[]::new));
        box.setRenderer(new LabelRenderer<Scenario.Who>(who -> label.apply(who) + (gone && who == selected ? " (removed)" : "")));
        box.setSelectedItem(selected);
        if (gone) {
            box.putClientProperty("JComponent.outline", "error");
            box.setToolTipText(Tooltips.text("“" + selected + "” is no longer in this scenario. Choose somebody else, or add that name again under People."));
        }
        box.addActionListener(event -> { if (box.getSelectedItem() instanceof Scenario.Who who) pick.accept(who); });
        return box;
    }

    private static JPanel column() {
        JPanel column = new JPanel() {
            @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
        };
        column.setOpaque(false);
        column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
        return column;
    }

    private static List<String> names(String commaList) {
        return java.util.Arrays.stream(commaList.split(",")).map(String::strip).filter(value -> !value.isEmpty()).distinct().toList();
    }

    private static Scenario.Rule copy(List<Scenario.Term> terms, Scenario.Who who,
                                      Map<String, String> args, Scenario.Measure measure, Scenario.Compare compare,
                                      String than, Scenario.When when, String fee) {
        if (terms.size() == 1 && terms.getFirst().of() != null) { // one value: its person is the one of the rule again
            Scenario.Term only = terms.getFirst();
            who = only.of();
            terms = List.of(new Scenario.Term(only.call(), only.get(), only.times()));
        }
        Scenario.Rule next = new Scenario.Rule(terms, who, args, measure, compare, than, when, null, fee);
        // A fee that no longer counts goes with its field, or it could not be found again.
        return fee.isBlank() || hasFee(next) ? next : new Scenario.Rule(terms, who, args, measure, compare, than, when, null);
    }
    private static boolean hasFee(Scenario.Rule rule) { return rule.twoPeople() && rule.must() == Scenario.Compare.AT_MOST; }

    static String change(Scenario.Change change) {
        return switch (change) {
            case SKIP -> "Skip";
            case REPEAT -> "Repeat";
            case AGAIN_LATER -> "Again later";
            case SWAP -> "Swap";
            case BORROW -> "Borrow";
            case OTHER_PERSON -> "Other person";
        };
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

    static final class Form {
        final JPanel panel = new JPanel(new dev.nquangit.corestra.ui.component.ShrinkingGridBagLayout()) {
            // The page is a BoxLayout: without a limit it stretches the form over the free height.
            @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
        };
        private int row;
        Form() { panel.setAlignmentX(Component.LEFT_ALIGNMENT); panel.setOpaque(false); }
        void add(String label, Component field) {
            field.setName("field:" + label); // finds the focused field again after a rebuild
            GridBagConstraints left = new GridBagConstraints();
            left.gridx = 0; left.gridy = row; left.anchor = GridBagConstraints.NORTHWEST;
            left.insets = new Insets(3, 0, 3, 8);
            panel.add(new JLabel(label), left);
            GridBagConstraints right = new GridBagConstraints();
            right.gridx = 1; right.gridy = row++; right.weightx = 1; right.fill = field instanceof SegmentedControl ? GridBagConstraints.NONE : GridBagConstraints.HORIZONTAL;
            right.anchor = GridBagConstraints.NORTHWEST; right.insets = new Insets(3, 0, 3, 0);
            panel.add(field, right);
        }
    }
}
