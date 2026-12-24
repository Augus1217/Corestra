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
            case CALL -> new Text(call(block.function(), block.with()), person(block.as()));
            case REPEAT -> new Text("Repeat " + block.repeat() + " times" + (block.together() ? " at the same time" : ""), childCount(block));
            case ORDERS -> new Text("Try every order of these, up to " + block.orders() + " long", childCount(block));
            case VARY -> new Text("For each " + block.vary() + " of " + block.values(), childCount(block));
            case MUTATE -> new Text("Change the flow of " + call(block.function(), block.with()) + ": " + block.changes().stream()
                    .map(ScenarioSentences::change).collect(Collectors.joining(", ")), person(block.as()) + ", one case per change of a step");
        };
    }

    static String rule(Scenario.Rule rule) {
        if (rule.refuse() != null) return rule.refuse() == Scenario.Who.OTHER ? "The other person must be refused" : "I must be refused";
        String value = rule.value().stream().map(ScenarioSentences::term).collect(Collectors.joining(" + "));
        String measure = rule.measure() == Scenario.Measure.END ? "ends at" : "changes by";
        String than = rule.againstNormal() ? "as in the normal run" : rule.than();
        String when = rule.when() == Scenario.When.ALWAYS ? "" : ", when " + rule.when().name().toLowerCase(Locale.ROOT);
        return value + " of " + who(rule.of()) + " " + measure + " " + rule.must().words + " " + than + when;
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
        return who == Scenario.Who.OTHER ? "As other" : "As me";
    }

    private static String who(Scenario.Who who) {
        return who == Scenario.Who.OTHER ? "other" : "me";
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
