package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScenarioScopeTest {
    @Test
    void includesInputsAncestorVaryNamesAndEarlierCallResults() {
        Scenario scenario = new Scenario(Scenario.KIND, Scenario.VERSION, "s", "S", "",
                List.of(new Scenario.Fn("create", List.of(), List.of("id"), ""),
                        new Scenario.Fn("pay", List.of("id"), List.of("receipt"), "")),
                List.of(new Scenario.Input("amount", "10", "")),
                List.of(Scenario.Block.call("create", Scenario.Who.ME, Map.of()),
                        Scenario.Block.vary("price", "1, 2", List.of(
                                Scenario.Block.call("pay", Scenario.Who.ME, Map.of("id", "{{create.id}}"))))), List.of());

        assertEquals(List.of("{{amount}}", "{{price}}", "{{create.id}}"),
                ScenarioScope.names(scenario, List.of(1, 0)));
        assertEquals(List.of("{{amount}}"), ScenarioScope.names(scenario, List.of(0)));
    }
}
