package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.*;
import dev.nquangit.corestra.flow.execution.ExecutionFailureType;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.answer.Answer;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.function.Function;

import static dev.nquangit.corestra.scenario.ScenarioResult.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

/** What a case may be called, on small servers that behave well or badly in one known way. */
class ScenarioVerdictTest {
    /** Status of one request (0 = no answer); may change the money and give values. */
    private interface Server { int answer(String step, String who, Map<String, String> values); }

    private final int[] money = {100};
    private final Map<String, FlowDefinition> flows = new HashMap<>();
    private final Map<String, ProjectFunction> functions = new HashMap<>();
    /** Calls at once come from several threads. */
    private final List<String> sent = java.util.Collections.synchronizedList(new ArrayList<>()), renewed = new ArrayList<>();
    private final List<ScenarioResult> rows = new ArrayList<>();
    private Function<String, String> renew = who -> "no login";
    private ScenarioRunner.Answers answers = (who, record) -> Answer.byStatus(record.responseStatusCode());
    private String location = "";
    private long late;

    private void flow(String name, FlowStep... steps) {
        flows.put(name, new FlowDefinition(name, name, "", true, List.of(steps), null, null, null));
        functions.put(name, new ProjectFunction(name, name, name, Map.of(), name.equals("balance") ? Map.of("money", ProjectFunction.Slot.variable("money")) : Map.of("id", ProjectFunction.Slot.variable("id"))));
    }
    private static FlowStep step(String name, String method) {
        return new FlowStep(name, name, true, "", new StoredRequestTemplate(method, "https", "bank.test", 443, "/" + name, List.of(), ""), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
    }
    private static FlowStep gives(FlowStep step, String variable) {
        return step.withExtractRules(List.of(new ExtractRule(variable, variable, true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.JSON_PATH, variable, variable, List.of())));
    }
    private static FlowStep needs(FlowStep step, String variable) {
        return step.withInjectRules(List.of(new InjectRule(variable, variable, true, InjectRule.Target.REQUEST_HEADER, "X-" + variable, InjectRule.ValueSourceType.VARIABLE, variable, "", InjectRule.WriteStrategy.OVERWRITE, List.of())));
    }

    private ScenarioRunner.Summary run(Scenario scenario, ScenarioSetup setup, Server server) {
        if (!flows.containsKey("balance")) flow("balance", step("Balance", "GET"));
        if (!flows.containsKey("approve")) flow("approve", step("Approve", "POST"));
        FlowCaller caller = new FlowCaller() {
            @Override public Called call(FlowDefinition flow, String who, Map<String, String> variables) {
                Map<String, String> values = new HashMap<>(variables); List<StepExecutionRecord> records = new ArrayList<>();
                for (FlowStep step : flow.steps()) if (step.enabled()) {
                    for (InjectRule rule : step.injectRules()) for (String key : rule.referencedVariableKeys())
                        if (!values.containsKey(key)) return new Called(records, values, step.name() + " needs " + key);
                    int status = 200; Map<String, String> old = Map.copyOf(values);
                    if (step.name().equals("Balance")) { status = server.answer("Balance", who, values); if (status == 200) values.putIfAbsent("money", "" + money[0]); }
                    else { sent.add(step.name() + "/" + who); synchronized (sent) { status = server.answer(step.name(), who, values); } }
                    records.add(new StepExecutionRecord(step.id(), "request", "HTTP/1.1 " + status + " X\r\nLocation: " + location + "\r\n\r\n", status, status > 0, "", 1, 1, status == 200 ? found(old, values) : Map.of(), status > 0 ? ExecutionFailureType.NONE : ExecutionFailureType.NO_RESPONSE));
                    if (status == 0) return new Called(records, values, "no answer");
                }
                return new Called(records, values, "");
            }
            @Override public String renew(String who) { renewed.add(who); return renew.apply(who); }
        };
        var runner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), caller, answers);
        runner.settleMillis = 0; runner.lateMillis = late;
        return runner.run(scenario, setup, rows::add, ignored -> { });
    }
    private static Map<String, String> found(Map<String, String> old, Map<String, String> now) {
        Map<String, String> found = new HashMap<>(now); found.entrySet().removeAll(old.entrySet()); return found;
    }
    private ScenarioSetup setup(Scenario scenario) {
        Map<String, ScenarioSetup.Passed> passed = new HashMap<>();
        scenario.functions().forEach(fn -> passed.put(fn.name(), new ScenarioSetup.Passed(fn.name(), Map.of())));
        return ScenarioSetup.empty().withFunctions(passed).withPeople("alice", "bob");
    }
    private static Scenario scenario(List<Scenario.Block> run, Scenario.Rule... rules) {
        return new Scenario("scenario", 1, "s", "S", "", List.of(new Scenario.Fn("pay", List.of(), List.of("id"), ""), new Scenario.Fn("approve", List.of(), List.of(), ""), new Scenario.Fn("balance", List.of(), List.of("money"), "")), List.of(), run, List.of(rules));
    }
    private static Scenario.Rule money(Scenario.Compare must, String than) { return Scenario.Rule.change("balance", "money", must, than, Scenario.When.ALWAYS); }
    private static List<Scenario.Block> change(Scenario.Change... changes) { return List.of(Scenario.Block.mutate("pay", List.of(changes))); }
    private static List<Scenario.Block> call(String... names) { return Arrays.stream(names).map(name -> Scenario.Block.call(name, null, Map.of())).toList(); }

    /** Order (gives id) → Approve → Submit (needs id, takes 10). */
    private void bank() {
        flow("pay", gives(step("Order", "POST"), "id"), needs(step("Approve", "POST"), "id"), needs(step("Submit", "POST"), "id"));
        flow("approve", step("Approve", "POST"));
    }
    private int take(String step, Map<String, String> values) {
        if (step.equals("Order")) values.put("id", "7");
        if (step.equals("Submit")) money[0] -= 10;
        return 200;
    }
    private ScenarioResult row(String label) { return rows.stream().filter(row -> row.label().equals(label)).findFirst().orElseThrow(() -> new AssertionError(label + " in " + rows)); }
    private void is(ScenarioResult.Verdict verdict, String label, String reason) {
        ScenarioResult row = row(label);
        assertEquals(verdict, row.verdict(), row.toString());
        assertTrue(String.join(" | ", row.reasons()).contains(reason), row.reasons().toString());
    }

    // --- changed flows

    @Test void aRefusedChangeIsOkAndNamesTheStep() {
        bank(); Set<String> approved = new HashSet<>();
        Scenario scenario = scenario(change(Scenario.Change.SKIP), money(Scenario.Compare.AT_MOST, "normal"));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Order")) approved.clear();
            if (step.equals("Approve")) approved.add("7");
            return step.equals("Submit") && approved.isEmpty() ? 403 : take(step, values);
        });
        is(OK, "Skip 2 Approve", "It was refused with 403 on 3 Submit"); // not losing the money is no gain when nothing was bought
        is(NO_ANSWER, "Skip 1 Order", "needs id");
        is(OK, "Skip 3 Submit", "The step that decides was left out");
    }

    @Test void aSkippedStepThatChangesSomethingIsForAPersonToJudgeUntilTheySay() {
        bank();
        Scenario scenario = scenario(change(Scenario.Change.SKIP), money(Scenario.Compare.AT_MOST, "normal"));
        run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        is(CHECK, "Skip 2 Approve", "although Approve was left out");
        String cell = row("Skip 2 Approve").cell(); rows.clear();
        run(scenario, setup(scenario).withMustRefuse(List.of(ScenarioSetup.refusalKey(cell, "Skip 2 Approve"))), (step, who, values) -> take(step, values));
        is(PROVEN, "Skip 2 Approve", "You said this must be refused");
    }

    @Test void aSkippedReadIsHarmless() {
        flow("pay", step("View", "GET"), step("Submit", "POST"));
        Scenario scenario = scenario(change(Scenario.Change.SKIP), money(Scenario.Compare.AT_MOST, "normal"));
        run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        is(OK, "Skip 1 View", "that step only reads");
    }

    @Test void moneyThatIsNotTakenAlthoughTheFlowWentThroughBreaksTheRule() {
        bank(); Set<String> approved = new HashSet<>();
        Scenario scenario = scenario(change(Scenario.Change.SKIP), money(Scenario.Compare.AT_MOST, "normal"));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Order")) approved.clear();
            if (step.equals("Approve")) approved.add("7");
            return step.equals("Submit") && approved.isEmpty() ? 200 : take(step, values);
        });
        is(PROVEN, "Skip 2 Approve", "balance.money of me did not change (normal run: -10)");
    }

    @Test void aSecondSubmitThatCountsIsShown() {
        bank();
        Scenario most = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_MOST, "normal")), least = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_LEAST, "normal"));
        run(most, setup(most), (step, who, values) -> take(step, values));
        is(CHECK, "Repeat 3 Submit", "counted more than once: balance.money of me changed by -20 (normal run: -10), with the same id");
        rows.clear();
        run(least, setup(least), (step, who, values) -> take(step, values));
        is(PROVEN, "Repeat 3 Submit", "with the same id");
        rows.clear(); Set<Integer> once = new HashSet<>();
        run(least, setup(least), (step, who, values) -> { if (step.equals("Order")) once.clear(); return !step.equals("Submit") || once.add(1) ? take(step, values) : 409; });
        is(OK, "Repeat 3 Submit", "was refused with 409");
    }

    @Test void aStepRefusedBeforeTheChangeIsNoTest() {
        bank(); int[] orders = {0};
        Scenario scenario = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_MOST, "normal"));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Order") && ++orders[0] > 1 ? 409 : take(step, values));
        is(NO_ANSWER, "Repeat 3 Submit", "Not tested: 1 Order was refused with 409 before the change");
    }

    @Test void borrowedValuesAreCheckedByAPerson() {
        bank();
        Scenario scenario = scenario(change(Scenario.Change.BORROW), money(Scenario.Compare.AT_MOST, "normal"));
        run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        is(CHECK, "Skip 1 Order, borrow id", "with a value from an earlier run in place of Order");
    }

    @Test void redirectsLikeTheNormalOnesCountAsAccepted() {
        bank(); int[] order = {10};
        Scenario scenario = scenario(change(Scenario.Change.SKIP), money(Scenario.Compare.AT_MOST, "normal"));
        boolean[] approved = {false};
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Order")) { approved[0] = false; order[0]++; }
            if (step.equals("Approve")) approved[0] = true;
            if (!step.equals("Submit")) { location = ""; return take(step, values); }
            location = approved[0] ? "/orders/" + order[0] + "/done?x=" + order[0] : "/orders/" + order[0] + "/error";
            if (approved[0]) take(step, values);
            return 302;
        });
        is(OK, "Normal run", "taken as accepted, because the normal run got it");
        is(NO_ANSWER, "Skip 2 Approve", "neither accepted nor refused");
    }

    @Test void everyTriedValueHasItsOwnNormalRun() {
        flow("pay", step("Submit", "POST")); int[] calls = {0};
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2", change(Scenario.Change.REPEAT))), money(Scenario.Compare.AT_LEAST, "normal"));
        var planner = new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id)));
        ScenarioRunner.Summary summary = run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Submit")) { calls[0]++; money[0] -= calls[0] > 3 ? 20 : 10; } return 200; });
        assertEquals(List.of("n = 1, Normal run", "n = 1, Repeat 1 Submit", "n = 2, Normal run", "n = 2, Repeat 1 Submit"), rows.stream().map(ScenarioResult::label).toList());
        assertEquals(4, summary.cases()); assertEquals(4, planner.estimate(scenario, setup(scenario)).cases());
        assertEquals(rows.stream().map(ScenarioResult::label).toList(), new ScenarioRunner(planner, null).cases(scenario, setup(scenario), 10));
    }

    @Test void aNormalRunThatMovesNothingIsNotComparedWith() {
        bank();
        Scenario scenario = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_MOST, "normal"));
        var summary = run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Order")) values.put("id", "7"); return 200; });
        assertEquals(ScenarioRunner.End.FAILED, summary.end());
        assertTrue(summary.note().contains("changed none of the values"), summary.note());
    }

    // --- people

    @Test void theOtherPersonIsJudgedByWhatTheServerSaid() {
        bank();
        Scenario scenario = scenario(change(Scenario.Change.OTHER_PERSON), Scenario.Rule.refused(Scenario.Who.OTHER));
        Map<Integer, ScenarioResult.Verdict> expected = Map.of(200, CHECK, 403, OK, 404, OK, 429, NO_ANSWER, 500, NO_ANSWER, 401, NO_ANSWER);
        expected.forEach((status, verdict) -> {
            rows.clear();
            run(scenario, setup(scenario), (step, who, values) -> who.equals("bob") ? status : take(step, values));
            assertEquals(verdict, row("3 Submit as other person").verdict(), status + ": " + row("3 Submit as other person"));
        });
    }

    @Test void nobodyWasEverAcceptedAsTheOtherPersonIsSaid() {
        bank();
        Scenario scenario = scenario(change(Scenario.Change.OTHER_PERSON), Scenario.Rule.refused(Scenario.Who.OTHER));
        var summary = run(scenario, setup(scenario), (step, who, values) -> who.equals("bob") ? 403 : take(step, values));
        assertTrue(summary.warnings().stream().anyMatch(line -> line.startsWith("Nothing was ever accepted from the other person")), summary.toString());
    }

    @Test void approvingMyOwnRequestBreaksTheRule() {
        bank();
        Scenario scenario = scenario(call("pay", "approve"), Scenario.Rule.refused(Scenario.Who.ME));
        run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        is(PROVEN, "Whole scenario", "I was not refused: 1 Approve answered 200");
        rows.clear(); int[] approvals = {0};
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Approve") && ++approvals[0] == 2 ? 403 : take(step, values));
        is(OK, "Whole scenario", "It was refused with 403 on 1 Approve");
    }

    // --- sessions

    @Test void anExpiredSessionIsRenewedOnceAndTheFlowGoesOn() {
        bank(); boolean[] expired = {false}; int[] submits = {0};
        renew = who -> { expired[0] = false; return ""; };
        Scenario scenario = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_LEAST, "normal"));
        var summary = run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Submit") && ++submits[0] == 1) expired[0] = true;
            return expired[0] ? 401 : take(step, values);
        });
        assertEquals(ScenarioRunner.End.DONE, summary.end(), summary.toString());
        is(OK, "Normal run", "Signed in again as me before 3 Submit (it answered 401); that request was sent once more");
        assertEquals(List.of("alice"), renewed);
        assertEquals(List.of("Order/alice", "Approve/alice", "Submit/alice", "Submit/alice"), sent.subList(0, 4), "nothing before it is sent again");
    }

    @Test void aSessionThatCannotBeRenewedGivesNoVerdictAndNoLoginStorm() {
        bank(); boolean[] dead = {false};
        Scenario scenario = scenario(change(Scenario.Change.OTHER_PERSON), Scenario.Rule.refused(Scenario.Who.OTHER));
        run(scenario, setup(scenario), (step, who, values) -> who.equals("bob") ? 401 : take(step, values));
        is(NO_ANSWER, "3 Submit as other person", "The session of the other person looks lost: no login");
        assertEquals(List.of("bob"), renewed, "one try per person and run");
    }

    @Test void aRefusedReadIsNotAValue() {
        bank();
        flows.clear(); bank();
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_MOST, "0"));
        var summary = run(scenario, setup(scenario), (step, who, values) -> { values.put("money", "0"); return step.equals("Balance") ? 403 : take(step, values); });
        assertEquals(ScenarioRunner.End.FAILED, summary.end());
        assertTrue(summary.note().contains("could not be read: the server answered 403"), summary.note());
    }

    // --- at once, late, created objects

    @Test void manyAcceptedAtOnceIsNeverJustOk() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(List.of(Scenario.Block.repeat("10", call("pay")).withTogether(true)), money(Scenario.Compare.AT_LEAST, "-10"));
        Set<Integer> once = Collections.synchronizedSet(new HashSet<>());
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Submit") && once.add(1)) money[0] -= 10; return 200; });
        is(CHECK, "Whole scenario", "10 of 10 calls at once were accepted; in total, balance.money of me changed by -10");
        rows.clear();
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Submit")) synchronized (money) { money[0] -= 10; } return 200; });
        is(PROVEN, "Whole scenario", "balance.money of me changed by -100 (limit: at least -10, 10 × the limit)");
        rows.clear(); once.clear();
        run(scenario, setup(scenario), (step, who, values) -> { if (!step.equals("Submit")) return 200; if (!once.add(1)) return 409; money[0] -= 10; return 200; });
        is(OK, "Whole scenario", "1 of 10 calls at once were accepted, 9 were refused");
        rows.clear(); once.clear();
        run(scenario, setup(scenario), (step, who, values) -> { if (!step.equals("Submit")) return 200; if (!once.add(1)) return 429; money[0] -= 10; return 200; });
        is(NO_ANSWER, "Whole scenario", "9 of 10 calls at once answered 429");
    }

    @Test void valuesThatMoveLateAreWaitedFor() {
        flow("pay", step("Submit", "POST")); late = 4_000; long[] due = {Long.MAX_VALUE};
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2", call("pay"))), money(Scenario.Compare.AT_LEAST, "0"));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (System.nanoTime() >= due[0]) { money[0] -= 10; due[0] = Long.MAX_VALUE; }
            if (step.equals("Submit")) due[0] = System.nanoTime() + 600_000_000L;
            return 200;
        });
        is(PROVEN, "n = 1", "The values moved only 0.8 s after the answer");
        is(PROVEN, "n = 2", "changed by -10");
    }

    @Test void acceptedWithoutAnyValueEverMovingIsNoOk() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_MOST, "0"));
        run(scenario, setup(scenario), (step, who, values) -> 200);
        is(NO_ANSWER, "Whole scenario", "may be the wrong value, or the server needs more time");
    }

    @Test void aValueOfTheCreatedObjectIsReadAfterTheCase() {
        bank();
        functions.put("status", new ProjectFunction("status", "status", "status", Map.of("order", ProjectFunction.Slot.variable("order")), Map.of("paid", ProjectFunction.Slot.variable("paid"))));
        flows.put("status", new FlowDefinition("status", "status", "", true, List.of(step("Status", "GET")), null, null, null));
        List<Scenario.Fn> fns = new ArrayList<>(scenario(List.of()).functions()); fns.add(new Scenario.Fn("status", List.of("order"), List.of("paid"), ""));
        var end = new Scenario.Rule(List.of(new Scenario.Term("status", "paid", "")), null, Map.of("order", "{{pay.id}}"), Scenario.Measure.END, Scenario.Compare.EXACTLY, "1", null, null);
        Scenario scenario = scenario(call("pay"), end).withFunctions(fns);
        assertEquals(List.of(), ScenarioPlanner.problems(scenario));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Status")) values.put("paid", values.get("order").equals("7") ? "3" : "?"); return take(step, values); });
        is(PROVEN, "Whole scenario", "status.paid of me ended at 3 (limit: exactly 1)");
        var change = new Scenario.Rule(end.value(), null, end.with(), Scenario.Measure.CHANGE, Scenario.Compare.EXACTLY, "1", null, null);
        assertTrue(ScenarioPlanner.problems(scenario.withRules(List.of(change))).getFirst().contains("use “ends at”"));
    }

    @Test void aFlowEditedDuringARunStaysAsItWasAtTheStart() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2", call("pay"))), money(Scenario.Compare.AT_MOST, "0"));
        run(scenario, setup(scenario), (step, who, values) -> { flow("pay", step("Edited", "POST")); return take(step, values); });
        assertEquals(List.of("Submit/alice", "Submit/alice"), sent);
    }

    @Test void whatMustBeRefusedIsKeptInTheProject() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        ScenarioSetup setup = ScenarioSetup.empty().withPeople("alice", "bob").withMustRefuse(List.of("BORROW:authorize"));
        assertEquals(setup, json.readValue(json.writeValueAsString(setup), ScenarioSetup.class));
        assertEquals(List.of(), json.readValue("{\"me\":\"alice\"}", ScenarioSetup.class).mustRefuse(), "a project saved before");
    }

    @Test void anAnswerRuleDecidesWhatA200Means() {
        flow("pay", step("Submit", "POST"));
        answers = (who, record) -> record.stepId().equals("Submit") ? new Answer(Answer.Meaning.REFUSED, "200, E409 Duplicate request", "answer rule for bank.test", false) : Answer.byStatus(200);
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_MOST, "0"));
        run(scenario, setup(scenario), (step, who, values) -> 200);
        is(OK, "Whole scenario", "It was refused with 200, E409 Duplicate request on 1 Submit");
        assertTrue(row("Whole scenario").sent().stream().anyMatch(each -> each.answer().equals("refused: E409 Duplicate request")));
    }

    // --- found by the review of 26 Dec 2026

    @Test void anEarlierAcceptedCallIsNotHiddenByALaterRefusal() {
        bank(); int[] approvals = {0};
        Scenario scenario = scenario(call("approve", "approve", "approve"), Scenario.Rule.refused(Scenario.Who.ME));
        run(scenario, setup(scenario), (step, who, values) -> ++approvals[0] == 1 ? 200 : 409);
        is(CHECK, "Whole scenario", "The last call was refused, but the same call was accepted before: 1 Approve answered 200");
        rows.clear(); Set<Integer> once = Collections.synchronizedSet(new HashSet<>());
        Scenario burst = scenario(List.of(Scenario.Block.repeat("5", call("approve")).withTogether(true)), Scenario.Rule.refused(Scenario.Who.ME));
        run(burst, setup(burst), (step, who, values) -> once.add(1) ? 200 : 409);
        is(PROVEN, "Whole scenario", "I was not refused");
    }

    @Test void aRepeatOfARequestThatDidNotWorkShowsNothing() {
        for (int first : new int[]{503, 429, 409}) {
            flows.clear(); rows.clear(); money[0] = 100; flow("pay", step("Submit", "POST")); int[] submits = {0};
            Scenario scenario = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_MOST, "normal"));
            Server server = (step, who, values) -> step.equals("Submit") && ++submits[0] == 2 ? first : take(step, values);
            run(scenario, setup(scenario).withMustRefuse(List.of(ScenarioSetup.refusalKey("REPEAT:Submit", "Repeat 1 Submit"))), server);
            is(NO_ANSWER, "Repeat 1 Submit", "Not tested: 1 Submit");
            assertFalse(row("Repeat 1 Submit").reasons().toString().contains("twice"), row("Repeat 1 Submit").toString());
        }
    }

    @Test void aRuleThatWasNotAppliedDoesNotExcuseASecondPayment() {
        flow("pay", step("Submit", "POST"));
        for (Scenario.Rule rule : List.of(Scenario.Rule.change("balance", "money", Scenario.Compare.EXACTLY, "0", Scenario.When.REFUSED), money(Scenario.Compare.AT_MOST, "0"))) {
            rows.clear();
            Scenario scenario = scenario(change(Scenario.Change.REPEAT), rule);
            run(scenario, setup(scenario), (step, who, values) -> take(step, values));
            is(CHECK, "Repeat 1 Submit", "Submit was accepted twice");
        }
        rows.clear(); boolean[] paid = {false};
        Scenario scenario = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_MOST, "0"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) { paid[0] = false; return 200; } if (paid[0]) return 200; paid[0] = true; return take(step, values); });
        is(OK, "Repeat 1 Submit", "Submit was accepted twice"); // the value moved once: the second one did not count
    }

    @Test void aRedirectSaysMoreThanItsPath() {
        String[][] pairs = {{"/account?ok=1", "/account?error=duplicate"}, {"/account?ok=1", "/account?ok=0"}, {"/checkout/step/3", "/checkout/step/1"}};
        for (String[] pair : pairs) {
            rows.clear(); flows.clear(); flow("pay", step("Submit", "POST")); int[] submits = {0};
            Scenario scenario = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_MOST, "normal"));
            run(scenario, setup(scenario), (step, who, values) -> {
                if (step.equals("Balance")) return 200;
                boolean again = ++submits[0] == 3; location = pair[again ? 1 : 0];
                if (!again) take(step, values);
                return 302;
            });
            is(NO_ANSWER, "Repeat 1 Submit", "302");
        }
    }

    @Test void onlyIdsMayDifferBetweenTwoRedirects() {
        String[][] same = {{"https://h/orders/7/done?id=7", "https://h/orders/12/done?id=12"}, {"/cb?code=9f86d081884c7d65", "/cb?code=2c26b46b68ffc68f"}, {"/orders/ORD-1042/done", "/orders/ORD-1043/done"},
                {"/cb?state=3f2504e0-4f89-41d3-9a0c-0305e82c3301", "/cb?state=3f2504e0-4f89-41d3-9a0c-0305e82c3302"}, {"/a?orderId=1042", "/a?orderId=1043"}};
        String[][] other = {{"/a?failed=0", "/a?failed=1"}, {"/a?paid=1", "/a?paid=0"}, {"/a?rc=0", "/a?rc=51"}, {"/pay/complete-3ds-order", "/pay/declined-3ds-order"}, {"/account?ok=1", "/account?error=duplicate"},
                {"/checkout/step/3", "/checkout/step/1"}, {"/a?error=1001", "/a?error=1002"}, {"https://h/done", "https://login/done"}, {"/done", "/done?x=1"}, {"/2024-order-complete-page", "/2024-order-declined-page"},
                {"/checkout/step-4", "/checkout/step-1"}, {"/checkout/step4.html", "/checkout/step1.html"}, {"/pay/success/1", "/pay/success/0"}, {"/checkout/4", "/checkout/2"}, {"/payment/outcome/2", "/payment/outcome/3"}, {"/account/message/12", "/account/message/47"},
                {"/http/200", "/http/409"}, {"/a?messageId=12", "/a?messageId=47"}, {"/a?payment=2", "/a?payment=3"}, {"/a?r=20241226103000PASS", "/a?r=20241226103000FAIL"}, {"/r/tx1042paid20240101", "/r/tx1042fail20240101"},
                {"/r/ok-20261226-000017", "/r/no-20261226-000018"}, {"/a?r=eyJvayI6dHJ1ZSwiaWQiOjEwNDJ9", "/a?r=eyJvayI6ZmFsc2UsImlkIjoxMDQzfQ"}, {"/a?msg=Order_1042_accepted", "/a?msg=Order_1042_declined"},
                {"/OrderComplete2024.aspx", "/OrderDeclined2024.aspx"}, {"/a?http_status=200", "/a?http_status=409"}, {"/a?resp_code=000", "/a?resp_code=116"}, {"/cb?code=SplxlOBeZQQYbYS6WxSbIA", "/cb?code=Qcb0Orv1zh30vL1MPRsbm4"}, {"/a?x=txn-2024-0042-paid", "/a?x=txn-2024-0042-void"}};
        for (String[] pair : same) assertTrue(CaseJudge.samePlace("302 " + pair[0], "302 " + pair[1]), List.of(pair).toString());
        for (String[] pair : other) assertFalse(CaseJudge.samePlace("302 " + pair[0], "302 " + pair[1]), List.of(pair).toString());
        assertFalse(CaseJudge.samePlace("302 /done", "303 /done"));
    }

    @Test void theDefaultOfAVariableIsNotAValue() {
        flow("pay", step("Submit", "POST")); flow("balance", gives(step("Balance", "GET"), "money"));
        for (int answer : new int[]{302, 299}) { // a maintenance page, with and without a redirect
            rows.clear(); boolean[] submitted = {false}; location = "/maintenance";
            Scenario scenario = scenario(call("pay"), money(Scenario.Compare.EXACTLY, "0"));
            var summary = run(scenario, setup(scenario), (step, who, values) -> {
                if (step.equals("Submit")) { submitted[0] = true; return 403; }
                if (submitted[0]) { values.put("money", "0"); return answer; }
                return 200;
            });
            is(NO_ANSWER, "Whole scenario", "balance.money could not be read: the server answered " + (answer == 299 ? "299, and this value was not in it" : "302"));
        }
    }

    @Test void a403ThatMayBeAnEndedSessionIsAskedAgainAfterASignIn() {
        bank(); boolean[] expired = {true};
        answers = (who, record) -> record.responseStatusCode() == 403 ? new Answer(Answer.Meaning.REFUSED, "403", Answer.DOUBT + "“403”", true) : Answer.byStatus(record.responseStatusCode());
        renew = who -> { expired[0] = false; return ""; };
        Scenario scenario = scenario(change(Scenario.Change.OTHER_PERSON), Scenario.Rule.refused(Scenario.Who.OTHER));
        run(scenario, setup(scenario), (step, who, values) -> who.equals("bob") && expired[0] ? 403 : take(step, values));
        is(CHECK, "3 Submit as other person", "other got 200"); // the 403 was the session, not a refusal
        rows.clear(); renewed.clear();
        run(scenario, setup(scenario), (step, who, values) -> who.equals("bob") ? 403 : take(step, values));
        is(OK, "3 Submit as other person", "other was refused with 403");
        assertEquals(List.of("bob"), renewed, "not one login per case");
        rows.clear(); renew = who -> "no login";
        run(scenario, setup(scenario), (step, who, values) -> who.equals("bob") ? 403 : take(step, values));
        is(NO_ANSWER, "3 Submit as other person", "The session of the other person looks lost: no login");
    }

    @Test void aRunThatGivesUpSaysSo() {
        flow("pay", step("Submit", "POST")); int[] submits = {0};
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", String.join(", ", java.util.stream.IntStream.rangeClosed(1, 30).mapToObj(String::valueOf).toList()), change(Scenario.Change.REPEAT))), money(Scenario.Compare.AT_MOST, "normal"));
        var summary = run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") && ++submits[0] > 3 ? 422 : take(step, values));
        assertEquals(ScenarioRunner.End.FAILED, summary.end(), summary.toString());
        assertTrue(summary.note().contains("10 times in a row, so nothing more was sent"), summary.note());
    }

    @Test void aRefusedCreateIsReportedAlthoughThereIsNothingToRead() {
        bank();
        functions.put("status", new ProjectFunction("status", "status", "status", Map.of("order", ProjectFunction.Slot.variable("order")), Map.of("paid", ProjectFunction.Slot.variable("paid"))));
        flows.put("status", new FlowDefinition("status", "status", "", true, List.of(step("Status", "GET")), null, null, null));
        List<Scenario.Fn> fns = new ArrayList<>(scenario(List.of()).functions()); fns.add(new Scenario.Fn("status", List.of("order"), List.of("paid"), ""));
        var end = new Scenario.Rule(List.of(new Scenario.Term("status", "paid", "")), null, Map.of("order", "{{pay.id}}"), Scenario.Measure.END, Scenario.Compare.EXACTLY, "1", null, null);
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", String.join(", ", java.util.stream.IntStream.rangeClosed(1, 12).mapToObj(String::valueOf).toList()), call("pay"))), end).withFunctions(fns);
        var summary = run(scenario, setup(scenario), (step, who, values) -> 422);
        assertEquals(12, rows.size(), summary.toString());
        is(OK, "n = 12", "It was refused with 422");
    }

    @Test void aStoppedCaseDoesNotReplaceItsEarlierVerdict() {
        ScenarioResult found = new ScenarioResult(3, "case 3", "", PROVEN, List.of("broken"), List.of(), List.of(), 0), open = new ScenarioResult(3, "case 3", "", NO_ANSWER, List.of("Stopped" + ScenarioRunner.MIDDLE + ", after 1 request of it"), List.of(), List.of(), 0);
        var ended = new ScenarioRunner.Summary(ScenarioRunner.End.STOPPED, 1, 1, "");
        ScenarioRun both = new ScenarioRun(2, ended, List.of(open), Map.of()).over(new ScenarioRun(1, ended, List.of(found), Map.of()), "yesterday");
        assertEquals(List.of(NO_ANSWER, PROVEN), both.rows().stream().map(ScenarioResult::verdict).toList());
        assertTrue(ScenarioRun.earlier(both.rows().getLast())); assertEquals(PROVEN, both.known().get("case 3"));
        assertEquals(1, new ScenarioRun(3, ended, List.of(open), Map.of()).over(new ScenarioRun(2, ended, List.of(open), Map.of()), "today").rows().size());
    }

    @Test void aCaseRunAgainCountsOnceWithItsNewestVerdict() {
        var ended = new ScenarioRunner.Summary(ScenarioRunner.End.DONE, 2, 1, "");
        ScenarioResult first = new ScenarioResult(1, "case 1", "", CHECK, List.of("went through"), List.of(), List.of(), 0), other = new ScenarioResult(2, "case 2", "", OK, List.of(), List.of(), List.of(), 0),
                again = new ScenarioResult(3, ScenarioRun.AGAIN + "case 1", "", PROVEN, List.of("must be refused"), List.of(), List.of(), 0), unread = new ScenarioResult(4, ScenarioRun.AGAIN + "case 2", "", NO_ANSWER, List.of("no answer"), List.of(), List.of(), 0);
        assertEquals(List.of(PROVEN, OK), new ScenarioRun(1, ended, List.of(first, other, again, unread), Map.of()).judged().stream().map(ScenarioResult::verdict).toList());
    }

    // --- found by the second review

    private static final Answer DOUBTED = new Answer(Answer.Meaning.REFUSED, "403", Answer.DOUBT + "“403”", true);
    private void doubt403() { answers = (who, record) -> record.responseStatusCode() == 403 ? DOUBTED : Answer.byStatus(record.responseStatusCode()); renew = who -> ""; }

    @Test void aCallThatWasNeverMadeIsNotJudged() {
        bank();
        functions.put("approve", new ProjectFunction("approve", "approve", "approve", Map.of("id", ProjectFunction.Slot.variable("id")), Map.of()));
        List<Scenario.Fn> fns = List.of(new Scenario.Fn("pay", List.of(), List.of("id"), ""), new Scenario.Fn("approve", List.of("id"), List.of(), ""));
        Scenario scenario = new Scenario("scenario", 1, "s", "S", "", fns, List.of(), List.of(Scenario.Block.call("pay", null, Map.of()), Scenario.Block.call("approve", null, Map.of("id", "{{pay.id}}"))), List.of(Scenario.Rule.refused(Scenario.Who.ME)));
        flow("pay", step("Order", "POST"));
        run(scenario, setup(scenario), (step, who, values) -> 200);
        is(NO_ANSWER, "Whole scenario", "The last call was not made");
    }

    @Test void anotherAmountIsAnotherCall() {
        flow("pay", step("Submit", "POST"));
        functions.put("pay", new ProjectFunction("pay", "pay", "pay", Map.of("amount", ProjectFunction.Slot.variable("amount")), Map.of()));
        Scenario scenario = new Scenario("scenario", 1, "s", "S", "", List.of(new Scenario.Fn("pay", List.of("amount"), List.of(), "")), List.of(),
                List.of(Scenario.Block.call("pay", null, Map.of("amount", "10")), Scenario.Block.call("pay", null, Map.of("amount", "10000"))), List.of(Scenario.Rule.refused(Scenario.Who.ME)));
        run(scenario, setup(scenario), (step, who, values) -> values.get("amount").equals("10") ? 200 : 403);
        is(OK, "Whole scenario", "It was refused with 403");
    }

    @Test void oneQuietValueDoesNotExcuseAnotherAndNothingMovedIsNoProof() {
        flow("pay", step("Submit", "POST")); int[] submits = {0}, points = {0};
        functions.put("points", new ProjectFunction("points", "points", "points", Map.of(), Map.of("points", ProjectFunction.Slot.variable("points"))));
        flows.put("points", new FlowDefinition("points", "points", "", true, List.of(step("Points", "GET")), null, null, null));
        List<Scenario.Fn> fns = new ArrayList<>(scenario(List.of()).functions()); fns.add(new Scenario.Fn("points", List.of(), List.of("points"), ""));
        Scenario scenario = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_MOST, "0"), Scenario.Rule.change("points", "points", Scenario.Compare.AT_LEAST, "0", Scenario.When.ALWAYS)).withFunctions(fns);
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Points")) values.put("points", "" + points[0]);
            if (step.equals("Submit")) { points[0] += 10; if (++submits[0] < 3) money[0] -= 10; }
            return 200;
        });
        is(CHECK, "Repeat 1 Submit", "Submit was accepted twice");
        rows.clear(); submits[0] = 0;
        Scenario still = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_MOST, "0"));
        run(still, setup(still), (step, who, values) -> { if (step.equals("Submit") && ++submits[0] == 1) money[0] -= 10; return 200; });
        is(CHECK, "Repeat 1 Submit", "Submit was accepted twice");
    }

    @Test void anUnclearSecondAnswerIsSaidAlsoWhenAnEarlierStepWasRefused() {
        flow("pay", step("Address", "POST"), step("Submit", "POST")); int[] addresses = {0}, submits = {0};
        Scenario scenario = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_MOST, "0"));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Address") && ++addresses[0] > 1 ? 409 : step.equals("Submit") && ++submits[0] == 4 ? 503 : take(step, values));
        is(NO_ANSWER, "Repeat 2 Submit", "answered 503");
    }

    @Test void a403IsARefusalWhenTheSessionWorksAlsoAtOnceAndInTheMiddle() {
        doubt403(); flow("pay", step("Submit", "POST"));
        Scenario burst = scenario(List.of(Scenario.Block.vary("n", "1, 2, 3", List.of(Scenario.Block.repeat("5", call("pay")).withTogether(true)))), Scenario.Rule.refused(Scenario.Who.ME));
        run(burst, setup(burst), (step, who, values) -> 403);
        for (String label : List.of("n = 1", "n = 2", "n = 3")) is(OK, label, "5 were refused");
        assertEquals(List.of("alice"), renewed); assertEquals(List.of(10, 5), List.of(row("n = 1").sent().size(), row("n = 2").sent().size()), "only the first five once more");
        renew = who -> "no login"; rows.clear();
        run(burst, setup(burst), (step, who, values) -> 403);
        is(NO_ANSWER, "n = 1", "looks lost: no login");

        doubt403(); rows.clear(); renewed.clear(); flow("pay", step("Order", "POST"), step("Submit", "POST"), step("Ship", "POST")); int[] submits = {0};
        Scenario middle = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_LEAST, "normal"));
        run(middle, setup(middle), (step, who, values) -> step.equals("Submit") && ++submits[0] == 4 ? 403 : take(step, values));
        is(OK, "Repeat 2 Submit", "The second Submit was refused with 403");
        assertEquals(List.of(), renewed);
    }

    @Test void onlyFailuresInARowEndTheRun() {
        flow("pay", step("Submit", "POST")); int[] submits = {0};
        String values30 = String.join(", ", java.util.stream.IntStream.rangeClosed(1, 30).mapToObj(String::valueOf).toList());
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", values30, change(Scenario.Change.REPEAT))), money(Scenario.Compare.AT_MOST, "normal"));
        var summary = run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") && ++submits[0] % 3 == 0 ? 429 : take(step, values));
        assertEquals(ScenarioRunner.End.DONE, summary.end(), summary.toString()); assertEquals(60, rows.size());
    }

    // --- found by the third review

    @Test void aLastCallThatWasNotMadeGivesNoVerdictWhateverTheReason() {
        bank();
        for (String repeat : List.of("{{pay.n}}", "{{pay.id}}")) for (int pay : new int[]{200, 409}) {
            rows.clear();
            Scenario scenario = scenario(List.of(Scenario.Block.call("pay", null, Map.of()), Scenario.Block.repeat(repeat, call("approve"))), Scenario.Rule.refused(Scenario.Who.ME));
            scenario = scenario.withFunctions(List.of(new Scenario.Fn("pay", List.of(), List.of("id", "n"), ""), new Scenario.Fn("approve", List.of(), List.of(), "")));
            functions.put("pay", new ProjectFunction("pay", "pay", "pay", Map.of(), Map.of("id", ProjectFunction.Slot.variable("id"), "n", ProjectFunction.Slot.variable("n"))));
            run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Order") && pay == 200) values.put("id", "0"); return pay; });
            is(NO_ANSWER, "Whole scenario", "The last call was not made");
        }
    }

    @Test void approvingEachNewOrderIsTheSameCall() {
        flow("pay", step("Order", "POST")); int[] orders = {0}, approvals = {0};
        Scenario.Block both = Scenario.Block.repeat("3", List.of(Scenario.Block.call("pay", null, Map.of()), Scenario.Block.call("approve", null, Map.of("id", "{{pay.id}}"))));
        flow("approve", step("Approve", "POST"));
        functions.put("approve", new ProjectFunction("approve", "approve", "approve", Map.of("id", ProjectFunction.Slot.variable("id")), Map.of()));
        Scenario scenario = new Scenario("scenario", 1, "s", "S", "", List.of(new Scenario.Fn("pay", List.of(), List.of("id"), ""), new Scenario.Fn("approve", List.of("id"), List.of(), "")), List.of(), List.of(both), List.of(Scenario.Rule.refused(Scenario.Who.ME)));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Order")) values.put("id", "" + ++orders[0]); return step.equals("Approve") && ++approvals[0] > 1 ? 403 : 200; });
        is(CHECK, "Whole scenario", "the same call was accepted before");
    }

    @Test void aBurstIsSentAgainOnlyWhenEveryCallWasTurnedAway() {
        doubt403(); flow("pay", step("Submit", "POST")); var calls = new java.util.concurrent.atomic.AtomicInteger();
        Scenario burst = scenario(List.of(Scenario.Block.repeat("5", call("pay")).withTogether(true)), money(Scenario.Compare.AT_LEAST, "-10"));
        run(burst, setup(burst), (step, who, values) -> { if (!step.equals("Submit")) return 200; if (calls.incrementAndGet() > 1) return 403; synchronized (money) { money[0] -= 10; } return 0; });
        is(NO_ANSWER, "Whole scenario", "1 of 5 simultaneous calls got no answer");
        assertEquals(5, calls.get()); assertEquals(List.of(), renewed);
        rows.clear(); calls.set(0);
        run(burst, setup(burst), (step, who, values) -> !step.equals("Submit") ? 200 : calls.incrementAndGet() % 2 == 0 ? 403 : 409);
        is(OK, "Whole scenario", "5 were refused"); assertEquals(List.of("alice"), renewed);
    }

    @Test void aValueThatStoppedMovingIsNotExcusedByAnother() {
        flow("pay", step("Submit", "POST")); int[] submits = {0}, points = {0};
        functions.put("points", new ProjectFunction("points", "points", "points", Map.of(), Map.of("points", ProjectFunction.Slot.variable("points"))));
        flows.put("points", new FlowDefinition("points", "points", "", true, List.of(step("Points", "GET")), null, null, null));
        List<Scenario.Fn> fns = new ArrayList<>(scenario(List.of()).functions()); fns.add(new Scenario.Fn("points", List.of(), List.of("points"), ""));
        Scenario scenario = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_MOST, "0"), Scenario.Rule.change("points", "points", Scenario.Compare.AT_LEAST, "0", Scenario.When.ALWAYS)).withFunctions(fns);
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Points")) values.put("points", "" + points[0]);
            if (step.equals("Submit") && ++submits[0] < 3) { points[0] += 10; if (submits[0] == 1) money[0] -= 10; }
            return 200;
        });
        is(CHECK, "Repeat 1 Submit", "Submit was accepted twice");
    }

    // --- found by the fourth review

    @Test void aBurstBeforeACallThatWasNotMadeProvesNothing() {
        flow("approve", step("Approve", "POST"));
        functions.put("approve", new ProjectFunction("approve", "approve", "approve", Map.of("id", ProjectFunction.Slot.variable("id")), Map.of()));
        flow("pay", gives(step("Submit", "POST"), "id"));
        functions.put("pay", new ProjectFunction("pay", "pay", "pay", Map.of(), Map.of("id", ProjectFunction.Slot.variable("id"))));
        for (int accepted = 1; accepted <= 3; accepted++) {
            rows.clear(); int[] calls = {0}; int which = accepted;
            Scenario scenario = new Scenario("scenario", 1, "s", "S", "", List.of(new Scenario.Fn("pay", List.of(), List.of("id"), ""), new Scenario.Fn("approve", List.of("id"), List.of(), "")), List.of(),
                    List.of(Scenario.Block.repeat("3", List.of(Scenario.Block.call("pay", null, Map.of()))).withTogether(true), Scenario.Block.call("approve", null, Map.of("id", "{{pay.id}}"))), List.of(Scenario.Rule.refused(Scenario.Who.ME)));
            run(scenario, setup(scenario), (step, who, values) -> ++calls[0] == which ? 200 : 409);
            is(NO_ANSWER, "Whole scenario", "The last call was not made");
        }
    }

    @Test void anAcceptedBurstBeforeARefusedOneIsForAPersonToJudge() {
        flow("pay", step("Submit", "POST")); int[] calls = {0};
        Scenario.Block burst = Scenario.Block.repeat("3", call("pay")).withTogether(true);
        Scenario scenario = scenario(List.of(burst, burst), Scenario.Rule.refused(Scenario.Who.ME));
        run(scenario, setup(scenario), (step, who, values) -> ++calls[0] <= 3 ? 200 : 409);
        is(CHECK, "Whole scenario", "the same call was accepted before");
    }

    @Test void aValueThatOnlyHasToEndSomewhereLeavesASecondAcceptedRequestOpen() {
        flow("pay", step("Submit", "POST")); int[] submits = {0};
        Scenario.Rule change = money(Scenario.Compare.AT_MOST, "0");
        Scenario scenario = scenario(change(Scenario.Change.REPEAT), change, new Scenario.Rule(change.value(), Scenario.Who.ME, null, Scenario.Measure.END, Scenario.Compare.AT_LEAST, "0", Scenario.When.ALWAYS, null));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Submit") && ++submits[0] < 3) money[0] -= 10; return 200; });
        is(CHECK, "Repeat 1 Submit", "Submit was accepted twice");
    }
}
