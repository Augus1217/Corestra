package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioSetup;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScenarioRefactorTest {
    @Test
    void functionRenameReachesBlocksRulesSetupAndTemplates() {
        Scenario scenario = new Scenario(Scenario.KIND, Scenario.VERSION, "s", "Checkout", "{{pay.receipt}}",
                List.of(new Scenario.Fn("pay", List.of("amount"), List.of("receipt"), "")),
                List.of(new Scenario.Input("memo", "{{pay.receipt}}", "")),
                List.of(Scenario.Block.call("pay", Scenario.Who.ME, Map.of("amount", "{{pay.receipt}}"))),
                List.of(new Scenario.Rule(List.of(new Scenario.Term("pay", "receipt", "{{pay.receipt}}")),
                        Scenario.Who.ME, Map.of("amount", "{{pay.receipt}}"), Scenario.Measure.CHANGE,
                        Scenario.Compare.AT_MOST, "{{pay.receipt}}", Scenario.When.ALWAYS, null)));
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of("pay", new ScenarioSetup.Passed("pf", Map.of())))
                .withInputs(Map.of("memo", "{{pay.receipt}}"));

        ScenarioRefactor.Renamed renamed = ScenarioRefactor.function(scenario, setup, "pay", "charge");

        assertEquals("charge", renamed.scenario().functions().getFirst().name());
        assertEquals("charge", renamed.scenario().run().getFirst().call());
        assertEquals("charge", renamed.scenario().rules().getFirst().value().getFirst().call());
        assertEquals("{{charge.receipt}}", renamed.scenario().about());
        assertEquals("{{charge.receipt}}", renamed.scenario().run().getFirst().with().get("amount"));
        assertEquals("pf", renamed.setup().functions().get("charge").functionId());
        assertEquals("{{charge.receipt}}", renamed.setup().inputs().get("memo"));
    }

    @Test
    void aPersonIsRenamedWhereverTheScenarioNamesThem() {
        Scenario.Who maker = Scenario.Who.of("maker"), author = Scenario.Who.of("author"), checker = Scenario.Who.of("checker");
        Scenario.Term own = new Scenario.Term("status", "text", "", maker), others = new Scenario.Term("status", "text", "", checker);
        Scenario scenario = Scenario.create("s", "S").withPeople(List.of(new Scenario.Person("maker", "Creates"), new Scenario.Person("checker", "")))
                .withRun(List.of(Scenario.Block.call("create", maker, Map.of()).withMustAccept(true), Scenario.Block.repeat("2", List.of(Scenario.Block.call("approve", maker, Map.of()), Scenario.Block.call("approve", checker, Map.of()), Scenario.Block.call("approve", null, Map.of())))))
                .withRules(List.of(Scenario.Rule.refused(maker), new Scenario.Rule(List.of(own, others), maker, Map.of(), null, null, "0", null, null)));

        Scenario renamed = ScenarioRefactor.person(scenario, "maker", new Scenario.Person("author", "Writes"));

        assertEquals(List.of(new Scenario.Person("author", "Writes"), new Scenario.Person("checker", "")), renamed.people());
        assertEquals(author, renamed.run().getFirst().as());
        assertEquals(true, renamed.run().getFirst().mustAccept());
        assertEquals(java.util.Arrays.asList(author, checker, null), renamed.run().get(1).blocks().stream().map(Scenario.Block::as).toList());
        assertEquals(author, renamed.rules().getFirst().refuse());
        assertEquals(List.of(author, checker), renamed.rules().getLast().value().stream().map(Scenario.Term::of).toList());
        assertEquals(author, renamed.rules().getLast().of());
        Scenario made = ScenarioRefactor.function(scenario.withFunctions(List.of(new Scenario.Fn("create", List.of(), List.of("id"), ""))), dev.nquangit.corestra.scenario.ScenarioSetup.empty(), "create", "make").scenario();
        assertEquals("make", made.run().getFirst().call());
        assertEquals(true, made.run().getFirst().mustAccept(), "another name of the function drops nothing");
        assertEquals(scenario.people(), made.people());
        Scenario called = ScenarioRefactor.call(made, List.of(0), "first");
        assertEquals(List.of(true, "first"), List.of(called.run().getFirst().mustAccept(), called.run().getFirst().name()));
        assertEquals(scenario.people(), called.people());
        assertEquals(scenario, ScenarioRefactor.person(renamed, "author", scenario.people().getFirst()), "nothing else changed");
    }

    private static Scenario orders(Scenario.Block... run) {
        return new Scenario(Scenario.KIND, Scenario.VERSION, "s", "S", "", List.of(new Scenario.Fn("order", List.of(), List.of("id"), ""), new Scenario.Fn("pay", List.of("id"), List.of(), "")),
                List.of(), List.of(run), List.of(new Scenario.Rule(List.of(new Scenario.Term("order", "id", "")), null, Map.of("id", "{{order.id}}"), null, null, "0", null, null)));
    }
    private static Scenario.Block order() { return Scenario.Block.call("order", null, Map.of()); }
    private static Scenario.Block pay(String id) { return Scenario.Block.call("pay", null, Map.of("id", id)); }
    private static String id(Scenario scenario, int at) { return scenario.run().get(at).with().get("id"); }

    @Test
    void aNamedCallTakesOnlyThePlacesThatReadIt() {
        Scenario two = orders(order(), pay("{{ order.id }}"), order(), pay("{{order.id}}"));

        Scenario first = ScenarioRefactor.call(two, List.of(0), "a");
        assertEquals("a", first.run().getFirst().name());
        assertEquals("{{ a.id }}", id(first, 1));
        assertEquals("{{order.id}}", id(first, 3), "that one reads the second order");
        assertEquals("{{order.id}}", first.rules().getFirst().with().get("id"));

        Scenario both = ScenarioRefactor.call(first, List.of(2), "b");
        assertEquals("{{b.id}}", id(both, 3));
        assertEquals("{{b.id}}", both.rules().getFirst().with().get("id"));
        assertEquals("order", both.rules().getFirst().value().getFirst().call(), "a rule reads the function, not the call");

        assertEquals("{{ c.id }}", id(ScenarioRefactor.call(both, List.of(0), " c "), 1));
        assertEquals(two, ScenarioRefactor.call(ScenarioRefactor.call(both, List.of(0), ""), List.of(2), null));
    }

    @Test
    void callsAtTheSameTimeReadWhatWasThereBefore() {
        Scenario scenario = orders(order(), Scenario.Block.repeat("2", List.of(order(), pay("{{order.id}}"))).withTogether(true), pay("{{order.id}}"));

        Scenario inside = ScenarioRefactor.call(scenario, List.of(1, 0), "a");
        assertEquals("{{order.id}}", inside.run().get(1).blocks().get(1).with().get("id"));
        assertEquals("{{a.id}}", id(inside, 2));
        assertEquals("{{b.id}}", ScenarioRefactor.call(scenario, List.of(0), "b").run().get(1).blocks().get(1).with().get("id"));
    }

    @Test
    void aListFromAFunctionFollowsItsFunctionAndItsPerson() {
        String list = "1, each(orders.ids as maker up to 5), \"each(orders.ids)\"";
        Scenario scenario = Scenario.create("s", "S").withPeople(List.of(new Scenario.Person("maker", ""))).withInputs(List.of(new Scenario.Input("ids", list, "")))
                .withRun(List.of(Scenario.Block.vary("id", list, List.of())));
        var renamed = ScenarioRefactor.function(scenario, ScenarioSetup.empty().withInputs(Map.of("ids", list)), "orders", "invoices");
        String now = "1, each(invoices.ids as maker up to 5), \"each(orders.ids)\"";
        assertEquals(now, renamed.scenario().run().getFirst().values()); assertEquals(now, renamed.scenario().inputs().getFirst().value()); assertEquals(now, renamed.setup().inputs().get("ids"));
        Scenario person = ScenarioRefactor.person(scenario, "maker", new Scenario.Person("author", ""));
        assertEquals(list.replace("maker", "author"), person.run().getFirst().values()); assertEquals(list.replace("maker", "author"), person.inputs().getFirst().value());
    }

    @Test
    void aRenameLeavesATextThatOnlyLooksLikeAPlaceholder() {
        Scenario renamed = ScenarioRefactor.call(orders(order(), pay("\\{{order.id}} {{order.id}} \\\\{{order.id}}")), List.of(0), "a");
        assertEquals("\\{{order.id}} {{a.id}} \\\\{{a.id}}", id(renamed, 1));
    }
}
