package dev.nquangit.corestra.ui.scenario;

import burp.api.montoya.MontoyaApi;
import dev.nquangit.corestra.scenario.FunctionSlots;
import dev.nquangit.corestra.scenario.ProjectFunction;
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
    final SentView sent;
    final Map<String, ArgumentField> fields = new LinkedHashMap<>();
    /** After a run whose function is still on screen. */
    Runnable finished = () -> { };
    private final Source source;
    private final Supplier<ProjectFunction> function;
    private final Supplier<String> shown;
    private Thread trying;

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

    /** Forgets the last run. */
    void clear() {
        outcome.setForeground(UiPalette.muted());
        outcome.setText("Sends the requests of the flow to the target once, with these values, and shows what comes back.");
        sent.show(List.of(), 0);
    }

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
        Thread thread = new Thread(() -> {
            ScenarioRunner.Tried tried = runner.tryFunction(run, values, person == null ? "" : person.id());
            SwingUtilities.invokeLater(() -> done(run, tried, left));
        }, "corestra-scenario-try");
        thread.setDaemon(true);
        trying = thread;
        thread.start();
    }

    boolean trying() { return trying != null; }
    void stop() { if (trying != null) trying.interrupt(); }

    private void done(ProjectFunction run, ScenarioRunner.Tried tried, String left) {
        trying = null;
        button.setText("▶ Try once");
        if (!run.id().equals(shown.get())) { // another function is on screen now
            Toast.info(arguments, run.name() + " was tried: " + (tried.problem().isBlank() ? "it answered" : tried.problem()));
            return;
        }
        String values = tried.outputs().entrySet().stream().map(e -> e.getKey() + " = " + ScenarioRunner.readAs(e.getValue())).collect(Collectors.joining("\n"));
        String problem = tried.problem();
        boolean worked = problem.isBlank();
        outcome.setForeground(worked ? UiPalette.Tone.OK.foreground() : UiPalette.Tone.BAD.foreground());
        outcome.setText((worked ? values.isEmpty() ? "Worked. This function returns nothing." : values : problem + (values.isEmpty() ? "" : "\n" + values)) + (left.isEmpty() ? "" : "\nNot given: " + left.replace("\n", "; ")));
        sent.show(tried.sent(), Math.max(0, tried.sent().size() - 1));
        finished.run();
    }
}
