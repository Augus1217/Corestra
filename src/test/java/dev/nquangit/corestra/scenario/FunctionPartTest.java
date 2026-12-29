package dev.nquangit.corestra.scenario;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowRuleSet;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.control.*;
import dev.nquangit.corestra.flow.execution.ExecutionFailureType;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** A function that runs only some steps of its flow. */
class FunctionPartTest {
    private static FlowStep step(String id, String method, String... reads) {
        return new FlowStep(id, id.toUpperCase(Locale.ROOT), true, "", new StoredRequestTemplate(method, "https", "shop.test", 443, "/" + id, List.of("Content-Type: application/json"), "{\"amount\":1}"), List.of(),
                Arrays.stream(reads).map(name -> new InjectRule(id + name, name, true, InjectRule.Target.REQUEST_HEADER, "X-" + name, InjectRule.ValueSourceType.VARIABLE, name, "", InjectRule.WriteStrategy.OVERWRITE, List.of())).toList(),
                List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
    }
    private static FlowStep gives(FlowStep step, String name) {
        return step.withExtractRules(List.of(new ExtractRule(step.id() + name, name, true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.JSON_PATH, name, name, List.of())));
    }
    /** 1 LOGIN, 2 CART gives cartId, 3 OFF, 4 COUPON and 5 PAY send it. */
    private static FlowDefinition shop() {
        return new FlowDefinition("flow", "Checkout", "", true, List.of(step("login", "POST"), gives(step("cart", "POST"), "cartId"), step("off", "POST").withEnabled(false),
                step("coupon", "POST", "cartId"), step("pay", "POST", "cartId"), step("mail", "POST")), FlowRuleSet.empty(), null, null);
    }
    private static FlowDefinition with(FlowDefinition flow, FlowRuleSet rules, FlowStep... steps) { return new FlowDefinition(flow.id(), flow.name(), "", true, steps.length == 0 ? flow.steps() : List.of(steps), rules, null, null); }
    private static final ProjectFunction WHOLE = new ProjectFunction("f", "Pay", "flow", Map.of(), Map.of()), PART = WHOLE.withSteps("coupon", "pay"),
            GIVEN = new ProjectFunction("f", "Pay", "flow", Map.of("cart", ProjectFunction.Slot.variable("cartId")), Map.of()).withSteps("coupon", "pay");

    private static ScenarioPlanner planner(ProjectFunction function, FlowDefinition flow) { return new ScenarioPlanner(id -> Optional.of(function), id -> Optional.ofNullable(id.equals(flow.id()) ? flow : null)); }
    private static Scenario change(List<String> params, Scenario.Change... changes) {
        Scenario.Block block = Scenario.Block.mutate("action", List.of(changes));
        return new Scenario("scenario", 1, "s", "S", "", List.of(new Scenario.Fn("action", params, List.of(), "")), List.of(),
                List.of(params.isEmpty() ? block : block.withArgs(Map.of("cart", "7"))), List.of());
    }
    private static final ScenarioSetup SETUP = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("f", Map.of())));
    private static StepExecutionRecord record(FlowStep step, int status) { return new StepExecutionRecord(step.id(), "request", "HTTP/1.1 " + status + " X\r\n\r\n{}", status, status < 400, "", 1, 1, Map.of(), ExecutionFailureType.NONE); }

    @Test void thePartIsStoredByItsStepsAndAnOldFunctionStaysAsItWas() throws Exception {
        ObjectMapper json = new ObjectMapper();
        assertEquals("{\"id\":\"f\",\"name\":\"Pay\",\"flowId\":\"flow\",\"params\":{},\"returns\":{}}", json.writeValueAsString(WHOLE));
        assertEquals(WHOLE, json.readValue("{\"id\":\"f\",\"name\":\"Pay\",\"flowId\":\"flow\",\"params\":{},\"returns\":{}}", ProjectFunction.class));
        assertEquals(PART, json.readValue(json.writeValueAsString(PART), ProjectFunction.class));
        assertEquals(PART.withDecides("pay").from(), "coupon");
        FlowDefinition flow = shop();
        assertSame(flow, WHOLE.of(flow));
        assertSame(flow.rules(), PART.of(flow).rules(), "the flow settings apply to a part");
        assertEquals(List.of("coupon", "pay"), PART.of(flow).steps().stream().filter(FlowStep::enabled).map(FlowStep::id).toList());
        assertEquals(List.of("", " · steps 4–5", " · step 4"), List.of(WHOLE.part(flow), PART.part(flow), WHOLE.withSteps("coupon", "coupon").part(flow)));
    }

    @Test void aPartThatNoLongerFitsSendsNothingAndSaysWhatToDo() {
        FlowDefinition flow = shop();
        Map<ProjectFunction, String> broken = Map.of(WHOLE.withSteps("gone", "pay"), "the first of its steps was deleted", WHOLE.withSteps("coupon", "gone"), "the last of its steps was deleted",
                WHOLE.withSteps("pay", "coupon"), "its first step, PAY, now comes after its last one, COUPON", WHOLE.withSteps("off", "off"), "none of its steps is on");
        broken.forEach((function, why) -> {
            assertTrue(function.of(flow).steps().stream().noneMatch(FlowStep::enabled), why);
            var problems = planner(function, flow).estimate(change(List.of(), Scenario.Change.SKIP), SETUP).problems();
            assertTrue(problems.contains("action: " + function.partProblem(flow)) && function.partProblem(flow).startsWith(why), problems.toString());
            assertTrue(planner(function, flow).estimate(change(List.of(), Scenario.Change.SKIP), SETUP.withBefore("f")).problems().contains("Before each case: Pay: " + function.partProblem(flow)));
            var tried = new ScenarioRunner(planner(function, flow), (called, who, values) -> fail("sent")).tryFunction(function, Map.of(), "");
            assertEquals("Pay: " + function.partProblem(flow), tried.problem());
        });
    }

    @Test void aStepThatWaitsForOneLeftOutIsNamed() {
        List<FlowStep> steps = new ArrayList<>(shop().steps()); FlowStep pay = steps.get(4);
        steps.set(4, new FlowStep(pay.id(), pay.name(), true, "", pay.requestTemplate(), pay.extractRules(), pay.injectRules(), List.of(new FlowStep.StepPrecondition(FlowStep.PreconditionType.STEP_COMPLETED, "cart", "")), pay.errorStrategy()));
        FlowDefinition flow = with(shop(), FlowRuleSet.empty(), steps.toArray(FlowStep[]::new));
        assertEquals("5 PAY only runs after 2 CART, which this part leaves out. Choose a part that holds both, or remove that precondition from the step", planner(GIVEN, flow).partProblem(GIVEN, flow, GIVEN.params().values()));
        assertEquals("", planner(WHOLE, flow).partProblem(WHOLE, flow, List.of()));
    }

    @Test void aValueOfAStepLeftOutIsAskedForBeforeAnythingIsSent() {
        String why = "it needs cartId from step 2 CART, which it leaves out";
        FlowDefinition flow = shop();
        assertEquals(List.of(new FunctionSlots.LeftOut("cartId", "2 CART", "")), FunctionSlots.leftOut(flow, PART, false));
        assertEquals(List.of(), FunctionSlots.leftOut(flow, WHOLE.withSteps("cart", "pay"), false), "its own step gives it");
        var problems = planner(PART, flow).estimate(change(List.of(), Scenario.Change.SKIP), SETUP).problems();
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.getFirst().startsWith("action: " + why), problems.toString());
        assertTrue(new ScenarioRunner(planner(PART, flow), (called, who, values) -> fail("sent")).tryFunction(PART, Map.of(), "").problem().startsWith("Pay: " + why));
        // a parameter the scenario does not know stays open
        assertTrue(planner(GIVEN, flow).estimate(change(List.of(), Scenario.Change.SKIP), SETUP).problems().getFirst().contains(why));
        assertEquals(List.of(), planner(GIVEN, flow).estimate(change(List.of("cart"), Scenario.Change.SKIP), SETUP).problems());
        // the default is sent instead, and is shown
        FlowDefinition byDefault = with(flow, FlowRuleSet.empty().withDefaultVariables(Map.of("cartId", "5")));
        assertEquals(List.of(new FunctionSlots.LeftOut("cartId", "2 CART", "5")), FunctionSlots.leftOut(byDefault, PART, false));
        assertEquals(List.of(), planner(PART, byDefault).estimate(change(List.of(), Scenario.Change.SKIP), SETUP).problems());
        // an If/Then keeps the older check quiet, not this one
        FlowStep pausing = flow.steps().get(4).withConditionActionRules(List.of(rule(StepActionType.SLEEP, null)));
        FlowDefinition conditional = with(flow, FlowRuleSet.empty(), flow.steps().get(1), pausing);
        assertTrue(planner(WHOLE.withSteps("pay", "pay"), conditional).estimate(change(List.of(), Scenario.Change.REPEAT), SETUP).problems().getFirst().contains("it needs cartId from step 1 CART"));
    }

    @Test void whatAConditionATransformOrAManualRequestReadsCountsToo() {
        FlowStep cart = gives(step("cart", "POST"), "cartId");
        FlowStep asks = step("pay", "POST").withConditionActionRules(List.of(rule(StepActionType.BREAK_FLOW, "cartId")));
        FlowStep signs = step("pay", "POST").withInjectRules(List.of(new InjectRule("s", "s", true, InjectRule.Target.REQUEST_HEADER, "X-Sign", InjectRule.ValueSourceType.STATIC, "", "x", InjectRule.WriteStrategy.OVERWRITE, List.of("hmac:SHA256:{{cartId}}"))));
        FlowStep written = new FlowStep("pay", "PAY", true, "", new StoredRequestTemplate("POST", "https", "shop.test", 443, "/pay/{{cartId}}", List.of(), ""), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
        ProjectFunction pay = WHOLE.withSteps("pay", "pay");
        for (FlowStep each : List.of(asks, signs, written))
            assertEquals(List.of("cartId"), FunctionSlots.leftOut(with(shop(), FlowRuleSet.empty(), cart, each), pay, each == written).stream().map(FunctionSlots.LeftOut::variable).toList(), each.toString());
        assertEquals(List.of(), FunctionSlots.leftOut(with(shop(), FlowRuleSet.empty(), cart, gives(asks, "cartId")), pay, false), "its own answer comes first");
        assertEquals(List.of("cartId"), FunctionSlots.params(with(shop(), FlowRuleSet.empty(), cart, asks), pay, false).stream().filter(choice -> choice.slot().isVariable()).map(FunctionSlots.Choice::name).toList());
    }

    @Test void onlyTheStepsOfThePartAreChangedCountedAndNamedAsInTheFlow() {
        ScenarioPlanner planner = planner(GIVEN, shop());
        Scenario scenario = change(List.of("cart"), Scenario.Change.SKIP, Scenario.Change.REPEAT, Scenario.Change.SWAP);
        assertEquals(List.of("4 COUPON", "5 PAY"), planner.cells("action", SETUP).stream().map(ScenarioPlanner.Cell::stepLabel).distinct().toList());
        assertEquals("5 PAY", ScenarioPlanner.label(shop(), planner.decider("action", SETUP)));
        List<List<String>> sent = new ArrayList<>(); List<ScenarioResult> rows = new ArrayList<>();
        ScenarioRunner runner = new ScenarioRunner(planner, (flow, who, values) -> {
            assertEquals("7", values.get("cartId"));
            List<FlowStep> on = flow.steps().stream().filter(FlowStep::enabled).toList();
            sent.add(on.stream().map(FlowStep::name).toList());
            return new FlowCaller.Called(on.stream().map(step -> record(step, 200)).toList(), values, "");
        });
        runner.lateMillis = 0; runner.settleMillis = 0;
        runner.run(scenario, SETUP, rows::add, ignored -> { });
        assertEquals(List.of("COUPON", "PAY"), sent.getFirst());
        assertTrue(sent.stream().flatMap(List::stream).allMatch(name -> name.equals("COUPON") || name.equals("PAY")), sent.toString());
        assertEquals(List.of("Normal run", "Skip 4 COUPON", "Repeat 4 COUPON", "Swap 4 COUPON and 5 PAY", "Skip 5 PAY", "Repeat 5 PAY"), rows.stream().map(ScenarioResult::label).toList());
        for (ScenarioResult row : rows) for (var each : row.sent()) assertTrue(each.step().startsWith("4 COUPON") || each.step().startsWith("5 PAY"), row.label() + ": " + each.step());
        long requests = planner.estimate(scenario, SETUP).requests();
        assertTrue(requests >= 2 * 6 && requests <= 2 * 6 + 2 + 2, "two steps per case, not five: " + requests);
    }

    @Test void theOfferedPlacesAreThoseOfThePart() {
        assertEquals(Set.of("coupon", "pay"), new HashSet<>(FunctionSlots.params(PART.of(shop()), false).stream().map(choice -> choice.slot().stepId()).filter(id -> !id.isEmpty()).toList()));
        FlowDefinition answered = with(shop(), FlowRuleSet.empty(), shop().steps().stream().map(step -> step.withLastResponseRaw(raw("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n{\"id\":1}"))).toArray(FlowStep[]::new));
        assertEquals(Set.of("coupon", "pay"), new HashSet<>(FunctionSlots.returns(PART.of(answered)).stream().map(choice -> choice.slot().stepId()).filter(id -> !id.isEmpty()).toList()));
    }

    @Test void aValueSentAsItWasCapturedIsNamedWithTheStepThatGaveIt() {
        FlowStep login = step("login", "POST").withLastResponseRaw(raw("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n{\"token\":\"9f8e7d6c5b4a39281706\"}"));
        FlowStep pay = new FlowStep("pay", "PAY", true, "", new StoredRequestTemplate("POST", "https", "shop.test", 443, "/pay", List.of("X-Token: 9f8e7d6c5b4a39281706"), ""), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
        FlowDefinition flow = with(shop(), FlowRuleSet.empty(), login, step("cart", "GET"), pay);
        List<String> found = FunctionSlots.captured(flow, WHOLE.withSteps("pay", "pay"));
        assertEquals(1, found.size(), found.toString());
        assertTrue(found.getFirst().contains("X-Token") && found.getFirst().endsWith("in 3 PAY, from 1 LOGIN"), found.toString());
        assertEquals(List.of(), FunctionSlots.captured(flow, WHOLE));
        assertEquals(List.of(), FunctionSlots.captured(flow, WHOLE.withSteps("login", "pay")));
    }

    @Test void retryFromTheStartMeansTheFirstStepOfThePart() {
        FlowDefinition flow = shop();
        FlowDefinition retries = with(flow, FlowRuleSet.empty(), step("login", "POST"), step("cart", "POST"), step("pay", "POST").withConditionActionRules(List.of(rule(StepActionType.RETRY_FLOW_FROM_START, null))));
        ProjectFunction part = WHOLE.withSteps("cart", "pay");
        assertEquals(List.of("3 PAY"), FunctionSlots.startAgain(retries, part));
        assertEquals(List.of(), FunctionSlots.startAgain(retries, WHOLE));
        // what the engine does with it: EngineFlowCallerTest
    }

    @Test void aResultKnowsThatThePartChangedAndTheFlowFitNeverTakesAPartForTheFlow() {
        Scenario scenario = change(List.of(), Scenario.Change.SKIP);
        java.util.function.Function<ProjectFunction, String> settings = function -> ScenarioRun.settings(scenario, SETUP.withBefore("f"), id -> Optional.of(function));
        assertFalse(settings.apply(WHOLE).contains("steps"), "as it was stored by older versions");
        assertEquals(3, Set.of(settings.apply(WHOLE), settings.apply(PART), settings.apply(WHOLE.withSteps("cart", "pay"))).size());
        FlowDefinition flow = shop();
        FlowFit fit = new FlowFit(planner(PART, flow), List.of(PART), List.of(), true);
        ProjectFunction made = fit.forFlow(scenario.functions().getFirst(), flow);
        assertTrue(made.whole() && !made.id().equals("f"));
        assertEquals("f", new FlowFit(planner(WHOLE, flow), List.of(WHOLE), List.of(), true).forFlow(scenario.functions().getFirst(), flow).id());
    }

    private static String raw(String response) { return Base64.getEncoder().encodeToString(response.getBytes(StandardCharsets.UTF_8)); }
    private static StepConditionActionRule rule(StepActionType type, String variable) {
        StepCondition condition = variable == null ? new StepCondition("c", "c", true, StepConditionSource.RESPONSE_STATUS, "", StepConditionOperator.EQUALS, ConditionValueSource.STATIC, "999", false, true)
                : new StepCondition("c", "c", true, StepConditionSource.VARIABLE, variable, StepConditionOperator.EQUALS, ConditionValueSource.STATIC, "1", false, false);
        return new StepConditionActionRule("r", "r", true, ConditionMatchPolicy.ALL, List.of(condition), List.of(new StepAction("a", "a", true, type, Map.of())));
    }
}
