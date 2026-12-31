package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.*;
import dev.nquangit.corestra.flow.execution.ExecutionFailureType;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.answer.Answer;
import dev.nquangit.corestra.http.csrf.CsrfTokens;
import dev.nquangit.corestra.session.SessionCsrf;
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
    private String location = "", csrf = "", body = "", request = "request";
    private List<String> notes = List.of();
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
                    records.add(new StepExecutionRecord(step.id(), request, "HTTP/1.1 " + status + " X\r\nLocation: " + location + csrf + "\r\n\r\n" + body, status, status > 0, "", 1, 1, status == 200 ? found(old, values) : Map.of(), status > 0 ? ExecutionFailureType.NONE : ExecutionFailureType.NO_RESPONSE).withSkippedRules(notes));
                    if (status == 0) return new Called(records, values, "no answer");
                }
                return new Called(records, values, "");
            }
            @Override public String renew(String who) { renewed.add(who); return renew.apply(who); }
        };
        var runner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), caller, answers, id -> "Name of " + id);
        runner.settleMillis = 0; runner.lateMillis = late;
        return runner.run(scenario, setup, row -> { rows.removeIf(old -> old.number() == row.number()); rows.add(row); }, ignored -> { });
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

    /** OK in every way, but nobody had the refused request accepted in this run, so it is left to a person: what is said of the refusal is still right. */
    private static ScenarioResult.Verdict apartFromProof(ScenarioResult row) {
        List<String> found = row.findings().stream().filter(each -> !each.startsWith(Allowed.MOVED) && !each.startsWith(Allowed.WITH)).toList();
        return row.verdict() == CHECK && row.open().isBlank() && !found.isEmpty() && found.stream().allMatch(each -> each.contains(" was accepted in this run, so ")) ? OK : row.verdict();
    }
    private void refused(String label, String reason) {
        ScenarioResult row = row(label);
        assertEquals(CHECK, row.verdict(), row.toString()); assertEquals(OK, apartFromProof(row), row.toString());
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
        is(CHECK, "Skip 1 Order, send no id", "although Order was left out and id was not sent");
        is(CHECK, "Skip 1 Order, send an empty id", "although Order was left out and id was sent empty");
        is(OK, "Skip 3 Submit", "The step that decides was left out");
    }

    private static FlowStep graphQl(String name, String body) {
        return step(name, "POST").withRequestTemplate(new StoredRequestTemplate("POST", "https", "bank.test", 443, "/graphql", List.of("Content-Type: application/json"), body));
    }

    @Test void aGraphQlQueryNeverDecides() {
        FlowStep pay = graphQl("Submit", "{\"query\":\"mutation Pay { pay(id: 1) { ok } }\"}"), look = graphQl("Look", "{\"query\":\"query Orders { orders { id } }\"}");
        flow("pay", pay, look);
        Scenario scenario = scenario(List.of(pay().withAllow("0")));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? 403 : 200);
        refused("Whole scenario", "refused with 403 on 1 Submit");
        assertEquals("Submit", ScenarioPlanner.decider(List.of(pay, look)).name());
        assertNull(ScenarioPlanner.decider(List.of(look)));
        for (String unknown : List.of("{\"operationName\":\"Orders\"}", "not json", "{\"operationName\":\"B\",\"query\":\"query A { a } mutation B { b }\"}"))
            assertTrue(ScenarioPlanner.changesState(graphQl("Odd", unknown)), "only what surely reads: " + unknown);
        assertTrue(planner().cells("pay", setup(scenario)).stream().noneMatch(cell -> cell.change() == Scenario.Change.REPEAT && cell.stepLabel().equals("2 Look")), "repeating a read shows nothing");
    }

    @Test void aGuessedStepThatDecidesIsNamedBeforeTheRun() {
        bank();
        Scenario scenario = scenario(List.of(pay().withAllow("0")));
        assertEquals(List.of("pay: 3 steps change something, and nobody said which one counts. Corestra goes by the answer of the last one, 3 Submit. If another one counts, choose it as “Step that decides” in the function"), planner().estimate(scenario, setup(scenario)).notes());
        assertEquals(List.of(), planner().estimate(scenario, setup(scenario)).problems());
        functions.put("pay", functions.get("pay").withDecides("Submit"));
        assertEquals(List.of(), planner().estimate(scenario, setup(scenario)).notes(), "it was chosen");
        flow("pay", step("Cart", "GET"), step("Submit", "POST"));
        assertEquals(List.of(), planner().estimate(scenario, setup(scenario)).notes(), "there is only one");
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

    /** What the user sees of a case, after allowing what it found in {@code seen}. */
    private ScenarioResult allowed(String label, ScenarioResult seen) { return Allowed.judged(row(label), List.of(Allowed.of(seen, "staff may do that"))); }

    @Test void anAllowedFindingIsOkUntilTheCaseFindsSomethingElse() {
        bank(); int[] price = {10};
        Scenario scenario = scenario(change(Scenario.Change.SKIP), money(Scenario.Compare.AT_MOST, "normal"));
        Server server = (step, who, values) -> { if (step.equals("Order")) values.put("id", "" + rows.size()); if (step.equals("Submit")) money[0] -= price[0]; return 200; };
        run(scenario, setup(scenario), server);
        ScenarioResult seen = row("Skip 2 Approve");
        assertEquals(CHECK, seen.verdict());
        rows.clear(); run(scenario, setup(scenario), server);
        ScenarioResult again = allowed("Skip 2 Approve", seen);
        assertEquals(OK, again.verdict(), again.toString());
        assertEquals("Allowed by you: staff may do that", again.reasons().getFirst());
        assertTrue(again.reasons().contains(row("Skip 2 Approve").reasons().getFirst()), "what it found is still said");
        assertEquals(CHECK, allowed("Skip 1 Order, send no id", seen).verdict(), "another case");

        rows.clear(); price[0] = 90; run(scenario, setup(scenario), server); // the same answer, but another amount
        ScenarioResult other = allowed("Skip 2 Approve", seen);
        assertEquals(CHECK, other.verdict());
        assertTrue(other.reasons().getFirst().startsWith("You allowed “The flow went through"), other.toString());
        assertTrue(Allowed.differs(row("Skip 2 Approve"), List.of(Allowed.of(seen, ""))));
    }

    @Test void allowingACheckAllowsNoBrokenRuleButTheOtherWayRound() {
        ScenarioResult check = new ScenarioResult(1, "A", "", CHECK, List.of("a went through"), List.of(), List.of(), 0, List.of("a went through"), "");
        ScenarioResult broken = new ScenarioResult(1, "A", "", PROVEN, List.of("a went through"), List.of(), List.of(), 0, List.of(Allowed.BROKEN + "a went through"), "");
        assertEquals(PROVEN, Allowed.judged(broken, List.of(Allowed.of(check, ""))).verdict());
        assertEquals(OK, Allowed.judged(check, List.of(Allowed.of(broken, ""))).verdict());
        assertEquals("Allowed by you", Allowed.judged(check, List.of(Allowed.of(broken, " "))).reasons().getFirst());
    }

    @Test void anAllowedFindingNeverHidesThatSomethingIsOpenOrMissing() {
        ScenarioResult seen = new ScenarioResult(1, "A", "", CHECK, List.of("a went through"), List.of(), List.of(), 0, List.of("a went through"), "");
        List<Allowed> all = List.of(Allowed.of(seen, ""));
        ScenarioResult open = Allowed.judged(seen.withOpen("The balance could not be read"), all);
        assertEquals(NO_ANSWER, open.verdict());
        assertTrue(open.reasons().getFirst().endsWith("The balance could not be read"), open.toString());
        ScenarioResult none = new ScenarioResult(1, "A", "", NO_ANSWER, List.of("no answer"), List.of(), List.of(), 0);
        assertSame(none, Allowed.judged(none, all));
        ScenarioResult cut = new ScenarioResult(1, "A", "", PROVEN, List.of("Stopped in the middle"), List.of(), List.of(), 0);
        assertFalse(Allowed.possible(cut));
        assertEquals(PROVEN, Allowed.judged(cut, all).verdict());
    }

    @Test void theSameRaceIsTheSameFindingWhateverTheCount() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(List.of(together("4", call("pay").getFirst()).withAllow("1")));
        int[] most = {2}, taken = {0};
        Server server = (step, who, values) -> { if (!step.equals("Submit")) return 200; values.put("id", "" + taken[0]); return ++taken[0] <= most[0] ? 200 : 409; };
        run(scenario, setup(scenario), server);
        ScenarioResult seen = rows.getFirst(); assertEquals(CHECK, seen.verdict(), seen.toString());
        rows.clear(); taken[0] = 0; most[0] = 3; run(scenario, setup(scenario), server);
        assertNotEquals(seen.reasons(), rows.getFirst().reasons());
        assertEquals(OK, Allowed.judged(rows.getFirst(), List.of(Allowed.of(seen, ""))).verdict(), seen.findings() + " / " + rows.getFirst().findings());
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

    @Test void aRefusalForAnotherReasonThanThePersonIsNoOk() {
        bank();
        Scenario scenario = scenario(change(Scenario.Change.OTHER_PERSON), Scenario.Rule.refused(Scenario.Who.OTHER));
        Server refusesBob = (step, who, values) -> who.equals("bob") ? 403 : take(step, values);
        notes = List.of("Rule 'All cookies': no stored cookie belongs to bank.test and this path");
        run(scenario, setup(scenario), refusesBob);
        is(NO_ANSWER, "3 Submit as other person", "3 Submit was refused with 403, but that proves nothing: it was sent without a session, no stored cookie belongs to bank.test");

        rows.clear(); notes = List.of("Rule 'x': missing variable y");
        csrf = "\r\nX-Corestra-Csrf: " + SessionCsrf.shown(new CsrfTokens.Applied(null, List.of("a from /form"), List.of("b left"), List.of("_token: no token seen on bank.test"), List.of(), Map.of()));
        run(scenario, setup(scenario), refusesBob);
        is(NO_ANSWER, "3 Submit as other person", "it may be the CSRF check, because the token was sent as captured: _token: no token seen on bank.test");
        rows.clear(); String sentWith = "POST /Submit HTTP/1.1\r\nHost: bank.test\r\nContent-Type: application/x-www-form-urlencoded\r\n\r\n_token=";
        flows.computeIfPresent("pay", (id, flow) -> new FlowDefinition(id, id, "", true, flow.steps().stream().map(step -> step.withRequestTemplate(new StoredRequestTemplate("POST", "https", "bank.test", 443, "/" + step.name(), List.of("Content-Type: application/x-www-form-urlencoded"), "_token=old"))).toList(), null, null, null));
        for (String token : List.of("old", "fresh")) { // a rule of the flow may have written a new one
            rows.clear(); request = sentWith + token; run(scenario, setup(scenario), refusesBob);
            assertEquals(token.equals("old"), row("3 Submit as other person").reasons().toString().contains("because the token was sent as captured"), rows.toString());
        }
        request = "request"; bank();
        rows.clear();
        run(scenario, setup(scenario), (step, who, values) -> who.equals("bob") ? 404 : take(step, values));
        is(OK, "3 Submit as other person", "404"); // no answer to a bad token

        rows.clear(); csrf = "\r\nX-Corestra-Csrf: " + SessionCsrf.shown(new CsrfTokens.Applied(null, List.of("_token from /form"), List.of(), List.of(), List.of(), Map.of()));
        run(scenario, setup(scenario), refusesBob);
        is(OK, "3 Submit as other person", "403");
    }

    @Test void whatWentThroughForMeAsItIsMayBeRefusedAfterAChange() {
        bank(); int[] submits = {0};
        csrf = "\r\nX-Corestra-Csrf: sent as written: _token: no token seen on bank.test";
        Scenario scenario = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_MOST, "normal"));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Order")) submits[0] = 0;
            return step.equals("Submit") && ++submits[0] > 1 ? 403 : take(step, values);
        });
        is(OK, "Repeat 3 Submit", "was refused with 403");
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
        refused("Whole scenario", "It was refused with 403 on 1 Approve");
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

    // --- found by the review before v0.63.0

    private Scenario burst(Scenario.Rule... rules) { return scenario(List.of(Scenario.Block.repeat("5", call("pay")).withTogether(true)), rules); }
    private static String usedToken() {
        return "\r\nX-Corestra-Csrf: " + SessionCsrf.shown(new CsrfTokens.Applied(null, List.of("_token from /pay (already sent once; reopen the page if it is one-time)"), List.of(), List.of(), List.of(), Map.of()));
    }

    @Test void aBurstWhoseTokensWereUsedUpProvesNothing() {
        flow("pay", step("Submit", "POST")); csrf = usedToken();
        Set<Integer> once = Collections.synchronizedSet(new HashSet<>()); int[] refusal = {403};
        Server oneOf = (step, who, values) -> { if (!step.equals("Submit")) return 200; if (!once.add(1)) return refusal[0]; money[0] -= 10; return 200; };
        Scenario scenario = burst(money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), oneOf);
        is(NO_ANSWER, "Whole scenario", "4 of 5 calls at once were refused with 403, but that proves nothing: their CSRF token had already been sent once");
        rows.clear(); once.clear(); refusal[0] = 409; // "already paid" is no answer to a token
        run(scenario, setup(scenario), oneOf);
        is(OK, "Whole scenario", "1 of 5 calls at once were accepted, 4 were refused");
    }

    @Test void aTokenThatWorkedAgainBeforeDoesNotDoubtTheBurst() {
        flow("pay", step("Submit", "POST")); csrf = usedToken(); int[] submits = {0};
        Scenario scenario = scenario(List.of(Scenario.Block.call("pay", null, Map.of()), Scenario.Block.repeat("5", call("pay")).withTogether(true)), money(Scenario.Compare.AT_LEAST, "-20"));
        run(scenario, setup(scenario), (step, who, values) -> { if (!step.equals("Submit")) return 200; if (++submits[0] > 2) return 403; money[0] -= 10; return 200; });
        is(OK, "Whole scenario", "1 of 5 calls at once were accepted, 4 were refused");
    }

    @Test void aBurstThatWasRefusedAsAWholeIsNoOk() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = burst(money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? 403 : 200);
        is(NO_ANSWER, "Whole scenario", "All 5 calls at once were refused, so nothing shows whether more than one could be accepted");
        rows.clear(); scenario = burst(Scenario.Rule.refused(Scenario.Who.ME)); // here the refusal is what is asked for
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? 403 : 200);
        refused("Whole scenario", "0 of 5 calls at once were accepted, 5 were refused");
    }

    @Test void nothingIsSentAgainAfterASignInWhenALaterChangeMayHaveBeenMade() {
        flow("pay", step("Page", "GET"), step("Submit", "POST")); renew = who -> "";
        for (int later : List.of(502, 429, 0)) {
            rows.clear(); sent.clear(); renewed.clear(); money[0] = 100; int[] pages = {0};
            Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_LEAST, "-10"));
            run(scenario, setup(scenario), (step, who, values) -> {
                if (step.equals("Page")) return pages[0]++ == 0 ? 401 : 200;
                if (step.equals("Submit")) { money[0] -= 10; return pages[0] == 1 ? later : 200; }
                return 200;
            });
            assertEquals(1, sent.stream().filter("Submit/alice"::equals).count(), later + ": " + sent);
            assertNotEquals(PROVEN, row("Whole scenario").verdict(), rows.toString());
        }
    }

    @Test void whatIsSentAgainAfterASignInIsNamedInFull() {
        flow("pay", step("Page", "GET"), step("Submit", "POST")); renew = who -> ""; int[] pages = {0};
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Page")) return pages[0]++ == 0 ? 401 : 200;
            return step.equals("Submit") && pages[0] == 1 ? 403 : take(step, values);
        });
        is(OK, "Whole scenario", "before 1 Page (it answered 401); the flow was sent again from there");
    }

    @Test void aLateChangeIsNotBlamedOnTheNextCase() {
        flow("pay", step("Submit", "POST")); late = 8_000; int[] n = {0}; List<Long> due = new ArrayList<>();
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2, 3, 4", call("pay"))), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> {
            due.removeIf(at -> { if (System.nanoTime() < at) return false; money[0] -= 10; return true; });
            if (step.equals("Submit")) due.add(System.nanoTime() + (n[0]++ == 1 ? 700_000_000L : 0));
            return 200;
        });
        for (int i = 1; i <= 4; i++) is(OK, "n = " + i, "changed by -10");
    }

    @Test void aCaseThatMovedNothingIsNamedWhereItsLateChangeMayShow() {
        flow("pay", step("Submit", "POST")); late = 300; int[] n = {0};
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2, 3, 4", call("pay"))), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Submit")) money[0] -= switch (++n[0]) { case 2, 3 -> 0; case 4 -> 20; default -> 10; }; return 200; });
        is(CHECK, "n = 4", "An earlier case, “n = 3”, was accepted without moving a value");
    }

    @Test void moneyWrittenWithDotsIsReadTheSameWayAboveAndBelowAMillion() {
        flow("pay", step("Submit", "POST")); int[] vnd = {1_050_000}; String[] unit = {" đ"};
        Server takes = (step, who, values) -> { if (step.equals("Balance")) values.put("money", String.format(Locale.GERMANY, "%,d", vnd[0]) + unit[0]); else vnd[0] -= 100_000; return 200; };
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_LEAST, "-100000"));
        run(scenario, setup(scenario), takes);
        is(OK, "Whole scenario", "changed by -100000");
        rows.clear(); vnd[0] = 1_050_000; unit[0] = ""; // no unit, but the first value shows what the dots are
        run(scenario, setup(scenario), takes);
        is(OK, "Whole scenario", "changed by -100000");
        rows.clear(); vnd[0] = 950_000; unit[0] = " €";
        var summary = run(scenario, setup(scenario), takes);
        assertTrue(summary.note().contains("“950.000 €”, and its dot may group thousands or start the decimals"), summary.toString());
    }

    @Test void resultsReadAsDecimalsBeforeTheDotsWereUnderstoodAreDoubted() {
        flow("pay", step("Submit", "POST")); int[] vnd = {850_000};
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2", call("pay"))), money(Scenario.Compare.AT_LEAST, "0"));
        var summary = run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", String.format(Locale.GERMANY, "%,d", vnd[0])); else vnd[0] += 100_000; return 200; });
        assertTrue(summary.warnings().stream().anyMatch(line -> line.contains("balance.money writes thousands with dots")), summary.toString());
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
        assertEquals(List.of(), json.readValue("{\"me\":\"alice\"}", ScenarioSetup.class).allowed(), "a project saved before");
        assertFalse(json.writeValueAsString(setup).contains("allowed"), "nothing is written while nothing is allowed");
        ScenarioSetup allows = setup.withAllowed(List.of(new Allowed("SKIP:a", List.of("x"), "x went through", "fine")));
        assertEquals(allows, json.readValue(json.writeValueAsString(allows), ScenarioSetup.class));
    }

    @Test void anAnswerRuleDecidesWhatA200Means() {
        flow("pay", step("Submit", "POST"));
        answers = (who, record) -> record.stepId().equals("Submit") ? new Answer(Answer.Meaning.REFUSED, "200, E409 Duplicate request", "answer rule for bank.test", false) : Answer.byStatus(200);
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_MOST, "0"));
        run(scenario, setup(scenario), (step, who, values) -> 200);
        refused("Whole scenario", "It was refused with 200, E409 Duplicate request on 1 Submit");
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
        refused("n = 12", "It was refused with 422");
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
        for (String label : List.of("n = 1", "n = 2", "n = 3")) refused(label, "5 were refused");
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
        is(NO_ANSWER, "Whole scenario", "All 5 calls at once were refused"); assertEquals(List.of("alice"), renewed);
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

    // --- what must hold (wave 2)

    /** A function "state" that reads the text the server gives. */
    private void state() {
        flow("state", step("State", "GET"));
        functions.put("state", new ProjectFunction("state", "state", "state", Map.of(), Map.of("state", ProjectFunction.Slot.variable("state"))));
    }
    private static Scenario withFunction(Scenario scenario, Scenario.Fn... more) {
        List<Scenario.Fn> all = new ArrayList<>(scenario.functions()); all.addAll(List.of(more)); return scenario.withFunctions(all);
    }
    private static Scenario.Rule state(Scenario.Compare must, String than) { return new Scenario.Rule(List.of(new Scenario.Term("state", "state", "")), null, null, null, must, than, null, null); }

    @Test void aRuleOnTextIsBrokenOnlyByWhatTheCaseDid() {
        flow("pay", step("Submit", "POST")); state(); String[] state = {"NEW"};
        Server server = (step, who, values) -> { if (step.equals("State")) values.put("state", state[0]); else if (step.equals("Submit")) state[0] = "Completed"; return 200; };
        Scenario not = withFunction(scenario(call("pay"), state(Scenario.Compare.IS_NOT, "REJECTED, completed")), new Scenario.Fn("state", List.of(), List.of("state"), ""));
        run(not, setup(not), server);
        is(PROVEN, "Whole scenario", "state of me ended as “Completed” (must not be one of: REJECTED, completed)");
        assertEquals("NEW", row("Whole scenario").values().getFirst().before());
        rows.clear();
        run(not, setup(not), server);
        is(NO_ANSWER, "Whole scenario", "was already “Completed” before this case");
        rows.clear(); state[0] = "NEW";
        Scenario is = not.withRules(List.of(state(Scenario.Compare.IS, "COMPLETED")));
        run(is, setup(is), server);
        is(OK, "Whole scenario", "state of me ended as “Completed”");
    }

    @Test void aTextTheNormalRunEndsWithTooIsForAPersonToJudge() {
        flow("pay", step("Approve", "POST"), step("Submit", "POST")); state(); String[] state = {"NEW"}; int[] orders = {0};
        Scenario scenario = withFunction(scenario(change(Scenario.Change.SKIP), state(Scenario.Compare.IS_NOT, "COMPLETED"), money(Scenario.Compare.AT_LEAST, "normal")), new Scenario.Fn("state", List.of(), List.of("state"), ""));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("State")) values.put("state", state[0]);
            if (step.equals("Submit")) { state[0] = "COMPLETED"; return take(step, values); }
            if (step.equals("Approve")) state[0] = "APPROVED";
            return 200;
        });
        is(OK, "Normal run", "The normal run itself ends with state of me “COMPLETED”");
        is(CHECK, "Skip 1 Approve", "Approve was left out");
        assertTrue(rows.stream().noneMatch(row -> row.verdict() == PROVEN), rows.toString());
    }

    @Test void aTextRuleNeedsOneValueAndSomethingToCompareWith() {
        var two = new Scenario.Rule(List.of(new Scenario.Term("balance", "money", ""), new Scenario.Term("balance", "money", "2")), null, null, null, Scenario.Compare.IS, " , ", null, null);
        String problems = ScenarioPlanner.problems(scenario(call("pay"), two)).toString();
        assertTrue(problems.contains("A text is compared on its own"), problems);
        assertTrue(problems.contains("Name at least one text"), problems);
        assertFalse(state(Scenario.Compare.IS, "normal").againstNormal(), "a text may be “normal”");
        assertFalse(state(Scenario.Compare.IS, "A").changes());
    }

    /** Alice pays Bob 100, he gets it in another currency at rate 10. */
    private static Scenario.Rule both(String fee) {
        return new Scenario.Rule(List.of(new Scenario.Term("balance", "money", ""), new Scenario.Term("balance", "money", "{{rate}}", Scenario.Who.OTHER)), null, null, null, Scenario.Compare.AT_MOST, "0", null, null, fee);
    }
    private ScenarioResult pays(String fee, String lost, String gained) {
        flow("pay", step("Submit", "POST")); String[] alice = {"1000"}, bob = {"5.00"};
        Scenario scenario = scenario(call("pay"), both(fee)).withInputs(List.of(new Scenario.Input("rate", "10", "")));
        rows.clear();
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Balance")) values.put("money", who.equals("alice") ? alice[0] : bob[0]);
            else { alice[0] = lost; bob[0] = gained; }
            return 200;
        });
        return row("Whole scenario");
    }

    @Test void whatOneGainsMayNotBeMoreThanWhatTheOtherLoses() {
        assertEquals(PROVEN, pays("", "900", "15.01").verdict(), "one cent too much, no rounding allowance");
        is(PROVEN, "Whole scenario", "balance.money of me + balance.money × 10 of other changed by +0.1");
        assertEquals(OK, pays("", "900", "15.00").verdict());
        assertEquals(OK, pays("", "900", "14.99").verdict(), "lost to rounding");
        assertEquals(CHECK, pays("", "900", "12.00").verdict());
        is(CHECK, "Whole scenario", "30 was lost on the way, more than the fee");
        assertEquals(OK, pays("30", "900", "12.00").verdict());
        assertEquals(CHECK, pays("", "1000", "15.00").verdict(), "only one side moved: the other may be late");
        is(CHECK, "Whole scenario", "Only the other person's value moved");
        assertEquals(CHECK, pays("", "900", "5.00").verdict());
    }

    @Test void aRateThatIsNotFilledInDoesNotStart() {
        flow("balance", step("Balance", "GET")); flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(call("pay"), both("")).withInputs(List.of(new Scenario.Input("rate", "", "")));
        var planner = new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id)));
        assertTrue(planner.estimate(scenario, setup(scenario)).problems().contains("Fill in rate: a rule multiplies with it"), planner.estimate(scenario, setup(scenario)).problems().toString());
        assertTrue(ScenarioPlanner.usesOther(scenario(call("pay"), both(""))), "Bob's value is read as Bob");
    }

    @Test void aValueThatMovesOnItsOwnProvesNothing() {
        flow("pay", step("Submit", "POST")); int[] reads = {0};
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_MOST, "0"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", "" + ++reads[0]); return 200; });
        is(NO_ANSWER, "Whole scenario", "also changed while nothing was sent");
    }

    @Test void aCallThatMustBeRefusedBreaksTheRuleWhenItIsAccepted() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(List.of(Scenario.Block.call("pay", null, Map.of()), Scenario.Block.call("approve", Scenario.Who.OTHER, Map.of()).withAllow("0")), money(Scenario.Compare.AT_MOST, "0"));
        run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        is(PROVEN, "Whole scenario", "1 Approve as other was accepted (200), and it must be refused");
        rows.clear();
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Approve") && who.equals("bob") ? 403 : take(step, values));
        assertEquals(OK, apartFromProof(row("Whole scenario")), rows.toString());
        rows.clear();
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Approve") && who.equals("bob") ? 0 : take(step, values));
        assertEquals(NO_ANSWER, row("Whole scenario").verdict());
    }

    @Test void moreAcceptedThanAllowedIsNeverOk() {
        flow("pay", step("Submit", "POST")); int[] ids = {0};
        Scenario scenario = scenario(List.of(Scenario.Block.repeat("3", List.of(Scenario.Block.call("pay", null, Map.of()).withAllow("1")))), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Submit")) { values.put("id", "" + ++ids[0]); if (ids[0] == 1) money[0] -= 10; } return 200; });
        is(CHECK, "Whole scenario", "3 of 3 calls of pay were accepted, at most 1 may be; each gave another id (1, 2, 3)");
        rows.clear(); ids[0] = 0;
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Submit")) { values.put("id", "" + ++ids[0]); money[0] -= 10; } return 200; });
        is(PROVEN, "Whole scenario", "3 × the limit");
        rows.clear(); ids[0] = 0;
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") && ++ids[0] > 1 ? 409 : take(step, values));
        is(OK, "Whole scenario", "1 of 3 calls of pay was accepted, at most 1 may be");
        assertTrue(ScenarioPlanner.problems(scenario.withRun(List.of(Scenario.Block.call("pay", null, Map.of()).withAllow("x")))).toString().contains("How many calls may be accepted must be a whole number"));
    }

    @Test void leavingOutWhatOnlyReadsButGivesAValueIsForAPersonToJudge() {
        flow("pay", gives(step("Order", "GET"), "id"), needs(step("Submit", "POST"), "id"));
        Scenario scenario = scenario(change(Scenario.Change.SKIP), money(Scenario.Compare.AT_LEAST, "normal"));
        var planner = new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id)));
        flow("balance", step("Balance", "GET")); flow("approve", step("Approve", "POST"));
        assertEquals(4, planner.estimate(scenario, setup(scenario)).cases(), "normal, two without the id, one without Submit");
        run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        is(CHECK, "Skip 1 Order, send no id", "id was not sent");
    }

    @Test void theStepThatDecidesIsCountedAndCapped() {
        bank();
        Scenario scenario = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_LEAST, "normal"));
        flow("balance", step("Balance", "GET"));
        var planner = new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id)));
        assertEquals(Map.of("Submit", 6L), planner.estimate(scenario, setup(scenario)).deciding(), "normal run, three repeats, one of them of Submit itself, and a normal run in the end");
        var summary = run(scenario, setup(scenario).withMaxDeciding(3), (step, who, values) -> take(step, values));
        assertEquals(ScenarioRunner.End.REQUEST_LIMIT, summary.end());
        assertEquals("Submit was sent 3 times, the most you allow", summary.note());
        assertEquals(3, sent.stream().filter("Submit/alice"::equals).count());
        assertEquals(70, money[0]);
    }

    @Test void aBurstIsNeverCutInHalfByTheCap() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(List.of(Scenario.Block.repeat("5", List.of(Scenario.Block.call("pay", null, Map.of()))).withTogether(true)), money(Scenario.Compare.AT_LEAST, "-10"));
        var summary = run(scenario, setup(scenario).withMaxDeciding(4), (step, who, values) -> take(step, values));
        assertEquals("Submit would be sent more than 4 times, the most you allow", summary.note());
        assertEquals(List.of(), sent);
    }

    // --- found by an independent review

    private ScenarioPlanner planner() {
        if (!flows.containsKey("balance")) flow("balance", step("Balance", "GET"));
        if (!flows.containsKey("approve")) flow("approve", step("Approve", "POST"));
        return new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id)));
    }
    private static Scenario.Rule when(Scenario.Rule rule, Scenario.When when) { return new Scenario.Rule(rule.value(), rule.of(), rule.with(), rule.measure(), rule.must(), rule.than(), when, null, rule.fee()); }
    private Scenario ofState(List<Scenario.Block> run, Scenario.Rule... rules) { state(); return withFunction(scenario(run, rules), new Scenario.Fn("state", List.of(), List.of("state"), "")); }

    @Test void aBlankTextToCompareWithDoesNotStart() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = ofState(call("pay"), state(Scenario.Compare.IS, "{{allowed}}")).withInputs(List.of(new Scenario.Input("allowed", "", "")));
        assertTrue(planner().estimate(scenario, setup(scenario)).problems().contains("Fill in allowed: a rule compares with it"));
    }

    @Test void aTextThatWasThereBeforeIsNotBlamedOnTheCase() {
        flow("pay", step("Submit", "POST")); int[] reads = {0};
        Scenario scenario = ofState(call("pay"), state(Scenario.Compare.IS_NOT, "CANCELLED"));
        run(scenario, setup(scenario), (step, who, values) -> { values.put("state", "CANCELLED\n"); return step.equals("Submit") ? 403 : 200; });
        is(NO_ANSWER, "Whole scenario", "it was already “CANCELLED”");
        rows.clear();
        flow("reset", step("Reset", "POST")); int[] submits = {0}; boolean[] reset = {false};
        Scenario twice = scenario.withRun(List.of(Scenario.Block.vary("n", "1,2", List.of(Scenario.Block.call("pay", null, Map.of())))));
        run(twice, setup(twice).withBefore("reset"), (step, who, values) -> {
            values.put("state", submits[0] == 2 ? "CANCELLED" : "NEW");
            if (step.equals("Reset")) reset[0] = true;
            if (step.equals("Submit")) { submits[0]++; reset[0] = false; return 403; }
            return step.equals("State") && reset[0] && submits[0] == 1 ? 500 : 200; // the look before the second case
        });
        is(NO_ANSWER, "n = 2", "could not be read");
    }

    @Test void anAcceptedCaseWhereNothingEverMovedIsNoOkForATextEither() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = ofState(call("pay"), state(Scenario.Compare.IS_NOT, "PAID"));
        run(scenario, setup(scenario), (step, who, values) -> { values.put("state", "NEW"); return 200; });
        is(NO_ANSWER, "Whole scenario", "no value has changed in any accepted case so far");
    }

    @Test void everyValueIsWaitedForNotOnlyTheFirst() {
        late = 1000; flow("pay", step("Submit", "POST")); long[] paid = {0};
        Scenario scenario = ofState(call("pay"), money(Scenario.Compare.AT_LEAST, "-10"), state(Scenario.Compare.IS, "NEW, PAID"));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Submit")) paid[0] = System.nanoTime();
            values.put("state", paid[0] != 0 && System.nanoTime() - paid[0] > 400_000_000L ? "PAID" : "NEW");
            return take(step, values);
        });
        ScenarioResult row = row("Whole scenario");
        assertEquals("PAID", row.values().get(1).after(), row.toString());
        assertTrue(row.reasons().toString().contains("every later case waits"), row.reasons().toString());
    }

    @Test void moneyThatReachesTwoPeopleAtDifferentTimesIsLookedAtTwice() {
        late = 1000; flow("pay", step("Submit", "POST")); int[] submits = {0}; long[] at = {0};
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1,2", List.of(Scenario.Block.call("pay", null, Map.of())))), both("")).withInputs(List.of(new Scenario.Input("rate", "1", "")));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Submit")) { submits[0]++; at[0] = System.nanoTime(); return 200; }
            boolean slow = submits[0] == 2 && System.nanoTime() - at[0] < 300_000_000L; // half of my debit comes later
            values.put("money", "" + (who.equals("alice") ? 1000 - 100 * submits[0] + (slow ? 50 : 0) : 100 * submits[0]));
            return 200;
        });
        assertEquals(OK, row("n = 1").verdict(), rows.toString());
        is(OK, "n = 2", "still moving after the first look");
    }

    @Test void onlyOneSideMovedIsNoProofAgainstTheNormalRunEither() {
        flow("pay", step("Submit", "POST"), step("Close", "POST")); int[] submits = {0}, alice = {1000}, bob = {0};
        Scenario.Rule normal = new Scenario.Rule(List.of(new Scenario.Term("balance", "money", ""), new Scenario.Term("balance", "money", "", Scenario.Who.OTHER)), null, null, null, Scenario.Compare.AT_MOST, "normal", null, null, "");
        Scenario scenario = scenario(change(Scenario.Change.REPEAT), normal);
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Balance")) values.put("money", "" + (who.equals("alice") ? alice[0] : bob[0]));
            if (step.equals("Submit")) { bob[0] += 20; if (++submits[0] == 1) alice[0] -= 20; }
            return 200;
        });
        is(CHECK, "Repeat 1 Submit", "Only the other person's value moved");
    }

    @Test void aCallThatMustBeRefusedButWasNeverMadeIsNoOk() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(List.of(Scenario.Block.call("pay", null, Map.of()), Scenario.Block.call("approve", null, Map.of("id", "{{pay.id}}")).withAllow("0")), money(Scenario.Compare.AT_MOST, "0"));
        scenario = scenario.withFunctions(List.of(scenario.functions().get(0), new Scenario.Fn("approve", List.of("id"), List.of(), ""), scenario.functions().get(2)));
        planner(); functions.put("approve", new ProjectFunction("approve", "approve", "approve", Map.of("id", ProjectFunction.Slot.variable("id")), Map.of()));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? 403 : 200);
        is(NO_ANSWER, "Whole scenario", "approve was not called");
    }

    @Test void theNormalRunMayBreakARuleOnRefusalsWithoutExcusingOthers() {
        bank(); boolean[] normal = {true};
        Scenario scenario = ofState(change(Scenario.Change.REPEAT), when(state(Scenario.Compare.IS_NOT, "PAID"), Scenario.When.REFUSED)); String[] state = {"NEW"};
        run(scenario, setup(scenario).withSkippedCells(List.of("REPEAT:Order", "REPEAT:Approve")), (step, who, values) -> {
            if (step.equals("Submit") && normal[0]) { normal[0] = false; state[0] = "PAID1"; values.put("id", "7"); return 200; }
            if (step.equals("Submit")) { state[0] = "PAID"; return 403; }
            values.put("state", state[0]);
            return take(step, values);
        });
        assertEquals(PROVEN, rows.getLast().verdict(), rows.toString());
    }

    @Test void theUnchangedFlowMayHoldACallThatMustBeRefused() {
        bank();
        List<Scenario.Block> blocks = new ArrayList<>(change(Scenario.Change.REPEAT)); blocks.add(Scenario.Block.call("approve", Scenario.Who.OTHER, Map.of()).withAllow("0"));
        Scenario scenario = scenario(blocks, money(Scenario.Compare.AT_LEAST, "normal")); flow("approve", step("Approve by Bob", "POST"));
        run(scenario, setup(scenario), (step, who, values) -> who.equals("bob") && !step.equals("Balance") ? 403 : take(step, values));
        is(OK, "Normal run", "The unchanged flow works");
        assertEquals(4, rows.size());
        rows.clear();
        run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        is(PROVEN, "Normal run", "Approve by Bob as other was accepted (200), and it must be refused");
    }

    @Test void whatWasProvedBeforeTheLimitIsKept() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(List.of(Scenario.Block.repeat("3", List.of(Scenario.Block.call("pay", null, Map.of()).withAllow("0")))), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario).withMaxDeciding(1), (step, who, values) -> take(step, values));
        is(PROVEN, "Whole scenario", "1 Submit was accepted (200), and it must be refused");
        is(PROVEN, "Whole scenario", "The limit for Submit was reached");
    }

    @Test void theLimitAlsoCountsWhatRunsAroundACaseAndAfterASignIn() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_LEAST, "-10"));
        assertEquals(Map.of("Submit", 3L), planner().estimate(scenario, setup(scenario).withBefore("pay")).deciding(), "before the values, before the case, in the case");
        run(scenario, setup(scenario).withBefore("pay").withMaxDeciding(2), (step, who, values) -> take(step, values));
        assertEquals(2, sent.size(), sent.toString());
        sent.clear(); rows.clear(); renew = who -> "";
        answers = (who, record) -> record.responseStatusCode() == 401 ? new Answer(Answer.Meaning.SESSION_LOST, "401", "", true) : Answer.byStatus(record.responseStatusCode());
        run(scenario, setup(scenario).withMaxDeciding(1), (step, who, values) -> step.equals("Submit") ? 401 : take(step, values));
        assertEquals(1, sent.size());
        is(NO_ANSWER, "Whole scenario", "The limit for Submit was reached in the middle of this case, after 1 request");
    }

    @Test void theEstimateFollowsTheTriedValuesAndTheRepeats() {
        flow("pay", step("Submit", "POST")); Scenario.Block pay = Scenario.Block.call("pay", null, Map.of());
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1,5,10", List.of(Scenario.Block.repeat("{{n}}", List.of(pay))))), money(Scenario.Compare.AT_LEAST, "0"));
        assertEquals(Map.of("Submit", 22L), planner().estimate(scenario, setup(scenario)).deciding());
        run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        assertEquals(16, sent.size());
        Scenario nested = scenario(List.of(Scenario.Block.vary("a", "3,4", List.of(Scenario.Block.vary("b", "1..{{a}}", List.of(pay))))), money(Scenario.Compare.AT_LEAST, "0"));
        assertEquals(7, planner().estimate(nested, setup(nested)).cases());
        sent.clear();
        Scenario repeated = scenario(List.of(Scenario.Block.repeat("3", change(Scenario.Change.REPEAT))), money(Scenario.Compare.AT_LEAST, "normal"));
        assertEquals(Map.of("Submit", 12L), planner().estimate(repeated, setup(repeated)).deciding(), "with one more normal run, which only refusals ask for");
        run(repeated, setup(repeated), (step, who, values) -> take(step, values));
        assertEquals(9, sent.size());
        assertEquals(Set.of(), planner().estimate(repeated, setup(repeated)).again());
    }

    @Test void aFlowThatRepeatsItselfKeepsItsLimitAndTheEstimateSaysOrMore() {
        var retry = new dev.nquangit.corestra.flow.control.StepConditionActionRule("r", "r", true, dev.nquangit.corestra.flow.control.ConditionMatchPolicy.ALL, List.of(),
                List.of(new dev.nquangit.corestra.flow.control.StepAction("a", "a", true, dev.nquangit.corestra.flow.control.StepActionType.RETRY_CURRENT_STEP, Map.of())));
        flow("pay", step("Order", "POST"), step("Submit", "POST").withConditionActionRules(List.of(retry)));
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_LEAST, "-10"));
        assertEquals(Set.of("Submit"), planner().estimate(scenario, setup(scenario)).again());
        assertEquals(List.of(), planner().estimate(scenario, setup(scenario)).problems());
        assertEquals(List.of(), planner().estimate(scenario, setup(scenario).withMaxDeciding(1)).problems());
        flow("pay", step("Order", "POST").withConditionActionRules(List.of(retry)), step("Submit", "POST"));
        assertEquals(List.of(), planner().estimate(scenario, setup(scenario).withMaxDeciding(1)).problems());
    }

    @Test void idsAreComparedOnlyWhenEveryCallGaveOne() {
        flow("pay", step("Submit", "POST")); int[] calls = {0};
        Scenario scenario = scenario(List.of(Scenario.Block.repeat("3", List.of(Scenario.Block.call("pay", null, Map.of()).withAllow("1")))), money(Scenario.Compare.AT_LEAST, "-30"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Submit") && ++calls[0] == 1) values.put("id", "A1"); return take2(step); });
        is(CHECK, "Whole scenario", "3 of 3 calls of pay were accepted, at most 1 may be");
        assertFalse(row("Whole scenario").reasons().toString().contains("same id"), rows.toString());
    }
    private int take2(String step) { if (step.equals("Submit")) money[0] -= 10; return 200; }

    @Test void aGainThatWasAllowedButDidNotComeIsNoLoss() {
        flow("pay", step("Submit", "POST")); int[] alice = {100}, bob = {0};
        Scenario.Rule rule = new Scenario.Rule(both("").value(), null, null, null, Scenario.Compare.AT_MOST, "100", null, null, "");
        Scenario scenario = scenario(call("pay"), rule).withInputs(List.of(new Scenario.Input("rate", "1", "")));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", "" + (who.equals("alice") ? alice[0] : bob[0])); else { alice[0] -= 50; bob[0] += 50; } return 200; });
        assertEquals(OK, row("Whole scenario").verdict(), rows.toString());
    }

    @Test void aFieldOnlyARuleMakesIsLeftOutAndAPathIsSaidToBeEmpty() {
        FlowStep order = gives(step("Order", "GET"), "id");
        FlowStep submit = new FlowStep("Submit", "Submit", true, "", new StoredRequestTemplate("POST", "https", "bank.test", 443, "/x/{{id}}", List.of("Content-Type: application/json"), "{\"a\":1}"), List.of(),
                List.of(new InjectRule("i", "i", true, InjectRule.Target.REQUEST_JSON_PATH, "t", InjectRule.ValueSourceType.VARIABLE, "id", "", InjectRule.WriteStrategy.OVERWRITE, List.of())), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
        FlowStep left = LostValue.send(List.of(order, submit), 0, Set.of("id"), false).get(1);
        assertEquals(List.of(), left.injectRules());
        assertEquals("{\"a\":1}", left.requestTemplate().body());
        assertTrue(LostValue.partly(List.of(order, submit), 0, Set.of("id")), "the path can only be empty");
        assertFalse(LostValue.partly(List.of(order, submit.withRequestTemplate(step("Submit", "POST").requestTemplate())), 0, Set.of("id")));
    }

    @Test void aRuleKeepsItsMeasureWhileItComparesTexts() {
        Scenario.Rule text = new Scenario.Rule(List.of(new Scenario.Term("balance", "money", "")), null, null, Scenario.Measure.CHANGE, Scenario.Compare.IS, "PAID", null, null);
        assertFalse(text.changes());
        assertTrue(new Scenario.Rule(text.value(), null, null, text.measure(), Scenario.Compare.AT_MOST, "0", null, null).changes());
    }

    @Test void theReportSaysWhoWhenAndHowToRepeat() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(List.of(Scenario.Block.call("pay", Scenario.Who.OTHER, Map.of()), Scenario.Block.call("pay", null, Map.of())), money(Scenario.Compare.AT_LEAST, "0"));
        var summary = run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        String report = ScenarioReport.run("S", "", summary, rows);
        assertTrue(report.contains("as other (Name of bob)") && report.contains("as me (Name of alice)"), report);
        assertTrue(report.contains("1970-01-01") && report.contains(", 0 ms"), report);
        assertTrue(report.contains("**How to repeat**") && report.contains("Sign in as me (Name of alice) and as other (Name of bob)"), report);
    }

    @Test void theNewPartsAreKeptInTheFileAndOldFilesStayAsTheyWere() throws Exception {
        Scenario old = withFunction(scenario(call("pay"), money(Scenario.Compare.AT_MOST, "0")), new Scenario.Fn("state", List.of(), List.of("state"), ""));
        String before = ScenarioFolder.write(old);
        for (String word : List.of("allow", "fee")) assertFalse(before.contains(word), before);
        Scenario now = old.withRun(List.of(Scenario.Block.call("pay", null, Map.of()).withAllow("0"))).withRules(List.of(both("{{pay.id}}"), state(Scenario.Compare.IS_NOT, "COMPLETED")));
        assertEquals(now, ScenarioFolder.read(ScenarioFolder.write(now)));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        assertEquals(7, json.readValue(json.writeValueAsString(ScenarioSetup.empty().withMaxDeciding(7).withLimits(9, 9).withBefore("x")), ScenarioSetup.class).maxDeciding());
        assertEquals(0, json.readValue("{\"me\":\"a\"}", ScenarioSetup.class).maxDeciding());
    }

    // --- bundled scenarios tried on a flow, without a rule

    private void ask(String template, Server server) {
        rows.clear(); sent.clear();
        Scenario scenario = FlowFitTest.bundled(template);
        var fit = new FlowFit(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), List.of(functions.get("pay")), List.of(), true).fit(scenario, flows.get("pay"));
        assertEquals(List.of(), fit.functions());
        run(scenario, fit.setup().withPeople("alice", "bob"), server);
    }

    @Test void callsAtOnceAreOkOnlyWhenOneOfThemWorked() {
        bank(); int[] submits = {0};
        ask("same-time", (step, who, values) -> take(step, values));
        is(CHECK, "Whole scenario", "10 of 10 calls of action were accepted, at most 1 may be");
        assertEquals(12, sent.size(), sent.toString()); // one order, approved once, submitted 10 times
        ask("same-time", (step, who, values) -> step.equals("Submit") && ++submits[0] > 1 ? 409 : take(step, values));
        is(OK, "Whole scenario", "1 of 10 calls of action was accepted, at most 1 may be");
        ask("same-time", (step, who, values) -> step.equals("Submit") ? 409 : take(step, values));
        is(NO_ANSWER, "Whole scenario", "All 10 calls were refused");
        ask("same-time", (step, who, values) -> step.equals("Submit") ? 302 : take(step, values));
        assertEquals(NO_ANSWER, row("Whole scenario").verdict());
        assertFalse(row("Whole scenario").reasons().toString().contains("were refused"), row("Whole scenario").toString());
    }

    /** "OK" beside a rule nobody checked would be read as checked. */
    @Test void rulesThatWereLeftOutAreSaid() {
        bank();
        Scenario scenario = FlowFitTest.bundled("same-time");
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("pay", Map.of())));
        var summary = run(scenario, setup, (step, who, values) -> take(step, values));
        assertEquals(ScenarioRunner.End.DONE, summary.end());
        assertTrue(summary.partly() && !summary.doubtful(), summary.toString());
        assertTrue(summary.warnings().getFirst().startsWith("Not checked: the rules that read balance"), summary.toString());
    }

    @Test void aUsedValueThatWorksAgainIsForAPersonToJudge() {
        bank(); Set<String> used = new HashSet<>(); int[] orders = {0};
        Server careful = (step, who, values) -> {
            if (step.equals("Order")) values.put("id", "" + ++orders[0]);
            return step.equals("Submit") && !used.add(values.get("id")) ? 409 : 200;
        };
        ask("used-value-again", careful);
        is(OK, "Repeat 3 Submit", "The second Submit was refused with 409");
        ask("used-value-again", (step, who, values) -> take(step, values));
        is(CHECK, "Repeat 3 Submit", "Submit was accepted twice");
    }

    /** The step that decides gave the borrowed value, so only what follows can show whether that value still works. */
    @Test void aBorrowedValueIsJudgedByWhatFollowsWhenItReplacesTheStepThatDecides() {
        flow("pay", gives(step("Order", "POST"), "id"), needs(step("Receipt", "GET"), "id"));
        Scenario scenario = scenario(change(Scenario.Change.BORROW));
        String label = "Skip 1 Order, borrow id";
        run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        is(CHECK, label, "The flow went on (2 Receipt answered 200) with a value from an earlier run in place of Order");
        rows.clear(); int[] receipts = {0};
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Receipt") && ++receipts[0] > 1 ? 403 : take(step, values));
        is(OK, label, "The value from an earlier run was refused: 2 Receipt answered 403");
        rows.clear(); receipts[0] = 0;
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Receipt") && ++receipts[0] > 1 ? 302 : take(step, values));
        is(NO_ANSWER, label, "Nothing shows whether the value from an earlier run still works");
    }

    @Test void aLimitOnOneSingleCallJudgesNothingAndSoStillNeedsARule() {
        Scenario.Block once = Scenario.Block.call("pay", null, Map.of()).withAllow("1");
        assertFalse(ScenarioPlanner.judgedWithoutRule(scenario(List.of(once))));
        assertTrue(ScenarioPlanner.judgedWithoutRule(scenario(List.of(Scenario.Block.repeat("3", List.of(once))))));
        assertTrue(ScenarioPlanner.judgedWithoutRule(scenario(List.of(once.withAllow("0")))));
        bank();
        Scenario repeated = scenario(List.of(Scenario.Block.repeat("5", List.of(once))));
        run(repeated, setup(repeated), (step, who, values) -> step.equals("Submit") ? 403 : take(step, values));
        is(NO_ANSWER, "Whole scenario", "All 5 calls were refused");
    }

    @Test void preparingOnceIsCountedOnlyWhereItHappens() {
        bank();
        Scenario scenario = scenario(List.of(Scenario.Block.orders("1", List.of(Scenario.Block.call("approve", null, Map.of()), Scenario.Block.repeat("10", call("pay")).withTogether(true).withPrepareOnce(true)))), money(Scenario.Compare.AT_LEAST, "-1000"));
        var summary = run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        long estimate = new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))).estimate(scenario, setup(scenario)).requests();
        assertTrue(estimate >= sent.size() && estimate <= sent.size() + 6, estimate + " for " + sent + " " + summary); // the rest reads the balance
    }

    @Test void anotherPersonIsAskedWithoutAnyRuleOfTheUsers() {
        bank();
        ask("swap-people", (step, who, values) -> step.equals("Submit") && who.equals("bob") ? 403 : take(step, values));
        is(OK, "3 Submit as other person", "other was refused with 403");
        is(CHECK, "2 Approve as other person", "other got 200 on 2 Approve");
    }

    // --- found by the second review before v0.63.0 ---

    private static String german(long value) { return String.format(java.util.Locale.GERMANY, "%,d", value); }

    @Test void aLetterOfAnotherWordIsNoCurrency() {
        flow("pay", step("Submit", "POST")); int[] used = {950};
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_MOST, "1"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", "Đã dùng " + new java.math.BigDecimal(used[0]).movePointLeft(3).toPlainString() + " GB"); else used[0] += 300; return 200; });
        is(OK, "Whole scenario", "changed by +0.3");
    }

    @Test void aLimitIsReadAsTheMoneyIs() {
        flow("pay", step("Submit", "POST"));
        for (String unit : List.of(" đ", "")) {
            long[] value = {1_950_000}; rows.clear();
            Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_LEAST, "-100.000"));
            run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", german(value[0]) + unit); else value[0] -= 100_000; return 200; });
            is(OK, "Whole scenario", "changed by -100000 (limit: at least -100000)");
        }
    }

    @Test void theNormalRunIsMeasuredAgainOnceItsDotsAreUnderstood() {
        flow("pay", step("View", "GET"), step("Submit", "POST")); long[] value = {850_000};
        Scenario scenario = scenario(change(Scenario.Change.SKIP), money(Scenario.Compare.AT_MOST, "normal"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", german(value[0])); else if (step.equals("Submit")) value[0] += 100_000; return 200; });
        is(OK, "Skip 1 View", "changed by +100000 (normal run: 100000)");
    }

    @Test void aBareNumberFarBelowTheLimitGivesNoVerdict() {
        flow("pay", step("Submit", "POST")); long[] value = {950_000};
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_LEAST, "-100000"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", german(value[0])); else value[0] -= 500_000; return 200; });
        is(NO_ANSWER, "Whole scenario", "If the dot groups thousands here");
    }

    @Test void aDotOnceSeenAsADecimalPointStaysOne() {
        flow("pay", step("Submit", "POST")); int[] value = {950};
        Scenario scenario = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_MOST, "normal"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", new java.math.BigDecimal(value[0]).movePointLeft(3).toPlainString() + " BTC"); else value[0] += 100; return 200; });
        is(CHECK, "Repeat 1 Submit", "counted more than once");
    }

    @Test void aLateChangeIsNotBlamedOnALaterCase() {
        flow("pay", step("Submit", "POST")); late = 2_000; int[] n = {0}; List<Long> due = new ArrayList<>();
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2, 3, 4, 5", call("pay"))), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Balance")) { due.replaceAll(left -> left - 1); due.removeIf(left -> { if (left > 0) return false; money[0] -= 10; return true; }); return 200; }
            switch (++n[0]) { case 2 -> { } case 3 -> due.add(5L); case 4 -> { return 403; } default -> money[0] -= 10; }
            return 200;
        });
        is(CHECK, "n = 5", "An earlier case, “n = 3”, was accepted without moving a value");
    }

    @Test void aLostSessionIsRenewedForTheNextCaseWhenNothingMayBeSentAgain() {
        flow("pay", step("Page", "GET"), step("Submit", "POST"));
        for (int without : List.of(500, 302, 429)) {
            rows.clear(); renewed.clear(); boolean[] dead = {false}; int[] submits = {0}; renew = who -> { dead[0] = false; return ""; };
            Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2, 3", call("pay"))), money(Scenario.Compare.AT_LEAST, "-10"));
            run(scenario, setup(scenario), (step, who, values) -> {
                if (step.equals("Balance")) return 200;
                if (step.equals("Page") && submits[0] == 1) { submits[0]++; dead[0] = true; }
                if (dead[0]) return step.equals("Page") ? 401 : without;
                if (step.equals("Submit")) submits[0]++;
                return take(step, values);
            });
            is(NO_ANSWER, "n = 2", "The session of me was lost at 1 Page (it answered 401");
            is(OK, "n = 3", "changed by -10"); assertEquals(List.of("alice"), renewed);
        }
    }

    @Test void aSessionThatStaysLostIsRenewedOnceOnly() {
        flow("pay", step("Page", "GET"), step("Submit", "POST")); renew = who -> "";
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2, 3, 4", call("pay"))), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Page") ? 401 : step.equals("Submit") ? 500 : 200);
        assertEquals(List.of("alice"), renewed);
        is(NO_ANSWER, "n = 4", "signing in again did not help: signing in again worked, but the answer stayed the same");
    }

    @Test void aRepeatRefusedOverAUsedTokenProvesNothing() {
        bank(); int[] submits = {0};
        Scenario scenario = scenario(change(Scenario.Change.REPEAT), money(Scenario.Compare.AT_LEAST, "normal"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Order")) submits[0] = 0; boolean again = step.equals("Submit") && ++submits[0] > 1; csrf = again ? usedToken() : ""; return again ? 403 : take(step, values); });
        is(NO_ANSWER, "Repeat 3 Submit", "its CSRF token had already been sent once");
    }

    @Test void eachBurstIsJudgedOnItsOwn() {
        flow("pay", step("Submit", "POST")); flow("approve", step("Approve", "POST")); var paid = new java.util.concurrent.atomic.AtomicInteger();
        Scenario scenario = scenario(List.of(Scenario.Block.repeat("5", call("pay")).withTogether(true), Scenario.Block.repeat("5", call("approve")).withTogether(true)), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Approve") ? 403 : step.equals("Submit") ? paid.incrementAndGet() == 1 ? take(step, values) : 409 : 200);
        is(NO_ANSWER, "Whole scenario", "All 5 calls of approve at once were refused");
    }

    @Test void aLongTextOfGroupsIsReadAtOnce() {
        flow("pay", step("Submit", "POST")); String text = "123.".repeat(200_000);
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_LEAST, "-10"));
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", text); return 200; }));
    }

    // --- found by the third review before v0.63.0

    /** The server of {@link #aLateChange}: each Submit takes what {@code takes} says, or 10 only after {@code by} ms for the one that is late. */
    private Server slowBooks(int lateOne, long by, java.util.function.IntUnaryOperator takes) {
        int[] n = {0}; long[] due = {0};
        return (step, who, values) -> {
            if (due[0] != 0 && System.nanoTime() >= due[0]) { due[0] = 0; money[0] -= 10; }
            if (!step.equals("Submit")) return 200;
            if (++n[0] == lateOne) due[0] = System.nanoTime() + by * 1_000_000; else money[0] -= takes.applyAsInt(n[0]);
            return 200;
        };
    }

    @Test void aLateChangeDoesNotBecomePartOfTheNextNormalRun() {
        flow("pay", step("Submit", "POST")); late = 500; money[0] = 1000;
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2, 3", change(Scenario.Change.REPEAT))), money(Scenario.Compare.AT_LEAST, "normal"));
        run(scenario, setup(scenario), slowBooks(5, 100, n -> n == 2 || n == 3 || n == 6 ? 0 : 10)); // the repeat of n = 2 books late, the repeat of n = 3 pays twice
        assertEquals("changed by -10", ScenarioRunner.changed(scenario.rules().getFirst(), new java.math.BigDecimal(row("n = 3, Normal run").values().getFirst().after()).subtract(new java.math.BigDecimal(row("n = 3, Normal run").values().getFirst().before()))));
        is(CHECK, "n = 3, Repeat 1 Submit", "changed by -20 (normal run: -10)");
    }

    @Test void aValueThatDidNotMoveIsWatchedBeforeItIsProof() {
        flow("pay", step("Submit", "POST")); late = 500; money[0] = 1000;
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2", change(Scenario.Change.REPEAT))), money(Scenario.Compare.AT_MOST, "normal"));
        run(scenario, setup(scenario), slowBooks(5, 100, n -> n == 2 || n == 3 || n == 6 ? 0 : 10));
        is(OK, "n = 2, Repeat 1 Submit", "changed by -10 (normal run: -10)");
    }

    @Test void everyCaseWhoseChangeMayStillComeIsNamed() {
        flow("pay", step("Submit", "POST")); late = 8_000; money[0] = 1000;
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2, 3, 4, 5", call("pay"))), money(Scenario.Compare.AT_LEAST, "-10"));
        late = 1_500; run(scenario, setup(scenario), slowBooks(0, 0, n -> n == 5 ? 20 : n == 1 ? 10 : 0));
        is(CHECK, "n = 5", "An earlier case, “n = 3” or “n = 4”, was accepted without moving a value");
    }

    @Test void aBareNumberBesideOneThatBothStylesWriteIsUnclear() {
        flow("pay", step("Submit", "POST"));
        for (long[] fromTo : new long[][] {{950_000, 0}, {950_000, 500}, {1_051, 751}}) for (Scenario.Rule rule : List.of(money(Scenario.Compare.AT_LEAST, "-100000"), money(Scenario.Compare.EXACTLY, "-950000"), money(Scenario.Compare.AT_MOST, "0"))) {
            rows.clear(); long[] vnd = {fromTo[0]}; Scenario scenario = scenario(call("pay"), rule);
            run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", german(vnd[0])); else vnd[0] = fromTo[1]; return 200; });
            is(NO_ANSWER, "Whole scenario", "its dot may group thousands or start the decimals");
        }
    }

    @Test void twoWalletsOfOneFunctionAreReadEachInItsOwnWay() {
        flow("pay", step("Submit", "POST")); flow("balance", step("Balance", "GET")); flow("approve", step("Approve", "POST")); long[] vnd = {1_050_000};
        functions.put("balance", new ProjectFunction("balance", "balance", "balance", Map.of("cur", ProjectFunction.Slot.variable("cur")), Map.of("money", ProjectFunction.Slot.variable("money"))));
        Function<String[], Scenario.Rule> rule = of -> new Scenario.Rule(List.of(new Scenario.Term("balance", "money", "")), Scenario.Who.ME, Map.of("cur", of[0]), Scenario.Measure.CHANGE, Scenario.Compare.AT_LEAST, of[1], Scenario.When.ALWAYS, null);
        Scenario scenario = new Scenario("scenario", 1, "s", "S", "", List.of(new Scenario.Fn("pay", List.of(), List.of("id"), ""), new Scenario.Fn("balance", List.of("cur"), List.of("money"), "")), List.of(), call("pay"),
                List.of(rule.apply(new String[] {"VND", "-100000"}), rule.apply(new String[] {"USD", "0"})));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", values.get("cur").equals("VND") ? german(vnd[0]) : "20.50"); else vnd[0] -= 100_000; return 200; });
        is(OK, "Whole scenario", "changed by -100000");
    }

    @Test void aLimitIsReadLikeMoneyWithDecimals() {
        flow("pay", step("Submit", "POST")); int[] btc = {950};
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_LEAST, "-{{pay.id}}"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", java.math.BigDecimal.valueOf(btc[0], 3).toPlainString() + " BTC"); else { values.put("id", "1.250 BTC"); btc[0] -= 1250; } return 200; });
        is(OK, "Whole scenario", "changed by -1.25 (limit: at least -1.25)");
    }

    @Test void anEndValueThatWasWrongBeforeProvesNothing() {
        flow("pay", step("Submit", "POST")); money[0] = -5;
        Scenario scenario = scenario(call("pay"), new Scenario.Rule(List.of(new Scenario.Term("balance", "money", "")), Scenario.Who.ME, null, Scenario.Measure.END, Scenario.Compare.AT_LEAST, "0", Scenario.When.ALWAYS, null));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? 403 : 200);
        is(NO_ANSWER, "Whole scenario", "it was already -5 before this case");
    }

    @Test void aChangeThatLosesTheSessionSignsInOncePerRun() {
        flow("pay", step("Start", "POST"), step("Page", "GET"), step("Submit", "POST")); boolean[] started = {false}; renew = who -> "";
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1..10", change(Scenario.Change.SKIP))), money(Scenario.Compare.AT_LEAST, "normal"));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Start")) started[0] = true;
            if (step.equals("Page")) return started[0] ? 200 : 401;
            if (step.equals("Submit")) { if (!started[0]) return 500; started[0] = false; money[0] -= 10; }
            return 200;
        });
        assertEquals(List.of("alice"), renewed);
        is(NO_ANSWER, "n = 10, Skip 1 Start", "signing in again was not tried: it did not help this change earlier in this run"); is(OK, "n = 10, Normal run", "The unchanged flow works");
    }

    @Test void theSameBurstTwiceIsTwoBursts() {
        flow("pay", step("Submit", "POST")); var submits = new java.util.concurrent.atomic.AtomicInteger();
        Scenario scenario = scenario(List.of(Scenario.Block.repeat("2", List.of(Scenario.Block.repeat("5", call("pay")).withTogether(true)))), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? submits.incrementAndGet() == 1 ? take(step, values) : 403 : 200);
        is(NO_ANSWER, "Whole scenario", "All 5 calls of pay at once were refused");
    }

    @Test void onlyAnAcceptedChangeShowsThatATokenWorksAgain() {
        flow("pay", step("Page", "GET"), step("Submit", "POST")); flow("approve", step("Approve", "POST")); csrf = usedToken();
        Scenario scenario = scenario(call("pay", "approve"), Scenario.Rule.refused(Scenario.Who.ME));
        Server server = (step, who, values) -> step.equals("Approve") ? 403 : 200;
        run(scenario, setup(scenario), server);
        refused("Whole scenario", "It was refused with 403 on 1 Approve"); // Submit was accepted with the same token
        rows.clear(); flow("pay", step("Page", "GET")); run(scenario, setup(scenario), server);
        is(NO_ANSWER, "Whole scenario", "its CSRF token had already been sent once"); // a read is accepted with any token
    }

    @Test void anotherWalletWithDecimalsSaysNothingAboutThisOne() {
        flow("pay", step("Submit", "POST")); flow("balance", step("Balance", "GET")); flow("approve", step("Approve", "POST"));
        functions.put("balance", new ProjectFunction("balance", "balance", "balance", Map.of("cur", ProjectFunction.Slot.variable("cur")), Map.of("money", ProjectFunction.Slot.variable("money"))));
        for (String usd : List.of("20.50", "1500")) for (var must : List.of(Scenario.Compare.AT_LEAST, Scenario.Compare.EXACTLY)) {
            rows.clear(); long[] vnd = {950_000};
            Function<String[], Scenario.Rule> rule = of -> new Scenario.Rule(List.of(new Scenario.Term("balance", "money", "")), Scenario.Who.ME, Map.of("cur", of[0]), Scenario.Measure.CHANGE, must, of[1], Scenario.When.ALWAYS, null);
            Scenario scenario = new Scenario("scenario", 1, "s", "S", "", List.of(new Scenario.Fn("pay", List.of(), List.of("id"), ""), new Scenario.Fn("balance", List.of("cur"), List.of("money"), "")), List.of(), call("pay"),
                    List.of(rule.apply(new String[] {"VND", "-100000"}), rule.apply(new String[] {"USD", "0"})));
            run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", values.get("cur").equals("VND") ? german(vnd[0]) : usd); else vnd[0] -= 200_000; return 200; });
            is(NO_ANSWER, "Whole scenario", "but the limit is -100000");
        }
    }

    @Test void theLimitOfAnAnswerIsComparedWithItsScaleToo() {
        flow("pay", step("Submit", "POST")); long[] vnd = {950_000};
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_LEAST, "-{{pay.id}}"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", german(vnd[0])); else { values.put("id", "100000"); vnd[0] -= 200_000; } return 200; });
        is(NO_ANSWER, "Whole scenario", "but the limit is -100000");
    }

    @Test void aLimitWithDecimalsSaysThatTheValueHasThemToo() {
        flow("pay", step("Submit", "POST")); String[] token = {"1.125"};
        Server spends = (step, who, values) -> { if (step.equals("Balance")) values.put("money", token[0]); else token[0] = "0"; return 200; };
        Scenario unsure = scenario(call("pay"), money(Scenario.Compare.AT_LEAST, "-1"));
        run(unsure, setup(unsure), spends);
        is(NO_ANSWER, "Whole scenario", "write the limit with decimals too, such as -1.0");
        rows.clear(); token[0] = "1.125"; Scenario sure = scenario(call("pay"), money(Scenario.Compare.AT_LEAST, "-1.0"));
        run(sure, setup(sure), spends);
        is(PROVEN, "Whole scenario", "changed by -1.125 (limit: at least -1");
    }

    @Test void twoLateCasesAreBothRememberedUntilTheirTimeIsOver() {
        flow("pay", step("Submit", "POST")); late = 1_500; money[0] = 1000; int[] n = {0};
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1..6", call("pay"))), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Submit")) { int k = ++n[0]; money[0] -= k == 5 || k == 6 ? 20 : k == 1 ? 10 : 0; } return 200; }); // 3 books with 5, 4 with 6
        is(CHECK, "n = 5", "“n = 3” or “n = 4”"); is(CHECK, "n = 6", "“n = 3” or “n = 4”");
    }

    @Test void aValueThatCouldNotBeWatchedIsNoProof() {
        flow("pay", step("Submit", "POST")); late = 500; int[] submits = {0}, reads = {0};
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2, 3", call("pay"))), money(Scenario.Compare.AT_MOST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Submit")) { reads[0] = 0; if (++submits[0] == 1) money[0] -= 10; return 200; }
            return submits[0] == 3 && ++reads[0] > 1 ? 500 : 200;
        });
        is(PROVEN, "n = 2", "did not change"); is(CHECK, "n = 3", "It was not watched to the end (balance.money could not be read: the server answered 500");
    }

    @Test void aValueThatNeverMovedInTheRunIsNoProofAgainstAnAcceptedCall() {
        flow("pay", step("Submit", "POST")); Scenario scenario = scenario(call("pay"), money(Scenario.Compare.EXACTLY, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> 200);
        is(CHECK, "Whole scenario", "it may also be the wrong value");
    }

    @Test void aLateChangeOfTheLastCaseIsReported() {
        flow("pay", step("Submit", "POST")); late = 500; money[0] = 1000;
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2, 3", call("pay"))), money(Scenario.Compare.AT_LEAST, "-10"));
        var summary = run(scenario, setup(scenario), slowBooks(3, 300, n -> n == 1 ? 10 : 0));
        assertTrue(summary.warnings().stream().anyMatch(line -> line.contains("balance.money changed on its own after the last case had been judged: 990 → 980")), summary.toString());
        is(NO_ANSWER, "n = 3", "moved after this case had been judged");
    }

    /** Nothing had moved yet, so nothing but the wait at the end can show it. */
    @Test void aLateChangeIsNoOkForWhereAValueEnds() {
        flow("pay", step("Submit", "POST")); late = 500;
        Scenario.Rule change = money(Scenario.Compare.AT_LEAST, "0");
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2, 3", call("pay"))), new Scenario.Rule(change.value(), Scenario.Who.ME, null, Scenario.Measure.END, Scenario.Compare.AT_LEAST, "0", Scenario.When.ALWAYS, null));
        var summary = run(scenario, setup(scenario), slowBooks(3, 300, n -> 0));
        is(OK, "n = 1", "has not changed in any accepted case so far"); is(NO_ANSWER, "n = 3", "moved after this case had been judged");
        assertTrue(summary.warnings().stream().anyMatch(line -> line.contains("changed on its own")), summary.toString());
    }

    @Test void aCaseNamedAsTheCauseOfALaterFindingIsNotOk() {
        flow("pay", step("Submit", "POST")); late = 1500;
        Scenario.Rule change = money(Scenario.Compare.AT_LEAST, "0");
        Scenario.Rule end = new Scenario.Rule(change.value(), Scenario.Who.ME, null, Scenario.Measure.END, Scenario.Compare.AT_LEAST, "0", Scenario.When.ALWAYS, null);
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2, 2, 3", call("pay"))), end);
        int[] n = {0}; long[] due = {0};
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Submit") && ++n[0] == 2) due[0] = System.nanoTime() + 1;
            else if (step.equals("Submit") && n[0] == 4 && due[0] != 0) { due[0] = 0; money[0] -= 160; } // the second case books while the fourth runs
            return 200;
        });
        is(CHECK, "n = 3", "An earlier case, “n = 2”");
        assertEquals(List.of(OK, NO_ANSWER, NO_ANSWER), rows.stream().sorted(java.util.Comparator.comparing(ScenarioResult::number)).filter(row -> !row.label().equals("n = 3")).map(ScenarioResult::verdict).toList(), rows.toString());
    }

    @Test void aLateChangeIsNotBlamedOnTheNextCaseWhenNothingHasMovedYet() {
        flow("pay", step("Submit", "POST")); late = 1500;
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2, 3", call("pay"))), money(Scenario.Compare.AT_LEAST, "-50"));
        int[] n = {0};
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Submit") && ++n[0] == 3) money[0] -= 160; return 200; }); // booked by the second case
        is(CHECK, "n = 3", "An earlier case, “n = 2”");
    }

    @Test void aLateChangeInTheNextNormalRunIsSaid() {
        flow("pay", step("Submit", "POST")); late = 1500;
        Scenario.Rule change = money(Scenario.Compare.AT_LEAST, "0");
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2", change(Scenario.Change.REPEAT))), new Scenario.Rule(change.value(), Scenario.Who.ME, null, Scenario.Measure.END, Scenario.Compare.AT_LEAST, "0", Scenario.When.ALWAYS, null));
        int[] n = {0};
        var summary = run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Submit") && ++n[0] == 4) money[0] -= 10; return 200; }); // 1 normal, 2 repeated
        assertTrue(summary.warnings().stream().anyMatch(line -> line.contains("had been judged, so that row may be wrong")), summary.toString());
    }

    // --- a sign-in in the middle of a case

    private static Scenario.Block endsRefused(String name) { return Scenario.Block.call(name, null, Map.of()).withEndRefused(true); }
    private static Scenario.Block mustNot(Scenario.Block block) { return block.withAllow("0"); }
    /** Order is the page before, Logout ends the session, Submit takes 10; a new sign-in brings a new session. */
    private void logout() {
        flow("pay", step("Submit", "POST")); flow("approve", step("Logout", "POST"));
    }

    @Test void aSignInAfterALogoutIsNoProofThatTheOldSessionStillWorked() {
        logout(); boolean[] on = {true}; renew = who -> { on[0] = true; return ""; };
        Server good = (step, who, values) -> { if (!on[0] && !step.equals("Balance")) return 401; if (step.equals("Logout")) on[0] = false; return take(step, values); };
        Scenario scenario = scenario(List.of(call("pay").getFirst(), call("approve").getFirst(), mustNot(call("pay").getFirst())), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), good);
        ScenarioResult row = rows.getFirst();
        assertNotEquals(PROVEN, row.verdict(), row.toString());
        assertTrue(String.join(" | ", row.reasons()).contains("An ended session counts as refused"), row.reasons().toString());

        rows.clear(); renewed.clear(); on[0] = true; money[0] = 100;
        Scenario said = scenario(List.of(call("pay").getFirst(), call("approve").getFirst(), mustNot(endsRefused("pay"))), money(Scenario.Compare.AT_LEAST, "-10"));
        run(said, setup(said), good);
        assertEquals(OK, rows.getFirst().verdict(), rows.toString());
        assertEquals(List.of(), renewed, "a refusal is no reason to sign in");

        rows.clear(); on[0] = true; // a server that keeps the old session alive
        run(said, setup(said), (step, who, values) -> take(step, values));
        assertEquals(PROVEN, rows.getFirst().verdict(), rows.toString());
    }

    @Test void anEndedSessionIsOnlyARefusalWhenItWasSeenWorkingBefore() {
        logout(); renew = who -> "";
        Scenario scenario = scenario(List.of(mustNot(endsRefused("pay"))));
        run(scenario, setup(scenario), (step, who, values) -> 401);
        is(NO_ANSWER, "Whole scenario", "was not seen working before");
    }

    @Test void aRefusalAfterASignInMayComeFromTheNewSession() {
        flow("pay", step("Start", "POST"), step("Submit", "POST")); boolean[] started = {false}, dead = {false}; renew = who -> { started[0] = dead[0] = false; return ""; }; int[] n = {0};
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_MOST, "0"));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Balance")) return 200;
            if (step.equals("Start")) { started[0] = true; return 200; }
            if (n[0]++ == 0) return 401;
            return started[0] ? take(step, values) : 403;
        });
        is(NO_ANSWER, "Whole scenario", "the new session has not done what the old one did");
    }

    @Test void aSignInBeforeAnythingWorkedChangesNoVerdict() {
        flow("pay", step("Submit", "POST")); boolean[] on = {false}; renew = who -> { on[0] = true; return ""; };
        Scenario scenario = scenario(List.of(mustNot(call("pay").getFirst())));
        run(scenario, setup(scenario), (step, who, values) -> on[0] ? take(step, values) : 401);
        is(PROVEN, "Whole scenario", "it must be refused");
    }

    // --- the step that decides

    @Test void aLaterStepThatOnlyReportsDoesNotProveThatAnEarlierOneWasAccepted() {
        flow("pay", step("Submit", "POST"), step("Track", "POST"));
        Scenario scenario = scenario(List.of(mustNot(call("pay").getFirst())));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? 403 : 200);
        is(CHECK, "Whole scenario", "1 Submit was refused with 403");
        is(CHECK, "Whole scenario", "Step that decides");
        rows.clear();
        functions.put("pay", functions.get("pay").withDecides("Submit"));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? 403 : 200);
        refused("Whole scenario", "refused with 403 on 1 Submit");
        assertEquals(Map.of("Submit", 1L), planner().estimate(scenario, setup(scenario)).deciding());
        rows.clear();
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? 200 : 403);
        is(PROVEN, "Whole scenario", "1 Submit was accepted");
    }

    // --- different calls at once, and values the server fails on

    private Scenario twoWays(String allow, Scenario.Rule... rules) {
        flow("pay", gives(step("Order", "POST"), "id"), needs(step("Submit", "POST"), "id")); flow("approve", step("Withdraw", "POST"));
        return scenario(List.of(Scenario.Block.repeat("1", call("pay", "approve")).withTogether(true).withAllow(allow)), rules);
    }

    @Test void differentCallsAtOnceAreCountedTogether() {
        Scenario scenario = twoWays("1");
        run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        is(CHECK, "Whole scenario", "2 of 2 calls at once were accepted, at most 1 may be: 2 Submit, 1 Withdraw");
        assertEquals("Order/alice", sent.getFirst(), "what a call needs is done before anything is released");
        rows.clear(); boolean[] spent = {false};
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Order")) return take(step, values); if (spent[0]) return 409; spent[0] = true; return 200; });
        refused("Whole scenario", "1 of 2 calls at once was accepted, at most 1 may be");
        rows.clear();
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Order") ? take(step, values) : 409);
        is(NO_ANSWER, "Whole scenario", "All 2 calls were refused");
    }

    @Test void aValueJudgesDifferentCallsAtOnce() {
        Scenario scenario = twoWays(null, money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Withdraw")) money[0] -= 10; return take(step, values); });
        is(PROVEN, "Whole scenario", "changed by -20");
        rows.clear();
        run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        is(OK, "Whole scenario", "changed by -10"); // two different requests may both be right
    }

    @Test void everyCallAtOnceKeepsItsPersonAndASignInIsForAllOfThem() {
        renew = who -> ""; Scenario first = twoWays("1"); Scenario scenario = first.withRun(List.of(Scenario.Block.repeat("2", List.of(call("pay").getFirst(), Scenario.Block.call("approve", Scenario.Who.OTHER, Map.of()))).withTogether(true).withAllow("1")));
        int[] lost = {4};
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Order")) return take(step, values); synchronized (lost) { return lost[0]-- > 0 ? 401 : 200; } });
        assertEquals(Set.of("alice", "bob"), Set.copyOf(renewed));
        assertEquals(4, sent.stream().filter("Withdraw/bob"::equals).count());
        assertEquals(4, sent.stream().filter("Submit/alice"::equals).count());
        is(CHECK, "Whole scenario", "4 of 4 calls at once were accepted");
        renewed.clear(); sent.clear(); rows.clear();
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Order") ? take(step, values) : who.equals("bob") ? 401 : 200);
        assertEquals(2, sent.stream().filter("Submit/alice"::equals).count(), "what was accepted once is never sent again");
        is(CHECK, "Whole scenario", "2 of 4 calls at once were accepted, at most 1 may be");
    }

    @Test void aServerErrorOnATriedValueIsShownNotDropped() {
        bank();
        Scenario.Fn pay = new Scenario.Fn("pay", List.of("id"), List.of(), "");
        functions.put("pay", new ProjectFunction("pay", "pay", functions.get("pay").flowId(), Map.of("id", ProjectFunction.Slot.variable("n")), Map.of()));
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, null", List.of(Scenario.Block.call("pay", null, Map.of("id", "{{n}}")).withAllow("0"))))).withFunctions(List.of(pay));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? "null".equals(values.get("n")) ? 500 : 400 : take(step, values));
        refused("n = 1", "refused with 400");
        is(CHECK, "n = null", "answered 500 with n = null: the server did not handle this value");
        rows.clear();
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? 503 : take(step, values));
        is(NO_ANSWER, "n = null", "503"); // the server is down, whatever was sent
    }

    @Test void theChosenStepIsTheOneSentAtOnce() {
        flow("pay", step("Submit", "POST"), step("Track", "POST")); functions.put("pay", functions.get("pay").withDecides("Submit"));
        Scenario scenario = burst(money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        is(PROVEN, "Whole scenario", "changed by -50");
        assertEquals(Collections.nCopies(5, "Submit/alice"), sent.subList(0, 5));
    }

    @Test void aChosenStepThatIsGoneIsSaid() {
        bank(); functions.put("pay", functions.get("pay").withDecides("gone"));
        Scenario scenario = scenario(List.of(mustNot(call("pay").getFirst())));
        assertTrue(planner().estimate(scenario, setup(scenario)).problems().stream().anyMatch(line -> line.contains("Step that decides")), planner().estimate(scenario, setup(scenario)).problems().toString());
    }

    /** A flow "pay" of one POST that takes {@code value}, called once for each of {@code values}. */
    private Scenario eachValue(String values, Scenario.Block call) {
        flow("pay", step("Submit", "POST")); functions.put("pay", new ProjectFunction("pay", "pay", "pay", Map.of("value", ProjectFunction.Slot.variable("value")), Map.of()));
        return scenario(List.of(Scenario.Block.vary("n", values, List.of(call)))).withFunctions(List.of(new Scenario.Fn("pay", List.of("value"), List.of(), ""), new Scenario.Fn("approve", List.of(), List.of(), "")));
    }
    private static Scenario.Block pay(String value) { return Scenario.Block.call("pay", null, Map.of("value", value)); }
    private static Scenario.Block together(String times, Scenario.Block... calls) { return Scenario.Block.repeat(times, List.of(calls)).withTogether(true); }
    private static Scenario.Block other(String name) { return Scenario.Block.call(name, Scenario.Who.OTHER, Map.of()); }

    @Test void aServerErrorOnATriedValueIsShownHoweverItIsWrittenAndAlsoAtOnce() {
        for (Scenario.Block call : List.of(pay("{{ n }}").withAllow("0"), together("2", pay("{{n}}")).withAllow("0"))) {
            rows.clear(); Scenario scenario = eachValue("null", call);
            run(scenario, setup(scenario), (step, who, values) -> 500);
            is(CHECK, "n = null", "answered 500 with n = null: the server did not handle this value");
        }
    }

    @Test void aLongValueHasANameOfItsOwn() {
        String one = "eyJhbGciOiJIUzI1NiJ9." + "a1".repeat(30) + ".same-end-of-both", two = one.replaceFirst("a1a1", "a1b1");
        List<String> labels = List.of(ScenarioRunner.shown(Map.of("n", one), "n"), ScenarioRunner.shown(Map.of("n", two), "n"));
        assertNotEquals(labels.getFirst(), labels.getLast(), "a verdict chosen for one must not hit the other");
        assertEquals("AAAAAAAAAAAAAAAAAAAA… (100 characters)", ScenarioRunner.shown(Map.of("n", "A".repeat(100)), "n"));
    }

    @Test void aRefusalOfAStepBeforeTheBurstMakesAnAcceptedReportAHint() {
        flow("pay", step("Submit", "POST"), step("Track", "POST"));
        Scenario scenario = scenario(List.of(together("2", call("pay").getFirst().withAllow("0"))));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? 403 : 200);
        is(CHECK, "Whole scenario", "But before it, 1 Submit · 1/2 was refused with 403");
    }

    @Test void anAcceptedCallOfTheOtherPersonAtOnceIsNotMine() {
        flow("pay", step("Submit", "POST")); int[] calls = {0};
        Scenario scenario = scenario(List.of(call("pay").getFirst(), together("1", other("approve"), call("pay").getFirst()).withAllow("2")), Scenario.Rule.refused(Scenario.Who.ME));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") && calls[0]++ > 0 ? 403 : 200);
        is(CHECK, "Whole scenario", "The last call was refused, but the same call was accepted before");
    }

    @Test void aSignInThatWorksForOnlyOneOfTwoAtOnceIsSaid() {
        flow("pay", step("Submit", "POST")); flow("logout", step("Logout", "POST")); boolean[] on = {true};
        renew = who -> { if (who.equals("bob")) return "no login"; on[0] = true; return ""; };
        Scenario scenario = scenario(List.of(call("pay").getFirst(), call("logout").getFirst(), together("1", call("approve").getFirst(), other("approve")).withAllow("2"), call("pay").getFirst().withAllow("0")));
        List<Scenario.Fn> all = new ArrayList<>(scenario.functions()); all.add(new Scenario.Fn("logout", List.of(), List.of(), "")); scenario = scenario.withFunctions(all);
        run(scenario, setup(scenario), (step, who, values) -> { if (who.equals("bob") || !on[0]) return 401; if (step.equals("Logout")) on[0] = false; return 200; });
        is(NO_ANSWER, "Whole scenario", "Signed in again as me, but not as the other person (no login), so they were not sent again");
    }

    @Test void aBurstOfOneCallIsCountedToo() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(List.of(together("1", call("pay").getFirst()).withAllow("0")));
        run(scenario, setup(scenario), (step, who, values) -> 200);
        is(PROVEN, "Whole scenario", "1 Submit · at once 1/1 was accepted (200), and it must be refused");
        rows.clear();
        run(scenario, setup(scenario), (step, who, values) -> 403);
        refused("Whole scenario", "refused with 403");
        rows.clear(); Scenario more = scenario(List.of(together("3", call("pay").getFirst()).withAllow("0")));
        run(more, setup(more), (step, who, values) -> 403);
        refused("Whole scenario", "All 3 calls at once were refused, as they must be");
    }

    @Test void whatABurstProvedBeforeTheStopIsKept() {
        flow("pay", step("Submit", "POST")); Thread runs = Thread.currentThread();
        Scenario scenario = scenario(List.of(together("2", call("pay").getFirst()).withAllow("0"), call("approve").getFirst()));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Approve")) runs.interrupt(); return 200; });
        assertTrue(Thread.interrupted());
        is(PROVEN, "Whole scenario", "was accepted (200), and it must be refused");
    }

    @Test void oneOfTwoDifferentCallsAcceptedMoreThanOnceIsForAPersonToJudge() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(List.of(together("5", call("pay").getFirst(), call("approve").getFirst())), money(Scenario.Compare.AT_LEAST, "-100"));
        run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        is(CHECK, "Whole scenario", "10 of 10 calls at once were accepted");
    }

    @Test void whatTheAcceptedCallGaveCountsWhateverTheOrder() {
        for (boolean first : List.of(true, false)) {
            rows.clear(); Set<String> paid = Collections.synchronizedSet(new HashSet<>());
            flow("pay", gives(step("Order", "POST"), "id"), needs(step("Submit", "POST"), "id")); flow("status", step("Status", "GET"));
            functions.put("status", new ProjectFunction("status", "status", "status", Map.of("id", ProjectFunction.Slot.variable("id")), Map.of("state", ProjectFunction.Slot.variable("state"))));
            Scenario scenario = scenario(List.of(first ? together("1", call("pay").getFirst(), other("pay")) : together("1", other("pay"), call("pay").getFirst())))
                    .withFunctions(List.of(new Scenario.Fn("pay", List.of(), List.of("id"), ""), new Scenario.Fn("status", List.of("id"), List.of("state"), "")))
                    .withRules(List.of(new Scenario.Rule(List.of(new Scenario.Term("status", "state", "")), null, Map.of("id", "{{pay.id}}"), Scenario.Measure.END, Scenario.Compare.IS_NOT, "paid", Scenario.When.ALWAYS, null)));
            run(scenario, setup(scenario), (step, who, values) -> {
                if (step.equals("Order")) values.put("id", who.equals("alice") ? "1" : "2");
                if (step.equals("Submit")) { if (who.equals("bob")) return 403; paid.add(values.get("id")); }
                if (step.equals("Status")) values.put("state", paid.contains(values.get("id")) ? "paid" : "open");
                return 200;
            });
            is(PROVEN, "Whole scenario", "ended as “paid”");
        }
    }

    @Test void aRefusedBurstIsRightOnlyForThePeopleWhoMustBeRefused() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(List.of(together("1", other("approve"), call("pay").getFirst())), Scenario.Rule.refused(Scenario.Who.OTHER), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Balance") ? 200 : 403);
        is(NO_ANSWER, "Whole scenario", "All 2 calls at once were refused");
    }

    @Test void aSignInWhilePreparingABurstDoesNotBreakTheLimit() {
        flow("pay", step("Order", "POST"), step("Submit", "POST")); boolean[] on = {false}; renew = who -> { on[0] = true; return ""; };
        Scenario scenario = scenario(List.of(together("3", call("pay").getFirst()).withAllow("1")));
        var summary = run(scenario, setup(scenario).withLimits(6, 0), (step, who, values) -> on[0] ? 200 : 401);
        assertEquals(ScenarioRunner.End.REQUEST_LIMIT, summary.end()); assertEquals(4, sent.size(), sent.toString());
    }

    @Test void aSessionSeenWorkingInAnEarlierCaseOnlyWasNotEndedByThisOne() {
        Scenario scenario = eachValue("1, 2", pay("{{n}}").withAllow("0").withEndRefused(true));
        run(scenario, setup(scenario), (step, who, values) -> values.get("value").equals("1") ? 200 : 401);
        is(NO_ANSWER, "n = 2", "it was not seen working before");
    }

    @Test void aSignInAfterARedirectThatWorkedIsAnotherSession() {
        bank(); location = "/done"; boolean[] order = {false}, gone = {false}; int[] submits = {0};
        renew = who -> { gone[0] = false; order[0] = false; return ""; };
        Scenario scenario = scenario(change(Scenario.Change.SKIP), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Balance")) return 200;
            if (step.equals("Submit") && ++submits[0] == 4) gone[0] = true;
            if (gone[0]) return 401;
            if (step.equals("Order")) order[0] = true;
            if (step.equals("Submit") && !order[0]) return 403;
            if (step.equals("Submit")) order[0] = false;
            take(step, values); return 302;
        });
        is(NO_ANSWER, "Skip 2 Approve", "after a sign-in in the middle of this case");
    }

    // --- used up

    @Test void anotherAcceptedCallDoesNotHideThatSomethingIsUsedUp() {
        bank(); flow("approve", step("Hello", "POST")); int[] coupons = {1};
        Scenario scenario = scenario(List.of(call("approve").getFirst(), change(Scenario.Change.SKIP).getFirst()), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") && coupons[0]-- <= 0 ? 403 : take(step, values));
        is(NO_ANSWER, "Skip 2 Approve", "the unchanged flow was refused as well when it was run again");
    }

    private static final String AT_END = ScenarioRunner.AT_END;

    @Test void refusalsProveNothingWhenTheUnchangedFlowIsRefusedInTheEndAsWell() {
        bank(); int[] coupons = {1};
        Scenario scenario = scenario(change(Scenario.Change.SKIP), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") && coupons[0]-- <= 0 ? 403 : take(step, values));
        is(NO_ANSWER, "Skip 2 Approve", "the unchanged flow was refused as well when it was run again");
        is(NO_ANSWER, "Skip 2 Approve", "Reset");
        assertEquals(NO_ANSWER, row(AT_END + "Normal run").verdict());
        assertEquals(OK, row("Skip 3 Submit").verdict(), "nothing was refused there");
    }

    @Test void refusalsStandWhenTheUnchangedFlowStillWorksInTheEnd() {
        bank(); boolean[] approved = {false};
        Scenario scenario = scenario(change(Scenario.Change.SKIP), money(Scenario.Compare.AT_LEAST, "-10"));
        Server server = (step, who, values) -> { if (step.equals("Order")) approved[0] = false; if (step.equals("Approve")) approved[0] = true; return step.equals("Submit") && !approved[0] ? 403 : take(step, values); };
        run(scenario, setup(scenario), server);
        is(OK, "Skip 2 Approve", "It was refused with 403");
        assertEquals(OK, row(AT_END + "Normal run").verdict());

        rows.clear(); // no room for the check: the refusal stays, and the summary says what was not checked
        var summary = run(scenario, setup(scenario).withMaxDeciding(4), server);
        assertEquals(ScenarioRunner.End.DONE, summary.end(), summary.toString());
        is(OK, "Skip 2 Approve", "Not checked");
        assertTrue(summary.warnings().stream().anyMatch(line -> line.contains("used up")), summary.warnings().toString());
    }

    @Test void acceptedCasesThatMoveNothingAreWatchedOnceInARun() {
        flow("pay", step("Submit", "POST")); late = 1_000; int[] reads = {0};
        Scenario scenario = scenario(List.of(Scenario.Block.vary("a", "1..6", List.of(pay().withAllow("0")))), money(Scenario.Compare.AT_LEAST, "0"));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) reads[0]++; return 200; });
        for (int i = 1; i <= 6; i++) is(CHECK, "a = " + i, "But balance.money stayed “100”: look whether anything happened");
        assertTrue(reads[0] <= 2 + 2 + 2 * 6, "read " + reads[0] + " times"); // before the first case, twice more while it is watched, and around every case

        rows.clear(); long[] at = {Long.MAX_VALUE}; // the third one is booked later than anybody waits after a case
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Submit") && sent.stream().filter(line -> line.startsWith("Submit")).count() % 6 == 3) at[0] = System.nanoTime() + 300_000_000L;
            if (step.equals("Balance") && System.nanoTime() > at[0]) { at[0] = Long.MAX_VALUE; money[0] -= 10; }
            return 200;
        });
        is(CHECK, "a = 3", "The values moved after this case had been judged, so it may have done that");
    }

    @Test void aLaterCaseThatWorksIsCheckEnough() {
        flow("pay", needs(step("Submit", "POST"), "amount")); functions.put("pay", new ProjectFunction("pay", "pay", "pay", Map.of("amount", ProjectFunction.Slot.variable("amount")), Map.of("id", ProjectFunction.Slot.variable("id"))));
        Server server = (step, who, values) -> step.equals("Submit") && values.get("amount").startsWith("-") ? 400 : take(step, values);
        for (String order : List.of("-1, 5", "5, -1")) {
            rows.clear();
            Scenario scenario = new Scenario("scenario", 1, "s", "S", "", List.of(new Scenario.Fn("pay", List.of("amount"), List.of(), ""), new Scenario.Fn("balance", List.of(), List.of("money"), "")), List.of(),
                    List.of(Scenario.Block.vary("a", order, List.of(Scenario.Block.call("pay", null, Map.of("amount", "{{a}}"))))), List.of(money(Scenario.Compare.AT_LEAST, "-10")));
            run(scenario, setup(scenario), server);
            assertEquals(order.startsWith("-") ? 2 : 3, rows.size(), rows.toString());
            assertTrue(rows.stream().allMatch(row -> row.verdict() == OK), rows.toString());
        }
        assertEquals(AT_END + "a = 5", rows.getLast().label());
    }

    // --- calculated values

    private static String calculated(String text, String... values) {
        Map<String, String> context = new HashMap<>(); for (int i = 0; i < values.length; i += 2) context.put(values[i], values[i + 1]);
        return ScenarioPlanner.render(text, context);
    }

    @Test void aCalculationIsExactAndWrittenPlainly() {
        assertEquals("101", calculated("{{a}} + 1", "a", "100")); assertEquals("0.3", calculated("{{a}} + 0.2", "a", "0.1")); assertEquals("-5", calculated("0 - {{a}}", "a", "5"));
        assertEquals("7", calculated("1 + {{a}} * 3", "a", "2")); assertEquals("9", calculated("(1 + {{ a }}) * 3", "a", "2")); assertEquals("1", calculated("{{a}} - 2 - 3", "a", "6"));
        assertEquals("0.3333333333", calculated("{{a}} / 3", "a", "1")); assertEquals("0.6666666667", calculated("{{a}} / 3", "a", "2")); assertEquals("100", calculated("{{a}} * 10", "a", "10.0"));
        assertEquals("33.33", calculated("round({{a}} / 3, 2)", "a", "100")); assertEquals("3", calculated("round({{a}} * 1, 0)", "a", "2.5")); assertEquals("-10", calculated("{{a}} * -1", "a", "10"));
        assertEquals("1000000000000000000001", calculated("{{a}} + 1", "a", "1000000000000000000000"), "no double in between");
        assertEquals("50000", calculated("{{a}} * 2", "a", "25.000 \u20ab"), "a clear amount of money is a number"); assertEquals("1234.5", calculated("{{a}} + 0", "a", "$1,234.50"));
    }

    @Test void onlyAWholeTextWithASpacedOperatorIsACalculation() {
        for (String text : List.of("{{a}}", "{{a}}-{{b}}", "5 + 1", "+84 {{a}}", "2026-12-{{a}}", "{{a}}*2", "{{a}} + 1,5", "round({{a}}, 2)", "id {{a}} + 1", "{{a}} + ", "({{a}} + 1", "{{a}} + 007", "{{a}} + 1e3", "\"{{a}} + 1\""))
            assertEquals(text.replace("{{a}}", "8").replace("{{b}}", "9"), calculated(text, "a", "8", "b", "9"));
        assertEquals("010.50", calculated("{{a}}", "a", "010.50"), "a value alone is never rewritten");
        assertEquals("", ScenarioPlanner.calculation("{{a}} + 1"));
        for (String text : List.of("{{a}}", "{{a}}-{{b}}", "5 + 1", "+84 {{a}}", "2026-12-{{a}}", "ORD-{{a}} / x")) assertEquals("", ScenarioPlanner.calculation(text), text);
        for (String text : List.of("{{a}}*2", "2*{{a}}", "{{a}} + 1,5", "round({{a}}, 2)", "({{a}} + 1", "{{a}}+1", "{{a}} % 2 ")) assertTrue(ScenarioPlanner.calculation(text).contains("stays a text"), text);
        assertTrue(ScenarioPlanner.calculation("{{a}} + 25.200").contains("25.200 may mean 25200 or 25.2"), ScenarioPlanner.calculation("{{a}} + 25.200"));
        assertTrue(ScenarioPlanner.calculation("{{a}} / 0").contains("divides by 0"));
        assertEquals("", ScenarioPlanner.calculation("{{a}} / ({{b}} - 1)"));
    }

    @Test void aValueThatIsNotClearlyANumberIsNeverGuessed() {
        for (String odd : List.of("1,234", "950.000", "007", "", " ", "12 of 30", "abc", "1.2.3", "Order 12", "true")) {
            var bad = assertThrows(Calculation.Bad.class, () -> calculated("{{a}} + 1", "a", odd), odd);
            assertTrue(bad.getMessage().startsWith("“{{a}} + 1” cannot be calculated: {{a}} is "), bad.getMessage());
        }
        assertThrows(Calculation.Bad.class, () -> calculated("1 / {{a}}", "a", "0.00"));
        assertEquals(List.of("14.29", "5", "a, b"), ScenarioPlanner.values("round({{a}} / 7, 2), 5, \"a, b\"", Map.of("a", "100")), "a comma inside round() parts no values");
        var none = assertThrows(IllegalArgumentException.class, () -> calculated("{{a}} + 1"));
        assertEquals("{{a}} has no value", none.getMessage());
    }

    /** "pay" and "mix" as in {@link #orders}, and "balance", which reads "money". */
    private Scenario sums(Scenario.Block... blocks) {
        Scenario scenario = orders(blocks);
        return scenario.withFunctions(List.of(PAY, MIX, new Scenario.Fn("balance", List.of(), List.of("money"), "")));
    }

    @Test void aDivisionDoesNotMissAWholeNumberByARounding() {
        assertEquals("100", calculated("{{a}} / 3 * 3", "a", "100")); assertEquals("-100", calculated("{{a}} / 7 * -7", "a", "100"));
        assertEquals("", ScenarioPlanner.calculation("100 / round({{a}} / 10, 0)")); assertEquals("", ScenarioPlanner.calculation("100 / (round({{a}}, 0) - 1)"));
        assertTrue(ScenarioPlanner.calculation("{{a}} / (2 - 2)").contains("divides by 0"));
    }

    @Test void theMinusMayStandBehindTheCurrency() {
        for (String text : List.of("$-5", "-$5", "\u20ac -5", "$ -5")) assertEquals(new java.math.BigDecimal("-5"), ScenarioRunner.number(text), text);
        for (String text : List.of("R$-5", "US$-5", "A$ -5", "-US$5", "Fee: R$-5", "-R$\u00a05", "-CHF\u00a05", "-S/ 5", "\u200e-$\u202f5", "$\u20135", "\u20135")) assertEquals(new java.math.BigDecimal("-5"), ScenarioRunner.number(text), text);
        assertEquals(new java.math.BigDecimal("5"), ScenarioRunner.number("Fee \u2013 5")); assertNull(ScenarioRunner.number("Rp.-50.000")); assertNull(ScenarioRunner.number("off-$5"));
        assertNull(ScenarioRunner.number("USD-5")); assertNull(ScenarioRunner.number("INV-5")); assertEquals(new java.math.BigDecimal("5"), ScenarioRunner.number("$5"));
    }

    @Test void aNearCalculationThatIsRefusedAsATextIsNoVerdict() {
        flow("pay", needs(step("Submit", "POST"), "code")); functions.put("pay", new ProjectFunction("pay", "pay", "pay", Map.of("code", ProjectFunction.Slot.variable("code")), Map.of()));
        for (String text : List.of("{{n}}+1", "{{n}} + 0,01", "{{n}}*2", "{{n}}-1", "{{n}}*", "{{n}}-{{n}}", "{{n}} -1", "{{n}} \u2013 1", "({{n}}+1)", "-{{n}}+1", "{{n}}*-1", "{{n}}+-1", "round({{n}}*1.1)", "round({{n}}*1.1, 2)", "{{n}}+.5", "{{n}} \u00d7 2", "{{n}}\u00f72", "{{n}}\u20131", "{{n}}-(1)", "{{n}} + 1 000", "{{n}}*1.000.000", "{{n}}+1%", "{{n}}^2", "{{n}}+1\u0111", "{{n}} x 2", "{{n}} \u2014 1", "{{n}}\u2013{{n}}", "{{n}}\u00d7{{n}}")) {
            Scenario scenario = scenario(List.of(Scenario.Block.call("pay", null, Map.of("code", text)).withAllow("0"))).withFunctions(List.of(new Scenario.Fn("pay", List.of("code"), List.of(), ""))).withInputs(List.of(new Scenario.Input("n", "100", "")));
            rows.clear(); run(scenario, setup(scenario), (step, who, values) -> 400);
            boolean near = !List.of("{{n}}-1", "{{n}}*", "{{n}}-{{n}}", "{{n}}\u2013{{n}}", "{{n}}\u00d7{{n}}").contains(text);
            assertEquals(near ? NO_ANSWER : OK, apartFromProof(rows.getFirst()), text + rows);
            assertEquals(near || text.equals("{{n}}-1") || text.equals("{{n}}*"), rows.getFirst().reasons().stream().anyMatch(line -> line.contains("was sent as the text")), text + rows);
        }
    }

    @Test void onlyARefusedTextOfNumbersIsANearCalculationWhereverItIsWritten() {
        flow("pay", needs(step("Submit", "POST"), "code")); functions.put("pay", new ProjectFunction("pay", "pay", "pay", Map.of("code", ProjectFunction.Slot.variable("code")), Map.of()));
        record Row(String text, String input, String list, int status, ScenarioResult.Verdict verdict, boolean said) { }
        for (Row row : List.of(new Row("{{n}}+1", "bob", null, 400, OK, true), new Row("{{n}}+{{n}}", "Smith", null, 400, OK, true), new Row("{{n}}+1", "100", null, 200, PROVEN, true),
                new Row("{{v}}", "100", "{{n}}*2", 400, NO_ANSWER, true), new Row("{{v}}", "100", "\"{{n}}*2\"", 400, OK, false), new Row("{{x}}", "100", null, 400, NO_ANSWER, true))) {
            Scenario.Block call = Scenario.Block.call("pay", null, Map.of("code", row.text())).withAllow("0");
            Scenario scenario = scenario(List.of(row.list() == null ? call : Scenario.Block.vary("v", row.list(), List.of(call)))).withFunctions(List.of(new Scenario.Fn("pay", List.of("code"), List.of(), "")))
                    .withInputs(List.of(new Scenario.Input("n", row.input(), ""), new Scenario.Input("x", "{{n}}+1", "")));
            rows.clear(); var summary = run(scenario, setup(scenario), (step, who, values) -> row.status());
            assertFalse(rows.isEmpty(), row + " " + summary);
            assertEquals(row.verdict(), apartFromProof(rows.getFirst()), row + " " + rows);
            assertEquals(row.said(), rows.getFirst().reasons().stream().anyMatch(line -> line.contains("was sent as the text")), row + " " + rows);
        }
    }

    @Test void aPayloadInBracesIsSentAsItStands() {
        assertEquals(List.of("{{7*7}}", "x"), ScenarioPlanner.values("\"{{7*7}}\", {{n}}", Map.of("n", "x")));
        assertEquals("{{7*7}} x", ScenarioPlanner.fill("{{7*7}} {{n}}", Map.of("n", "x")));
        assertThrows(IllegalArgumentException.class, () -> ScenarioPlanner.fill("{{amuont}}", Map.of("amount", "1")));
        flow("pay", step("Submit", "POST"));
        assertEquals(List.of(), problems(scenario(List.of(Scenario.Block.vary("n", "\"{{7*7}}\", 'a'", List.of(pay().withAllow("0")))))));
    }

    @Test void aPayloadInBracesFromAnInputDoesNotEndTheRun() {
        List<String> got = new ArrayList<>();
        Scenario scenario = eachValue("{{list}}", mustNot(pay("{{n}}"))).withInputs(List.of(new Scenario.Input("list", "\"{{config}}\", 5", "")));
        assertEquals(List.of(), planner().estimate(scenario, setup(scenario)).problems());
        var summary = run(scenario, setup(scenario), (step, who, values) -> { got.add(values.get("value")); return 403; });
        assertEquals(ScenarioRunner.End.DONE, summary.end(), summary.toString());
        assertEquals(List.of("{{config}}", "5"), got);
        refused("n = {{config}}", "refused");
    }

    @Test void aListOfValuesCannotUseAnAnswer() {
        flow("pay", step("Submit", "POST")); Scenario.Fn balance = new Scenario.Fn("balance", List.of(), List.of("money"), "");
        Scenario scenario = scenario(List.of(Scenario.Block.call("balance", null, Map.of()), Scenario.Block.vary("n", "{{balance.money}} + 1", List.of(pay())))).withFunctions(List.of(balance, new Scenario.Fn("pay", List.of(), List.of(), "")));
        assertTrue(ScenarioPlanner.problems(scenario).stream().anyMatch(line -> line.contains("{{balance.money}} is not known yet when the cases are made")), ScenarioPlanner.problems(scenario).toString());
    }

    @Test void aCheckWithoutAnArgumentIsSaidBeforeTheRun() {
        Scenario.Fn middle = new Scenario.Fn("middle", List.of("cart"), List.of("discount"), "");
        Scenario scenario = scenario(List.of(pay())).withFunctions(List.of(middle, new Scenario.Fn("pay", List.of(), List.of(), "")))
                .withRules(List.of(new Scenario.Rule(List.of(new Scenario.Term("middle", "discount", "")), null, Map.of(), null, Scenario.Compare.AT_MOST, "0", null, null)));
        assertTrue(ScenarioPlanner.problems(scenario).contains("The check of middle.discount: add argument cart"), ScenarioPlanner.problems(scenario).toString());
    }

    @Test void aCallSendsTheCalculatedNumberAndTheResultSaysHow() {
        List<String> got = new ArrayList<>(); money[0] = 100;
        Server server = (step, who, values) -> { if (step.equals("Mix")) got.add(values.get("one") + "|" + values.get("two")); return step.equals("Mix") ? 403 : 200; };
        Scenario scenario = sums(call("balance").getFirst(), mix("{{balance.money}} + 1", "{{balance.money}}-1").withAllow("0"));
        run(scenario, setup(scenario), server);
        assertEquals(List.of("101|100-1"), got);
        refused("Whole scenario", "one = 101, calculated as {{balance.money}} + 1 (100 + 1)");
        got.clear(); rows.clear();
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Balance")) values.put("money", "1,234"); return server.answer(step, who, values); });
        assertEquals(List.of(), got, "nothing is sent with a guess");
        is(NO_ANSWER, "Whole scenario", "mix was not sent, nor what comes after it: “{{balance.money}} + 1” cannot be calculated: {{balance.money}} is “1,234”, which is not clearly one number");
    }

    @Test void valuesToTryInputsAndLimitsCalculateToo() {
        List<String> got = new ArrayList<>(); money[0] = 100;
        Scenario scenario = sums(Scenario.Block.vary("n", "{{rate}} * 2, 5, {{half}} / {{none}}, \"{{rate}} + 1\"", List.of(mix("{{n}}", "{{half}}").withAllow("0"))))
                .withInputs(List.of(new Scenario.Input("rate", "25200", ""), new Scenario.Input("half", "{{rate}} / 2", ""), new Scenario.Input("none", "0", "")));
        assertEquals(List.of(), problems(scenario));
        assertEquals(4, planner().estimate(scenario, setup(scenario)).cases());
        var summary = run(scenario, setup(scenario), (step, who, values) -> { got.add(values.get("one") + "|" + values.get("two")); return step.equals("Mix") ? 403 : 200; });
        assertEquals(ScenarioRunner.End.DONE, summary.end(), summary.toString());
        assertTrue(got.containsAll(List.of("50400|12600", "5|12600", "25200 + 1|12600")), got + " " + rows);
        assertEquals(3, got.stream().distinct().count(), got.toString());
        refused("n = 50400", "n = 50400, calculated as {{rate}} * 2 (25200 * 2)");
        refused("n = 50400", "half = 12600, calculated as {{rate}} / 2 (25200 / 2)");
        assertTrue(rows.stream().anyMatch(row -> row.verdict() == NO_ANSWER && row.reasons().getFirst().contains("it divides by 0. The case itself was not sent")), rows.toString());
    }

    @Test void aLimitIsCalculatedAndNamedInTheResult() {
        bank(); money[0] = 100;
        Scenario scenario = scenario(call("pay"), money(Scenario.Compare.AT_LEAST, "{{fee}} * -2")).withInputs(List.of(new Scenario.Input("fee", "5", "")));
        assertEquals(List.of(), problems(scenario));
        run(scenario, setup(scenario), (step, who, values) -> take(step, values));
        is(OK, "Whole scenario", "The limit = -10, calculated as {{fee}} * -2 (5 * -2)");
        rows.clear(); run(scenario, setup(scenario).withInputs(Map.of("fee", "4")), (step, who, values) -> take(step, values));
        is(PROVEN, "Whole scenario", "The limit = -8");
    }

    @Test void aCalculationThatCannotWorkIsSaidBeforeTheRun() {
        Scenario scenario = sums(mix("{{rate}} + 1", "{{twice}}").withAllow("0")).withInputs(List.of(new Scenario.Input("rate", "1", ""), new Scenario.Input("twice", "{{rate}} * 2", "")));
        assertEquals(List.of(), planner().estimate(scenario, setup(scenario)).problems());
        for (String odd : List.of("1,234", "950.000", "x", "{{twice}} + 1"))
            assertTrue(planner().estimate(scenario, setup(scenario).withInputs(Map.of("rate", odd))).problems().stream().anyMatch(line -> line.contains("cannot be calculated")), odd);
        assertTrue(planner().estimate(scenario, setup(scenario).withInputs(Map.of("rate", "{{nobody}} + 1"))).problems().stream().anyMatch(line -> line.contains("nobody")));
    }

    @Test void theNumbersCorestraMakesAreReadAsItWroteThem() {
        List<String> got = new ArrayList<>();
        Scenario scenario = sums(Scenario.Block.vary("n", "0.125..0.125, {{rate}} / 8", List.of(mix("{{n}} * 1", "x").withAllow("0")))).withInputs(List.of(new Scenario.Input("rate", "9", "")));
        run(scenario, setup(scenario), (step, who, values) -> { got.add(values.get("one")); return 403; });
        assertTrue(got.containsAll(List.of("0.125", "1.125")), got + " " + rows); // 1.125 typed by a person could be 1125
    }

    @Test void aRepeatAndItsLimitCalculate() {
        Scenario scenario = sums(Scenario.Block.repeat("{{n}} + 1", List.of(pay().withAllow("{{n}} - 1")))).withInputs(List.of(new Scenario.Input("n", "2", "")));
        assertEquals(List.of(), problems(scenario));
        int[] n = {0}; run(scenario, setup(scenario), (step, who, values) -> ++n[0] == 1 ? 200 : 409);
        assertEquals(3, rows.getFirst().sent().size());
        is(OK, "Whole scenario", "The number of accepted calls = 1, calculated as {{n}} - 1 (2 - 1)");
        is(OK, "Whole scenario", "The number of repeats = 3");
    }

    // --- calls with a name

    private static final Scenario.Fn PAY = new Scenario.Fn("pay", List.of(), List.of("id"), ""), MIX = new Scenario.Fn("mix", List.of("one", "two"), List.of(), "");
    private static Scenario.Block mix(String one, String two) { return Scenario.Block.call("mix", null, new TreeMap<>(Map.of("one", one, "two", two))); }
    /** "pay" gives order ids 1, 2, 3…; "mix" takes two values. */
    private Scenario orders(Scenario.Block... blocks) {
        flow("pay", step("Submit", "POST")); flow("mix", step("Mix", "POST"));
        functions.put("mix", new ProjectFunction("mix", "mix", "mix", Map.of("one", ProjectFunction.Slot.variable("one"), "two", ProjectFunction.Slot.variable("two")), Map.of()));
        return scenario(List.of(blocks)).withFunctions(List.of(PAY, MIX));
    }
    private static Scenario.Block pay() { return Scenario.Block.call("pay", null, Map.of()); }
    private static List<String> problems(Scenario scenario) { return ScenarioPlanner.problems(scenario); }

    @Test void twoCallsOfOneFunctionKeepTheirOwnResults() {
        Scenario scenario = orders(pay().withName("a"), pay().withName("b"), pay(), mix("{{a.id}}", "{{b.id}}").withAllow("0"), mix("{{ pay.id }}", "{{a.id}}"));
        int[] id = {0}; List<String> mixed = new ArrayList<>();
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Submit")) values.put("id", "" + ++id[0]); else mixed.add(values.get("one") + "+" + values.get("two")); return step.equals("Mix") && mixed.size() == 1 ? 403 : 200; });
        assertEquals(List.of("1+2", "3+1"), mixed, rows.toString());
        is(OK, "Whole scenario", "It was refused with 403 on 1 Mix");
        assertEquals(List.of("1 Submit (a)", "1 Submit (b)", "1 Submit", "1 Mix", "1 Mix"), rows.getFirst().sent().stream().map(ScenarioResult.Sent::step).toList());
    }

    @Test void aNamedCallGivesWhatItsLastRoundOrItsLastAcceptedCallGave() {
        for (boolean together : List.of(false, true)) {
            Scenario scenario = orders(Scenario.Block.repeat("3", List.of(pay().withName("a"))).withTogether(together), mix("{{a.id}}", "x").withAllow("0"));
            int[] id = {0}; List<String> mixed = new ArrayList<>(); rows.clear();
            run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Submit")) { values.put("id", "" + ++id[0]); return !together || id[0] == 1 ? 200 : 409; } mixed.add(values.get("one")); return 403; });
            assertEquals(List.of(together ? "1" : "3"), mixed, rows.toString());
            assertTrue(ScenarioPlanner.nameMeans(scenario, scenario.run().getFirst().blocks().getFirst()).contains(together ? "the last accepted one" : "the last round"));
        }
    }

    @Test void aNameMeansOneThingOnly() {
        assertEquals(List.of(), problems(orders(pay().withName("a"), mix("{{a.id}}", "1").withAllow("0"))));
        for (String taken : List.of("pay", "mix", "normal", "session")) assertTrue(problems(orders(pay().withName(taken), mix("1", "1").withAllow("0"))).stream().anyMatch(line -> line.startsWith("The call name " + taken + " is ")), taken);
        assertTrue(problems(orders(pay().withName("a"), pay().withName("a"), mix("1", "1").withAllow("0"))).contains("The call name a is already the name of another call"));
        assertTrue(problems(orders(pay().withName("a b"), mix("1", "1").withAllow("0"))).contains("The call name “a b” needs a-z, digits, - or _ only, and no digit first"));
        assertTrue(problems(orders(Scenario.Block.vary("a", "1, 2", List.of(pay().withName("a"), mix("1", "1").withAllow("0"))))).stream().anyMatch(line -> line.contains("already the name of a value to try")));
        assertTrue(problems(orders(Scenario.Block.repeat("2", List.of(pay(), mix("1", "1").withAllow("0"))).withName("a"))).contains("Only a call can have a name"));
        assertEquals(List.of("{{pay.id}} has no value: every call of it has a name, so write {{a.id}} or {{b.id}}"), problems(orders(pay().withName("a"), pay().withName("b"), mix("{{pay.id}}", "1").withAllow("0"))));
        assertEquals(List.of("{{b.id}} has no value"), problems(orders(pay().withName("a"), mix("{{b.id}}", "1").withAllow("0"))));
    }

    @Test void everyOrderWaitsForTheNamedCall() {
        Scenario scenario = orders(Scenario.Block.orders("2", List.of(pay().withName("a"), mix("{{a.id}}", "1")))).withRules(List.of(Scenario.Rule.refused(Scenario.Who.ME)));
        run(scenario, setup(scenario), (step, who, values) -> { values.put("id", "1"); return 403; });
        assertEquals(List.of("pay (a)", "pay (a) → pay (a)", "pay (a) → mix"), rows.stream().map(ScenarioResult::label).toList());
    }

    // --- blocked after refused tries

    /** {@code times} tries of "pay", which must be blocked after {@code most} refused ones. */
    private Scenario guess(String times, String most, String text) {
        flow("pay", step("Submit", "POST")); rows.clear(); sent.clear(); renewed.clear();
        return scenario(List.of(Scenario.Block.repeat(times, List.of(pay().withBlocked(most, text)))));
    }
    /** Answers the tries one after the other; the last status goes on. */
    private ScenarioRunner.Summary tries(Scenario scenario, Integer... statuses) {
        int[] n = {0};
        return run(scenario, setup(scenario), (step, who, values) -> statuses[Math.min(n[0]++, statuses.length - 1)]);
    }

    @Test void aBlockInTimeIsOkAndNamesTheTry() {
        var summary = tries(guess("8", "3", null), 400, 400, 400, 429);
        is(OK, "Whole scenario", "pay was blocked at try 4 of 8 (429), after 3 refused tries; at most 3 may come before the block");
        assertEquals("blocked", rows.getFirst().sent().get(3).answer());
        assertEquals(List.of(), summary.warnings(), "a block shows that the tries were looked at");
        tries(guess("8", "3", null), 400, 423); is(OK, "Whole scenario", "blocked at try 2 of 8 (423)");
        tries(guess("8", "3", null), 200, 200, 429); is(OK, "Whole scenario", "blocked at try 3 of 8 (429)");
        assertTrue(rows.getFirst().reasons().stream().anyMatch(line -> line.startsWith("Try 1 of 8 was accepted (200)")), rows.toString());
        tries(guess("25", "5", null), java.util.stream.IntStream.range(0, 21).mapToObj(n -> n < 20 ? 200 : 429).toArray(Integer[]::new)); is(CHECK, "Whole scenario", "blocked only at try 21 of 25"); // a wrong code answered with 200
        tries(guess("5", "3", null), 429, 429, 200); is(NO_ANSWER, "Whole scenario", "a run before it may have left the block");
        tries(guess("9", "3", null), 400, 400, 200, 400, 400, 429); is(OK, "Whole scenario", "blocked at try 6 of 9 (429), after 2 refused tries in a row");
    }

    @Test void noBlockOrALateOneIsACheckAndNeverABrokenRule() {
        tries(guess("8", "3", null), 400); is(CHECK, "Whole scenario", "pay: 8 refused tries, never blocked; it must be blocked after 3");
        tries(guess("8", "3", null), 400, 400, 400, 400, 400, 429); is(CHECK, "Whole scenario", "pay was blocked only at try 6 of 8 (429), after 5 refused tries; it must be blocked after 3");
        tries(guess("8", "3", null), 400, 400, 429, 400); is(CHECK, "Whole scenario", "blocked at try 3 of 8 (429), after 2 refused tries, but try 4 was answered as usual again (400)");
    }

    @Test void whatShowsNoRowOfRefusedTriesIsNoVerdict() {
        tries(guess("8", "3", null), 429); is(NO_ANSWER, "Whole scenario", "at try 1 of 8 (429), so this case does not show how many tries");
        tries(guess("6", "3", null), 400, 400, 200, 400); is(NO_ANSWER, "Whole scenario", "only 3 refused tries in a row, because try 3 was accepted");
        tries(guess("8", "3", null), 400, 400, 503, 400); is(NO_ANSWER, "Whole scenario", "try 3 of 8 answered 503, and that may be the block");
        tries(guess("8", "3", null), 400, 400, 0); is(NO_ANSWER, "Whole scenario", "try 3 of 3 got no answer");
        tries(guess("8", "3", null), 400, 503, 503, 503, 429); is(NO_ANSWER, "Whole scenario", "not every try before it has a clear answer");
        tries(guess("8", "3", null), 400, 401); is(NO_ANSWER, "Whole scenario", "The session of me looks lost");
    }

    @Test void aNewSessionStartsTheCountAgain() {
        renew = who -> "";
        tries(guess("5", "3", null), 400, 400, 401, 400); is(NO_ANSWER, "Whole scenario", "in one session, because of a sign-in in between");
        assertEquals(1, renewed.size());
        tries(guess("8", "3", null), 400, 400, 401, 400); is(CHECK, "Whole scenario", "6 refused tries in a row, never blocked");
    }

    @Test void theBlockMayBeATextInTheAnswer() {
        body = "{\"message\":\"B\\u1ea1n \u0111\u00e3 th\u1eed QU\u00c1 nhi\u1ec1u l\u1ea7n\"}"; body = new String(body.getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.ISO_8859_1); // as Burp hands it over
        tries(guess("5", "3", "b\u1ea1n \u0111\u00e3 th\u1eed qu\u00e1 nhi\u1ec1u"), 400); is(NO_ANSWER, "Whole scenario", "or every answer contains that text");
        body = ""; Scenario scenario = guess("5", "3", "too many"); int[] n = {0};
        run(scenario, setup(scenario), (step, who, values) -> { body = ++n[0] > 3 ? "Too many tries" : "wrong"; return n[0] > 3 ? 401 : 400; });
        is(OK, "Whole scenario", "blocked at try 4 of 5 (401, “too many”)");
        assertEquals(List.of(), renewed, "a block is no lost session");
        assertEquals("blocked: “too many”", rows.getFirst().sent().getLast().answer());
    }

    @Test void onlyTheStepThatDecidesCanBeBlocked() {
        for (String limited : List.of("Send", "Status")) {
            flow("pay", step("Send", "POST"), step("Submit", "POST"), step("Status", "GET")); rows.clear(); sent.clear();
            functions.put("pay", functions.get("pay").withDecides("Submit")); int[] n = {0};
            Scenario scenario = scenario(List.of(Scenario.Block.repeat("8", List.of(pay().withBlocked("3", null)))));
            run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? 400 : step.equals(limited) && ++n[0] > 3 ? 429 : 200);
            is(CHECK, "Whole scenario", "8 refused tries, never blocked");
            is(CHECK, "Whole scenario", limited + " answered 429, but 2 Submit still answered as before");
        }
    }

    @Test void aTextThatWasNotCalculatedIsNoOkEvenWhenItWasAccepted() {
        flow("pay", needs(step("Submit", "POST"), "code")); functions.put("pay", new ProjectFunction("pay", "pay", "pay", Map.of("code", ProjectFunction.Slot.variable("code")), Map.of()));
        assertFalse(ScenarioPlanner.nearly("{{n}}" + "+1".repeat(2_000), Map.of("n", "1")));
        assertTrue(ScenarioPlanner.nearly("{{n}}" + "+1".repeat(990), Map.of("n", "1")), "no stack overflow");
        Scenario scenario = scenario(List.of(Scenario.Block.call("pay", null, Map.of("code", "{{n}}+1"))), new Scenario.Rule[]{money(Scenario.Compare.AT_LEAST, "-1000")}).withInputs(List.of(new Scenario.Input("n", "100", "")));
        scenario = scenario.withFunctions(List.of(new Scenario.Fn("pay", List.of("code"), List.of(), ""), new Scenario.Fn("balance", List.of(), List.of("money"), "")));
        run(scenario, setup(scenario), (step, who, values) -> { if (step.equals("Submit")) money[0] -= 100; return 200; });
        is(NO_ANSWER, "Whole scenario", "code was sent as the text \u201c100+1\u201d");
    }

    @Test void aBlockBeforeAnyTryWasJudgedMayBeOlder() {
        for (int page : List.of(429, 403)) {
            flow("pay", gives(step("Send", "POST"), "id"), needs(step("Submit", "POST"), "id")); rows.clear(); sent.clear(); int[] n = {0};
            Scenario scenario = scenario(List.of(Scenario.Block.repeat("5", List.of(pay().withBlocked("3", null)))));
            run(scenario, setup(scenario), (step, who, values) -> {
                if (step.equals("Submit")) return 429;
                if (++n[0] == 1) return page;
                values.put("id", "7"); return 200;
            });
            is(NO_ANSWER, "Whole scenario", "blocked at try 2 of 5 (429), but no try before it was accepted or refused by 2 Submit");
        }
    }

    @Test void aTryThatEndsBeforeTheStepThatDecidesWasNotJudged() {
        for (String allow : java.util.Arrays.asList("0", null)) for (boolean after : List.of(false, true)) {
            flow("pay", gives(step("Send", "POST"), "id"), needs(step("Submit", "POST"), "id")); rows.clear(); sent.clear(); int[] n = {0};
            Scenario scenario = scenario(List.of(Scenario.Block.repeat("8", List.of(pay().withAllow(allow).withBlocked("5", null)))));
            run(scenario, setup(scenario), (step, who, values) -> {
                if (step.equals("Submit")) return after && n[0] >= 3 ? 429 : 400;
                if (++n[0] > 3 && !after) return 429;
                values.put("id", "7"); return 200;
            });
            if (after) is(OK, "Whole scenario", "blocked at try 3 of 8 (429), after 2 refused tries");
            else is(NO_ANSWER, "Whole scenario", "try 4 of 8 ended at 1 Send (429), so 2 Submit was not sent and nobody judged that try");
        }
    }

    @Test void theBlockTextInAnAcceptedAnswerIsNoBlock() {
        for (String allow : java.util.Arrays.asList("0", null)) for (int then : List.of(400, 429)) {
            Scenario scenario = guess("5", "3", "locked"); int[] n = {0};
            scenario = scenario.withRun(List.of(Scenario.Block.repeat("5", List.of(pay().withBlocked("3", "locked").withAllow(allow)))));
            run(scenario, setup(scenario), (step, who, values) -> { boolean right = ++n[0] == 3; body = right ? "{\"token\":\"T\",\"locked\":false}" : "wrong"; return right ? 200 : n[0] > 3 ? then : 400; });
            is(NO_ANSWER, "Whole scenario", "the text that means blocked is in it, but the status says accepted");
        }
        body = "";
    }

    @Test void aServerThatCountsForTheAccountGoesOnAfterANewSession() {
        renew = who -> "";
        tries(guess("12", "3", null), 400, 400, 401, 400, 400, 401, 400, 400, 429); is(NO_ANSWER, "Whole scenario", "were refused with those before the sign-in in between");
        tries(guess("12", "3", null), 400, 401, 400, 429); is(OK, "Whole scenario", "was blocked at try 3 of 12");
    }

    @Test void anUnclearAnswerAfterTheBlockLeavesItOpen() {
        tries(guess("8", "3", null), 400, 400, 429, 503); is(NO_ANSWER, "Whole scenario", "but try 4 has no clear answer (503), so nothing shows whether the block held");
    }

    @Test void whatWasAllowedOfABlockNamesWhenItCame() {
        Map<String, List<String>> found = new java.util.LinkedHashMap<>();
        tries(guess("9", "3", null), 400, 400, 429, 400); found.put("in time", rows.getFirst().findings());
        tries(guess("9", "3", null), 400, 429, 400); assertEquals(found.get("in time"), rows.getFirst().findings(), "still in time");
        tries(guess("12", "3", null), 400, 400, 400, 400, 400, 429, 400); found.put("late", rows.getFirst().findings());
        is(CHECK, "Whole scenario", "it must be blocked after 3. And try 7 was answered as usual again");
        tries(guess("9", "4", null), 400, 400, 429, 400); found.put("other limit", rows.getFirst().findings());
        tries(guess("9", "3", null), 400, 400, 400, 400, 429); found.put("late, held", rows.getFirst().findings());
        assertEquals(4, new java.util.HashSet<>(found.values()).size(), found.toString());
    }

    @Test void whatWasAllowedCountsForTheInputsOfThatTime() {
        flow("pay", step("Submit", "POST")); rows.clear();
        Scenario scenario = scenario(List.of(pay().withAllow("0"))).withInputs(List.of(new Scenario.Input("amount", "1", "")));
        run(scenario, setup(scenario), (step, who, values) -> 200); Allowed allowed = Allowed.of(rows.getFirst(), ""); rows.clear();
        run(scenario, setup(scenario), (step, who, values) -> 200); assertEquals(OK, Allowed.judged(rows.getFirst(), List.of(allowed)).verdict()); rows.clear();
        run(scenario, setup(scenario).withInputs(Map.of("amount", "1000000")), (step, who, values) -> 200); assertEquals(PROVEN, Allowed.judged(rows.getFirst(), List.of(allowed)).verdict());
    }

    @Test void a429AfterABlockIsThatBlockAndTheGoodPartIsStillSaid() {
        guess("4", "2", null); Scenario.Block tries = Scenario.Block.repeat("4", List.of(pay().withBlocked("2", null)));
        tries(scenario(List.of(tries, call("approve").getFirst().withAllow("1"))), 400, 429, 429, 429, 429);
        is(NO_ANSWER, "Whole scenario", "1 Approve answered 429, but that proves nothing: pay was blocked with 429");
        is(NO_ANSWER, "Whole scenario", "pay was blocked at try 2 of 4 (429), after 1 refused try; at most 2 may come before the block");
        assertFalse(rows.getFirst().reasons().stream().anyMatch(line -> line.contains("to teach Corestra")), rows.toString());
    }

    @Test void anAcceptedTryIsWhatAcceptedJudges() {
        Scenario scenario = guess("6", "3", null);
        tries(scenario.withRun(List.of(Scenario.Block.repeat("6", List.of(pay().withBlocked("3", null).withAllow("0"))))), 400, 200, 429);
        is(PROVEN, "Whole scenario", "1 Submit was accepted (200), and it must be refused");
        tries(scenario.withRun(List.of(Scenario.Block.repeat("6", List.of(pay().withBlocked("3", null).withAllow("0"))))), 400, 400, 429);
        is(OK, "Whole scenario", "All 6 calls of pay were refused, as they must be");
    }

    @Test void afterABlockARefusalProvesNothing() {
        guess("4", "2", null); Scenario.Block tries = Scenario.Block.repeat("4", List.of(pay().withBlocked("2", null)));
        Scenario same = scenario(List.of(call("approve").getFirst().withAllow("0"), tries, call("approve").getFirst().withAllow("0")));
        tries(same, 403, 400, 429, 429, 429, 403);
        is(NO_ANSWER, "Whole scenario", "1 Approve was refused with 403, but that proves nothing: pay was blocked with 429 in “Whole scenario”, and that block may still hold");
        rows.clear(); tries(scenario(List.of(tries, call("approve").getFirst().withAllow("1"), call("approve").getFirst().withAllow("0"))), 400, 429, 429, 429, 200, 403);
        is(OK, "Whole scenario", "blocked at try 2 of 4");
        rows.clear(); int[] n = {0}; Scenario cases = scenario(List.of(Scenario.Block.vary("n", "1, 2", List.of(tries, call("approve").getFirst().withAllow("0")))));
        run(cases, setup(cases), (step, who, values) -> step.equals("Approve") ? 403 : ++n[0] < 3 ? 400 : 429);
        is(NO_ANSWER, "n = 2", "at try 1 of 4 (429)"); is(NO_ANSWER, "n = 2", "pay was blocked with 429 in “n = 2”");
    }

    @Test void theOkOfABlockIsNotTakenBackAtTheEnd() {
        guess("4", "2", null);
        Scenario scenario = scenario(List.of(Scenario.Block.vary("n", "1, 2", List.of(call("approve").getFirst(), Scenario.Block.repeat("4", List.of(pay().withBlocked("2", null)))))));
        int[] n = {0}; run(scenario, setup(scenario), (step, who, values) -> step.equals("Approve") ? 200 : ++n[0] % 4 == 1 ? 400 : 429);
        is(OK, "n = 1", "blocked at try 2 of 4"); is(OK, "n = 2", "blocked at try 2 of 4");
        assertEquals(2, rows.size(), rows.toString());
    }

    @Test void aBlockNeedsMoreTriesThanItAllowsAndAnOrder() {
        assertEquals(List.of(), problems(guess("4", "3", null)));
        for (var each : Map.of(guess("3", "3", null), "pay is called 3 times in one case, so nobody can see whether it is blocked after 3 refused tries",
                guess("9", "0", null), "a whole number, 1 or more", guess("9", "x", null), "a whole number, 1 or more", guess("9", null, "locked"), "“Or it contains” needs the number",
                scenario(List.of(pay().withBlocked("3", null))), "put the call into a Repeat",
                scenario(List.of(Scenario.Block.vary("n", "1..9", List.of(pay().withBlocked("3", null))))), "with one try, for every value",
                scenario(List.of(together("9", pay().withBlocked("3", null)))), "calls at the same time have no order",
                scenario(List.of(Scenario.Block.repeat("9", List.of(Scenario.Block.orders("2", List.of(pay().withBlocked("3", null))))))), "cannot be used inside Every order",
                scenario(List.of(change(Scenario.Change.SKIP).getFirst(), Scenario.Block.repeat("9", List.of(pay().withBlocked("3", null))))), "cannot be used with Change the flow").entrySet())
            assertTrue(problems(each.getKey()).stream().anyMatch(line -> line.contains(each.getValue())), each.getValue() + " in " + problems(each.getKey()));
        assertEquals(List.of(), problems(scenario(List.of(Scenario.Block.repeat("2", List.of(Scenario.Block.repeat("2", List.of(pay().withBlocked("3", null)))))))));
        Scenario open = guess("{{times}}", "{{most}}", null).withInputs(List.of(new Scenario.Input("times", "5", ""), new Scenario.Input("most", "5", "")));
        assertEquals(List.of(), problems(open));
        assertTrue(planner().estimate(open, setup(open)).problems().getFirst().contains("called 5 times in one case"), "the numbers of a test count too");
    }

    @Test void theTemplateGuessACodeAnswersTheQuestion() {
        flow("pay", needs(step("Submit", "POST"), "code")); functions.put("pay", new ProjectFunction("pay", "pay", "pay", Map.of("code", ProjectFunction.Slot.variable("code")), Map.of())); int[] n = {0};
        ask("guess-a-code", (step, who, values) -> !"000000".equals(values.get("code")) ? 200 : ++n[0] > 5 ? 429 : 400);
        is(OK, "Whole scenario", "guess was blocked at try 6 of 10 (429), after 5 refused tries");
        ask("guess-a-code", (step, who, values) -> 400);
        is(CHECK, "Whole scenario", "guess: 10 refused tries, never blocked; it must be blocked after 5");
        ask("guess-a-code", (step, who, values) -> 200);
        is(PROVEN, "Whole scenario", "it must be refused");
    }

    // --- found by the second round of checks

    /** Two equal calls at once: the second one's 200 was not looked at, and an accepted payment was sent again. */
    @Test void anAcceptedCallNextToAnEqualOneIsNeverSentAgain() {
        flow("pay", step("Submit", "POST")); renew = who -> ""; int[] n = {0};
        Scenario scenario = scenario(List.of(together("1", Scenario.Block.call("pay", null, Map.of()), Scenario.Block.call("pay", null, Map.of())).withAllow("1")), money(Scenario.Compare.AT_LEAST, "-10"));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Balance")) return 200;
            synchronized (n) { if (n[0]++ == 0) return 401; money[0] -= 10; return 200; }
        });
        is(NO_ANSWER, "Whole scenario", "1 of 2 calls at once answered 401");
        assertEquals(2, sent.stream().filter(line -> line.startsWith("Submit")).count(), sent.toString());
    }

    /** Only a case that used the coupon says whether the coupon still works. */
    @Test void aCaseWithoutTheRefusedFunctionConfirmsNothing() {
        for (boolean last : List.of(false, true)) {
            rows.clear(); money[0] = 100; int[] left = {1};
            flow("pay", step("Coupon", "POST")); flow("approve", step("Buy", "POST"));
            Scenario scenario = scenario(List.of(Scenario.Block.orders("2", last ? call("approve", "pay") : call("pay", "approve"))), money(Scenario.Compare.AT_MOST, "5"));
            run(scenario, setup(scenario), (step, who, values) -> {
                if (step.equals("Coupon")) { if (left[0]-- <= 0) return 403; money[0] += 5; }
                if (step.equals("Buy")) money[0]--;
                return 200;
            });
            is(NO_ANSWER, AT_END + "pay", "refused with 403");
            for (String label : List.of("pay → pay", "pay → approve", "approve → pay")) assertEquals(NO_ANSWER, rows.stream().filter(row -> row.label().equals(label)).reduce((a, b) -> b).orElseThrow().verdict(), label);
        }
    }

    @Test void aCallThatMustBeRefusedAndWasUsedUpBeforeIsNotPlainlyOk() {
        int[] left = {1};
        Scenario scenario = eachValue("1, 2", pay("{{n}}")).withRun(List.of(Scenario.Block.vary("n", "1, 2", List.of(Scenario.Block.call("approve", null, Map.of()), mustNot(pay("{{n}}"))))));
        run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") && left[0]-- <= 0 ? 403 : 200);
        is(PROVEN, "n = 1", "must be refused");
        is(CHECK, "n = 2", "Its refusal proves nothing: “n = 1” was refused as well when it was run again at the end");
    }

    @Test void differentCallsWithALimitOfTheirOwnThatAreAllRefusedProveNothing() {
        flow("pay", step("Submit", "POST"));
        Scenario scenario = scenario(List.of(together("1", Scenario.Block.call("pay", null, Map.of()).withAllow("1"), Scenario.Block.call("approve", null, Map.of()).withAllow("1"))));
        run(scenario, setup(scenario), (step, who, values) -> 403);
        is(NO_ANSWER, "Whole scenario", "All 2 calls at once were refused");
        rows.clear(); scenario = scenario(List.of(together("1", mustNot(Scenario.Block.call("pay", null, Map.of())), mustNot(Scenario.Block.call("approve", null, Map.of())))));
        run(scenario, setup(scenario), (step, who, values) -> 403);
        assertEquals(OK, apartFromProof(rows.getLast()), rows.toString());
    }

    @Test void aRaceWhoseOtherRoundsCouldNotBePreparedProvesNothing() {
        flow("pay", step("Order", "POST"), step("Submit", "POST")); int[] orders = {0}; Set<String> ready = java.util.Collections.synchronizedSet(new HashSet<>());
        Scenario scenario = scenario(List.of(together("5", Scenario.Block.call("pay", null, Map.of())).withAllow("1")));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Order")) { if (orders[0]++ > 0) return 403; values.put("order", "1"); return 200; }
            return values.containsKey("order") ? 200 : 400;
        });
        is(NO_ANSWER, "Whole scenario", "4 of 5 calls at once never had a chance: 1 Order");
    }

    @Test void whichOfMyDifferentCallsAtOnceMustBeRefusedIsForThePerson() {
        flow("pay", step("Submit", "POST"));
        for (List<Scenario.Block> calls : List.of(call("pay", "approve"), call("approve", "pay"))) {
            rows.clear(); Scenario scenario = scenario(List.of(together("1", calls.toArray(Scenario.Block[]::new)).withAllow("1")), Scenario.Rule.refused(Scenario.Who.ME));
            run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? 200 : 403);
            is(CHECK, "Whole scenario", "Only you know which of them must be refused");
            rows.clear(); // and once the user has said which, there is nothing left to ask
            scenario = scenario(List.of(together("1", calls.stream().map(call -> call.call().equals("approve") ? mustNot(call) : call).toArray(Scenario.Block[]::new))), Scenario.Rule.refused(Scenario.Who.ME));
            run(scenario, setup(scenario), (step, who, values) -> step.equals("Submit") ? 200 : 403);
            assertEquals(OK, apartFromProof(rows.getLast()), rows.toString());
        }
    }

    @Test void aLateBookingIsSeenByARuleOnWhereAValueEnds() {
        flow("pay", step("Submit", "POST")); late = 2_000; long[] at = {0};
        Scenario scenario = scenario(call("pay"), new Scenario.Rule(List.of(new Scenario.Term("balance", "money", "")), null, null, Scenario.Measure.END, Scenario.Compare.AT_LEAST, "0", null, null));
        run(scenario, setup(scenario), (step, who, values) -> {
            if (step.equals("Submit")) at[0] = System.nanoTime(); else if (at[0] > 0 && System.nanoTime() - at[0] > 700_000_000L) money[0] = -60;
            return 200;
        });
        is(PROVEN, "Whole scenario", "ended at -60");
    }

    @Test void aServerThatAnswers500ToEverythingEndsTheRun() {
        Scenario scenario = eachValue("1..200", mustNot(pay("{{n}}")));
        ScenarioRunner.Summary summary = run(scenario, setup(scenario), (step, who, values) -> 500);
        assertEquals(10, rows.size()); assertTrue(summary.note().contains("10 cases in a row went nowhere"), summary.toString());
        rows.clear(); // the balance is read each time, so the server is not broken: the last value is tried too
        Scenario withRule = withFunction(eachValue("1..12, -5", pay("{{n}}")), new Scenario.Fn("balance", List.of(), List.of("money"), "")).withRules(List.of(money(Scenario.Compare.AT_MOST, "0")));
        run(withRule, setup(withRule), (step, who, values) -> { if (step.equals("Balance")) return 200; if (!"-5".equals(values.get("value"))) return 500; money[0] += 5; return 200; });
        is(PROVEN, "n = -5", "changed by +5");
        rows.clear(); // one value it does handle: the others are findings, however many
        run(scenario, setup(scenario), (step, who, values) -> "1".equals(values.get("value")) ? 403 : 500);
        assertTrue(rows.size() >= 200, rows.size() + "");
    }
}
