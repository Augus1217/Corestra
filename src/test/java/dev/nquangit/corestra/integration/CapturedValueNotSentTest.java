package dev.nquangit.corestra.integration;

import dev.nquangit.corestra.flow.*;
import dev.nquangit.corestra.flow.control.*;
import dev.nquangit.corestra.flow.execution.ExecutionResult;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.manual.ManualRunOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static dev.nquangit.corestra.integration.PeopleRig.*;
import static org.junit.jupiter.api.Assertions.*;

/** A step that changes something never goes out with the captured id when the step that gives the id gave none in this run. */
@ResourceLock("MontoyaObjectFactory")
class CapturedValueNotSentTest {
    private static final String REASON = "approve was not sent: create gave no id (it answered 401), and the captured id could be somebody else's. "
            + "Fix create, or give id a default value in Flow settings";
    private final PeopleRig rig = new PeopleRig();

    CapturedValueNotSentTest() {
        rig.server = request -> ManualTestMessages.response(request.path().equals("/create") ? "HTTP/1.1 401 No\r\n\r\n{}" : "{}");
    }

    @AfterEach void close() { rig.close(); }

    private static final FlowStep CREATE = step("create", "POST", "/create", List.of(), List.of(gives("id")));
    private static FlowStep approve(String method) { return step("approve", method, "/approve?id=7", List.of(), List.of(), ID); }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void theChangingStepIsHeldBackStrictOrNot(boolean strict) {
        ExecutionResult result = rig.flowise(flow(CREATE, approve("POST")), Map.of(), strict);
        assertFalse(result.success());
        assertEquals("Step 'approve' failed: " + REASON, result.failureMessage());
        assertEquals(List.of("POST /create"), rig.paths());
        assertTrue(rig.warnings().contains(REASON), rig.warnings().toString());
    }

    @Test void aReadingStepIsSentAsBefore() {
        assertTrue(rig.flowise(flow(CREATE, approve("GET"))).success());
        assertEquals(List.of("POST /create", "GET /approve?id=7"), rig.paths());
    }

    @Test void aGraphQlQueryOnlyReadsAndAMutationDoesNot() {
        for (String body : List.of("{\"query\":\"query { order }\"}", "{\"query\":\"mutation { pay }\"}")) {
            rig.sent.clear();
            FlowStep step = approve("POST");
            StoredRequestTemplate t = step.requestTemplate();
            step = step.withRequestTemplate(t.with(t.method(), t.scheme(), t.host(), t.port(), t.pathAndQuery(), List.of("Content-Type: application/json"), body));
            assertEquals(body.contains("mutation") ? 1 : 2, count(rig.flowise(flow(CREATE, step))));
        }
    }
    private int count(ExecutionResult ran) { return rig.sent.size(); }

    @Test void aValueFromAnywhereElseIsEnough() {
        assertTrue(rig.flowise(flow(CREATE, approve("POST")), Map.of("id", "8"), false).success(), "Run Context, or carried over from the last run");
        assertEquals("POST /approve?id=8", rig.paths().getLast());
        rig.sent.clear();
        assertTrue(rig.flowise(new FlowDefinition("flow", "Flow", "", true, List.of(CREATE, approve("POST")),
                new FlowRuleSet(List.of(), List.of(), null, Map.of("id", "9")), null, null)).success(), "default variable");
        assertEquals("POST /approve?id=9", rig.paths().getLast());
        rig.sent.clear();
        rig.server = request -> ManualTestMessages.response(request.path().equals("/list") ? "{\"id\":5}" : "{}");
        assertTrue(rig.flowise(flow(step("list", "GET", "/list", List.of(), List.of(gives("id"))), CREATE, approve("POST"))).success(), "another extractor of this run");
        assertEquals("POST /approve?id=5", rig.paths().getLast());
    }

    @Test void theStepAloneIsSentAsCaptured() {
        assertTrue(rig.flowise(flow(approve("POST"))).success());
        assertEquals(List.of("POST /approve?id=7"), rig.paths());
    }

    @Test void theErrorStrategyAndIfThenSeeAnOrdinaryFailedStep() {
        FlowStep last = step("list", "GET", "/list", List.of(), List.of());
        ExecutionResult result = rig.flowise(flow(CREATE, new FlowStep("approve", "approve", true, "", approve("POST").requestTemplate(), List.of(), List.of(ID),
                List.of(), FlowStep.StepErrorStrategy.CONTINUE_FLOW), last));
        assertEquals(List.of("POST /create", "GET /list"), rig.paths());
        assertEquals(REASON, result.stepRecords().get(1).errorMessage());
        rig.sent.clear();
        var stop = new StepConditionActionRule("r", "r", true, ConditionMatchPolicy.ALL, List.of(new StepCondition("c", "c", true, StepConditionSource.ERROR_MESSAGE, "",
                StepConditionOperator.CONTAINS, ConditionValueSource.STATIC, "was not sent", false, false)), List.of(new StepAction("a", "a", true, StepActionType.BREAK_FLOW, Map.of())));
        assertTrue(rig.flowise(flow(CREATE, approve("POST").withConditionActionRules(List.of(stop)), last)).success(), "an If/Then rule may end the run");
        assertEquals(List.of("POST /create"), rig.paths());
    }

    @Test void manualNamesTheStepThatGaveNothing() {
        FlowStep approve = step("approve", "POST", "/approve?id={{id}}", List.of(), List.of());
        ExecutionResult result = rig.manual(flow(CREATE, approve), options(ManualRunOptions.Mode.NONE, ""));
        assertEquals("Step 'approve' failed: approve was not sent: create gave no id (it answered 401). Fix create, or give id a value in Variables", result.failureMessage());
        assertEquals(List.of("POST /create"), rig.paths());
    }

    @Test void otherRunsAreUnchanged() {
        var result = rig.flowise.execute(flow(CREATE, approve("POST")), dev.nquangit.corestra.flow.execution.ExecutionContext.start("run", "flow", Map.of(), 1));
        assertTrue(result.success(), "only Flowise and Manual runs name their area");
    }
}
