package dev.nquangit.corestra.ui.access;

import dev.nquangit.corestra.access.data.DataProfile;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StepTriggerRule;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.TriggerInputBindings;
import dev.nquangit.corestra.flow.rule.InjectRule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataProfileUsersTest {
    private static final DataProfile ALICE = new DataProfile("d1", "Alice card", "", Map.of("cardId", "1"), true);

    @Test
    void namesTheTriggersThatTakeItAndTheFlowsThatReadItByName() {
        FlowDefinition triggered = flow("Pay", step("/").withTriggerRule(trigger(true, "d1")));
        FlowDefinition off = flow("Off", step("/").withTriggerRule(trigger(false, "d1")));
        FlowDefinition other = flow("Other", step("/").withTriggerRule(trigger(true, "d2")));
        FlowDefinition reads = flow("Cards", step("/cards/{{profile.alice-card.data.cardId | trim}}"));
        FlowDefinition longerName = flow("No", step("/{{profile.alice-card-2.data.cardId}}/{{profile.alice-card.auth.token}}"));

        assertEquals(List.of("Auto Trigger of \"Pay\" (s)", "Manual flow \"Cards\""),
                DataProfileUsers.of(ALICE, List.of(triggered, off, other), List.of(reads, longerName), List.of()).senders());
        assertEquals(List.of(), DataProfileUsers.of(ALICE, List.of(off(triggered)), List.of(off(reads)), List.of()).senders());
    }

    @Test
    void findsTheNameInRulesHoweverItIsSpelled() {
        FlowStep rule = step("/").withInjectRules(List.of(new InjectRule("r", "R", true, InjectRule.Target.REQUEST_HEADER, "X-Card",
                InjectRule.ValueSourceType.TEMPLATE, "", "{{profile.Alice_Card.data.cardId}}", InjectRule.WriteStrategy.OVERWRITE)));
        FlowDefinition flow = flow("Cards", rule);
        assertEquals(List.of("flow \"Cards\"", "Manual flow \"Cards\""),
                DataProfileUsers.of(ALICE, List.of(flow), List.of(flow), List.of()).senders());
    }

    private static FlowDefinition off(FlowDefinition flow) {
        return new FlowDefinition(flow.id(), flow.name(), "", false, flow.steps(), null, null, null);
    }

    @Test
    void turningItOffNamesThem() {
        List<String> lines = DisableConsequences.dataProfile("d1", List.of(),
                new DataProfileUsers(List.of("flow \"Cards\""), List.of("Manual actor A1 of \"Pay\"")));
        assertTrue(lines.contains("Requests that need it are stopped, not sent: flow \"Cards\""), lines.toString());
        assertTrue(lines.getLast().endsWith("already loaded: Manual actor A1 of \"Pay\""), lines.toString());
        assertEquals(1, DisableConsequences.dataProfile("d1", List.of(), DataProfileUsers.NONE).size());
    }

    private static StepTriggerRule trigger(boolean enabled, String data) {
        return new StepTriggerRule(enabled, List.of("PROXY"), List.of(), StepTriggerRule.ExecutionScope.FULL_FLOW, "", true,
                List.of("https://example.test"), new TriggerInputBindings("", data));
    }

    private static FlowDefinition flow(String name, FlowStep step) {
        return new FlowDefinition(name, name, "", true, List.of(step), null, null, null);
    }

    private static FlowStep step(String path) {
        return new FlowStep("s", "s", true, "", new StoredRequestTemplate("GET", "https", "example.test", 443, path, List.of(), ""),
                List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
    }
}
