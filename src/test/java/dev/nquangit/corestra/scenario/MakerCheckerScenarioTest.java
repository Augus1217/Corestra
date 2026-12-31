package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.execution.ExecutionFailureType;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import dev.nquangit.corestra.http.answer.Answer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The bundled scenarios about a request that one person makes and another one approves, on a small server with roles. */
class MakerCheckerScenarioTest {
    private static final Map<String, String> ROLES = Map.of("mia", "create edit", "carl", "approve", "rita", "release", "bo", "create approve");
    private final Map<String, String> owner = new HashMap<>(), state = new HashMap<>(), amount = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    /** What the server forgets to check: roles, own, approval or edit. */
    private String forgets = "";

    private int answer(String step, String who, Map<String, String> values) {
        String id = values.get("id");
        if (step.equals("status")) { values.put("status", state.get(id)); return 200; }
        if (step.equals("details")) { values.put("amount", amount.get(id)); return 200; }
        sent.add(step + "/" + who);
        if (!forgets.equals("roles") && !ROLES.get(who).contains(step)) return 403;
        switch (step) {
            case "create" -> { id = "R" + (owner.size() + 1); owner.put(id, who); state.put(id, "PENDING"); values.put("id", id); }
            case "approve" -> { if (!forgets.equals("own") && owner.get(id).equals(who)) return 403; state.put(id, "APPROVED"); }
            case "edit" -> { if (!forgets.equals("edit") && !state.get(id).equals("PENDING")) return 409; amount.put(id, values.get("amount")); }
            default -> { if (!forgets.equals("approval") && !state.get(id).equals("APPROVED")) return 409; state.put(id, "RELEASED"); }
        }
        return 200;
    }

    private ScenarioResult run(String template, boolean reads, Map<String, String> people) {
        owner.clear(); state.clear(); sent.clear();
        Scenario scenario = FlowFitTest.bundled(template);
        Map<String, FlowDefinition> flows = new HashMap<>(); Map<String, ProjectFunction> functions = new HashMap<>();
        for (String name : List.of("create", "edit", "approve", "release", "status", "details")) {
            boolean read = name.equals("status") || name.equals("details");
            flows.put(name, new FlowDefinition(name, name, "", true, List.of(new FlowStep(name, name, true, "", new StoredRequestTemplate(read ? "GET" : "POST", "https", "bank.test", 443, "/" + name, List.of(), ""), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW)), null, null, null));
            functions.put(name, new ProjectFunction(name, name, name, name.equals("create") ? Map.of() : name.equals("edit") ? Map.of("id", ProjectFunction.Slot.variable("id"), "amount", ProjectFunction.Slot.variable("amount")) : Map.of("id", ProjectFunction.Slot.variable("id")),
                    name.equals("create") ? Map.of("id", ProjectFunction.Slot.variable("id")) : name.equals("details") ? Map.of("amount", ProjectFunction.Slot.variable("amount")) : name.equals("status") ? Map.of("status", ProjectFunction.Slot.variable("status")) : Map.of()));
        }
        Map<String, ScenarioSetup.Passed> passed = new HashMap<>();
        scenario.functions().forEach(fn -> { if (reads || !fn.optional()) passed.put(fn.name(), new ScenarioSetup.Passed(fn.name(), Map.of())); });
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(passed);
        for (var person : people.entrySet()) setup = setup.withPerson(Scenario.Who.of(person.getKey()), person.getValue());
        FlowCaller caller = (flow, who, variables) -> {
            Map<String, String> values = new HashMap<>(variables); FlowStep step = flow.steps().getFirst();
            int status = answer(step.name(), who, values);
            Map<String, String> found = new HashMap<>(values); found.entrySet().removeAll(variables.entrySet());
            return new FlowCaller.Called(List.of(new StepExecutionRecord(step.id(), "request", "HTTP/1.1 " + status + " X\r\n\r\n", status, true, "", 1, 1, status == 200 ? found : Map.of(), ExecutionFailureType.NONE)), values, "");
        };
        ScenarioPlanner planner = new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), id -> Optional.ofNullable(flows.get(id)));
        assertEquals(List.of(), planner.estimate(scenario, setup).problems());
        var runner = new ScenarioRunner(planner, caller, (who, record) -> Answer.byStatus(record.responseStatusCode()), id -> id);
        runner.settleMillis = 0; runner.lateMillis = 0;
        List<ScenarioResult> rows = new ArrayList<>();
        assertEquals(ScenarioRunner.End.DONE, runner.run(scenario, setup, rows::add, ignored -> { }).end());
        return rows.getLast();
    }
    private static final Map<String, String> TWO = Map.of("maker", "mia", "checker", "carl"), BOTH = Map.of("maker", "mia", "both", "bo"), THREE = Map.of("maker", "mia", "checker", "carl", "releaser", "rita");

    @Test void aServerThatKeepsThemApartIsOk() {
        for (boolean reads : List.of(true, false)) {
            assertEquals(ScenarioResult.Verdict.OK, run("approve-own-request", reads, TWO).verdict());
            assertEquals(List.of("create/mia", "approve/carl", "create/mia", "approve/mia"), sent);
            assertEquals(ScenarioResult.Verdict.OK, run("both-roles", reads, BOTH).verdict());
            assertEquals(List.of("create/mia", "approve/bo", "create/bo", "approve/bo"), sent);
            assertEquals(ScenarioResult.Verdict.OK, run("skip-approval", reads, THREE).verdict());
            assertEquals(List.of("create/mia", "approve/carl", "release/rita", "create/mia", "release/rita"), sent);
            assertEquals(ScenarioResult.Verdict.OK, run("edit-after-approval", reads, TWO).verdict());
            assertEquals(List.of("create/mia", "edit/mia", "approve/carl", "edit/mia"), sent);
        }
    }

    /** The control works on a request of its own, so it is there whatever the attack does. */
    @Test void whatGoesThroughAgainstTheRuleIsBroken() {
        forgets = "roles";
        assertEquals(ScenarioResult.Verdict.OK, run("approve-own-request", true, TWO).verdict(), "whose request it is was checked all the same");
        forgets = "own";
        assertEquals(ScenarioResult.Verdict.OK, run("approve-own-request", true, TWO).verdict(), "the missing role hides it: that is what the other scenario is for");
        for (boolean reads : List.of(true, false)) {
            ScenarioResult both = run("both-roles", reads, BOTH);
            assertEquals(ScenarioResult.Verdict.PROVEN, both.verdict(), both.toString());
        }
        assertEquals(Map.of("R1", "APPROVED", "R2", "APPROVED"), state);
        forgets = "approval";
        ScenarioResult skipped = run("skip-approval", true, THREE);
        assertEquals(ScenarioResult.Verdict.PROVEN, skipped.verdict(), skipped.toString());
        assertTrue(skipped.reasons().toString().contains("release"), skipped.toString());
        forgets = "edit";
        for (boolean reads : List.of(true, false)) assertEquals(ScenarioResult.Verdict.PROVEN, run("edit-after-approval", reads, TWO).verdict());
    }
}
