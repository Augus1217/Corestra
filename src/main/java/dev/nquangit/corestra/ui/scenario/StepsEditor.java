package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.flow.control.StepConditionOperator;
import dev.nquangit.corestra.scenario.FunctionSlots;
import dev.nquangit.corestra.scenario.FunctionSteps;
import dev.nquangit.corestra.scenario.FunctionSteps.Kind;
import dev.nquangit.corestra.scenario.FunctionSteps.Step;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.StepsPlan;
import dev.nquangit.corestra.ui.component.ChipField;
import dev.nquangit.corestra.ui.component.ChooserPopup;
import dev.nquangit.corestra.ui.component.EnumLabels;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.MenuGroup;
import dev.nquangit.corestra.ui.component.NumberField;
import dev.nquangit.corestra.ui.component.SegmentedControl;
import dev.nquangit.corestra.ui.component.ShrinkingGridBagLayout;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.ThemeBorder;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.UndoSlot;
import dev.nquangit.corestra.ui.component.WrapLayout;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Edits a function that is made of calls of other functions: what it takes, its steps as cards, its clean-up, and what it gives back. */
final class StepsEditor {
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_-]*");

    /** @param failed why {@code current} could not be stored a moment ago; blank = it was not tried */
    static Optional<ProjectFunction> show(Component parent, ProjectFunction current, List<ProjectFunction> known, String failed, String note, TryOnce.Source trial) {
        StepsEditor editor = new StepsEditor(current, known, trial);
        if (!note.isBlank()) { editor.callers.setText(note); editor.callers.setForeground(UiPalette.muted()); editor.callers.setVisible(true); }
        if (!failed.isBlank()) { editor.fail(List.of(failed)); FormDialogs.markChanged(editor.panel); } // closing it would lose what was typed
        while (FormDialogs.showForm(parent, editor.panel, !failed.isBlank() ? "Function not stored" : editor.stored == null ? "New function made of steps" : "Edit function", "scenario.stepsFunction", "Save function")) {
            if (!editor.ready()) continue;
            editor.close();
            return Optional.of(editor.value());
        }
        editor.close();
        return Optional.empty();
    }

    /** One step, with the steps inside it; {@code step} itself holds none. */
    static final class Node {
        Step step; final List<Node> inside = new ArrayList<>();
        /** A name, and a number of rounds, that were typed but cannot be taken over, and why; null = none. They stay on screen until they are right. */
        String typedName, badName, typedRounds, badRounds;
        Node(Step step) { this.step = step.steps(List.of()); step.steps().forEach(each -> inside.add(new Node(each))); }
    }
    private static final class Result { String name, text; Result(String name, String text) { this.name = name; this.text = text; } }

    final JPanel panel = new JPanel(new BorderLayout(0, 7));
    final JTextField name = new JTextField(28);
    final ChipField takes = ChipField.free("Name of a value, e.g. amount").validator(value -> NAME.matcher(value).matches() ? null : "Use letters, digits, _ and -");
    final WrappedText problem = new WrappedText(" ", 600), callers = new WrappedText("", 420);
    private final FitWidthPanel page = new FitWidthPanel();
    private final JPanel cards = column(), limits = column();
    private final JSpinner requests, seconds;
    private final WrappedText most = new WrappedText("", 600);
    private final List<ProjectFunction> known;
    private final ProjectFunction stored;
    private final String id;
    private final StepsPlan plan;
    private final List<ScenariosPanel.Person> people;
    private final TryOnce.Source trial;
    final TryOnce once;
    final List<Node> run = new ArrayList<>(), always = new ArrayList<>();
    private final List<Result> gives = new ArrayList<>();
    final Map<Node, Card> shown = new IdentityHashMap<>();
    private final Map<Node, Step> built = new IdentityHashMap<>();
    private final List<Node> order = new ArrayList<>();
    private final UndoSlot undo = new UndoSlot();
    Node open;
    /** A name typed and not taken over yet: every text that reads the call follows it, which half a name must not do. */
    private Runnable typing = () -> { };
    private JTextField typingIn;
    /** What was removed last and can come back: a new name of a call has to reach it too. */
    private Node removed; private Result removedResult;
    private final JPanel results = column();
    /** Save or Try once said what is missing; from then on it is kept up to date. */
    private boolean told;

    StepsEditor(ProjectFunction current, List<ProjectFunction> known, TryOnce.Source trial) {
        this.known = List.copyOf(known); this.trial = trial; plan = trial.runner().get().made();
        id = current == null ? UUID.randomUUID().toString() : current.id();
        stored = current == null ? null : known.stream().filter(each -> each.id().equals(current.id())).findFirst().orElse(null);
        people = ScenariosPanel.choices(trial.people(), "Whoever calls it");
        FunctionSteps steps = current == null ? new FunctionSteps(List.of(), List.of()) : current.steps();
        requests = spinner(steps.maxRequests(), FunctionSteps.MOST_REQUESTS); seconds = spinner(steps.maxSeconds(), FunctionSteps.MOST_SECONDS);
        steps.run().forEach(step -> run.add(new Node(step))); steps.always().forEach(step -> always.add(new Node(step)));
        if (current != null) { name.setText(current.name()); takes.setValues(List.copyOf(current.params().keySet())); current.returns().forEach((result, slot) -> gives.add(new Result(result, slot.selector()))); }
        once = new TryOnce(trial, () -> ready() ? value() : null, () -> id, () -> name.getText().strip());

        JPanel head = new JPanel(new ShrinkingGridBagLayout());
        head(head, 0, "Name", name);
        head(head, 1, "Takes", takes);
        takes.input().putClientProperty("JTextField.placeholderText", "amount, then Enter"); takes.input().setColumns(14);
        callers.setForeground(UiPalette.Tone.WARN.foreground()); callers.setVisible(false);
        head(head, 2, "", callers);
        listen(name, () -> edited(false));
        takes.addChangeListener(values -> { rebuild(); edited(true); });
        panel.add(head, BorderLayout.NORTH);

        JPanel all = column();
        all.add(cards);
        all.add(limits());
        all.add(section("Try once", ""));
        once.clear(null);
        JPanel body = new JPanel(new BorderLayout(0, 4));
        body.setBorder(BorderFactory.createEmptyBorder(2, 0, 8, 0)); body.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel answer = new JPanel(new BorderLayout());
        FontMetrics text = name.getFontMetrics(name.getFont());
        JScrollPane sent = new JScrollPane(once.sent.list);
        sent.setPreferredSize(new Dimension(200, text.getHeight() * 6)); once.sent.messages.setPreferredSize(new Dimension(200, text.getHeight() * 14));
        answer.add(sent, BorderLayout.NORTH); answer.add(once.sent.messages, BorderLayout.CENTER); answer.setVisible(false);
        once.finished = () -> { answer.setVisible(once.sent.list.getModel().getSize() > 0); page.revalidate(); SwingUtilities.invokeLater(() -> once.result.scrollRectToVisible(new Rectangle(0, 0, 1, once.result.getHeight() + text.getHeight() * 8))); };
        body.add(once.arguments, BorderLayout.NORTH); body.add(once.result, BorderLayout.CENTER); body.add(answer, BorderLayout.SOUTH);
        all.add(FormDialogs.pickOnly(body)); // values to try are no edit of the function
        page.setLayout(new BorderLayout());
        page.setBorder(BorderFactory.createEmptyBorder(0, 8, 8, 8));
        page.add(all, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(page);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.setPreferredSize(new Dimension(Math.max(680, text.charWidth('n') * 104), text.getHeight() * 28));
        panel.add(scroll, BorderLayout.CENTER);
        problem.setForeground(UiPalette.Tone.BAD.foreground());
        panel.add(problem, BorderLayout.SOUTH);
        FormDialogs.startAt(panel, name);
        panel.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK), "steps.undo");
        panel.getActionMap().put("steps.undo", new javax.swing.AbstractAction() { @Override public void actionPerformed(ActionEvent event) { if (undo.available()) undo.run(); } });
        rebuild();
        refresh(true);
    }

    void close() { once.close(); undo.clear(); }

    // --- what is edited -----------------------------------------------------------------------------------------------

    ProjectFunction value() {
        built.clear();
        Map<String, String> returns = new LinkedHashMap<>();
        gives.forEach(result -> returns.put(result.name, result.text));
        return new ProjectFunction(id, name.getText().strip(), takes.getValues(), returns, new FunctionSteps(build(run), build(always), number(requests, FunctionSteps.REQUESTS), number(seconds, FunctionSteps.SECONDS)));
    }
    private List<Step> build(List<Node> nodes) { return nodes.stream().map(node -> { Step step = node.step.steps(build(node.inside)); built.put(node, step); return step; }).toList(); }
    private static int number(JSpinner spinner, int otherwise) { try { return NumberField.read(spinner).intValue(); } catch (java.text.ParseException typing) { return otherwise; } }

    /** Whether it can be stored or tried; says what is missing when it cannot. */
    boolean ready() {
        typing.run();
        List<String> wrong = problems(value());
        told = true;
        fail(wrong);
        if (!wrong.isEmpty()) showWrong(wrong.getFirst());
        return wrong.isEmpty();
    }
    /** Opens the step the first problem is about. */
    private void showWrong(String first) {
        Node at = order.stream().filter(node -> first.equals(node.badName) || first.equals(node.badRounds)).findFirst().orElseGet(() -> order.stream().filter(node -> {
            String name = StepsPlan.name(node.step); return first.startsWith(name + ":") || first.startsWith(name + ",") || first.startsWith(name + " ") || first.contains(" " + name + " ") || first.endsWith(" " + name) || first.startsWith("“" + node.step.name() + "” is used twice");
        }).findFirst().orElse(null));
        if (at == null || at == open) return;
        open = at; FormDialogs.keepUnchanged(panel, this::rebuild); focusCard(at);
    }

    private List<String> problems(ProjectFunction now) {
        List<String> wrong = new ArrayList<>();
        String typed = now.name();
        if (typed.isEmpty()) wrong.add("Give the function a name");
        else if ((stored == null || !typed.equals(stored.name())) && known.stream().anyMatch(each -> each.name().equals(typed) && !each.id().equals(id)))
            wrong.add("Another function is named “" + typed + "”. Requests in Repeater or Intruder call a function by its name, so each needs its own");
        if (!takes.input().getText().isBlank()) wrong.add("Press Enter to add “" + takes.input().getText().strip() + "” to what it takes");
        name.putClientProperty("JComponent.outline", told && !wrong.isEmpty() ? "error" : null);
        for (Node node : order) { if (node.badName != null) wrong.add(node.badName); if (node.badRounds != null) wrong.add(node.badRounds); }
        for (JSpinner each : List.of(requests, seconds)) if (number(each, -1) < 0) wrong.add(NumberField.problem(each, each == requests ? "Requests" : "Seconds"));
        Set<String> names = new java.util.HashSet<>();
        for (Result result : gives) if (!names.add(result.name)) wrong.add("Two results are named “" + result.name + "”");
        wrong.addAll(plan.problems(now));
        return wrong;
    }
    private void fail(List<String> wrong) {
        int shown = 3;
        problem.setText(wrong.isEmpty() ? " " : wrong.stream().limit(shown).collect(Collectors.joining("\n")) + (wrong.size() > shown ? "\nand " + (wrong.size() - shown) + " more" : ""));
        panel.revalidate();
    }

    /** @param reads the values that can be read have changed */
    private void edited(boolean reads) { FormDialogs.markChanged(panel); refresh(reads); }

    /** Everything that is said about the function; the fields stay as they are. */
    private void refresh(boolean reads) {
        ProjectFunction now = value(); Step deciding = plan.deciding(now);
        shown.forEach((node, card) -> card.say(built.get(node) == deciding));
        long sends = plan.sends(now, step -> true), waits = plan.waits(now);
        most.setText(sends == 0 ? "" : "One call sends at most " + sends + (sends == 1 ? " request" : " requests") + (waits == 0 ? "" : " and waits up to " + waits + " s") + ".");
        if (stored != null) {
            Set<String> needed = new LinkedHashSet<>(takes.getValues()); needed.removeAll(stored.params().keySet());
            String says = FunctionDialog.callers(stored, now, List.copyOf(needed), known);
            List<String> steps = now.params().keySet().equals(stored.params().keySet()) && now.returns().keySet().containsAll(stored.returns().keySet()) ? List.of()
                    : known.stream().filter(each -> each.ofSteps() && plan.calls(each, id)).map(ProjectFunction::name).toList();
            if (!steps.isEmpty()) says = (says.isEmpty() ? "" : says + "\n") + "It is called by " + String.join(", ", steps) + ": look there too.";
            if (!says.equals(callers.getText())) { callers.setForeground(UiPalette.Tone.WARN.foreground()); callers.setText(says); callers.setVisible(!says.isEmpty()); panel.revalidate(); }
        }
        if (told) fail(problems(now));
        if (reads) {
            Map<String, ArgumentField> fields = new LinkedHashMap<>();
            for (String param : now.params().keySet()) fields.put(param, new ArgumentField(param, once.fields.containsKey(param) ? once.fields.get(param).getText() : "", null, 12));
            if (!fields.keySet().equals(once.fields.keySet()) || once.arguments.getComponentCount() == 0) once.show(fields);
        }
        if (!once.trying() && !once.tried()) once.clear(now);
    }

    /** What can be read before a step, at the end of a list of steps, or with null at the end: what the function takes, the value of a loop around it, and what calls before it gave. */
    List<String> names(Object at) {
        Set<String> names = new LinkedHashSet<>(takes.getValues()), answers = new LinkedHashSet<>();
        if (!walk(run, at, names, answers)) walk(always, at, names, answers);
        names.addAll(answers);
        return names.stream().map(each -> "{{" + each + "}}").toList();
    }
    private boolean walk(List<Node> nodes, Object at, Set<String> names, Set<String> answers) {
        for (Node node : nodes) {
            if (node == at) return true;
            Step step = node.step; boolean item = step.kind() == Kind.EACH && !step.item().isBlank() && names.add(step.item());
            if (walk(node.inside, at, names, answers)) return true;
            if (item) names.remove(step.item());
            if (step.kind() != Kind.CALL) continue;
            function(step).ifPresent(called -> called.returns().keySet().forEach(result -> names.add(step.name() + "." + result)));
            answers.add(step.name() + "." + FunctionSteps.ANSWER); answers.add(step.name() + "." + FunctionSteps.STATUS);
        }
        return nodes == at;
    }
    private Optional<ProjectFunction> function(Step step) { return known.stream().filter(each -> each.id().equals(step.call())).findFirst(); }
    private boolean taken(String name, Node but) { return takes.getValues().contains(name) || order.stream().anyMatch(node -> node != but && name.equals(node.step.kind() == Kind.CALL ? node.step.name() : node.step.kind() == Kind.EACH ? node.step.item() : null)); }
    private String free(String wanted) {
        String base = wanted.strip().replaceAll("[^A-Za-z0-9_-]+", "_").replaceAll("^[^A-Za-z_]+|_+$", ""); if (base.isEmpty()) base = "call";
        String free = base; for (int i = 2; taken(free, null); i++) free = base + i;
        return free;
    }

    /** Gives a call or the value of a loop another name, in every text that reads it. */
    private void rename(Node node, String to) {
        String from = node.step.kind() == Kind.CALL ? node.step.name() : node.step.item();
        node.badName = to.equals(from) ? null : to.isEmpty() ? "Give the step a name" : !NAME.matcher(to).matches() ? "“" + to + "” cannot be a name: use letters, digits, _ and -" : taken(to, node) ? "“" + to + "” is used twice. Give one of them another name" : null;
        node.typedName = node.badName == null ? null : to;
        if (typingIn != null) typingIn.putClientProperty("JComponent.outline", node.badName == null ? null : "error");
        if (to.equals(from) || node.badName != null) { edited(false); return; }
        boolean call = node.step.kind() == Kind.CALL;
        node.step = node.step.kind() == Kind.CALL ? node.step.named(to) : node.step.each(node.step.each(), to);
        if (!from.isEmpty()) {
            UnaryOperator<String> follow = follow(call, from, to);
            order.forEach(each -> each.step = texts(each.step, follow)); if (removed != null) all(removed).forEach(each -> each.step = texts(each.step, follow));
            gives.forEach(result -> result.text = follow.apply(result.text)); if (removedResult != null) removedResult.text = follow.apply(removedResult.text);
        }
        if (call || node.step.until().isEmpty()) results(); else rebuild(); // the form stays as it is: a click into its next field must arrive there
        edited(false);
    }
    private static UnaryOperator<String> follow(boolean call, String from, String to) {
        Pattern reads = Pattern.compile("(\\{\\{\\s*)" + Pattern.quote(from) + (call ? "(\\.)" : "(\\s*[|}])"));
        return text -> reads.matcher(text).replaceAll("$1" + Matcher.quoteReplacement(to) + "$2");
    }
    private static Step texts(Step step, UnaryOperator<String> follow) {
        UnaryOperator<List<FunctionSteps.Test>> tests = list -> list.stream().map(test -> new FunctionSteps.Test(follow.apply(test.value()), test.is(), follow.apply(test.than()))).toList();
        Map<String, String> with = new LinkedHashMap<>(); step.with().forEach((param, text) -> with.put(param, follow.apply(text)));
        return step.with(with).each(follow.apply(step.each()), step.item()).waiting(follow.apply(step.seconds())).onlyIf(tests.apply(step.onlyIf()), step.any(), step.stop()).until(tests.apply(step.until()), step.untilAny());
    }
    private static java.util.stream.Stream<Node> all(Node node) { return java.util.stream.Stream.concat(java.util.stream.Stream.of(node), node.inside.stream().flatMap(StepsEditor::all)); }

    // --- on screen ----------------------------------------------------------------------------------------------------

    /** Builds the cards and the results again; the field or the card that had the focus gets it back. */
    private void rebuild() {
        typing.run(); // no button may drop a name that is still being typed
        String field = focused(cards);
        cards.removeAll(); shown.clear(); order.clear(); typing = () -> { }; typingIn = null;
        cards.add(section("Steps", "From top to bottom. A call that is not accepted ends the function"));
        list(run, cards, "", run);
        cards.add(section("Always at the end", "Clean-up: also after a step above was refused. After Stop it is offered"));
        list(always, cards, "", always);
        cards.add(section("Gives back", ""));
        cards.add(results); results();
        cards.revalidate(); cards.repaint();
        focus(cards, field);
        refreshCards();
    }
    private void results() {
        String field = focused(results);
        results.removeAll();
        gives.forEach(result -> results.add(row(result)));
        StyledButton more = StyledButton.neutral("+ Result");
        more.setName("field:result"); more.addActionListener(event -> { typing.run(); addResult(named(results, "field:result")); });
        results.add(flow(more));
        results.revalidate(); results.repaint();
        focus(results, field);
    }
    /** The name of the field in this part that has the focus, or null; {@link #focus} gives it back to the new one. */
    private static String focused(JComponent part) {
        Component focus = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        if (focus != null && SwingUtilities.isDescendingFrom(focus, part)) for (Component at = focus; at != part; at = at.getParent()) if (at.getName() != null && at.getName().startsWith("field:")) return at.getName();
        return null;
    }
    private static void focus(JComponent part, String field) {
        Component again = field == null ? null : named(part, field); if (again == null) return;
        SwingUtilities.invokeLater(() -> (again instanceof JSpinner spinner && spinner.getEditor() instanceof JSpinner.DefaultEditor editor ? editor.getTextField() : again).requestFocusInWindow());
    }
    private void refreshCards() { ProjectFunction now = value(); Step deciding = plan.deciding(now); shown.forEach((node, card) -> card.say(built.get(node) == deciding)); }

    private void list(List<Node> nodes, JPanel into, String number, List<Node> owner) {
        for (int i = 0; i < nodes.size(); i++) {
            Node node = nodes.get(i); String its = number + (i + 1);
            order.add(node);
            Card card = new Card(node, nodes, its); shown.put(node, card);
            into.add(card); into.add(gap(6));
            if (node.step.kind() != Kind.EACH && node.step.kind() != Kind.REPEAT) continue;
            JPanel inside = column();
            inside.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createEmptyBorder(0, 14, 0, 0), BorderFactory.createCompoundBorder(new ThemeBorder(0, 2, 0, 0, UiPalette::line), BorderFactory.createEmptyBorder(0, 12, 0, 0))));
            list(node.inside, inside, its + ".", owner);
            into.add(inside); into.add(gap(6));
        }
        StyledButton add = StyledButton.neutral(owner == always && number.isEmpty() ? "+ Add clean-up" : "+ Add step");
        add.setName("field:add " + (owner == always ? "always " : "") + number);
        add.addActionListener(event -> chooseStep(add, nodes));
        into.add(flow(add));
    }

    /** Shows the form of this step, or folds it. */
    void open(Node node) {
        typing.run();
        open = node == open ? null : node;
        FormDialogs.keepUnchanged(panel, this::rebuild);
        focusCard(node);
    }
    private void focusCard(Node node) {
        SwingUtilities.invokeLater(() -> {
            Card card = shown.get(node); if (card == null) return;
            card.requestFocusInWindow(); card.scrollRectToVisible(new Rectangle(0, 0, 1, card.getHeight()));
        });
    }

    private void chooseStep(Component anchor, List<Node> into) {
        List<MenuGroup.Entry> items = new ArrayList<>();
        entry(items, MenuGroup.CREATE, "Call a function…", () -> chooseFunction(anchor, called -> add(into, new Node(fill(Step.call(called.id(), free(called.name()), Map.of()), called, names(into))))));
        entry(items, MenuGroup.EDIT, "For each…", () -> add(into, new Node(Step.each("", free("item"), FunctionSteps.ROUNDS, List.of()))));
        entry(items, MenuGroup.EDIT, "Repeat until…", () -> add(into, new Node(Step.repeat(List.of(), FunctionSteps.ROUNDS, "2", List.of()))));
        entry(items, MenuGroup.EDIT, "Wait…", () -> add(into, new Node(Step.wait("2"))));
        MenuGroup.popup(items).show(anchor, 0, anchor.getHeight());
    }

    void add(List<Node> into, Node node) { typing.run(); into.add(node); open = node; rebuild(); edited(false); focusCard(node); }

    private void chooseFunction(Component anchor, Consumer<ProjectFunction> pick) {
        List<ChooserPopup.Option> options = new ArrayList<>();
        for (ProjectFunction each : known) if (!each.id().equals(id)) {
            boolean round = each.ofSteps() && plan.calls(each, id);
            options.add(new ChooserPopup.Option(ScenariosPanel.signature(each), round ? "It calls this function" : each.ofSteps() ? "made of steps" : "", false, false, round ? null : () -> pick.accept(each)));
        }
        if (options.isEmpty()) Toast.info(anchor, "There is no other function yet. Make one from a flow first");
        else ChooserPopup.show(anchor, "Call a function", "Its results can be used by the steps after it", options);
    }
    /** A parameter for which one value of the same name is there gets it; the user sees it and can change it. */
    private static Step fill(Step step, ProjectFunction called, List<String> names) {
        Map<String, String> with = new LinkedHashMap<>(step.with()); with.keySet().retainAll(called.params().keySet());
        for (String param : called.params().keySet()) if (!with.containsKey(param))
            names.stream().filter(each -> each.equals("{{" + param + "}}")).findFirst().or(() -> names.stream().filter(each -> each.endsWith("." + param + "}}")).reduce((first, second) -> second)).ifPresent(value -> with.put(param, value));
        return step.with(with);
    }

    final class Card extends JPanel {
        final Node node; final List<Node> list; final JLabel title = new JLabel(), detail = new JLabel();

        Card(Node node, List<Node> list, String number) {
            super(new BorderLayout());
            this.node = node; this.list = list;
            setOpaque(false); setFocusable(true); setAlignmentX(Component.LEFT_ALIGNMENT); setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 5));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            title.setFont(title.getFont().deriveFont(Font.BOLD)); detail.setForeground(UiPalette.muted());
            JLabel at = new JLabel(number); at.setForeground(UiPalette.muted()); at.setVerticalAlignment(JLabel.TOP);
            JPanel text = new JPanel(new BorderLayout()); text.setOpaque(false); text.add(title, BorderLayout.CENTER); text.add(detail, BorderLayout.SOUTH);
            StyledButton more = StyledButton.ghost("⋯");
            more.setFocusable(false); more.setToolTipText("More (Shift+F10)"); more.addActionListener(event -> menu().show(more, 0, more.getHeight()));
            JPanel top = new JPanel(new BorderLayout(8, 0)); top.setOpaque(false);
            top.add(at, BorderLayout.WEST); top.add(text, BorderLayout.CENTER); top.add(more, BorderLayout.EAST);
            add(top, BorderLayout.NORTH);
            if (node == open) {
                JComponent form = form(node);
                form.setCursor(Cursor.getDefaultCursor()); form.setBorder(BorderFactory.createEmptyBorder(6, 16, 4, 6));
                form.addMouseListener(new MouseAdapter() { }); // a click between two fields must not fold the card
                add(form, BorderLayout.CENTER);
            }
            addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent event) { if (event.isPopupTrigger()) menu().show(Card.this, event.getX(), event.getY()); }
                @Override public void mouseReleased(MouseEvent event) {
                    if (event.isPopupTrigger()) menu().show(Card.this, event.getX(), event.getY());
                    else if (SwingUtilities.isLeftMouseButton(event) && contains(event.getPoint())) open(node);
                }
            });
            addFocusListener(new FocusAdapter() { @Override public void focusGained(FocusEvent event) { repaint(); } @Override public void focusLost(FocusEvent event) { repaint(); } });
            key(KeyEvent.VK_ENTER, 0, () -> open(node)); key(KeyEvent.VK_DELETE, 0, () -> removeStep(node, list));
            key(KeyEvent.VK_UP, 0, () -> next(-1)); key(KeyEvent.VK_DOWN, 0, () -> next(1));
            key(KeyEvent.VK_UP, InputEvent.ALT_DOWN_MASK, () -> moveStep(node, list, -1)); key(KeyEvent.VK_DOWN, InputEvent.ALT_DOWN_MASK, () -> moveStep(node, list, 1));
            key(KeyEvent.VK_F10, InputEvent.SHIFT_DOWN_MASK, () -> menu().show(this, 12, getHeight() / 2));
        }
        @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }

        void say(boolean decides) {
            Step step = node.step;
            title.setText(ScenarioSentences.step(step, function(step).map(ProjectFunction::name).orElse(step.call().isBlank() ? "…" : "(deleted)")));
            String line = ScenarioSentences.about(step, step.as().isBlank() ? "" : person(step.as()), function(step).orElse(null), decides);
            detail.setText(line); detail.setVisible(!line.isEmpty());
            setToolTipText(Tooltips.text(title.getText() + (line.isEmpty() ? "" : "\n" + line)));
            getAccessibleContext().setAccessibleName(title.getText());
        }

        private void next(int delta) { int index = order.indexOf(node) + delta; if (index >= 0 && index < order.size()) focusCard(order.get(index)); }
        private void key(int code, int modifiers, Runnable run) {
            String key = "steps." + code + "." + modifiers;
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(code, modifiers), key);
            getActionMap().put(key, new javax.swing.AbstractAction() { @Override public void actionPerformed(ActionEvent event) { run.run(); } });
        }
        JPopupMenu menu() {
            List<MenuGroup.Entry> items = new ArrayList<>(); Step step = node.step; int index = list.indexOf(node);
            if (step.onlyIf().isEmpty()) entry(items, MenuGroup.CREATE, "Only if…", () -> { set(node, node.step.onlyIf(List.of(new FunctionSteps.Test("", StepConditionOperator.EQUALS, "")), false, false)); open = node; rebuild(); focusCard(node); });
            if (step.kind() == Kind.CALL) {
                mark(items, "Go on when it is refused", step.goOn(), () -> set(node, node.step.goOn(!step.goOn())));
                if (!cleaning(node)) mark(items, "Its answer decides", step.decides(), () -> { boolean on = !node.step.decides(); order.forEach(each -> each.step = each.step.decides(false)); set(node, node.step.decides(on)); });
            }
            entry(items, MenuGroup.CREATE, "Duplicate", () -> { typing.run(); Node copy = copy(node); list.add(index + 1, copy); open = copy; rebuild(); edited(false); focusCard(copy); });
            if (index > 0) entry(items, MenuGroup.EDIT, "Move up (Alt+Up)", () -> moveStep(node, list, -1));
            if (index < list.size() - 1) entry(items, MenuGroup.EDIT, "Move down (Alt+Down)", () -> moveStep(node, list, 1));
            if (step.kind() == Kind.CALL) {
                entry(items, MenuGroup.SUGGEST, "Repeat it until…", () -> around(node, list, Step.repeat(List.of(), FunctionSteps.ROUNDS, "2", List.of())));
                entry(items, MenuGroup.SUGGEST, "Call it for each…", () -> around(node, list, Step.each("", free("item"), FunctionSteps.ROUNDS, List.of())));
            } else if (!node.inside.isEmpty()) entry(items, MenuGroup.SUGGEST, "Remove the loop, keep its steps", () -> { typing.run(); list.remove(node); list.addAll(index, node.inside); open = null; rebuild(); edited(false); });
            if (undo.available()) entry(items, MenuGroup.EDIT, undo.label(), undo::run);
            entry(items, MenuGroup.DELETE, "Remove", () -> removeStep(node, list));
            return MenuGroup.popup(items);
        }

        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(UiPalette.surface()); g.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
            g.setColor(UiPalette.Tone.INFO.foreground()); g.fillRoundRect(0, 0, 4, getHeight(), 4, 4);
            g.setColor(node == open ? UiPalette.selectionBar() : UiPalette.line()); g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
            if (isFocusOwner()) dev.nquangit.corestra.ui.component.FocusRing.paint(g, 0, 0, getWidth(), getHeight(), 8);
            g.dispose();
            super.paintComponent(graphics);
        }
    }
    private boolean cleaning(Node node) { return holds(always, node); }
    private static boolean holds(List<Node> nodes, Node node) { return nodes.stream().anyMatch(each -> each == node || holds(each.inside, node)); }
    /** A copy with names of its own; what it reads of a step that was copied with it, it reads of that copy. */
    private Node copy(Node node) {
        List<UnaryOperator<String>> follow = new ArrayList<>(); Node copy = copy(node, follow);
        all(copy).forEach(each -> { for (UnaryOperator<String> one : follow) each.step = texts(each.step, one); });
        return copy;
    }
    private Node copy(Node node, List<UnaryOperator<String>> follow) {
        Step step = node.step.decides(false); boolean call = step.kind() == Kind.CALL; String from = call ? step.name() : step.kind() == Kind.EACH ? step.item() : "", to = from.isEmpty() ? "" : free(from);
        if (!from.isEmpty()) follow.add(follow(call, from, to));
        Node copy = new Node(from.isEmpty() ? step : call ? step.named(to) : step.each(step.each(), to));
        for (Node each : node.inside) copy.inside.add(copy(each, follow));
        return copy;
    }
    private void around(Node node, List<Node> list, Step loop) { Node outer = new Node(loop); list.set(list.indexOf(node), outer); outer.inside.add(node); open = outer; rebuild(); edited(false); focusCard(outer); }
    private void moveStep(Node node, List<Node> list, int delta) {
        typing.run();
        int from = list.indexOf(node), to = from + delta; if (from < 0 || to < 0 || to >= list.size()) return;
        java.util.Collections.swap(list, from, to); rebuild(); edited(false); focusCard(node);
    }
    private void removeStep(Node node, List<Node> list) {
        typing.run();
        int at = list.indexOf(node); if (at < 0) return;
        String title = shown.get(node).title.getText(); boolean cleaning = cleaning(node); int place = order.indexOf(node);
        list.remove(node); if (open == node || holds(node.inside, open)) open = null;
        rebuild(); edited(false);
        undo.offer(panel, "Removed " + ChooserPopup.clip(title, 60), () -> {
            typing.run(); removed = null;
            List<Node> home = list == run || list == always || order.stream().anyMatch(each -> each.inside == list) ? list : cleaning ? always : run; // the loop it was in may be gone
            home.add(Math.min(at, home.size()), node); rebuild(); edited(false); focusCard(node);
        });
        removed = node; removedResult = null;
        if (!order.isEmpty()) focusCard(order.get(Math.min(place, order.size() - 1))); else { Component add = named(cards, "field:add "); if (add != null) SwingUtilities.invokeLater(add::requestFocusInWindow); }
    }
    private void set(Node node, Step step) { node.step = step; edited(false); }

    // --- the form of one step -----------------------------------------------------------------------------------------

    private JComponent form(Node node) {
        ScenarioForms.Form form = new ScenarioForms.Form(); Step step = node.step;
        switch (step.kind()) {
            case CALL -> {
                ProjectFunction called = function(step).orElse(null);
                StyledButton choose = StyledButton.neutral((called == null ? step.call().isBlank() ? "Choose a function" : "Deleted: choose another one" : ScenariosPanel.signature(called)) + " ▾");
                choose.setHorizontalAlignment(JButton.LEADING);
                choose.addActionListener(event -> chooseFunction(choose, next -> { set(node, fill(to(node.step, next), next, names(node))); rebuild(); }));
                form.add("Function", choose);
                name(form, "Name", "What it gives is read as {{name.result}}", node, step.name());
                form.add("Person", people(node));
                if (called != null) {
                    Map<String, FunctionSlots.NotGiven> left = trial.notGiven().apply(called);
                    for (String param : called.params().keySet()) form.add(param, text(!step.with().containsKey(param) ? "" : ArgumentField.typed(step.with().get(param)), names(node), left.containsKey(param) ? left.get(param).says() : "needs a value", value -> {
                        Map<String, String> with = new LinkedHashMap<>(node.step.with());
                        if (value.isEmpty()) with.remove(param); else with.put(param, value.equals(ArgumentField.EMPTY) ? "" : value);
                        set(node, node.step.with(with));
                    }));
                }
            }
            case EACH -> {
                name(form, "Name of the value", "Read as {{name}} by the steps inside", node, step.item());
                form.add("Values", text(step.each(), names(node), "e.g. 1, 2, 3 or a result that is a list", value -> set(node, node.step.each(value, node.step.item()))));
                form.add("At most", counted(step.atMost(), "values; more than that ends the function", value -> set(node, node.step.atMost(value)), null, node));
            }
            case REPEAT -> {
                form.add("Until", tests(node, false));
                form.add("At most", counted(step.atMost(), "times,", value -> set(node, node.step.atMost(value)), row -> {
                    JComboBox<String> wait = text(step.seconds(), names(node), "0", value -> set(node, node.step.waiting(value))); wait.setPreferredSize(new Dimension(wait.getFontMetrics(wait.getFont()).charWidth('n') * 14, wait.getPreferredSize().height));
                    wait.getAccessibleContext().setAccessibleName("Seconds between two rounds");
                    wait.setName("field:between"); row.add(wait); row.add(new JLabel("s between"));
                }, node));
            }
            case WAIT -> form.add("Seconds", text(step.seconds(), names(node), "0 to " + FunctionSteps.MOST_SECONDS, value -> set(node, node.step.waiting(value))));
        }
        if (!step.onlyIf().isEmpty()) {
            form.add("Only if", tests(node, true));
            SegmentedControl<Boolean> otherwise = new SegmentedControl<>();
            otherwise.addSegment(false, "Skip this step", "The function goes on with the step after it. When this step decides, the case gets No verdict");
            otherwise.addSegment(true, "Stop, no verdict", "The function ends here and says which value did it");
            otherwise.setSelected(step.stop()); otherwise.addChangeListener(stop -> set(node, node.step.onlyIf(node.step.onlyIf(), node.step.any(), stop)));
            form.add("Otherwise", otherwise);
        }
        if (step.kind() == Kind.EACH && !step.until().isEmpty()) form.add("Stop when", tests(node, false));
        else if (step.kind() == Kind.EACH) {
            StyledButton early = StyledButton.ghost("+ Stop early when…");
            early.addActionListener(event -> { set(node, node.step.until(List.of(new FunctionSteps.Test("", StepConditionOperator.EQUALS, "")), false)); rebuild(); });
            form.add("", flow(early));
        }
        return form.panel;
    }
    private static Step to(Step step, ProjectFunction next) { return new Step(step.kind(), next.id(), step.name(), step.with(), step.as(), step.decides(), step.goOn(), step.onlyIf(), step.any(), step.stop(), step.each(), step.item(), step.atMost(), step.until(), step.untilAny(), step.seconds(), step.steps()); }

    private void name(ScenarioForms.Form form, String label, String hint, Node node, String value) {
        JTextField field = new JTextField(node.typedName != null ? node.typedName : value); typingIn = field;
        if (node.badName != null) field.putClientProperty("JComponent.outline", "error");
        field.setToolTipText(Tooltips.text(hint));
        typing = () -> { typing = () -> { }; rename(node, field.getText().strip()); };
        Runnable commit = typing;
        field.addActionListener(event -> commit.run());
        field.addFocusListener(new FocusAdapter() { @Override public void focusLost(FocusEvent event) { if (!event.isTemporary() && field.isShowing() && typingIn == field && !field.getText().strip().equals(node.typedName != null ? node.typedName : node.step.kind() == Kind.CALL ? node.step.name() : node.step.item())) commit.run(); } });
        listen(field, () -> { typing = commit; FormDialogs.markChanged(panel); });
        form.add(label, field);
    }
    private String person(String id) { return people.stream().filter(each -> each.id().equals(id)).findFirst().map(ScenariosPanel.Person::name).orElse("a session that was deleted"); }
    private JComponent people(Node node) {
        List<ScenariosPanel.Person> all = new ArrayList<>(people); String as = node.step.as();
        boolean gone = all.stream().noneMatch(each -> each.id().equals(as)); if (gone) all.add(new ScenariosPanel.Person(as, "A session that was deleted"));
        JComboBox<ScenariosPanel.Person> box = new JComboBox<>(all.toArray(ScenariosPanel.Person[]::new));
        box.setSelectedItem(all.stream().filter(each -> each.id().equals(as)).findFirst().orElseThrow());
        if (gone) box.putClientProperty("JComponent.outline", "error");
        box.setToolTipText("Whose session this call is sent with");
        box.addActionListener(event -> { if (box.getSelectedItem() instanceof ScenariosPanel.Person person) { box.putClientProperty("JComponent.outline", null); set(node, node.step.as(person.id())); } });
        return box;
    }

    /** Conditions, one per line. @param onlyIf those of “Only if”, else those of “Repeat until” or “Stop when” */
    private JComponent tests(Node node, boolean onlyIf) {
        Supplier<List<FunctionSteps.Test>> read = () -> onlyIf ? node.step.onlyIf() : node.step.until();
        Consumer<List<FunctionSteps.Test>> write = tests -> set(node, onlyIf ? node.step.onlyIf(tests, node.step.any(), node.step.stop()) : node.step.until(tests, node.step.untilAny()));
        if (read.get().isEmpty()) write.accept(List.of(new FunctionSteps.Test("", StepConditionOperator.EQUALS, "")));
        JPanel all = column(); List<String> names = names(onlyIf ? node : node.inside);
        for (int i = 0; i < read.get().size(); i++) {
            int at = i; FunctionSteps.Test test = read.get().get(i);
            Consumer<UnaryOperator<FunctionSteps.Test>> change = with -> { List<FunctionSteps.Test> tests = new ArrayList<>(read.get()); tests.set(at, with.apply(tests.get(at))); write.accept(tests); };
            JPanel row = new JPanel(new ShrinkingGridBagLayout()) { @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); } };
            row.setOpaque(false); row.setAlignmentX(Component.LEFT_ALIGNMENT);
            JComboBox<String> value = text(test.value(), names, "e.g. {{order.status}}", typed -> change.accept(old -> new FunctionSteps.Test(typed, old.is(), old.than())));
            value.getAccessibleContext().setAccessibleName("Value to look at");
            JComboBox<StepConditionOperator> is = EnumLabels.combo(StepConditionOperator.values()); is.setSelectedItem(test.is()); is.getAccessibleContext().setAccessibleName("Comparison");
            JComboBox<String> than = text(test.than(), names, test.is() == StepConditionOperator.IN ? "e.g. PAID, SENT" : test.is().isNumeric() ? "e.g. 100" : "e.g. PENDING", typed -> change.accept(old -> new FunctionSteps.Test(old.value(), old.is(), typed)));
            than.getAccessibleContext().setAccessibleName("Compared with"); than.setVisible(test.is().needsValue());
            is.addActionListener(event -> { change.accept(old -> new FunctionSteps.Test(old.value(), (StepConditionOperator) is.getSelectedItem(), old.than())); than.setVisible(((StepConditionOperator) is.getSelectedItem()).needsValue()); row.revalidate(); });
            value.setName("field:value " + onlyIf + at); is.setName("field:is " + onlyIf + at); than.setName("field:than " + onlyIf + at);
            for (JComboBox<String> each : List.of(value, than)) { each.setPrototypeDisplayValue("{{order.status}}"); each.setMinimumSize(new Dimension(60, each.getPreferredSize().height)); }
            row.add(value, new GridBagConstraints(0, 0, 1, 1, 1, 0, GridBagConstraints.WEST, GridBagConstraints.HORIZONTAL, new Insets(0, 0, 3, 5), 0, 0));
            row.add(is, new GridBagConstraints(1, 0, 1, 1, 0, 0, GridBagConstraints.WEST, GridBagConstraints.NONE, new Insets(0, 0, 3, 5), 0, 0));
            row.add(than, new GridBagConstraints(2, 0, 1, 1, 1, 0, GridBagConstraints.WEST, GridBagConstraints.HORIZONTAL, new Insets(0, 0, 3, 5), 0, 0));
            StyledButton remove = StyledButton.ghost("×"); remove.setToolTipText("Remove this condition");
            remove.addActionListener(event -> { List<FunctionSteps.Test> tests = new ArrayList<>(read.get()); tests.remove(at); write.accept(tests); rebuild(); });
            remove.setVisible(onlyIf || read.get().size() > 1 || node.step.kind() == Kind.EACH);
            row.add(remove, new GridBagConstraints(3, 0, 1, 1, 0, 0, GridBagConstraints.WEST, GridBagConstraints.NONE, new Insets(0, 0, 3, 0), 0, 0));
            all.add(row);
        }
        StyledButton more = StyledButton.ghost("+ Condition"); more.setName("field:more " + onlyIf);
        more.addActionListener(event -> { List<FunctionSteps.Test> tests = new ArrayList<>(read.get()); tests.add(new FunctionSteps.Test("", StepConditionOperator.EQUALS, "")); write.accept(tests); rebuild(); });
        JPanel foot = flow(more);
        if (read.get().size() > 1) {
            SegmentedControl<Boolean> any = new SegmentedControl<>();
            any.addSegment(false, "All of them", "Every condition must be true"); any.addSegment(true, "Any of them", "One true condition is enough");
            any.setSelected(onlyIf ? node.step.any() : node.step.untilAny());
            any.addChangeListener(one -> set(node, onlyIf ? node.step.onlyIf(node.step.onlyIf(), one, node.step.stop()) : node.step.until(node.step.until(), one)));
            foot.add(any);
        }
        all.add(foot);
        return all;
    }

    private JComponent counted(int value, String after, Consumer<Integer> save, Consumer<JPanel> more, Node node) {
        JSpinner spinner = spinner(value, FunctionSteps.MOST_ROUNDS); spinner.setName("field:rounds"); JTextField typed = ((JSpinner.DefaultEditor) spinner.getEditor()).getTextField();
        if (node.typedRounds != null) { typed.setText(node.typedRounds); spinner.putClientProperty("JComponent.outline", "error"); }
        onTyped(spinner, () -> {
            int now = number(spinner, -1); node.badRounds = now < 0 ? NumberField.problem(spinner, "At most") : null; node.typedRounds = now < 0 ? typed.getText() : null; spinner.putClientProperty("JComponent.outline", now < 0 ? "error" : null);
            if (now > 0) save.accept(now); else edited(false);
        });
        JPanel row = flow(spinner, new JLabel(after)); if (more != null) more.accept(row);
        return row;
    }
    private static JSpinner spinner(int value, int most) { JSpinner spinner = new JSpinner(new SpinnerNumberModel(Math.clamp(value, 1, Math.max(value, most)), 1, Math.max(value, most), 1)); NumberField.keepsTyped(spinner); return spinner; }
    private static void onTyped(JSpinner spinner, Runnable run) { spinner.addChangeListener(event -> run.run()); if (spinner.getEditor() instanceof JSpinner.DefaultEditor editor) listen(editor.getTextField(), run); }

    private JComponent limits() {
        limits.add(section("Limits", ""));
        onTyped(requests, () -> edited(false)); onTyped(seconds, () -> edited(false));
        limits.add(flow(new JLabel("Ends after"), requests, new JLabel("requests, clean-up included, or"), seconds, new JLabel("s")));
        most.setForeground(UiPalette.muted()); most.setAlignmentX(Component.LEFT_ALIGNMENT);
        limits.add(most);
        return limits;
    }

    // --- what it gives back -------------------------------------------------------------------------------------------

    private void addResult(Component anchor) {
        Set<String> given = gives.stream().map(result -> result.text).collect(Collectors.toSet());
        List<ChooserPopup.Option> options = new ArrayList<>();
        for (String each : names(null)) if (each.contains(".") && !given.contains(each)) options.add(new ChooserPopup.Option(each.substring(2, each.length() - 2), "", false, false, () -> result(each.substring(each.lastIndexOf('.') + 1, each.length() - 2), each)));
        options.add(new ChooserPopup.Option("Something else…", "A text with {{…}} in it", false, true, () -> result("result", "")));
        ChooserPopup.show(anchor, "What it gives back", "What a call of this function can read", options);
    }
    private void result(String name, String text) {
        String base = name.equals(FunctionSteps.ANSWER) ? "said" : name.equals(FunctionSteps.STATUS) ? "status" : name, free = base;
        for (int i = 2; ; i++) { String tried = free; if (gives.stream().noneMatch(each -> each.name.equals(tried))) break; free = base + i; }
        gives.add(new Result(free, text)); rebuild(); edited(false);
        Component field = named(cards, "field:gives " + (gives.size() - 1)); if (field != null) SwingUtilities.invokeLater(field::requestFocusInWindow);
    }
    private JPanel row(Result result) {
        JPanel row = new JPanel(new ShrinkingGridBagLayout()) { @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); } };
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        JTextField name = new JTextField(result.name, 14); name.setName("field:gives " + gives.indexOf(result)); name.getAccessibleContext().setAccessibleName("Name of the result");
        listen(name, () -> { result.name = name.getText().strip(); edited(false); });
        JComboBox<String> text = text(result.text, names(null), "e.g. {{order.id}}", value -> { result.text = value; edited(false); }); text.setName("field:what " + gives.indexOf(result));
        text.getAccessibleContext().setAccessibleName("Value of " + result.name);
        StyledButton remove = StyledButton.ghost("×"); remove.setToolTipText("Remove this result");
        remove.addActionListener(event -> { int at = gives.indexOf(result); gives.remove(result); rebuild(); edited(false); undo.offer(panel, "Removed the result " + result.name, () -> { removedResult = null; gives.add(Math.min(at, gives.size()), result); rebuild(); edited(false); }); removed = null; removedResult = result; });
        row.add(name, new GridBagConstraints(0, 0, 1, 1, 0, 0, GridBagConstraints.WEST, GridBagConstraints.NONE, new Insets(2, 0, 2, 6), 0, 0));
        row.add(new JLabel("="), new GridBagConstraints(1, 0, 1, 1, 0, 0, GridBagConstraints.WEST, GridBagConstraints.NONE, new Insets(2, 0, 2, 6), 0, 0));
        row.add(text, new GridBagConstraints(2, 0, 1, 1, 1, 0, GridBagConstraints.WEST, GridBagConstraints.HORIZONTAL, new Insets(2, 0, 2, 4), 0, 0));
        row.add(remove, new GridBagConstraints(3, 0, 1, 1, 0, 0, GridBagConstraints.WEST, GridBagConstraints.NONE, new Insets(2, 0, 2, 0), 0, 0));
        return row;
    }

    // --- small parts --------------------------------------------------------------------------------------------------

    /** A text that may hold {{…}}, with what can be read there to pick from. */
    private static JComboBox<String> text(String value, List<String> choices, String placeholder, Consumer<String> save) {
        JComboBox<String> combo = new JComboBox<>(choices.toArray(String[]::new));
        combo.setEditable(true); combo.setSelectedItem(value);
        combo.putClientProperty("JTextField.placeholderText", placeholder);
        if (combo.getEditor().getEditorComponent() instanceof JTextField field) { field.putClientProperty("JTextField.placeholderText", placeholder); listen(field, () -> save.accept(field.getText())); }
        return combo;
    }
    private static void listen(JTextField field, Runnable changed) {
        field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent event) { changed.run(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent event) { changed.run(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent event) { }
        });
    }
    private static void entry(List<MenuGroup.Entry> items, MenuGroup group, String text, Runnable run) { JMenuItem item = new JMenuItem(ChooserPopup.clip(text, 80)); item.addActionListener(event -> run.run()); items.add(new MenuGroup.Entry(group, item)); }
    private static void mark(List<MenuGroup.Entry> items, String text, boolean on, Runnable run) { JMenuItem item = new JCheckBoxMenuItem(text, on); item.addActionListener(event -> run.run()); items.add(new MenuGroup.Entry(MenuGroup.EDIT, item)); }
    private static Component named(java.awt.Container root, String name) {
        for (Component child : root.getComponents()) { if (name.equals(child.getName())) return child; Component found = child instanceof java.awt.Container container ? named(container, name) : null; if (found != null) return found; }
        return null;
    }
    private static JPanel column() {
        JPanel column = new JPanel() { @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); } };
        column.setOpaque(false); column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS)); column.setAlignmentX(Component.LEFT_ALIGNMENT);
        return column;
    }
    private static JPanel flow(Component... parts) {
        JPanel row = new JPanel(new WrapLayout(FlowLayout.LEADING, 5, 2)); row.setOpaque(false); row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setBorder(BorderFactory.createEmptyBorder(0, -5, 0, 0));
        for (Component part : parts) row.add(part);
        return row;
    }
    private static Component gap(int height) { return javax.swing.Box.createRigidArea(new Dimension(1, height)); }
    private static JComponent section(String title, String about) {
        JPanel row = new JPanel(new BorderLayout(8, 0)) { @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); } };
        row.setOpaque(false); row.setAlignmentX(Component.LEFT_ALIGNMENT); row.setBorder(BorderFactory.createEmptyBorder(12, 0, 5, 0));
        JLabel label = new JLabel(title), more = new JLabel(about); label.setFont(label.getFont().deriveFont(Font.BOLD)); more.setForeground(UiPalette.muted());
        row.add(label, BorderLayout.WEST); row.add(more, BorderLayout.CENTER);
        return row;
    }
    private static void head(JPanel panel, int row, String label, Component field) {
        JLabel says = new JLabel(label); says.setLabelFor(field);
        panel.add(says, new GridBagConstraints(0, row, 1, 1, 0, 0, GridBagConstraints.WEST, GridBagConstraints.NONE, new Insets(3, 3, 3, 9), 0, 0));
        panel.add(field, new GridBagConstraints(1, row, 1, 1, 1, 0, GridBagConstraints.WEST, GridBagConstraints.HORIZONTAL, new Insets(3, 3, 3, 3), 0, 0));
    }
}
