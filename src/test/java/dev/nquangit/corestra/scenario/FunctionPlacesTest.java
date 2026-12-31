package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.*;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.extract.ExtractionService;
import dev.nquangit.corestra.http.extract.HttpMessageSnapshot;
import dev.nquangit.corestra.scenario.ProjectFunction.Slot;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The places of a flow a function can fill or read, and what goes out where a call gives nothing. */
class FunctionPlacesTest {
    private static FlowStep step(String name, String method, String path, String body, String... headers) {
        return new FlowStep(name, name, true, "", new StoredRequestTemplate(method, "https", "shop.test", 443, path, List.of(headers), body), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
    }
    private static FlowDefinition flow(FlowStep... steps) { return new FlowDefinition("flow", "Flow", "", true, List.of(steps), null, null, null); }
    private static FlowDefinition with(FlowDefinition flow, Map<String, String> defaults) {
        return new FlowDefinition(flow.id(), flow.name(), "", true, flow.steps(), flow.rules().withDefaultVariables(defaults), null, null);
    }
    private static FlowStep answered(FlowStep step, String body) { return step.withLastResponseRaw(Base64.getEncoder().encodeToString(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n" + body).getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
    private static Slot path(String step, String selector) { return new Slot(step, "REQUEST_PATH_PART", selector); }
    private static List<String> labels(List<FunctionSlots.Choice> places) { return places.stream().map(FunctionSlots.Choice::label).toList(); }
    private static String says(FlowDefinition flow, Slot slot) {
        var left = FunctionSlots.notGiven(flow, new ProjectFunction("f", "F", "flow", Map.of("x", slot), Map.of())).get("x");
        return left == null ? "needed" : left.says();
    }

    @Test void theIdsInThePathAreOfferedAndItsWordsComeLast() {
        var places = FunctionSlots.params(flow(step("Pay", "POST", "/api/v2/orders/88214/pay?x=1", "{\"amount\":5}", "X-A: 1")), false);
        assertEquals(List.of("Step 1 Pay · query x", "Step 1 Pay · JSON amount", "Step 1 Pay · Path · part 4", "Step 1 Pay · header X-A", "Step 1 Pay · Path · part 1", "Step 1 Pay · Path · part 2", "Step 1 Pay · Path · part 3", "Step 1 Pay · Path · part 5"), labels(places));
        var order = places.get(2);
        assertEquals(path("Pay", "/api/v2/orders/*/pay"), order.slot());
        assertEquals("88214", order.preview());
        assertEquals("orderId", order.name());
        assertEquals(order, FunctionSlots.best(places, "orderId"));
        assertNull(FunctionSlots.best(places, "pay"), "a word beside the place is not its name");
    }

    @Test void aPlaceInThePathIsGoneWhenThePathIsAnotherOne() {
        Slot slot = path("Pay", "/orders/*/pay");
        assertEquals("", FunctionSlots.gone(flow(step("Pay", "POST", "/orders/9/pay", "")), slot));
        String gone = FunctionSlots.gone(flow(step("Pay", "POST", "/orders", "")), slot);
        assertTrue(gone.startsWith("part 2 of the path in 1 Pay, but"), gone);
        assertFalse(FunctionSlots.gone(flow(step("Pay", "POST", "/carts/9/pay", "")), slot).isEmpty());
        assertTrue(FunctionSlots.gone(flow(step("Pay", "POST", "/x", "{\"a\":1}")), new Slot("Pay", "REQUEST_JSON_PATH", "b")).startsWith("JSON b in 1 Pay, but"));
    }

    @Test void whatACallLeavesOutIsNamed() {
        FlowDefinition flow = with(flow(step("Pay", "POST", "/orders/7?q=&w=a%20b", "{\"amount\":5,\"note\":\"\",\"who\":\"{{who}}\",\"n\":{{n}}}", "Cookie: sid=1; t=2", "X-A: v")
                .withInjectRules(List.of(new InjectRule("r", "r", true, InjectRule.Target.REQUEST_HEADER, "x-a", InjectRule.ValueSourceType.STATIC, "", "z", InjectRule.WriteStrategy.OVERWRITE)))), Map.of("who", "ann"));
        assertEquals("as captured, 5", says(flow, new Slot("Pay", "REQUEST_JSON_PATH", "amount")));
        assertEquals("as captured, empty", says(flow, new Slot("Pay", "REQUEST_JSON_PATH", "note")));
        assertEquals("as the flow has it, {{who}}", says(flow, new Slot("Pay", "REQUEST_JSON_PATH", "who")));
        assertEquals("as the flow has it, {{n}}", says(flow, new Slot("Pay", "REQUEST_JSON_PATH", "n")));
        assertEquals("as captured, 7", says(flow, path("Pay", "/orders/*")));
        assertEquals("as captured, empty", says(flow, new Slot("Pay", "REQUEST_QUERY_PARAMETER", "q")));
        assertEquals("as captured, a b", says(flow, new Slot("Pay", "REQUEST_QUERY_PARAMETER", "w")));
        assertEquals("as captured, 2", says(flow, new Slot("Pay", "REQUEST_COOKIE", "t")));
        assertEquals("set by a rule of the flow", says(flow, new Slot("Pay", "REQUEST_HEADER", "X-A")));
        assertEquals("the flow’s default, ann", says(flow, Slot.variable("who")));
        assertEquals("needed", says(flow, Slot.variable("orderId")));
    }

    @Test void everyOneOfAListIsAResultAndReadsAsAnArray() {
        String body = "{\"orders\":[{\"id\":7,\"owner\":{\"name\":\"a\"}},{\"id\":8,\"owner\":{\"name\":\"b\"}}],\"tags\":[\"x\",\"y\"],\"odd key\":[{\"n\":1}]}";
        var results = FunctionSlots.returns(flow(answered(step("List", "GET", "/orders", ""), body)));
        Map<String, FunctionSlots.Choice> every = new LinkedHashMap<>();
        for (var result : results) if (result.label().contains(" every ")) every.put(result.label().replace("Step 1 List · ", ""), result);
        assertEquals(List.of("JSON every id in orders", "JSON every owner.name in orders", "JSON every value in tags", "JSON every n in odd key"), List.copyOf(every.keySet()), labels(results).toString());
        var ids = every.get("JSON every id in orders");
        assertEquals("$.orders[*].id", ids.slot().selector());
        assertEquals("[7,8]", ids.preview());
        assertEquals("ids", ids.name());
        var answer = new HttpMessageSnapshot("HTTP/1.1 200 OK", List.of("Content-Type: application/json"), body);
        for (var each : every.values()) {
            assertTrue(FunctionSlots.every(each.slot()));
            var read = new ExtractionService().extract(new ExtractRule("e", "e", true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.JSON_PATH, each.slot().selector(), "out", List.of())
                    .withJsonResultMode(ExtractRule.JsonResultMode.ALL), null, answer);
            assertEquals(each.preview(), read.value(), each.label());
        }
    }

    @Test void aListAtTheTopHasAName() {
        var results = FunctionSlots.returns(flow(answered(step("List", "GET", "/orders", ""), "[{\"id\":7},{\"id\":8}]")));
        assertTrue(labels(results).contains("Step 1 List · JSON every id in the list"), labels(results).toString());
    }

    private static List<String> named(List<SuggestedPlaces.Place> places) { return places.stream().map(place -> (place.ticked() ? "+" : "-") + place.name()).toList(); }
    private static List<String> params(FlowDefinition flow) { return named(SuggestedPlaces.params(flow, FunctionSlots.params(flow, false), FunctionSlots.needs(flow, false))); }

    @Test void whatATestChangesIsTickedFirstAndAtMostThree() {
        assertEquals(List.of("+quantity", "+amount", "+couponCode", "-role", "-orderId", "-note"), params(flow(step("Pay", "POST", "/orders/88214/pay?utm_source=x",
                "{\"note\":\"n\",\"role\":\"user\",\"couponCode\":\"SAVE\",\"countryCode\":\"VN\",\"items\":[{\"quantity\":1}],\"amount\":5,\"csrf_token\":\"abc\",\"traceId\":\"8\"}", "X-Amount: 1", "Cookie: amount=1"))));
        assertEquals(List.of("+to", "-userId"), params(flow(step("Send", "POST", "/send", "{\"to\":\"bob\",\"userId\":7}"))), "who it is about is not guessed");
        assertEquals(List.of("+price", "-price2"), params(flow(step("Buy", "POST", "/buy", "[{\"price\":7},{\"price\":8}]"))), "which of several is not guessed");
    }

    @Test void whatAnEarlierStepGivesIsNotSuggested() {
        FlowStep cart = answered(step("Cart", "POST", "/cart", "{}"), "{\"cart\":\"C-7781\",\"total\":150000}");
        assertEquals(List.of("+amount"), params(flow(cart, step("Pay", "POST", "/pay", "{\"cartId\":\"C-7781\",\"amount\":150000}"))));
        FlowStep given = step("Pay", "POST", "/pay", "{\"orderId\":1}").withInjectRules(List.of(new InjectRule("r", "r", true, InjectRule.Target.REQUEST_JSON_PATH, "orderId", InjectRule.ValueSourceType.STATIC, "", "z", InjectRule.WriteStrategy.OVERWRITE)));
        assertEquals(List.of(), params(flow(given)));
    }

    @Test void aBalanceANewIdATokenAndAStateAreResults() {
        FlowDefinition flow = flow(answered(step("Pay", "POST", "/pay", "{\"orderId\":\"o-55\"}"), "{\"status\":\"paid\",\"orderId\":\"o-55\",\"paymentId\":\"p-9\",\"message\":\"ok\",\"balance\":70,\"lines\":[{\"id\":1},{\"id\":2}]}"));
        assertEquals(List.of("+balance", "+paymentId", "+status"), named(SuggestedPlaces.returns(flow, FunctionSlots.returns(flow))).stream().filter(name -> name.startsWith("+")).toList());
        assertTrue(named(SuggestedPlaces.returns(flow, FunctionSlots.returns(flow))).contains("-orderId"), "it was sent, so it is not new");
    }

    @Test void aFlowThatOnlyListsThingsIsAskedForTheirIds() {
        FlowDefinition flow = flow(answered(step("My orders", "GET", "/orders", ""), "{\"orders\":[{\"id\":\"88201\",\"amount\":5},{\"id\":\"88203\",\"amount\":5}]}"));
        List<SuggestedPlaces.Place> places = SuggestedPlaces.returns(flow, FunctionSlots.returns(flow));
        List<SuggestedPlaces.Place> ticked = places.stream().filter(SuggestedPlaces.Place::ticked).toList();
        assertEquals(1, ticked.size(), named(places).toString());
        assertTrue(FunctionSlots.every(ticked.getFirst().choice().slot()) && ticked.getFirst().choice().slot().selector().endsWith("id"), ticked.toString());
    }
}
