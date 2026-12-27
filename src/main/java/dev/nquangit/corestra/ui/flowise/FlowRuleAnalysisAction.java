package dev.nquangit.corestra.ui.flowise;

import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.intel.flow.CorrelationSuggestion;
import dev.nquangit.corestra.intel.flow.FlowRuleAutoApplier;
import dev.nquangit.corestra.intel.flow.OneTimeValues;

import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BinaryOperator;
import java.util.function.Consumer;

/**
 * "Analyze &amp; apply rules": correlates values across a flow's steps and adds the matching
 * extract/inject rules. Analysis is offline and runs off the EDT; conflicts with existing rules are
 * listed for confirmation and never applied silently.
 */
public final class FlowRuleAnalysisAction {
    private static final String TITLE = "Analyze & apply rules";
    private static final String[] OPTIONS = {"Apply new only", "Apply all, overwrite conflicts", "Change nothing"};

    private FlowRuleAnalysisAction() {
    }

    /**
     * Analyses every step of {@code flow}, asks about conflicts, then applies.
     *
     * @param parent dialog owner
     * @param controller workspace that owns the flow
     * @param flow flow to analyse
     */
    public static void run(Component parent, FlowWorkspaceController controller, FlowDefinition flow) {
        run(parent, controller, flow, (before, after) -> after);
    }

    /**
     * Same as {@link #run(Component, FlowWorkspaceController, FlowDefinition)}, with {@code finish}
     * post-processing the applied flow (before, after) before it is saved.
     */
    public static void run(Component parent, FlowWorkspaceController controller, FlowDefinition flow,
                           BinaryOperator<FlowDefinition> finish) {
        if (flow == null) {
            return;
        }
        analyze(parent, flow, List.of(), plan -> {
            if (plan.isEmpty() && askOneTime(parent, controller, flow.id(), finish, true)) return;
            if (plan.isEmpty()) {
                MessageDialogs.showMessageDialog(parent, "No new extract/inject rules found." + lowNote(plan),
                        TITLE, JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            boolean includeConflicts = false;
            if (!plan.conflicts().isEmpty()) {
                int choice = MessageDialogs.showOptionDialog(parent, conflictPanel(flow, plan), TITLE,
                        JOptionPane.YES_NO_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE, null, OPTIONS, OPTIONS[0]);
                if (choice != 0 && choice != 1) {
                    return;
                }
                includeConflicts = choice == 1;
            }
            askOneTime(parent, controller, flow.id(), finish, true);
            apply(parent, controller, flow, plan, includeConflicts, -1, finish, "");
        });
    }

    /**
     * Correlates freshly captured steps against the rest of the flow and applies clean suggestions
     * (conflicts are skipped and counted), then shows a summary.
     *
     * @param parent dialog owner
     * @param controller workspace that owns the flow
     * @param flowId flow the steps were added to
     * @param newStepIds ids of the added steps
     */
    public static void autoApply(Component parent, FlowWorkspaceController controller, String flowId,
                                 List<String> newStepIds) {
        autoApply(parent, controller, flowId, newStepIds, (before, after) -> after, "");
    }

    /** {@link #autoApply(Component, FlowWorkspaceController, String, List)} with a post-apply {@code finish} and a {@code note} added to the summary (may be empty). */
    public static void autoApply(Component parent, FlowWorkspaceController controller, String flowId,
                                 List<String> newStepIds, BinaryOperator<FlowDefinition> finish, String note) {
        FlowDefinition flow = current(controller, flowId);
        if (flow == null || newStepIds.isEmpty()) {
            return;
        }
        analyze(parent, flow, newStepIds, plan -> {
            // First, or the same field would also be matched as a value of an earlier request.
            String renewed = askOneTime(parent, controller, flowId, finish, false) ? "The ids you chose are made new for each request, by one more rule per request." : "";
            apply(parent, controller, flow, plan, false, newStepIds.size(), finish, renewed + (renewed.isEmpty() || note.isEmpty() ? "" : "\n\n") + note);
        });
    }

    /** Fields the user wants sent as captured, by flow id; until Burp closes. */
    private static final java.util.Map<String, java.util.Set<String>> KEPT = new java.util.HashMap<>();

    /**
     * Offers to make ids such as X-Request-Id new for every request, when each captured request had its own.
     *
     * @param again also ask about fields the user already chose to keep
     * @return whether the flow was changed
     */
    public static boolean askOneTime(Component parent, FlowWorkspaceController controller, String flowId, BinaryOperator<FlowDefinition> finish, boolean again) {
        FlowDefinition flow = current(controller, flowId);
        if (flow == null) return false;
        java.util.Set<String> kept = KEPT.computeIfAbsent(flowId, ignored -> new java.util.HashSet<>());
        List<OneTimeValues.Field> fields = OneTimeValues.find(flow).stream().filter(field -> again || !kept.contains(field.place())).toList();
        if (fields.isEmpty()) return false;
        if (!MessageDialogs.ask(parent, oneTimeQuestion(fields, OneTimeValues.signature(flow, fields)), "Send a new one each time?", "New one each time", "Send as captured")) {
            fields.forEach(field -> kept.add(field.place()));
            return false;
        }
        FlowDefinition now = current(controller, flowId);
        if (now == null) return false;
        controller.updateFlow(finish.apply(now, OneTimeValues.apply(now, fields)));
        return true;
    }

    static String oneTimeQuestion(List<OneTimeValues.Field> fields, String signature) {
        StringBuilder text = new StringBuilder("The captured requests each have their own value here, and no saved answer gave it:\n");
        fields.forEach(field -> text.append("\n   ").append(field.place()).append(", in ").append(field.stepIds().size()).append(field.stepIds().size() == 1 ? " request" : " requests"));
        return text.append("\n\nA server that accepts such a value only once refuses the captured one. Send a new one each time? This adds one inject rule per request, which you can edit or remove.")
                .append(signature.isEmpty() ? "" : "\n\nThese requests also carry " + signature + ", which looks like a signature. If it covers one of these values, a new value makes the server refuse the request: then send them as captured.").toString();
    }

    private static void analyze(Component parent, FlowDefinition flow, List<String> stepIds,
                                Consumer<FlowRuleAutoApplier.Plan> onDone) {
        new SwingWorker<FlowRuleAutoApplier.Plan, Void>() {
            @Override
            protected FlowRuleAutoApplier.Plan doInBackground() {
                return new FlowRuleAutoApplier().analyze(flow, stepIds);
            }

            @Override
            protected void done() {
                FlowRuleAutoApplier.Plan plan;
                try {
                    plan = get();
                } catch (Exception exception) {
                    Throwable cause = exception.getCause() == null ? exception : exception.getCause();
                    MessageDialogs.showMessageDialog(parent, "Analysis failed: " + cause.getMessage(), TITLE,
                            JOptionPane.ERROR_MESSAGE);
                    return;
                }
                onDone.accept(plan); // a refused save tells the user itself
            }
        }.execute();
    }

    private static void apply(Component parent, FlowWorkspaceController controller, FlowDefinition analysed,
                              FlowRuleAutoApplier.Plan plan, boolean includeConflicts, int stepsAdded,
                              BinaryOperator<FlowDefinition> finish, String note) {
        // Apply to the flow as it is now; the applier re-checks slots and variables against it.
        FlowDefinition flow = current(controller, analysed.id());
        if (flow == null) {
            return;
        }
        FlowRuleAutoApplier.Result result = new FlowRuleAutoApplier().apply(flow, plan, includeConflicts);
        if (result.extractRules() + result.injectRules() > 0) {
            controller.updateFlow(finish.apply(flow, result.flow()));
        }
        MessageDialogs.showMessageDialog(parent, summary(stepsAdded, result, plan) + (note.isEmpty() ? "" : "\n\n" + note), TITLE,
                JOptionPane.INFORMATION_MESSAGE);
    }

    static String summary(int stepsAdded, FlowRuleAutoApplier.Result result, FlowRuleAutoApplier.Plan plan) {
        StringBuilder text = new StringBuilder();
        if (stepsAdded >= 0) {
            text.append(stepsAdded).append(stepsAdded == 1 ? " step added, " : " steps added, ");
        }
        text.append(result.extractRules()).append(" extract rule").append(result.extractRules() == 1 ? "" : "s")
                .append(" + ").append(result.injectRules()).append(" inject rule")
                .append(result.injectRules() == 1 ? "" : "s")
                .append(" applied — review them in the Rules tab.");
        if (result.skipped() > 0) {
            text.append("\n").append(result.skipped())
                    .append(" suggestion(s) skipped because they conflict with existing rules;")
                    .append(" use Analyze & apply rules… on the flow to review them.");
        }
        return text.append(lowNote(plan)).toString();
    }

    private static String lowNote(FlowRuleAutoApplier.Plan plan) {
        return plan.lowConfidence() == 0 ? ""
                : "\n" + plan.lowConfidence() + " low-confidence match(es) left out; Suggest on a step lists them.";
    }

    private static JPanel conflictPanel(FlowDefinition flow, FlowRuleAutoApplier.Plan plan) {
        int conflicts = plan.conflicts().size();
        JPanel panel = new JPanel(new BorderLayout(0, 6));
        panel.add(new JLabel((plan.items().size() - conflicts) + " new rule(s) apply cleanly; " + conflicts
                + " conflict with existing rules"), BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(new JList<>(conflictLines(flow, plan).toArray(String[]::new)));
        scroll.setPreferredSize(new Dimension(720, Math.min(320, 40 + conflicts * 20)));
        panel.add(scroll, BorderLayout.CENTER);
        return panel;
    }

    /** One readable line per conflict: target step · location ← producer step: what it would change. */
    static List<String> conflictLines(FlowDefinition flow, FlowRuleAutoApplier.Plan plan) {
        List<String> lines = new ArrayList<>();
        for (FlowRuleAutoApplier.Item item : plan.conflicts()) {
            CorrelationSuggestion suggestion = item.suggestion();
            lines.add(FlowLabels.stepLabel(flow, item.targetStepId()) + " · " + suggestion.location() + "  ←  "
                    + FlowLabels.stepLabel(flow, suggestion.producerStepId()) + ": " + item.conflict());
        }
        return lines;
    }

    private static FlowDefinition current(FlowWorkspaceController controller, String flowId) {
        return controller.flows().stream().filter(flow -> flow.id().equals(flowId)).findFirst().orElse(null);
    }
}
