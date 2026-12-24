package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.scenario.FunctionSlots;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFlows;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.util.UniqueLabels;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Edits a project function and connects its named parameters/results to a flow. */
final class FunctionDialog {
    private FunctionDialog() { }

    static Optional<ProjectFunction> show(Component parent, ProjectFunction current, Scenario.Fn required,
                                          ScenarioFlows source) {
        List<FlowDefinition> flows = source.all();
        if (flows.isEmpty()) {
            MessageDialogs.showMessageDialog(parent, "Create a flow in Flowise or Manual Testing first.", "Function", javax.swing.JOptionPane.INFORMATION_MESSAGE);
            return Optional.empty();
        }
        Editor editor = new Editor(current, required, flows, source);
        while (FormDialogs.showForm(parent, editor.panel, current == null ? "New function from a flow" : "Edit function",
                "scenario.projectFunction")) {
            String problem = editor.problem();
            if (problem != null) {
                editor.problem.setText(problem);
                continue;
            }
            return Optional.of(editor.value());
        }
        editor.cancel();
        return Optional.empty();
    }

    private static final class Editor {
        final JPanel panel = new JPanel(new BorderLayout(0, 7));
        final JTextField name = new JTextField(28);
        final JComboBox<FlowItem> flow;
        final JPanel slots = new JPanel();
        final JLabel problem = new JLabel(" ");
        final List<Row> params = new ArrayList<>();
        final List<Row> returns = new ArrayList<>();
        final ProjectFunction current;
        final List<FlowDefinition> flows;
        final ScenarioFlows source;
        SwingWorker<Choices, Void> worker;
        String suggestedName = "";
        Choices choices = new Choices(List.of(), List.of(), List.of());

        Editor(ProjectFunction current, Scenario.Fn required, List<FlowDefinition> flows, ScenarioFlows source) {
            this.source = source;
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
                        : items[i].flow.steps().stream().anyMatch(dev.nquangit.corestra.flow.FlowStep::enabled);
                if (first) flow.setSelectedIndex(i);
            }
            JPanel head = new JPanel(new GridBagLayout());
            add(head, 0, "Name", name);
            add(head, 1, "Flow", flow);
            panel.add(head, BorderLayout.NORTH);
            slots.setLayout(new BoxLayout(slots, BoxLayout.Y_AXIS));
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
            flow.addActionListener(event -> load());
            load();
        }

        void load() {
            cancel();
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
            // A function serves every scenario of the project, so it is named after its flow until the user types a name.
            if (current == null && name.getText().equals(suggestedName)) name.setText(suggestedName = selected.name());
            worker = new SwingWorker<>() {
                @Override protected Choices doInBackground() {
                    boolean manual = source.manual(selected.id());
                    return new Choices(FunctionSlots.params(selected, manual), FunctionSlots.returns(selected), FunctionSlots.needs(selected, manual));
                }

                @Override protected void done() {
                    if (isCancelled()) return;
                    try {
                        choices = get();
                        rebuildRows();
                        return;
                    } catch (Exception exception) {
                        choices = new Choices(List.of(), List.of(), List.of());
                        rebuildRows();
                        problem.setForeground(UiPalette.Tone.BAD.foreground());
                        problem.setText("Could not read this flow.");
                    }
                }
            };
            worker.execute();
        }

        void rebuildRows() {
            slots.removeAll();
            slots.add(header("Parameters", "+ Add parameter", () -> addRow(params, true)));
            params.forEach(row -> slots.add(row.panel(choices.params, params)));
            slots.add(header("Results", "+ Add result", () -> addRow(returns, false)));
            returns.forEach(row -> slots.add(row.panel(choices.returns, returns)));
            slots.revalidate();
            slots.repaint();
            setRowsEnabled(true);
            showNeeds();
        }

        /** Names the variables nothing fills in: the flow could not be sent, and it is better known now than at the first run. */
        void showNeeds() {
            if (flow.getSelectedItem() == null) return;
            List<String> open = new ArrayList<>(choices.needs);
            for (Row row : params) if (row.choice() != null && row.choice().slot().isVariable()) open.remove(row.choice().slot().selector());
            problem.setForeground(UiPalette.Tone.WARN.foreground());
            problem.setText(open.isEmpty() ? " " : "The flow also needs " + String.join(", ", open) + ". Add a parameter, or set a default in its Flow settings.");
            problem.setToolTipText(open.isEmpty() ? null : Tooltips.text(problem.getText()));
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
            if (flow.getSelectedItem() == null) return "Choose a flow.";
            if (worker != null && !worker.isDone()) return "Wait until the flow has been read.";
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
            return new ProjectFunction(current == null ? UUID.randomUUID().toString() : current.id(), name.getText().strip(),
                    selected.flow.id(), paramSlots, returnSlots);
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
            JButton button = StyledButton.ghost(addLabel);
            button.addActionListener(event -> add.run());
            header.add(label, BorderLayout.WEST);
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

        private final class Row {
            final String name;
            final ProjectFunction.Slot stored;
            final boolean required;
            JComboBox<FunctionSlots.Choice> combo;
            JLabel preview;

            Row(String name, ProjectFunction.Slot stored, boolean required) {
                this.name = name;
                this.stored = stored;
                this.required = required;
            }

            JPanel panel(List<FunctionSlots.Choice> options, List<Row> owner) {
                JPanel row = new JPanel(new GridBagLayout());
                row.setAlignmentX(Component.LEFT_ALIGNMENT);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 62));
                JLabel nameLabel = new JLabel(name + (required ? " *" : ""));
                combo = new JComboBox<>(new DefaultComboBoxModel<>(options.toArray(FunctionSlots.Choice[]::new)));
                combo.setRenderer(new ChoiceRenderer());
                FunctionSlots.Choice best = stored == null ? FunctionSlots.best(options, name)
                        : options.stream().filter(choice -> choice.slot().equals(stored)).findFirst().orElse(null);
                combo.setSelectedItem(best);
                preview = new JLabel(best != null ? best.preview() : !options.isEmpty() ? "Not connected"
                        : owner == returns ? "Nothing to choose from: the flow has no saved response and extracts no variable. Run it once, or add an extract rule."
                        : "Nothing to choose from: the flow has no field or variable to fill in.");
                preview.setForeground(best == null ? UiPalette.Tone.BAD.foreground() : UiPalette.muted());
                preview.setToolTipText(Tooltips.text(preview.getText()));
                combo.addActionListener(event -> {
                    FunctionSlots.Choice choice = choice();
                    preview.setText(choice == null ? "Not connected" : choice.preview());
                    preview.setForeground(choice == null ? UiPalette.Tone.BAD.foreground() : UiPalette.muted());
                    showNeeds();
                });
                GridBagConstraints left = new GridBagConstraints();
                left.gridx = 0; left.gridy = 0; left.gridheight = 2; left.anchor = GridBagConstraints.NORTHWEST;
                left.insets = new Insets(4, 7, 4, 8); left.weightx = 0.28;
                row.add(nameLabel, left);
                GridBagConstraints connect = new GridBagConstraints();
                connect.gridx = 1; connect.gridy = 0; connect.fill = GridBagConstraints.HORIZONTAL;
                connect.weightx = 0.72; connect.insets = new Insets(3, 0, 1, 3);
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

    private record Choices(List<FunctionSlots.Choice> params, List<FunctionSlots.Choice> returns, List<String> needs) { }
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
