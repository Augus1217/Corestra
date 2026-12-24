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
        assertEquals("Repeat 10 times", ScenarioSentences.block(Scenario.Block.repeat("10", List.of())).title());
        assertEquals("Try amount = 1000..1400 step 25", ScenarioSentences.block(
                Scenario.Block.vary("amount", "1000..1400 step 25", List.of())).title());
        assertEquals("Mutate checkout: skip, repeat, swap", ScenarioSentences.block(new Scenario.Block(
                null, "checkout", null, null, null, Scenario.Who.ME, Map.of(),
                List.of(Scenario.Change.SKIP, Scenario.Change.REPEAT, Scenario.Change.SWAP), List.of())).title());
    }

    @Test
    void writesRulesAsShortSentences() {
        Scenario.Rule value = Scenario.Rule.change("balance", "balance", Scenario.Compare.AT_MOST, "0", Scenario.When.ALWAYS);
        Scenario.Rule normal = Scenario.Rule.change("balance", "balance", Scenario.Compare.AT_MOST,
                Scenario.Rule.NORMAL, Scenario.When.ACCEPTED);

        assertEquals("balance of me changes by at most 0", ScenarioSentences.rule(value));
        assertEquals("balance of me changes by at most as in the normal run, when accepted", ScenarioSentences.rule(normal));
        assertEquals("other must be refused", ScenarioSentences.rule(Scenario.Rule.refused(Scenario.Who.OTHER)));
    }
}
