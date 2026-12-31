package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Template names available before a block at a nested path. */
final class ScenarioScope {
    private ScenarioScope() { }

    static List<String> names(Scenario scenario, List<Integer> path) {
        Set<String> names = new LinkedHashSet<>();
        scenario.inputs().forEach(input -> names.add("{{" + input.name() + "}}"));
        varyNames(scenario.run(), path, 0, names);
        earlierResults(scenario, scenario.run(), path, 0, names);
        return List.copyOf(names);
    }

    private static void varyNames(List<Scenario.Block> list, List<Integer> path, int level, Set<String> names) {
        if (level >= path.size()) return;
        int at = Math.clamp(path.get(level), 0, list.size());
        if (at >= list.size() || level + 1 >= path.size()) return;
        Scenario.Block parent = list.get(at);
        if (parent.kind() == Scenario.Block.Kind.VARY && parent.vary() != null && !parent.vary().isBlank()) {
            parent.varied().forEach(name -> names.add("{{" + name + "}}"));
        }
        varyNames(parent.blocks(), path, level + 1, names);
    }

    private static void earlierResults(Scenario scenario, List<Scenario.Block> list, List<Integer> path, int level,
                                       Set<String> names) {
        if (level >= path.size()) return;
        int at = Math.clamp(path.get(level), 0, list.size());
        for (int i = 0; i < at; i++) results(scenario, list.get(i), names);
        if (at < list.size() && level + 1 < path.size()) {
            earlierResults(scenario, list.get(at).blocks(), path, level + 1, names);
        }
    }

    private static void results(Scenario scenario, Scenario.Block block, Set<String> names) {
        if (block.kind() == Scenario.Block.Kind.CALL) {
            Scenario.Fn fn = scenario.function(block.call());
            if (fn != null) fn.returns().forEach(result -> names.add("{{" + block.result() + "." + result + "}}"));
        }
        block.blocks().forEach(child -> results(scenario, child, names));
    }
}
