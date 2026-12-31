package dev.nquangit.corestra.actions;

import dev.nquangit.corestra.ui.component.MessageDialogs;
import burp.api.montoya.http.message.HttpRequestResponse;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.proxy.ProxyHttpRequestResponse;
import burp.api.montoya.ui.contextmenu.MessageEditorHttpRequestResponse;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowGroup;
import dev.nquangit.corestra.flow.FlowGroups;
import dev.nquangit.corestra.manual.ManualFlowImporter;
import dev.nquangit.corestra.ui.component.ChooserPopup;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.flowise.FlowRuleAnalysisAction;
import dev.nquangit.corestra.ui.flowise.FlowWorkspaceController;

import javax.swing.JOptionPane;
import javax.swing.SwingWorker;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Sends captured Burp requests into a Flowise or Manual Testing flow. Shared by the context menu
 * and the hotkeys: every request becomes a step, two or more are auto-correlated, and a short
 * non-modal toast confirms. Must be called on the EDT.
 */
public final class FlowSender {
    private final FlowWorkspaceController flowise;
    private final FlowWorkspaceController manual;
    private final Runnable manualGuard;
    private final Runnable showManualTesting;
    private final java.util.function.Supplier<List<FlowGroup>> manualGroups;
    private final java.util.function.Consumer<List<FlowGroup>> saveManualGroups;
    private final java.util.function.Supplier<List<ProxyHttpRequestResponse>> proxyHistory;

    /**
     * @param flowise Flowise workspace
     * @param manual optional Manual Testing workspace
     * @param manualGuard optional check run before changing manual flows (throws when busy)
     * @param showManualTesting optional callback that brings Manual Testing to front
     */
    public FlowSender(FlowWorkspaceController flowise, FlowWorkspaceController manual, Runnable manualGuard,
                      Runnable showManualTesting) {
        this(flowise, manual, manualGuard, showManualTesting, List::of, groups -> { }, List::of);
    }

    /**
     * @param manualGroups Manual Testing flow groups (labels "Group → Flow", new request groups)
     * @param saveManualGroups stores Manual Testing flow groups
     * @param proxyHistory Burp's Proxy history, read off the EDT to find the order requests were sent in
     */
    public FlowSender(FlowWorkspaceController flowise, FlowWorkspaceController manual, Runnable manualGuard,
                      Runnable showManualTesting, java.util.function.Supplier<List<FlowGroup>> manualGroups,
                      java.util.function.Consumer<List<FlowGroup>> saveManualGroups,
                      java.util.function.Supplier<List<ProxyHttpRequestResponse>> proxyHistory) {
        this.proxyHistory = Objects.requireNonNull(proxyHistory, "proxyHistory");
        this.manualGroups = Objects.requireNonNull(manualGroups, "manualGroups");
        this.saveManualGroups = Objects.requireNonNull(saveManualGroups, "saveManualGroups");
        this.flowise = Objects.requireNonNull(flowise, "flowise");
        this.manual = manual;
        this.manualGuard = manualGuard == null ? () -> { } : manualGuard;
        this.showManualTesting = showManualTesting == null ? () -> { } : showManualTesting;
    }

    public FlowWorkspaceController flowise() {
        return flowise;
    }

    /** Manual Testing workspace, or {@code null} when not wired. */
    public FlowWorkspaceController manual() {
        return manual;
    }

    /**
     * Lets the user pick the destination: a popup at {@code anchor} listing {@code target}'s flows (active
     * one first) plus "New ... flow"; without a visible anchor, the same choice in a dialog.
     */
    public void choose(FlowWorkspaceController target, List<HttpRequestResponse> pairs, Component anchor) {
        String title = target == manual ? "Send to Manual Testing" : "Add to Corestra Flow";
        List<ChooserPopup.Option> options = destinations(target, pairs, anchor);
        if (target == manual && pairs.size() > 1) {
            options.add(new ChooserPopup.Option(GROUP_LABEL, "", false, true, () -> sendAsGroup(pairs, anchor)));
        }
        String subtitle = pairs.size() == 1 ? describe(pairs.getFirst()) : pairs.size() + " requests";
        if (ChooserPopup.show(anchor, title, subtitle, options)) {
            return;
        }
        Object picked = MessageDialogs.showInputDialog(anchor, "Destination", title, JOptionPane.PLAIN_MESSAGE,
                null, options.stream().map(ChooserPopup.Option::label).toArray(), options.getFirst().label());
        options.stream().filter(o -> o.label().equals(picked)).findFirst().ifPresent(o -> o.onPick().run());
    }

    /** One row per flow of {@code target}, the open one first and marked, then "New … flow…". */
    List<ChooserPopup.Option> destinations(FlowWorkspaceController target, List<HttpRequestResponse> pairs, Component anchor) {
        String newLabel = target == manual ? "New manual flow…" : "New Flowise flow…";
        List<FlowGroup> groups = target == manual ? manualGroups.get() : FlowGroups.current(); // once, not per flow
        List<FlowDefinition> flows = new ArrayList<>(target.flows());
        FlowDefinition active = target.activeFlow();
        if (active != null && flows.removeIf(flow -> flow.id().equals(active.id()))) {
            flows.addFirst(active);
        }
        List<ChooserPopup.Option> options = new ArrayList<>();
        for (FlowDefinition flow : flows) {
            boolean current = active != null && flow.id().equals(active.id());
            options.add(new ChooserPopup.Option(FlowGroups.displayName(flow, groups),
                    flow.steps().size() + (flow.steps().size() == 1 ? " step" : " steps") + (current ? " \u00b7 open" : ""),
                    current, false, () -> send(target, flow.id(), pairs, anchor)));
        }
        options.add(new ChooserPopup.Option(newLabel, "", false, true, () -> send(target, null, pairs, anchor)));
        return options;
    }

    /** Menu label of "one flow per request, in a new group". */
    public static final String GROUP_LABEL = "One flow per request, in a new group…";

    /** "Group → Flow" with the groups of {@code target} (Flowise or Manual Testing). */
    public String label(FlowWorkspaceController target, FlowDefinition flow) {
        return target == manual && manual != null ? FlowGroups.displayName(flow, manualGroups.get()) : FlowGroups.displayName(flow);
    }

    /**
     * Sends every request into its own new Manual Testing flow (one step each), all in one new group named by the
     * user. Nothing is sent over the network; no rules are correlated across the flows.
     */
    public void sendAsGroup(List<HttpRequestResponse> selected, Component anchor) {
        if (manual == null || selected.isEmpty()) {
            return;
        }
        inSentOrder(selected, order -> addAsGroup(order, anchor));
    }

    private void addAsGroup(SentOrder order, Component anchor) {
        try {
            manualGuard.run();
            String name = (String) MessageDialogs.showInputDialog(anchor, "Group name", "New manual group",
                    JOptionPane.PLAIN_MESSAGE, null, null, "Requests");
            if (name == null || name.isBlank()) {
                return;
            }
            List<String> ids = addAsGroup(name, order.pairs());
            showManualTesting.run();
            Toast.show(anchor, "Corestra: added " + ids.size() + " manual flows in group " + name.strip());
            if (!order.note().isEmpty()) {
                Toast.warn(anchor, order.note());
            }
        } catch (RuntimeException exception) {
            MessageDialogs.showMessageDialog(anchor, exception.getMessage(), "Corestra", JOptionPane.ERROR_MESSAGE);
        }
    }

    /** One new manual flow per request (one step each) in a new group {@code name}; returns the flow ids, first one opened. */
    List<String> addAsGroup(String name, List<HttpRequestResponse> pairs) {
        List<FlowDefinition> flows = new ArrayList<>();
        for (HttpRequestResponse pair : pairs) {
            flows.add(asFlow(pair));
        }
        List<String> ids = flows.stream().map(FlowDefinition::id).toList();
        List<FlowGroup> groups = manualGroups.get();
        // Group first: the Manual tab strip lays the flows out in it as soon as they are added.
        saveManualGroups.accept(FlowGroups.add(groups, new FlowGroup(UUID.randomUUID().toString(), name.strip(),
                groups.size() % FlowGroup.COLORS, false, ids)));
        try {
            manual.addFlows(flows);
        } catch (RuntimeException refused) {
            saveManualGroups.accept(groups); // no group without its flows
            throw refused;
        }
        for (int i = 0; i < flows.size(); i++) {
            manual.setCapturedResponse(flows.get(i).steps().getFirst().id(), pairs.get(i).response());
        }
        manual.setActiveFlow(flows.getFirst());
        return ids;
    }

    /** A request as a manual flow with one step, not stored. */
    public static FlowDefinition asFlow(HttpRequestResponse pair) {
        return new FlowDefinition(UUID.randomUUID().toString(), CaptureRequestIntoFlowAction.defaultName(pair.request()), "", true,
                List.of(CaptureRequestIntoFlowAction.step(pair)), null, null, null);
    }

    /** Stores {@code flow} in the manual group {@code name}, made when there is none; the open flow stays. Returns what takes it back. */
    public Runnable keep(FlowDefinition flow, HttpRequestResponse pair, String name) {
        manualGuard.run();
        List<FlowGroup> groups = manualGroups.get();
        FlowGroup group = groups.stream().filter(each -> each.name().equals(name)).findFirst().orElse(null);
        saveManualGroups.accept(group == null ? FlowGroups.add(groups, new FlowGroup(UUID.randomUUID().toString(), name, groups.size() % FlowGroup.COLORS, false, List.of(flow.id())))
                : FlowGroups.assign(groups, flow.id(), group.id()));
        try {
            manual.addFlow(flow);
        } catch (RuntimeException refused) {
            saveManualGroups.accept(groups);
            throw refused;
        }
        manual.setCapturedResponse(flow.steps().getFirst().id(), pair.response());
        return () -> {
            manualGuard.run();
            if (!manual.flows().contains(flow)) {
                if (manual.flows().stream().noneMatch(each -> each.id().equals(flow.id()))) return;
                throw new IllegalStateException("it was changed since");
            }
            manual.removeFlow(flow);
            saveManualGroups.accept(FlowGroups.unassign(manualGroups.get(), flow.id()));
        };
    }

    static String describe(HttpRequestResponse pair) {
        return CaptureRequestIntoFlowAction.defaultName(pair.request());
    }

    /**
     * Appends the requests, in the order they were sent, to flow {@code flowId} (a new, prompted one when null) and
     * auto-correlates 2+ steps.
     */
    public void send(FlowWorkspaceController target, String flowId, List<HttpRequestResponse> selected, Component anchor) {
        if (selected.isEmpty()) {
            return;
        }
        inSentOrder(selected, order -> add(target, flowId, order, anchor));
    }

    /**
     * Hands the selected requests to {@code next} on the EDT in the order they were sent. Proxy history is read off the
     * EDT; {@link SentOrder#note()} must reach the user when that order is not known.
     */
    void inSentOrder(List<HttpRequestResponse> selected, java.util.function.Consumer<SentOrder> next) {
        if (selected.size() < 2) {
            next.accept(new SentOrder(selected, ""));
            return;
        }
        new SwingWorker<SentOrder, Void>() {
            @Override
            protected SentOrder doInBackground() {
                return SentOrder.of(selected, proxyHistory);
            }

            @Override
            protected void done() {
                SentOrder order;
                try {
                    order = get();
                } catch (Exception failure) {
                    Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                    order = new SentOrder(selected, "Proxy history could not be read (" + cause.getMessage() + ")");
                }
                if (!order.note().isEmpty()) {
                    CorestraLog.warn(CorestraLog.Area.EXTENSION, "Add requests", order.note(), "");
                }
                next.accept(order);
            }
        }.execute();
    }

    private void add(FlowWorkspaceController target, String flowId, SentOrder order, Component anchor) {
        List<HttpRequestResponse> pairs = order.pairs();
        boolean toManual = target == manual;
        String kind = toManual ? "Manual flow" : "Flowise flow";
        try {
            if (toManual) {
                manualGuard.run();
            }
            String id = flowId;
            List<String> stepIds;
            CaptureRequestIntoFlowAction capture = new CaptureRequestIntoFlowAction(target);
            if (id != null) {
                stepIds = capture.captureAll(id, pairs);
            } else {
                String name = (String) MessageDialogs.showInputDialog(anchor, kind + " name", "New " + kind.toLowerCase(),
                        JOptionPane.PLAIN_MESSAGE, null, null,
                        CaptureRequestIntoFlowAction.defaultName(pairs.getFirst().request()));
                if (name == null || name.isBlank()) {
                    return;
                }
                FlowDefinition flow = new FlowDefinition(UUID.randomUUID().toString(), name.strip(), "", true,
                        List.of(), null, null, null);
                stepIds = capture.add(flow, pairs);
                id = flow.id();
            }
            if (toManual) {
                showManualTesting.run();
            }
            String flowName = flowName(target, id);
            Toast.show(anchor, "Corestra: added " + stepIds.size() + (stepIds.size() == 1 ? " request" : " requests")
                    + " to " + kind.toLowerCase() + " " + flowName);
            // Manual Testing shows applied inject rules as {{placeholders}} in the editor, so edits stay visible.
            java.util.function.BinaryOperator<FlowDefinition> finish = toManual ? new ManualFlowImporter()::inlineChangedInjectRules : (before, after) -> after;
            if (stepIds.size() >= 2) FlowRuleAnalysisAction.autoApply(null, target, id, stepIds, finish, order.note());
            else FlowRuleAnalysisAction.askOneTime(null, target, id, finish, false);
        } catch (RuntimeException exception) {
            MessageDialogs.showMessageDialog(anchor, exception.getMessage(), "Corestra", JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * The editor's request when there is one (a new Repeater tab holds none that can be read), else the selected entries
     * that carry a request, as listed. Runs whenever the context menu opens, so the order they were sent in is looked up
     * only once a destination is picked ({@link #inSentOrder}).
     */
    static List<HttpRequestResponse> collect(Optional<MessageEditorHttpRequestResponse> editor,
                                             List<HttpRequestResponse> selected) {
        List<HttpRequestResponse> result = new ArrayList<>();
        editor.ifPresent(e -> {
            HttpRequestResponse rr = e.requestResponse();
            if (rr != null && readable(rr.request())) {
                result.add(rr);
            }
        });
        if (result.isEmpty() && selected != null) {
            for (HttpRequestResponse rr : selected) {
                if (rr.request() != null) {
                    result.add(rr);
                }
            }
        }
        return result;
    }

    /** Whether {@code request} has a request line: Burp throws for the empty one of a new Repeater tab. */
    static boolean readable(HttpRequest request) {
        try {
            if (request == null) return false;
            request.method();
            request.path();
            return true;
        } catch (RuntimeException empty) {
            return false;
        }
    }

    private static String flowName(FlowWorkspaceController target, String id) {
        return target.flows().stream().filter(flow -> flow.id().equals(id)).map(FlowDefinition::name)
                .findFirst().orElse("");
    }
}
