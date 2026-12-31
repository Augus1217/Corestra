package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.LiveList;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioSetup;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Refactorings that must update the whole immutable scenario snapshot. */
final class ScenarioRefactor {
    private ScenarioRefactor() { }

    record Renamed(Scenario scenario, ScenarioSetup setup) { }

    static Renamed function(Scenario scenario, ScenarioSetup setup, String oldName, String newName) {
        List<Scenario.Fn> functions = scenario.functions().stream().map(fn -> fn.name().equals(oldName)
                ? new Scenario.Fn(newName, fn.params(), fn.returns(), text(fn.about(), oldName, newName), fn.optional())
                : new Scenario.Fn(fn.name(), fn.params(), fn.returns(), text(fn.about(), oldName, newName), fn.optional())).toList();
        List<Scenario.Input> inputs = scenario.inputs().stream().map(input -> new Scenario.Input(input.name(),
                lists(text(input.value(), oldName, newName), OF, oldName, newName), text(input.about(), oldName, newName))).toList();
        Scenario renamed = new Scenario(scenario.corestra(), scenario.version(), scenario.id(), scenario.name(),
                text(scenario.about(), oldName, newName), functions, inputs,
                lists(blocks(scenario.run(), oldName, newName), OF, oldName, newName), rules(scenario.rules(), oldName, newName), scenario.people());

        Map<String, ScenarioSetup.Passed> bindings = new LinkedHashMap<>(setup.functions());
        ScenarioSetup.Passed passed = bindings.remove(oldName);
        if (passed != null) bindings.put(newName, passed);
        Map<String, String> setupInputs = new LinkedHashMap<>();
        setup.inputs().forEach((key, value) -> setupInputs.put(key, lists(text(value, oldName, newName), OF, oldName, newName)));
        return new Renamed(renamed, setup.withFunctions(bindings).withInputs(setupInputs));
    }

    /** Gives a person of the scenario another name; whoever sends, is read or must be refused under the old one follows. */
    static Scenario person(Scenario scenario, String oldName, Scenario.Person person) {
        java.util.function.UnaryOperator<Scenario.Who> who = one -> one == Scenario.Who.of(oldName) ? Scenario.Who.of(person.name()) : one;
        return scenario.withPeople(scenario.people().stream().map(each -> each.name().equals(oldName) ? person : each).toList()).withRun(lists(as(scenario.run(), who), AS, oldName, person.name()))
                .withInputs(scenario.inputs().stream().map(input -> new Scenario.Input(input.name(), lists(input.value(), AS, oldName, person.name()), input.about())).toList())
                .withRules(scenario.rules().stream().map(rule -> new Scenario.Rule(rule.value().stream().map(term -> new Scenario.Term(term.call(), term.get(), term.times(), who.apply(term.of()))).toList(),
                        who.apply(rule.of()), rule.with(), rule.measure(), rule.must(), rule.than(), rule.when(), who.apply(rule.refuse()), rule.fee())).toList());
    }
    /** The same for the lists a test reads as that person. */
    static ScenarioSetup person(ScenarioSetup setup, String oldName, String newName) {
        Map<String, String> inputs = new LinkedHashMap<>(setup.inputs());
        inputs.replaceAll((name, value) -> lists(value, AS, oldName, newName));
        return inputs.equals(setup.inputs()) ? setup : setup.withInputs(inputs);
    }
    private static List<Scenario.Block> as(List<Scenario.Block> blocks, java.util.function.UnaryOperator<Scenario.Who> who) {
        return blocks.stream().map(block -> block.withAs(who.apply(block.as())).withBlocks(as(block.blocks(), who))).toList();
    }

    /** What stands before the function, and before the person, of a list that a function gives. */
    private static final String OF = "((?:^|[,\\n])\\s*each\\(\\s*)%s(?=\\.)", AS = "((?:^|[,\\n])\\s*each\\((?:[^()]|\\([^()]*\\))*\\sas\\s+)%s(?=[\\s)])";
    private static String lists(String value, String place, String oldName, String newName) {
        return !LiveList.in(value) ? value : value.replaceAll(place.formatted(Pattern.quote(oldName)), "$1" + Matcher.quoteReplacement(newName));
    }
    private static List<Scenario.Block> lists(List<Scenario.Block> blocks, String place, String oldName, String newName) {
        return blocks.stream().map(block -> (LiveList.in(block.values()) ? block.withValues(lists(block.values(), place, oldName, newName)) : block).withBlocks(lists(block.blocks(), place, oldName, newName))).toList();
    }

    private static List<Scenario.Block> blocks(List<Scenario.Block> blocks, String oldName, String newName) {
        return blocks.stream().map(block -> new Scenario.Block(
                name(block.call(), oldName, newName), name(block.mutate(), oldName, newName),
                text(block.repeat(), oldName, newName), block.vary(), text(block.values(), oldName, newName), block.as(),
                texts(block.with(), oldName, newName), block.changes(), blocks(block.blocks(), oldName, newName),
                block.together(), text(block.orders(), oldName, newName), text(block.allow(), oldName, newName), block.prepareOnce(), block.endRefused(),
                block.name(), text(block.blockedAfter(), oldName, newName), text(block.blockedText(), oldName, newName), block.mustAccept(), block.oneCase())).toList();
    }

    private static List<Scenario.Rule> rules(List<Scenario.Rule> rules, String oldName, String newName) { return rules(rules, oldName, newName, true); }
    /** @param terms the function itself is renamed, so the values the rules read are too */
    private static List<Scenario.Rule> rules(List<Scenario.Rule> rules, String oldName, String newName, boolean terms) {
        return rules.stream().map(rule -> new Scenario.Rule(rule.value().stream().map(term -> new Scenario.Term(
                        terms && term.call().equals(oldName) ? newName : term.call(), term.get(), text(term.times(), oldName, newName), term.of())).toList(),
                rule.of(), texts(rule.with(), oldName, newName), rule.measure(), rule.must(),
                text(rule.than(), oldName, newName), rule.when(), rule.refuse(), text(rule.fee(), oldName, newName))).toList();
    }

    private static Map<String, String> texts(Map<String, String> values, String oldName, String newName) {
        Map<String, String> out = new LinkedHashMap<>();
        values.forEach((key, value) -> out.put(key, text(value, oldName, newName)));
        return out;
    }

    private static String name(String value, String oldName, String newName) {
        return value == null || !value.equals(oldName) ? value : newName;
    }

    private static String text(String value, String oldName, String newName) {
        return value == null ? null : Pattern.compile("(\\\\*)(\\{\\{\\s*)" + Pattern.quote(oldName) + "\\.").matcher(value)
                .replaceAll(found -> Matcher.quoteReplacement(found.group(1).length() % 2 == 1 ? found.group() : found.group(1) + found.group(2) + newName + ".")); // \{{a.b}} is that very text
    }

    /**
     * Gives the call at {@code path} another name, or none, and lets every place that reads its results follow. A place that reads
     * another call of the same function stays as it is.
     */
    static Scenario call(Scenario scenario, List<Integer> path, String name) {
        Scenario.Block target = null; List<Scenario.Block> level = scenario.run();
        for (int at : path) { target = level.get(at); level = target.blocks(); }
        String now = name == null || name.isBlank() ? null : name.strip(), from = target.result(), to = now == null ? target.function() : now;
        Follow follow = new Follow(target, now, from, to);
        // A name is one call's own; under the function's name the last call before a place is the one it reads.
        follow.always = target.name() != null && now != null || others(scenario.run(), target) == 0;
        List<Scenario.Block> run = follow.blocks(scenario.run());
        return scenario.withRun(run).withRules(follow.always || follow.mine ? rules(scenario.rules(), from, to, false) : scenario.rules());
    }
    /** How many other calls give their results under the function's own name. */
    private static long others(List<Scenario.Block> blocks, Scenario.Block target) {
        return blocks.stream().mapToLong(block -> (block != target && block.name() == null && target.function().equals(block.function()) ? 1 : 0) + others(block.blocks(), target)).sum();
    }

    private static final class Follow {
        private final Scenario.Block target; private final String name, from, to;
        /** Every place that names it means this call; else only while it was the last one that gave its results. */
        boolean always, mine;
        Follow(Scenario.Block target, String name, String from, String to) { this.target = target; this.name = name; this.from = from; this.to = to; }

        List<Scenario.Block> blocks(List<Scenario.Block> blocks) { List<Scenario.Block> out = new ArrayList<>(); for (Scenario.Block block : blocks) out.add(block(block)); return out; }
        private Scenario.Block block(Scenario.Block block) {
            boolean follows = always || mine;
            if (block.together()) { // all of them were filled in before the first one is sent
                List<Scenario.Block> inside = new ArrayList<>(); boolean before = mine, after = mine;
                for (Scenario.Block child : block.blocks()) { mine = before; inside.add(block(child)); if (writes(child)) after = child == target; }
                mine = after;
                return texts(block, follows).withBlocks(inside);
            }
            Scenario.Block out = texts(block, follows);
            if (writes(block)) mine = block == target;
            return (block == target ? out.withName(name) : out).withBlocks(blocks(block.blocks()));
        }
        private boolean writes(Scenario.Block block) { return block == target || block.name() == null && target.function().equals(block.function()); }
        private Scenario.Block texts(Scenario.Block block, boolean follows) {
            return !follows ? block : new Scenario.Block(block.call(), block.mutate(), text(block.repeat(), from, to), block.vary(), text(block.values(), from, to), block.as(),
                    ScenarioRefactor.texts(block.with(), from, to), block.changes(), block.blocks(), block.together(), text(block.orders(), from, to), text(block.allow(), from, to),
                    block.prepareOnce(), block.endRefused(), block.name(), text(block.blockedAfter(), from, to), text(block.blockedText(), from, to), block.mustAccept(), block.oneCase());
        }
    }
}
