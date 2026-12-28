package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.ui.component.FormDialogs;

import javax.swing.JPanel;
import java.awt.Component;
import java.util.List;

/** Which tests to run one after another. Those that are not ready are listed too, with the reason. */
final class BatchPicker {
    private BatchPicker() { }

    /** @param limit the test stops at this many requests */
    record Candidate(TestList.Row test, ScenarioPlanner.Estimate estimate, int limit) {
        boolean ready() { return estimate.problems().isEmpty(); }
        boolean cutShort() { return ready() && estimate.requests() > limit; }
    }

    static PickList<Candidate> list(List<Candidate> candidates) { return list(candidates, chosen -> { }); }
    private static PickList<Candidate> list(List<Candidate> candidates, java.util.function.Consumer<List<Candidate>> changed) {
        return new PickList<>("test", "that are ready", candidates.stream().map(each -> new PickList.Row<>(each, each.test().flow(), each.test().name(),
                each.ready() ? cases(each.estimate().cases()) + ", about " + each.estimate().requests() + " requests" + (each.cutShort() ? ", but it stops after " + each.limit() : "") : each.estimate().problems().getFirst(),
                each.ready(), each.ready(), !each.ready() || each.cutShort(), String.join("\n", each.estimate().problems()))).toList(), chosen -> { changed.accept(chosen); return total(chosen); });
    }

    private static String total(List<Candidate> chosen) {
        return chosen.isEmpty() ? "Nothing chosen." : chosen.size() + (chosen.size() == 1 ? " test" : " tests, one after another") + ", about "
                + chosen.stream().mapToLong(each -> Math.min(each.estimate().requests(), each.limit())).sum() + " requests. Stop ends all of them.";
    }

    private static String cases(long count) { return count + (count == 1 ? " case" : " cases"); }

    /** Empty when cancelled or nothing was chosen. */
    static List<TestList.Row> ask(Component parent, List<Candidate> candidates) {
        JPanel form = new JPanel(new java.awt.BorderLayout());
        PickList<Candidate> picker = list(candidates, chosen -> FormDialogs.blockOk(form, chosen.isEmpty() ? "Tick at least one test" : null));
        form.add(picker);
        return FormDialogs.showForm(parent, form, "Run several tests", "scenario.batch", "Run") ? picker.chosen().stream().map(Candidate::test).toList() : List.of();
    }
}
