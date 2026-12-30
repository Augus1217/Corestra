package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowRuleSet;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.ScenarioFlows;
import org.junit.jupiter.api.Test;

import javax.swing.JCheckBox;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/** The function dialog for some steps of a flow: 1 Cart gives cartId, 2 Coupon and 3 Pay send it. */
class FunctionDialogPartTest {
    private static FlowStep step(String id, String name, boolean reads) {
        return new FlowStep(id, name, true, "", new StoredRequestTemplate("POST", "https", "shop.test", 443, "/" + id, List.of("Content-Type: application/json"), "{\"" + id + "Amount\":1}"), List.of(),
                !reads ? List.of() : List.of(new InjectRule("i" + id, "cart", true, InjectRule.Target.REQUEST_HEADER, "X-Cart", InjectRule.ValueSourceType.VARIABLE, "cartId", "", InjectRule.WriteStrategy.OVERWRITE, List.of())),
                List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
    }
    private static final FlowDefinition SHOP = new FlowDefinition("f", "Shop", "", true, List.of(
            step("cart", "Cart", false).withExtractRules(List.of(new ExtractRule("e", "cartId", true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.JSON_PATH, "id", "cartId", List.of()))),
            step("coupon", "Coupon", true), step("pay", "Pay", true)), FlowRuleSet.empty(), null, null);

    private static <T> T onEdt(Supplier<T> work) throws Exception {
        Object[] out = new Object[1];
        SwingUtilities.invokeAndWait(() -> out[0] = work.get());
        @SuppressWarnings("unchecked") T value = (T) out[0];
        return value;
    }
    private static FunctionDialog.Editor open(ProjectFunction function) throws Exception {
        FunctionDialog.Editor editor = onEdt(() -> new FunctionDialog.Editor(function, null, List.of(SHOP), new ScenarioFlows(() -> List.of(SHOP), List::of, List::of), List.of(), null));
        settle(editor);
        return editor;
    }
    private static void settle(FunctionDialog.Editor editor) throws Exception {
        for (long until = System.nanoTime() + 20_000_000_000L; !onEdt(() -> editor.worker == null || editor.worker.isDone()); Thread.sleep(10)) assertTrue(System.nanoTime() < until, "the flow was not read");
        onEdt(() -> null);
    }
    private static void choose(FunctionDialog.Editor editor, int first, int last) throws Exception {
        onEdt(() -> { editor.first.setSelectedIndex(first); return null; });
        settle(editor); // a change of the second end must not hide what the first one took
        onEdt(() -> { editor.last.setSelectedIndex(last); return null; });
        settle(editor);
    }
    private static JCheckBox tick(FunctionDialog.Editor editor) {
        return Arrays.stream(((JPanel) editor.slots.getComponent(0)).getComponents()).filter(JCheckBox.class::isInstance).map(JCheckBox.class::cast).findFirst().orElse(null);
    }

    @Test void theWholeFlowIsTheDefaultAndNothingIsStoredForIt() throws Exception {
        FunctionDialog.Editor editor = open(null);
        ProjectFunction made = onEdt(editor::value);
        assertTrue(made.whole());
        assertEquals("Shop", made.name());
        assertNull(onEdt(() -> tick(editor)));
        choose(editor, 1, 2);
        assertEquals("Coupon to Pay", onEdt(editor::value).name(), "not the name of the whole flow");
        choose(editor, 0, 2);
        assertTrue(onEdt(editor::value).whole());
        assertEquals(List.of(), onEdt(() -> List.copyOf(editor.params)), "the parameter of a step left out went with it");
    }

    @Test void aValueOfAStepLeftOutBecomesATickedParameter() throws Exception {
        FunctionDialog.Editor editor = open(null);
        choose(editor, 1, 2);
        assertEquals("cartId, set by 1 Cart", onEdt(() -> tick(editor).getText()));
        assertTrue(onEdt(() -> tick(editor).isSelected()));
        ProjectFunction made = onEdt(editor::value);
        assertEquals(List.of("coupon", "pay"), List.of(made.from(), made.to()));
        assertEquals(Map.of("cartId", ProjectFunction.Slot.variable("cartId")), made.params());
        assertEquals(" ", onEdt(editor.problem::getText));
        onEdt(() -> { tick(editor).doClick(); return null; });
        assertEquals(Map.of(), onEdt(editor::value).params());
        assertEquals("Nothing gives cartId a value: tick it, or set a default in the Flow settings.", onEdt(editor.problem::getText));
    }

    @Test void aValueTheScenarioAsksForCanBeTakenAwayAndGivenBack() throws Exception {
        ProjectFunction part = new ProjectFunction("p", "Pay", "f", Map.of("cartId", ProjectFunction.Slot.variable("cartId")), Map.of()).withSteps("coupon", "pay");
        for (ProjectFunction function : Arrays.asList(part, null)) {
            FunctionDialog.Editor editor = onEdt(() -> new FunctionDialog.Editor(function, new dev.nquangit.corestra.scenario.Scenario.Fn("pay", List.of("cartId"), List.of(), ""), List.of(SHOP), new ScenarioFlows(() -> List.of(SHOP), List::of, List::of), List.of(), null));
            settle(editor);
            if (function == null) choose(editor, 1, 2);
            assertTrue(onEdt(() -> tick(editor).isSelected()));
            onEdt(() -> { tick(editor).doClick(); return null; });
            assertFalse(onEdt(() -> tick(editor).isSelected()));
            assertEquals("Connect parameter “cartId”.", onEdt(editor::problem));
            assertEquals("Not connected", onEdt(() -> editor.params.getFirst().preview.getText()));
            onEdt(() -> { tick(editor).doClick(); return null; });
            assertTrue(onEdt(() -> tick(editor).isSelected()));
            assertEquals(1, editor.params.size());
            assertNull(onEdt(editor::problem));
            assertEquals(ProjectFunction.Slot.variable("cartId"), onEdt(() -> editor.value().params().get("cartId")));
        }
    }

    @Test void aParameterOfAnotherNameIsGivenBackToo() throws Exception {
        ProjectFunction part = new ProjectFunction("p", "Pay", "f", Map.of("basket", ProjectFunction.Slot.variable("cartId")), Map.of()).withSteps("coupon", "pay");
        FunctionDialog.Editor editor = onEdt(() -> new FunctionDialog.Editor(part, new dev.nquangit.corestra.scenario.Scenario.Fn("pay", List.of("basket"), List.of(), ""), List.of(SHOP), new ScenarioFlows(() -> List.of(SHOP), List::of, List::of), List.of(), null));
        settle(editor);
        onEdt(() -> { tick(editor).doClick(); return null; });
        assertEquals("Connect parameter \u201cbasket\u201d.", onEdt(editor::problem));
        choose(editor, 2, 2);
        assertEquals(1, editor.params.size(), "no second parameter for a value the user took away");
        choose(editor, 1, 2);
        onEdt(() -> { tick(editor).doClick(); return null; });
        assertEquals(1, editor.params.size());
        assertEquals(ProjectFunction.Slot.variable("cartId"), onEdt(() -> editor.value().params().get("basket")));
    }

    @Test void choicesThatDoNotFitAreNamedAndTheOthersStay() throws Exception {
        ProjectFunction.Slot coupon = new ProjectFunction.Slot("coupon", "JSON", "couponAmount"), pay = new ProjectFunction.Slot("pay", "JSON", "payAmount");
        FunctionDialog.Editor probe = open(null);
        List<ProjectFunction.Slot> places = onEdt(() -> probe.choices.params().stream().map(choice -> choice.slot()).toList());
        ProjectFunction.Slot first = places.stream().filter(slot -> slot.selector().contains(coupon.selector())).findFirst().orElseThrow(), second = places.stream().filter(slot -> slot.selector().contains(pay.selector())).findFirst().orElseThrow();
        FunctionDialog.Editor editor = open(new ProjectFunction("p", "Buy", "f", new java.util.LinkedHashMap<>(Map.of("discount", first, "amount", second)), Map.of(), "coupon"));
        choose(editor, 2, 2);
        String said = onEdt(editor.dropped::getText);
        assertTrue(said.startsWith("Not among these steps, so no longer chosen: the step that decides (2 Coupon), discount (") && !said.contains("amount ("), said);
        assertTrue(onEdt(editor.dropped::isVisible));
        assertEquals("Connect parameter “discount”.", onEdt(editor::problem));
        assertEquals("Buy", onEdt(editor.name::getText), "a header may call it by this name");
        choose(editor, 1, 2);
        assertNull(onEdt(editor::problem), "the choice is back with its step");
        assertEquals(first, onEdt(editor::value).params().get("discount"));
        assertEquals(second, onEdt(editor::value).params().get("amount"));
        assertEquals("coupon", onEdt(editor::value).decides());
    }

    @Test void aDeletedEndIsShownAndNeverReplacedByTheWholeFlow() throws Exception {
        ProjectFunction broken = new ProjectFunction("p", "Buy", "f", Map.of(), Map.of(), "pay").withSteps("gone", "pay");
        FunctionDialog.Editor editor = open(broken);
        assertEquals("A step that was deleted", String.valueOf(onEdt(editor.first::getSelectedItem)));
        assertEquals("error", onEdt(() -> editor.first.getClientProperty("JComponent.outline")));
        assertEquals("Choose the first step again: it was deleted from the flow.", onEdt(editor::problem));
        assertEquals("3 Pay", String.valueOf(onEdt(editor.decides::getSelectedItem)), "that one is still there");
        choose(editor, 1, 2);
        assertNull(onEdt(() -> editor.first.getClientProperty("JComponent.outline")));
        assertEquals("coupon", onEdt(editor::value).from());
        choose(editor, 2, 1);
        assertEquals("The first step comes after the last one.", onEdt(editor::problem));
        assertEquals("The first step comes after the last one.", onEdt(editor.problem::getText));
    }
}
