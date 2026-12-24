package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioSetup;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScenarioRefactorTest {
    @Test
    void functionRenameReachesBlocksRulesSetupAndTemplates() {
        Scenario scenario = new Scenario(Scenario.KIND, Scenario.VERSION, "s", "Checkout", "{{pay.receipt}}",
                List.of(new Scenario.Fn("pay", List.of("amount"), List.of("receipt"), "")),
                List.of(new Scenario.Input("memo", "{{pay.receipt}}", "")),
                List.of(Scenario.Block.call("pay", Scenario.Who.ME, Map.of("amount", "{{pay.receipt}}"))),
                List.of(new Scenario.Rule(List.of(new Scenario.Term("pay", "receipt", "{{pay.receipt}}")),
                        Scenario.Who.ME, Map.of("amount", "{{pay.receipt}}"), Scenario.Measure.CHANGE,
                        Scenario.Compare.AT_MOST, "{{pay.receipt}}", Scenario.When.ALWAYS, null)));
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of("pay", new ScenarioSetup.Passed("pf", Map.of())))
                .withInputs(Map.of("memo", "{{pay.receipt}}"));

        ScenarioRefactor.Renamed renamed = ScenarioRefactor.function(scenario, setup, "pay", "charge");

        assertEquals("charge", renamed.scenario().functions().getFirst().name());
        assertEquals("charge", renamed.scenario().run().getFirst().call());
        assertEquals("charge", renamed.scenario().rules().getFirst().value().getFirst().call());
        assertEquals("{{charge.receipt}}", renamed.scenario().about());
        assertEquals("{{charge.receipt}}", renamed.scenario().run().getFirst().with().get("amount"));
        assertEquals("pf", renamed.setup().functions().get("charge").functionId());
        assertEquals("{{charge.receipt}}", renamed.setup().inputs().get("memo"));
    }
}
