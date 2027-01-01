package dev.nquangit.corestra.ui.scenario;

import burp.api.montoya.MontoyaApi;
import dev.nquangit.corestra.scenario.FunctionSlots;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.scenario.ScenarioRunner;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WrapLayout;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.FlowLayout;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Runs one function with typed values, as somebody, and shows what came back. It sends real requests. */
final class TryOnce {
    /**
     * What it needs from the project.
     *
     * @param busy     something else is running, whose values this would change
     * @param notGiven what goes out for a parameter without a value ({@link FunctionSlots#notGiven})
     */
    record Source(Supplier<ScenarioRunner> runner, Supplier<List<ScenariosPanel.Person>> people, BooleanSupplier busy, Function<ProjectFunction, Map<String, FunctionSlots.NotGiven>> notGiven, MontoyaApi api) { }

    final JPanel arguments = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 3));
    final JComboBox<ScenariosPanel.Person> as = new JComboBox<>();
    final StyledButton button = StyledButton.neutral("▶ Try once");
    final WrappedText outcome = new WrappedText("", 320);
    /** The way a function made of steps took, and what its clean-up could not do. */
    private final WrappedText way = new WrappedText("", 320), notes = new WrappedText("", 320);
    private final StyledButton clean = StyledButton.neutral("▶ Run clean-up now");
    /** What came back: the values, the way, and the clean-up that is left. */
    final JPanel result = new JPanel();
    final SentView sent;
    final Map<String, ArgumentField> fields = new LinkedHashMap<>();
    /** After a run whose function is still on screen. */
    Runnable finished = () -> { };
    private final Source source;
    private final Supplier<ProjectFunction> function;
    private final Supplier<String> shown;
    private Thread trying;
    private List<ScenarioRunner.CleanUp> left = List.of();
    private boolean tried;

    /**
     * @param function the function to run now, or null after saying why it cannot be run
     * @param shown    id of the function on screen
     */
    TryOnce(Source source, Supplier<ProjectFunction> function, Supplier<String> shown, Supplier<String> caption) {
        this.source = source;
        this.function = function;
        this.shown = shown;
        sent = new SentView(source.api, caption);
        as.setToolTipText("Whose session the requests are sent with");
        as.getAccessibleContext().setAccessibleName("Sent as");
        if (outcome.getCaret() instanceof javax.swing.text.DefaultCaret caret) caret.setUpdatePolicy(javax.swing.text.DefaultCaret.NEVER_UPDATE); // a new text would scroll the form to it
        button.addActionListener(event -> { if (trying == null) start(); else stop(); });
        result.setLayout(new javax.swing.BoxLayout(result, javax.swing.BoxLayout.Y_AXIS));
        way.setForeground(UiPalette.muted()); notes.setForeground(UiPalette.Tone.WARN.foreground());
        for (javax.swing.JComponent each : List.of(outcome, notes, clean, way)) { each.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT); result.add(each); }
        clean.addActionListener(event -> cleanUp());
        more(List.of(), List.of(), List.of());
        fillPeople();
    }

    void fillPeople() {
        Object before = as.getSelectedItem();
        as.removeAllItems();
        ScenariosPanel.choices(source.people, "As captured").forEach(as::addItem);
        if (before != null) as.setSelectedItem(before);
    }

    /** Puts these fields on screen. */
    void show(Map<String, ArgumentField> shown) {
        arguments.removeAll();
        fields.clear();
        shown.forEach((param, field) -> {
            if (field.getActionListeners().length == 0) field.addActionListener(event -> { if (trying == null) start(); });
            fields.put(param, field);
            JLabel label = new JLabel(param);
            label.setLabelFor(field);
            arguments.add(label);
            arguments.add(field);
        });
        arguments.add(as);
        arguments.add(button);
        arguments.revalidate();
        arguments.repaint();
    }

    /** Forgets the last run. @param next what would run now; null = a flow */
    void clear(ProjectFunction next) {
        tried = false;
        outcome.setForeground(UiPalette.muted());
        if (next == null || !next.ofSteps()) outcome.setText("Sends the requests of the flow to the target once, with these values, and shows what comes back.");
        else {
            dev.nquangit.corestra.scenario.StepsPlan made = source.runner.get().made(); long most = made.sends(next, step -> true), waits = made.waits(next);
            outcome.setText(most == 0 ? "Sends its requests to the target once and shows the way it took and what comes back." : "Sends at most " + most + (most == 1 ? " request" : " requests") + " to the target" + (waits == 0 ? "" : ", waits up to " + waits + " s") + ", and shows the way it took and what comes back.");
        }
        more(List.of(), List.of(), List.of());
        sent.show(List.of(), 0);
    }
    /** Whether an answer is on screen. */
    boolean tried() { return tried; }

    private void more(List<ScenarioResult.Turn> path, List<String> wrong, List<ScenarioRunner.CleanUp> open) {
        left = List.copyOf(open);
        way.setText(way(path)); way.setVisible(!path.isEmpty());
        notes.setText((wrong.isEmpty() ? "" : String.join("\n", wrong)) + (open.isEmpty() ? "" : (wrong.isEmpty() ? "" : "\n") + "Not cleaned up: " + open.stream().map(ScenarioRunner.CleanUp::shown).collect(Collectors.joining("; "))));
        notes.setVisible(!notes.getText().isEmpty()); clean.setVisible(!open.isEmpty());
        result.revalidate();
    }
    /** One line per turn, with a dot before it. */
    static String way(List<ScenarioResult.Turn> path) { return path.stream().map(turn -> "› " + turn.text()).collect(Collectors.joining("\n")); }

    private void cleanUp() {
        if (trying != null || source.busy.getAsBoolean()) { Toast.warn(clean, "Wait for what is running, or stop it first"); return; }
        List<ScenarioRunner.CleanUp> todo = left; ScenarioRunner runner = source.runner.get(); String id = shown.get();
        button.setText("■ Stop"); clean.setEnabled(false);
        run(() -> {
            ScenarioRunner.Tried done = cleanUp(runner, todo);
            SwingUtilities.invokeLater(() -> {
                trying = null; button.setText("▶ Try once"); clean.setEnabled(true);
                if (!id.equals(shown.get())) { Toast.info(arguments, done.problem().isBlank() ? "Cleaned up" : done.problem()); return; }
                outcome.setForeground(done.problem().isBlank() ? UiPalette.Tone.OK.foreground() : UiPalette.Tone.BAD.foreground());
                outcome.setText(done.problem().isBlank() ? "Cleaned up." : done.problem());
                more(done.path(), List.of(), done.cleanUp()); sent.show(done.sent(), Math.max(0, done.sent().size() - 1)); finished.run();
            });
        });
    }
    /** Makes every clean-up that is left, one after another. Blocking. */
    static ScenarioRunner.Tried cleanUp(ScenarioRunner runner, List<ScenarioRunner.CleanUp> todo) {
        List<ScenarioResult.Turn> path = new java.util.ArrayList<>(); List<ScenarioResult.Sent> sent = new java.util.ArrayList<>(); List<String> wrong = new java.util.ArrayList<>(); List<ScenarioRunner.CleanUp> open = new java.util.ArrayList<>();
        for (ScenarioRunner.CleanUp each : todo) {
            if (Thread.currentThread().isInterrupted()) { open.add(each); continue; }
            ScenarioRunner.Tried done = runner.cleanUp(each);
            path.addAll(done.path()); sent.addAll(done.sent()); open.addAll(done.cleanUp()); if (!done.problem().isBlank()) wrong.add(done.problem());
        }
        if (wrong.isEmpty() && !open.isEmpty()) wrong.add("Stopped before everything was cleaned up");
        return new ScenarioRunner.Tried(Map.of(), sent, String.join("\n", wrong), path, List.of(), open);
    }
    private void run(Runnable work) { Thread thread = new Thread(work, "corestra-scenario-try"); thread.setDaemon(true); trying = thread; thread.start(); }

    private void start() {
        if (source.busy.getAsBoolean()) { Toast.warn(button, "Wait for the test, or stop it first"); return; } // it would change the values being compared
        ProjectFunction run = function.get();
        if (run == null) return;
        Map<String, String> values = new LinkedHashMap<>();
        fields.forEach((param, field) -> { if (field.argument() != null) values.put(param, field.argument()); });
        ScenariosPanel.Person person = (ScenariosPanel.Person) as.getSelectedItem();
        String left = FunctionSlots.leftToCapture(source.notGiven.apply(run), values.keySet(), "\n");
        ScenarioRunner runner = source.runner.get();
        button.setText("■ Stop");
        outcome.setForeground(UiPalette.muted());
        outcome.setText("Running…");
        more(List.of(), List.of(), List.of());
        run(() -> {
            ScenarioRunner.Tried tried = runner.tryFunction(run, values, person == null ? "" : person.id());
            SwingUtilities.invokeLater(() -> done(run, tried, left));
        });
    }

    boolean trying() { return trying != null; }
    void stop() { if (trying != null) trying.interrupt(); }

    private void done(ProjectFunction run, ScenarioRunner.Tried tried, String left) {
        trying = null;
        button.setText("▶ Try once");
        if (!run.id().equals(shown.get())) { // another function is on screen now
            Toast.info(arguments, run.name() + " was tried: " + (tried.problem().isBlank() ? "it answered" : tried.problem()) + (tried.cleanUp().isEmpty() ? "" : ". Not cleaned up: " + tried.cleanUp().stream().map(ScenarioRunner.CleanUp::shown).collect(Collectors.joining("; "))));
            return;
        }
        this.tried = true;
        String values = tried.outputs().entrySet().stream().map(e -> e.getKey() + " = " + ScenarioRunner.readAs(e.getValue())).collect(Collectors.joining("\n"));
        String problem = tried.problem();
        boolean worked = problem.isBlank();
        outcome.setForeground(worked ? UiPalette.Tone.OK.foreground() : UiPalette.Tone.BAD.foreground());
        outcome.setText((worked ? values.isEmpty() ? "Worked. This function returns nothing." : values : problem + (values.isEmpty() ? "" : "\n" + values)) + (left.isEmpty() ? "" : "\nNot given: " + left.replace("\n", "; ")));
        more(tried.path(), tried.notes(), tried.cleanUp());
        sent.show(tried.sent(), Math.max(0, tried.sent().size() - 1));
        finished.run();
    }
}
