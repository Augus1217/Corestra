package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.execution.ExecutionFailureType;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static dev.nquangit.corestra.scenario.ScenarioResult.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

/** "Rule broken" only on proof and "OK" only on evidence, on a small bank where one person creates a payment and another one approves it. */
class ScenarioProofTest {
    /** @param who alice or bob; @param values of the flow, to read and to give */
    private interface Server { int answer(String step, String who, Map<String, String> values); }
    private final Map<String, FlowDefinition> flows = new HashMap<>();
    private final Map<String, ProjectFunction> functions = new HashMap<>();
    private final Map<String, String> status = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    private final Map<Integer, ScenarioResult> rows = new TreeMap<>();
    private ScenarioRunner.Summary end;
    private String body = "{}";
    private int ids;

    private static final String CREATE = "  - call: create\n", APPROVE = "  - call: approve\n    with: {id: '{{create.id}}'}\n", REFUSED = "    allow: '0'\n", MUST = "    must-accept: true\n",
            APPROVED = "  - value:\n      - call: view\n        get: status\n    with: {id: '{{create.id}}'}\n    measure: end\n    must: is\n    than: APPROVED\n    when: always\n",
            PENDING = APPROVED.replace("than: APPROVED", "than: PENDING");

    @BeforeEach void bank() {
        function("create", "POST", List.of(), List.of("id")); function("approve", "POST", List.of("id"), List.of()); function("view", "GET", List.of("id"), List.of("status"));
    }
    private void function(String name, String method, List<String> params, List<String> returns) {
        FlowStep step = new FlowStep(name + "1", name, true, "", new StoredRequestTemplate(method, "https", "bank.test", 443, "/" + name, List.of("Content-Type: application/x-www-form-urlencoded"), method.equals("GET") ? "" : body), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
        flows.put(name, new FlowDefinition(name, name, "", true, List.of(step), null, null, null));
        functions.put(name, new ProjectFunction(name, name, name, slots(params), slots(returns)));
    }
    private static Map<String, ProjectFunction.Slot> slots(List<String> names) { Map<String, ProjectFunction.Slot> slots = new HashMap<>(); names.forEach(name -> slots.put(name, ProjectFunction.Slot.variable(name))); return slots; }

    /** The bank as it should be, except for {@code approve}. */
    private Server bank(Server approve) {
        return (step, who, values) -> switch (step) {
            case "create" -> { values.put("id", "p" + ++ids); status.put("p" + ids, "PENDING"); yield 200; }
            case "view" -> { values.put("status", status.getOrDefault(values.get("id"), "none")); yield 200; }
            case "approve" -> { int code = approve.answer(step, who, values); if (code == 200) status.put(values.get("id"), "APPROVED"); yield code; }
            default -> 200;
        };
    }
    private ScenarioPlanner planner() { return new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))); }
    private Scenario scenario(String run, String rules) {
        StringBuilder named = new StringBuilder();
        functions.values().stream().sorted(Comparator.comparing(ProjectFunction::name)).filter(each -> run.contains(": " + each.name() + "\n") || rules.contains(": " + each.name() + "\n")).forEach(each -> named.append("  - name: ").append(each.name()).append("\n    params: ").append(each.params().keySet()).append("\n    returns: ").append(each.returns().keySet()).append("\n"));
        try { return ScenarioFolder.read("corestra: scenario\nversion: 1\nid: p.x\nname: X\nfunctions:\n" + named + "run:\n" + run + (rules.isEmpty() ? "rules: []\n" : "rules:\n" + rules)); }
        catch (java.io.IOException bad) { throw new AssertionError(bad); }
    }
    private ScenarioSetup setup(Scenario scenario) {
        Map<String, ScenarioSetup.Passed> passed = new HashMap<>(); scenario.functions().forEach(each -> passed.put(each.name(), new ScenarioSetup.Passed(each.name(), Map.of())));
        return ScenarioSetup.empty().withFunctions(passed).withPeople("alice", "bob");
    }
    private void run(String run, String rules, Server server) {
        rows.clear(); sent.clear(); status.clear(); ids = 0; Scenario scenario = scenario(run, rules);
        FlowCaller caller = (flow, who, old) -> {
            Map<String, String> values = new HashMap<>(old); List<StepExecutionRecord> records = new ArrayList<>();
            for (FlowStep step : flow.steps()) {
                int code = server.answer(step.name(), who, values); sent.add(step.name() + "/" + who + " " + code);
                String request = step.requestTemplate().method() + " /" + step.name() + " HTTP/1.1\r\nHost: bank.test\r\nContent-Type: application/x-www-form-urlencoded\r\n\r\n" + step.requestTemplate().body();
                records.add(new StepExecutionRecord(step.id(), request, code == 0 ? "" : "HTTP/1.1 " + code + " X\r\n\r\n{}", code, code > 0, "", 1, 1, values, code > 0 ? ExecutionFailureType.NONE : ExecutionFailureType.NO_RESPONSE));
                if (code == 0) return new FlowCaller.Called(records, values, "no answer");
            }
            return new FlowCaller.Called(records, values, "");
        };
        ScenarioRunner runner = new ScenarioRunner(planner(), caller, (who, record) -> dev.nquangit.corestra.http.answer.Answer.byStatus(record.responseStatusCode()), id -> id);
        runner.settleMillis = 0; runner.lateMillis = 0;
        end = runner.run(scenario, setup(scenario), row -> rows.put(row.number(), row), ignored -> { });
    }
    private void is(ScenarioResult.Verdict verdict, int number, String... reasons) {
        ScenarioResult row = rows.get(number); assertNotNull(row, end.toString());
        assertEquals(verdict, row.verdict(), row.toString());
        for (String reason : reasons) assertTrue(String.join(" | ", row.reasons()).contains(reason), reason + " in " + row.reasons());
    }

    // --- must be accepted

    @Test void refusalsAfterAFailedControlAreNoVerdict() {
        run(CREATE + MUST + APPROVE + REFUSED, "", (step, who, values) -> 403);
        is(NO_ANSWER, 1, "create had to be accepted, but it was refused with 403, so nothing after it shows anything");
        run(CREATE + MUST + APPROVE + REFUSED, "", bank((step, who, values) -> 200));
        is(PROVEN, 1, "approve was accepted (200), and it must be refused");
    }

    @Test void aFailedControlNeverHidesAnAcceptedRequest() {
        run(CREATE + "  - call: approve\n    as: other\n    with: {id: '1'}\n" + REFUSED + "  - call: approve\n    with: {id: '2'}\n" + MUST, "", (step, who, values) -> who.equals("alice") && step.equals("approve") ? 403 : 200);
        is(PROVEN, 1, "approve as other was accepted (200), and it must be refused", "approve had to be accepted, but it was refused with 403. What is said above stands all the same");
        assertFalse(rows.get(1).reasons().toString().contains("nothing after it shows anything"), rows.toString());
    }

    @Test void aControlCannotAlsoHaveToBeRefused() {
        for (String other : List.of(REFUSED, "    blocked-after: '3'\n", "    ended-is-refused: true\n")) {
            Scenario scenario = scenario(CREATE + MUST + other, "");
            assertTrue(planner().estimate(scenario, setup(scenario)).problems().stream().anyMatch(line -> line.startsWith("create: it must be accepted, so ")), other);
        }
    }

    // --- a refusal needs a request that works

    @Test void aRefusalIsNoOkUntilTheSameFunctionWasAccepted() {
        run(CREATE + APPROVE + REFUSED, "", bank((step, who, values) -> 403));
        is(CHECK, 1, "approve was refused with 403, but no approve was accepted in this run, so the refusal may have another reason (closed for everybody, wrong session, broken request). Add a call of approve that must be accepted");
        assertEquals(OK, Allowed.judged(rows.get(1), List.of(Allowed.of(rows.get(1), "known"))).verdict(), "the user can still say it is fine");
        run(CREATE + APPROVE + REFUSED + "  - call: approve\n    as: other\n    with: {id: '{{create.id}}'}\n" + MUST, "", bank((step, who, values) -> who.equals("bob") ? 200 : 403));
        is(OK, 1);
    }

    @Test void theProofMayComeInALaterCaseOfTheRun() {
        String each = "  - vary: n\n    values: '1, 2, 3'\n    do:\n      - call: approve\n        with: {id: '{{n}}'}\n";
        String same = "  - value:\n      - call: view\n        get: status\n    with: {id: '1'}\n    measure: end\n    must: is-not\n    than: BROKEN\n    when: always\n";
        run(each, same, bank((step, who, values) -> values.get("id").equals("3") ? 200 : 403));
        is(OK, 1); is(OK, 2);
        run(each, same, bank((step, who, values) -> 403));
        is(CHECK, 1); is(CHECK, 3);
    }

    @Test void notFoundNeedsTheSameObjectToWork() {
        String other = "  - call: approve\n    as: other\n    with: {id: '7'}\n" + REFUSED, mine = "  - call: approve\n    with: {id: 'ID'}\n" + MUST;
        Server server = bank((step, who, values) -> who.equals("bob") ? 404 : 200);
        run(other + mine.replace("ID", "8"), "", server);
        is(CHECK, 1, "approve as other was refused with 404, but no approve with the same values was accepted in this run, so it may not exist any more");
        run(other + mine.replace("ID", "7"), "", server);
        is(OK, 1);
    }

    @Test void aRefusalAfterARefusedPreparationIsForAPerson() {
        String good = "  - call: approve\n    as: other\n    with: {id: '1'}\n" + MUST;
        Server server = (step, who, values) -> step.equals("create") ? 422 : who.equals("bob") ? 200 : 403;
        run(good + CREATE + "  - call: approve\n    with: {id: '1'}\n" + REFUSED, "", server);
        is(CHECK, 1, "1 approve was refused with 403, but before it 1 create was refused with 422, so that may be the only reason. Set “Must be accepted” at create");
        run(good + CREATE + MUST + "  - call: approve\n    with: {id: '1'}\n" + REFUSED, "", server);
        is(NO_ANSWER, 1, "create had to be accepted, but it was refused with 422");
    }

    @Test void aCapturedTokenMayBeTheReasonUntilItWasAccepted() {
        body = "csrf_token=old123&x=1"; function("approve", "POST", List.of("id"), List.of());
        String mine = "  - call: approve\n    with: {id: '1'}\n" + REFUSED;
        run(mine, "", bank((step, who, values) -> 403));
        is(NO_ANSWER, 1, "approve was refused with 403, but that proves nothing: it may be the CSRF check, because the token was sent as captured: csrf_token. Let the flow read the token itself");
        run(mine + "  - call: approve\n    as: other\n    with: {id: '1'}\n" + MUST, "", bank((step, who, values) -> who.equals("bob") ? 200 : 403));
        is(OK, 1, "The CSRF token was sent as captured (csrf_token). It was accepted from the other person");
        run(mine, "", bank((step, who, values) -> 404));
        is(CHECK, 1); assertFalse(rows.get(1).reasons().toString().contains("CSRF"), "404 is no answer to a bad token");
    }

    /** One case that was accepted does not vouch for the whole list: a firewall may have closed everything since. */
    @Test void refusalsAtTheEndOfAListNeedOneMoreAcceptedCase() {
        String list = "  - vary: n\n    values: '0..6'\n    do:\n      - call: approve\n        with: {id: '{{n}}'}\n        allow: '0'\n"; int[] n = {0};
        run(list, "", (step, who, values) -> ++n[0] <= 3 && values.get("id").equals("0") ? 200 : 403);
        is(PROVEN, 1, "approve was accepted (200), and it must be refused");
        for (int row = 2; row <= 7; row++) is(CHECK, row, "Its refusal proves nothing: “n = 0” was refused as well when it was run again at the end (403 on 1 approve)", "a firewall or a limit");
        is(NO_ANSWER, 8, "refused with 403"); assertEquals(8, sent.size());
        run(list, "", (step, who, values) -> values.get("id").equals("0") ? 200 : 403);
        for (int row = 2; row <= 7; row++) is(OK, row, "It was refused with 403");
        is(OK, 8, "Accepted again, so the refusals before it count. What was found in it is said at “n = 0”"); assertEquals(List.of(), rows.get(8).findings());
        ScenarioRun allowed = new ScenarioRun(1, end, List.copyOf(rows.values()), Map.of()).judgedBy(List.of(Allowed.of(rows.get(1), "wanted")));
        assertTrue(allowed.judged().stream().allMatch(row -> row.verdict() == OK), allowed.judged().toString());

        String money = "  - value:\n      - call: view\n        get: status\n    with: {id: 'x'}\n    measure: change\n    must: at-least\n    than: '0'\n    when: always\n";
        for (String later : List.of("70", "")) { // the same loss again but larger, and a balance nobody can read any more
            int[] paid = {0};
            run(list, money, (step, who, values) -> {
                if (step.equals("view")) { if (paid[0] == 2 && later.isEmpty()) return 500; values.put("status", paid[0] == 0 ? "100" : paid[0] == 1 ? "90" : later); return 200; }
                if (!values.get("id").equals("0")) return 403;
                paid[0]++; return 200;
            });
            is(PROVEN, 1); assertEquals(8, rows.size());
            is(later.isEmpty() ? NO_ANSWER : OK, 8, "Accepted again, so the refusals before it count"); assertEquals(List.of(), rows.get(8).findings());
        }

        String kept = "  - value:\n      - call: view\n        get: status\n    with: {id: 'x'}\n    measure: end\n    must: is-not\n    than: BROKEN\n    when: always\n"; int[] zero = {0};
        run(list, kept, (step, who, values) -> { // the second time it does something else as well
            if (step.equals("view")) { values.put("status", zero[0] > 1 ? "BROKEN" : "FINE"); return 200; }
            if (!values.get("id").equals("0")) return 403;
            zero[0]++; return 200;
        });
        is(PROVEN, 8, "Run once more to see whether “n = 0” still works: it does, so the refusals before it count", "BROKEN");
        Scenario scenario = scenario(list, "");
        assertEquals(List.of("When refusals are left at the end, one case that was accepted is run once more to see whether they count: up to 1 more request. It may be one that was accepted against a rule, so that is really sent once more"), planner().estimate(scenario, setup(scenario)).notes());
    }

    // --- a rule is broken only on proof

    @Test void aValueNobodyCouldMoveBreaksNoRule() {
        for (int code : List.of(401, 403, 0)) {
            run(CREATE + APPROVE, APPROVED, bank((step, who, values) -> code));
            is(NO_ANSWER, 1, "view.status of me ended as “PENDING”", "That proves nothing: 1 approve ");
        }
        run(CREATE + APPROVE, APPROVED, bank((step, who, values) -> { status.put(values.get("id"), "REJECTED"); return 201; }));
        is(PROVEN, 1, "ended as “REJECTED”");
    }

    @Test void anAcceptedRequestThatDidNothingIsForAPerson() {
        String must = CREATE + APPROVE + REFUSED;
        run(must, PENDING, bank((step, who, values) -> 201)); // 201: accepted, but this bank only books a 200
        is(CHECK, 1, "approve was accepted (201), and it must be refused", "But view.status stayed “PENDING”: look whether anything happened");
        run(must, PENDING, bank((step, who, values) -> 200));
        is(PROVEN, 1);
        run(must, "", bank((step, who, values) -> 201));
        is(PROVEN, 1, "approve was accepted (201), and it must be refused");
    }

    @Test void whenRefusedLooksAtTheLastCallThatChangesSomething() {
        function("money", "GET", List.of(), List.of("sum")); int[] sum = {0};
        String rule = "  - value:\n      - call: money\n        get: sum\n    measure: change\n    must: exactly\n    than: '0'\n    when: refused\n", proof = "  - call: approve\n    as: other\n    with: {id: '1'}\n";
        for (int taken : List.of(0, 5)) {
            run(proof + CREATE + "  - call: approve\n    with: {id: '1'}\n", rule, (step, who, values) -> {
                if (step.equals("money")) values.put("sum", "" + sum[0]);
                if (step.equals("create")) sum[0] += taken;
                return step.equals("approve") && who.equals("alice") ? 403 : 200;
            });
            if (taken == 0) is(OK, 1, "money.sum of me did not change");
            else is(CHECK, 1, "money.sum of me changed by +5", "was accepted before the refused call, so it may have done that");
        }
    }

    @Test void aTextWithACommaIsComparedWhole() {
        function("note", "GET", List.of(), List.of("text"));
        String rule = "  - value:\n      - call: view\n        get: status\n    with: {id: '1'}\n    measure: end\n    must: is\n    than: 'Paid, '\n    when: always\n";
        Server server = (step, who, values) -> { if (step.equals("note")) values.put("text", "Hanoi, Vietnam"); if (step.equals("view")) values.put("status", "Hanoi, Vietnam"); return 200; };
        for (String than : List.of("{{note.text}}", "Paris, {{note.text}}", "\"{{note.text}}\"")) {
            Scenario scenario = scenario("  - call: note\n" + CREATE, rule.replace("'Paid, '", "'" + than + "'")); assertEquals(List.of(), planner().estimate(scenario, setup(scenario)).problems());
            run("  - call: note\n" + CREATE, rule.replace("'Paid, '", "'" + than + "'"), server);
            assertNotEquals(PROVEN, rows.get(1).verdict(), than + rows); assertTrue(rows.get(1).reasons().getFirst().contains("ended as “Hanoi, Vietnam”"), rows.toString());
            run("  - call: note\n" + CREATE, rule.replace("'Paid, '", "'" + than + "'").replace("must: is", "must: is-not"), server);
            assertNotEquals(OK, rows.get(1).verdict(), than + rows);
        }
    }

    @Test void atMostIsTheSameOnTheCallAndOnTheBurst() {
        for (boolean together : List.of(true, false)) for (boolean outside : together ? List.of(true, false) : List.of(false)) {
            int[] taken = {0};
            run("  - repeat: '4'\n" + (together ? "    together: true\n" : "") + (outside ? "    allow: '2'\n" : "") + "    do:\n      - call: approve\n        with: {id: '1'}\n" + (outside ? "" : "        allow: '2'\n"), "",
                    (step, who, values) -> { synchronized (taken) { return ++taken[0] <= 2 ? 200 : 409; } });
            is(OK, 1);
        }
    }

    @Test void aReadingThatChangesSomethingIsSaid() {
        function("open", "POST", List.of(), List.of("total"));
        String rule = "  - value:\n      - call: open\n        get: total\n    measure: change\n    must: at-most\n    than: '5'\n    when: always\n";
        Scenario scenario = scenario(CREATE, rule); int[] total = {0};
        run(CREATE, rule, (step, who, values) -> { if (step.equals("open")) values.put("total", "" + ++total[0]); return 200; });
        is(OK, 1, "Reading a value of open sent open ", " in this case, and that changes something. Read the value with a function that only reads");
        ScenarioPlanner.Estimate estimate = planner().estimate(scenario, setup(scenario));
        assertTrue(estimate.notes().stream().anyMatch(line -> line.startsWith("Each look at a value of open sends open, which changes something: ")), estimate.toString());
        assertTrue(estimate.deciding().get("open") >= sent.stream().filter(line -> line.startsWith("open")).count(), estimate + " " + sent);
        assertEquals(Set.of("open"), estimate.again());
    }

    // --- nothing ends in silence

    @Test void anUnexpectedErrorInTheNormalRunIsARowWithTheReason() {
        String rule = "  - value:\n      - call: money\n        get: sum\n    measure: change\n    must: at-most\n    than: normal\n    when: accepted\n";
        function("money", "GET", List.of(), List.of("sum"));
        run("  - mutate: create\n    changes: [repeat]\n", rule, (step, who, values) -> { if (step.equals("create")) throw new IllegalStateException("socket closed"); values.put("sum", "1"); return 200; });
        is(NO_ANSWER, 1, "An unexpected error ended this case: socket closed");
        assertEquals(ScenarioRunner.End.FAILED, end.end()); assertTrue(end.note().contains("socket closed"), end.note());
    }
}
