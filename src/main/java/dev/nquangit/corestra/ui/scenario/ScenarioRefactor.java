package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioSetup;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Refactorings that must update the whole immutable scenario snapshot. */
final class ScenarioRefactor {
    private ScenarioRefactor() { }

    record Renamed(Scenario scenario, ScenarioSetup setup) { }

    static Renamed function(Scenario scenario, ScenarioSetup setup, String oldName, String newName) {
        List<Scenario.Fn> functions = scenario.functions().stream().map(fn -> fn.name().equals(oldName)
                ? new Scenario.Fn(newName, fn.params(), fn.returns(), text(fn.about(), oldName, newName), fn.optional())
                : new Scenario.Fn(fn.name(), fn.params(), fn.returns(), text(fn.about(), oldName, newName), fn.optional())).toList();
        List<Scenario.Input> inputs = scenario.inputs().stream().map(input -> new Scenario.Input(input.name(),
                text(input.value(), oldName, newName), text(input.about(), oldName, newName))).toList();
        Scenario renamed = new Scenario(scenario.corestra(), scenario.version(), scenario.id(), scenario.name(),
                text(scenario.about(), oldName, newName), functions, inputs,
                blocks(scenario.run(), oldName, newName), rules(scenario.rules(), oldName, newName));

        Map<String, ScenarioSetup.Passed> bindings = new LinkedHashMap<>(setup.functions());
        ScenarioSetup.Passed passed = bindings.remove(oldName);
        if (passed != null) bindings.put(newName, passed);
        Map<String, String> setupInputs = new LinkedHashMap<>();
        setup.inputs().forEach((key, value) -> setupInputs.put(key, text(value, oldName, newName)));
        return new Renamed(renamed, setup.withFunctions(bindings).withInputs(setupInputs));
    }

    private static List<Scenario.Block> blocks(List<Scenario.Block> blocks, String oldName, String newName) {
        return blocks.stream().map(block -> new Scenario.Block(
                name(block.call(), oldName, newName), name(block.mutate(), oldName, newName),
                text(block.repeat(), oldName, newName), block.vary(), text(block.values(), oldName, newName), block.as(),
                texts(block.with(), oldName, newName), block.changes(), blocks(block.blocks(), oldName, newName),
                block.together(), text(block.orders(), oldName, newName), text(block.allow(), oldName, newName), block.prepareOnce(), block.endRefused())).toList();
    }

    private static List<Scenario.Rule> rules(List<Scenario.Rule> rules, String oldName, String newName) {
        return rules.stream().map(rule -> new Scenario.Rule(rule.value().stream().map(term -> new Scenario.Term(
                        term.call().equals(oldName) ? newName : term.call(), term.get(), text(term.times(), oldName, newName), term.of())).toList(),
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
        return value == null ? null : value.replace("{{" + oldName + ".", "{{" + newName + ".");
    }
}
