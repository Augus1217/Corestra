package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.*;
import dev.nquangit.corestra.flow.execution.ExecutionFailureType;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ScenarioRunnerTest {
    @Test void bundledTemplatesReadAndValidate() throws Exception {
        for (String name : List.of("break-the-flow.yaml", "swap-people.yaml", "odd-amounts.yaml", "currency-rounding.yaml")) {
            try (InputStream in = getClass().getResourceAsStream("/scenarios/" + name)) {
                assertNotNull(in, name);
                Scenario scenario = ScenarioFolder.read(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                assertEquals(List.of(), ScenarioPlanner.problems(scenario), name);
            }
        }
    }

    @Test void negativeTransferIsProvenAndFunctionVariablesDoNotLeak() throws Exception {
        Scenario scenario = bundled("odd-amounts.yaml");
        FlowDefinition transfer = flow("transfer", "Transfer"), balance = flow("balance", "Balance");
        Map<String, ProjectFunction> functions = Map.of(
                "transfer", new ProjectFunction("transfer", "Transfer", transfer.id(), Map.of("amount", ProjectFunction.Slot.variable("amount")), Map.of()),
                "balance", new ProjectFunction("balance", "Balance", balance.id(), Map.of(), Map.of("balance", ProjectFunction.Slot.variable("balance"))));
        Map<String, FlowDefinition> flows = Map.of(transfer.id(), transfer, balance.id(), balance);
        Shop caller = new Shop();
        var runner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), caller);
        List<ScenarioResult> results = new ArrayList<>();
        var setup = ScenarioSetup.empty().withFunctions(Map.of("transfer", new ScenarioSetup.Passed("transfer", Map.of()), "balance", new ScenarioSetup.Passed("balance", Map.of())));
        assertEquals(ScenarioRunner.End.DONE, runner.run(scenario, setup, results::add, ignored -> { }).end());
        assertTrue(results.stream().anyMatch(result -> result.verdict() == ScenarioResult.Verdict.PROVEN));
        assertTrue(caller.transferInputs.stream().allMatch(keys -> !keys.contains("balance")));
        var first = results.getFirst();
        assertTrue(first.sent().get(first.focus()).step().endsWith("Transfer"), "the transfer is shown, not the balance read: " + first);
        assertEquals(1, first.values().size(), "two rules on one value show it once");
    }

    @Test void anEmptyValueIsSentNotTakenForAMissingOne() throws Exception {
        Scenario scenario = bundled("odd-amounts.yaml");
        FlowDefinition transfer = flow("transfer", "Transfer"), balance = flow("balance", "Balance");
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
        new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.of(id.equals(transfer.id()) ? transfer : balance)), caller)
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
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("action", Map.of()), "worth", new ScenarioSetup.Passed("worth", Map.of())));

        for (boolean vulnerable : List.of(true, false)) {
            var runner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), new Checkout(vulnerable));
            List<ScenarioResult> results = new ArrayList<>();
            assertEquals(ScenarioRunner.End.DONE, runner.run(scenario, setup, results::add, ignored -> { }).end());
            if (vulnerable) {
                assertTrue(results.stream().anyMatch(r -> r.label().contains("Repeat 2 Coupon") && r.verdict() == ScenarioResult.Verdict.PROVEN));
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
            var runner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), new Exchange(halfUp));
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
        var runner = new ScenarioRunner(new ScenarioPlanner(id -> id.equals(fn.id()) ? Optional.of(fn) : Optional.empty(), id -> id.equals(action.id()) ? Optional.of(action) : Optional.empty()),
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
        var runner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.of(fn), id -> Optional.of(action)), caller);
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
        var runner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.of(fn), id -> Optional.of(action)),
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
        List<List<String>> orders = new ArrayList<>();
        FlowCaller caller = (flow, who, variables) -> {
            List<FlowStep> on = flow.steps().stream().filter(FlowStep::enabled).toList();
            if (flow.name().equals("action")) orders.add(on.stream().map(FlowStep::name).toList());
            Map<String, String> out = new HashMap<>(variables); out.put("value", "0");
            return new FlowCaller.Called(on.stream().map(s -> record(s, 200, true, ExecutionFailureType.NONE)).toList(), out, "");
        };
        Scenario scenario = simpleScenario(true).withRun(List.of(Scenario.Block.mutate("action", List.of(Scenario.Change.SWAP))));
        var setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("action", Map.of()), "worth", new ScenarioSetup.Passed("worth", Map.of())));
        new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), caller)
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
        var runner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), new Shop());
        var setup = new ScenarioSetup(Map.of("transfer", new ScenarioSetup.Passed("transfer", Map.of()), "balance", new ScenarioSetup.Passed("balance", Map.of())), Map.of(), "", "", List.of(), 1, 0);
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
        var runner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), interrupted);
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
        var runner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), failed);
        var setup = ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("action", Map.of()), "worth", new ScenarioSetup.Passed("worth", Map.of())));
        assertEquals(ScenarioRunner.End.FAILED, runner.run(scenario, setup, ignored -> { }, ignored -> { }).end());

        FlowCaller unsent = (flow, who, variables) -> {
            if (flow.name().equals("action")) return new FlowCaller.Called(List.of(), variables, "Action stopped");
            Map<String, String> out = new HashMap<>(variables); out.put("value", "0");
            return new FlowCaller.Called(List.of(record(flow.steps().getFirst(), 200, true, ExecutionFailureType.NONE)), out, "");
        };
        var unsentRunner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id))), unsent);
        ScenarioRunner.Summary summary = unsentRunner.run(scenario, setup, ignored -> { }, ignored -> { });
        assertEquals(ScenarioRunner.End.FAILED, summary.end());
        assertTrue(summary.note().contains("was not sent"));
    }

    private static Scenario simpleScenario(boolean mutate) {
        List<Scenario.Block> run = mutate
                ? List.of(Scenario.Block.mutate("action", List.of(Scenario.Change.REPEAT)))
                : List.of(Scenario.Block.call("action", Scenario.Who.ME, Map.of()));
        return new Scenario("scenario", 1, "simple", "Simple", "",
                List.of(new Scenario.Fn("action", List.of(), List.of(), ""), new Scenario.Fn("worth", List.of(), List.of("value"), "")),
                List.of(), run, List.of(Scenario.Rule.change("worth", "value", Scenario.Compare.AT_MOST, mutate ? "normal" : "0", Scenario.When.ALWAYS)));
    }

    private static Scenario bundled(String name) throws Exception {
        try (InputStream in = ScenarioRunnerTest.class.getResourceAsStream("/scenarios/" + name)) {
            return ScenarioFolder.read(new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static FlowDefinition flow(String id, String name) {
        var request = new StoredRequestTemplate("POST", "https", "example.test", 443, "/" + id, List.of(), "");
        var step = new FlowStep(id + "-step", name, true, "", request, List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
        return new FlowDefinition(id + "-flow", id, "", true, List.of(step), null, null, null);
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
