package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class FlowFitTest {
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
    private static FlowStep gives(String name, String variable) {
        return step(name, "POST", "/" + name).withExtractRules(List.of(new ExtractRule(variable, variable, true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.JSON_PATH, variable, variable, List.of())));
    }
    private static FlowStep uses(FlowStep step, String... variables) {
        return step.withInjectRules(java.util.Arrays.stream(variables).map(variable -> new InjectRule(variable, variable, true, InjectRule.Target.REQUEST_JSON_PATH, variable, InjectRule.ValueSourceType.VARIABLE, variable, "", InjectRule.WriteStrategy.OVERWRITE, List.of())).toList());
    }

    private static final Scenario OTHER = bundled("swap-people"), AT_ONCE = bundled("same-time"), REUSE = bundled("used-value-again"), BREAK = bundled("break-the-flow");
    private final List<ProjectFunction> known = new ArrayList<>();
    private final List<ScenarioTest> tests = new ArrayList<>();
    private boolean people = true;

    static Scenario bundled(String file) {
        try (var in = ScenarioFolder.class.getResourceAsStream("/scenarios/" + file + ".yaml")) { return ScenarioFolder.read(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)); }
        catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }
    private ScenarioPlanner planner(FlowDefinition flow) {
        return new ScenarioPlanner(id -> known.stream().filter(each -> each.id().equals(id)).findFirst(), id -> id.equals(flow.id()) || id.equals("F-2") ? Optional.of(flow) : Optional.empty());
    }
    private FlowFit.Fit fit(Scenario scenario, FlowDefinition flow) { return new FlowFit(planner(flow), known, tests, people).fit(scenario, flow); }
    private ScenarioRunner runner(FlowFit.Fit fit, FlowDefinition flow) { return new ScenarioRunner(planner(flow).with(fit.functions()), (sent, who, values) -> null); }

    @Test void whatTheFlowGivesIsFilledInAndNothingElseIsGuessed() {
        FlowFit.Fit once = fit(AT_ONCE, transfer()), reuse = fit(REUSE, transfer()), other = fit(OTHER, transfer());
        assertEquals(FlowFit.Kind.READY, once.kind(), once.text());
        assertEquals("F-1", once.functions().getFirst().flowId());
        assertEquals(FlowFit.Kind.READY, reuse.kind(), reuse.text());
        assertEquals(FlowFit.Kind.NEEDS, other.kind());
        assertEquals("Choose who the other person is", other.text());
        people = false;
        assertEquals("Add a second user under Authentication first", fit(OTHER, transfer()).text());
    }

    @Test void howOftenTheDecidingStepIsSentIsKnownBeforeAnythingLeaves() {
        FlowFit.Fit fit = fit(AT_ONCE, transfer());
        var estimate = planner(transfer()).with(fit.functions()).estimate(AT_ONCE, fit.setup());
        assertEquals(Map.of("Submit", 10L), estimate.deciding());
        assertEquals(12, estimate.requests()); // Order and Notify once, Submit 10 times
        assertEquals("1 case, about 12 requests", fit.text());
    }

    @Test void onlyRequestsWithAnEarlierValueAreSentAgain() {
        FlowFit.Fit fit = fit(REUSE, transfer());
        assertEquals(List.of("Normal run", "Repeat 3 Submit"), runner(fit, transfer()).cases(REUSE, fit.setup(), 20));
    }

    /** With the id alone the other run is just an ordinary run; its code beside this run's id shows whether the two belong together. */
    @Test void aValueOfAnotherRunIsOnlyTriedBesideOneOfThisRun() {
        FlowDefinition flow = flow(gives("Order", "id"), uses(gives("Approve", "code"), "id"), uses(step("Submit", "POST", "/submit"), "id", "code"));
        FlowFit.Fit fit = fit(REUSE, flow);
        assertEquals(List.of("Normal run", "Repeat 2 Approve", "Skip 2 Approve, borrow code", "Repeat 3 Submit"), runner(fit, flow).cases(REUSE, fit.setup(), 20));
        assertNo("no request that changes something sends an earlier value, except a session", REUSE, flow(gives("Login", "token"), uses(step("Read", "GET", "/me"), "token")));
    }

    @Test void aSessionIsNoUsedValue() {
        FlowStep pay = step("Pay", "POST", "/pay");
        InjectRule bearer = new InjectRule("t", "t", true, InjectRule.Target.REQUEST_HEADER, "authorization", InjectRule.ValueSourceType.TEMPLATE, "", "Bearer {{token}}", InjectRule.WriteStrategy.OVERWRITE, List.of());
        FlowDefinition session = flow(gives("Login", "token"), pay.withInjectRules(List.of(bearer)));
        assertNo("no request that changes something sends an earlier value, except a session", REUSE, session);
        assertNotEquals(FlowFit.Kind.NO, fit(OTHER, session).kind());
        InjectRule csrf = new InjectRule("c", "c", true, InjectRule.Target.REQUEST_HEADER, "X-CSRF", InjectRule.ValueSourceType.VARIABLE, "token", "", InjectRule.WriteStrategy.OVERWRITE, List.of());
        assertEquals(FlowFit.Kind.READY, fit(REUSE, flow(gives("Form", "token"), pay.withInjectRules(List.of(csrf)))).kind());
    }

    @Test void aScenarioThatWouldShowNothingSaysWhy() {
        FlowDefinition reads = flow(step("Home", "GET", "/")), off = flow(step("Home", "POST", "/").withEnabled(false));
        assertNo("no request holds an id or a value of an earlier step", OTHER, reads);
        assertNo("every step only reads", AT_ONCE, reads);
        assertNo("no request that changes something sends an earlier value, except a session", REUSE, reads);
        for (Scenario scenario : List.of(OTHER, AT_ONCE, REUSE, BREAK)) assertNo("the flow has no step that is on", scenario, off);
        assertNo("the scenario is not finished: " + ScenarioPlanner.problems(Scenario.create("n", "New")).getFirst(), Scenario.create("n", "New"), transfer());
        assertNo("nothing in this flow can take amount", bundled("odd-amounts"), flow(step("Home", "POST", "/")));
    }
    private void assertNo(String why, Scenario scenario, FlowDefinition flow) {
        FlowFit.Fit fit = fit(scenario, flow);
        assertEquals(FlowFit.Kind.NO, fit.kind(), scenario.name());
        assertEquals(why, fit.text());
    }

    /** The balance another test already reads is taken over; with two of them the user has to say which. */
    @Test void whatAnotherTestReadsIsTakenOverUnlessThereAreTwo() {
        ProjectFunction balance = new ProjectFunction("bal", "Accounts", "F-2", Map.of(), Map.of("available", ProjectFunction.Slot.variable("id")));
        ProjectFunction second = new ProjectFunction("bal2", "Wallet", "F-2", Map.of(), Map.of("balance", ProjectFunction.Slot.variable("id")));
        known.addAll(List.of(balance, second));
        Scenario.Fn reads = BREAK.functions().stream().filter(fn -> fn.returns().equals(List.of("balance"))).findFirst().orElseThrow();
        assertEquals("Choose where balance is read (" + reads.name() + ")", fit(BREAK, transfer()).text());
        FlowFit offers = new FlowFit(planner(transfer()), known, tests, true);
        assertEquals(List.of("Wallet"), offers.suggestions(reads).stream().map(each -> each.function().name()).toList(), "offered, because its result has the same name");

        ScenarioSetup.Passed available = new ScenarioSetup.Passed("bal", Map.of("balance", "available"));
        tests.add(new ScenarioTest("1", BREAK.id(), BREAK, ScenarioSetup.empty().withFunctions(Map.of(reads.name(), available)).withPeople("alice", "")));
        FlowFit.Fit fit = fit(BREAK, transfer());
        assertEquals(FlowFit.Kind.READY, fit.kind(), fit.text());
        assertEquals(available, fit.setup().functions().get(reads.name()));
        assertEquals("", fit.setup().me(), "whose flow this is was only said for another flow");
        assertEquals(1, new FlowFit(planner(transfer()), known, tests, true).suggestions(reads).getFirst().tests());

        tests.add(new ScenarioTest("2", BREAK.id(), BREAK, ScenarioSetup.empty().withFunctions(Map.of(reads.name(), new ScenarioSetup.Passed("bal2", Map.of())))));
        assertEquals(FlowFit.Kind.NEEDS, fit(BREAK, transfer()).kind());
        assertEquals(2, new FlowFit(planner(transfer()), known, tests, true).suggestions(reads).size());
    }

    /** Who maker is was said for this flow already; another flow has other people, and two answers are none. */
    @Test void peopleWithANameAreTakenFromTestsOfTheSameFlow() {
        Scenario.Who maker = Scenario.Who.of("maker"), checker = Scenario.Who.of("checker");
        Scenario own = Scenario.create("own", "Own").withFunctions(List.of(new Scenario.Fn("act", List.of(), List.of(), ""))).withPeople(List.of(new Scenario.Person("maker", ""), new Scenario.Person("checker", "")))
                .withRun(List.of(Scenario.Block.call("act", checker, Map.of()), Scenario.Block.call("act", maker, Map.of()).withAllow("0")));
        known.addAll(List.of(new ProjectFunction("fn", "pay", "F-1", Map.of(), Map.of()), new ProjectFunction("far", "far", "F-2", Map.of(), Map.of())));
        FlowFit.Fit none = fit(own, transfer());
        assertEquals(FlowFit.Kind.NEEDS, none.kind());
        assertTrue(none.text().startsWith("Choose who "), none.text());
        java.util.function.BiFunction<String, String, ScenarioSetup> chosen = (function, id) -> ScenarioSetup.empty().withFunctions(Map.of("act", new ScenarioSetup.Passed(function, Map.of()))).withPerson(maker, id);
        tests.add(new ScenarioTest("1", "own", own, chosen.apply("far", "carol")));
        assertEquals("", fit(own, transfer()).setup().person(maker), "said for another flow");
        tests.add(new ScenarioTest("2", "own", own, chosen.apply("fn", "alice")));
        assertEquals("alice", fit(own, transfer()).setup().person(maker));
        assertEquals(FlowFit.Kind.NEEDS, fit(own, transfer()).kind(), "checker is still open");
        tests.add(new ScenarioTest("3", "own", own, chosen.apply("fn", "").withPerson(checker, "bob")));
        assertEquals(FlowFit.Kind.READY, fit(own, transfer()).kind(), fit(own, transfer()).text());
        tests.add(new ScenarioTest("4", "own", own, chosen.apply("fn", "dave")));
        assertEquals("", fit(own, transfer()).setup().person(maker));
        people = false;
        assertTrue(fit(own, transfer()).text().startsWith("Add the users of this scenario under Authentication first"));
    }

    @Test void aFunctionOfTheFlowIsUsedAgainAndGetsWhatIsMissing() {
        ProjectFunction pay = new ProjectFunction("fn", "pay", "F-1", Map.of(), Map.of());
        known.addAll(List.of(new ProjectFunction("x", "x", "F-2", Map.of(), Map.of()), pay));
        FlowFit.Fit fit = fit(REUSE, transfer());
        assertEquals("fn", fit.setup().functions().get("action").functionId());
        assertEquals(List.of(), fit.functions(), "nothing new to store");

        FlowStep order = step("Order", "POST", "/order"); var sent = order.requestTemplate();
        FlowDefinition amounts = flow(order.withRequestTemplate(sent.with(sent.method(), sent.scheme(), sent.host(), sent.port(), sent.pathAndQuery(), List.of("Content-Type: application/json"), "{\"amount\":5}")));
        Scenario odd = bundled("odd-amounts"); String subject = FlowFit.subject(odd);
        FlowFit.Fit more = fit(odd, amounts);
        ProjectFunction made = more.functions().getFirst();
        assertEquals(made.id(), more.setup().functions().get(subject).functionId());
        assertNotEquals("fn", made.id(), "a request in Repeater that calls pay() would be stopped if it got a parameter");
        assertEquals(java.util.Set.of("amount"), made.params().keySet());
        known.add(made);
        assertEquals(List.of(), fit(odd, amounts).functions(), "and the next test uses that one");
    }

    @Test void aFunctionMadeForATestHasANameOfItsOwn() {
        known.add(new ProjectFunction("x", "Transfer", "F-2", Map.of(), Map.of()));
        assertEquals("Transfer 2", fit(REUSE, transfer()).functions().getFirst().name());
    }

    /** Two scenarios prepared together: the second one needs a value, and nothing can call the first one's function yet. */
    @Test void aFunctionThatIsNotStoredYetMayStillGetAParameter() {
        FlowStep pay = step("Pay", "POST", "/pay"); var sent = pay.requestTemplate();
        FlowDefinition amounts = flow(pay.withRequestTemplate(sent.with(sent.method(), sent.scheme(), sent.host(), sent.port(), sent.pathAndQuery(), List.of("Content-Type: application/json"), "{\"amount\":5}")));
        FlowFit.Prepared made = new FlowFit(planner(amounts), known, tests, true).prepare(List.of(AT_ONCE, bundled("odd-amounts")), amounts);
        assertEquals(2, made.tests().size());
        assertEquals(1, made.functions().size());
        assertEquals(java.util.Set.of("amount"), made.functions().getFirst().params().keySet());
    }

    @Test void nothingIsMadeWhenTheFlowHasNoPlaceForTheValue() {
        known.add(new ProjectFunction("fn", "pay", "F-1", Map.of(), Map.of()));
        assertEquals("fn", new FlowFit(planner(transfer()), known, tests, true).forFlow(bundled("odd-amounts").functions().getFirst(), transfer()).id());
    }

    @Test void severalTestsOfOneFlowShareItsFunction() {
        FlowDefinition flow = transfer();
        FlowFit.Prepared made = new FlowFit(planner(flow), known, tests, true).prepare(List.of(AT_ONCE, REUSE, OTHER, bundled("odd-amounts")), flow);
        assertEquals(List.of(AT_ONCE.id(), REUSE.id(), OTHER.id()), made.tests().stream().map(ScenarioTest::scenarioId).toList(), "what does not fit makes no test");
        assertEquals(1, made.functions().size());
        for (ScenarioTest test : made.tests()) assertEquals(made.functions().getFirst().id(), test.setup().functions().get(FlowFit.subject(test.scenario())).functionId());
        assertEquals(3, made.tests().stream().map(ScenarioTest::id).distinct().count());
    }

    /** Whether a GET changes something cannot be read from it, so the user may try; what cannot work at all stays closed. */
    @Test void whatOnlyLooksUselessCanStillBeTried() {
        FlowDefinition redeem = flow(step("Redeem", "GET", "/redeem?code=1"));
        FlowFit.Fit fit = fit(AT_ONCE, redeem);
        assertEquals(FlowFit.Kind.NO, fit.kind());
        assertEquals(List.of(), new FlowFit(planner(redeem), known, tests, true).prepare(List.of(REUSE), flow(step("Home", "GET", "/").withEnabled(false))).tests());
        FlowFit.Prepared made = new FlowFit(planner(redeem), known, tests, true).prepare(List.of(AT_ONCE), redeem);
        assertEquals(1, made.tests().size());
        assertEquals(List.of(), planner(redeem).with(made.functions()).estimate(AT_ONCE, made.tests().getFirst().setup()).problems());
        assertEquals(null, fit(bundled("odd-amounts"), flow(step("Home", "POST", "/"))).setup());
        assertEquals(List.of(), fit(REUSE, flow(gives("Login", "token"), uses(step("Read", "GET", "/me"), "token"))).setup().skippedCells(), "nothing is switched off then: it would send nothing");
    }

    @Test void aValueThatAnotherStepSendsTooIsNamed() {
        java.util.function.BiFunction<String, String, FlowStep> json = (name, body) -> { FlowStep step = step(name, "POST", "/" + name); var sent = step.requestTemplate();
            return step.withRequestTemplate(sent.with(sent.method(), sent.scheme(), sent.host(), sent.port(), sent.pathAndQuery(), List.of("Content-Type: application/json"), body)); };
        Scenario.Fn transfer = bundled("odd-amounts").functions().getFirst();
        FlowDefinition both = flow(json.apply("Quote", "{\"amount\":5}"), json.apply("Send", "{\"pay\":{\"amount\":5}}"));
        ProjectFunction made = new FlowFit(planner(both), known, tests, true).forFlow(transfer, both);
        known.add(made);
        ScenarioSetup.Passed passed = new ScenarioSetup.Passed(made.id(), Map.of());
        assertEquals("Quote", made.params().get("amount").stepId().isEmpty() ? "" : both.steps().stream().filter(step -> step.id().equals(made.params().get("amount").stepId())).findFirst().orElseThrow().name());
        assertEquals(List.of("amount is also in Send"), new FlowFit(planner(both), known, tests, true).elsewhere(transfer, passed));
        known.add(new ProjectFunction("late", "Late", both.id(), Map.of("amount", new ProjectFunction.Slot(both.steps().getLast().id(), "REQUEST_JSON_PATH", "pay.amount")), Map.of()));
        assertEquals(List.of(), new FlowFit(planner(both), known, tests, true).elsewhere(transfer, new ScenarioSetup.Passed("late", Map.of())), "chosen by hand: only later steps are named");
        FlowDefinition filled = flow(both.steps().getFirst(), both.steps().getLast().withInjectRules(List.of(new InjectRule("a", "a", true, InjectRule.Target.REQUEST_JSON_PATH, "pay.amount", InjectRule.ValueSourceType.VARIABLE, "amount", "", InjectRule.WriteStrategy.OVERWRITE, List.of()))));
        assertEquals(List.of(), new FlowFit(planner(filled), known, tests, true).elsewhere(transfer, passed), "a rule fills in that one");
    }

    @Test void largeRequestsDoNotHoldUpTheList() {
        String body = "{\"note\":\"" + "some text ".repeat(48_000) + "\"}";
        FlowDefinition flow = flow(java.util.stream.IntStream.range(0, 20).mapToObj(i -> { FlowStep step = step("S" + i, "POST", "/s"); var sent = step.requestTemplate();
            return step.withRequestTemplate(sent.with(sent.method(), sent.scheme(), sent.host(), sent.port(), sent.pathAndQuery(), List.of(), body)); }).toArray(FlowStep[]::new));
        for (int warm = 0; warm < 5; warm++) for (Scenario scenario : List.of(OTHER, AT_ONCE, REUSE)) fit(scenario, flow);
        long best = Long.MAX_VALUE; // the best of a few: other programs on a busy machine only make it slower
        for (int run = 0; run < 5 && best >= 400; run++) {
            long start = System.nanoTime();
            for (Scenario scenario : List.of(OTHER, AT_ONCE, REUSE)) fit(scenario, flow);
            best = Math.min(best, (System.nanoTime() - start) / 1_000_000);
        }
        assertTrue(best < 400, best + " ms");
    }
}
