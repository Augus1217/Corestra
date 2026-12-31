package dev.nquangit.corestra.scenario;

import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.execution.FlowEngine;
import dev.nquangit.corestra.http.extract.ExtractionService;
import dev.nquangit.corestra.http.inject.InjectionService;
import dev.nquangit.corestra.integration.ManualTestMessages;
import dev.nquangit.corestra.manual.ManualSessionHttpClient;
import dev.nquangit.corestra.session.SessionManager;
import dev.nquangit.corestra.session.SessionProfileRepository;
import dev.nquangit.corestra.session.SessionSelectionConfig;
import dev.nquangit.corestra.session.SessionSelectionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The real engine and session boundary, with only the network faked. */
@ResourceLock("MontoyaObjectFactory")
class EngineFlowCallerTest {
    private MontoyaObjectFactory old;
    private final List<HttpRequest> sent = new ArrayList<>();
    private final List<Integer> batches = new ArrayList<>();
    private String obstacle = "";
    private ScenarioRunner runner;

    private static final FlowDefinition PAY = new FlowDefinition("pay", "Pay", "", true, List.of(new FlowStep("one", "One", true, "",
            new StoredRequestTemplate("POST", "https", "api.test", 443, "/orders/{{orderId}}", List.of("Content-Type: application/json"), "{\"amount\":1}"),
            List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW).withManualInjectRulesEnabled(false)), null, null, null);

    private ManualSessionHttpClient transport;
    private FlowEngine engine;

    @BeforeEach void setup() {
        old = ObjectFactoryLocator.FACTORY; ObjectFactoryLocator.FACTORY = ManualTestMessages.factory();
        var extraction = new ExtractionService(); var injection = new InjectionService();
        var manager = new SessionManager(new SessionProfileRepository(), List::of, new FlowEngine(extraction, injection, r -> null), extraction, Clock.systemUTC());
        transport = new ManualSessionHttpClient(EngineFlowCaller.together(request -> { synchronized (sent) { sent.add(request); } return ManualTestMessages.response("{}"); },
                calls -> obstacle, requests -> { batches.add(requests.size()); sent.addAll(requests); return requests.stream().map(request -> ManualTestMessages.response("{}")).toList(); }), manager,
                new SessionSelectionService(manager, SessionSelectionConfig::disabled, (c, o, t) -> Optional.empty()), injection);
        ScenarioFlows flows = new ScenarioFlows(List::of, () -> List.of(PAY, RETRIES), List::of);
        runner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(id.equals("pay") ? PAY_ORDER : null), flows::resolve),
                new EngineFlowCaller(engine = new FlowEngine(extraction, injection, transport), transport, flows::manual));
        runner.lateMillis = 0;
    }
    @AfterEach void restore() { ObjectFactoryLocator.FACTORY = old; }

    @Test void aManualFlowGetsItsVariablesAndTheValuesPutIntoItsRequest() {
        var function = new ProjectFunction("f", "Pay", "pay", Map.of("order", ProjectFunction.Slot.variable("orderId"),
                "amount", new ProjectFunction.Slot("one", "REQUEST_JSON_PATH", "amount")), Map.of());
        assertEquals("", runner.tryFunction(function, Map.of("order", "7", "amount", "-5"), "").problem());
        assertEquals("/orders/7", sent.getFirst().path());
        assertEquals("{\"amount\":-5}", sent.getFirst().bodyToString(), "also when the step's own rules are switched off");
    }

    @Test void whatIsNotGivenGoesOutAsCaptured() {
        var function = new ProjectFunction("f", "Pay", "pay", Map.of("order", ProjectFunction.Slot.variable("orderId"), "amount", new ProjectFunction.Slot("one", "REQUEST_JSON_PATH", "amount"),
                "folder", new ProjectFunction.Slot("one", "REQUEST_PATH_PART", "/*/{{orderId}}")), Map.of());
        assertEquals("", runner.tryFunction(function, Map.of("order", "7"), "").problem());
        assertEquals("/orders/7 {\"amount\":1}", sent.getFirst().path() + " " + sent.getFirst().bodyToString());
        assertEquals("", runner.tryFunction(function, Map.of("order", "7", "amount", "", "folder", "a b/c"), "").problem());
        assertEquals("/a%20b%2Fc/7 {\"amount\":\"\"}", sent.getLast().path() + " " + sent.getLast().bodyToString());

        String problem = runner.tryFunction(function, Map.of("amount", "5"), "").problem();
        assertTrue(problem.contains("“order” needs a value"), problem);
        assertEquals(2, sent.size(), "nothing else was sent");
    }

    @Test void whatTheTransportRefusesIsLoggedUnderItsOwnArea() {
        var log = new dev.nquangit.corestra.diagnostics.CorestraLog();
        dev.nquangit.corestra.diagnostics.CorestraLog.install(log);
        try {
            transport.setLogArea(dev.nquangit.corestra.diagnostics.CorestraLog.Area.FUNCTIONS);
            runner.tryFunction(PAY_ORDER, Map.of("order", "7"), "deleted-profile");
            var refusal = log.snapshot().stream().filter(entry -> entry.message().startsWith("Request not sent")).findFirst().orElseThrow();
            assertEquals(dev.nquangit.corestra.diagnostics.CorestraLog.Area.FUNCTIONS, refusal.area());
        } finally { dev.nquangit.corestra.diagnostics.CorestraLog.install(null); }
        assertEquals(List.of(), sent);
    }

    @Test void anExtractorOfTheFlowThatReadsNothingIsLoggedUnderTheAreaOfTheCall() {
        var log = new dev.nquangit.corestra.diagnostics.CorestraLog();
        dev.nquangit.corestra.diagnostics.CorestraLog.install(log);
        try {
            engine.setLogArea(dev.nquangit.corestra.diagnostics.CorestraLog.Area.FUNCTIONS);
            runner.tryFunction(new ProjectFunction("f", "Pay", "pay", Map.of("order", ProjectFunction.Slot.variable("orderId")),
                    Map.of("id", new ProjectFunction.Slot("one", "JSON_PATH", "data.id"))), Map.of("order", "7"), "");
            var note = log.snapshot().stream().filter(entry -> entry.message().contains("did not set")).findFirst().orElseThrow(() -> new AssertionError(log.snapshot().toString()));
            assertEquals(dev.nquangit.corestra.diagnostics.CorestraLog.Area.FUNCTIONS, note.area());
        } finally { dev.nquangit.corestra.diagnostics.CorestraLog.install(null); }
    }

    private static FlowStep post(String id) {
        return new FlowStep(id, id, true, "", new StoredRequestTemplate("POST", "https", "api.test", 443, "/" + id, List.of(), "{}"), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
    }
    private static final FlowDefinition RETRIES = new FlowDefinition("retries", "Retries", "", true, List.of(post("login"), post("cart"), post("buy").withConditionActionRules(List.of(
            new dev.nquangit.corestra.flow.control.StepConditionActionRule("r", "Again", true, dev.nquangit.corestra.flow.control.ConditionMatchPolicy.ALL,
                    List.of(new dev.nquangit.corestra.flow.control.StepCondition("c", "200", true, dev.nquangit.corestra.flow.control.StepConditionSource.RESPONSE_STATUS, "", dev.nquangit.corestra.flow.control.StepConditionOperator.EQUALS,
                            dev.nquangit.corestra.flow.control.ConditionValueSource.STATIC, "200", true, false)),
                    List.of(new dev.nquangit.corestra.flow.control.StepAction("a", "Retry", true, dev.nquangit.corestra.flow.control.StepActionType.RETRY_FLOW_FROM_START, Map.of("maxAttempts", "1")))))), post("mail")), null, null, null);

    @Test void aPartSendsOnlyItsStepsAndRetriesFromItsOwnFirstOne() {
        runner.tryFunction(new ProjectFunction("f", "Buy", "retries", Map.of(), Map.of()).withSteps("cart", "buy"), Map.of(), "");
        assertEquals(List.of("/cart", "/buy", "/cart", "/buy"), sent.stream().map(HttpRequest::path).toList());
    }

    private static final ProjectFunction PAY_ORDER = new ProjectFunction("pay", "Pay", "pay", Map.of("order", ProjectFunction.Slot.variable("orderId")),
            Map.of("code", new ProjectFunction.Slot("one", "STATUS_CODE", "")));

    @Test void callsAtTheSameTimeLeaveAsOneBatchThroughTheRealEngineAndTheResultSaysSo() {
        Scenario race = new Scenario("scenario", 1, "race", "Race", "", List.of(new Scenario.Fn("action", List.of("order"), List.of("code"), "")), List.of(),
                List.of(Scenario.Block.repeat("5", List.of(Scenario.Block.call("action", Scenario.Who.ME, Map.of("order", "7")))).withTogether(true)),
                List.of(new Scenario.Rule(List.of(new Scenario.Term("action", "code", "")), Scenario.Who.ME, Map.of("order", "8"), Scenario.Measure.CHANGE, Scenario.Compare.AT_MOST, "0", Scenario.When.ALWAYS, null)));
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("pay", Map.of())));
        List<ScenarioResult> rows = new ArrayList<>();
        assertEquals(List.of(), runner.run(race, setup, rows::add, ignored -> { }).warnings());
        assertEquals(List.of(5), batches);
        assertEquals(5, sent.stream().filter(request -> request.path().equals("/orders/7")).count());
        assertTrue(rows.getFirst().reasons().stream().anyMatch(line -> line.startsWith("5 requests left together in one batch")), rows.toString());

        obstacle = "the project's request throttle allows 2 at a time per host";
        var summary = runner.run(race, setup, rows::add, ignored -> { });
        assertEquals(1, batches.size(), "no second batch");
        assertEquals(10, sent.stream().filter(request -> request.path().equals("/orders/7")).count());
        assertTrue(summary.warnings().getFirst().contains(obstacle), summary.toString());
    }

    @Test void aVariableNobodyFillsInStopsTheRequestAndIsNamed() {
        String problem = runner.tryFunction(new ProjectFunction("f", "Pay", "pay", Map.of(), Map.of()), Map.of(), "").problem();
        assertTrue(problem.contains("it needs orderId"), problem);
        assertEquals(List.of(), sent);
    }

    @Test void aValueOfASkippedStepIsLeftOutOrSentEmptyThroughTheRealEngine() {
        var flow = new FlowDefinition("pay", "Pay", "", true, List.of(
                new FlowStep("a", "Authorize", true, "", new StoredRequestTemplate("POST", "https", "api.test", 443, "/authorize", List.of(), "{}"),
                        List.of(new dev.nquangit.corestra.flow.rule.ExtractRule("t", "t", true, dev.nquangit.corestra.flow.rule.ExtractRule.SourceSide.RESPONSE, dev.nquangit.corestra.flow.rule.ExtractRule.ExtractorType.STATUS_CODE, "", "token", List.of())), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW),
                new FlowStep("b", "Submit", true, "", new StoredRequestTemplate("POST", "https", "api.test", 443, "/submit?t={{token}}&x=1", List.of("Content-Type: application/json", "X-Token: {{token}}"), "{\"n\":1.10,\"auth\":{\"token\":\"{{token}}\"}}"),
                        List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW)), null, null, null);
        var names = LostValue.of(flow, flow.steps(), 0);
        assertEquals(java.util.Set.of("token"), names);
        var none = LostValue.send(flow.steps(), 0, names, false).get(1).requestTemplate();
        assertEquals("/submit?x=1 [Content-Type: application/json] {\"n\":1.10,\"auth\":{}}", none.pathAndQuery() + " " + none.headerLines() + " " + none.body());
        var empty = LostValue.send(flow.steps(), 0, names, true).get(1).requestTemplate();
        assertEquals("/submit?t=&x=1 [Content-Type: application/json, X-Token:] {\"n\":1.10,\"auth\":{\"token\":\"\"}}", empty.pathAndQuery() + " " + empty.headerLines() + " " + empty.body());
    }

    @Test void aRuleThatWroteTheValueIsTakenBackWithItsField() {
        java.util.function.BiFunction<dev.nquangit.corestra.flow.rule.InjectRule.Target, String, dev.nquangit.corestra.flow.rule.InjectRule> rule = (target, selector) -> new dev.nquangit.corestra.flow.rule.InjectRule(target + selector, "r", true, target, selector,
                dev.nquangit.corestra.flow.rule.InjectRule.ValueSourceType.TEMPLATE, "", "v-{{ token | urlencode }}", dev.nquangit.corestra.flow.rule.InjectRule.WriteStrategy.OVERWRITE, List.of());
        var target = dev.nquangit.corestra.flow.rule.InjectRule.Target.class;
        FlowStep first = new FlowStep("a", "A", true, "", new StoredRequestTemplate("GET", "https", "api.test", 443, "/", List.of(), ""), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
        FlowStep second = new FlowStep("b", "B", true, "", new StoredRequestTemplate("POST", "https", "api.test", 443, "/x?q=old&k=1", List.of("Content-Type: application/x-www-form-urlencoded", "X-T: old", "Cookie: a=1; t=old"), "f=old&g=2"), List.of(),
                List.of(rule.apply(Enum.valueOf(target, "REQUEST_QUERY_PARAMETER"), "q"), rule.apply(Enum.valueOf(target, "REQUEST_HEADER"), "x-t"), rule.apply(Enum.valueOf(target, "REQUEST_COOKIE"), "t"), rule.apply(Enum.valueOf(target, "REQUEST_FORM_FIELD"), "f")), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
        FlowStep none = LostValue.send(List.of(first, second), 0, java.util.Set.of("token"), false).get(1);
        assertEquals("/x?k=1 [Content-Type: application/x-www-form-urlencoded, Cookie: a=1] g=2 []", none.requestTemplate().pathAndQuery() + " " + none.requestTemplate().headerLines() + " " + none.requestTemplate().body() + " " + none.injectRules());
        assertEquals(List.of("v-", "v-", "v-", "v-"), LostValue.send(List.of(first, second), 0, java.util.Set.of("token"), true).get(1).injectRules().stream().map(each -> each.staticValue()).toList());
    }
}
