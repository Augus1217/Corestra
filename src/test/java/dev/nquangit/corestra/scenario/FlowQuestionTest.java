package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class FlowQuestionTest {
    private static FlowStep step(String name, String method, String path) {
        return new FlowStep(name, name, true, "", new StoredRequestTemplate(method, "https", "bank.test", 443, path, List.of(), ""), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
    }
    private static FlowDefinition flow(FlowStep... steps) { return new FlowDefinition("F-1", "Transfer", "", true, List.of(steps), null, null, null); }
    /** Order gives an id that Submit sends; Notify changes something, but with no value of an earlier step. */
    static FlowDefinition transfer() {
        return flow(step("Order", "POST", "/order").withExtractRules(List.of(new ExtractRule("e", "id", true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.JSON_PATH, "id", "id", List.of()))),
                step("Notify", "POST", "/notify"),
                step("Submit", "POST", "/submit").withInjectRules(List.of(new InjectRule("i", "id", true, InjectRule.Target.REQUEST_HEADER, "X-Id", InjectRule.ValueSourceType.VARIABLE, "id", "", InjectRule.WriteStrategy.OVERWRITE, List.of()))));
    }
    private static ScenarioPlanner planner(FlowQuestion.Draft draft, FlowDefinition flow) { return new ScenarioPlanner(id -> Optional.of(draft.function()), id -> Optional.of(flow)); }

    @Test void everyQuestionIsReadyToTestOnceTheOtherPersonIsChosen() throws Exception {
        for (FlowQuestion question : FlowQuestion.values()) {
            FlowQuestion.Draft draft = question.draft(transfer(), List.of());
            assertEquals("", question.whyNot(transfer()));
            assertEquals(draft.scenario(), ScenarioFolder.read(ScenarioFolder.write(draft.scenario())));
            assertEquals("F-1", draft.function().flowId());
            var estimate = planner(draft, transfer()).estimate(draft.scenario(), draft.setup());
            assertEquals(question == FlowQuestion.OTHER_PERSON ? List.of("Choose who the other person is") : List.of(), estimate.problems());
        }
    }

    @Test void howOftenTheDecidingStepIsSentIsKnownBeforeAnythingLeaves() {
        var draft = FlowQuestion.AT_ONCE.draft(transfer(), List.of());
        var estimate = planner(draft, transfer()).estimate(draft.scenario(), draft.setup());
        assertEquals(Map.of("Submit", 10L), estimate.deciding());
        assertEquals(12, estimate.requests()); // Order and Notify once, Submit 10 times
    }

    @Test void onlyRequestsWithAnEarlierValueAreSentAgain() {
        var draft = FlowQuestion.REUSE.draft(transfer(), List.of());
        var runner = new ScenarioRunner(planner(draft, transfer()), (flow, who, values) -> null);
        assertEquals(List.of("Normal run", "Repeat 3 Submit"), runner.cases(draft.scenario(), draft.setup(), 20));
    }

    /** With the id alone the other run is just an ordinary run; its code beside this run's id shows whether the two belong together. */
    @Test void aValueOfAnotherRunIsOnlyTriedBesideOneOfThisRun() {
        FlowDefinition flow = flow(gives("Order", "id"), uses(gives("Approve", "code"), "id"), uses(step("Submit", "POST", "/submit"), "id", "code"));
        var draft = FlowQuestion.REUSE.draft(flow, List.of());
        var runner = new ScenarioRunner(planner(draft, flow), (sent, who, values) -> null);
        assertEquals(List.of("Normal run", "Repeat 2 Approve", "Skip 2 Approve, borrow code", "Repeat 3 Submit"), runner.cases(draft.scenario(), draft.setup(), 20));
        FlowDefinition login = flow(gives("Login", "token"), uses(step("Read", "GET", "/me"), "token"));
        assertEquals("no request that changes something sends an earlier value, except a session", FlowQuestion.REUSE.whyNot(login));
    }
    @Test void aSessionIsNoUsedValue() {
        FlowStep pay = step("Pay", "POST", "/pay");
        InjectRule bearer = new InjectRule("t", "t", true, InjectRule.Target.REQUEST_HEADER, "authorization", InjectRule.ValueSourceType.TEMPLATE, "", "Bearer {{token}}", InjectRule.WriteStrategy.OVERWRITE, List.of());
        FlowDefinition session = flow(gives("Login", "token"), pay.withInjectRules(List.of(bearer)));
        assertEquals("no request that changes something sends an earlier value, except a session", FlowQuestion.REUSE.whyNot(session));
        assertEquals("", FlowQuestion.OTHER_PERSON.whyNot(session));
        InjectRule csrf = new InjectRule("c", "c", true, InjectRule.Target.REQUEST_HEADER, "X-CSRF", InjectRule.ValueSourceType.VARIABLE, "token", "", InjectRule.WriteStrategy.OVERWRITE, List.of());
        assertEquals("", FlowQuestion.REUSE.whyNot(flow(gives("Form", "token"), pay.withInjectRules(List.of(csrf)))));
    }
    private static FlowStep gives(String name, String variable) {
        return step(name, "POST", "/" + name).withExtractRules(List.of(new ExtractRule(variable, variable, true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.JSON_PATH, variable, variable, List.of())));
    }
    private static FlowStep uses(FlowStep step, String... variables) {
        return step.withInjectRules(java.util.Arrays.stream(variables).map(variable -> new InjectRule(variable, variable, true, InjectRule.Target.REQUEST_JSON_PATH, variable, InjectRule.ValueSourceType.VARIABLE, variable, "", InjectRule.WriteStrategy.OVERWRITE, List.of())).toList());
    }

    @Test void largeRequestsDoNotHoldUpTheMenu() {
        String body = "{\"note\":\"" + "some text ".repeat(48_000) + "\"}";
        FlowDefinition flow = flow(java.util.stream.IntStream.range(0, 20).mapToObj(i -> { FlowStep step = step("S" + i, "POST", "/s"); var sent = step.requestTemplate();
            return step.withRequestTemplate(sent.with(sent.method(), sent.scheme(), sent.host(), sent.port(), sent.pathAndQuery(), List.of(), body)); }).toArray(FlowStep[]::new));
        for (int warm = 0; warm < 5; warm++) for (FlowQuestion question : FlowQuestion.values()) question.whyNot(flow);
        long start = System.nanoTime();
        for (FlowQuestion question : FlowQuestion.values()) question.whyNot(flow);
        long took = (System.nanoTime() - start) / 1_000_000; System.out.println("MENU ms " + took);
        assertTrue(took < 400, took + " ms");
    }

    @Test void anyFlowNameGivesAFileThatCanBeRead(@org.junit.jupiter.api.io.TempDir java.nio.file.Path folder) throws Exception {
        for (String name : List.of("Transfer between my own accounts with a very long name that goes on &and *on for more than one line", "Pay &now *all", "# {a}: [b], - 'c' \"d\"")) {
            FlowDefinition flow = new FlowDefinition(name, name, "", true, transfer().steps(), null, null, null);
            for (FlowQuestion question : FlowQuestion.values()) assertEquals(name + ": " + question.draft(flow, List.of()).scenario().name().substring(name.length() + 2), new ScenarioFolder(folder).create(question.draft(flow, List.of()).scenario(), "").scenario().name());
        }
    }

    @Test void theFunctionOfTheFlowIsUsedAgainAndTheSameQuestionKeepsItsId() {
        ProjectFunction known = new ProjectFunction("fn", "pay", "F-1", Map.of(), Map.of()), another = new ProjectFunction("x", "x", "F-2", Map.of(), Map.of());
        var draft = FlowQuestion.REUSE.draft(transfer(), List.of(another, known));
        assertSame(known, draft.function());
        assertEquals("fn", draft.setup().functions().get("action").functionId());
        assertEquals(draft.scenario().id(), FlowQuestion.REUSE.draft(transfer(), List.of()).scenario().id());
        assertNotEquals(draft.scenario().id(), FlowQuestion.AT_ONCE.draft(transfer(), List.of()).scenario().id());
    }

    @Test void aQuestionThatShowsNothingSaysWhy() {
        FlowDefinition reads = flow(step("Home", "GET", "/")), off = flow(step("Home", "POST", "/").withEnabled(false));
        assertEquals("no request holds an id or a value of an earlier step", FlowQuestion.OTHER_PERSON.whyNot(reads));
        assertEquals("every step only reads", FlowQuestion.AT_ONCE.whyNot(reads));
        assertEquals("no request that changes something sends an earlier value, except a session", FlowQuestion.REUSE.whyNot(reads));
        for (FlowQuestion question : FlowQuestion.values()) assertEquals("the flow has no step that is on", question.whyNot(off));
    }
}
