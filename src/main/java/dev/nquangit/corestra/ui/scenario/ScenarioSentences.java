package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;

import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** Plain-English labels shared by the canvas, palette and results. */
final class ScenarioSentences {
    private ScenarioSentences() { }

    record Text(String title, String detail) { }

    static Text block(Scenario.Block block) {
        return switch (block.kind()) {
            case CALL -> new Text((block.name() == null ? "" : block.name() + " = ") + call(block.function(), block.with()), person(block.as()) + (block.mustAccept() ? ", must be accepted" : "") + (block.allow() == null ? "" : block.allow().strip().equals("0") ? ", must be refused" : ", at most " + block.allow() + " accepted") + (block.blockedAfter() == null ? "" : ", must be blocked after " + block.blockedAfter() + (block.blockedAfter().equals("1") ? " refused try" : " refused tries")) + (block.endRefused() ? ", an ended session counts as refused" : ""));
            case REPEAT -> new Text(block.together() && block.repeat().strip().equals("1") ? "At the same time" : "Repeat " + block.repeat() + " times" + (block.together() ? " at the same time" : ""), childCount(block) + (block.prepareOnce() ? ", prepared once for all" : "") + (block.allow() == null ? "" : block.allow().strip().equals("0") ? ", all must be refused" : ", at most " + block.allow() + " accepted"));
            case ORDERS -> new Text("Try every order of these, up to " + block.orders() + " long", childCount(block));
            case VARY -> new Text("For each " + block.vary() + " of " + list(block.values()), childCount(block));
            case MUTATE -> new Text("Change the flow of " + call(block.function(), block.with()) + ": " + block.changes().stream()
                    .map(ScenarioSentences::change).collect(Collectors.joining(", ")), person(block.as()) + ", one case per change of a step");
        };
    }

    static String rule(Scenario.Rule rule) {
        if (rule.refuse() != null) return rule.refuse() == Scenario.Who.OTHER ? "The other person must be refused" : (rule.refuse() == Scenario.Who.ME ? "I" : rule.refuse().name()) + " must be refused";
        boolean mixed = rule.value().stream().map(rule::person).distinct().count() > 1;
        String value = rule.value().stream().map(term -> term(term) + (mixed ? " of " + who(rule.person(term)) : "")).collect(Collectors.joining(" + "))
                + (mixed ? "" : " of " + who(rule.value().isEmpty() ? rule.of() : rule.person(rule.value().getFirst())));
        String measure = !rule.changes() ? "ends at" : "changes by";
        String than = rule.againstNormal() ? "as in the normal run" : rule.than();
        String when = rule.when() == Scenario.When.ALWAYS ? "" : ", when " + rule.when().name().toLowerCase(Locale.ROOT);
        if (rule.must().text()) return value + (rule.must() == Scenario.Compare.IS ? " ends as " : " never ends as ") + (rule.than().isBlank() ? "…" : rule.than()) + when;
        return value + " " + measure + " " + rule.must().words + " " + than + (rule.fee().isBlank() ? "" : ", fee " + rule.fee()) + when;
    }

    /** A list of many values is named by its start and its length. */
    private static String list(String values) {
        String line = values.replaceAll("\\s*\\R\\s*", ", "), count = dev.nquangit.corestra.scenario.ScenarioPlanner.valuesHint(values);
        return line.length() <= 70 ? line : line.substring(0, 60).strip() + "…" + (count.matches("\\d+ values?") ? " (" + count + ")" : "");
    }

    private static String call(String function, Map<String, String> args) {
        return function + "(" + args.entrySet().stream().map(e -> e.getKey() + " = " + e.getValue())
                .collect(Collectors.joining(", ")) + ")";
    }

    private static String term(Scenario.Term term) {
        String name = term.get().isBlank() ? term.call() : term.get();
        return term.times().isBlank() ? name : name + " × " + term.times();
    }

    private static String person(Scenario.Who who) {
        return "As " + (who == null ? Scenario.Who.ME : who);
    }

    private static String who(Scenario.Who who) {
        return (who == null ? Scenario.Who.ME : who).name();
    }

    private static String childCount(Scenario.Block block) {
        return block.blocks().size() + (block.blocks().size() == 1 ? " step" : " steps");
    }

    private static String change(Scenario.Change change) {
        return switch (change) {
            case SKIP -> "skip";
            case REPEAT -> "repeat";
            case AGAIN_LATER -> "again later";
            case SWAP -> "swap";
            case BORROW -> "borrow";
            case OTHER_PERSON -> "other person";
        };
    }
}
