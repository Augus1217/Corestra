package dev.nquangit.corestra.integration;

import dev.nquangit.corestra.flow.*;
import dev.nquangit.corestra.flow.control.*;
import dev.nquangit.corestra.flow.execution.ExecutionResult;
import dev.nquangit.corestra.flow.execution.FlowInputValidator;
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
        assertEquals("Step 'approve' failed: " + (strict ? FlowInputValidator.FAILURE_PREFIX : "") + REASON, result.failureMessage());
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

    private static FlowStep goesOn(FlowStep step, InjectRule... puts) {
        return new FlowStep(step.name(), step.name(), true, "", step.requestTemplate(), List.of(), List.of(puts), List.of(), FlowStep.StepErrorStrategy.CONTINUE_FLOW);
    }

    @Test void aStrictOrManualRunEndsThereWhateverTheStepSays() {
        FlowStep last = step("release", "POST", "/release", List.of(), List.of());
        for (ExecutionResult result : List.of(rig.flowise(flow(CREATE, goesOn(approve("POST"), ID), last), Map.of(), true),
                rig.manual(flow(CREATE, goesOn(step("approve", "POST", "/approve?id={{id}}", List.of(), List.of())), last), options(ManualRunOptions.Mode.NONE, "")))) {
            assertFalse(result.success());
            assertTrue(result.failureMessage().contains("approve was not sent: create gave no id (it answered 401)"), result.failureMessage());
        }
        assertEquals(List.of("POST /create", "POST /create"), rig.paths(), "one each");
    }

    // --- only when a captured value would really go out ---

    private static InjectRule trace(InjectRule.WriteStrategy how) {
        return new InjectRule("t", "t", true, InjectRule.Target.REQUEST_HEADER, "X-Trace", InjectRule.ValueSourceType.VARIABLE, "id", "", how);
    }
    private static FlowStep pay(List<String> headers, InjectRule rule) { return step("pay", "POST", "/pay", headers, List.of(), rule); }

    @Test void aRuleThatOnlyAddsSomethingHoldsNothingBack() {
        for (FlowStep pay : List.of(pay(List.of(), trace(InjectRule.WriteStrategy.OVERWRITE)), pay(List.of("X-Trace: typed"), trace(InjectRule.WriteStrategy.SKIP_IF_PRESENT)),
                pay(List.of("X-Trace: typed"), trace(InjectRule.WriteStrategy.APPEND)), pay(List.of(), ID), pay(List.of("Cookie: a=b"), put(InjectRule.Target.REQUEST_COOKIE, "id", InjectRule.ValueSourceType.VARIABLE, "id")),
                pay(List.of(), put(InjectRule.Target.REQUEST_JSON_PATH, "id", InjectRule.ValueSourceType.VARIABLE, "id")), pay(List.of(), put(InjectRule.Target.REQUEST_FORM_FIELD, "id", InjectRule.ValueSourceType.VARIABLE, "id")),
                pay(List.of(), put(InjectRule.Target.REQUEST_FULL_REGEX_REPLACEMENT, "id=\\d+", InjectRule.ValueSourceType.VARIABLE, "id")))) {
            rig.sent.clear();
            ExecutionResult result = rig.flowise(flow(CREATE, pay));
            assertTrue(result.success(), pay.injectRules() + " " + result.failureMessage());
            assertEquals(2, rig.sent.size());
            assertEquals(1, result.stepRecords().get(1).skippedRules().size(), "said on the step as before");
        }
    }

    private static FlowStep body(FlowStep step, String type, String body) {
        StoredRequestTemplate t = step.requestTemplate();
        return step.withRequestTemplate(t.with(t.method(), t.scheme(), t.host(), t.port(), t.pathAndQuery(), List.of("Content-Type: " + type), body));
    }

    @Test void aCapturedValueUnderAnyKindOfRuleDoes() {
        var variable = InjectRule.ValueSourceType.VARIABLE;
        for (FlowStep pay : List.of(pay(List.of("X-Trace: 7"), trace(InjectRule.WriteStrategy.OVERWRITE)), pay(List.of("Cookie: a=b; id=7"), put(InjectRule.Target.REQUEST_COOKIE, "id", variable, "id")),
                body(pay(List.of(), put(InjectRule.Target.REQUEST_JSON_PATH, "order.id", variable, "id")), "application/json", "{\"order\":{\"id\":7}}"),
                body(pay(List.of(), put(InjectRule.Target.REQUEST_FORM_FIELD, "order id", variable, "id")), "application/x-www-form-urlencoded", "n=1&order+id=7"),
                body(pay(List.of(), put(InjectRule.Target.REQUEST_REGEX_REPLACEMENT, "id=\\d+", variable, "id")), "text/plain", "id=7"),
                body(pay(List.of(), put(InjectRule.Target.REQUEST_RAW_BODY_REPLACE, "", variable, "id")), "text/plain", "id=7"),
                step("pay", "POST", "/pay?id=7", List.of(), List.of(), put(InjectRule.Target.REQUEST_FULL_REGEX_REPLACEMENT, "id=\\d+", variable, "id")),
                step("pay", "POST", "/pay?id=7", List.of(), List.of(), new InjectRule("s", "s", true, InjectRule.Target.REQUEST_QUERY_PARAMETER, "id", InjectRule.ValueSourceType.STATIC, "", "x",
                        InjectRule.WriteStrategy.OVERWRITE, List.of("hmac:SHA256:{{id}}"))))) {
            rig.sent.clear();
            assertFalse(rig.flowise(flow(CREATE, pay)).success(), pay.injectRules().toString());
            assertEquals(List.of("POST /create"), rig.paths(), pay.injectRules().toString());
        }
    }

    // --- who should have given it ---

    private static StepConditionActionRule when(String status, StepActionType then, Map<String, String> how) {
        return new StepConditionActionRule("r", "r", true, ConditionMatchPolicy.ALL, List.of(new StepCondition("c", "c", true, StepConditionSource.RESPONSE_STATUS, "",
                StepConditionOperator.EQUALS, ConditionValueSource.STATIC, status, false, false)), List.of(new StepAction("a", "a", true, then, how)));
    }

    @Test void aLaterStepIsNoGiverAlsoWhenTheFlowStartsAgain() {
        rig.server = request -> ManualTestMessages.response(request.path().equals("/last") && rig.sent.size() == 2 ? "HTTP/1.1 503 Busy\r\n\r\n{\"id\":9}" : "{\"id\":9}");
        FlowStep last = step("last", "POST", "/last", List.of(), List.of(gives("id"))).withConditionActionRules(List.of(when("503", StepActionType.RETRY_FLOW_FROM_START, Map.of())));
        ExecutionResult result = rig.flowise(flow(approve("POST"), last));
        assertTrue(result.success(), result.failureMessage());
        assertEquals(4, rig.sent.size());
    }

    @Test void aStepOfATriggeredFlowShouldHaveGivenIt() {
        rig.others.put("child", new FlowDefinition("child", "Create order", "", true, List.of(CREATE), null, null, null));
        FlowStep home = step("home", "GET", "/home", List.of(), List.of()).withConditionActionRules(List.of(when("200", StepActionType.TRIGGER_FLOW, Map.of("flowId", "child"))));
        ExecutionResult result = rig.flowise(flow(home, approve("POST")));
        assertEquals("Step 'approve' failed: approve was not sent: create of 'Create order' gave no id (it answered 401), and the captured id could be somebody else's. "
                + "Fix create of 'Create order', or give id a default value in Flow settings", result.failureMessage());
        assertEquals(List.of("GET /home", "POST /create"), rig.paths());
    }

    @Test void whatAFlowThatStartedAgainNoLongerTriggersIsNotBlamed() {
        rig.others.put("child", new FlowDefinition("child", "Create order", "", true, List.of(CREATE), null, null, null));
        rig.server = request -> ManualTestMessages.response(switch (request.path()) {
            case "/home" -> rig.sent.size() == 1 ? "HTTP/1.1 202 First\r\n\r\n{}" : "{}";
            case "/create" -> "HTTP/1.1 401 No\r\n\r\n{}";
            case "/check" -> rig.sent.size() == 3 ? "HTTP/1.1 503 Busy\r\n\r\n{}" : "{}";
            default -> "{}";
        });
        FlowStep home = step("home", "GET", "/home", List.of(), List.of()).withConditionActionRules(List.of(when("202", StepActionType.TRIGGER_FLOW, Map.of("flowId", "child"))));
        FlowStep check = step("check", "GET", "/check", List.of(), List.of()).withConditionActionRules(List.of(when("503", StepActionType.RETRY_FLOW_FROM_START, Map.of())));
        ExecutionResult result = rig.flowise(flow(home, check, approve("POST")));
        assertTrue(result.success(), "Create order did not run this time: " + result.failureMessage());
    }

    @Test void aStepOfTheTriggeredFlowIsHeldBackToo() {
        rig.others.put("child", new FlowDefinition("child", "Approve order", "", true, List.of(approve("POST")), null, null, null));
        ExecutionResult result = rig.flowise(flow(CREATE.withConditionActionRules(List.of(when("401", StepActionType.TRIGGER_FLOW, Map.of("flowId", "child"))))));
        assertFalse(result.success());
        assertTrue(result.failureMessage().contains("approve was not sent: create of 'Flow' gave no id (it answered 401)"), result.failureMessage());
        assertEquals(List.of("POST /create"), rig.paths());
    }

    @Test void manualNamesTheStepThatGaveNothing() {
        FlowStep approve = step("approve", "POST", "/approve?id={{id}}", List.of(), List.of());
        ExecutionResult result = rig.manual(flow(CREATE, approve), options(ManualRunOptions.Mode.NONE, ""));
        assertEquals("Step 'approve' failed: Required injection failed: approve was not sent: create gave no id (it answered 401). Fix create, or give id a value in Variables", result.failureMessage());
        assertEquals(List.of("POST /create"), rig.paths());
    }

    @Test void otherRunsAreUnchanged() {
        var result = rig.flowise.execute(flow(CREATE, approve("POST")), dev.nquangit.corestra.flow.execution.ExecutionContext.start("run", "flow", Map.of(), 1));
        assertTrue(result.success(), "only Flowise and Manual runs name their area");
    }
}
