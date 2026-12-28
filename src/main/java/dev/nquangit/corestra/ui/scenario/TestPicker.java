package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.scenario.FlowFit;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.ui.component.FormDialogs;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.util.List;
import java.util.function.Function;

/** Chooses scenarios for one flow. Every scenario is listed: ready, still needing something, or why it does not fit. */
final class TestPicker extends JPanel {
    /** @param label unique */
    record FlowItem(FlowDefinition flow, String label) { @Override public String toString() { return label; } }
    /** @param already tests of this flow with this scenario */
    record Choice(FlowFit.Fit fit, long already) { }
    record Chosen(FlowDefinition flow, List<Scenario> scenarios) { }

    private final JComboBox<FlowItem> flow;
    private final Function<FlowDefinition, List<Choice>> read;
    private final String preferred;
    private final JPanel body = new JPanel(new BorderLayout());
    private PickList<Choice> list;
    /** Why the scenario the user came with is not ticked; blank = it is, or there is none. */
    private String unfit = "";
    private SwingWorker<List<Choice>, Void> reading;

    /**
     * @param first     id of the flow chosen at the start; null = none yet
     * @param preferred id of the scenario ticked at the start; null = none
     * @param read      every scenario for a flow; called off the event thread, because it reads each request of the flow
     */
    TestPicker(List<FlowItem> flows, String first, String preferred, Function<FlowDefinition, List<Choice>> read) {
        super(new BorderLayout(0, 8));
        this.read = read;
        this.preferred = preferred;
        flow = FormDialogs.pickOnly(new JComboBox<>(flows.toArray(FlowItem[]::new)));
        flow.setSelectedIndex(flows.size() == 1 ? 0 : -1);
        for (int i = 0; i < flows.size(); i++) if (flows.get(i).flow().id().equals(first)) flow.setSelectedIndex(i);
        JLabel label = new JLabel("Flow to test");
        label.setLabelFor(flow);
        JPanel head = new JPanel(new BorderLayout(8, 0));
        head.add(label, BorderLayout.WEST);
        head.add(flow, BorderLayout.CENTER);
        add(head, BorderLayout.NORTH);
        body.setPreferredSize(new Dimension(660, 400));
        add(body, BorderLayout.CENTER);
        flow.addActionListener(event -> load());
        load();
    }

    private void load() {
        if (reading != null) reading.cancel(true);
        list = null;
        FlowItem chosen = (FlowItem) flow.getSelectedItem();
        say(chosen == null ? "Choose the flow to test. It can be a flow of Flowise or of Manual Testing." : "Reading the flow…");
        FormDialogs.blockOk(this, chosen == null ? "Choose a flow first" : "Reading the flow…");
        if (chosen == null) return;
        reading = new SwingWorker<>() {
            @Override protected List<Choice> doInBackground() { return read.apply(chosen.flow()); }
            @Override protected void done() {
                if (isCancelled()) return;
                try { show(get()); }
                catch (Exception failure) { say("Could not read this flow: " + ScenariosPanel.message(failure.getCause() == null ? failure : failure.getCause())); }
            }
        };
        reading.execute();
    }

    private void say(String text) {
        body.removeAll();
        body.add(new JLabel(text), BorderLayout.NORTH);
        body.revalidate();
        body.repaint();
    }

    private void show(List<Choice> choices) {
        unfit = choices.stream().map(Choice::fit).filter(fit -> fit.kind() == FlowFit.Kind.NO && fit.scenario().id().equals(preferred)).findFirst()
                .map(fit -> "“" + fit.scenario().name() + "” does not seem to fit this flow: " + fit.text() + ".").orElse("");
        list = new PickList<>("scenario", "that fit this flow", choices.stream().sorted(java.util.Comparator.comparing((Choice choice) -> choice.fit().kind()).thenComparing(choice -> choice.fit().setup() == null)).map(this::row).toList(), this::total);
        body.removeAll();
        body.add(FormDialogs.pickOnly(list), BorderLayout.CENTER);
        body.revalidate();
        body.repaint();
    }

    private PickList.Row<Choice> row(Choice choice) {
        FlowFit.Fit fit = choice.fit();
        String already = choice.already() == 0 ? "" : choice.already() == 1 ? "Already a test of this flow; another one is added · " : "Already " + choice.already() + " tests of this flow; another one is added · ";
        boolean no = fit.kind() == FlowFit.Kind.NO, possible = fit.setup() != null;
        return new PickList.Row<>(choice, switch (fit.kind()) { case READY -> "Ready to test"; case NEEDS -> "Needs something from you"; case NO -> possible ? "Probably shows nothing here, but can be tried" : "Does not fit this flow"; },
                fit.scenario().name(), possible ? already + fit.text() : fit.text(), possible,
                !no && fit.scenario().id().equals(preferred), fit.kind() == FlowFit.Kind.NEEDS,
                fit.scenario().about().isBlank() ? "" : fit.scenario().about() + "\n" + fit.text(), no);
    }

    private String total(List<Choice> chosen) {
        FormDialogs.blockOk(this, chosen.isEmpty() ? "Tick at least one scenario" : null);
        return (chosen.isEmpty() ? unfit.isEmpty() ? "Tick what to try on this flow." : unfit : chosen.size() == 1 ? "1 test is prepared." : chosen.size() + " tests are prepared.")
                + " Nothing is sent yet, and no scenario is changed.";
    }

    Chosen chosen() {
        return list == null ? null : new Chosen(((FlowItem) flow.getSelectedItem()).flow(), list.chosen().stream().map(choice -> choice.fit().scenario()).toList());
    }

    /** Null when cancelled. */
    static Chosen ask(Component parent, TestPicker picker) {
        boolean go = FormDialogs.showForm(parent, picker, "Test a flow", "scenario.test", "Prepare tests");
        Chosen chosen = go ? picker.chosen() : null;
        if (picker.reading != null) picker.reading.cancel(true);
        return chosen == null || chosen.scenarios().isEmpty() ? null : chosen;
    }
}
