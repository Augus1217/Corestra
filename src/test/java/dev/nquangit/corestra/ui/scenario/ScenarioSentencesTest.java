package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScenarioSentencesTest {
    @Test
    void writesBlockTitlesFromTheScenarioVocabulary() {
        assertEquals("transfer(amount = {{amount}})", ScenarioSentences.block(
                Scenario.Block.call("transfer", Scenario.Who.ME, Map.of("amount", "{{amount}}"))).title());
        assertEquals("a = order()", ScenarioSentences.block(Scenario.Block.call("order", null, Map.of()).withName("a")).title());
        assertEquals("Repeat 10 times", ScenarioSentences.block(Scenario.Block.repeat("10", List.of())).title());
        assertEquals("For each amount of 1000..1400 step 25", ScenarioSentences.block(
                Scenario.Block.vary("amount", "1000..1400 step 25", List.of())).title());
        assertEquals("Change the flow of checkout(): skip, repeat, swap", ScenarioSentences.block(Scenario.Block.mutate("checkout",
                List.of(Scenario.Change.SKIP, Scenario.Change.REPEAT, Scenario.Change.SWAP))).title());
    }

    @Test
    void writesRulesAsShortSentences() {
        Scenario.Rule value = Scenario.Rule.change("balance", "balance", Scenario.Compare.AT_MOST, "0", Scenario.When.ALWAYS);
        Scenario.Rule normal = Scenario.Rule.change("balance", "balance", Scenario.Compare.AT_MOST,
                Scenario.Rule.NORMAL, Scenario.When.ACCEPTED);

        assertEquals("balance of me changes by at most 0", ScenarioSentences.rule(value));
        assertEquals("balance of me changes by at most as in the normal run, when accepted", ScenarioSentences.rule(normal));
        assertEquals("The other person must be refused", ScenarioSentences.rule(Scenario.Rule.refused(Scenario.Who.OTHER)));
    }

    @Test
    void saysWhoseValueWhatTextAndHowManyCalls() {
        Scenario.Rule both = new Scenario.Rule(List.of(new Scenario.Term("balance", "vnd", ""), new Scenario.Term("balance", "usd", "{{quote.rate}}", Scenario.Who.OTHER)),
                null, null, null, Scenario.Compare.AT_MOST, "0", null, null, "{{quote.fee}}");
        assertEquals("vnd of me + usd × {{quote.rate}} of other changes by at most 0, fee {{quote.fee}}", ScenarioSentences.rule(both));
        assertEquals("state of me never ends as COMPLETED", ScenarioSentences.rule(new Scenario.Rule(List.of(new Scenario.Term("order", "state", "")),
                null, null, null, Scenario.Compare.IS_NOT, "COMPLETED", null, null)));
        assertEquals("As other, must be refused", ScenarioSentences.block(Scenario.Block.call("approve", Scenario.Who.OTHER, Map.of()).withAllow("0")).detail());
        assertEquals("As me, at most 1 accepted", ScenarioSentences.block(Scenario.Block.call("pay", null, Map.of()).withAllow("1")).detail());
        assertEquals("As maker, must be accepted", ScenarioSentences.block(Scenario.Block.call("create", Scenario.Who.of("maker"), Map.of()).withMustAccept(true)).detail());
        assertEquals("maker must be refused", ScenarioSentences.rule(Scenario.Rule.refused(Scenario.Who.of("maker"))));
    }
}
