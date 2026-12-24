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
    private ScenarioRunner runner;

    private static final FlowDefinition PAY = new FlowDefinition("pay", "Pay", "", true, List.of(new FlowStep("one", "One", true, "",
            new StoredRequestTemplate("POST", "https", "api.test", 443, "/orders/{{orderId}}", List.of("Content-Type: application/json"), "{\"amount\":1}"),
            List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW).withManualInjectRulesEnabled(false)), null, null, null);

    @BeforeEach void setup() {
        old = ObjectFactoryLocator.FACTORY; ObjectFactoryLocator.FACTORY = ManualTestMessages.factory();
        var extraction = new ExtractionService(); var injection = new InjectionService();
        var manager = new SessionManager(new SessionProfileRepository(), List::of, new FlowEngine(extraction, injection, r -> null), extraction, Clock.systemUTC());
        var transport = new ManualSessionHttpClient(request -> { sent.add(request); return ManualTestMessages.response("{}"); }, manager,
                new SessionSelectionService(manager, SessionSelectionConfig::disabled, (c, o, t) -> Optional.empty()), injection);
        ScenarioFlows flows = new ScenarioFlows(List::of, () -> List.of(PAY), List::of);
        runner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.empty(), flows::resolve),
                new EngineFlowCaller(new FlowEngine(extraction, injection, transport), transport, flows::manual));
    }
    @AfterEach void restore() { ObjectFactoryLocator.FACTORY = old; }

    @Test void aManualFlowGetsItsVariablesAndTheValuesPutIntoItsRequest() {
        var function = new ProjectFunction("f", "Pay", "pay", Map.of("order", ProjectFunction.Slot.variable("orderId"),
                "amount", new ProjectFunction.Slot("one", "REQUEST_JSON_PATH", "amount")), Map.of());
        assertEquals("", runner.tryFunction(function, Map.of("order", "7", "amount", "-5"), "").problem());
        assertEquals("/orders/7", sent.getFirst().path());
        assertEquals("{\"amount\":-5}", sent.getFirst().bodyToString(), "also when the step's own rules are switched off");
    }

    @Test void aVariableNobodyFillsInStopsTheRequestAndIsNamed() {
        String problem = runner.tryFunction(new ProjectFunction("f", "Pay", "pay", Map.of(), Map.of()), Map.of(), "").problem();
        assertTrue(problem.contains("it needs orderId"), problem);
        assertEquals(List.of(), sent);
    }
}
