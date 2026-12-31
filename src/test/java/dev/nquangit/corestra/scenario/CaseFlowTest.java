package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.*;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.scenario.ProjectFunction.Slot;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** A case made into a flow that can be continued by hand. */
class CaseFlowTest {
    private static FlowStep step(String name, String method, String path, String body) {
        return new FlowStep(name, name, true, "", new StoredRequestTemplate(method, "https", "shop.test", 443, path, List.of("Content-Type: " + (body.startsWith("{") ? "application/json" : "application/x-www-form-urlencoded")), body),
                List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
    }
    private static FlowStep reads(FlowStep step, String variable) {
        return step.withExtractRules(List.of(new ExtractRule("e", "e", true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.JSON_PATH, variable, variable, List.of())));
    }
    private static FlowStep sends(FlowStep step, InjectRule.Target target, String field, String variable) {
        return step.withInjectRules(List.of(new InjectRule("i", "i", true, target, field, InjectRule.ValueSourceType.VARIABLE, variable, "", InjectRule.WriteStrategy.OVERWRITE, List.of())));
    }
    private static FlowDefinition flow(String id, FlowStep... steps) { return new FlowDefinition(id, id, "", true, List.of(steps), null, null, null); }

    private final FlowDefinition buy = flow("buy", reads(step("Page", "GET", "/page", ""), "token"), sends(step("Apply", "POST", "/apply", "token=old"), InjectRule.Target.REQUEST_FORM_FIELD, "token", "token"), step("Pay", "POST", "/pay", "{\"amount\":1}"));
    private final FlowDefinition refund = flow("refund", step("Refund", "POST", "/refund?id=1", ""));
    private final FlowDefinition typed = flow("typed", step("Typed", "POST", "/typed?a={{amount}}&b=\\{{b}}", ""));
    private final ScenarioFlows flows = new ScenarioFlows(() -> List.of(buy, refund), () -> List.of(typed), List::of);
    private final Map<String, ProjectFunction> functions = Map.of("reset", new ProjectFunction("reset", "Reset", "refund", Map.of(), Map.of()),
            "buy", new ProjectFunction("buy", "Buy", "buy", Map.of("amount", new Slot("Pay", "REQUEST_JSON_PATH", "amount")), Map.of("order", new Slot("Pay", "JSON_PATH", "id"))),
            "refund", new ProjectFunction("refund", "Refund", "refund", Map.of("id", new Slot("Refund", "REQUEST_QUERY_PARAMETER", "id")), Map.of()),
            "typed", new ProjectFunction("typed", "Typed", "typed", Map.of("amount", Slot.variable("amount")), Map.of()));
    private final ScenarioSetup setup = ScenarioSetup.empty().withPeople("alice", "bob").withFunctions(Map.of("buy", new ScenarioSetup.Passed("buy", Map.of()), "refund", new ScenarioSetup.Passed("refund", Map.of()), "typed", new ScenarioSetup.Passed("typed", Map.of())));

    private static Scenario scenario(Scenario.Block... run) {
        return Scenario.create("s", "Shop").withFunctions(List.of(new Scenario.Fn("buy", List.of("amount"), List.of("order"), ""), new Scenario.Fn("refund", List.of("id"), List.of(), ""), new Scenario.Fn("typed", List.of("amount"), List.of(), ""))).withRun(List.of(run));
    }
    private static Scenario.Block call(String name, Scenario.Who who, String argument, String value) { return Scenario.Block.call(name, who, Map.of(argument, value)); }
    private CaseFlow made(Scenario scenario, ScenarioSetup setup, String label) {
        return new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), flows::resolve, flows::manual), (flow, person, variables) -> { throw new AssertionError("sends nothing"); },
                (person, record) -> { throw new AssertionError(); }, id -> id.equals("alice") ? "Alice" : "Bob").caseFlow(scenario, setup, label);
    }
    private FlowDefinition manual(CaseFlow made) { return made.toManual(flows).flows().getFirst(); }
    private static List<String> names(FlowDefinition flow) { return flow.steps().stream().map(step -> (step.enabled() ? "" : "off ") + step.name()).toList(); }

    @Test void theStepsOfACaseWithItsValuesAndWhatOneCallHandsToTheNext() {
        Scenario scenario = scenario(Scenario.Block.vary("n", "100, 200", List.of(new Scenario.Block(null, "buy", null, null, null, Scenario.Who.ME, Map.of("amount", "{{n}}"),
                List.of(Scenario.Change.SKIP, Scenario.Change.REPEAT, Scenario.Change.SWAP), null, false, null, null, false, false, null, null, null, false, false), call("refund", Scenario.Who.OTHER, "id", "{{buy.order}}"))));
        CaseFlow made = made(scenario, setup, "n = 200, Swap 2 Apply and 3 Pay");
        assertEquals(List.of("alice", "bob"), made.people());
        assertTrue(made.left().stream().anyMatch(line -> line.startsWith("Two people take part")), made.left().toString());
        FlowDefinition flow = manual(made);
        assertEquals("Shop · n = 200, Swap 2 Apply and 3 Pay", flow.name());
        assertEquals(List.of("Page · Alice", "Pay · Alice", "Apply · Alice", "Refund · Bob"), names(flow));
        assertEquals(Map.of("amount", "200"), flow.rules().defaultVariables());
        assertEquals("{\"amount\":\"{{amount|number}}\"}", flow.steps().get(1).requestTemplate().body());
        assertEquals("order", flow.steps().get(1).extractRules().getFirst().targetVariableName());
        assertEquals("token={{token|urlEncode}}", flow.steps().get(2).requestTemplate().body());
        assertEquals("/refund?id={{order|urlEncode}}", flow.steps().get(3).requestTemplate().pathAndQuery());
        assertEquals(4, flow.steps().stream().map(FlowStep::id).distinct().count());

        assertEquals(List.of("Page · Alice", "Pay · Alice", "Pay · Alice", "Apply · Alice", "Refund · Bob"), names(manual(made(scenario, setup, "n = 100, Repeat 3 Pay"))).stream().sorted(Comparator.comparing(name -> List.of("Page · Alice", "Pay · Alice", "Apply · Alice", "Refund · Bob").indexOf(name))).toList());
        String skip = scenarioCases(scenario).stream().filter(each -> each.startsWith("n = 100, Skip 2")).findFirst().orElseThrow();
        assertEquals(List.of("Page · Alice", "off Apply · Alice", "Pay · Alice", "Refund · Bob"), names(manual(made(scenario, setup, skip))));
        assertEquals(List.of("Page · Alice", "Apply · Alice", "Pay · Alice", "Refund · Bob"), names(manual(made(scenario, setup, "At the end: n = 100, Normal run"))));
    }
    private List<String> scenarioCases(Scenario scenario) { return new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), flows::resolve, flows::manual), (flow, person, variables) -> null).cases(scenario, setup, 100); }

    @Test void aValueInThePathStaysInItsPlace() {
        FlowDefinition open = flow("open", step("Open", "GET", "/orders/7/view?x=1", ""));
        ProjectFunction function = new ProjectFunction("open", "Open", "open", Map.of("id", new Slot("Open", "REQUEST_PATH_PART", "/orders/*/view")), Map.of());
        ScenarioFlows own = new ScenarioFlows(() -> List.of(open), List::of, List::of);
        CaseFlow made = new ScenarioRunner(new ScenarioPlanner(id -> Optional.of(function), own::resolve, own::manual), (flow, person, variables) -> { throw new AssertionError("sends nothing"); })
                .caseFlow(Scenario.create("s", "Shop").withFunctions(List.of(new Scenario.Fn("open", List.of("id"), List.of(), ""))).withRun(List.of(Scenario.Block.call("open", null, Map.of("id", "a b/c")))).withRules(List.of(Scenario.Rule.refused(Scenario.Who.ME))),
                        ScenarioSetup.empty().withFunctions(Map.of("open", new ScenarioSetup.Passed("open", Map.of()))), "Whole scenario");
        FlowDefinition manual = made.toManual(own).flows().getFirst();
        assertEquals("a b/c", manual.rules().defaultVariables().get("id"));
        assertEquals("/orders/a%20b%2Fc/view?x=1", ManualRequestTemplate.render(manual.steps().getFirst().requestTemplate(), manual.rules().defaultVariables()).pathAndQuery());
    }

    @Test void twoCallsKeepTheirOwnValuesAndAManualFlowItsPlaceholders() {
        FlowDefinition flow = manual(made(scenario(call("typed", null, "amount", "5").withAllow("0"), call("typed", null, "amount", "7"), call("buy", null, "amount", "9"), call("buy", null, "amount", "9")), setup, "Whole scenario"));
        assertEquals(List.of("/typed?a={{amount}}&b=\\{{b}}", "/typed?a={{amount_2}}&b=\\{{b}}"), flow.steps().stream().limit(2).map(step -> step.requestTemplate().pathAndQuery()).toList());
        assertEquals(Map.of("amount", "5", "amount_2", "7", "amount_3", "9"), flow.rules().defaultVariables());
        assertEquals("{\"amount\":\"{{amount_3|number}}\"}", flow.steps().getLast().requestTemplate().body());
        assertEquals("Typed", flow.steps().getFirst().name(), "one person: no name");
    }

    @Test void aValueThatALaterCallReadsAgainIsKept() {
        Scenario.Fn twice = new Scenario.Fn("again", List.of("amount"), List.of("order"), "");
        Scenario scenario = scenario(call("buy", null, "amount", "1").withAllow("0"), call("again", null, "amount", "2"), call("refund", null, "id", "{{buy.order}}"));
        scenario = scenario.withFunctions(java.util.stream.Stream.concat(scenario.functions().stream(), java.util.stream.Stream.of(twice)).toList());
        Map<String, ScenarioSetup.Passed> passed = new HashMap<>(setup.functions()); passed.put("again", new ScenarioSetup.Passed("buy", Map.of()));
        CaseFlow made = made(scenario, setup.withFunctions(passed), "Whole scenario");
        FlowDefinition flow = manual(made);
        assertEquals("/refund?id={{" + flow.steps().get(2).extractRules().getFirst().targetVariableName() + "|urlEncode}}", flow.steps().getLast().requestTemplate().pathAndQuery());
        assertNotEquals(flow.steps().get(2).extractRules().getFirst().targetVariableName(), flow.steps().get(5).extractRules().getFirst().targetVariableName());
        assertTrue(made.left().stream().noneMatch(line -> line.contains("read again")), made.left().toString());
    }

    @Test void aCalculationWithAnAnswerKeepsItsCallAndSaysWhatToWrite() {
        CaseFlow made = made(scenario(call("buy", null, "amount", "1").withAllow("0"), call("refund", null, "id", "{{buy.order}} + 1"), Scenario.Block.repeat("{{buy.order}}", List.of(call("refund", null, "id", "5")))), setup, "Whole scenario");
        FlowDefinition flow = manual(made);
        assertEquals(List.of("Page", "Apply", "Pay", "Refund", "Refund"), names(flow));
        assertTrue(made.left().contains("id is “{{order}} + 1”, which Manual Testing sends as it stands and does not calculate. Write the number there by hand"), made.left().toString());
        assertTrue(made.left().stream().anyMatch(line -> line.startsWith("The number of repeats comes from an answer")), made.left().toString());
        assertFalse(flow.toString().contains("\uE002") || made.left().toString().contains("\uE002"));
    }

    @Test void aVariableThatACallReceivesAndReadsAgainGetsItsOwnName() {
        FlowDefinition both = flow("both", reads(step("First", "POST", "/first?id={{id}}", ""), "id"), step("Second", "POST", "/second?id={{id}}", ""));
        ScenarioFlows own = new ScenarioFlows(() -> List.of(), () -> List.of(both), List::of);
        ProjectFunction function = new ProjectFunction("both", "Both", "both", Map.of("id", Slot.variable("id")), Map.of("r", new Slot("First", "JSON_PATH", "other")));
        Scenario.Fn fn = new Scenario.Fn("f", List.of("id"), List.of("r"), "");
        ScenarioSetup passed = ScenarioSetup.empty().withPeople("alice", "bob").withFunctions(Map.of("f", new ScenarioSetup.Passed("both", Map.of())));
        for (String argument : List.of("{{f.r}}", "a-{{f.r}}")) {
            Scenario scenario = Scenario.create("s", "S").withFunctions(List.of(fn)).withRun(List.of(call("f", null, "id", "5").withAllow("0"), call("f", null, "id", argument)));
            CaseFlow made = new ScenarioRunner(new ScenarioPlanner(id -> Optional.of(function), own::resolve, own::manual), (flow, person, variables) -> { throw new AssertionError("sends nothing"); },
                    (person, record) -> { throw new AssertionError(); }, id -> id).caseFlow(scenario, passed, "Whole scenario");
            FlowDefinition flow = made.toManual(own).flows().getFirst();
            FlowStep first = flow.steps().get(2), second = flow.steps().get(3);
            assertEquals(2, first.extractRules().stream().map(ExtractRule::targetVariableName).distinct().count(), first.extractRules().toString());
            String reread = first.extractRules().stream().filter(rule -> rule.sourceSelector().equals("id")).findFirst().orElseThrow().targetVariableName();
            assertTrue(second.requestTemplate().pathAndQuery().contains("{{" + reread + "}}"), second.requestTemplate().pathAndQuery() + " " + first.extractRules());
            assertEquals(argument.startsWith("a-"), made.left().stream().anyMatch(line -> line.contains("a text there still sends \u201cid\u201d")), made.left().toString());
        }
    }

    @Test void twoNamedCallsKeepTheirOwnAnswers() {
        Scenario scenario = scenario(call("buy", null, "amount", "1").withName("a").withAllow("0"), call("buy", null, "amount", "2").withName("b"), call("refund", null, "id", "{{a.order}}"), call("refund", null, "id", "{{b.order}}"));
        CaseFlow made = made(scenario, setup, "Whole scenario"); FlowDefinition flow = manual(made);
        String first = flow.steps().get(2).extractRules().getFirst().targetVariableName(), second = flow.steps().get(5).extractRules().getFirst().targetVariableName();
        assertNotEquals(first, second);
        assertEquals("/refund?id={{" + first + "|urlEncode}}", flow.steps().get(6).requestTemplate().pathAndQuery());
        assertEquals("/refund?id={{" + second + "|urlEncode}}", flow.steps().get(7).requestTemplate().pathAndQuery());
        assertTrue(made.left().stream().noneMatch(line -> line.contains("read again")), made.left().toString());
    }

    @Test void whatOneFlowCannotDoIsSaidAndAMissingCaseIsRefused() {
        Scenario scenario = scenario(Scenario.Block.repeat("3", List.of(call("buy", null, "amount", "1"))).withTogether(true).withAllow("1"));
        CaseFlow made = made(scenario, setup.withPeople("", "").withBefore("reset"), "Whole scenario");
        assertEquals(List.of(""), made.people());
        assertEquals(9, made.flow().steps().size());
        assertTrue(made.left().contains("3 calls were sent at the same time. Here they are sent one after another"), made.left().toString());
        assertTrue(made.left().stream().anyMatch(line -> line.startsWith("Reset ran before the case")), made.left().toString());
        assertTrue(assertThrows(IllegalArgumentException.class, () -> made(scenario, setup, "Skip 1 Page")).getMessage().contains("has no case “Skip 1 Page”"));
    }
}
