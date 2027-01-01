package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.*;
import dev.nquangit.corestra.flow.execution.ExecutionFailureType;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import org.junit.jupiter.api.Test;

import java.util.*;

import static dev.nquangit.corestra.scenario.ScenarioResult.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

/** Lists of values, tests that only observe, and long runs, on a small server. */
class ScenarioListsTest {
    /** Answers one request with a status (0 = no answer); may put values. */
    private interface Server { int answer(String function, String who, Map<String, String> values); }

    private final Map<String, FlowDefinition> flows = new HashMap<>();
    private final Map<String, ProjectFunction> functions = new LinkedHashMap<>();
    private final List<String> sent = java.util.Collections.synchronizedList(new ArrayList<>());
    private final Map<Integer, ScenarioResult> rows = new LinkedHashMap<>();
    private final Map<String, List<String>> lists = new LinkedHashMap<>();
    private Set<String> only;
    private long late;

    /** A function of one request; what it takes and gives are variables of the same name. */
    private void function(String name, String method, List<String> params, String... returns) {
        flows.put(name, new FlowDefinition(name, name, "", true, List.of(new FlowStep(name, name, true, "", new StoredRequestTemplate(method, "https", "shop.test", 443, "/" + name, List.of(), ""), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW)), null, null, null));
        Map<String, ProjectFunction.Slot> in = new LinkedHashMap<>(), out = new LinkedHashMap<>();
        params.forEach(each -> in.put(each, ProjectFunction.Slot.variable(each))); for (String each : returns) out.put(each, ProjectFunction.Slot.variable(each));
        functions.put(name, new ProjectFunction(name, name, name, in, out));
    }
    private String answer = "";
    private ScenarioPlanner planner() { return new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id)), id -> false, () -> List.copyOf(functions.values())); }
    private ScenarioRunner runner(Server server) {
        FlowCaller caller = new FlowCaller() {
            @Override public Called call(FlowDefinition flow, String who, Map<String, String> variables) {
                Map<String, String> values = new HashMap<>(variables); String name = flow.steps().getFirst().name();
                sent.add(name + "/" + who + (variables.isEmpty() ? "" : new TreeMap<>(variables)));
                int status = server.answer(name, who, values);
                return new Called(List.of(new StepExecutionRecord(name, "GET /" + name, "HTTP/1.1 " + status + " X\r\n\r\n" + answer, status, status > 0, "", 1, 1, Map.of(), status > 0 ? ExecutionFailureType.NONE : ExecutionFailureType.NO_RESPONSE)), values, status == 0 ? "no answer" : "");
            }
            @Override public String renew(String who) { return "no login"; }
        };
        ScenarioRunner runner = new ScenarioRunner(planner(), caller); runner.settleMillis = 0; runner.lateMillis = late;
        return runner;
    }
    private ScenarioRunner.Summary run(Scenario scenario, ScenarioSetup setup, Server server) {
        rows.clear(); sent.clear();
        return runner(server).run(scenario, setup, only, row -> rows.put(row.number(), row), ignored -> { });
    }
    private static ScenarioSetup setup(Scenario scenario) {
        Map<String, ScenarioSetup.Passed> passed = new HashMap<>();
        scenario.functions().forEach(fn -> passed.put(fn.name(), new ScenarioSetup.Passed(fn.name(), Map.of())));
        return ScenarioSetup.empty().withFunctions(passed).withPeople("alice", "bob");
    }
    private static final Scenario.Fn PAY = new Scenario.Fn("pay", List.of("id"), List.of(), ""), BALANCE = new Scenario.Fn("balance", List.of(), List.of("money"), "");
    private static Scenario scenario(List<Scenario.Fn> functions, List<Scenario.Block> run, Scenario.Rule... rules) { return new Scenario("scenario", 1, "s", "S", "", functions, List.of(), run, List.of(rules)); }
    private static Scenario.Block pay(String id) { return Scenario.Block.call("pay", null, Map.of("id", id)); }
    private static Scenario.Block balance() { return Scenario.Block.call("balance", null, Map.of()); }
    private static Scenario.Block each(String name, String values, Scenario.Block... inside) { return Scenario.Block.vary(name, values, List.of(inside)); }
    private void shop() { function("pay", "POST", List.of("id")); function("balance", "GET", List.of(), "money"); function("list_orders", "GET", List.of(), "ids"); }
    private ScenarioResult row(String label) { return rows.values().stream().filter(row -> row.label().equals(label)).findFirst().orElseThrow(() -> new AssertionError(label + " in " + rows.values())); }
    private void is(ScenarioResult.Verdict verdict, String label, String reason) {
        ScenarioResult row = row(label);
        assertEquals(verdict, row.verdict(), row.toString());
        assertTrue(String.join(" | ", row.reasons()).contains(reason), row.reasons().toString());
    }
    private List<String> problems(Scenario scenario, ScenarioSetup setup) { return planner().estimate(scenario, setup).problems(); }
    private void problem(Scenario scenario, String part) { List<String> all = problems(scenario, setup(scenario)); assertTrue(all.stream().anyMatch(line -> line.contains(part)), all.toString()); }
    private void fine(Scenario scenario) { assertEquals(List.of(), problems(scenario, setup(scenario))); }

    // --- observed

    @Test void withoutARuleEveryCaseIsShownAndNeverJudged() {
        shop(); Scenario scenario = scenario(List.of(PAY), List.of(each("id", "1, 2, 3, 4, 5", pay("{{id}}"))));
        fine(scenario); assertTrue(planner().estimate(scenario, setup(scenario)).notes().contains("No rule: every case is shown as Observed"));
        run(scenario, setup(scenario), (name, who, values) -> switch (values.get("id")) { case "1" -> 200; case "2" -> 403; case "3" -> 500; case "4" -> 0; default -> 302; });
        is(OBSERVED, "id = 1", "Accepted (200)"); is(OBSERVED, "id = 2", "Refused (403)"); is(OBSERVED, "id = 3", "Server error 500 on this value");
        is(NO_ANSWER, "id = 4", "no answer"); is(OBSERVED, "id = 5", "Answered 302");
        assertTrue(rows.values().stream().noneMatch(row -> row.verdict() == OK || row.verdict() == PROVEN || row.verdict() == CHECK), rows.values().toString());
    }

    @Test void anObservedCaseTellsWhatAValueDid() {
        shop(); Scenario scenario = scenario(List.of(PAY, BALANCE), List.of(balance(), pay("7"), balance())); int[] money = {100};
        run(scenario, setup(scenario), (name, who, values) -> { if (name.equals("pay")) money[0] -= 10; else values.put("money", "" + money[0]); return 200; });
        is(OBSERVED, "Whole scenario", "balance: accepted (200) × 2; pay: accepted (200)"); is(OBSERVED, "Whole scenario", "balance.money: 100 → 90");
        assertEquals(List.of(new ScenarioResult.Value("balance.money", "100", "90")), row("Whole scenario").values());
    }

    @Test void withARuleOrSomethingThatIsJudgedWithoutOneNothingIsObserved() {
        shop();
        for (Scenario scenario : List.of(scenario(List.of(PAY), List.of(pay("1")), Scenario.Rule.refused(Scenario.Who.ME)), scenario(List.of(PAY), List.of(pay("1").withAllow("0"))), scenario(List.of(PAY), List.of(Scenario.Block.mutate("pay", List.of(Scenario.Change.REPEAT)).withArgs(Map.of("id", "1")))))) {
            assertFalse(ScenarioPlanner.observes(scenario));
            run(scenario, setup(scenario), (name, who, values) -> 200);
            assertFalse(rows.isEmpty()); assertTrue(rows.values().stream().noneMatch(row -> row.verdict() == OBSERVED), rows.values().toString());
        }
    }

    @Test void aRefusalSeenBeforeTheServerRefusedEverythingIsNoObservation() {
        shop(); Scenario scenario = scenario(List.of(PAY), List.of(each("id", "1, 2, 3", pay("{{id}}")))); int[] count = {0};
        run(scenario, setup(scenario), (name, who, values) -> ++count[0] == 1 ? 200 : 403);
        is(NO_ANSWER, "id = 2", "Its refusal proves nothing"); is(OBSERVED, "id = 1", "Accepted");
    }

    @Test void aReportSaysThatNobodyJudgedAndHowManyRequestsItLeavesOut() {
        shop(); Scenario scenario = scenario(List.of(PAY), List.of(each("id", "1..60", pay("{{id}}"))));
        var summary = run(scenario, setup(scenario), (name, who, values) -> 200);
        String report = ScenarioReport.run("S", "", summary, List.copyOf(rows.values()));
        assertTrue(report.contains("not whether it is right"), report); assertTrue(report.contains("The requests of 10 more observed cases are not in this report"), report);
    }

    // --- values that belong together, in one case, in a check, without a default

    private static final Scenario.Fn LOGIN = new Scenario.Fn("login", List.of("user", "password"), List.of(), "");
    private Scenario login(String names, String values) { function("login", "POST", List.of("user", "password")); return scenario(List.of(LOGIN), List.of(each(names, values, Scenario.Block.call("login", null, Map.of("user", "{{user}}", "password", "{{password}}"))))); }

    @Test void valuesThatBelongTogetherAreTakenTwoByTwo() {
        Scenario scenario = login("user, password", "ann, 1\nbob, \"2, 3\"\n\nroot, toor"); fine(scenario);
        assertEquals(3, planner().estimate(scenario, setup(scenario)).cases());
        run(scenario, setup(scenario), (name, who, values) -> 200);
        assertEquals(List.of("login/alice{password=1, user=ann}", "login/alice{password=2, 3, user=bob}", "login/alice{password=toor, user=root}"), sent);
        assertEquals(List.of("user = ann, password = 1", "user = bob, password = 2, 3", "user = root, password = toor"), rows.values().stream().map(ScenarioResult::label).toList());
    }

    @Test void aLineThatDoesNotComeOutEvenIsNamed() {
        problem(login("user, password", "ann, 1\nbob\nroot, toor, x"), "The line “bob” has 1 value, and each case needs 2: user, password");
        problem(login("user, password", "ann, 1, bob"), "The line “ann, 1, bob” has 3 values");
        problem(login("user, user", "ann, 1"), "Duplicate"); problem(login("user, ", "ann, 1"), "Invalid For each value name");
        Scenario typed = login("user, password", "{{list}}").withInputs(List.of(new Scenario.Input("list", "", "")));
        assertEquals(List.of(), ScenarioPlanner.problems(typed));
        assertTrue(problems(typed, setup(typed).withInputs(Map.of("list", "ann, 1\nbob"))).toString().contains("The line “bob” has 1 value"));
        assertEquals(List.of(), problems(typed, setup(typed).withInputs(Map.of("list", "ann, 1\nbob, 2"))));
    }

    @Test void inOneCaseEveryValueIsTriedOneAfterTheOtherAndNamed() {
        shop(); Scenario scenario = scenario(List.of(PAY), List.of(each("v", "10, \"\", 30", pay("{{v}}").withAllow("1")).withOneCase(true))); fine(scenario);
        var plan = planner().estimate(scenario, setup(scenario)); assertEquals(1, plan.cases()); assertEquals(3, plan.requests());
        run(scenario, setup(scenario), (name, who, values) -> 200);
        assertEquals(List.of("1 pay · #1 v = 10", "1 pay · #2 v = \"\"", "1 pay · #3 v = 30"), row("Whole scenario").sent().stream().map(ScenarioResult.Sent::step).toList());
        is(CHECK, "Whole scenario", "3 of 3 calls"); // counted like a Repeat
    }

    @Test void inOneCaseABlockAfterRefusedTriesIsSeen() {
        shop(); Scenario scenario = scenario(List.of(PAY), List.of(each("v", "1..6", pay("{{v}}").withBlocked("3", null)).withOneCase(true))); fine(scenario); int[] tries = {0};
        run(scenario, setup(scenario), (name, who, values) -> ++tries[0] > 3 ? 429 : 401 + 2);
        assertEquals(OK, row("Whole scenario").verdict(), row("Whole scenario").toString());
        tries[0] = -100; run(scenario, setup(scenario), (name, who, values) -> 403);
        is(CHECK, "Whole scenario", "never blocked");
        problem(scenario.withRun(List.of(scenario.run().getFirst().withOneCase(false))), "put the call into a Repeat");
    }

    @Test void inOneCaseAServerErrorNamesItsValueAndOtherListsStillMakeCases() {
        shop(); Scenario scenario = scenario(List.of(PAY), List.of(each("id", "a, b", each("v", "1, null", pay("{{id}}{{v}}")).withOneCase(true)))); fine(scenario);
        run(scenario, setup(scenario), (name, who, values) -> values.get("id").endsWith("null") ? 500 : 200);
        assertEquals(2, rows.size()); is(OBSERVED, "id = b", "pay: accepted (200); pay: server error 500 with id = b, v = null");
    }

    @Test void inOneCaseHasItsLimits() {
        shop(); problem(scenario(List.of(PAY), List.of(each("v", "1..201", pay("{{v}}")).withOneCase(true))), "at most 200 values");
        problem(scenario(List.of(PAY, BALANCE), List.of(each("v", "1..3", pay("{{v}}")).withOneCase(true)), Scenario.Rule.change("balance", "money", Scenario.Compare.AT_LEAST, "{{v}}", Scenario.When.ALWAYS)), "{{v}} has no value in a check: it only exists inside its “All of them in one case”");
    }

    @Test void aCheckCalculatesWithTheTriedValue() {
        shop(); Scenario scenario = scenario(List.of(PAY, BALANCE), List.of(each("n", "10, 20, 30", pay("{{n}}"))), Scenario.Rule.change("balance", "money", Scenario.Compare.EXACTLY, "0 - {{n}}", Scenario.When.ALWAYS)); fine(scenario); int[] money = {1000};
        run(scenario, setup(scenario), (name, who, values) -> { if (name.equals("pay")) money[0] -= values.get("id").equals("20") ? 1 : Integer.parseInt(values.get("id")); else values.put("money", "" + money[0]); return 200; });
        assertEquals(List.of(OK, PROVEN, OK), List.of(row("n = 10").verdict(), row("n = 20").verdict(), row("n = 30").verdict()), rows.values().toString());
        Scenario.Rule asks = new Scenario.Rule(List.of(new Scenario.Term("pay", "x", "", null)), null, Map.of("id", "{{n}}"), null, Scenario.Compare.AT_MOST, "0", null, null);
        problem(scenario.withFunctions(List.of(new Scenario.Fn("pay", List.of("id"), List.of("x"), ""))).withRules(List.of(asks)), "cannot say which object a check reads");
    }

    @Test void aTriedValueIsOnlyALimitWhenItIsClearlyANumber() {
        shop(); int[] money = {1000}; Server takesFive = (name, who, values) -> { if (name.equals("pay")) money[0] += 5; else values.put("money", "" + money[0]); return 200; };
        Scenario scenario = scenario(List.of(PAY, BALANCE), List.of(each("n", "1.000, 10%, 007, 3, 10, 2.5, x", pay("{{n}}"))), Scenario.Rule.change("balance", "money", Scenario.Compare.AT_MOST, "{{n}}", Scenario.When.ALWAYS));
        run(scenario, setup(scenario), takesFive);
        for (String odd : List.of("1.000", "10%", "007", "x")) is(NO_ANSWER, "n = " + odd, "is not a number that can be read for certain (" + odd + ")");
        is(PROVEN, "n = 3", ""); is(OK, "n = 10", ""); is(PROVEN, "n = 2.5", "");
        Scenario times = scenario.withRules(List.of(new Scenario.Rule(List.of(new Scenario.Term("balance", "money", "{{n}}")), null, null, null, Scenario.Compare.AT_MOST, "4", null, null)));
        run(times, setup(times), takesFive); is(NO_ANSWER, "n = 10%", "The factor of money is not a number that can be read for certain (10%)"); is(PROVEN, "n = 3", "");
    }

    @Test void aListWithoutADefaultIsAskedOfTheTest() {
        shop(); Scenario scenario = scenario(List.of(PAY), List.of(each("id", "{{ids}}", pay("{{id}}")))).withInputs(List.of(new Scenario.Input("ids", "", "")));
        assertEquals(List.of(), ScenarioPlanner.problems(scenario)); assertEquals(List.of("Enter the values of “ids”"), problems(scenario, setup(scenario)));
        assertEquals(List.of(), problems(scenario, setup(scenario).withInputs(Map.of("ids", "1, 2"))));
        assertTrue(problems(scenario, setup(scenario).withInputs(Map.of("ids", "5..1 step 1"))).toString().contains("wrong way"));
    }

    @Test void aFileKeepsWhatIsTriedInOneCase() throws Exception {
        shop(); Scenario scenario = scenario(List.of(PAY), List.of(each("v", "1, 2", pay("{{v}}")).withOneCase(true))); String yaml = ScenarioFolder.write(scenario);
        assertTrue(yaml.contains("version: 3") && yaml.contains("in-one-case: true"), yaml); assertTrue(ScenarioFolder.read(yaml).run().getFirst().oneCase());
        assertThrows(java.io.IOException.class, () -> ScenarioFolder.read(yaml.replace("in-one-case: true\n", "").replace("- call: pay", "- in-one-case: true\n    call: pay").replace("- call: \"pay\"", "- in-one-case: true\n    call: \"pay\"")));
    }

    // --- lists from a function

    private static final Scenario.Fn ORDERS = new Scenario.Fn("list_orders", List.of(), List.of("ids"), "");
    private Scenario everyOrder(String values) { shop(); return scenario(List.of(PAY, ORDERS), List.of(each("id", values, pay("{{id}}")))); }
    private static Server orders(String ids) { return (name, who, values) -> { if (name.equals("list_orders")) values.put("ids", ids); return 200; }; }
    private ScenarioRunner.Summary read(Scenario scenario, ScenarioSetup setup, Server server) {
        rows.clear(); sent.clear();
        return runner(server).run(scenario, setup, only, lists, row -> rows.put(row.number(), row), ignored -> { });
    }

    @Test void aListIsReadOnceWhenTheRunStarts() {
        Scenario scenario = everyOrder("each(list_orders.ids), 99"); fine(scenario);
        var plan = planner().estimate(scenario, setup(scenario)); assertEquals(2, plan.cases()); assertEquals(3, plan.requests());
        assertTrue(plan.notes().stream().anyMatch(line -> line.startsWith("list_orders.ids is read when the test runs")), plan.notes().toString());
        var summary = read(scenario, setup(scenario), orders("[7, \"8, 9\", null, 7, \"\", 1.50, {\"a\": 1}]"));
        assertEquals(List.of("list_orders/alice", "pay/alice{id=7}", "pay/alice{id=8, 9}", "pay/alice{id=1.50}", "pay/alice{id={\"a\":1}}", "pay/alice{id=99}"), sent);
        assertEquals(Map.of("each(list_orders.ids)", List.of("7", "8, 9", "1.50", "{\"a\":1}")), lists);
        assertEquals(6, summary.requests()); assertEquals("list_orders.ids: 3 blank or double values were left out", summary.note()); assertFalse(summary.doubtful());
    }

    @Test void chosenCasesRunAgainWithTheListTheyHad() {
        Scenario scenario = everyOrder("each(list_orders.ids up to 2)"); read(scenario, setup(scenario), orders("[1, 2, 3]")); assertEquals(List.of("1", "2"), lists.get("each(list_orders.ids up to 2)"));
        only = Set.of("id = 2"); read(scenario, setup(scenario), orders("[5, 6]")); assertEquals(List.of("pay/alice{id=2}"), sent);
        var made = runner(orders("")).caseFlow(scenario, setup(scenario), lists, "id = 2"); assertNotNull(made);
    }

    @Test void whatIsNoListOfJsonIsOneValueAndNoValueIsReadAsMoreThanItself() {
        Scenario orders = everyOrder("each(list_orders.ids)");
        for (String one : List.of("a, b", "{\"a\": [1]}")) { lists.clear(); var summary = read(orders, setup(orders), orders(one)); assertEquals("pay/alice{id=" + one + "}", sent.getLast()); assertEquals("list_orders.ids: what it gave is no JSON list, so all of it is one value", summary.note()); }
        for (String half : List.of("[1] x", " [1, 2")) { lists.clear(); assertEquals(ScenarioRunner.End.FAILED, read(orders, setup(orders), orders(half)).end()); is(NO_ANSWER, ScenarioRunner.NOTHING, "it starts like a JSON list, but cannot be read as one: " + half); assertEquals(1, sent.size()); }
        assertEquals(List.of("1E+500000000", "0.10", "100000"), ScenarioRunner.listed("[1e500000000, 0.10, 1e5]")); assertEquals(List.of("12345678901234567890", "true"), ScenarioRunner.listed("[12345678901234567890, true]"));
        List<String> odd = List.of("each(a.b)", "1..5", "5 * 3", "a, b", "x\ny", "'", "\"q\"", "(", " pad "); Scenario scenario = everyOrder("each(list_orders.ids)");
        var filled = ScenarioPlanner.filled(scenario, setup(scenario), Map.of("each(list_orders.ids)", odd));
        assertEquals(odd, ScenarioPlanner.values(filled.scenario().run().getFirst().values(), Map.of()));
    }

    private static final List<String> NAMES = List.of("{{id}}", "a {{ note }} b", "\\{{note}}", "\\\\{{note}}\"", "{{7*7}}", "\\{{7*7}}", "{{note}} * 2", "{{gone}}, \"'", "{{list_orders.ids}}", "C:\\x", "{{ }}", "1 * {{7*7}}");

    @Test void aNameInWhatAFunctionGaveStaysText() throws Exception {
        String answer = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(NAMES), live = "each(list_orders.ids)"; shop();
        for (String values : List.of(live, "{{ids}}")) {
            Scenario scenario = scenario(List.of(PAY, ORDERS), List.of(each("id", values, pay("{{id}}")))).withInputs(List.of(new Scenario.Input("note", "SECRET", ""), new Scenario.Input("ids", live, ""))); lists.clear();
            read(scenario, setup(scenario), orders(answer)); List<String> asked = List.copyOf(sent).subList(1, sent.size()); assertEquals(NAMES.stream().map(name -> "pay/alice{id=" + name + "}").toList(), asked, rows.values().toString());
            var kept = TriedValues.keep(scenario, setup(scenario), live, NAMES); read(kept.scenario(), kept.setup(), orders("[]")); assertEquals(asked, sent); // kept, they go out the same way
            var again = TriedValues.only(scenario, setup(scenario), List.copyOf(rows.values())); read(again.scenario(), again.setup(), orders("[]")); assertEquals(asked, sent);
        }
    }

    @Test void aTypedNameKeepsItsMeaning() {
        Map<String, String> context = Map.of("note", "x"); assertEquals(List.of("x", "a x", "{{note}}", "\\{{note}}", "\\\\x", "{{gone}}"), ScenarioPlanner.values("{{note}}, \"a {{note}}\", \\{{note}}, \"\\\\\\{{note}}\", \\\\{{note}}, \"{{gone}}\"", context));
        assertEquals("{{note}}", ScenarioPlanner.asItem("{{note}}")); assertEquals("\"\\{{note}}\"", ScenarioPlanner.asReadItem("{{note}}"));
        assertEquals(1, ScenarioPlanner.tuples(List.of("a", "b"), "{{note}}, \\{{gone}}", context).size());
    }

    @Test void aListThatGivesNothingEndsTheRunWithItsRequest() {
        Scenario scenario = everyOrder("each(list_orders.ids)");
        for (var each : Map.<Server, String>of(orders("[]"), "list_orders gave no ids (200)", (name, who, values) -> 403, "list_orders gave no ids: ", (name, who, values) -> 0, "list_orders gave no ids: ", (name, who, values) -> 200, "list_orders gave no ids").entrySet()) {
            lists.clear(); var summary = read(scenario, setup(scenario), each.getKey());
            assertEquals(ScenarioRunner.End.FAILED, summary.end()); assertEquals(1, rows.size()); is(NO_ANSWER, ScenarioRunner.NOTHING, each.getValue());
            assertEquals(1, row(ScenarioRunner.NOTHING).sent().size()); assertEquals(1, sent.size()); assertTrue(lists.isEmpty());
        }
    }

    @Test void aTestMayReadItsListFromAnyFunctionOfTheProject() {
        shop(); Scenario scenario = scenario(List.of(PAY), List.of(each("id", "{{ids}}", pay("{{id}}")))).withInputs(List.of(new Scenario.Input("ids", "", "")));
        ScenarioSetup setup = setup(scenario).withInputs(Map.of("ids", "each(list_orders.ids as other)"));
        assertEquals(List.of(), problems(scenario, setup)); read(scenario, setup, orders("[1]")); assertEquals(List.of("list_orders/bob", "pay/alice{id=1}"), sent);
        assertTrue(ScenarioPlanner.people(ScenarioPlanner.asked(scenario, setup)).contains(Scenario.Who.OTHER));
        for (var each : Map.of("each(nothing.ids)", "there is no function nothing", "each(list_orders.names)", "list_orders has no result names", "each(list_orders.ids as carol)", "no such person", "each(list_orders.ids upto 3)", "cannot be read").entrySet())
            assertTrue(problems(scenario, setup.withInputs(Map.of("ids", each.getKey()))).toString().contains(each.getValue()), problems(scenario, setup.withInputs(Map.of("ids", each.getKey()))).toString());
        assertTrue(problems(scenario, setup.withPeople("alice", "")).toString().contains("Choose who the other person is"));
        var now = runner(orders("[1, 1, 2]")).readList(LiveList.of("each(list_orders.ids)"), scenario, setup); assertEquals(List.of("1", "2"), now.values()); assertEquals(1, now.leftOut()); assertEquals(1, now.sent().size()); assertEquals("", now.problem());
        assertTrue(runner(orders("[]")).readList(LiveList.of("each(gone.ids)"), scenario, setup).problem().contains("there is no function gone"));
    }

    @Test void aListStandsOnlyWhereValuesAreTried() {
        shop(); Scenario scenario = scenario(List.of(PAY, ORDERS), List.of(pay("{{ids}}"))).withInputs(List.of(new Scenario.Input("ids", "each(list_orders.ids)", "")));
        problem(scenario, "only a For each value can take its values from it");
        problem(login("user, password", "each(list_orders.ids)"), "only works with typed values"); problem(everyOrder("each(list_orders.names)"), "list_orders has no result names");
        shop(); problem(scenario(List.of(PAY), List.of(each("id", "each(list_orders.ids)", pay("{{id}}")))), "the scenario has no function list_orders");
    }

    @Test void theListIsReadAfterTheResetAndWithinTheLimits() {
        Scenario scenario = everyOrder("each(list_orders.ids)"); function("reset", "POST", List.of());
        read(scenario, setup(scenario).withBefore("reset"), orders("[1, 2]")); assertEquals(List.of("reset/alice", "list_orders/alice", "reset/alice", "pay/alice{id=1}", "reset/alice", "pay/alice{id=2}"), sent);
        lists.clear(); var summary = read(scenario, setup(scenario).withBefore("reset").withLimits(1, 0), orders("[1, 2]")); assertEquals(ScenarioRunner.End.REQUEST_LIMIT, summary.end()); assertEquals(List.of("reset/alice"), sent);
        is(NO_ANSWER, ScenarioRunner.NOTHING, "was reached while list_orders.ids was read");
        lists.clear(); read(scenario, setup(scenario), orders("[" + "1,".repeat(3) + String.join(",", java.util.stream.IntStream.range(0, 10_001).mapToObj(String::valueOf).toList()) + "]")); is(NO_ANSWER, ScenarioRunner.NOTHING, "gave 10001 values");
    }

    // --- what nobody gives a value

    /** The function also takes these fields of its form, which the scenario does not know. */
    private void captured(String name, String method, String body, String... fields) {
        ProjectFunction known = functions.get(name); Map<String, ProjectFunction.Slot> in = new LinkedHashMap<>(known.params());
        for (String field : fields) in.put(field, new ProjectFunction.Slot(name, "REQUEST_FORM_FIELD", field));
        functions.put(name, new ProjectFunction(name, name, name, in, known.returns()));
        flows.computeIfPresent(name, (id, flow) -> new FlowDefinition(id, id, "", true, List.of(flow.steps().getFirst().withRequestTemplate(new StoredRequestTemplate(method, "https", "shop.test", 443, "/" + name, List.of("Content-Type: application/x-www-form-urlencoded"), body))), null, null, null));
    }

    @Test void aListReadAsSomebodyElseWithACapturedNameProvesNothing() {
        Scenario scenario = everyOrder("each(list_orders.ids as other), 9").withRules(List.of(REFUSED)); captured("list_orders", "POST", "user=alice&page=1", "user"); fine(scenario);
        assertTrue(planner().estimate(scenario, setup(scenario)).notes().stream().anyMatch(line -> line.startsWith("list_orders.ids is read as other with user as captured, alice")), planner().estimate(scenario, setup(scenario)).notes().toString());
        for (int again = 0; again < 2; again++) { // the second time with the list it had
            read(scenario, setup(scenario).withRecheck(true), orders("[1, 2]"));
            is(CHECK, "id = 1", "the list list_orders.ids was read as other, but with user as captured, alice"); assertTrue(row("id = 1").reasons().getFirst().contains("I was not refused"), row("id = 1").reasons().toString()); is(PROVEN, "id = 9", "I was not refused");
        }
        Scenario mine = everyOrder("each(list_orders.ids)").withRules(List.of(REFUSED)); captured("list_orders", "POST", "user=alice&page=1", "user", "page"); lists.clear();
        read(mine, setup(mine), orders("[1]")); is(PROVEN, "id = 1", "I was not refused"); assertTrue(planner().estimate(mine, setup(mine)).notes().toString().contains("user as captured, alice and page as captured, 1"));
    }

    @Test void aParameterTheScenarioDoesNotKnowIsNamed() {
        shop(); captured("pay", "POST", "otp=123456&note=x", "otp"); String said = "pay as other is sent with otp as captured, 123456, because the scenario gives no value for it";
        Scenario scenario = scenario(List.of(PAY), List.of(each("id", "1, 2", Scenario.Block.call("pay", Scenario.Who.OTHER, Map.of("id", "{{id}}")))), Scenario.Rule.refused(Scenario.Who.OTHER)); fine(scenario);
        assertTrue(planner().estimate(scenario, setup(scenario)).notes().contains(said), planner().estimate(scenario, setup(scenario)).notes().toString());
        run(scenario, setup(scenario), (name, who, values) -> values.get("id").equals("1") ? 200 : 403);
        is(CHECK, "id = 1", said); assertEquals(OK, row("id = 2").verdict(), row("id = 2").toString()); assertFalse(row("id = 2").reasons().contains(said));
        captured("pay", "POST", "note=x", "otp"); assertFalse(planner().estimate(scenario, setup(scenario)).notes().toString().contains("otp")); // the request has no such field
    }

    // --- long lists: the control on the way, broken once more, what is kept

    private Scenario orders(int from, int to, Scenario.Rule... rules) { shop(); return scenario(List.of(PAY), List.of(each("id", from + ".." + to, pay("{{id}}"))), rules); }
    private long count(ScenarioResult.Verdict verdict) { return rows.values().stream().filter(row -> row.verdict() == verdict).count(); }

    @Test void aControlThatFailsOnTheWayTakesTheRefusalsBackAndStops() {
        for (Scenario scenario : List.of(orders(1, 200), orders(1, 200, REFUSED))) { // the second: what was accepted broke a rule, so the control is a finding itself
            int[] asked = {0};
            var summary = run(scenario, setup(scenario).withRecheck(false), (name, who, values) -> ++asked[0] <= 60 ? values.get("id").equals("20") ? 403 : 200 : 403); // a firewall from the 61st request on
            assertEquals(ScenarioRunner.End.FAILED, summary.end()); assertTrue(summary.note().endsWith("100 cases were not tried"), summary.note());
            assertEquals(101, asked[0]); assertFalse(row("id = 20").verdict() == NO_ANSWER); is(NO_ANSWER, "id = 61", "was refused as well when it was run again after 100 cases"); is(NO_ANSWER, "id = 100", "Its refusal proves nothing");
            is(NO_ANSWER, "After 100 cases: id = " + (scenario.rules().isEmpty() ? 60 : 1), "");
        }
    }

    @Test void refusalsBeforeAGoodControlKeepTheirVerdict() {
        Scenario scenario = orders(1, 200); int[] asked = {0};
        var summary = run(scenario, setup(scenario), (name, who, values) -> ++asked[0] == 1 || values.get("id").equals("1") && asked[0] < 90 ? 200 : 403);
        is(OBSERVED, "After 50 cases: id = 1", "it does, so the refusals before it count"); is(OBSERVED, "id = 50", "Refused (403)"); is(NO_ANSWER, "id = 51", "after 100 cases"); assertTrue(summary.note().contains("100 cases were not tried"), summary.note());
        run(scenario, setup(scenario), (name, who, values) -> values.get("id").equals("1") ? 200 : 403);
        assertEquals(204, rows.size()); assertEquals(0, count(NO_ANSWER)); assertEquals(1, rows.values().stream().filter(row -> row.label().startsWith(ScenarioRunner.AT_END)).count());
        only = Set.of("After 50 cases: id = 1"); run(scenario, setup(scenario), (name, who, values) -> 200); assertEquals(List.of("id = 1"), rows.values().stream().map(ScenarioResult::label).toList());
    }

    @Test void aFailedControlAlsoSpeaksForServerErrorsSinceTheLastAcceptedCase() {
        for (Scenario scenario : List.of(orders(1, 6), orders(1, 6, REFUSED))) {
            int[] asked = {0}; Server breaks = (name, who, values) -> switch (++asked[0]) { case 1, 3 -> 200; case 2, 4 -> 500; default -> 403; }; boolean observed = scenario.rules().isEmpty();
            run(scenario, setup(scenario), breaks); String why = "The value may not be the reason: “id = " + (observed ? 3 : 1) + "” was refused as well when it was run again at the end";
            is(observed ? OBSERVED : CHECK, "id = 4", why); assertFalse(row("id = 4").reasons().getFirst().contains(why)); assertFalse(row("id = 2").reasons().toString().contains("may not be the reason"), row("id = 2").toString());
            asked[0] = 0; run(scenario, setup(scenario), (name, who, values) -> asked[0] == 6 ? 200 : breaks.answer(name, who, values)); assertFalse(rows.values().toString().contains("may not be the reason"));
        }
    }

    @Test void aShortListHasNoControlOnTheWay() {
        Scenario scenario = orders(1, 50); run(scenario, setup(scenario), (name, who, values) -> values.get("id").equals("1") ? 200 : 403);
        assertEquals(51, rows.size()); assertTrue(rows.containsKey(51) && rows.get(51).label().startsWith(ScenarioRunner.AT_END));
    }

    private static final Scenario.Rule REFUSED = Scenario.Rule.refused(Scenario.Who.ME);

    @Test void whatDoesNotBreakAgainIsForAPersonToJudge() {
        Scenario scenario = orders(1, 3, REFUSED); ScenarioSetup setup = setup(scenario).withRecheck(true); Set<String> once = new HashSet<>();
        assertTrue(planner().estimate(scenario, setup).notes().contains("A case that breaks a rule is run once more: up to 3 more requests if rules break"));
        run(scenario, setup, (name, who, values) -> switch (values.get("id")) { case "1" -> 200; case "2" -> once.add("2") ? 200 : 403; default -> 403; });
        is(PROVEN, "id = 1", "Broken again when run once more"); assertEquals(2, row("id = 1").sent().size());
        is(CHECK, "id = 2", "The second time: "); assertEquals("Broken once, but not when it was run again", row("id = 2").reasons().getFirst()); assertEquals(List.of(200, 403), row("id = 2").sent().stream().map(ScenarioResult.Sent::status).toList());
        assertEquals("1 pay · run again", row("id = 2").sent().getLast().step()); assertEquals(Map.of("id", "2"), row("id = 2").tried());
        run(scenario, setup(scenario), (name, who, values) -> 200); assertEquals(3, sent.size()); assertEquals(3, count(PROVEN)); // a short list: only when the test says so
        run(scenario, setup, (name, who, values) -> sent.stream().filter(each -> each.contains("id=1")).count() > 1 ? 0 : 200); is(PROVEN, "id = 1", "It could not be checked by running it once more: "); assertEquals("", row("id = 1").open());
    }

    @Test void aFindingWhoseSecondRunWasRefusedMakesNoRefusalCount() {
        for (int second : new int[]{403, 401}) {
            Scenario scenario = orders(1, 120, REFUSED); int[] asked = {0};
            var summary = run(scenario, setup(scenario), (name, who, values) -> ++asked[0] == 1 ? 200 : asked[0] == 2 ? second : 403);
            assertEquals(0, count(OK), rows.values().toString()); assertEquals(ScenarioRunner.End.FAILED, summary.end()); assertTrue(summary.note().contains("70 cases were not tried"), summary.note());
            is(second == 403 ? CHECK : PROVEN, "id = 1", second == 403 ? "Broken once" : "It could not be checked by running it once more: "); is(NO_ANSWER, "id = 2", "was refused as well when it was run again after 50 cases");
            Scenario few = orders(1, 3, REFUSED); asked[0] = 0;
            run(few, setup(few).withRecheck(true), (name, who, values) -> ++asked[0] == 1 ? 200 : asked[0] == 2 ? second : 403);
            assertEquals(0, count(OK), rows.values().toString()); is(CHECK, "id = 3", "Its refusal proves nothing");
        }
    }

    @Test void theControlTakesAFindingThatWentThroughTwiceFirst() {
        Scenario scenario = orders(1, 4, REFUSED); int[] first = {0};
        run(scenario, setup(scenario).withRecheck(true), (name, who, values) -> switch (values.get("id")) { case "1" -> ++first[0] == 1 ? 200 : 403; case "2" -> 200; default -> 403; });
        is(OK, "id = 4", ""); is(OK, "At the end: id = 2", "Accepted again");
    }

    @Test void aSecondRunWhoseValueMovesLateIsStillTheSameFinding() {
        shop(); late = 1_000; Scenario scenario = scenario(List.of(PAY, BALANCE), List.of(each("id", "1, 2, 3", pay("{{id}}"))), Scenario.Rule.change("balance", "money", Scenario.Compare.AT_LEAST, "0", Scenario.When.ALWAYS));
        Map<String, Integer> times = new HashMap<>(); int[] money = {1000}; long[] due = {0};
        run(scenario, setup(scenario).withRecheck(true), (name, who, values) -> {
            if (due[0] != 0 && System.nanoTime() > due[0]) { money[0] -= 10; due[0] = 0; }
            if (name.equals("balance")) values.put("money", "" + money[0]);
            else if (!values.get("id").equals("3")) { if (times.merge(values.get("id"), 1, Integer::sum) == 1) money[0] -= 10; else due[0] = System.nanoTime() + 300_000_000; }
            return 200;
        });
        is(PROVEN, "id = 1", "Broken again when run once more"); is(PROVEN, "id = 2", "Broken again when run once more"); is(OK, "id = 3", "");
        // the one look at a quiet case is used up by id = 3, and only the last finding is late the second time
        Scenario more = scenario.withRun(List.of(each("id", "1, 3, 2, 4", pay("{{id}}")))); times.clear(); money[0] = 1000; due[0] = 0;
        run(more, setup(scenario).withRecheck(true), (name, who, values) -> {
            if (due[0] != 0 && System.nanoTime() > due[0]) { money[0] -= 10; due[0] = 0; }
            if (name.equals("balance")) values.put("money", "" + money[0]);
            else if (Integer.parseInt(values.get("id")) < 3) { if (times.merge(values.get("id"), 1, Integer::sum) == 2 && values.get("id").equals("2")) due[0] = System.nanoTime() + 300_000_000; else money[0] -= 10; }
            return 200;
        });
        is(PROVEN, "id = 2", "Broken again when run once more"); is(OK, "id = 3", ""); is(OK, "id = 4", "");
    }

    @Test void aSecondRunThatShowsNothingLeavesTheFinding() {
        shop(); Scenario.Fn role = new Scenario.Fn("balance", List.of(), List.of("role"), ""); function("balance", "GET", List.of(), "role"); String[] now = {"user"};
        Scenario scenario = scenario(List.of(PAY, role), List.of(each("id", "admin", pay("{{id}}"))), new Scenario.Rule(List.of(new Scenario.Term("balance", "role", "")), null, null, Scenario.Measure.END, Scenario.Compare.IS, "user", null, null));
        run(scenario, setup(scenario).withRecheck(true), (name, who, values) -> { if (name.equals("pay")) now[0] = values.get("id"); else values.put("role", now[0]); return 200; });
        is(PROVEN, "id = admin", "It could not be checked by running it once more: "); is(PROVEN, "id = admin", "it was already “admin” before this case");
    }

    @Test void brokenOnceMoreIsDoneFiftyTimesAndAutomaticallyOnlyForLongLists() {
        Scenario scenario = orders(1, 60, REFUSED); var summary = run(scenario, setup(scenario), (name, who, values) -> 200);
        assertEquals(110, sent.size()); assertEquals(60, count(PROVEN)); is(PROVEN, "id = 51", "Not run once more"); assertTrue(summary.note().contains("Only the first 50 cases"), summary.note());
        run(scenario, setup(scenario).withRecheck(false), (name, who, values) -> 200); assertEquals(60, sent.size());
    }

    @Test void theResetRunsBeforeTheSecondTimeAndTheLimitStopsItInTheMiddle() {
        Scenario scenario = orders(1, 2, REFUSED); function("reset", "POST", List.of()); ScenarioSetup setup = setup(scenario).withRecheck(true).withBefore("reset");
        run(scenario, setup, (name, who, values) -> 200); assertEquals(List.of("reset/alice", "pay/alice{id=1}", "reset/alice", "pay/alice{id=1}"), sent.subList(0, 4));
        var summary = run(scenario, setup.withLimits(3, 0), (name, who, values) -> 200); assertEquals(ScenarioRunner.End.REQUEST_LIMIT, summary.end()); assertEquals(3, sent.size());
        assertEquals(1, rows.size()); is(PROVEN, "id = 1", "It was not run once more to the end"); assertEquals(3, row("id = 1").sent().size());
    }

    @Test void theLimitStopsTheControlOnTheWay() {
        Scenario scenario = orders(1, 200); var summary = run(scenario, setup(scenario).withLimits(50, 0), (name, who, values) -> values.get("id").equals("1") ? 200 : 403);
        assertEquals(ScenarioRunner.End.REQUEST_LIMIT, summary.end()); assertEquals(50, sent.size()); is(OBSERVED, "id = 50", "Not checked: whether");
    }

    @Test void callsAtTheSameTimeAreNotRunOnceMore() {
        shop(); Scenario scenario = scenario(List.of(PAY), List.of(Scenario.Block.repeat("3", List.of(pay("1"))).withTogether(true).withAllow("1")), REFUSED);
        run(scenario, setup(scenario).withRecheck(true), (name, who, values) -> 200); assertEquals(3, sent.size()); is(PROVEN, "Whole scenario", "");
    }

    @Test void changesOfTheFlowWithManyValuesStopWhenTheUnchangedFlowFailsTwice() {
        shop(); // an id in the path is what makes "sent as the other person" a change
        flows.computeIfPresent("pay", (id, flow) -> new FlowDefinition(id, id, "", true, List.of(flow.steps().getFirst().withRequestTemplate(new StoredRequestTemplate("POST", "https", "shop.test", 443, "/orders/1001/pay", List.of(), ""))), null, null, null));
        Scenario scenario = scenario(List.of(PAY), List.of(each("id", "1..60", Scenario.Block.mutate("pay", List.of(Scenario.Change.OTHER_PERSON)).withArgs(Map.of("id", "{{id}}"))))); int[] asked = {0};
        var summary = run(scenario, setup(scenario), (name, who, values) -> ++asked[0] <= 1 ? 200 : 403);
        assertEquals(ScenarioRunner.End.FAILED, summary.end()); assertTrue(asked[0] < 8, sent + " " + rows.values().stream().map(row -> row.label() + " " + row.verdict() + row.reasons()).toList()); assertTrue(summary.note().endsWith("cases were not tried"), summary.note());
    }

    @Test void everyCaseNamesTheValuesItTried() {
        Scenario scenario = login("user, password", "ann, 1\nbob, 2"); run(scenario, setup(scenario), (name, who, values) -> 200);
        assertEquals(Map.of("user", "bob", "password", "2"), row("user = bob, password = 2").tried());
        run(scenario, setup(scenario).withLimits(1, 0), (name, who, values) -> 200); assertTrue(rows.values().stream().allMatch(row -> row.tried().size() == 2), rows.values().toString());
    }

    @Test void tenThousandCasesRunInSecondsAndALateFindingHasItsTexts() {
        Scenario scenario = orders(1, 10_000, REFUSED); String page = "x".repeat(20_000);
        assertTimeout(java.time.Duration.ofSeconds(30), () -> run(scenario, setup(scenario).withRecheck(false).withLimits(50_000, 0), (name, who, values) -> { answer = page; return 200; })); answer = "";
        assertEquals(10_000, count(PROVEN)); var late = rows.get(9_000).sent().getFirst(); assertFalse(late.request().isBlank()); assertFalse(late.response().isBlank());
        long kept = rows.values().stream().flatMap(row -> row.sent().stream()).mapToLong(each -> each.request().length() + each.response().length()).sum(); assertTrue(kept < 60_000_000, "" + kept);
        assertTimeout(java.time.Duration.ofSeconds(30), () -> run(orders(1, 10_000), setup(scenario).withLimits(50_000, 0), (name, who, values) -> values.get("id").equals("1") ? 200 : 403)); assertEquals(0, count(NO_ANSWER));
    }

    // --- what was stored

    @Test void aStoredRunStaysSmallAndItsCasesAreFoundAgain() throws Exception {
        var json = dev.nquangit.corestra.persistence.StoredJson.mapper("test"); shop(); String big = "x".repeat(4_990) + "0123456789";
        Scenario scenario = scenario(List.of(PAY), List.of(each("id", "{{ids}}", pay("{{id}}"))), REFUSED).withInputs(List.of(new Scenario.Input("ids", "", ""), new Scenario.Input("note", big, "")));
        String many = String.join(", ", java.util.stream.IntStream.range(0, 300).mapToObj(i -> i + "y".repeat(20_000)).toList()) + ", long(100000), short"; ScenarioSetup setup = setup(scenario).withInputs(Map.of("ids", many)).withRecheck(false);
        var summary = run(scenario, setup, (name, who, values) -> 200); String text = json.writeValueAsString(new ScenarioRun(1, summary, List.copyOf(rows.values()), Map.of(), "").forStorage()); assertTrue(text.length() < 4_000_000, "" + text.length());
        List<ScenarioResult> stored = json.readValue(text, ScenarioRun.class).rows(); assertEquals(rows.values().stream().map(ScenarioResult::label).toList(), stored.stream().map(ScenarioResult::label).toList());
        for (String end : List.of("299y", "AAAA", "short")) {
            ScenarioResult row = stored.stream().filter(each -> each.label().startsWith("id = " + end)).findFirst().orElseThrow(); String value = end.equals("299y") ? "299" + "y".repeat(20_000) : end.equals("AAAA") ? "A".repeat(100_000) : end;
            assertEquals("", TriedValues.rest(row)); only = Set.of(row.label()); run(scenario, setup, (name, who, values) -> 200); assertEquals(List.of("pay/alice{id=" + value + "}"), sent);
            only = null; var again = TriedValues.only(scenario, setup, List.of(row)); run(again.scenario(), again.setup(), (name, who, values) -> 200); assertEquals(List.of("pay/alice{id=" + value + "}"), sent);
        }
        ScenarioResult cut = stored.stream().filter(each -> each.label().startsWith("id = 299y")).findFirst().orElseThrow();
        assertTrue(assertThrows(IllegalArgumentException.class, () -> TriedValues.only(scenario, setup.withInputs(Map.of("ids", "1")), List.of(cut))).getMessage().contains("too long to be stored whole"));
    }

    @Test void whatWasAllowedWithALongInputIsStillAllowed() {
        shop(); String big = "x".repeat(4_990) + "0123456789"; Scenario scenario = scenario(List.of(PAY), List.of(pay("1")), REFUSED).withInputs(List.of(new Scenario.Input("note", big, "")));
        run(scenario, setup(scenario), (name, who, values) -> 200); ScenarioResult row = row("Whole scenario"); String now = row.findings().stream().filter(each -> each.startsWith(Allowed.WITH)).findFirst().orElseThrow(); assertTrue(now.length() < 100, now);
        Allowed made = Allowed.of(row, ""); List<String> before = made.what().stream().map(each -> each.equals(now) ? Allowed.WITH + "note = " + big : each).toList();
        assertTrue(Allowed.of(row, List.of(new Allowed(made.key(), before, made.seen(), ""))).isPresent()); assertTrue(Allowed.of(row, List.of(made)).isPresent());
        assertTrue(Allowed.of(row, List.of(new Allowed(made.key(), before.stream().map(each -> each.replace("x0123", "y0123")).toList(), made.seen(), ""))).isEmpty());
    }

    @Test void whatWasStoredBeforeReadsTheSameAndWhatIsNewComesBack() throws Exception {
        var json = dev.nquangit.corestra.persistence.StoredJson.mapper("test"); Scenario scenario = orders(1, 2, REFUSED); ScenarioSetup setup = setup(scenario);
        var summary = run(scenario, setup, (name, who, values) -> 200); var now = new ScenarioRun(1, summary, List.copyOf(rows.values()), Map.of(), "", Map.of("each(a.b)", List.of("1")));
        assertEquals(now, json.readValue(json.writeValueAsString(now), ScenarioRun.class));
        com.fasterxml.jackson.databind.node.ObjectNode old = json.valueToTree(now); old.remove("lists"); old.get("rows").forEach(row -> ((com.fasterxml.jackson.databind.node.ObjectNode) row).remove("tried"));
        ScenarioRun read = json.treeToValue(old, ScenarioRun.class); assertEquals(Map.of(), read.lists()); assertEquals(Map.of(), read.rows().getFirst().tried()); assertEquals(PROVEN, read.rows().getFirst().verdict());
        com.fasterxml.jackson.databind.node.ObjectNode settings = json.valueToTree(setup.withRecheck(true)); assertEquals(setup.withRecheck(true), json.treeToValue(settings, ScenarioSetup.class)); settings.remove("recheck"); assertEquals(setup, json.treeToValue(settings, ScenarioSetup.class));
        Scenario file = scenario.withVersion(2); assertEquals(file.run(), ScenarioFolder.read(ScenarioFolder.write(file)).run());
        Scenario one = scenario(List.of(PAY), List.of(each("id", "1, 2", pay("{{id}}")).withOneCase(true))).withVersion(3); assertTrue(ScenarioFolder.write(one).contains("in-one-case: true")); assertEquals(one.run(), ScenarioFolder.read(ScenarioFolder.write(one)).run());
    }

    @Test void aCaseIsAboutTheRequestThatGetsTheValueNotTheOneBefore() {
        shop(); function("create_order", "POST", List.of(), "id"); Scenario.Fn create = new Scenario.Fn("create_order", List.of(), List.of("id"), "");
        for (Scenario.Rule[] rules : List.of(new Scenario.Rule[0], new Scenario.Rule[]{REFUSED})) {
            Scenario scenario = scenario(List.of(create, PAY), List.of(each("code", "A, B", Scenario.Block.call("create_order", null, Map.of()), pay("{{code}}"), Scenario.Block.call("create_order", null, Map.of()))), rules);
            run(scenario, setup(scenario), (name, who, values) -> name.equals("pay") ? 409 : 200);
            for (String label : List.of("code = A", "code = B")) assertEquals(409, row(label).sent().get(row(label).focus()).status());
            assertEquals("pay", FlowFit.subject(scenario));
        }
        Scenario plain = scenario(List.of(create, PAY), List.of(Scenario.Block.call("create_order", null, Map.of()), pay("1"))); assertEquals("create_order", FlowFit.subject(plain));
        run(plain, setup(plain), (name, who, values) -> 200); assertEquals(1, row("Whole scenario").focus(), "the call before it only prepares");
    }

    @Test void aServerThatOnlyFailsIsAlsoAskedForAnAcceptedCaseAgain() {
        Scenario scenario = orders(1, 4); int[] asked = {0};
        run(scenario, setup(scenario), (name, who, values) -> ++asked[0] == 1 ? 200 : 500);
        assertEquals(5, asked[0]); is(OBSERVED, "id = 4", "The value may not be the reason");
        asked[0] = 0; run(scenario, setup(scenario), (name, who, values) -> ++asked[0] == 1 || values.get("id").equals("1") ? 200 : 500);
        assertFalse(rows.values().toString().contains("may not be the reason")); assertFalse(rows.values().toString().contains("so the refusals"), "nothing was refused");
    }

    @Test void aLongTextIsCutBetweenItsCharactersAndKnownAgain() {
        for (String text : List.of("😀".repeat(200) + "x", "😀".repeat(300), "a" + "😀".repeat(4_000) + "bcdefghi😀")) {
            String brief = ScenarioRunner.brief(text, 200); assertTrue(ScenarioRunner.shortened(brief), brief); assertEquals(brief, ScenarioRunner.brief(brief, 60));
        }
    }

    @Test void aLongValueOfAListFromAFunctionIsFoundInWhatItGave() {
        String big = "k".repeat(5_000) + "end", live = "each(list_orders.ids)"; Scenario scenario = everyOrder(live);
        read(scenario, setup(scenario), orders("[\"" + big + "\", \"2\"]")); ScenarioResult row = rows.values().stream().filter(each -> each.label().startsWith("id = kk")).findFirst().orElseThrow();
        var made = TriedValues.only(scenario, setup(scenario), lists, List.of(row.withTried(Map.of("id", ScenarioRunner.brief(big, 200)))));
        assertEquals(List.of(big), ScenarioPlanner.values(made.scenario().run().getFirst().values(), Map.of()));
    }

    @Test void manyLongValuesAreFoundAtOnce() {
        shop(); List<String> all = java.util.stream.IntStream.range(0, 5_000).mapToObj(i -> i + "z".repeat(300)).toList(); Scenario scenario = scenario(List.of(PAY), List.of(each("id", String.join(", ", all), pay("{{id}}"))));
        List<ScenarioResult> chosen = all.subList(4_000, 5_000).stream().map(value -> new ScenarioResult(1, "id = " + ScenarioRunner.shown(Map.of("id", value), "id"), "", OBSERVED, List.of(), List.of(), List.of(), 0, List.of(), "", Map.of("id", ScenarioRunner.brief(value, 200)))).toList();
        var made = assertTimeout(java.time.Duration.ofSeconds(5), () -> TriedValues.only(scenario, setup(scenario), chosen));
        assertEquals(all.subList(4_000, 5_000), ScenarioPlanner.values(made.scenario().run().getFirst().values(), Map.of()));
    }

    @Test void aPrivateUseCharacterOfAValueStays() {
        assertEquals(List.of("a\uE000b", "{{x}}\uE000"), ScenarioPlanner.values("a\uE000b, \\{{x}}\uE000", Map.of()));
    }

    /** The value was accepted and nothing moved: a later refusal, meant or not, does not make that OK. */
    @Test void anAcceptedValueThatMovedNothingIsNeverOkBecauseALaterCallWasRefused() {
        shop(); function("cancel", "POST", List.of("id")); Scenario.Fn cancel = new Scenario.Fn("cancel", List.of("id"), List.of(), "");
        Scenario.Rule moves = Scenario.Rule.change("balance", "money", Scenario.Compare.NOT, "0", Scenario.When.ACCEPTED);
        Scenario.Block pay = pay("{{code}}"), again = pay("{{code}}").withAllow("0");
        Map<Scenario, ScenarioResult.Verdict> cases = new LinkedHashMap<>();
        cases.put(scenario(List.of(PAY, BALANCE), List.of(each("code", "A, FREE, B", pay, again)), moves), PROVEN);
        cases.put(scenario(List.of(PAY, BALANCE), List.of(each("code", "A, FREE, B", Scenario.Block.repeat("3", List.of(pay)))), moves), PROVEN);
        cases.put(scenario(List.of(PAY, BALANCE), List.of(each("code", "A, FREE, B", pay, pay.withAs(Scenario.Who.OTHER))), moves, Scenario.Rule.refused(Scenario.Who.OTHER)), PROVEN);
        cases.put(scenario(List.of(PAY, BALANCE), List.of(each("code", "A, FREE, B", Scenario.Block.repeat("3", List.of(pay)).withTogether(true).withAllow("1"), again)), moves), PROVEN);
        cases.put(scenario(List.of(PAY, BALANCE, cancel), List.of(each("code", "A, FREE, B", pay, Scenario.Block.call("cancel", null, Map.of("id", "{{code}}")))), moves), NO_ANSWER);
        cases.forEach((scenario, verdict) -> {
            int[] money = {100}; Set<String> paid = new HashSet<>();
            run(scenario, setup(scenario), (name, who, values) -> { synchronized (money) {
                if (name.equals("balance")) { values.put("money", "" + money[0]); return 200; }
                boolean free = values.get("id").equals("FREE");
                if (name.equals("cancel")) return free ? 409 : 200;
                if (who.equals("bob")) return 403;
                if (!paid.add(values.get("id"))) return 409;
                if (!free) money[0] -= 10;
                return 200;
            } });
            assertEquals(verdict, row("code = FREE").verdict(), scenario.run() + " " + rows.values());
        });
    }
    /** Nobody said that the first call only prepares: whether it should have moved the value is for a person to judge, or nobody knows. */
    @Test void anAcceptedCallThatIsNotMarkedAsPreparingIsNeverTakenForIt() {
        shop(); function("create_order", "POST", List.of("id")); Scenario.Fn create = new Scenario.Fn("create_order", List.of("id"), List.of(), "");
        Scenario.Rule moves = Scenario.Rule.change("balance", "money", Scenario.Compare.NOT, "0", Scenario.When.ACCEPTED);
        Scenario.Block value = pay("{{code}}"), other = value.withAs(Scenario.Who.OTHER), fixed = pay("1"), order = Scenario.Block.call("create_order", null, Map.of("id", "{{code}}"));
        Map<Scenario, ScenarioResult.Verdict> cases = new LinkedHashMap<>();
        cases.put(scenario(List.of(PAY, BALANCE), List.of(each("code", "A, BAD", fixed, other)), moves, Scenario.Rule.refused(Scenario.Who.OTHER)), CHECK); // the money never moved in the whole run
        cases.put(scenario(List.of(PAY, BALANCE), List.of(each("code", "A, BAD", value.withAllow("0"), fixed, fixed.withAllow("0"))), moves), PROVEN);
        cases.put(scenario(List.of(PAY, BALANCE), List.of(each("code", "A, BAD", fixed, value)), moves), NO_ANSWER);
        cases.put(scenario(List.of(PAY, BALANCE), List.of(each("code", "A, BAD", fixed.withMustAccept(true), value.withAllow("0"))), moves), PROVEN);
        cases.put(scenario(List.of(create, PAY, BALANCE), List.of(each("code", "A, BAD", order, value.withAllow("0"))), moves), CHECK);
        cases.put(scenario(List.of(create, PAY, BALANCE), List.of(each("code", "A, BAD", order, other)), moves, Scenario.Rule.refused(Scenario.Who.OTHER)), CHECK);
        cases.put(scenario(List.of(create, PAY, BALANCE), List.of(each("code", "A, BAD", order.withMustAccept(true), value)), moves), OK);
        function("cancel", "POST", List.of("id")); function("redeem", "GET", List.of("id"));
        Scenario.Fn cancel = new Scenario.Fn("cancel", List.of("id"), List.of(), ""), redeem = new Scenario.Fn("redeem", List.of("id"), List.of(), "");
        Scenario.Block after = Scenario.Block.call("cancel", null, Map.of("id", "{{code}}")), get = Scenario.Block.call("redeem", null, Map.of("id", "{{code}}"));
        cases.put(scenario(List.of(create, PAY, BALANCE, cancel), List.of(each("code", "A, BAD", order.withMustAccept(true), value.withAllow("0"), after)), moves), CHECK);
        cases.put(scenario(List.of(create, PAY, BALANCE, cancel), List.of(each("code", "A, BAD", order.withMustAccept(true), value.withAllow("0"), after.withMustAccept(true))), moves), OK);
        cases.put(scenario(List.of(redeem, PAY, BALANCE), List.of(each("code", "A, BAD", get, value)), moves), NO_ANSWER);
        Scenario.Block sure = Scenario.Block.call("cancel", null, Map.of("id", "1")).withMustAccept(true); // cancel for BAD is refused below
        cases.put(scenario(List.of(create, PAY, BALANCE, cancel), List.of(each("code", "A, BAD", order.withMustAccept(true), sure, after.withAllow("0"), value.withAllow("0"))), moves), NO_ANSWER);
        cases.put(scenario(List.of(redeem, PAY, BALANCE), List.of(each("code", "A, BAD", get, value.withAllow("0"))), moves), NO_ANSWER);
        cases.forEach((scenario, verdict) -> {
            int[] money = {100}; Set<String> paid = new HashSet<>(); boolean[] called = {false};
            run(scenario, setup(scenario), (name, who, values) -> {
                if (name.equals("balance")) { values.put("money", "" + money[0]); if (called[0]) paid.clear(); called[0] = false; return 200; } // the next case
                called[0] = true;
                if (name.equals("cancel") && sent.stream().filter(call -> call.startsWith("cancel") && call.contains("id=1}")).count() > 0 && values.get("id").equals("BAD")) return 403;
                if (!name.equals("pay")) return 200;
                if (values.get("id").equals("BAD") || who.equals("bob")) return 403;
                if (!paid.add(values.get("id"))) return 409;
                if (values.get("id").equals("A")) money[0] -= 10;
                return 200;
            });
            assertFalse(row("code = BAD").reasons().toString().contains("If create_order") && scenario.run().toString().contains("mustAccept=true"), "it is marked already");
            assertEquals(verdict, row("code = BAD").verdict(), row("code = BAD").reasons() + " " + sent + " " + scenario.run());
        });
    }
    /** pay cannot answer for a refund that always fails, so it is not sent once more for it. */
    @Test void noAcceptedCaseRunsAgainForACallItDoesNotMake() {
        shop(); function("refund", "POST", List.of("id")); Scenario.Fn refund = new Scenario.Fn("refund", List.of("id"), List.of(), "");
        Scenario scenario = scenario(List.of(PAY, refund), List.of(Scenario.Block.orders("1", List.of(pay("1"), Scenario.Block.call("refund", null, Map.of("id", "1"))))));
        run(scenario, setup(scenario), (name, who, values) -> name.equals("refund") ? 500 : 200);
        assertEquals(1, sent.stream().filter(call -> call.startsWith("pay")).count(), sent.toString());
    }
    @Test void aRuleForAcceptedCasesLeavesARefusedOneAloneAlsoAfterACallThatPreparedForIt() {
        shop(); function("create_order", "POST", List.of(), "id"); Scenario.Fn create = new Scenario.Fn("create_order", List.of(), List.of("id"), "");
        Scenario scenario = scenario(List.of(create, PAY, BALANCE), List.of(each("code", "SALE, A, FREE, B, THIEF", Scenario.Block.call("create_order", null, Map.of()).withMustAccept(true), pay("{{code}}"))),
                Scenario.Rule.change("balance", "money", Scenario.Compare.NOT, "0", Scenario.When.ACCEPTED)); int[] money = {100};
        run(scenario, setup(scenario), (name, who, values) -> switch (name) {
            case "balance" -> { values.put("money", "" + money[0]); yield 200; }
            case "pay" -> { String code = values.get("id"); if (code.equals("SALE")) money[0] -= 10; yield code.length() == 1 || code.equals("THIEF") ? 422 : 200; }
            default -> 201;
        });
        is(OK, "code = SALE", ""); is(PROVEN, "code = FREE", "did not change"); is(OK, "code = A", "It was not accepted"); is(OK, "code = B", "It was not accepted");
        Scenario least = scenario(List.of(create, PAY, BALANCE), List.of(each("code", "SALE, THIEF", Scenario.Block.call("create_order", null, Map.of()).withMustAccept(true), pay("{{code}}"))), Scenario.Rule.change("balance", "money", Scenario.Compare.AT_LEAST, "0", Scenario.When.ACCEPTED));
        run(least, setup(least), (name, who, values) -> { if (name.equals("balance")) values.put("money", "" + money[0]); if (name.equals("pay")) money[0] -= 10; return name.equals("pay") && values.get("id").equals("THIEF") ? 422 : 200; });
        assertFalse(row("code = THIEF").verdict() == OK, "the money is gone although the last call was refused");
    }
}
