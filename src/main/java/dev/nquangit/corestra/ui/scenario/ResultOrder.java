package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.ScenarioResult;

import java.util.Comparator;
import java.util.List;

/** Stable result ordering and selection independent of table row indexes. */
final class ResultOrder {
    private ResultOrder() { }

    static List<ScenarioResult> ordered(List<ScenarioResult> rows) {
        return rows.stream().sorted(Comparator.comparingInt((ScenarioResult row) -> row.verdict().ordinal())
                .thenComparingInt(ScenarioResult::number)).toList();
    }

    static Integer selection(List<ScenarioResult> rows, Integer current, boolean userPicked) {
        if (current != null && rows.stream().anyMatch(row -> row.number() == current)) return current;
        if (userPicked || rows.isEmpty()) return null;
        return ordered(rows).stream().filter(row -> row.verdict() != ScenarioResult.Verdict.OK)
                .findFirst().orElse(ordered(rows).getFirst()).number();
    }
}
