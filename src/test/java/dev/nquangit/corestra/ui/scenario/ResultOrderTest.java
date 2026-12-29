package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.ScenarioResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ResultOrderTest {
    @Test
    void sortsByFindingSeverityThenCaseNumber() {
        List<ScenarioResult> rows = List.of(result(4, ScenarioResult.Verdict.OK),
                result(3, ScenarioResult.Verdict.NO_ANSWER), result(2, ScenarioResult.Verdict.CHECK),
                result(5, ScenarioResult.Verdict.PROVEN), result(1, ScenarioResult.Verdict.PROVEN));

        assertEquals(List.of(1, 5, 2, 3, 4), ResultOrder.ordered(rows).stream().map(ScenarioResult::number).toList());
    }

    @Test
    void keepsAUsersSelectionAndOtherwisePicksTheFirstFinding() {
        List<ScenarioResult> rows = List.of(result(1, ScenarioResult.Verdict.OK), result(2, ScenarioResult.Verdict.PROVEN));
        assertEquals(2, ResultOrder.selection(rows, null, false));
        assertEquals(1, ResultOrder.selection(rows, 1, true));
        assertEquals(2, ResultOrder.selection(rows, 1, false)); // a worse case found later takes over until the user picks
        assertEquals(1, ResultOrder.selection(List.of(result(1, ScenarioResult.Verdict.OK),
                result(2, ScenarioResult.Verdict.PROVEN), result(3, ScenarioResult.Verdict.CHECK)), 1, true));
    }

    private static ScenarioResult result(int number, ScenarioResult.Verdict verdict) {
        return new ScenarioResult(number, "Case " + number, "", verdict, List.of(), List.of(), List.of(), 0);
    }
}
