package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.FunctionSteps;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.StepsPlan;

import java.util.Locale;
import java.util.Map;
import java.util.List;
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

    /** One step of a function that is made of steps. @param function name of what it calls */
    static String step(FunctionSteps.Step step, String function) {
        return switch (step.kind()) {
            case CALL -> (step.name().isBlank() ? "" : step.name() + " = ") + call(function, step.with());
            case EACH -> "For each " + step.item() + " of " + (step.each().isBlank() ? "…" : list(step.each())) + ", at most " + step.atMost();
            case REPEAT -> "Repeat until " + (step.until().isEmpty() ? "…" : step.until().stream().map(StepsPlan::says).collect(Collectors.joining(step.untilAny() ? " or " : " and "))) + ", at most " + step.atMost() + " times" + (step.seconds().isBlank() ? "" : ", " + step.seconds() + " s between");
            case WAIT -> "Wait " + (step.seconds().isBlank() ? "…" : step.seconds()) + " s";
        };
    }

    /** What else there is to say about a step, or blank: who makes the call, when it is left out, what it gives. @param called null = deleted, or no call */
    static String about(FunctionSteps.Step step, String person, ProjectFunction called, boolean decides) {
        List<String> says = new java.util.ArrayList<>();
        boolean call = step.kind() == FunctionSteps.Kind.CALL;
        if (call && !person.isBlank()) says.add("as " + person);
        if (!step.onlyIf().isEmpty()) says.add("only if " + step.onlyIf().stream().map(StepsPlan::says).collect(Collectors.joining(step.any() ? " or " : " and ")) + (step.stop() ? ", else stop" : ""));
        if (step.kind() == FunctionSteps.Kind.EACH && !step.until().isEmpty()) says.add("stops when " + step.until().stream().map(StepsPlan::says).collect(Collectors.joining(step.untilAny() ? " or " : " and ")));
        if (call && called != null && !called.returns().isEmpty()) says.add("gives " + String.join(", ", called.returns().keySet()));
        if (step.goOn()) says.add("goes on when refused");
        if (decides) says.add("its answer decides");
        String line = String.join(" · ", says);
        return line.isEmpty() ? "" : Character.toUpperCase(line.charAt(0)) + line.substring(1);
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
