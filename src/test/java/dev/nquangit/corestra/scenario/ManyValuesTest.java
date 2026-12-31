package dev.nquangit.corestra.scenario;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ManyValuesTest {
    private final ProjectFunction pay = new ProjectFunction("1", "Thanh toán 2", "f1", Map.of("code", new ProjectFunction.Slot("s", "REQUEST_JSON_BODY", "code"), "order", ProjectFunction.Slot.variable("order_id")), Map.of());
    private final ProjectFunction order = new ProjectFunction("2", "fresh_order", "f2", Map.of("amount", ProjectFunction.Slot.variable("amount")), Map.of("id", ProjectFunction.Slot.variable("id")));
    private final ProjectFunction balance = new ProjectFunction("3", "balance", "f3", Map.of(), Map.of("value", ProjectFunction.Slot.variable("value")));

    private Optional<ProjectFunction> function(String id) { return List.of(pay, order, balance).stream().filter(function -> function.id().equals(id)).findFirst(); }

    @Test void becomesAScenarioThatIsCompleteAndIsReadBackTheSame() {
        ManyValues many = new ManyValues(pay, "code", Map.of("order", "{{order.id}}"), List.of(new ManyValues.Step(order, "order", Map.of("amount", "5"))), List.of(new ManyValues.Step(balance, "", Map.of())), false,
                new ManyValues.Check(balance, "value", Scenario.Compare.EXACTLY, "-5", Scenario.When.ACCEPTED));
        ScenarioTest test = many.test("Pay · coupons.txt", "A, B", "alice", null);
        assertEquals(List.of(), new ScenarioPlanner(this::function, id -> Optional.empty()).problems(test.scenario()));
        assertEquals(List.of("fresh_order", "Thanh_toan_2", "balance"), test.scenario().functions().stream().map(Scenario.Fn::name).toList());
        assertEquals("alice", test.setup().me());
        assertEquals(Map.of("values", "A, B"), test.setup().inputs());
        assertEquals(2, test.scenario().run().getFirst().blocks().size()); // the check reads the balance by itself
        ManyValues back = ManyValues.of(test, this::function);
        assertEquals(new ManyValues(pay, "code", many.filled(), many.before(), List.of(), false, many.check()), back);
        ScenarioTest again = new ManyValues(pay, "code", many.filled(), many.before(), List.of(), true, null).test("Pay · coupons.txt", "C", "", test);
        assertEquals(test.id(), again.id());
        assertTrue(ManyValues.of(again, this::function).refuse());
    }
    @Test void aTestMadeElsewhereIsNotReadAsOne() {
        assertNull(ManyValues.of(new ScenarioTest("t", "s", Scenario.create("s", "x"), null), this::function));
    }
}
