package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.*;
import dev.nquangit.corestra.flow.execution.ExecutionFailureType;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.diff.DiffIgnoreRules;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ScenarioRunnerTest {
    /** Without the wait for late values. */
    private static ScenarioRunner runner(ScenarioPlanner planner, FlowCaller caller) {
        ScenarioRunner runner = new ScenarioRunner(planner, caller);
        runner.lateMillis = 0;
        return runner;
    }

    @Test void bundledTemplatesReadAndValidate() throws Exception {
        for (String name : List.of("break-the-flow.yaml", "swap-people.yaml", "odd-amounts.yaml", "broken-values.yaml", "currency-rounding.yaml",
                "same-time.yaml", "used-value-again.yaml", "profit-loop.yaml", "guess-a-code.yaml", "approve-own-request.yaml", "both-roles.yaml", "skip-approval.yaml", "edit-after-approval.yaml")) {
            try (InputStream in = getClass().getResourceAsStream("/scenarios/" + name)) {
                assertNotNull(in, name);
                Scenario scenario = ScenarioFolder.read(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                assertEquals(List.of(), ScenarioPlanner.problems(scenario), name);
            }
        }
    }

    @Test void aNameAndABlockAreWrittenOnlyWhereTheyAreSet() throws Exception {
        Scenario.Block call = Scenario.Block.call("guess", null, Map.of());
        Scenario scenario = Scenario.create("s", "S").withFunctions(List.of(new Scenario.Fn("guess", List.of(), List.of(), ""))).withRun(List.of(Scenario.Block.repeat("9", List.of(call.withName("a").withBlocked("5", "too many"), call.withBlocked("", " ").withName(" ")))));
        String yaml = ScenarioFolder.write(scenario);
        assertEquals(scenario, ScenarioFolder.read(yaml));
        assertTrue(yaml.contains("name: a") && yaml.contains("blocked-after: 5") || yaml.contains("blocked-after: \"5\""), yaml);
        assertEquals(1, yaml.split("blocked-after|blocked-text: ", -1).length - 2, yaml);
        assertEquals(call, scenario.run().getFirst().blocks().get(1), "blank = not set");
    }

    @Test void togetherReleasesTargetsAtOnceAndKeepsHttpRefusalsUsable() {
        FlowDefinition action = new FlowDefinition("action-flow", "action", "", true, List.of(
                step("prepare", "Prepare", "GET", ""), step("target", "Target", "POST", ""),
                step("finish", "Finish", "GET", "")), null, null, null);
        FlowDefinition balance = flow("balance", "Balance");
        Map<String, ProjectFunction> functions = Map.of(
                "action", new ProjectFunction("action", "Action", action.id(), Map.of(), Map.of()),
                "balance", new ProjectFunction("balance", "Balance", balance.id(), Map.of(),
                        Map.of("balance", ProjectFunction.Slot.variable("balance"))));
        Map<String, FlowDefinition> flows = Map.of(action.id(), action, balance.id(), balance);
        Scenario scenario = raceScenario("4");
        AtomicInteger entered = new AtomicInteger(), active = new AtomicInteger(), most = new AtomicInteger(), money = new AtomicInteger();
        CountDownLatch allTargets = new CountDownLatch(4);
        FlowCaller caller = (flow, profile, variables) -> {
            FlowStep sent = flow.steps().stream().filter(FlowStep::enabled).findFirst().orElseThrow();
            Map<String, String> out = new HashMap<>(variables);
            if (flow.name().equals("balance")) out.put("balance", Integer.toString(money.get()));
            if (sent.id().equals("target")) {
                int running = active.incrementAndGet(); most.accumulateAndGet(running, Math::max);
                int number = entered.incrementAndGet(); allTargets.countDown();
                try { assertTrue(allTargets.await(2, TimeUnit.SECONDS), "targets were not released together"); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                finally { active.decrementAndGet(); }
                boolean accepted = number == 4;
                if (accepted) money.incrementAndGet();
                return new FlowCaller.Called(List.of(record(sent, accepted ? 200 : 409, true, ExecutionFailureType.NONE)), out,
                        accepted ? "" : "already used");
            }
            return new FlowCaller.Called(List.of(record(sent, 200, true, ExecutionFailureType.NONE)), out, "");
        };
        var runner = runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)),
                id -> Optional.ofNullable(flows.get(id))), caller);
        List<ScenarioResult> results = new ArrayList<>();
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of(
                "action", new ScenarioSetup.Passed("action", Map.of()),
                "balance", new ScenarioSetup.Passed("balance", Map.of())));

        assertEquals(ScenarioRunner.End.DONE, runner.run(scenario, setup, results::add, ignored -> { }).end());
        assertTrue(most.get() > 1, "target calls must overlap");
        assertEquals(ScenarioResult.Verdict.PROVEN, results.getFirst().verdict(), results.getFirst().toString());
        assertTrue(results.getFirst().sent().stream().filter(sent -> sent.step().contains("at once")).count() == 4);
        assertTrue(results.getFirst().sent().stream().anyMatch(sent -> sent.step().endsWith("at once 4/4")));
    }

    /** Runs action / balance flows of one step each with the given caller. */
    private static ScenarioRunner.Summary runWith(Scenario scenario, int maxRequests, FlowCaller caller, List<ScenarioResult> results, String only) {
        FlowDefinition action = flow("action", "Action"), balance = flow("balance", "Balance");
        Map<String, ProjectFunction> functions = Map.of("action", new ProjectFunction("action", "Action", action.id(), Map.of(), Map.of()),
                "balance", new ProjectFunction("balance", "Balance", balance.id(), Map.of(), Map.of("balance", ProjectFunction.Slot.variable("balance"))));
        Map<String, FlowDefinition> flows = Map.of(action.id(), action, balance.id(), balance);
        var runner = runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), caller);
        runner.settleMillis = 0;
        ScenarioSetup setup = new ScenarioSetup(Map.of("action", new ScenarioSetup.Passed("action", Map.of()), "balance", new ScenarioSetup.Passed("balance", Map.of())),
                Map.of(), "", "", List.of(), maxRequests, 0, "");
        return runner.run(scenario, setup, only == null ? null : List.of(only.split("\\|")), results::add, ignored -> { });
    }

    /** Repeats "action" for n = 1, 2, 3; the balance may not change when it was accepted. */
    private static Scenario counted(Scenario.When when) {
        Scenario race = raceScenario("{{n}}");
        return race.withRun(List.of(Scenario.Block.vary("n", "1, 2, 3", List.of(Scenario.Block.repeat("{{n}}", List.of(Scenario.Block.call("action", null, Map.of())))))))
                .withRules(List.of(Scenario.Rule.change("balance", "balance", Scenario.Compare.AT_MOST, "0", when)));
    }

    private static FlowCaller answering(java.util.function.IntUnaryOperator statusOfAction, java.util.function.Supplier<String> balance) {
        AtomicInteger calls = new AtomicInteger();
        return (flow, profile, variables) -> {
            Map<String, String> out = new HashMap<>(variables);
            boolean read = flow.name().equals("balance");
            if (read && balance.get() != null) out.put("balance", balance.get());
            int status = read ? 200 : statusOfAction.applyAsInt(calls.incrementAndGet());
            return new FlowCaller.Called(List.of(record(flow.steps().getFirst(), status, status > 0, ExecutionFailureType.NONE)), out, status == 0 ? "connection refused" : "");
        };
    }

    @Test void theOtherPersonsAnswerIsComparedWithMine() {
        String head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n", mine = head + "{\"id\":1,\"total\":5,\"by\":\"alice\"}";
        assertEquals("the answer is the same as mine in the normal run", CaseJudge.comparedWithMine(mine, mine, DiffIgnoreRules.builtIn()));
        assertEquals("the answer has the same fields as mine in the normal run; other values in total", CaseJudge.comparedWithMine(mine, mine.replace("5", "9"), DiffIgnoreRules.builtIn()));
        assertTrue(CaseJudge.comparedWithMine(mine, head + "{\"error\":\"no\"}", DiffIgnoreRules.builtIn()).contains("only error: this may be a refusal"));
        assertEquals("the answer differs from mine in the normal run: without total", CaseJudge.comparedWithMine(mine, head + "{\"id\":1,\"by\":\"alice\"}", DiffIgnoreRules.builtIn()));
        assertTrue(CaseJudge.comparedWithMine("HTTP/1.1 200 OK\r\n\r\n<p>a</p>", "HTTP/1.1 200 OK\r\n\r\n<p>other</p>", DiffIgnoreRules.builtIn()).contains("12 bytes, mine 8"));
        assertEquals("compare the response", CaseJudge.comparedWithMine(null, mine, DiffIgnoreRules.builtIn()));
        DiffIgnoreRules everywhere = new DiffIgnoreRules(List.of(), List.of(DiffIgnoreRules.forPath("$.total"), DiffIgnoreRules.forPath("$.by")));
        assertEquals("the answer has the same fields as mine in the normal run; 1 field ignored (1 everywhere): total", CaseJudge.comparedWithMine(mine, mine.replace("5", "9"), everywhere));
        assertEquals("the answer has none of the fields I got in the normal run except ignored ones, only error: this may be a refusal sent as a success; 1 field ignored (1 everywhere): total",
                CaseJudge.comparedWithMine(mine, head + "{\"by\":\"alice\",\"error\":\"no\"}", everywhere));
    }

    @Test void refusingEverythingIsSaidSoInsteadOfAPlainOk() {
        List<ScenarioResult> results = new ArrayList<>();
        var summary = runWith(counted(Scenario.When.ACCEPTED), 100, answering(n -> 403, () -> "5"), results, null);
        assertEquals(ScenarioRunner.End.DONE, summary.end());
        assertTrue(summary.warnings().getFirst().startsWith("Every call was refused (403 × 3)"), summary.toString());
        assertTrue(results.getFirst().reasons().getFirst().startsWith("It was refused with 403"), results.getFirst().toString());
    }

    @Test void anOkSaysWhatWasSeen() {
        List<ScenarioResult> results = new ArrayList<>();
        AtomicInteger money = new AtomicInteger();
        Scenario upToFive = counted(Scenario.When.ALWAYS).withRules(List.of(Scenario.Rule.change("balance", "balance", Scenario.Compare.AT_MOST, "5", Scenario.When.ALWAYS)));
        assertEquals(List.of(), runWith(upToFive, 100, answering(n -> { money.incrementAndGet(); return 200; }, () -> "" + money.get()), results, null).warnings());
        assertEquals(List.of("balance of me changed by +1 (limit: at most 5)"), results.getFirst().reasons());
    }

    @Test void nothingIsSentWhenTheValueCannotBeRead() {
        AtomicInteger actions = new AtomicInteger();
        for (String broken : new String[]{null, "12 items, 5 left"}) {
            List<ScenarioResult> results = new ArrayList<>();
            var summary = runWith(counted(Scenario.When.ALWAYS), 100, answering(n -> actions.incrementAndGet() + 199, () -> broken), results, null);
            assertEquals(ScenarioRunner.End.FAILED, summary.end());
            assertTrue(summary.note().startsWith("Nothing was tested"), summary.note());
            assertEquals(1, results.size());
            assertFalse(results.getFirst().sent().isEmpty(), "the read is there to look at");
        }
        assertEquals(0, actions.get());
    }

    @Test void aRefusedLastCallDoesNotHideWhatTheAcceptedOnesDid() {
        AtomicInteger money = new AtomicInteger();
        List<ScenarioResult> results = new ArrayList<>();
        runWith(counted(Scenario.When.ACCEPTED), 100, answering(n -> { if (n == 2) money.incrementAndGet(); return n == 2 ? 200 : 409; }, () -> "" + money.get()), results, null);
        assertEquals(ScenarioResult.Verdict.PROVEN, results.get(1).verdict(), results.toString());
        assertEquals("balance of me changed by +1 (limit: at most 0)", results.get(1).reasons().getFirst());
    }

    @Test void aRefusedCopyAfterTheLastStepDoesNotSkipTheCheck() {
        List<ScenarioResult> results = new ArrayList<>();
        AtomicInteger money = new AtomicInteger();
        FlowDefinition action = flow("action", "Action"), worth = flow("worth", "Worth");
        Map<String, ProjectFunction> functions = Map.of("action", new ProjectFunction("action", "Action", action.id(), Map.of(), Map.of()),
                "worth", new ProjectFunction("worth", "Worth", worth.id(), Map.of(), Map.of("value", ProjectFunction.Slot.variable("value"))));
        FlowCaller caller = (flow, who, variables) -> {
            List<StepExecutionRecord> records = new ArrayList<>();
            for (FlowStep step : flow.steps()) {
                boolean copy = step.id().contains("-scenario-");
                if (flow.name().equals("action")) money.addAndGet(copy ? 5 : 1); // the copy pays although it says 409
                records.add(record(step, copy ? 409 : 200, true, ExecutionFailureType.NONE));
            }
            Map<String, String> out = new HashMap<>(variables); out.put("value", "" + money.get());
            return new FlowCaller.Called(records, out, "");
        };
        Scenario scenario = simpleScenario(true).withRules(List.of(Scenario.Rule.change("worth", "value", Scenario.Compare.AT_MOST, "normal", Scenario.When.ACCEPTED)));
        var runner = runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.of(id.equals(action.id()) ? action : worth)), caller);
        runner.settleMillis = 0;
        runner.run(scenario, ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("action", Map.of()), "worth", new ScenarioSetup.Passed("worth", Map.of()))), results::add, ignored -> { });
        assertEquals(ScenarioResult.Verdict.PROVEN, results.getLast().verdict(), results.toString());
    }

    @Test void aCaseCutByTheLimitStaysWithWhatItSent() {
        List<ScenarioResult> results = new ArrayList<>();
        var summary = runWith(counted(Scenario.When.ALWAYS), 5, answering(n -> 200, () -> "5"), results, null); // 2 reads, case 1: 1 + 1 read, case 2: 1 of 2
        assertEquals(ScenarioRunner.End.REQUEST_LIMIT, summary.end());
        assertEquals(ScenarioResult.Verdict.NO_ANSWER, results.getLast().verdict());
        assertTrue(results.getLast().reasons().getFirst().contains("after 1 request of it"), results.getLast().toString());
        assertEquals(1, results.getLast().sent().size());
    }

    @Test void aValueThatMovesOnItsOwnIsReported() {
        AtomicInteger clock = new AtomicInteger();
        var summary = runWith(counted(Scenario.When.ALWAYS), 100, answering(n -> 200, () -> "" + clock.incrementAndGet()), new ArrayList<>(), null);
        assertTrue(summary.warnings().getFirst().contains("changed on its own before anything was tested"), summary.toString());
    }

    @Test void aDeadServerStopsTheRun() {
        List<ScenarioResult> results = new ArrayList<>();
        Scenario many = counted(Scenario.When.ALWAYS);
        many = many.withRun(List.of(Scenario.Block.vary("n", "1..40", many.run().getFirst().blocks())));
        var summary = runWith(many, 5000, answering(n -> 0, () -> "5"), results, null);
        assertEquals(ScenarioRunner.End.FAILED, summary.end());
        assertEquals(10, results.size());
        assertTrue(summary.note().contains("went nowhere, so nothing more was sent. The last one: connection refused"), summary.note());
    }

    @Test void someCasesRunInTheOrderOfThePlanAndAMissingOneIsSaid() {
        List<ScenarioResult> results = new ArrayList<>();
        Scenario many = counted(Scenario.When.ALWAYS);
        many = many.withRun(List.of(Scenario.Block.vary("n", "1..5", many.run().getFirst().blocks())));
        var summary = runWith(many, 100, answering(n -> 200, () -> "5"), results, "n = 4|n = 2|n = 9");
        assertEquals(ScenarioRunner.End.DONE, summary.end());
        assertEquals(List.of("n = 2", "n = 4"), results.stream().map(ScenarioResult::label).toList());
        assertTrue(summary.warnings().contains("This scenario no longer has the case n = 9"), summary.toString());
    }

    @Test void oneCaseCanRunAlone() {
        List<ScenarioResult> results = new ArrayList<>();
        assertEquals(ScenarioRunner.End.DONE, runWith(counted(Scenario.When.ALWAYS), 100, answering(n -> 200, () -> "5"), results, "n = 2").end());
        assertEquals(List.of("n = 2"), results.stream().map(ScenarioResult::label).toList());
        assertTrue(runWith(counted(Scenario.When.ALWAYS), 100, answering(n -> 200, () -> "5"), results, "n = 9").note().contains("no longer has the case"));
    }

    @Test void aSimultaneousCallWithoutAnAnswerIsNeverOk() {
        FlowDefinition action = new FlowDefinition("action-flow", "action", "", true, List.of(step("target", "Target", "POST", "")), null, null, null);
        FlowDefinition balance = flow("balance", "Balance");
        Map<String, ProjectFunction> functions = Map.of("action", new ProjectFunction("action", "Action", action.id(), Map.of(), Map.of()),
                "balance", new ProjectFunction("balance", "Balance", balance.id(), Map.of(), Map.of("balance", ProjectFunction.Slot.variable("balance"))));
        Map<String, FlowDefinition> flows = Map.of(action.id(), action, balance.id(), balance);
        AtomicInteger entered = new AtomicInteger();
        FlowCaller caller = (flow, profile, variables) -> {
            boolean read = flow.name().equals("balance"), lost = !read && entered.incrementAndGet() == 1;
            Map<String, String> out = new HashMap<>(variables);
            out.put("balance", "5");
            return new FlowCaller.Called(List.of(record(flow.steps().getFirst(), lost ? 0 : read ? 200 : 409, !lost, ExecutionFailureType.NONE)), out, lost ? "connection refused" : "");
        };
        List<ScenarioResult> results = new ArrayList<>();
        runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), caller)
                .run(raceScenario("4"), ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("action", Map.of()),
                        "balance", new ScenarioSetup.Passed("balance", Map.of()))), results::add, ignored -> { });
        assertEquals(ScenarioResult.Verdict.NO_ANSWER, results.getFirst().verdict());
        assertTrue(results.getFirst().reasons().contains("1 of 4 simultaneous calls got no answer: connection refused"), results.getFirst().toString());
    }

    @Test void togetherChecksTheWholeBatchBeforeSendingIt() {
        FlowDefinition action = new FlowDefinition("action-flow", "action", "", true, List.of(
                step("prepare", "Prepare", "GET", ""), step("target", "Target", "POST", "")), null, null, null);
        FlowDefinition balance = flow("balance", "Balance");
        Map<String, ProjectFunction> functions = Map.of(
                "action", new ProjectFunction("action", "Action", action.id(), Map.of(), Map.of()),
                "balance", new ProjectFunction("balance", "Balance", balance.id(), Map.of(),
                        Map.of("balance", ProjectFunction.Slot.variable("balance"))));
        Map<String, FlowDefinition> flows = Map.of(action.id(), action, balance.id(), balance);
        AtomicInteger actionCalls = new AtomicInteger();
        FlowCaller caller = (flow, profile, variables) -> {
            FlowStep sent = flow.steps().stream().filter(FlowStep::enabled).findFirst().orElseThrow();
            Map<String, String> out = new HashMap<>(variables);
            if (flow.name().equals("balance")) out.put("balance", "0"); else actionCalls.incrementAndGet();
            return new FlowCaller.Called(List.of(record(sent, 200, true, ExecutionFailureType.NONE)), out, "");
        };
        var runner = runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)),
                id -> Optional.ofNullable(flows.get(id))), caller);
        ScenarioSetup setup = new ScenarioSetup(Map.of("action", new ScenarioSetup.Passed("action", Map.of()),
                "balance", new ScenarioSetup.Passed("balance", Map.of())), Map.of(), "", "", List.of(), 4, 0, "");

        assertEquals(ScenarioRunner.End.REQUEST_LIMIT,
                runner.run(raceScenario("3"), setup, ignored -> fail("partial case must be dropped"), ignored -> { }).end());
        assertEquals(0, actionCalls.get());
    }

    @Test void interruptingTogetherStopsItsWorkerThreads() throws Exception {
        FlowDefinition action = flow("action", "Action"), balance = flow("balance", "Balance");
        Map<String, ProjectFunction> functions = Map.of(
                "action", new ProjectFunction("action", "Action", action.id(), Map.of(), Map.of()),
                "balance", new ProjectFunction("balance", "Balance", balance.id(), Map.of(),
                        Map.of("balance", ProjectFunction.Slot.variable("balance"))));
        Map<String, FlowDefinition> flows = Map.of(action.id(), action, balance.id(), balance);
        CountDownLatch entered = new CountDownLatch(3); AtomicBoolean release = new AtomicBoolean();
        FlowCaller caller = (flow, profile, variables) -> {
            FlowStep sent = flow.steps().stream().filter(FlowStep::enabled).findFirst().orElseThrow();
            if (flow.name().equals("balance")) {
                Map<String, String> out = new HashMap<>(variables); out.put("balance", "0");
                return new FlowCaller.Called(List.of(record(sent, 200, true, ExecutionFailureType.NONE)), out, "");
            }
            entered.countDown();
            try { while (!release.get()) Thread.sleep(10_000); }
            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            return new FlowCaller.Called(List.of(record(sent, 0, false, ExecutionFailureType.CANCELLED)), variables, "cancelled");
        };
        var runner = runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)),
                id -> Optional.ofNullable(flows.get(id))), caller);
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("action", Map.of()),
                "balance", new ScenarioSetup.Passed("balance", Map.of())));
        var summary = new java.util.concurrent.atomic.AtomicReference<ScenarioRunner.Summary>();
        Thread run = new Thread(() -> summary.set(runner.run(raceScenario("3"), setup, ignored -> { }, ignored -> { })));
        run.start(); assertTrue(entered.await(2, TimeUnit.SECONDS)); run.interrupt(); run.join(6_000); release.set(true);

        assertFalse(run.isAlive(), "runner must not hang while stopping together calls");
        assertEquals(ScenarioRunner.End.STOPPED, summary.get().end());
        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
            while (Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.isAlive() && t.getName().startsWith("corestra-scenario-together-")))
                Thread.sleep(10);
        });
    }

    @Test void ordersAreLazyShortestFirstAndSkipMissingSiblingResults() {
        FlowDefinition first = flow("first", "First"), second = flow("second", "Second"), balance = flow("balance", "Balance");
        Map<String, ProjectFunction> functions = Map.of(
                "first", new ProjectFunction("first", "First", first.id(), Map.of(), Map.of("token", ProjectFunction.Slot.variable("token"))),
                "second", new ProjectFunction("second", "Second", second.id(), Map.of("token", ProjectFunction.Slot.variable("token")), Map.of()),
                "balance", new ProjectFunction("balance", "Balance", balance.id(), Map.of(), Map.of("balance", ProjectFunction.Slot.variable("balance"))));
        Map<String, FlowDefinition> flows = Map.of(first.id(), first, second.id(), second, balance.id(), balance);
        Scenario scenario = new Scenario("scenario", 1, "orders", "Orders", "", List.of(
                new Scenario.Fn("first", List.of(), List.of("token"), ""), new Scenario.Fn("second", List.of("token"), List.of(), ""),
                new Scenario.Fn("balance", List.of(), List.of("balance"), "")), List.of(),
                List.of(Scenario.Block.orders("2", List.of(Scenario.Block.call("first", null, Map.of()),
                        Scenario.Block.call("second", null, Map.of("token", "{{first.token}}"))))),
                List.of(Scenario.Rule.change("balance", "balance", Scenario.Compare.AT_MOST, "0", Scenario.When.ALWAYS)));
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of("first", new ScenarioSetup.Passed("first", Map.of()),
                "second", new ScenarioSetup.Passed("second", Map.of()), "balance", new ScenarioSetup.Passed("balance", Map.of())));
        List<String> calls = new ArrayList<>();
        FlowCaller caller = (flow, profile, variables) -> {
            FlowStep sent = flow.steps().stream().filter(FlowStep::enabled).findFirst().orElseThrow();
            Map<String, String> out = new HashMap<>(variables);
            if (flow.name().equals("first")) { calls.add("first"); out.put("token", "t"); }
            if (flow.name().equals("second")) calls.add("second");
            if (flow.name().equals("balance")) out.put("balance", "0");
            return new FlowCaller.Called(List.of(record(sent, 200, true, ExecutionFailureType.NONE)), out, "");
        };
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id)));
        List<ScenarioResult> results = new ArrayList<>();

        assertEquals(new ScenarioPlanner.Estimate(List.of(), 3, 11, java.util.Map.of("First", 6L, "Second", 2L), java.util.Set.of(), List.of("When refusals are left at the end, one case that was accepted is run once more to see whether they count: up to 4 more requests. It may be one that was accepted against a rule, so that is really sent once more")), planner.estimate(scenario, setup));
        assertEquals(ScenarioRunner.End.DONE, runner(planner, caller).run(scenario, setup, results::add, ignored -> { }).end());
        assertEquals(List.of("first", "first → first", "first → second"), results.stream().map(ScenarioResult::label).toList());
        assertEquals(List.of("first", "first", "first", "first", "second"), calls);
    }

    @Test void aTriedFunctionIsJudgedByTheStepsThatCount() {
        for (String[] each : new String[][]{ // statuses of POST, POST, GET; decides; what it says ("" = it worked)
                {"200", "200", "404", "", ""}, {"403", "200", "200", "", "1 Quote was refused with 403"}, {"200", "409", "200", "", "2 Create was refused with 409"},
                {"403", "200", "200", "create", ""}, {"200", "500", "200", "", "2 Create answered 500, which does not say"}, {"302", "200", "200", "", ""}, {"401", "401", "401", "", "1 Quote answered 401: the session has ended"}}) {
            FlowDefinition flow = quoteFlow();
            List<FlowStep> steps = flow.steps();
            FlowCaller caller = (called, profile, variables) -> {
                List<StepExecutionRecord> records = new ArrayList<>();
                for (int i = 0; i < 3; i++) { int status = Integer.parseInt(each[i]); records.add(record(steps.get(i), status, status < 400, ExecutionFailureType.NONE)); }
                return new FlowCaller.Called(records, variables, "");
            };
            ProjectFunction function = new ProjectFunction("f", "F", flow.id(), Map.of(), Map.of(), each[3]);
            String problem = runner(new ScenarioPlanner(id -> Optional.of(function), id -> Optional.of(flow)), caller).tryFunction(function, Map.of(), "").problem();
            assertTrue(each[4].isEmpty() ? problem.isEmpty() : problem.startsWith(each[4]), String.join(" ", each) + " → " + problem);
        }
    }

    @Test void aFunctionWhoseWorkWasNotSentDidNotWork() {
        FlowDefinition flow = quoteFlow();
        List<StepExecutionRecord> only = List.of(record(flow.steps().get(2), 200, true, ExecutionFailureType.NONE));
        FlowCaller caller = (called, profile, variables) -> new FlowCaller.Called(only, variables, ""); // “If … then break flow” before the POST
        for (String decides : List.of("", "create")) {
            ProjectFunction function = new ProjectFunction("f", "F", flow.id(), Map.of(), Map.of(), decides);
            assertTrue(runner(new ScenarioPlanner(id -> Optional.of(function), id -> Optional.of(flow)), caller).tryFunction(function, Map.of(), "").problem().startsWith("2 Create was not sent"), decides);
        }
    }

    /** “Find the cart, else create it”: it was found. */
    @Test void aFunctionThatGotItsResultNeedNotHaveCreatedAnything() {
        FlowDefinition flow = quoteFlow();
        for (int status : new int[]{200, 404}) {
            FlowCaller caller = (called, profile, variables) -> { Map<String, String> found = new HashMap<>(variables); found.put("id", "7"); return new FlowCaller.Called(List.of(record(flow.steps().get(2), status, status < 400, ExecutionFailureType.NONE)), found, ""); };
            for (String decides : List.of("", "create")) {
                ProjectFunction function = new ProjectFunction("f", "F", flow.id(), Map.of(), Map.of("id", ProjectFunction.Slot.variable("id")), decides);
                String problem = runner(new ScenarioPlanner(id -> Optional.of(function), id -> Optional.of(flow)), caller).tryFunction(function, Map.of(), "").problem();
                assertEquals(status == 200 && decides.isEmpty(), problem.isEmpty(), status + decides + problem);
            }
        }
    }

    @Test void aSessionLostBeforeAnUnclearAnswerIsSaid() {
        FlowDefinition flow = quoteFlow();
        FlowCaller caller = (called, profile, variables) -> new FlowCaller.Called(List.of(record(flow.steps().get(2), 401, false, ExecutionFailureType.NONE), record(flow.steps().get(1), 302, true, ExecutionFailureType.NONE)), variables, "");
        ProjectFunction function = new ProjectFunction("f", "F", flow.id(), Map.of(), Map.of(), "create");
        String problem = runner(new ScenarioPlanner(id -> Optional.of(function), id -> Optional.of(flow)), caller).tryFunction(function, Map.of(), "").problem();
        assertTrue(problem.contains("The session of me was lost"), problem);
        // also when an earlier step was accepted
        FlowCaller later = (called, profile, variables) -> new FlowCaller.Called(List.of(record(flow.steps().get(0), 200, true, ExecutionFailureType.NONE), record(flow.steps().get(2), 401, false, ExecutionFailureType.NONE), record(flow.steps().get(1), 302, true, ExecutionFailureType.NONE)), variables, "");
        ProjectFunction every = new ProjectFunction("f", "F", flow.id(), Map.of(), Map.of(), "");
        problem = runner(new ScenarioPlanner(id -> Optional.of(every), id -> Optional.of(flow)), later).tryFunction(every, Map.of(), "").problem();
        assertTrue(problem.contains("The session of me was lost"), problem);
    }

    @Test void aFunctionThatStopsNamesTheRefusalBeforeIt() {
        FlowDefinition flow = quoteFlow();
        FlowCaller caller = (called, profile, variables) -> new FlowCaller.Called(List.of(record(flow.steps().get(0), 422, false, ExecutionFailureType.NONE), record(flow.steps().get(1), 0, false, ExecutionFailureType.INPUT_ERROR)), variables, "Step 'Create' could not be sent: it needs quoteId");
        ProjectFunction function = new ProjectFunction("f", "F", flow.id(), Map.of(), Map.of());
        assertEquals("Step 'Create' could not be sent: it needs quoteId. Before that, 1 Quote was refused with 422",
                runner(new ScenarioPlanner(id -> Optional.of(function), id -> Optional.of(flow)), caller).tryFunction(function, Map.of(), "").problem());
    }

    @Test void tryFunctionUsesTheProjectNamesAndReturnsProblems() {
        FlowDefinition flow = flow("lookup", "Lookup");
        ProjectFunction function = new ProjectFunction("lookup", "Lookup", flow.id(),
                Map.of("projectArg", ProjectFunction.Slot.variable("input")),
                Map.of("projectResult", ProjectFunction.Slot.variable("output")));
        FlowCaller caller = (calledFlow, profile, variables) -> {
            assertEquals("actor", profile); assertEquals("hello", variables.get("input"));
            Map<String, String> out = new HashMap<>(variables); out.put("output", "world");
            return new FlowCaller.Called(List.of(record(calledFlow.steps().getFirst(), 200, true, ExecutionFailureType.NONE)), out, "");
        };
        var runner = runner(new ScenarioPlanner(id -> Optional.of(function), id -> id.equals(flow.id()) ? Optional.of(flow) : Optional.empty()), caller);

        ScenarioRunner.Tried tried = runner.tryFunction(function, Map.of("projectArg", "hello"), "actor");
        assertEquals(Map.of("projectResult", "world"), tried.outputs());
        assertEquals(1, tried.sent().size());
        assertEquals("", tried.problem());
        ScenarioRunner.Tried missing = runner.tryFunction(function, Map.of("projectArg", "hello"), "actor");
        assertDoesNotThrow(() -> runner(new ScenarioPlanner(id -> Optional.of(function), id -> Optional.empty()), caller)
                .tryFunction(function, Map.of(), ""));
        assertFalse(missing.sent().isEmpty());
    }

    @Test void negativeTransferIsProvenAndFunctionVariablesDoNotLeak() throws Exception {
        Scenario scenario = bundled("odd-amounts.yaml");
        FlowDefinition transfer = flow("transfer", "Transfer"), balance = flow("balance", "Balance");
        Map<String, ProjectFunction> functions = Map.of(
                "transfer", new ProjectFunction("transfer", "Transfer", transfer.id(), Map.of("amount", ProjectFunction.Slot.variable("amount")), Map.of()),
                "balance", new ProjectFunction("balance", "Balance", balance.id(), Map.of(), Map.of("balance", ProjectFunction.Slot.variable("balance"))));
        Map<String, FlowDefinition> flows = Map.of(transfer.id(), transfer, balance.id(), balance);
        Shop caller = new Shop();
        var runner = runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), caller);
        List<ScenarioResult> results = new ArrayList<>();
        var setup = ScenarioSetup.empty().withFunctions(Map.of("transfer", new ScenarioSetup.Passed("transfer", Map.of()), "balance", new ScenarioSetup.Passed("balance", Map.of())));
        assertEquals(ScenarioRunner.End.DONE, runner.run(scenario, setup, results::add, ignored -> { }).end());
        assertTrue(results.stream().anyMatch(result -> result.verdict() == ScenarioResult.Verdict.PROVEN));
        assertTrue(caller.transferInputs.stream().allMatch(keys -> !keys.contains("balance")));
        var first = results.getFirst();
        assertTrue(first.sent().get(first.focus()).step().endsWith("Transfer"), "the transfer is shown, not the balance read: " + first);
        assertEquals(1, first.values().size(), "two rules on one value show it once");
    }

    /** What each value of a list is written as, where the captured field holds a number and where it holds a text. */
    @Test void brokenValuesKeepTheTypeTheyAreWrittenWith() throws Exception {
        Scenario scenario = bundled("broken-values.yaml").withRun(List.of(Scenario.Block.vary("value", "null, \"null\", 5, \"5\", 1e999, NaN, [1], {\"a\": 1}, true, \"\"", List.of(Scenario.Block.call("send", null, Map.of("value", "{{value}}")).withAllow("0")))));
        for (boolean number : List.of(true, false)) {
            FlowDefinition source = flow("send", "Send"); FlowStep old = source.steps().getFirst(); var sent = old.requestTemplate();
            FlowStep step = old.withRequestTemplate(sent.with(sent.method(), sent.scheme(), sent.host(), sent.port(), sent.pathAndQuery(), List.of("Content-Type: application/json"), number ? "{\"v\":1}" : "{\"v\":\"x\"}"));
            FlowDefinition send = new FlowDefinition(source.id(), source.name(), "", true, List.of(step), source.rules(), null, null);
            ProjectFunction function = new ProjectFunction("send", "Send", send.id(), Map.of("value", new ProjectFunction.Slot(step.id(), "REQUEST_JSON_PATH", "v")), Map.of());
            List<String> bodies = new ArrayList<>();
            FlowCaller caller = (flow, profile, variables) -> {
                var rule = flow.steps().getFirst().injectRules().getLast();
                String value = rule.valueSourceType() == dev.nquangit.corestra.flow.rule.InjectRule.ValueSourceType.STATIC ? rule.staticValue() : variables.get(rule.valueSourceKey());
                bodies.add(new dev.nquangit.corestra.http.inject.JsonBodyInjector().inject(flow.steps().getFirst().requestTemplate().body(), "v", value, rule.writeStrategy(),
                        dev.nquangit.corestra.http.transform.JsonCast.of(rule.transformChain()).orElse(null)).body());
                return new FlowCaller.Called(List.of(record(flow.steps().getFirst(), 400, true, ExecutionFailureType.NONE)), Map.of(), "");
            };
            List<ScenarioResult> results = new ArrayList<>();
            runner(new ScenarioPlanner(id -> Optional.of(function), id -> Optional.of(send)), caller).run(scenario, ScenarioSetup.empty().withFunctions(Map.of("send", new ScenarioSetup.Passed("send", Map.of()))), results::add, ignored -> { });
            assertEquals(List.of("value = null", "value = \"null\"", "value = 5"), results.stream().limit(3).map(ScenarioResult::label).toList());
            assertEquals(number ? List.of("{\"v\":null}", "{\"v\":\"null\"}", "{\"v\":5}", "{\"v\":\"5\"}", "{\"v\":1e999}", "{\"v\":\"NaN\"}", "{\"v\":[1]}", "{\"v\":{\"a\": 1}}", "{\"v\":true}", "{\"v\":\"\"}")
                    : List.of("{\"v\":null}", "{\"v\":\"null\"}", "{\"v\":\"5\"}", "{\"v\":\"5\"}", "{\"v\":\"1e999\"}", "{\"v\":\"NaN\"}", "{\"v\":[1]}", "{\"v\":{\"a\": 1}}", "{\"v\":true}", "{\"v\":\"\"}"), bodies);
        }
    }

    @Test void anEmptyValueIsSentNotTakenForAMissingOne() throws Exception {
        Scenario scenario = bundled("odd-amounts.yaml");
        FlowDefinition transfer = new FlowDefinition("transfer-flow", "transfer", "", true, List.of(step("transfer", "Transfer", "POST", "{\"amount\":1}")), null, null, null), balance = flow("balance", "Balance");
        var slot = new ProjectFunction.Slot(transfer.steps().getFirst().id(), "REQUEST_JSON_PATH", "amount");
        Map<String, ProjectFunction> functions = Map.of("transfer", new ProjectFunction("transfer", "Transfer", transfer.id(), Map.of("amount", slot), Map.of()),
                "balance", new ProjectFunction("balance", "Balance", balance.id(), Map.of(), Map.of("balance", ProjectFunction.Slot.variable("balance"))));
        List<dev.nquangit.corestra.flow.rule.InjectRule> rules = new ArrayList<>();
        FlowCaller caller = (flow, profile, variables) -> {
            rules.addAll(flow.steps().getFirst().injectRules());
            return new FlowCaller.Called(List.of(record(flow.steps().getFirst(), 200, true, ExecutionFailureType.NONE)), Map.of("balance", "1"), "");
        };
        List<ScenarioResult> results = new ArrayList<>();
        var setup = ScenarioSetup.empty().withFunctions(Map.of("transfer", new ScenarioSetup.Passed("transfer", Map.of()), "balance", new ScenarioSetup.Passed("balance", Map.of())));
        runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.of(id.equals(transfer.id()) ? transfer : balance)), caller)
                .run(scenario, setup, results::add, ignored -> { });
        var empty = rules.getLast();
        assertEquals(dev.nquangit.corestra.flow.rule.InjectRule.ValueSourceType.STATIC, empty.valueSourceType());
        assertEquals("", empty.staticValue());
        assertEquals("amount = \"\"", results.getLast().label());
    }

    @Test void breakTheFlowFindsRepeatAndBorrowOnlyOnVulnerableShop() throws Exception {
        Scenario scenario = bundled("break-the-flow.yaml");
        FlowDefinition action = checkoutFlow(), worth = flow("worth", "Worth");
        Map<String, ProjectFunction> functions = Map.of(
                "action", new ProjectFunction("action", "Action", action.id(), Map.of(), Map.of()),
                "worth", new ProjectFunction("worth", "Worth", worth.id(), Map.of(), Map.of("value", ProjectFunction.Slot.variable("value"))));
        Map<String, FlowDefinition> flows = Map.of(action.id(), action, worth.id(), worth);
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("action", Map.of()), "balance", new ScenarioSetup.Passed("worth", Map.of("balance", "value"))));

        for (boolean vulnerable : List.of(true, false)) {
            var runner = runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), new Checkout(vulnerable));
            List<ScenarioResult> results = new ArrayList<>();
            assertEquals(ScenarioRunner.End.DONE, runner.run(scenario, setup, results::add, ignored -> { }).end());
            if (vulnerable) {
                assertTrue(results.stream().anyMatch(r -> r.label().contains("Repeat 2 Coupon") && r.verdict() == ScenarioResult.Verdict.CHECK && r.reasons().getFirst().startsWith("The repeated step counted more than once")));
                assertTrue(results.stream().anyMatch(r -> r.label().contains("borrow payToken") && r.verdict() == ScenarioResult.Verdict.PROVEN));
            } else assertTrue(results.stream().noneMatch(r -> r.verdict() == ScenarioResult.Verdict.PROVEN));
        }
    }

    @Test void currencyRoundingFindsHalfUpProfitButNotFloor() throws Exception {
        Scenario scenario = bundled("currency-rounding.yaml"); FlowDefinition transfer = flow("transfer", "Transfer"), balance = flow("balance", "Balance");
        Map<String, ProjectFunction> functions = Map.of(
                "transfer", new ProjectFunction("transfer", "Transfer", transfer.id(), Map.of("amount", ProjectFunction.Slot.variable("amount")), Map.of()),
                "balance", new ProjectFunction("balance", "Balance", balance.id(), Map.of(), Map.of("sent", ProjectFunction.Slot.variable("sent"), "received", ProjectFunction.Slot.variable("received"))));
        Map<String, FlowDefinition> flows = Map.of(transfer.id(), transfer, balance.id(), balance);
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of("transfer", new ScenarioSetup.Passed("transfer", Map.of()), "balance", new ScenarioSetup.Passed("balance", Map.of())));
        for (boolean halfUp : List.of(true, false)) {
            var runner = runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), new Exchange(halfUp));
            List<ScenarioResult> results = new ArrayList<>(); runner.run(scenario, setup, results::add, ignored -> { });
            assertEquals(halfUp, results.stream().anyMatch(r -> r.verdict() == ScenarioResult.Verdict.PROVEN));
            assertTrue(results.getFirst().values().getFirst().label().startsWith("balance.sent + received × "), results.getFirst().values().toString());
        }
    }

    @Test void swapPeopleAsksForComparisonWhenOtherGetsSuccess() throws Exception {
        Scenario scenario = bundled("swap-people.yaml");
        var view = new FlowStep("view", "View order", true, "", new StoredRequestTemplate("GET", "https", "example.test", 443, "/orders/123", List.of(), ""), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
        FlowDefinition action = new FlowDefinition("action-flow", "action", "", true, List.of(view), null, null, null);
        ProjectFunction fn = new ProjectFunction("action", "Action", action.id(), Map.of(), Map.of());
        var runner = runner(new ScenarioPlanner(id -> id.equals(fn.id()) ? Optional.of(fn) : Optional.empty(), id -> id.equals(action.id()) ? Optional.of(action) : Optional.empty()),
                (flow, profile, variables) -> new FlowCaller.Called(List.of(record(flow.steps().stream().filter(FlowStep::enabled).findFirst().orElseThrow(), 200, true, ExecutionFailureType.NONE)), variables, ""));
        List<ScenarioResult> results = new ArrayList<>();
        var setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("action", Map.of()))).withPeople("me", "other");
        assertEquals(ScenarioRunner.End.DONE, runner.run(scenario, setup, results::add, ignored -> { }).end());
        assertTrue(results.stream().anyMatch(r -> r.verdict() == ScenarioResult.Verdict.CHECK));
    }

    @Test void refusingTheOtherPersonIsOkEvenWhenTheFlowCannotGoOn() throws Exception {
        Scenario scenario = bundled("swap-people.yaml");
        var steps = java.util.stream.Stream.of("view", "pay").map(id -> new FlowStep(id, id, true, "", new StoredRequestTemplate("GET", "https", "example.test", 443, "/orders/123/" + id, List.of(), ""), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW)).toList();
        FlowDefinition action = new FlowDefinition("action-flow", "action", "", true, steps, null, null, null);
        ProjectFunction fn = new ProjectFunction("action", "Action", action.id(), Map.of(), Map.of());
        FlowCaller caller = (flow, profile, variables) -> {
            Map<String, String> out = new LinkedHashMap<>(variables); List<StepExecutionRecord> records = new ArrayList<>();
            for (FlowStep step : flow.steps()) if (step.enabled()) {
                if (step.id().equals("pay") && !out.containsKey("price")) return new FlowCaller.Called(records, out, "missing price");
                int status = profile.equals("other") ? 403 : 200;
                records.add(record(step, status, true, ExecutionFailureType.NONE)); if (status == 200) out.put("price", "1");
            }
            return new FlowCaller.Called(records, out, "");
        };
        var runner = runner(new ScenarioPlanner(id -> Optional.of(fn), id -> Optional.of(action)), caller);
        List<ScenarioResult> results = new ArrayList<>();
        var setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("action", Map.of()))).withPeople("me", "other");
        assertEquals(ScenarioRunner.End.DONE, runner.run(scenario, setup, results::add, ignored -> { }).end());
        assertTrue(results.size() > 1);
        for (ScenarioResult result : results) assertEquals(ScenarioResult.Verdict.OK, result.verdict(), result.toString());
    }

    @Test void aNormalRunThatFailsIsNotShownAsOk() throws Exception {
        Scenario scenario = bundled("swap-people.yaml");
        var view = new FlowStep("view", "View order", true, "", new StoredRequestTemplate("GET", "https", "example.test", 443, "/orders/123", List.of(), ""), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
        FlowDefinition action = new FlowDefinition("action-flow", "action", "", true, List.of(view), null, null, null);
        ProjectFunction fn = new ProjectFunction("action", "Action", action.id(), Map.of(), Map.of());
        var runner = runner(new ScenarioPlanner(id -> Optional.of(fn), id -> Optional.of(action)),
                (flow, profile, variables) -> new FlowCaller.Called(List.of(record(flow.steps().getFirst(), 404, true, ExecutionFailureType.NONE)), variables, ""));
        List<ScenarioResult> results = new ArrayList<>();
        var setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("action", Map.of()))).withPeople("me", "other");
        assertEquals(ScenarioRunner.End.FAILED, runner.run(scenario, setup, results::add, ignored -> { }).end());
        assertEquals(List.of(ScenarioResult.Verdict.NO_ANSWER), results.stream().map(ScenarioResult::verdict).toList());
    }

    @Test void valuesAreShownWithoutExponents() {
        assertEquals("50038000", ScenarioRunner.display("5.0038E7"));
        assertEquals("0.00001", ScenarioRunner.display("1E-5"));
        assertEquals("1.5", ScenarioRunner.display("1.50"));
        assertEquals("007", ScenarioRunner.display("007"));
        assertEquals("1.200 VND", ScenarioRunner.display("1.200 VND"));
    }

    @Test void swapSkipsOverAStepThatIsOff() {
        var a = step("a", "A", "POST", ""); var off = step("off", "Off", "POST", "").withEnabled(false); var b = step("b", "B", "POST", "");
        FlowDefinition action = new FlowDefinition("ab", "action", "", true, List.of(a, off, b), null, null, null), worth = flow("worth", "Worth");
        Map<String, ProjectFunction> functions = Map.of("action", new ProjectFunction("action", "Action", action.id(), Map.of(), Map.of()),
                "worth", new ProjectFunction("worth", "Worth", worth.id(), Map.of(), Map.of("value", ProjectFunction.Slot.variable("value"))));
        Map<String, FlowDefinition> flows = Map.of(action.id(), action, worth.id(), worth);
        List<List<String>> orders = new ArrayList<>(); int[] value = {0};
        FlowCaller caller = (flow, who, variables) -> {
            List<FlowStep> on = flow.steps().stream().filter(FlowStep::enabled).toList();
            if (flow.name().equals("action")) orders.add(on.stream().map(FlowStep::name).toList());
            Map<String, String> out = new HashMap<>(variables); out.put("value", "" + (flow.name().equals("action") ? ++value[0] : value[0]));
            return new FlowCaller.Called(on.stream().map(s -> record(s, 200, true, ExecutionFailureType.NONE)).toList(), out, "");
        };
        Scenario scenario = simpleScenario(true).withRun(List.of(Scenario.Block.mutate("action", List.of(Scenario.Change.SWAP))));
        var setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("action", Map.of()), "worth", new ScenarioSetup.Passed("worth", Map.of())));
        runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), caller)
                .run(scenario, setup, ignored -> { }, ignored -> { });
        assertEquals(List.of(List.of("A", "B"), List.of("B", "A")), orders);
    }

    @Test void requestLimitDropsRunningCase() throws Exception {
        Scenario scenario = bundled("odd-amounts.yaml");
        FlowDefinition transfer = flow("transfer", "Transfer"), balance = flow("balance", "Balance");
        Map<String, ProjectFunction> functions = Map.of(
                "transfer", new ProjectFunction("transfer", "Transfer", transfer.id(), Map.of("amount", ProjectFunction.Slot.variable("amount")), Map.of()),
                "balance", new ProjectFunction("balance", "Balance", balance.id(), Map.of(), Map.of("balance", ProjectFunction.Slot.variable("balance"))));
        Map<String, FlowDefinition> flows = Map.of(transfer.id(), transfer, balance.id(), balance);
        var runner = runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), new Shop());
        var setup = new ScenarioSetup(Map.of("transfer", new ScenarioSetup.Passed("transfer", Map.of()), "balance", new ScenarioSetup.Passed("balance", Map.of())), Map.of(), "", "", List.of(), 1, 0, "");
        assertEquals(ScenarioRunner.End.REQUEST_LIMIT, runner.run(scenario, setup, ignored -> fail("partial case must be dropped"), ignored -> { }).end());
    }

    @Test void interruptStopsAndKeepsFlag() {
        Scenario scenario = simpleScenario(false);
        FlowDefinition action = flow("action", "Action"), worth = flow("worth", "Worth");
        Map<String, ProjectFunction> functions = Map.of(
                "action", new ProjectFunction("action", "Action", action.id(), Map.of(), Map.of()),
                "worth", new ProjectFunction("worth", "Worth", worth.id(), Map.of(), Map.of("value", ProjectFunction.Slot.variable("value"))));
        Map<String, FlowDefinition> flows = Map.of(action.id(), action, worth.id(), worth);
        FlowCaller interrupted = (flow, who, variables) -> {
            Thread.currentThread().interrupt();
            return new FlowCaller.Called(List.of(record(flow.steps().getFirst(), 0, false, ExecutionFailureType.CANCELLED)), variables, "cancelled");
        };
        var runner = runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), interrupted);
        var setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("action", Map.of()), "worth", new ScenarioSetup.Passed("worth", Map.of())));
        try {
            assertEquals(ScenarioRunner.End.STOPPED, runner.run(scenario, setup, ignored -> { }, ignored -> { }).end());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }

    @Test void failingNormalRunEndsFailed() {
        Scenario scenario = simpleScenario(true);
        FlowDefinition action = flow("action", "Action"), worth = flow("worth", "Worth");
        Map<String, ProjectFunction> functions = Map.of(
                "action", new ProjectFunction("action", "Action", action.id(), Map.of(), Map.of()),
                "worth", new ProjectFunction("worth", "Worth", worth.id(), Map.of(), Map.of("value", ProjectFunction.Slot.variable("value"))));
        Map<String, FlowDefinition> flows = Map.of(action.id(), action, worth.id(), worth);
        FlowCaller failed = (flow, who, variables) -> {
            Map<String, String> out = new HashMap<>(variables); out.put("value", "0");
            int status = flow.name().equals("action") ? 500 : 200;
            return new FlowCaller.Called(List.of(record(flow.steps().getFirst(), status, status < 400, ExecutionFailureType.NONE)), out, "");
        };
        var runner = runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), failed);
        var setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("action", Map.of()), "worth", new ScenarioSetup.Passed("worth", Map.of())));
        assertEquals(ScenarioRunner.End.FAILED, runner.run(scenario, setup, ignored -> { }, ignored -> { }).end());

        FlowCaller unsent = (flow, who, variables) -> {
            if (flow.name().equals("action")) return new FlowCaller.Called(List.of(), variables, "Action stopped");
            Map<String, String> out = new HashMap<>(variables); out.put("value", "0");
            return new FlowCaller.Called(List.of(record(flow.steps().getFirst(), 200, true, ExecutionFailureType.NONE)), out, "");
        };
        var unsentRunner = runner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), unsent);
        ScenarioRunner.Summary summary = unsentRunner.run(scenario, setup, ignored -> { }, ignored -> { });
        assertEquals(ScenarioRunner.End.FAILED, summary.end());
        assertTrue(summary.note().contains("was not sent"));
    }

    /** A shop where the first action gains 1 and every one after it 5, until "clear" is called; {@code clearStatus} is its answer. */
    private static ScenarioRunner.Summary runLeftover(boolean reset, int clearStatus, List<ScenarioResult> results) {
        FlowDefinition action = flow("action", "Action"), balance = flow("balance", "Balance"), clear = flow("clear", "Clear");
        Map<String, FlowDefinition> flows = Map.of(action.id(), action, balance.id(), balance, clear.id(), clear);
        Map<String, ProjectFunction> functions = new HashMap<>();
        flows.values().forEach(flow -> functions.put(flow.name(), new ProjectFunction(flow.name(), flow.name(), flow.id(), Map.of(),
                flow.name().equals("balance") ? Map.of("balance", ProjectFunction.Slot.variable("balance")) : Map.of())));
        int[] shop = {0, 0};
        FlowCaller caller = (flow, profile, variables) -> {
            if (flow.name().equals("action")) shop[0] += shop[1]++ > 0 ? 5 : 1;
            if (flow.name().equals("clear") && clearStatus < 400) shop[1] = 0;
            Map<String, String> out = new HashMap<>(variables);
            if (flow.name().equals("balance")) out.put("balance", "" + shop[0]);
            return new FlowCaller.Called(List.of(record(flow.steps().getFirst(), flow.name().equals("clear") ? clearStatus : 200, true, ExecutionFailureType.NONE)), out, "");
        };
        var planner = new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id)));
        var runner = runner(planner, caller);
        runner.settleMillis = 0;
        Scenario scenario = counted(Scenario.When.ALWAYS).withRun(List.of(Scenario.Block.vary("n", "a, b", List.of(Scenario.Block.call("action", null, Map.of())))))
                .withRules(List.of(Scenario.Rule.change("balance", "balance", Scenario.Compare.AT_MOST, "1", Scenario.When.ALWAYS)));
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("action", Map.of()), "balance", new ScenarioSetup.Passed("balance", Map.of())));
        if (reset) {
            long without = planner.estimate(scenario, setup).requests();
            setup = setup.withBefore("clear");
            assertEquals(without + 3, planner.estimate(scenario, setup).requests());
        }
        return runner.run(scenario, setup, results::add, ignored -> { });
    }

    @Test void aFunctionBeforeEachCaseKeepsOneCaseFromChangingTheNext() {
        List<ScenarioResult> without = new ArrayList<>(), with = new ArrayList<>();
        runLeftover(false, 200, without);
        assertEquals(ScenarioResult.Verdict.PROVEN, without.get(1).verdict(), "what the first case left behind is blamed on the second");
        assertEquals(ScenarioRunner.End.DONE, runLeftover(true, 200, with).end());
        assertEquals(List.of(ScenarioResult.Verdict.OK, ScenarioResult.Verdict.OK), with.stream().map(ScenarioResult::verdict).toList());
        assertEquals("1 Clear · before the case", with.get(1).sent().getFirst().step());
    }

    @Test void nothingIsTestedWhenTheFunctionBeforeEachCaseIsRefused() {
        List<ScenarioResult> results = new ArrayList<>();
        var summary = runLeftover(true, 403, results);
        assertEquals("Nothing was tested. Before each case, clear did not work: it was refused with 403", summary.note());
        assertEquals(1, summary.requests());
    }

    @Test void aDeletedFunctionBeforeEachCaseIsNamedNotIgnored() {
        var planner = new ScenarioPlanner(id -> Optional.empty(), id -> Optional.empty());
        assertTrue(planner.estimate(simpleScenario(false), ScenarioSetup.empty().withBefore("gone")).problems().contains("The function to run before each case was deleted; choose another, or Nothing"));
    }

    @Test void theReportKeepsTheEvidenceAndSurvivesOddTexts() {
        var sent = new ScenarioResult.Sent("1 Pay", "me", 200, "POST /pay HTTP/1.1\r\n\r\na=1", "HTTP/1.1 200 OK\r\n\r\n```\n# not a heading", "", false, "https://example.test:443");
        var bad = new ScenarioResult(2, "Repeat a|b", "", ScenarioResult.Verdict.PROVEN, List.of("balance changed by +5"), List.of(new ScenarioResult.Value("balance", "1", "6")), List.of(sent), 0);
        var ok = new ScenarioResult(1, "Normal run", "", ScenarioResult.Verdict.OK, List.of("fine"), List.of(), List.of(), 0);
        String report = ScenarioReport.run("Pay", "", new ScenarioRunner.Summary(ScenarioRunner.End.REQUEST_LIMIT, 2, 9, "Request limit reached", List.of("Odd")), List.of(ok, bad));
        assertTrue(report.contains("Stopped before the end (Request limit reached): 2 cases, 9 requests.") && report.contains("**Warning:** Odd"), report);
        assertTrue(report.contains("| 2 | Repeat a\\|b | Rule broken | balance changed by +5 |") && report.contains("| 1 | Normal run | OK | fine |"), report);
        assertTrue(report.contains("````http\nHTTP/1.1 200 OK") && report.contains("https://example.test:443"), report);
        assertFalse(report.contains("## #1 "), "an OK case needs no evidence");
        var blind = new ScenarioResult(3, "Skip", "", ScenarioResult.Verdict.NO_ANSWER, List.of(), List.of(), List.of(), 0);
        String sorted = ScenarioReport.run("Pay", "", new ScenarioRunner.Summary(ScenarioRunner.End.DONE, 2, 9, "", List.of()), List.of(blind, bad));
        assertTrue(sorted.indexOf("## #2 ") < sorted.indexOf("## #3 "), "proven first");
    }

    @Test void aManualFlowOffersTheVariablesWrittenInItsRequests() {
        FlowStep read = step("order", "Order", "POST", "{\"id\":\"{{orderId|number}}\",\"token\":\"{{token}}\"}").withManualInjectRulesEnabled(false)
                .withInjectRules(List.of(new InjectRule("r", "Own", true, InjectRule.Target.REQUEST_HEADER, "X-Own", InjectRule.ValueSourceType.STATIC, "", "1", InjectRule.WriteStrategy.OVERWRITE, List.of())));
        FlowStep first = step("login", "Login", "POST", "").withExtractRules(List.of(new ExtractRule("t", "Token", true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.HEADER, "X-Token", "token", List.of())));
        FlowDefinition manual = new FlowDefinition("m", "Pay", "", true, List.of(first, read), null, null, null), flowise = flow("a", "A");
        ScenarioFlows flows = new ScenarioFlows(() -> List.of(flowise), () -> List.of(manual), List::of);
        FlowDefinition used = flows.resolve("m").orElseThrow();
        assertEquals(List.of("orderId"), FunctionSlots.needs(used, flows.manual("m")));
        assertEquals("Variable orderId", FunctionSlots.params(used, true).getFirst().label());
        assertEquals(List.of(), FunctionSlots.needs(used, false), "Flowise sends {{orderId}} as it is, so it is no variable there");
        assertTrue(used.steps().get(1).manualInjectRulesEnabled() && used.steps().get(1).injectRules().isEmpty(), "switched-off rules stay out, a scenario's own values go in");
        assertFalse(flows.manual(flowise.id()));
        assertEquals("Manual Testing · Pay", flows.label(used));

        var function = new ProjectFunction("f", "Pay", "m", Map.of("order", ProjectFunction.Slot.variable("orderId")), Map.of());
        var planner = new ScenarioPlanner(id -> Optional.of(function), flows::resolve, flows::manual);
        Scenario call = simpleScenario(false).withFunctions(List.of(new Scenario.Fn("action", List.of(), List.of(), "")));
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("f", Map.of())));
        String missing = "action: the flow needs orderId, and nothing gives it a value; set a default in its Flow settings";
        assertTrue(planner.estimate(call, setup).problems().contains(missing), "known before the run, not after it");
        assertFalse(planner.estimate(call.withFunctions(List.of(new Scenario.Fn("action", List.of("order"), List.of(), ""))), setup).problems().contains(missing));
    }

    private static Scenario simpleScenario(boolean mutate) {
        List<Scenario.Block> run = mutate
                ? List.of(Scenario.Block.mutate("action", List.of(Scenario.Change.REPEAT)))
                : List.of(Scenario.Block.call("action", Scenario.Who.ME, Map.of()));
        return new Scenario("scenario", 1, "simple", "Simple", "",
                List.of(new Scenario.Fn("action", List.of(), List.of(), ""), new Scenario.Fn("worth", List.of(), List.of("value"), "")),
                List.of(), run, List.of(Scenario.Rule.change("worth", "value", Scenario.Compare.AT_MOST, mutate ? "normal" : "0", Scenario.When.ALWAYS)));
    }

    private static Scenario raceScenario(String times) {
        return new Scenario("scenario", 1, "race", "Race", "", List.of(
                new Scenario.Fn("action", List.of(), List.of(), ""),
                new Scenario.Fn("balance", List.of(), List.of("balance"), "")), List.of(),
                List.of(Scenario.Block.repeat(times, List.of(Scenario.Block.call("action", null, Map.of()))).withTogether(true)),
                List.of(Scenario.Rule.change("balance", "balance", Scenario.Compare.AT_MOST, "0", Scenario.When.ALWAYS)));
    }

    private static Scenario bundled(String name) throws Exception {
        try (InputStream in = ScenarioRunnerTest.class.getResourceAsStream("/scenarios/" + name)) {
            return ScenarioFolder.read(new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static FlowDefinition flow(String id, String name) {
        var request = new StoredRequestTemplate(id.equals("balance") ? "GET" : "POST", "https", "example.test", 443, "/" + id, List.of(), "");
        var step = new FlowStep(id + "-step", name, true, "", request, List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
        return new FlowDefinition(id + "-flow", id, "", true, List.of(step), null, null, null);
    }

    private static FlowDefinition quoteFlow() {
        return new FlowDefinition("order-flow", "order", "", true, List.of(step("quote", "Quote", "POST", ""), step("create", "Create", "POST", ""), step("look", "Look", "GET", "")), null, null, null);
    }

    private static FlowDefinition checkoutFlow() {
        FlowStep order = step("order", "Order", "POST", "");
        FlowStep coupon = step("coupon", "Coupon", "POST", "");
        FlowStep pay = step("pay", "Pay", "POST", "").withExtractRules(List.of(new ExtractRule("token", "Pay token", true,
                ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.HEADER, "X-Pay-Token", "payToken", List.of())));
        FlowStep confirm = step("confirm", "Confirm", "POST", "{{payToken}}");
        return new FlowDefinition("checkout", "action", "", true, List.of(order, coupon, pay, confirm), null, null, null);
    }

    private static FlowStep step(String id, String name, String method, String body) {
        return new FlowStep(id, name, true, "", new StoredRequestTemplate(method, "https", "example.test", 443, "/" + id, List.of(), body), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
    }

    private static StepExecutionRecord record(FlowStep step, int status, boolean success, ExecutionFailureType failure) {
        return new StepExecutionRecord(step.id(), "request", "response", status, success, success ? "" : "failed", 1, 1, Map.of(), failure);
    }

    private static final class Shop implements FlowCaller {
        int balance = 100;
        final List<Set<String>> transferInputs = new ArrayList<>();
        @Override public Called call(FlowDefinition flow, String sessionProfileId, Map<String, String> variables) {
            Map<String, String> out = new HashMap<>(variables); FlowStep step = flow.steps().stream().filter(FlowStep::enabled).findFirst().orElseThrow();
            if (flow.name().equals("transfer")) { transferInputs.add(Set.copyOf(variables.keySet())); balance -= new java.math.BigDecimal(variables.get("amount")).intValue(); }
            if (flow.name().equals("balance")) out.put("balance", Integer.toString(balance));
            return new Called(List.of(record(step, 200, true, ExecutionFailureType.NONE)), out, "");
        }
    }

    private static final class Checkout implements FlowCaller {
        final boolean vulnerable; int order; int pending; int worth;
        Checkout(boolean vulnerable) { this.vulnerable = vulnerable; }
        @Override public Called call(FlowDefinition flow, String sessionProfileId, Map<String, String> variables) {
            Map<String, String> out = new HashMap<>(variables); List<StepExecutionRecord> records = new ArrayList<>(); String problem = "";
            for (FlowStep step : flow.steps()) if (step.enabled()) {
                int status = 200;
                switch (step.name()) {
                    case "Order" -> { order++; pending = 0; }
                    case "Coupon" -> { if (vulnerable) pending++; else pending = 1; }
                    case "Pay" -> out.put("payToken", "token-" + order);
                    case "Confirm" -> {
                        String token = out.get("payToken");
                        boolean borrowed = token != null && !("token-" + order).equals(token);
                        if (token == null || (!vulnerable && borrowed)) status = 403;
                        else { worth += pending + (vulnerable && borrowed ? 1 : 0); pending = 0; }
                    }
                    case "Worth" -> out.put("value", Integer.toString(worth));
                }
                records.add(record(step, status, status < 400, ExecutionFailureType.NONE));
                if (status >= 400) { problem = "Confirm was refused"; break; }
            }
            return new Called(records, out, problem);
        }
    }

    private static final class Exchange implements FlowCaller {
        final boolean halfUp; java.math.BigDecimal sent = java.math.BigDecimal.ZERO, received = java.math.BigDecimal.ZERO;
        Exchange(boolean halfUp) { this.halfUp = halfUp; }
        @Override public Called call(FlowDefinition flow, String sessionProfileId, Map<String, String> variables) {
            Map<String, String> out = new HashMap<>(variables); FlowStep step = flow.steps().stream().filter(FlowStep::enabled).findFirst().orElseThrow();
            if (flow.name().equals("transfer")) {
                java.math.BigDecimal amount = new java.math.BigDecimal(variables.get("amount")); sent = sent.subtract(amount);
                received = received.add(amount.divide(new java.math.BigDecimal("25200"), 2, halfUp ? java.math.RoundingMode.HALF_UP : java.math.RoundingMode.FLOOR));
            } else { out.put("sent", sent.toPlainString()); out.put("received", received.toPlainString()); }
            return new Called(List.of(record(step, 200, true, ExecutionFailureType.NONE)), out, "");
        }
    }
}
