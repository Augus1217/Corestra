package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.scenario.FunctionSlots;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFlows;
import dev.nquangit.corestra.ui.component.ChooserPopup;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.ShrinkingGridBagLayout;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WrappedText;
import dev.nquangit.corestra.util.UniqueLabels;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Edits a project function and connects its named parameters/results to a flow. */
final class FunctionDialog {
    private FunctionDialog() { }

    static Optional<ProjectFunction> show(Component parent, ProjectFunction current, Scenario.Fn required, ScenarioFlows source, List<ProjectFunction> known) {
        return show(parent, current, required, source, known, "", null);
    }

    /**
     * @param known  the functions of the project: a name is used once, and what calls a stored one is told apart
     * @param failed why {@code current} could not be stored a moment ago; blank = it was not tried
     * @param flowId the flow a new function starts with; null = the first one with a step that is on
     */
    static Optional<ProjectFunction> show(Component parent, ProjectFunction current, Scenario.Fn required,
                                          ScenarioFlows source, List<ProjectFunction> known, String failed, String flowId) {
        return show(parent, current, required, source, known, failed, flowId, "");
    }

    /** @param note why {@code current} is a new function although one was chosen; blank = nothing to say */
    static Optional<ProjectFunction> show(Component parent, ProjectFunction current, Scenario.Fn required,
                                          ScenarioFlows source, List<ProjectFunction> known, String failed, String flowId, String note) {
        List<FlowDefinition> flows = source.all();
        if (flows.isEmpty()) {
            MessageDialogs.showMessageDialog(parent, "Create a flow in Flowise or Manual Testing first.", "Function", javax.swing.JOptionPane.INFORMATION_MESSAGE);
            return Optional.empty();
        }
        Editor editor = new Editor(current, required, flows, source, known, flowId);
        if (!note.isBlank()) {
            editor.callers.setText(note);
            editor.callers.setForeground(UiPalette.muted());
            editor.callers.setVisible(true);
        }
        if (!failed.isBlank()) {
            WrappedText why = new WrappedText(failed, 600);
            why.setForeground(UiPalette.Tone.BAD.foreground());
            JPanel form = new JPanel(new BorderLayout(0, 7));
            form.add(why, BorderLayout.NORTH);
            form.add(editor.panel, BorderLayout.CENTER);
            editor.shown = form;
            FormDialogs.markChanged(form); // closing it would lose what was typed
        }
        while (FormDialogs.showForm(parent, editor.shown, !failed.isBlank() ? "Function not stored" : editor.stored == null ? "New function from a flow" : "Edit function",
                "scenario.projectFunction", "Save function")) {
            String problem = editor.problem();
            if (problem != null) {
                editor.problem.setText(problem);
                continue;
            }
            editor.cancel(); // it may still be looking for captured values
            return Optional.of(editor.value());
        }
        editor.cancel();
        return Optional.empty();
    }

    /** What happens to requests in Repeater when this function no longer has its name; they cannot be listed. */
    static String callsWithout(ProjectFunction function, List<ProjectFunction> known, String stopped) {
        long same = known.stream().filter(each -> !each.id().equals(function.id()) && each.name().equals(function.name())).count();
        String calls = "Requests in Repeater that call “" + function.name() + "” ";
        return same == 0 ? calls + stopped + "." : stopped.isEmpty() ? "" : same == 1 ? calls + "run the other function of that name from then on." : calls + "stay stopped: other functions still share that name.";
    }

    static final class Editor {
        final JPanel panel = new JPanel(new BorderLayout(0, 7));
        JPanel shown = panel;
        final JTextField name = new JTextField(28);
        final JComboBox<FlowItem> flow;
        /** The first and the last step it runs. */
        final JComboBox<StepItem> first = new JComboBox<>(), last = new JComboBox<>();
        final JComboBox<StepItem> decides = new JComboBox<>();
        final JPanel slots = new JPanel();
        final WrappedText problem = new WrappedText(" ", 600);
        /** What a change of the steps took away. */
        final WrappedText dropped = new WrappedText("", 420);
        /** What this edit does to requests in Repeater; they cannot be listed. */
        final WrappedText callers = new WrappedText("", 420);
        private final List<ProjectFunction> known;
        /** What is stored under the id of {@link #current}, or null for a function that is new. */
        private final ProjectFunction stored;
        final List<Row> params = new ArrayList<>();
        final List<Row> returns = new ArrayList<>();
        final ProjectFunction current;
        final List<FlowDefinition> flows;
        final ScenarioFlows source;
        final boolean asked;
        SwingWorker<List<String>, Void> worker;
        /** What the chosen steps get from those left out. */
        private final JPanel leftOut = new JPanel();
        /** Values sent as they were captured, or why they are not known; found after the rows are on screen. */
        List<String> captured = List.of();
        private boolean reading, filling;
        /** The step that decides, given up because it is not among the chosen steps; it comes back with them unless the user chose another. */
        private StepItem lost;
        String suggestedName = "";
        Choices choices = new Choices(List.of(), List.of(), List.of());

        Editor(ProjectFunction current, Scenario.Fn required, List<FlowDefinition> flows, ScenarioFlows source, List<ProjectFunction> known, String flowId) {
            this.known = List.copyOf(known);
            stored = current == null ? null : known.stream().filter(each -> each.id().equals(current.id())).findFirst().orElse(null);
            this.source = source;
            this.asked = required != null;
            this.current = current;
            this.flows = List.copyOf(flows);
            List<String> labels = UniqueLabels.of(flows.stream().map(source::label).toList());
            FlowItem[] items = new FlowItem[flows.size()];
            for (int i = 0; i < flows.size(); i++) items[i] = new FlowItem(flows.get(i), labels.get(i));
            flow = new JComboBox<>(items);
            if (current != null) name.setText(current.name());
            if (current != null) flow.setSelectedIndex(-1); // its flow may be deleted: never pick another one silently
            for (int i = items.length - 1; i >= 0; i--) {
                boolean first = current != null ? items[i].flow.id().equals(current.flowId())
                        : flowId != null ? items[i].flow.id().equals(flowId) : items[i].flow.steps().stream().anyMatch(FlowStep::enabled);
                if (first) flow.setSelectedIndex(i);
            }
            JPanel head = new JPanel(new GridBagLayout());
            add(head, 0, "Name", name);
            add(head, 1, "Flow", flow);
            decides.setToolTipText(Tooltips.text("Whether this step was accepted or refused is what counts for a call of this function. It is also the request that is sent at the same time. Choose the step that does the work, for example the payment, when later steps only confirm or report."));
            JPanel range = new JPanel(new ShrinkingGridBagLayout());
            GridBagConstraints cell = new GridBagConstraints();
            cell.fill = GridBagConstraints.HORIZONTAL;
            cell.weightx = 1;
            range.add(first, cell);
            JLabel to = new JLabel("to");
            to.setLabelFor(last);
            cell.weightx = 0; cell.insets = new Insets(0, 8, 0, 8);
            range.add(to, cell);
            cell.weightx = 1; cell.insets = new Insets(0, 0, 0, 0);
            range.add(last, cell);
            first.setToolTipText("The function starts with this step. The steps before it are not sent");
            last.setToolTipText("The function ends with this step");
            for (JComboBox<StepItem> each : List.of(first, last, decides)) each.setPrototypeDisplayValue(new StepItem("", "12 A step name of moderate length")); // a long name does not widen the dialog
            first.getAccessibleContext().setAccessibleName("First step");
            last.getAccessibleContext().setAccessibleName("Last step");
            add(head, 2, "Steps from", range);
            add(head, 3, "Step that decides", decides);
            dropped.setForeground(UiPalette.Tone.WARN.foreground());
            dropped.setVisible(false);
            add(head, 4, "", dropped);
            callers.setForeground(UiPalette.Tone.WARN.foreground());
            callers.setVisible(false);
            add(head, 5, "", callers);
            name.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                @Override public void insertUpdate(javax.swing.event.DocumentEvent event) { showCallers(); }
                @Override public void removeUpdate(javax.swing.event.DocumentEvent event) { showCallers(); }
                @Override public void changedUpdate(javax.swing.event.DocumentEvent event) { showCallers(); }
            });
            panel.add(head, BorderLayout.NORTH);
            slots.setLayout(new BoxLayout(slots, BoxLayout.Y_AXIS));
            leftOut.setLayout(new BoxLayout(leftOut, BoxLayout.Y_AXIS));
            leftOut.setAlignmentX(Component.LEFT_ALIGNMENT);
            // At the top: a stretched BoxLayout would spread the headings over the whole dialog.
            FitWidthPanel top = new FitWidthPanel();
            top.setLayout(new BorderLayout());
            top.add(slots, BorderLayout.NORTH);
            JScrollPane scroll = new JScrollPane(top);
            scroll.setPreferredSize(new Dimension(650, 360));
            panel.add(scroll, BorderLayout.CENTER);
            problem.setForeground(UiPalette.Tone.BAD.foreground());
            panel.add(problem, BorderLayout.SOUTH);

            Map<String, ProjectFunction.Slot> oldParams = current == null ? Map.of() : current.params();
            Map<String, ProjectFunction.Slot> oldReturns = current == null ? Map.of() : current.returns();
            List<String> requiredParams = required == null ? List.of() : required.params();
            List<String> requiredReturns = required == null ? List.of() : required.returns();
            LinkedHashMap<String, ProjectFunction.Slot> mergedParams = new LinkedHashMap<>();
            requiredParams.forEach(value -> mergedParams.put(value, oldParams.get(value)));
            oldParams.forEach(mergedParams::putIfAbsent);
            LinkedHashMap<String, ProjectFunction.Slot> mergedReturns = new LinkedHashMap<>();
            requiredReturns.forEach(value -> mergedReturns.put(value, oldReturns.get(value)));
            oldReturns.forEach(mergedReturns::putIfAbsent);
            mergedParams.forEach((value, slot) -> params.add(new Row(value, slot, requiredParams.contains(value))));
            mergedReturns.forEach((value, slot) -> returns.add(new Row(value, slot, requiredReturns.contains(value))));
            flow.addActionListener(event -> { lost = null; fillRange(); dropped.setVisible(false); load(false); });
            first.addActionListener(event -> { if (!filling) load(true); });
            last.addActionListener(event -> { if (!filling) load(true); });
            decides.addActionListener(event -> { if (!filling) lost = null; });
            fillRange();
            load(false);
        }

        /** Every step of the flow, with the stored part or the whole flow chosen. An end that was deleted stays chosen and says so. */
        private void fillRange() {
            filling = true;
            try {
                FlowItem selected = (FlowItem) flow.getSelectedItem();
                boolean own = selected != null && current != null && selected.flow.id().equals(current.flowId());
                for (JComboBox<StepItem> end : List.of(first, last)) {
                    end.removeAllItems();
                    if (selected == null) continue;
                    List<FlowStep> steps = selected.flow.steps();
                    for (FlowStep step : steps) end.addItem(new StepItem(step.id(), (end.getItemCount() + 1) + " " + step.name() + (step.enabled() ? "" : " (off)")));
                    String wanted = !own ? "" : end == first ? current.from() : current.to();
                    int at = wanted.isEmpty() ? end == first ? 0 : steps.size() - 1 : steps.stream().map(FlowStep::id).toList().indexOf(wanted);
                    if (at < 0 && !wanted.isEmpty()) {
                        end.addItem(new StepItem(wanted, "A step that was deleted"));
                        at = end.getItemCount() - 1;
                    }
                    if (at < end.getItemCount()) end.setSelectedIndex(at);
                }
            } finally { filling = false; }
        }

        /** Nothing but the flow and the steps chosen now; the first to the last one is the whole flow. */
        private ProjectFunction part() {
            FlowItem selected = (FlowItem) flow.getSelectedItem();
            ProjectFunction whole = new ProjectFunction("", "", selected.flow.id(), Map.of(), Map.of());
            if (first.getSelectedIndex() <= 0 && last.getSelectedIndex() == selected.flow.steps().size() - 1) return whole;
            return whole.withSteps(((StepItem) first.getSelectedItem()).id, ((StepItem) last.getSelectedItem()).id);
        }

        /** The places that are offered: until broken steps are chosen again those of the whole flow, so that nothing else looks broken. */
        private ProjectFunction shownPart() { return partProblem() == null ? part() : new ProjectFunction("", "", part().flowId(), Map.of(), Map.of()); }

        /** Why the chosen steps cannot be run, or null. */
        private String partProblem() {
            FlowDefinition selected = ((FlowItem) flow.getSelectedItem()).flow;
            ProjectFunction part = part();
            if (part.partProblem(selected).isEmpty()) return null;
            for (JComboBox<StepItem> end : List.of(first, last)) if (!selected.hasStep(((StepItem) end.getSelectedItem()).id)) return "Choose the " + (end == first ? "first" : "last") + " step again: it was deleted from the flow.";
            return first.getSelectedIndex() > last.getSelectedIndex() ? "The first step comes after the last one." : "None of these steps is on.";
        }

        /**
         * The steps that are sent, with the one Corestra would take first. A chosen step that is gone stays chosen and says so.
         *
         * @param narrowed the user just chose other steps: a step that is not among them is given up
         */
        private void fillSteps(boolean narrowed) {
            FlowItem selected = (FlowItem) flow.getSelectedItem();
            StepItem before = lost != null ? lost : (StepItem) decides.getSelectedItem();
            String wanted = before != null ? before.id : current == null ? "" : current.decides();
            decides.removeAllItems();
            decides.putClientProperty("JComponent.outline", null);
            if (selected == null) return;
            List<FlowStep> all = selected.flow.steps(), steps = shownPart().of(selected.flow).steps().stream().filter(FlowStep::enabled).toList();
            List<String> labels = steps.stream().map(step -> (all.indexOf(step) + 1) + " " + step.name()).toList();
            var suggested = dev.nquangit.corestra.scenario.ScenarioPlanner.decider(steps);
            int last = suggested == null ? steps.size() - 1 : steps.indexOf(suggested);
            decides.addItem(new StepItem("", steps.isEmpty() ? "The flow has no enabled step" : (suggested == null ? "The last step: " : "The last one that changes something: ") + labels.get(last)));
            for (int i = 0; i < steps.size(); i++) decides.addItem(new StepItem(steps.get(i).id(), labels.get(i)));
            boolean here = wanted.isEmpty() || steps.stream().anyMatch(step -> step.id().equals(wanted));
            if (!here && !narrowed && current != null && selected.flow.id().equals(current.flowId())) {
                decides.addItem(new StepItem(wanted, "A step that is off or was deleted"));
                decides.putClientProperty("JComponent.outline", "error");
                here = true;
            }
            for (int i = 0; here && i < decides.getItemCount(); i++) if (decides.getItemAt(i).id.equals(wanted)) decides.setSelectedIndex(i);
            lost = here ? null : before;
        }

        /** Reads the places of the chosen steps. @param narrowed the user just chose other steps of the same flow */
        void load(boolean narrowed) {
            cancel();
            String broken = flow.getSelectedItem() == null ? null : partProblem();
            for (JComboBox<StepItem> end : List.of(first, last)) end.putClientProperty("JComponent.outline", end.getSelectedItem() instanceof StepItem step && !((FlowItem) flow.getSelectedItem()).flow.hasStep(step.id) ? "error" : null);
            if (broken != null && narrowed) { // the rows stay until the steps make sense again
                reading = false;
                fail(broken);
                return;
            }
            filling = true;
            try { fillSteps(narrowed); } finally { filling = false; }
            captured = List.of();
            if (flow.getSelectedItem() == null) {
                problem.setForeground(UiPalette.Tone.BAD.foreground());
                problem.setText("The flow of this function is gone. Choose another one.");
                rebuildRows();
                return;
            }
            problem.setForeground(UiPalette.muted());
            problem.setText("Reading flow…");
            setRowsEnabled(false);
            FlowDefinition selected = ((FlowItem) flow.getSelectedItem()).flow;
            ProjectFunction part = shownPart();
            // A function serves every scenario of the project, so it is named after its flow until the user types a name.
            // A part must not take the name of the whole flow: a request header calls a function by its name.
            String suggestion = broken != null ? "" : part.whole() ? selected.name() : first.getSelectedIndex() == last.getSelectedIndex() ? selected.steps().get(first.getSelectedIndex()).name()
                    : selected.steps().get(first.getSelectedIndex()).name() + " to " + selected.steps().get(last.getSelectedIndex()).name();
            if (!suggestion.isEmpty() && current == null && name.getText().equals(suggestedName)) name.setText(suggestedName = ProjectFunction.freeName(suggestion, known));
            reading = true;
            worker = new SwingWorker<>() {
                @Override protected List<String> doInBackground() {
                    boolean manual = source.manual(selected.id());
                    FlowDefinition sent = part.of(selected);
                    Choices read = new Choices(FunctionSlots.params(selected, part, manual), FunctionSlots.returns(sent), FunctionSlots.needs(sent, manual),
                            FunctionSlots.leftOut(selected, part, manual), FunctionSlots.startAgain(selected, part));
                    javax.swing.SwingUtilities.invokeLater(() -> {
                        if (isCancelled()) return;
                        reading = false;
                        FormDialogs.keepUnchanged(shown, () -> show(read, narrowed));
                        if (broken != null) fail(broken);
                    });
                    return FunctionSlots.captured(selected, part); // may take seconds
                }

                @Override protected void done() {
                    if (isCancelled()) return;
                    try {
                        captured = get();
                        fillLeftOut();
                    } catch (Exception exception) {
                        if (!reading) {
                            captured = List.of("not known, because the saved answers could not be compared (" + ScenariosPanel.message(exception) + ")");
                            fillLeftOut();
                            return;
                        }
                        reading = false;
                        choices = new Choices(List.of(), List.of(), List.of());
                        rebuildRows();
                        problem.setForeground(UiPalette.Tone.BAD.foreground());
                        problem.setText("Could not read this flow.");
                    }
                }
            };
            worker.execute();
        }

        private void fail(String text) {
            problem.setForeground(UiPalette.Tone.BAD.foreground());
            problem.setText(text);
        }

        /** New places for the rows. A choice that still fits stays; after a change of the steps the others are named. */
        private void show(Choices read, boolean narrowed) {
            choices = read;
            params.removeIf(row -> row.offered && row.picked == null && read.leftOut.stream().noneMatch(value -> row.stored.equals(ProjectFunction.Slot.variable(value.variable()))));
            Map<Row, FunctionSlots.Choice> before = new LinkedHashMap<>();
            for (List<Row> rows : List.of(params, returns)) for (Row row : rows) {
                if (row.choice() != null) before.put(row, row.choice());
                if (row.choice() != null) row.place = row.choice().label();
                row.gone = false;
                if (narrowed) row.fit(rows == params ? read.params : read.returns);
            }
            rebuildRows();
            if (!narrowed) return;
            for (FunctionSlots.LeftOut value : read.leftOut) if (value.given().isBlank() && given(value) == null && params.stream().noneMatch(row -> value.variable().equals(row.cleared))) params.add(offered(value));
            rebuildRows();
            List<String> gone = new ArrayList<>(lost == null ? List.of() : List.of("the step that decides (" + lost.label + ")"));
            for (List<Row> rows : List.of(params, returns)) for (Row row : rows) if (row.choice() == null && row.place != null) gone.add(row.name + " (" + row.place + ")"); // also those an earlier change took
            List<String> moved = new ArrayList<>();
            before.forEach((row, place) -> {
                if (row.choice() != null && !row.choice().slot().equals(place.slot())) moved.add(row.name + " (" + row.choice().label() + ")");
            });
            dropped.setText((gone.isEmpty() ? "" : "Not among these steps, so no longer chosen: " + String.join(", ", gone))
                    + (gone.isEmpty() || moved.isEmpty() ? "" : "\n") + (moved.isEmpty() ? "" : "Now at the place of the same name in these steps: " + String.join(", ", moved)));
            dropped.setVisible(!dropped.getText().isEmpty());
            panel.revalidate();
        }

        /** The parameter that gives this value, or null. */
        private Row given(FunctionSlots.LeftOut value) {
            return params.stream().filter(row -> row.choice() != null && row.choice().slot().equals(ProjectFunction.Slot.variable(value.variable()))).findFirst().orElse(null);
        }
        private Row offered(FunctionSlots.LeftOut value) {
            String name = value.variable();
            for (int i = 2; taken(name); i++) name = value.variable() + i;
            Row row = new Row(name, ProjectFunction.Slot.variable(value.variable()), false);
            row.offered = true;
            return row;
        }
        private boolean taken(String name) { return params.stream().anyMatch(row -> row.name.equals(name)); }

        /** What the chosen steps get from those left out: values that can be parameters, and values that stay as they were captured. */
        private void fillLeftOut() {
            leftOut.removeAll();
            leftOut.revalidate();
            leftOut.repaint();
            if (choices.leftOut.isEmpty() && captured.isEmpty() && choices.startAgain.isEmpty()) return;
            leftOut.add(header("From the steps left out", null, null));
            for (FunctionSlots.LeftOut value : choices.leftOut) {
                JCheckBox parameter = new JCheckBox(value.variable() + ", set by " + value.step() + (value.given().isBlank() ? "" : ". Its default is sent: " + ChooserPopup.clip(value.given(), 40)), given(value) != null);
                parameter.setToolTipText("Ticked: a parameter of this function gives the value");
                parameter.setAlignmentX(Component.LEFT_ALIGNMENT);
                parameter.setBorder(BorderFactory.createEmptyBorder(2, 7, 2, 7));
                parameter.setName("leftOut " + value.variable());
                parameter.addActionListener(event -> {
                    Row row = given(value);
                    if (parameter.isSelected()) {
                        Row open = params.stream().filter(each -> each.choice() == null && value.variable().equals(each.cleared == null ? each.name : each.cleared)).findFirst().orElse(null);
                        if (open == null) params.add(offered(value));
                        else { open.picked = ProjectFunction.Slot.variable(value.variable()); open.gone = false; open.cleared = null; }
                    } else if (row != null && row.required) row.cleared = value.variable();
                    else params.remove(row);
                    rebuildRows();
                    for (Component each : leftOut.getComponents()) if (parameter.getName().equals(each.getName())) each.requestFocusInWindow(); // it was built again
                });
                leftOut.add(parameter);
            }
            if (!captured.isEmpty()) addText("Sent as captured, although an answer of a step left out gave them:\n" + String.join("\n", captured)
                    + "\nA session still replaces its own cookies and tokens. For the others, add a parameter or an extract and an inject rule in the flow.", UiPalette.Tone.WARN.foreground());
            if (!choices.startAgain.isEmpty()) addText("“Retry flow from start” in " + String.join(", ", choices.startAgain) + " starts again at the first of these steps.", UiPalette.muted());
        }
        private void addText(String text, java.awt.Color colour) {
            WrappedText says = new WrappedText(text, 600);
            says.setForeground(colour);
            says.setBorder(BorderFactory.createEmptyBorder(4, 7, 4, 7));
            says.setAlignmentX(Component.LEFT_ALIGNMENT);
            leftOut.add(says);
        }

        void rebuildRows() {
            slots.removeAll();
            slots.add(leftOut);
            slots.add(header("Parameters", "+ Add parameter", () -> addRow(params, true)));
            params.forEach(row -> slots.add(row.panel(choices.params, params)));
            slots.add(header("Results", "+ Add result", () -> addRow(returns, false)));
            returns.forEach(row -> slots.add(row.panel(choices.returns, returns)));
            slots.revalidate();
            slots.repaint();
            setRowsEnabled(true);
            fillLeftOut();
            showNeeds();
            showCallers();
        }

        /** A request in Repeater names the function and all its parameters, so another name or parameter stops it. */
        void showCallers() {
            if (stored == null) return;
            java.util.Set<String> now = params.stream().map(row -> row.name).collect(java.util.stream.Collectors.toSet());
            List<String> lost = stored.returns().keySet().stream().filter(result -> returns.stream().noneMatch(row -> row.name.equals(result))).toList();
            String text = !name.getText().strip().equals(stored.name()) ? callsWithout(stored, known, "are stopped until they use the new name")
                    : callsWithout(stored, known, "").isEmpty() ? "" // its name is used twice: they are stopped already
                    : !lost.isEmpty() ? "Requests in Repeater that use the result " + String.join(", ", lost) + " of “" + stored.name() + "” are stopped."
                    : !now.equals(stored.params().keySet()) ? "Requests in Repeater that call “" + stored.name() + "” are stopped until they give exactly these parameters." : "";
            if (text.equals(callers.getText())) return;
            callers.setText(text);
            callers.setVisible(!text.isEmpty());
            panel.revalidate();
        }

        /** Names the variables nothing fills in: the flow could not be sent, and it is better known now than at the first run. */
        void showNeeds() {
            if (flow.getSelectedItem() == null) return;
            List<String> open = new ArrayList<>(choices.needs);
            List<String> cut = choices.leftOut.stream().filter(value -> value.given().isBlank()).filter(value -> { Row row = given(value); return row == null || asked && !row.required; }).map(FunctionSlots.LeftOut::variable).toList();
            open.removeAll(choices.leftOut.stream().map(FunctionSlots.LeftOut::variable).toList());
            for (Row row : params) if (row.choice() != null && row.choice().slot().isVariable()) open.remove(row.choice().slot().selector());
            problem.setForeground(UiPalette.Tone.WARN.foreground());
            problem.setText((cut.isEmpty() ? "" : "Nothing gives " + String.join(", ", cut) + " a value" + (asked ? " in this scenario: set a default in the Flow settings, or give the scenario a parameter for it." : ": tick it, or set a default in the Flow settings."))
                    + (open.isEmpty() ? cut.isEmpty() ? " " : "" : (cut.isEmpty() ? "" : "\n") + "The flow also needs " + String.join(", ", open) + ". Add a parameter, or set a default in its Flow settings."));
        }

        void addRow(List<Row> rows, boolean parameter) {
            String value = MessageDialogs.showInputDialog(panel, parameter ? "Parameter name" : "Result name");
            if (value == null || value.isBlank()) return;
            String name = value.strip();
            if (rows.stream().anyMatch(row -> row.name.equals(name))) {
                problem.setForeground(UiPalette.Tone.BAD.foreground());
                problem.setText("That name is already used.");
                return;
            }
            rows.add(new Row(name, null, false));
            rebuildRows();
        }

        String problem() {
            if (name.getText().isBlank()) return "Give the function a name.";
            String typed = name.getText().strip(); // a name that was used twice before this rule may stay
            if ((stored == null || !typed.equals(stored.name())) && known.stream().anyMatch(each -> each.name().equals(typed) && (stored == null || !each.id().equals(stored.id()))))
                return "Another function is named “" + typed + "”. Requests in Repeater call a function by its name, so each needs its own.";
            if (flow.getSelectedItem() == null) return "Choose a flow.";
            String steps = partProblem();
            if (steps != null) return steps;
            if (reading) return "Wait until the flow has been read.";
            for (Row row : params) if (row.choice() == null) return "Connect parameter “" + row.name + "”.";
            for (Row row : returns) if (row.choice() == null) return "Connect result “" + row.name + "”.";
            return null;
        }

        ProjectFunction value() {
            Map<String, ProjectFunction.Slot> paramSlots = new LinkedHashMap<>();
            params.forEach(row -> paramSlots.put(row.name, row.choice().slot()));
            Map<String, ProjectFunction.Slot> returnSlots = new LinkedHashMap<>();
            returns.forEach(row -> returnSlots.put(row.name, row.choice().slot()));
            FlowItem selected = (FlowItem) flow.getSelectedItem();
            ProjectFunction part = part();
            return new ProjectFunction(current == null ? UUID.randomUUID().toString() : current.id(), name.getText().strip(),
                    selected.flow.id(), paramSlots, returnSlots, ((StepItem) decides.getSelectedItem()).id, part.from(), part.to());
        }

        void setRowsEnabled(boolean enabled) {
            for (Row row : params) if (row.combo != null) row.combo.setEnabled(enabled);
            for (Row row : returns) if (row.combo != null) row.combo.setEnabled(enabled);
        }

        void cancel() {
            if (worker != null && !worker.isDone()) worker.cancel(true);
        }

        private JPanel header(String title, String addLabel, Runnable add) {
            JPanel header = new JPanel(new BorderLayout());
            header.setAlignmentX(Component.LEFT_ALIGNMENT);
            JLabel label = new JLabel(title);
            label.setFont(label.getFont().deriveFont(java.awt.Font.BOLD));
            label.setBorder(BorderFactory.createEmptyBorder(8, 7, 4, 7));
            header.add(label, BorderLayout.WEST);
            if (addLabel == null) return header;
            JButton button = StyledButton.ghost(addLabel);
            button.addActionListener(event -> add.run());
            header.add(button, BorderLayout.EAST);
            return header;
        }

        private static void add(JPanel panel, int row, String label, Component field) {
            GridBagConstraints left = new GridBagConstraints();
            left.gridx = 0; left.gridy = row; left.anchor = GridBagConstraints.WEST; left.insets = new Insets(3, 3, 3, 9);
            panel.add(new JLabel(label), left);
            GridBagConstraints right = new GridBagConstraints();
            right.gridx = 1; right.gridy = row; right.weightx = 1; right.fill = GridBagConstraints.HORIZONTAL;
            right.insets = new Insets(3, 3, 3, 3);
            panel.add(field, right);
        }

        final class Row {
            final String name;
            final ProjectFunction.Slot stored;
            final boolean required;
            /** Chosen in this form and not saved yet: adding or removing another row builds all rows again. */
            ProjectFunction.Slot picked;
            /** Its place is not among the chosen steps, so nothing is chosen until the user does; no other place of the same name instead. */
            boolean gone;
            /** The value of a step left out that it gave until the user unticked it, or null. */
            String cleared;
            /** Its place when it last had one. */
            String place;
            /** Added for a value of a step that is left out. */
            boolean offered;
            JComboBox<FunctionSlots.Choice> combo;
            WrappedText preview;

            Row(String name, ProjectFunction.Slot stored, boolean required) {
                this.name = name;
                this.stored = stored;
                this.required = required;
            }

            /** Gives up a chosen place that {@code options} do not have; the stored one comes back when they have it again. */
            void fit(List<FunctionSlots.Choice> options) {
                ProjectFunction.Slot chosen = picked != null ? picked : stored;
                gone = chosen != null && options.stream().noneMatch(choice -> choice.slot().equals(chosen));
            }

            JPanel panel(List<FunctionSlots.Choice> options, List<Row> owner) {
                JPanel row = new JPanel(new ShrinkingGridBagLayout()) {
                    @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
                };
                row.setAlignmentX(Component.LEFT_ALIGNMENT);
                JLabel nameLabel = new JLabel(name + (required ? " *" : ""));
                nameLabel.setToolTipText(Tooltips.text(name));
                java.awt.FontMetrics metrics = nameLabel.getFontMetrics(nameLabel.getFont());
                int widest = java.util.stream.Stream.concat(params.stream(), returns.stream()).mapToInt(each -> metrics.stringWidth(each.name + " *")).max().orElse(0);
                // One width for all names, so the boxes line up; a very long name leaves them half of the row.
                nameLabel.setPreferredSize(new Dimension(Math.min(widest, metrics.charWidth('n') * 32) + 2, nameLabel.getPreferredSize().height));
                combo = new JComboBox<>(new DefaultComboBoxModel<>(options.toArray(FunctionSlots.Choice[]::new)));
                combo.setRenderer(new ChoiceRenderer());
                options.stream().max(java.util.Comparator.comparingInt(choice -> choice.label().length() + choice.preview().length())).ifPresent(combo::setPrototypeDisplayValue); // else it measures every option
                FunctionSlots.Choice best = stored == null ? FunctionSlots.best(options, name)
                        : options.stream().filter(choice -> choice.slot().equals(stored)).findFirst().orElse(null);
                FunctionSlots.Choice kept = picked == null ? null : options.stream().filter(choice -> choice.slot().equals(picked)).findFirst().orElse(null);
                if (kept != null) best = kept;
                if (gone || cleared != null) best = null;
                combo.setSelectedItem(best);
                preview = new WrappedText(best != null ? best.preview() : !options.isEmpty() ? cleared == null && (gone || stored != null) ? "Not connected: its place is in a step that is off, deleted or left out" : "Not connected"
                        : owner == returns ? "Nothing to choose from: the flow has no saved response and extracts no variable. Run it once, or add an extract rule."
                        : "Nothing to choose from: the flow has no field or variable to fill in.", 200);
                preview.setForeground(best == null ? UiPalette.Tone.BAD.foreground() : UiPalette.muted());
                combo.addActionListener(event -> {
                    FunctionSlots.Choice choice = choice();
                    picked = choice == null ? null : choice.slot();
                    gone = false; cleared = null;
                    preview.setText(choice == null ? "Not connected" : choice.preview());
                    preview.setForeground(choice == null ? UiPalette.Tone.BAD.foreground() : UiPalette.muted());
                    showNeeds();
                    fillLeftOut();
                });
                GridBagConstraints left = new GridBagConstraints();
                left.gridx = 0; left.gridy = 0; left.gridheight = 2; left.anchor = GridBagConstraints.NORTHWEST;
                left.insets = new Insets(4, 7, 4, 8); left.weightx = 0;
                row.add(nameLabel, left);
                GridBagConstraints connect = new GridBagConstraints();
                connect.gridx = 1; connect.gridy = 0; connect.fill = GridBagConstraints.HORIZONTAL;
                connect.weightx = 1; connect.insets = new Insets(3, 0, 1, 3);
                row.add(combo, connect);
                GridBagConstraints hint = new GridBagConstraints();
                hint.gridx = 1; hint.gridy = 1; hint.fill = GridBagConstraints.HORIZONTAL;
                hint.insets = new Insets(0, 3, 3, 3);
                row.add(preview, hint);
                if (!required) {
                    JButton remove = StyledButton.ghost("×");
                    remove.setToolTipText(Tooltips.text("Remove " + name));
                    remove.addActionListener(event -> { owner.remove(this); rebuildRows(); });
                    GridBagConstraints end = new GridBagConstraints();
                    end.gridx = 2; end.gridy = 0; end.gridheight = 2; end.insets = new Insets(3, 1, 3, 4);
                    row.add(remove, end);
                }
                return row;
            }

            FunctionSlots.Choice choice() { return combo == null ? null : (FunctionSlots.Choice) combo.getSelectedItem(); }
        }
    }

    /** @param startAgain steps whose “Retry flow from start” means the first of the chosen steps */
    record Choices(List<FunctionSlots.Choice> params, List<FunctionSlots.Choice> returns, List<String> needs, List<FunctionSlots.LeftOut> leftOut, List<String> startAgain) {
        Choices(List<FunctionSlots.Choice> params, List<FunctionSlots.Choice> returns, List<String> needs) { this(params, returns, needs, List.of(), List.of()); }
    }
    record StepItem(String id, String label) { @Override public String toString() { return label; } }
    private record FlowItem(FlowDefinition flow, String label) { @Override public String toString() { return label; } }

    private static final class ChoiceRenderer extends javax.swing.DefaultListCellRenderer {
        @Override public Component getListCellRendererComponent(javax.swing.JList<?> list, Object value, int index,
                                                                 boolean selected, boolean focus) {
            return super.getListCellRendererComponent(list, value instanceof FunctionSlots.Choice choice
                            ? choice.label() + (index < 0 || choice.preview().isBlank() ? "" : "  =  " + choice.preview()) : "Not connected",
                    index, selected, focus);
        }
    }
}
