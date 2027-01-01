package dev.nquangit.corestra.scenario;

import burp.api.montoya.persistence.PersistedObject;
import burp.api.montoya.persistence.Persistence;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.control.StepConditionOperator;
import dev.nquangit.corestra.flow.execution.ExecutionFailureType;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.http.answer.Answer;
import dev.nquangit.corestra.scenario.FunctionSteps.Step;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Functions that are made of calls of other functions, on a small shop where an order has to be approved before it can be paid. */
class StepFunctionTest {
    private final Map<String, FlowDefinition> flows = new HashMap<>();
    private final Map<String, ProjectFunction> functions = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    /** What the server says to a request instead: name → status. */
    private final Map<String, Integer> says = new HashMap<>();
    private final Map<String, String> orders = new LinkedHashMap<>();
    private final Set<String> roles = new java.util.HashSet<>(Set.of("admin"));
    private String status = "PENDING", list = "[101, 102, 103]"; private int reads, ready, money = 100;
    private Runnable before = () -> { }; /** What the server does instead of the usual: name and values → status, or null. */ private java.util.function.BiFunction<String, Map<String, String>, Integer> instead = (step, values) -> null;

    @BeforeEach void functions() {
        flow("create", Map.of(), "id"); flow("status", Map.of("id", "id"), "status"); flow("approve", Map.of("id", "id"), "x"); flow("pay", Map.of("id", "id", "amount", "amount"), "x");
        flow("cancel", Map.of("id", "id"), "x"); flow("list", Map.of(), "ids"); flow("job", Map.of(), "state"); flow("balance", Map.of(), "value"); flow("money", Map.of(), "value"); flow("topup", Map.of(), "x");
        functions.computeIfPresent("topup", (id, made) -> new ProjectFunction(id, id, id, made.params(), Map.of()));
        functions.computeIfPresent("approve", (id, made) -> new ProjectFunction(id, id, id, made.params(), Map.of()));
        for (String none : List.of("pay", "cancel")) functions.computeIfPresent(none, (id, made) -> new ProjectFunction(id, id, id, made.params(), Map.of()));
    }
    private void flow(String name, Map<String, String> params, String gives) {
        boolean read = Set.of("status", "list", "job", "balance", "money").contains(name);
        flows.put(name, new FlowDefinition(name, name, "", true, List.of(new FlowStep(name, name, true, "", new StoredRequestTemplate(read ? "GET" : "POST", "https", "shop.test", 443, "/" + name, List.of(), ""), gives.equals("x") ? List.of() : List.of(new ExtractRule("e", gives, true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.JSON_PATH, gives, gives, List.of())), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW)), null, null, null));
        Map<String, ProjectFunction.Slot> slots = new LinkedHashMap<>(); params.forEach((param, variable) -> slots.put(param, ProjectFunction.Slot.variable(variable)));
        functions.put(name, new ProjectFunction(name, name, name, slots, Map.of(gives, ProjectFunction.Slot.variable(gives))));
    }
    private ProjectFunction made(String name, List<String> params, Map<String, String> gives, FunctionSteps steps) { ProjectFunction made = new ProjectFunction(name, name, params, gives, steps); functions.put(name, made); return made; }
    private ProjectFunction made(String name, List<String> params, Map<String, String> gives, Step... steps) { return made(name, params, gives, new FunctionSteps(List.of(steps), List.of())); }
    private static List<FunctionSteps.Test> when(String value, StepConditionOperator is, String than) { return List.of(new FunctionSteps.Test(value, is, than)); }
    private static final StepConditionOperator IS = StepConditionOperator.EQUALS;

    private int answer(String step, String who, Map<String, String> values) {
        before.run(); String id = values.get("id");
        sent.add(step + (id == null || step.equals("create") ? "" : " " + id) + (who.equals("alice") ? "" : "/" + who));
        Integer said = instead.apply(step, values); if (said != null) return said; if (says.containsKey(step)) return says.get(step);
        switch (step) {
            case "create" -> { id = String.valueOf(1 + orders.size()); orders.put(id, status); values.put("id", id); }
            case "status" -> { if (orders.containsKey(id)) values.put("status", orders.get(id)); }
            case "approve" -> { if (!roles.contains(who)) return 403; orders.put(id, "APPROVED"); }
            case "pay" -> { if (!"APPROVED".equals(orders.get(id))) return 409; orders.put(id, "PAID"); money -= Integer.parseInt(values.getOrDefault("amount", "0")); }
            case "cancel" -> { if ("PAID".equals(orders.put(id, "CANCELLED"))) money += 5; }
            case "topup" -> money += 10;
            case "money" -> values.put("value", String.valueOf(money));
            case "list" -> values.put("ids", list);
            case "job" -> values.put("state", ++reads >= ready ? "done" : "pending");
            case "balance" -> values.put("value", String.valueOf(orders.size()));
            default -> throw new AssertionError(step);
        }
        return 200;
    }
    private ScenarioPlanner planner() { return new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))); }
    private ScenarioRunner runner() {
        FlowCaller caller = (flow, who, variables) -> {
            Map<String, String> values = new HashMap<>(variables); FlowStep step = flow.steps().getFirst();
            int status = answer(step.name(), who, values); Map<String, String> found = new HashMap<>(values); found.entrySet().removeAll(variables.entrySet());
            return new FlowCaller.Called(List.of(new StepExecutionRecord(step.id(), "request", "HTTP/1.1 " + status + " X\r\n\r\n", status, true, "", 1, 1, status == 200 ? found : Map.of(), ExecutionFailureType.NONE)), values, "");
        };
        var runner = new ScenarioRunner(planner(), caller, (who, record) -> Answer.byStatus(record.responseStatusCode()), id -> id);
        runner.settleMillis = 0; runner.lateMillis = 0; return runner;
    }
    private ScenarioRunner.Tried attempt(ProjectFunction function, Map<String, String> args) { assertEquals(List.of(), planner().made().problems(function)); return runner().tryFunction(function, args, "alice"); }
    private static List<String> way(ScenarioRunner.Tried tried) { return tried.path().stream().map(ScenarioResult.Turn::text).toList(); }
    private static void has(String text, String part) { assertTrue(text.contains(part), text); }

    private final Step create = Step.call("create", "order", Map.of()), approve = Step.call("approve", "ok", Map.of("id", "{{order.id}}")), pay = Step.call("pay", "paid", Map.of("id", "{{order.id}}", "amount", "{{amount}}"));

    // --- Try once -----------------------------------------------------------------------------------------------------

    @Test void oneFunctionMakesAnOrderThatAnAdminApprovesAndPaysIt() {
        ProjectFunction ready = made("paidOrder", List.of("amount"), Map.of("id", "{{order.id}}"), create, approve.as("admin"), pay);
        var tried = attempt(ready, Map.of("amount", "5"));
        assertEquals("", tried.problem());
        assertEquals(Map.of("id", "1"), tried.outputs());
        assertEquals(List.of("create", "approve 1/admin", "pay 1"), sent);
        assertEquals(List.of("order: accepted (200)", "ok as admin: accepted (200)", "paid: accepted (200)"), way(tried));
        assertEquals(List.of(1, 2, 3), tried.path().stream().map(ScenarioResult.Turn::at).toList());
        has(runner().tryFunction(ready, Map.of(), "alice").problem(), "“amount” a value");
    }

    @Test void onlyIfLooksAtTheAnswerAndSaysWhatItSaw() {
        Step read = Step.call("status", "now", Map.of("id", "{{order.id}}"));
        ProjectFunction ready = made("ready", List.of(), Map.of("id", "{{order.id}}"), create, read, approve.as("admin").onlyIf(when("{{now.status}}", IS, "pending"), false, false));
        assertEquals(List.of("order: accepted (200)", "now: accepted (200)", "If now.status (PENDING) = pending: yes", "ok as admin: accepted (200)"), way(attempt(ready, Map.of())));
        status = "APPROVED"; sent.clear();
        var tried = attempt(ready, Map.of());
        assertEquals(List.of("create", "status 2"), sent);
        assertEquals("If now.status (APPROVED) = pending: no", way(tried).getLast());
        has(tried.problem(), "did not make the call that decides: now.status (APPROVED) = pending was not true"); // the order is there, but nobody was asked what counts
    }

    @Test void otherwiseStopSaysWhatWasNeeded() {
        Step read = Step.call("status", "now", Map.of("id", "{{order.id}}"));
        status = "NEW";
        var tried = attempt(made("ready", List.of(), Map.of(), create, read, approve.as("admin").onlyIf(when("{{now.status}}", IS, "PENDING"), false, true)), Map.of());
        assertEquals("ok needs now.status (NEW) = PENDING, and that was not true, so ready stopped there", tried.problem());
    }

    @Test void aValueNobodyKnowsPicksNoWay() {
        says.put("status", 404);
        ProjectFunction ready = made("ready", List.of(), Map.of(), create, Step.call("status", "now", Map.of("id", "{{order.id}}")).goOn(true), approve.as("admin").onlyIf(when("{{now.status}}", StepConditionOperator.NOT_EQUALS, "PENDING"), false, false));
        var tried = attempt(ready, Map.of());
        has(tried.problem(), "Nobody can tell whether now.status ≠ PENDING: "); has(tried.problem(), "404");
        assertEquals(List.of("create", "status 1"), sent);
        // the other half may settle it: one "no" is enough for All, one "yes" for Any
        for (boolean any : List.of(true, false)) {
            sent.clear();
            var both = new ArrayList<>(when("{{now.status}}", IS, "PENDING")); both.addAll(when("{{now.http-status}}", any ? IS : StepConditionOperator.NOT_EQUALS, "404"));
            attempt(made("ready", List.of(), Map.of(), create, Step.call("status", "now", Map.of("id", "{{order.id}}")).goOn(true), approve.as("admin").onlyIf(both, any, false)), Map.of());
            assertEquals(any ? 3 : 2, sent.size(), sent.toString());
        }
    }

    @Test void aNumberThatIsNotClearIsNoNumber() {
        ProjectFunction check = made("check", List.of("have"), Map.of(), Step.call("balance", "now", Map.of()).onlyIf(when("{{have}}", StepConditionOperator.NUMERIC_GTE, "100"), false, false));
        assertEquals("", attempt(check, Map.of("have", "100")).problem());
        has(attempt(check, Map.of("have", "99.5")).problem(), "have (99.5) ≥ 100 was not true");
        has(attempt(check, Map.of("have", "a lot")).problem(), "“a lot” is not clearly one number");
    }

    @Test void forEachTakesEveryValueAndSaysWhatItLeftOut() {
        Step all = Step.call("list", "mine", Map.of()), cancel = Step.call("cancel", "gone", Map.of("id", "{{one}}"));
        var tried = attempt(made("clear", List.of(), Map.of(), all, Step.each("{{mine.ids}}", "one", 10, List.of(cancel))), Map.of());
        assertEquals("", tried.problem()); assertEquals(List.of("list", "cancel 101", "cancel 102", "cancel 103"), sent);
        assertEquals("gone #3: accepted (200)", way(tried).getLast());
        sent.clear();
        has(attempt(made("clear", List.of(), Map.of(), all, Step.each("{{mine.ids}}", "one", 2, List.of(cancel))), Map.of()).problem(), "1 of 3 values of {{mine.ids}} were not tried");
        assertEquals(List.of("list", "cancel 101", "cancel 102"), sent);
        list = "[]"; sent.clear();
        has(attempt(functions.get("clear"), Map.of()).problem(), "{{mine.ids}} has no value in it");
        list = "[1, 2"; has(attempt(functions.get("clear"), Map.of()).problem(), "starts like a JSON list, but is none");
        sent.clear();
        assertEquals("", attempt(made("typed", List.of(), Map.of(), Step.each("7, 8", "one", 10, List.of(cancel))), Map.of()).problem());
        assertEquals(List.of("cancel 7", "cancel 8"), sent);
    }

    @Test void repeatGoesOnUntilItIsTrueAndNeverWithoutEnd() {
        ready = 3;
        ProjectFunction wait = made("wait", List.of(), Map.of("state", "{{now.state}}"), Step.repeat(when("{{now.state}}", IS, "done"), 5, "0", List.of(Step.call("job", "now", Map.of()))));
        var tried = attempt(wait, Map.of());
        assertEquals("", tried.problem()); assertEquals(3, sent.size()); assertEquals("done", tried.outputs().get("state"));
        reads = 0; ready = 99; sent.clear();
        has(attempt(wait, Map.of()).problem(), "After 5 rounds now.state (pending) = done was still not true");
        assertEquals(5, sent.size());
    }

    @Test void theResultOfTheRoundBeforeIsNotUsedAgain() {
        before = () -> { if (sent.size() == 1) says.put("status", 404); };
        orders.put("1", "PAID");
        var tried = attempt(made("twice", List.of(), Map.of(), Step.each("1, 2", "one", 5, List.of(Step.call("status", "now", Map.of("id", "{{one}}")).goOn(true), Step.call("cancel", "gone", Map.of("id", "{{one}}")).onlyIf(when("{{now.status}}", IS, "PAID"), false, false)))), Map.of());
        assertEquals(List.of("status 1", "cancel 1", "status 2"), sent);
        has(tried.problem(), "Nobody can tell");
    }

    @Test void cleanUpRunsAlsoAfterARefusalAndTellsWhenItFails() {
        Step cancel = Step.call("cancel", "undo", Map.of("id", "{{order.id}}"));
        ProjectFunction order = made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(create, pay), List.of(cancel)));
        var tried = attempt(order, Map.of("amount", "5"));
        has(tried.problem(), "409"); assertEquals(List.of("create", "pay 1", "cancel 1"), sent); assertEquals(List.of(), tried.notes());
        assertEquals("Clean-up: undo: accepted (200)", way(tried).getLast());
        says.put("cancel", 500);
        tried = attempt(order, Map.of("amount", "5"));
        has(tried.notes().toString(), "Clean-up of order did not work: "); has(tried.problem(), "409");
        says.clear(); says.put("create", 403); sent.clear();
        tried = attempt(order, Map.of("amount", "5"));
        assertEquals(List.of("create"), sent); assertEquals(List.of(), tried.notes());
        assertEquals("Clean-up: undo was not needed, because {{order.id}} has no value", way(tried).getLast());
    }

    @Test void stopLeavesTheCleanUpForLater() {
        Step cancel = Step.call("cancel", "undo", Map.of("id", "{{order.id}}"));
        ProjectFunction order = made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(create, pay), List.of(cancel)));
        before = () -> { if (!sent.isEmpty()) Thread.currentThread().interrupt(); };
        var tried = runner().tryFunction(order, Map.of("amount", "5"), "alice");
        assertTrue(Thread.interrupted()); before = () -> { };
        assertEquals("Stopped", tried.problem());
        assertEquals(1, tried.cleanUp().size()); assertEquals("undo (id = 1)", tried.cleanUp().getFirst().shown());
        assertFalse(sent.contains("cancel 1"));
        var later = runner().cleanUp(tried.cleanUp().getFirst());
        assertEquals("", later.problem()); assertEquals("cancel 1", sent.getLast()); assertEquals("CANCELLED", orders.get("1"));
    }

    @Test void theLimitKeepsRoomForTheCleanUp() {
        Step cancel = Step.call("cancel", "undo", Map.of("id", "{{order.id}}")), job = Step.call("job", "now", Map.of());
        ready = 99;
        ProjectFunction busy = made("busy", List.of(), Map.of(), new FunctionSteps(List.of(create, Step.repeat(when("{{now.state}}", IS, "done"), 50, "", List.of(job))), List.of(cancel), 6, 60));
        has(attempt(busy, Map.of()).problem(), "The most requests busy may send, 6 with its clean-up, was reached");
        assertEquals(6, sent.size()); assertEquals("cancel 1", sent.getLast());
    }

    @Test void waitingIsPartOfTheTimeItMayTake() {
        ProjectFunction slow = made("slow", List.of(), Map.of(), new FunctionSteps(List.of(Step.call("job", "now", Map.of()), Step.wait("30"), create), List.of(), 10, 5));
        has(attempt(slow, Map.of()).problem(), "would take longer than the 5 s slow may take"); assertEquals(List.of("job"), sent);
        assertEquals(5, planner().made().waits(slow));
    }

    @Test void aFunctionOfStepsCallsAnother() {
        made("ready", List.of(), Map.of("id", "{{order.id}}"), create, approve.as("admin"));
        var tried = attempt(made("paidOrder", List.of("amount"), Map.of("id", "{{first.id}}"), Step.call("ready", "first", Map.of()), Step.call("pay", "paid", Map.of("id", "{{first.id}}", "amount", "{{amount}}"))), Map.of("amount", "5"));
        assertEquals("", tried.problem()); assertEquals(List.of("create", "approve 1/admin", "pay 1"), sent); assertEquals("1", tried.outputs().get("id"));
        has(way(tried).toString(), "ready › order: accepted");
        roles.clear();
        has(attempt(functions.get("paidOrder"), Map.of("amount", "5")).problem(), "paidOrder stopped at first: 1 approve (ready › ok) was refused with 403");
    }

    // --- what is wrong before anything is sent ------------------------------------------------------------------------

    @Test void problemsAreSaidInWordsBeforeAnythingIsSent() {
        var made = Map.<String, ProjectFunction>of(
                "nothing before it gives {{order.id}}", made("a", List.of(), Map.of(), approve, create),
                "used twice", made("a", List.of(), Map.of(), create, create),
                "a would call itself: a → b → a", made("b", List.of(), Map.of(), Step.call("a", "x", Map.of())),
                "its function was deleted", made("a", List.of(), Map.of(), Step.call("gone", "x", Map.of())),
                "give id a value", made("a", List.of(), Map.of(), Step.call("approve", "x", Map.of())),
                "may have at most 200 rounds", made("a", List.of(), Map.of(), Step.each("1, 2", "one", 300, List.of(create))),
                "needs something to compare with", made("a", List.of("v"), Map.of(), create.onlyIf(when("{{v}}", StepConditionOperator.NUMERIC_GT, ""), false, false)),
                "Say until when", made("a", List.of(), Map.of(), Step.repeat(List.of(), 3, "", List.of(create))),
                "Say what id is", made("a", List.of(), Map.of("id", ""), create),
                "A clean-up call cannot decide", made("a", List.of(), Map.of(), new FunctionSteps(List.of(create), List.of(Step.call("job", "x", Map.of()).decides(true)))));
        made.forEach((problem, function) -> {
            functions.put("a", function.name().equals("b") ? new ProjectFunction("a", "a", List.of(), Map.of(), new FunctionSteps(List.of(Step.call("b", "x", Map.of())), List.of())) : function);
            functions.put("b", function.name().equals("b") ? function : create());
            has(planner().made().problems(functions.get("a")).toString(), problem);
            assertFalse(runner().tryFunction(functions.get("a"), Map.of(), "alice").problem().isBlank(), problem);
        });
        assertEquals(List.of(), sent);
    }
    private ProjectFunction create() { return functions.get("create"); }

    @Test void aParameterThatNoStepUsesIsSaid() { // trying a hundred values for it would read OK, and had tested nothing
        has(planner().made().problems(made("a", List.of("v"), Map.of(), create)).toString(), "No step uses {{v}}, so trying values for it would test nothing");
        assertEquals(List.of(), planner().made().problems(made("a", List.of("v"), Map.of(), create.onlyIf(when("{{v}}", IS, "1"), false, false))));
        assertEquals(List.of(), planner().made().problems(made("a", List.of("v"), Map.of("gives", "{{v}}"), create)));
    }

    @Test void theMostItSendsIsCountedThroughLoops() {
        made("inner", List.of(), Map.of(), new FunctionSteps(List.of(create, Step.each("1, 2, 3", "one", 10, List.of(Step.call("cancel", "gone", Map.of("id", "{{one}}")))), Step.repeat(when("{{now.state}}", IS, "done"), 5, "2", List.of(Step.call("job", "now", Map.of())))), List.of(Step.call("balance", "b", Map.of())), 100, 60));
        var plan = planner().made();
        assertEquals(1 + 3 + 5 + 1, plan.sends(functions.get("inner"), any -> true)); assertEquals(8, plan.waits(functions.get("inner")));
        assertEquals(4, plan.sends(functions.get("inner"), ScenarioPlanner::changesState));
        ProjectFunction outer = made("outer", List.of(), Map.of(), new FunctionSteps(List.of(Step.repeat(when("{{x.answer}}", IS, "accepted"), 4, "", List.of(Step.call("inner", "x", Map.of())))), List.of(), 25, 60));
        assertEquals(25, plan.sends(outer, any -> true)); assertEquals(32, plan.waits(outer));
    }

    // --- in a test ----------------------------------------------------------------------------------------------------

    private static final Scenario REFUSES = Scenario.create("s", "Pay").withFunctions(List.of(new Scenario.Fn("pay", List.of("amount"), List.of(), "")))
            .withRun(List.of(Scenario.Block.call("pay", Scenario.Who.ME, Map.of("amount", "5")))).withRules(List.of(Scenario.Rule.refused(Scenario.Who.ME)));
    private ScenarioSetup setup(String function) { return ScenarioSetup.empty().withPeople("alice", "").withFunctions(Map.of("pay", new ScenarioSetup.Passed(function, Map.of()))); }
    private final List<ScenarioResult> rows = new ArrayList<>(); private ScenarioRunner.Summary summary;
    private ScenarioResult run(Scenario scenario, ScenarioSetup setup) {
        rows.clear(); assertEquals(List.of(), planner().estimate(scenario, setup).problems());
        summary = runner().run(scenario, setup, rows::add, ignored -> { });
        return rows.getLast();
    }

    @Test void theCallThatDecidesIsTheAnswerOfTheFunction() {
        made("order", List.of("amount"), Map.of(), create, pay);
        var row = run(REFUSES, setup("order"));
        assertEquals(List.of("create", "pay 1"), sent);
        has(row.reasons().toString(), "409"); assertEquals(409, row.sent().get(row.focus()).status());
        assertTrue(row.verdict() == ScenarioResult.Verdict.OK || row.verdict() == ScenarioResult.Verdict.CHECK, row.toString());
        made("order", List.of("amount"), Map.of(), create, approve.as("admin"), pay);
        row = run(REFUSES, setup("order"));
        assertEquals(ScenarioResult.Verdict.PROVEN, row.verdict(), row.toString());
        assertEquals("pay (amount = 5)", row.path().getFirst().text()); assertEquals(4, row.path().size());
    }

    @Test void whenItWasSkippedNobodyKnows() {
        made("order", List.of("amount"), Map.of(), create, Step.call("status", "now", Map.of("id", "{{order.id}}")), pay.onlyIf(when("{{now.status}}", IS, "APPROVED"), false, false));
        var row = run(REFUSES, setup("order"));
        assertEquals(ScenarioResult.Verdict.NO_ANSWER, row.verdict(), row.toString());
        has(row.reasons().toString(), "did not make the call that decides: now.status (PENDING) = APPROVED was not true");
    }

    @Test void aRefusalBeforeTheCallThatDecidesIsNoRefusalOfIt() {
        roles.clear();
        made("order", List.of("amount"), Map.of(), create, approve.as("admin"), pay);
        var row = run(REFUSES, setup("order"));
        assertEquals(ScenarioResult.Verdict.NO_ANSWER, row.verdict(), row.toString());
        has(row.reasons().toString(), "stopped at ok"); assertFalse(sent.contains("pay 1"));
    }

    @Test void cleanUpThatFailsKeepsTheVerdictAndWarns() {
        says.put("cancel", 500);
        made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(create, approve.as("admin"), pay), List.of(Step.call("cancel", "undo", Map.of("id", "{{order.id}}")))));
        var row = run(REFUSES, setup("order"));
        assertEquals(ScenarioResult.Verdict.PROVEN, row.verdict(), row.toString());
        has(row.reasons().toString(), "Clean-up of order did not work"); has(summary.warnings().toString(), "may start from another state");
    }

    @Test void itPreparesEveryCaseAndGivesValuesToARule() {
        made("prepare", List.of(), Map.of(), create, approve.as("admin"));
        made("read", List.of(), Map.of("value", "{{now.value}}"), Step.call("balance", "now", Map.of()));
        Scenario scenario = Scenario.create("s", "Order").withFunctions(List.of(new Scenario.Fn("pay", List.of(), List.of(), ""), new Scenario.Fn("have", List.of(), List.of("value"), "")))
                .withRun(List.of(Scenario.Block.call("pay", Scenario.Who.ME, Map.of()))).withRules(List.of(Scenario.Rule.change("have", "value", Scenario.Compare.AT_LEAST, "1", Scenario.When.ALWAYS)));
        ScenarioSetup setup = ScenarioSetup.empty().withPeople("alice", "").withFunctions(Map.of("pay", new ScenarioSetup.Passed("create", Map.of()), "have", new ScenarioSetup.Passed("read", Map.of()))).withBefore("prepare");
        var row = run(scenario, setup);
        has(sent.toString(), "create, approve 1/admin, "); has(sent.toString(), "balance, create, balance");
        assertEquals(ScenarioResult.Verdict.OK, row.verdict(), row.toString());
        roles.clear(); row = run(scenario, setup);
        assertEquals(ScenarioResult.Verdict.NO_ANSWER, row.verdict(), row.toString()); has(row.reasons().toString(), "Before each case, prepare did not work: 1 approve (ok) · before the case was refused with 403");
    }

    @Test void openInManualTestingGoesTheWayTheCaseWent() {
        Step read = Step.call("status", "now", Map.of("id", "{{order.id}}"));
        made("order", List.of("amount"), Map.of(), create, read, approve.as("admin").onlyIf(when("{{now.status}}", IS, "PENDING"), false, false), pay);
        status = "APPROVED"; var row = run(REFUSES, setup("order"));
        assertEquals(List.of("create", "status 1", "pay 1"), sent);
        CaseFlow flow = runner().caseFlow(REFUSES, setup("order"), Map.of(), ScenarioRun.label(row), row.path());
        assertEquals(3, flow.flow().steps().size(), flow.flow().steps().stream().map(FlowStep::name).toList().toString());
        assertEquals(3, sent.size());
        status = "PENDING"; row = run(REFUSES, setup("order"));
        assertEquals(4, runner().caseFlow(REFUSES, setup("order"), Map.of(), ScenarioRun.label(row), row.path()).flow().steps().size());
    }

    // --- what the clean-up must not hide ------------------------------------------------------------------------------

    private final Step cancel = Step.call("cancel", "undo", Map.of("id", "{{order.id}}"));
    private static Scenario vary(Scenario scenario, String values) { var call = scenario.run().getFirst(); return scenario.withRun(List.of(Scenario.Block.vary("a", values, List.of(Scenario.Block.call("pay", call.as(), Map.of("amount", "{{a}}")))))); }
    private static Scenario money(String than, Scenario.When when) {
        return Scenario.create("s", "Order").withFunctions(List.of(new Scenario.Fn("pay", List.of("amount"), List.of(), ""), new Scenario.Fn("have", List.of(), List.of("value"), "")))
                .withRun(List.of(Scenario.Block.call("pay", Scenario.Who.ME, Map.of("amount", "5")))).withRules(List.of(Scenario.Rule.change("have", "value", Scenario.Compare.EXACTLY, than, when)));
    }
    private static ScenarioSetup moneySetup(String function) { return ScenarioSetup.empty().withPeople("alice", "").withFunctions(Map.of("pay", new ScenarioSetup.Passed(function, Map.of()), "have", new ScenarioSetup.Passed("money", Map.of()))); }
    private List<ScenarioResult.Verdict> verdicts() { return rows.stream().filter(row -> !ScenarioRunner.control(row.label())).map(ScenarioResult::verdict).toList(); }

    @Test void valuesAreReadBeforeTheCleanUp() {
        made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(create, approve.as("admin"), pay), List.of(cancel)));
        run(vary(money("-{{a}}", Scenario.When.ACCEPTED), "9, 5"), moneySetup("order"));
        assertEquals(List.of(ScenarioResult.Verdict.OK, ScenarioResult.Verdict.OK), verdicts(), rows.toString());
        has(sent.toString(), "pay 1, money, cancel 1, money, create"); assertEquals("Clean-up: undo: accepted (200)", rows.getFirst().path().getLast().text());
        run(vary(money("0", Scenario.When.ACCEPTED), "9, 5"), moneySetup("order"));
        assertEquals(List.of(ScenarioResult.Verdict.PROVEN, ScenarioResult.Verdict.PROVEN), verdicts(), rows.toString());
    }

    @Test void theCleanUpOfAFunctionInsideIsSaidBecauseItCameFirst() {
        made("inner", List.of("amount"), Map.of(), new FunctionSteps(List.of(create, approve.as("admin"), pay), List.of(cancel)));
        made("order", List.of("amount"), Map.of(), Step.call("inner", "all", Map.of("amount", "{{amount}}")));
        var row = run(money("-5", Scenario.When.ACCEPTED), moneySetup("order"));
        assertEquals(ScenarioResult.Verdict.CHECK, row.verdict(), row.toString()); has(row.reasons().toString(), "was cleaned up again");
        row = run(money("0", Scenario.When.ACCEPTED), moneySetup("order"));
        assertEquals(ScenarioResult.Verdict.NO_ANSWER, row.verdict(), row.toString());
    }

    @Test void whatTheOtherCallsDidIsPartOfTheVerdict() {
        says.put("pay", 403);
        made("order", List.of("amount"), Map.of(), create, Step.call("topup", "top", Map.of()), pay);
        var row = run(money("0", Scenario.When.REFUSED), moneySetup("order"));
        assertEquals(ScenarioResult.Verdict.CHECK, row.verdict(), row.toString()); has(row.reasons().toString(), "1 create (order), 1 topup (top) were accepted in this case too");
    }

    @Test void aRefusalThatWentOnMayBeTheOnlyReason() {
        before = () -> { if (orders.size() == 2) roles.clear(); else roles.add("admin"); };
        made("order", List.of("amount"), Map.of(), create, approve.as("admin").goOn(true), pay);
        run(vary(REFUSES, "5, 6"), setup("order"));
        assertEquals(List.of(ScenarioResult.Verdict.PROVEN, ScenarioResult.Verdict.CHECK), verdicts(), rows.toString()); has(rows.get(1).reasons().toString(), "was refused with 403, so that may be the only reason");
        // where the function works all the same, that refusal does not matter: a clean-up of what may not be there
        orders.clear(); before = () -> { }; roles.add("admin"); says.put("cancel", 404);
        made("order", List.of("amount"), Map.of(), Step.call("cancel", "old", Map.of("id", "99")).goOn(true), create, approve.as("admin").onlyIf(when("{{amount}}", IS, "5"), false, false), pay.decides(true));
        run(vary(REFUSES, "5, 6"), setup("order"));
        assertEquals(List.of(ScenarioResult.Verdict.PROVEN, ScenarioResult.Verdict.OK), verdicts(), rows.toString());
    }

    @Test void anAcceptedCallAfterARefusedOneIsNoProofUntilSomebodySaysWhichCounts() {
        made("order", List.of("amount"), Map.of(), create, pay.goOn(true), Step.call("topup", "log", Map.of()));
        var row = run(REFUSES, setup("order"));
        assertEquals(ScenarioResult.Verdict.CHECK, row.verdict(), row.toString()); has(row.reasons().toString(), "turn on “Its answer decides”");
        made("order", List.of("amount"), Map.of(), create, pay.goOn(true), Step.call("topup", "log", Map.of()).decides(true));
        assertEquals(ScenarioResult.Verdict.PROVEN, run(REFUSES, setup("order")).verdict());
    }

    @Test void stopKeepsTheAnswerThatHadCome() {
        ProjectFunction order = made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(create, approve.as("admin"), pay), List.of(cancel)));
        before = () -> Thread.currentThread().interrupt(); // while the order is made
        var tried = runner().tryFunction(order, Map.of("amount", "5"), "alice"); assertTrue(Thread.interrupted());
        assertEquals(List.of("undo (id = 1)"), tried.cleanUp().stream().map(ScenarioRunner.CleanUp::shown).toList());
        rows.clear(); summary = runner().run(REFUSES, setup("order"), rows::add, ignored -> { }); assertTrue(Thread.interrupted());
        assertEquals(List.of("undo (id = 2)"), summary.cleanUp().stream().map(ScenarioRunner.CleanUp::shown).toList());
        before = () -> { if (!sent.isEmpty() && sent.getLast().startsWith("pay")) Thread.currentThread().interrupt(); }; // while it is cancelled: done is done
        tried = runner().tryFunction(order, Map.of("amount", "5"), "alice"); assertTrue(Thread.interrupted());
        assertEquals("cancel 3", sent.getLast()); assertEquals(List.of(), tried.cleanUp());
    }

    @Test void stopInALoopOfTheCleanUpGoesOnWithTheNextValue() {
        ProjectFunction clear = made("clear", List.of(), Map.of(), new FunctionSteps(List.of(Step.call("list", "mine", Map.of())), List.of(Step.each("{{mine.ids}}", "one", 10, List.of(Step.call("cancel", "gone", Map.of("id", "{{one}}")))))));
        before = () -> { if (sent.size() == 2) Thread.currentThread().interrupt(); };
        var tried = runner().tryFunction(clear, Map.of(), "alice"); assertTrue(Thread.interrupted()); before = () -> { };
        assertEquals(List.of("list", "cancel 101", "cancel 102"), sent);
        functions.remove("clear"); // not saved, or changed since: what is left stays what it was
        assertEquals("", runner().cleanUp(tried.cleanUp().getFirst()).problem()); assertEquals(List.of("list", "cancel 101", "cancel 102", "cancel 103"), sent);
    }

    @Test void everyObjectOfALoopIsCleanedUp() {
        before = () -> { if (orders.size() == 2) says.put("create", 403); };
        ProjectFunction many = made("many", List.of(), Map.of(), new FunctionSteps(List.of(Step.each("1, 2, 3", "n", 5, List.of(create))), List.of(cancel, Step.call("job", "out", Map.of()))));
        var tried = attempt(many, Map.of());
        assertEquals(List.of("create", "create", "create", "cancel 2", "cancel 1", "job"), sent, way(tried).toString()); assertEquals(List.of(), tried.notes());
        assertEquals(3 + 3 + 1, planner().made().sends(many, any -> true));
        says.clear(); before = () -> { if (sent.size() == 3) Thread.currentThread().interrupt(); }; sent.clear(); orders.clear();
        tried = runner().tryFunction(many, Map.of(), "alice"); assertTrue(Thread.interrupted()); before = () -> { };
        assertEquals("undo (id = 2), undo (id = 1), out", tried.cleanUp().getFirst().shown());
        assertEquals("", runner().cleanUp(tried.cleanUp().getFirst()).problem()); assertEquals(List.of("cancel 2", "cancel 1", "job"), sent.subList(4, sent.size()));
    }

    @Test void noAnswerIsNotNothingToCleanUp() {
        says.put("create", 0);
        var tried = attempt(made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(create, pay), List.of(cancel))), Map.of("amount", "5"));
        has(tried.notes().toString(), "Clean-up of order did not work: undo was not called: "); assertEquals(1, tried.notes().size());
    }

    @Test void aFailedCleanUpCanBeTriedAgain() {
        says.put("cancel", 500);
        var tried = attempt(made("order", List.of(), Map.of(), new FunctionSteps(List.of(create), List.of(cancel))), Map.of());
        assertEquals("undo (id = 1)", tried.cleanUp().getFirst().shown());
        var again = runner().cleanUp(tried.cleanUp().getFirst());
        has(again.problem(), "500"); assertEquals("undo (id = 1)", again.cleanUp().getFirst().shown());
        says.clear(); again = runner().cleanUp(again.cleanUp().getFirst()); assertEquals("", again.problem()); assertEquals(List.of(), again.cleanUp());
    }

    @Test void theCleanUpKeepsToTheLimitsToo() {
        String ids = java.util.stream.IntStream.rangeClosed(1, 150).mapToObj(String::valueOf).collect(java.util.stream.Collectors.joining(", "));
        ProjectFunction clear = made("clear", List.of("ids"), Map.of(), new FunctionSteps(List.of(create), List.of(Step.each("{{ids}}", "one", 200, List.of(Step.call("cancel", "gone", Map.of("id", "{{one}}"))))), 10, 5));
        has(planner().made().problems(clear).toString(), "Its clean-up alone may send 200 requests, but clear may send at most 10");
        has(runner().tryFunction(clear, Map.of("ids", ids), "alice").problem(), "clean-up alone"); assertEquals(List.of(), sent);
        made("inner", List.of(), Map.of(), new FunctionSteps(List.of(create), List.of(cancel, Step.call("balance", "b", Map.of())), 10, 60));
        var tried = attempt(made("outer", List.of(), Map.of(), new FunctionSteps(List.of(Step.each(ids, "n", 200, List.of(Step.call("inner", "x", Map.of())))), List.of(Step.call("job", "j", Map.of())), 11, 60)), Map.of());
        has(tried.problem(), "The most requests outer may send, 11 with its clean-up, was reached"); assertEquals(10, sent.size(), sent.toString()); assertEquals("job", sent.getLast());
    }

    @Test void aStepThatIsLeftOutGivesNothingInThatRound() {
        var tried = attempt(made("loop", List.of(), Map.of(), Step.each("1, 2", "n", 5, List.of(create.onlyIf(when("{{n}}", IS, "1"), false, false), cancel))), Map.of());
        assertEquals(List.of("create", "cancel 1"), sent); has(tried.problem(), "{{order.id}} has no value: order was left out, because n (2) = 1 was not true");
    }

    @Test void aConditionWithoutBracesIsSaid() {
        has(planner().made().problems(made("a", List.of(), Map.of(), create, approve.onlyIf(when("order.id", IS, "1"), false, false))).toString(), "needs a value in {{ }}");
    }

    @Test void openInManualTestingStopsWhereTheCaseStopped() {
        made("order", List.of("amount"), Map.of("sum", "{{amount}}"), new FunctionSteps(List.of(Step.call("list", "mine", Map.of()), Step.each("{{mine.ids}}", "one", 2, List.of(Step.call("status", "st", Map.of("id", "{{one}}")).goOn(true))), Step.call("topup", "paid", Map.of()).decides(true)), List.of(Step.call("cancel", "undo", Map.of("id", "9")))));
        var row = run(REFUSES, setup("order"));
        assertEquals(List.of("list", "status", "status", "cancel"), names(row));
        says.put("create", 201);
        made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(create, pay), List.of(Step.call("balance", "b", Map.of()))));
        assertEquals(List.of("create", "balance"), names(run(REFUSES, setup("order"))));
    }
    @Test void openInManualTestingKnowsWhichCleanUpStepEnded() {
        instead = (step, values) -> step.equals("create") && !sent.isEmpty() && sent.stream().filter("create"::equals).count() == 2 ? (Integer) 201 : null; // the second order has no id
        made("order", List.of("amount"), Map.of("sum", "{{amount}}"), new FunctionSteps(List.of(create, Step.call("create", "second", Map.of())), List.of(Step.each("1", "k", 2, List.of(Step.call("balance", "b", Map.of()), cancel)), Step.call("cancel", "other", Map.of("id", "{{second.id}}")), Step.call("job", "j", Map.of()))));
        ScenarioResult row = run(REFUSES, setup("order"));
        assertEquals(List.of("create", "create", "balance", "cancel", "job"), sent.stream().map(each -> each.split(" ")[0]).toList(), row.path().toString()); assertEquals(List.of("create", "create", "balance", "cancel", "job"), names(row));
    }

    private List<String> names(ScenarioResult row) { return names(REFUSES, setup("order"), row); }
    private List<String> names(Scenario scenario, ScenarioSetup setup, ScenarioResult row) { return runner().caseFlow(scenario, setup, Map.of(), ScenarioRun.label(row), row.path()).flow().steps().stream().map(step -> step.name().replaceFirst("^(\\d+ )?", "").split(" ")[0]).toList(); }

    @Test void anErrorOfCorestraStillCleansUp() {
        before = () -> { if (sent.size() == 1) { sent.add("boom"); throw new IllegalStateException("boom"); } };
        var tried = attempt(made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(create, pay), List.of(cancel))), Map.of("amount", "5"));
        has(tried.problem(), "boom"); assertEquals("cancel 1", sent.getLast());
    }

    // --- Stop, limits and late values ---------------------------------------------------------------------------------

    /** Money that moves later than the answer. */
    private final List<long[]> moves = new ArrayList<>();
    private void later(long millis, int by) { moves.add(new long[] {System.nanoTime() + millis * 1_000_000, by}); }
    private void arrive() { moves.removeIf(each -> { if (each[0] > System.nanoTime()) return false; money += (int) each[1]; return true; }); }
    private static List<String> left(List<ScenarioRunner.CleanUp> all) { return all.stream().map(ScenarioRunner.CleanUp::shown).toList(); }

    @Test void aLateChangeIsSeenAlsoBehindTheCleanUp() {
        before = this::arrive; var runner = runner(); runner.lateMillis = 600;
        instead = (step, values) -> { if (!step.equals("topup")) return null; if (money == 100) money--; else if (sent.stream().filter("topup"::equals).count() == 3) later(250, -50); return 200; };
        made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(Step.call("topup", "n", Map.of()).onlyIf(when("{{amount}}", StepConditionOperator.EXISTS, ""), false, false)), List.of(Step.call("job", "j", Map.of()))));
        Scenario atMost5 = vary(money("0", Scenario.When.ACCEPTED), "1, 2, 3"); atMost5 = atMost5.withRules(List.of(Scenario.Rule.change("have", "value", Scenario.Compare.AT_LEAST, "-5", Scenario.When.ACCEPTED)));
        rows.clear(); summary = runner.run(atMost5, moneySetup("order"), rows::add, ignored -> { });
        assertEquals(ScenarioResult.Verdict.NO_ANSWER, rows.getLast().verdict(), rows.toString()); has(rows.getLast().reasons().toString(), "moved after this case had been judged"); has(summary.warnings().toString(), "99 → 49");
    }

    @Test void whatTheCleanUpDoesLateIsNotBlamedOnTheNextCase() {
        before = this::arrive;
        instead = (step, values) -> switch (step) { case "pay" -> { later(50, -Integer.parseInt(values.get("amount"))); yield 200; } case "cancel" -> { later(50, 5); yield 200; } default -> null; };
        made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(create, pay), List.of(cancel)));
        run(vary(money("-{{a}}", Scenario.When.ACCEPTED), "5, 6, 7"), moneySetup("order").withLimits(500, 150));
        assertEquals(List.of(ScenarioResult.Verdict.OK, ScenarioResult.Verdict.OK, ScenarioResult.Verdict.OK), verdicts(), rows.toString());
    }

    @Test void howLongTheCleanUpTakesIsLearnedFromTheFirstOne() {
        for (int tooMuch : new int[] {0, 5}) {
            money = 100; before = () -> { try { Thread.sleep(40); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); } arrive(); }; var runner = runner(); runner.lateMillis = 600;
            instead = (step, values) -> switch (step) { case "pay" -> { int a = Integer.parseInt(values.get("amount")); money -= a == 6 ? a + tooMuch : a; yield 200; } case "cancel" -> { later(130, 5); yield 200; } default -> null; };
            made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(create, pay), List.of(cancel)));
            rows.clear(); runner.run(vary(money("-{{a}}", Scenario.When.ACCEPTED), "5, 6, 7"), moneySetup("order"), rows::add, ignored -> { });
            assertEquals(List.of(ScenarioResult.Verdict.OK, tooMuch == 0 ? ScenarioResult.Verdict.OK : ScenarioResult.Verdict.PROVEN, ScenarioResult.Verdict.OK), verdicts(), rows.toString());
        }
    }

    @Test void aLateChangeDuringTheCleanUpOfAnotherCaseTakesTheOkBack() {
        for (int own : new int[] {0, 1}) {
            money = 100; int[] due = {0}; var runner = runner(); runner.lateMillis = 600;
            instead = (step, values) -> {
                if (step.equals("job") && due[0] == 2) { money -= 50; due[0] = 0; }
                if (!step.equals("pay")) return null;
                switch (values.get("amount")) { case "1" -> money--; case "3" -> due[0] = 1; case "4" -> { money -= own; due[0] = 2; } default -> { } } return 200; };
            made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(Step.call("create", "order", Map.of()), pay), List.of(Step.call("job", "j", Map.of()))));
            Scenario atMost5 = vary(money("0", Scenario.When.ACCEPTED), "1, 2, 3, 4").withRules(List.of(Scenario.Rule.change("have", "value", Scenario.Compare.AT_LEAST, "-5", Scenario.When.ACCEPTED)));
            rows.clear(); summary = runner.run(atMost5, moneySetup("order"), rows::add, ignored -> { });
            assertTrue(rows.stream().anyMatch(row -> row.label().contains("3") && row.verdict() == ScenarioResult.Verdict.NO_ANSWER), rows.toString()); has(summary.warnings().toString(), "had been judged");
        }
    }

    @Test void whatTheCleanUpMovesItselfTakesNoOkBack() {
        money = 100; var runner = runner(); runner.lateMillis = 600;
        instead = (step, values) -> switch (step) { case "pay" -> { if (values.get("amount").equals("1")) money--; yield 200; } case "cancel" -> { money++; yield 200; } default -> null; };
        made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(create, pay), List.of(cancel)));
        Scenario none = vary(money("0", Scenario.When.ACCEPTED), "1, 2, 3, 4").withRules(List.of(Scenario.Rule.change("have", "value", Scenario.Compare.AT_MOST, "0", Scenario.When.ACCEPTED)));
        rows.clear(); summary = runner.run(none, moneySetup("order"), rows::add, ignored -> { });
        assertEquals(java.util.Collections.nCopies(4, ScenarioResult.Verdict.OK), verdicts(), rows.toString()); assertEquals(List.of(), summary.warnings());
    }

    private ScenarioRunner.Summary refunds(String amounts, int late, java.util.function.IntUnaryOperator given) {
        money = 100; int[] paid = {0}; before = this::arrive; var runner = runner(); runner.lateMillis = 600;
        instead = (step, values) -> switch (step) { case "pay" -> { paid[0] = Integer.parseInt(values.get("amount")); money -= paid[0]; if (late > 0 && paid[0] == 5) later(late, -50); yield 200; } case "cancel" -> { money += given.applyAsInt(paid[0]); yield 200; } default -> null; };
        made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(create, pay), List.of(cancel)));
        rows.clear(); return runner.run(vary(money("-{{a}}", Scenario.When.ACCEPTED), amounts), moneySetup("order"), rows::add, ignored -> { });
    }

    @Test void aCleanUpThatKeepsAFeeTakesNoOkBack() {
        summary = refunds("1, 0, 0, 5", 0, paid -> Math.max(0, paid - 1));
        assertEquals(java.util.Collections.nCopies(4, ScenarioResult.Verdict.OK), verdicts(), rows.toString()); assertEquals(List.of(), summary.warnings());
    }

    @Test void casesThatMoveNothingAreNotWatchedForAnOrdinaryCleanUp() {
        long start = System.nanoTime(); refunds("5, 0, 0, 0, 0, 0, 0, 0", 0, paid -> paid);
        assertEquals(java.util.Collections.nCopies(8, ScenarioResult.Verdict.OK), verdicts(), rows.toString());
        assertTrue(sent.stream().filter("money"::equals).count() <= 2 * 8 + 10, sent.toString()); assertTrue(System.nanoTime() - start < 6_000_000_000L);
    }

    @Test void theRestOfACaseThatArrivesDuringItsOwnCleanUpIsNoOk() {
        refunds("4, 5", 0, paid -> paid == 5 ? paid - 50 : paid); // 50 more arrive while it runs
        assertEquals(List.of(ScenarioResult.Verdict.OK, ScenarioResult.Verdict.NO_ANSWER), verdicts(), rows.toString()); has(rows.getLast().reasons().toString(), "did not put back");
        int[] none = {0}; refunds("5, 0, 0, 0", 0, paid -> paid > 0 ? paid : ++none[0] == 2 ? 5 : 0); // as much as the refund of the first case, but nobody paid it
        assertTrue(verdicts().contains(ScenarioResult.Verdict.NO_ANSWER), rows.toString());
        refunds("5", 150, paid -> paid); // on its own it is watched to the end
        assertEquals(List.of(ScenarioResult.Verdict.PROVEN), verdicts(), rows.toString()); has(rows.getLast().reasons().toString(), "-55");
    }

    @Test void whatACleanUpAlwaysDoesIsNotBlamedOnTheCase() {
        summary = refunds("5, 6, 7", 0, paid -> 10);
        assertEquals(java.util.Collections.nCopies(3, ScenarioResult.Verdict.OK), verdicts(), rows.toString()); assertEquals(List.of(), summary.warnings());
        summary = refunds("0, 5, 6, 7", 0, paid -> paid == 0 ? 0 : 10); // the first one shows nothing
        assertTrue(verdicts().subList(1, 4).stream().allMatch(ScenarioResult.Verdict.OK::equals), rows.toString());
        summary = refunds("5, 6, 0, 7", 0, paid -> paid - 2);
        assertEquals(java.util.Collections.nCopies(4, ScenarioResult.Verdict.OK), verdicts(), rows.toString());
        // also behind a case that was refused
        money = 100; var runner = runner(); runner.lateMillis = 600;
        instead = (step, values) -> switch (step) { case "pay" -> { int a = Integer.parseInt(values.get("amount")); if (a > 50) yield 403; money -= a; yield 200; } case "cancel" -> { money += 10; yield 200; } default -> null; };
        rows.clear(); runner.run(vary(money("0", Scenario.When.REFUSED), "5, 60, 70"), moneySetup("order"), rows::add, ignored -> { });
        assertTrue(rows.stream().filter(row -> !row.label().contains("5")).allMatch(row -> row.verdict() == ScenarioResult.Verdict.OK), rows.toString());
        var honest = instead; int[] last = {0}; // the same server, but it takes the 60 late although it refused them
        instead = (step, values) -> { if (step.equals("pay")) last[0] = Integer.parseInt(values.get("amount")); if (step.equals("cancel") && last[0] == 60) money -= 60; return honest.apply(step, values); };
        rows.clear(); money = 100; runner.run(vary(money("0", Scenario.When.REFUSED), "5, 60"), moneySetup("order"), rows::add, ignored -> { });
        assertEquals(ScenarioResult.Verdict.NO_ANSWER, rows.stream().filter(row -> row.label().contains("60")).findFirst().orElseThrow().verdict(), rows.toString());
    }

    @Test void aValueThatCannotBeReadAfterTheCleanUpIsSaid() {
        money = 100; var runner = runner(); runner.lateMillis = 600; boolean[] gone = {false};
        instead = (step, values) -> switch (step) { case "pay" -> { if (values.get("amount").equals("1")) money--; yield 200; } case "cancel" -> { gone[0] = values.get("id").equals("3"); yield 200; } case "money" -> gone[0] ? 404 : null; default -> null; };
        made("order", List.of("amount"), Map.of(), new FunctionSteps(List.of(create, pay), List.of(cancel)));
        rows.clear(); summary = runner.run(vary(money("0", Scenario.When.ACCEPTED), "1, 2, 3").withRules(List.of(Scenario.Rule.change("have", "value", Scenario.Compare.AT_LEAST, "-5", Scenario.When.ACCEPTED))), moneySetup("order"), rows::add, ignored -> { });
        has(summary.warnings().toString(), "could not be read after the clean-up");
    }

    @Test void theRequestShownIsTheOneTheVerdictIsAbout() {
        int[] tries = {0}; instead = (step, values) -> step.equals("topup") ? (Integer) (++tries[0] == 3 ? 200 : 403) : null;
        Map<String, ScenarioSetup.Passed> own = new LinkedHashMap<>(); for (String name : List.of("topup", "create", "cancel", "status")) own.put(name, new ScenarioSetup.Passed(name, Map.of()));
        ScenarioSetup setup = ScenarioSetup.empty().withPeople("alice", "bob").withFunctions(own);
        Scenario all = Scenario.create("s", "S").withFunctions(List.of(new Scenario.Fn("topup", List.of(), List.of(), ""), new Scenario.Fn("create", List.of(), List.of("id"), ""), new Scenario.Fn("cancel", List.of("id"), List.of(), ""), new Scenario.Fn("status", List.of("id"), List.of("status"), "")));
        shown(all.withRun(List.of(Scenario.Block.repeat("4", List.of(Scenario.Block.call("topup", Scenario.Who.ME, Map.of()).withAllow("0"))))), setup, "topup", 200);
        instead = (step, values) -> null;
        shown(all.withRun(List.of(Scenario.Block.call("create", Scenario.Who.ME, Map.of()), Scenario.Block.call("cancel", Scenario.Who.OTHER, Map.of("id", "{{create.id}}")), Scenario.Block.call("status", Scenario.Who.ME, Map.of("id", "{{create.id}}")))).withRules(List.of(Scenario.Rule.refused(Scenario.Who.OTHER))), setup, "cancel", 200);
        says.put("cancel", 403); // what this person was allowed before it only prepares
        shown(all.withRun(List.of(Scenario.Block.call("create", Scenario.Who.ME, Map.of()), Scenario.Block.call("cancel", Scenario.Who.ME, Map.of("id", "{{create.id}}")))).withRules(List.of(Scenario.Rule.refused(Scenario.Who.ME))), setup, "cancel", 403);
        says.clear(); says.put("status", 403);
        shown(all.withRun(List.of(Scenario.Block.call("create", Scenario.Who.ME, Map.of()), Scenario.Block.call("cancel", Scenario.Who.OTHER, Map.of("id", "{{create.id}}")).withAllow("0"), Scenario.Block.call("status", Scenario.Who.OTHER, Map.of("id", "{{create.id}}")).withAllow("0"))), setup, "cancel", 200);
        says.put("approve", 403); made("order", List.of("amount"), Map.of(), create, approve, pay);
        shown(REFUSES, setup("order"), "approve", 403);
    }
    private void shown(Scenario scenario, ScenarioSetup setup, String step, int status) {
        rows.clear(); runner().run(scenario, setup, rows::add, ignored -> { }); ScenarioResult row = rows.getFirst(); var focus = row.sent().get(row.focus());
        has(focus.step(), step); assertEquals(status, focus.status(), row.toString());
    }

    @Test void aCleanUpThatSentNothingYetIsOfferedOnce() {
        made("undoAll", List.of("id"), Map.of(), new FunctionSteps(List.of(Step.wait("2"), Step.call("cancel", "c", Map.of("id", "{{id}}"))), List.of(Step.call("topup", "n", Map.of()))));
        ProjectFunction order = made("order", List.of(), Map.of(), new FunctionSteps(List.of(create), List.of(Step.call("undoAll", "u", Map.of("id", "{{order.id}}")))));
        Thread me = Thread.currentThread(); before = () -> { if (sent.isEmpty()) Thread.ofVirtual().start(() -> { try { Thread.sleep(300); } catch (InterruptedException never) { } me.interrupt(); }); };
        var tried = runner().tryFunction(order, Map.of(), "alice"); assertTrue(Thread.interrupted()); before = () -> { };
        assertEquals(List.of("u (id = 1)"), left(tried.cleanUp()));
        runner().cleanUp(tried.cleanUp().getFirst()); assertEquals(List.of("create", "cancel 1", "topup"), sent);
    }

    @Test void aCleanUpInALoopThatSentNothingYetIsOfferedOnce() {
        made("undoAll", List.of("id"), Map.of(), new FunctionSteps(List.of(Step.wait("2"), Step.call("cancel", "c", Map.of("id", "{{id}}"))), List.of(Step.call("topup", "n", Map.of()))));
        ProjectFunction order = made("order", List.of(), Map.of(), new FunctionSteps(List.of(create), List.of(Step.each("1, 2", "one", 5, List.of(Step.call("undoAll", "u", Map.of("id", "{{one}}")), Step.call("job", "j", Map.of()))))));
        Thread me = Thread.currentThread(); before = () -> { if (sent.isEmpty()) Thread.ofVirtual().start(() -> { try { Thread.sleep(300); } catch (InterruptedException never) { } me.interrupt(); }); };
        var tried = runner().tryFunction(order, Map.of(), "alice"); assertTrue(Thread.interrupted()); before = () -> { };
        assertEquals(1, tried.cleanUp().stream().flatMap(each -> each.parts().stream()).count(), left(tried.cleanUp()).toString());
        runner().cleanUp(tried.cleanUp().getFirst()); assertEquals(List.of("create", "cancel 1", "topup", "job", "cancel 2", "topup", "job"), sent);
    }

    @Test void aNumberOfThousandsOfDigitsIsLookedAtAtOnce() {
        Scenario huge = REFUSES.withRun(List.of(Scenario.Block.repeat("9".repeat(1_000_000), REFUSES.run())));
        assertFalse(org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(3), () -> planner().estimate(huge, setup("order"))).problems().isEmpty());
    }

    @Test void aParameterBehindAnExistsIsNotUsed() {
        has(planner().made().problems(made("order", List.of("amount"), Map.of(), create, Step.call("topup", "t", Map.of()).onlyIf(when("{{order.id}}", StepConditionOperator.EXISTS, "{{amount}}"), false, false))).toString(), "No step uses {{amount}}");
    }

    @Test void anUnclearAnswerBeforeARefusalMayBeTheReasonToo() {
        says.put("approve", 500);
        made("order", List.of("amount"), Map.of(), create, approve.as("admin").goOn(true), pay);
        var row = run(REFUSES, setup("order"));
        assertEquals(ScenarioResult.Verdict.CHECK, row.verdict(), row.toString()); has(row.reasons().toString(), "answered 500, so that may be the only reason");
    }

    @Test void stopInTheCleanUpOfAFunctionInsideKeepsThatOfTheOneAround() {
        made("inner", List.of(), Map.of("id", "{{order.id}}"), new FunctionSteps(List.of(create), List.of(Step.call("balance", "b", Map.of()), Step.call("list", "l", Map.of()))));
        ProjectFunction outer = made("outer", List.of(), Map.of(), new FunctionSteps(List.of(Step.call("inner", "r", Map.of()), Step.call("topup", "t", Map.of())), List.of(Step.call("cancel", "undo", Map.of("id", "{{r.id}}")))));
        before = () -> { if (sent.size() == 1) Thread.currentThread().interrupt(); };
        var tried = runner().tryFunction(outer, Map.of(), "alice"); assertTrue(Thread.interrupted());
        assertEquals("Stopped", tried.problem()); assertEquals(List.of("create", "balance"), sent); assertEquals(List.of("l", "undo (id = 1)"), left(tried.cleanUp()));
    }

    @Test void theLimitInAFunctionInsideKeepsWhatItHadGiven() {
        made("inner", List.of(), Map.of("id", "{{order.id}}"), create, Step.call("topup", "a", Map.of()), Step.call("topup", "b", Map.of()));
        made("outer", List.of("amount"), Map.of(), new FunctionSteps(List.of(Step.call("inner", "r", Map.of()).onlyIf(when("{{amount}}", StepConditionOperator.EXISTS, ""), false, false)), List.of(Step.call("cancel", "undo", Map.of("id", "{{r.id}}")))));
        rows.clear(); summary = runner().run(REFUSES, setup("outer").withLimits(3, 0), rows::add, ignored -> { });
        assertEquals(List.of("create", "topup", "cancel 1"), sent); assertEquals(List.of(), summary.cleanUp());
        // and what was proved before it
        made("inner", List.of("amount"), Map.of(), Step.call("topup", "a", Map.of()).decides(true).onlyIf(when("{{amount}}", StepConditionOperator.EXISTS, ""), false, false), Step.call("job", "j", Map.of()), Step.call("job", "k", Map.of()));
        made("outer", List.of("amount"), Map.of(), Step.call("inner", "r", Map.of("amount", "{{amount}}")));
        rows.clear(); runner().run(REFUSES.withRules(List.of()).withRun(List.of(REFUSES.run().getFirst().withAllow("0"))), setup("outer").withLimits(2, 0), rows::add, ignored -> { });
        assertEquals(ScenarioResult.Verdict.PROVEN, rows.getLast().verdict(), rows.toString());
    }

    @Test void whatWasMadeInsideAnotherThingIsCleanedUpBeforeIt() {
        List<String> gone = new ArrayList<>(); instead = (step, values) -> { if (step.equals("cancel")) gone.add(values.get("id")); return null; };
        flow("child", Map.of("id", "id"), "kid"); int[] kids = {0}; var usual = instead; instead = (step, values) -> { if (!step.equals("child")) return usual.apply(step, values); values.put("kid", "k" + ++kids[0]); return 200; };
        Step drop = Step.call("cancel", "drop", Map.of("id", "{{c.kid}}")), child = Step.each("7, 8", "y", 5, List.of(Step.call("child", "c", Map.of("id", "{{order.id}}"))));
        for (boolean kidsFirst : new boolean[] {true, false}) {
            attempt(made("tree", List.of(), Map.of(), new FunctionSteps(List.of(Step.each("1, 2", "x", 5, List.of(create, child))), kidsFirst ? List.of(drop, cancel) : List.of(cancel, drop))), Map.of());
            assertEquals(kidsFirst ? List.of("k4", "k3", "2", "k2", "k1", "1") : List.of("2", "k4", "k3", "1", "k2", "k1"), gone); gone.clear(); kids[0] = 0; orders.clear();
        }
    }

    @Test void aCleanUpThatWasRefusedWhileStopCameIsNotDone() {
        says.put("cancel", 403); before = () -> { if (sent.size() == 1) Thread.currentThread().interrupt(); };
        var tried = runner().tryFunction(made("order", List.of(), Map.of(), new FunctionSteps(List.of(create), List.of(cancel))), Map.of(), "alice"); assertTrue(Thread.interrupted());
        has(tried.notes().toString(), "Clean-up of order did not work"); assertEquals(List.of("undo (id = 1)"), left(tried.cleanUp()));
    }

    @Test void cleanUpCutShortInsideAFunctionGoesOnWhereItWas() {
        made("undoAll", List.of("id"), Map.of(), Step.call("topup", "t", Map.of()), Step.call("cancel", "c", Map.of("id", "{{id}}")), Step.call("balance", "b", Map.of()));
        ProjectFunction order = made("order", List.of(), Map.of(), new FunctionSteps(List.of(create), List.of(Step.call("undoAll", "u", Map.of("id", "{{order.id}}")), Step.call("job", "j", Map.of()))));
        before = () -> { if (sent.size() == 2) Thread.currentThread().interrupt(); };
        var tried = runner().tryFunction(order, Map.of(), "alice"); assertTrue(Thread.interrupted()); before = () -> { };
        assertEquals(List.of("create", "topup", "cancel 1"), sent); assertEquals(List.of("b", "j"), left(tried.cleanUp()));
        tried.cleanUp().forEach(each -> assertEquals("", runner().cleanUp(each).problem())); assertEquals(List.of("balance", "job"), sent.subList(3, sent.size()));
    }

    @Test void openInManualTestingHoldsWhatTheCaseSentAndNothingElse() {
        List<FunctionSteps> all = List.of(
                new FunctionSteps(List.of(create, Step.each("1, 2, 3", "one", 2, List.of(Step.call("status", "st", Map.of("id", "{{one}}"))))), List.of(cancel, Step.call("balance", "b", Map.of()))), // ends after its loop
                new FunctionSteps(List.of(Step.repeat(when("{{order.id}}", IS, "x"), 3, "", List.of(create))), List.of(cancel, Step.call("balance", "b", Map.of()))), // nobody knows the id
                new FunctionSteps(List.of(create, pay.with(Map.of("id", "{{order.id}}", "amount", "5"))), List.of(cancel)), // refused, as the case wants it: a second function follows
                new FunctionSteps(List.of(create, Step.call("ready", "r", Map.of("id", "{{order.id}}")), Step.call("topup", "t", Map.of())), List.of(Step.call("balance", "b", Map.of()))));
        made("ready", List.of("id"), Map.of(), approve.with(Map.of("id", "{{id}}")).goOn(true)); made("second", List.of(), Map.of(), create, Step.call("topup", "t", Map.of()));
        Scenario two = REFUSES.withFunctions(List.of(REFUSES.functions().getFirst(), new Scenario.Fn("two", List.of(), List.of(), ""))).withRun(List.of(REFUSES.run().getFirst(), Scenario.Block.call("two", Scenario.Who.ME, Map.of())));
        ScenarioSetup setup = setup("order").withFunctions(Map.of("pay", new ScenarioSetup.Passed("order", Map.of()), "two", new ScenarioSetup.Passed("second", Map.of())));
        for (FunctionSteps steps : all) {
            if (steps.run().getFirst().kind() == FunctionSteps.Kind.REPEAT) says.put("create", 201); else says.clear();
            made("order", List.of("amount"), Map.of("sum", "{{amount}}"), steps); sent.clear(); rows.clear(); runner().run(two, setup, rows::add, ignored -> { });
            assertEquals(sent.stream().map(each -> each.split("[ /]")[0]).toList(), names(two, setup, rows.getLast()), rows.getLast().path().toString());
        }
    }

    // --- stored -------------------------------------------------------------------------------------------------------

    private static Persistence persistence(Map<String, String> data) {
        PersistedObject stored = (PersistedObject) Proxy.newProxyInstance(StepFunctionTest.class.getClassLoader(), new Class<?>[]{PersistedObject.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getString" -> data.get((String) args[0]); case "setString" -> { data.put((String) args[0], (String) args[1]); yield null; } case "deleteString" -> { data.remove((String) args[0]); yield null; } default -> null; });
        return (Persistence) Proxy.newProxyInstance(StepFunctionTest.class.getClassLoader(), new Class<?>[]{Persistence.class}, (proxy, method, args) -> method.getName().equals("extensionData") ? stored : null);
    }

    @Test void theyAreStoredOnTheirOwnAndComeBackAsTheyWere() {
        ProjectFunction full = new ProjectFunction("f", "full", List.of("amount"), Map.of("id", "{{order.id}}"), new FunctionSteps(List.of(create, approve.as("admin").onlyIf(when("{{order.id}}", StepConditionOperator.EXISTS, ""), true, true),
                Step.each("1, 2", "one", 9, List.of(pay.goOn(true).decides(true))).until(when("{{paid.answer}}", IS, "accepted"), true), Step.repeat(when("{{paid.answer}}", IS, "accepted"), 3, "1", List.of(Step.call("job", "j", Map.of()))), Step.wait("2")), List.of(Step.call("cancel", "undo", Map.of("id", "{{order.id}}"))), 70, 200));
        Map<String, String> data = new HashMap<>(); var project = new StoredScenarioProject(persistence(data));
        project.saveFunction(functions.get("create")); String flowsOnly = data.get(StoredScenarioProject.STORAGE_KEY);
        project.saveFunction(full);
        assertEquals(flowsOnly, data.get(StoredScenarioProject.STORAGE_KEY));
        assertEquals(Optional.of(full), new StoredScenarioProject(persistence(data)).function("f")); assertEquals(Optional.of(full), project.function("f"));
        project.deleteFunction("f");
        assertFalse(data.containsKey(StoredScenarioProject.STEPS_KEY)); assertEquals(1, new StoredScenarioProject(persistence(data)).functions().size());
    }

    @Test void theSettingsOfARunKnowWhatIsInside() {
        made("order", List.of("amount"), Map.of(), create, pay);
        java.util.function.Supplier<String> used = () -> ScenarioRun.settings(REFUSES, setup("order"), id -> Optional.ofNullable(functions.get(id)));
        String before = used.get(); assertEquals(before, used.get());
        functions.computeIfPresent("create", (id, made) -> made.withSteps("create", "create"));
        assertFalse(before.equals(used.get()));
    }
}
