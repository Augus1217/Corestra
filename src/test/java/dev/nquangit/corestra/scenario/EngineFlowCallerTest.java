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

    @BeforeEach void setup() {
        old = ObjectFactoryLocator.FACTORY; ObjectFactoryLocator.FACTORY = ManualTestMessages.factory();
        var extraction = new ExtractionService(); var injection = new InjectionService();
        var manager = new SessionManager(new SessionProfileRepository(), List::of, new FlowEngine(extraction, injection, r -> null), extraction, Clock.systemUTC());
        var transport = new ManualSessionHttpClient(EngineFlowCaller.together(request -> { synchronized (sent) { sent.add(request); } return ManualTestMessages.response("{}"); },
                calls -> obstacle, requests -> { batches.add(requests.size()); sent.addAll(requests); return requests.stream().map(request -> ManualTestMessages.response("{}")).toList(); }), manager,
                new SessionSelectionService(manager, SessionSelectionConfig::disabled, (c, o, t) -> Optional.empty()), injection);
        ScenarioFlows flows = new ScenarioFlows(List::of, () -> List.of(PAY), List::of);
        runner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(id.equals("pay") ? PAY_ORDER : null), flows::resolve),
                new EngineFlowCaller(new FlowEngine(extraction, injection, transport), transport, flows::manual));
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
        assertTrue(rows.getFirst().reasons().getLast().startsWith("5 requests left together in one batch"), rows.toString());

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
}
