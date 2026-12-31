package dev.nquangit.corestra.ui.scenario;

import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import dev.nquangit.corestra.integration.ManualTestMessages;
import dev.nquangit.corestra.integration.calls.CallHeaders;
import dev.nquangit.corestra.scenario.ProjectFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/** The form that writes a function call into a Repeater request. */
@ResourceLock("MontoyaObjectFactory")
class CallDialogTest {
    private static final List<ProjectFunction> FUNCTIONS = List.of(function("create_order", List.of("amount"), List.of("id")),
            function("refund", List.of("order", "payment"), List.of("status")), function("Đặt lại", List.of(), List.of()));
    private static final String ORDER = "X-Corestra-Before: k7f2 order = create_order {\"amount\": 5}\r\n";
    private static final String UNDO = "X-Corestra-After: k7f2 undo = refund {\"order\": \"{{order.id}}\", \"payment\": {\"id\": \"{{response.json.id}}\"}}\r\n";
    /** amount is a place of a captured request, order and payment are variables without a default. */
    private static final java.util.function.Function<ProjectFunction, Map<String, dev.nquangit.corestra.scenario.FunctionSlots.NotGiven>> NOT_GIVEN = function -> function.params().containsKey("amount")
            ? Map.of("amount", new dev.nquangit.corestra.scenario.FunctionSlots.NotGiven("5", "as captured, 5")) : Map.of();
    private MontoyaObjectFactory old;

    @BeforeEach void setUp() { old = ObjectFactoryLocator.FACTORY; ObjectFactoryLocator.FACTORY = ManualTestMessages.factory(); }
    @AfterEach void restore() { ObjectFactoryLocator.FACTORY = old; }

    @Test void aNewCallGetsAFreeNameAndIsWrittenAfterTheOthers() {
        HttpRequest request = request(ORDER);
        CallDialog.Form form = form(true, request, null, "");
        assertEquals("order2", form.name.getText(), "order is taken");
        assertEquals("The request and later calls can use {{order2.id}}", form.usage.getText());
        form.fields.get("amount").setText("{{order.id}}");
        assertEquals("X-Corestra-Before: key order2 = create_order {\"amount\": \"{{order.id}}\"}", form.preview.getText());
        assertFalse(form.refused(), form.problem.getText());
        assertEquals(List.of("k7f2 order = create_order {\"amount\": 5}", "key order2 = create_order {\"amount\": \"{{order.id}}\"}"), calls(CallDialog.written(request, form.lines())));
        assertEquals("{\"amount\": 9, \"note\": \"ế\"}", utf8(CallDialog.written(request, form.lines()).bodyToString()));
    }

    @Test void theCallUnderTheCaretIsChangedInItsPlaceAndAnObjectStaysOne() {
        HttpRequest request = request(ORDER + UNDO + "X-Corestra-After: k7f2 clean = \\u0110\\u1eb7t l\\u1ea1i\r\n");
        CallDialog.Form form = form(false, request, null, CallDialog.lines(request).get(1).value());
        assertEquals("undo", form.name.getText());
        assertEquals("refund", ((ProjectFunction) form.function.getSelectedItem()).name());
        assertEquals("{\"id\":\"{{response.json.id}}\"}", form.fields.get("payment").getText());
        form.fields.get("order").setText("7");
        assertFalse(form.refused(), form.problem.getText());
        HttpRequest changed = CallDialog.written(request, form.lines());
        assertEquals(3, calls(changed).size());
        assertEquals("key undo = refund {\"order\": \"7\", \"payment\": {\"id\":\"{{response.json.id}}\"}}", calls(changed).get(1));
    }

    @Test void theValuesAreThoseThatExistWhenTheCallRuns() {
        HttpRequest request = request(ORDER + UNDO);
        List<String> before = values(form(true, request, response(), ""));
        assertTrue(before.containsAll(List.of("{{order.id}}", "{{request.json.amount}}", "{{request.header.Host}}")), before.toString());
        assertTrue(before.stream().noneMatch(value -> value.contains("response") || value.contains("undo") || value.contains("X-Corestra")), before.toString());

        List<String> after = values(form(false, request, response(), ""));
        assertTrue(after.containsAll(List.of("{{order.id}}", "{{undo.status}}", "{{response.status}}", "{{response.json.data[0].id}}", "{{response.cookie.sid}}",
                "{{response.header.Location}}", "{{response.body}}", "{{request.json.amount}}")), after.toString());
        assertFalse(values(form(false, request, response(), CallDialog.lines(request).get(1).value())).contains("{{undo.status}}"), "a call cannot read itself");
    }

    @Test void aValueGoesToTheCaretOfTheFieldLastUsed() {
        CallDialog.Form form = form(false, request(ORDER), response(), "");
        form.function.setSelectedIndex(1);
        form.fields.get("order").setText("<>");
        form.fields.get("order").setCaretPosition(1);
        form.values.setSelectedIndex(IntStream.range(0, form.model.size()).filter(i -> form.model.get(i).placeholder().equals("{{order.id}}")).findFirst().orElseThrow());
        form.values.getActionMap().get("corestra.insert").actionPerformed(null);
        assertEquals("<{{order.id}}>", form.fields.get("order").getText());
    }

    @Test void aMistakeIsToldInTheFormAndGoesWhenItIsMended() {
        CallDialog.Form form = form(true, request(ORDER + UNDO), null, "");
        assertFalse(form.problem.isVisible(), "nothing is red before the first try");
        form.name.setText("request");
        assertTrue(form.refused());
        assertTrue(form.problem.getText().contains("already means something else"), form.problem.getText());
        form.name.setText("undo");
        assertTrue(form.problem.getText().contains("used by two calls"), form.problem.getText());
        form.name.setText("mine");
        assertFalse(form.problem.isVisible(), form.problem.getText());
        form.fields.get("amount").setText("{{response.status}}");
        assertTrue(form.problem.getText().contains("known only after"), form.problem.getText());
    }

    @Test void theArgumentsStayWhenAnotherFunctionIsPicked() {
        CallDialog.Form form = form(false, request(ORDER + UNDO.replace("= refund", "= pay_back")), null, "k7f2 undo = pay_back {\"order\": \"{{order.id}}\", \"payment\": {\"id\": \"{{response.json.id}}\"}}");
        assertNull(form.function.getSelectedItem());
        form.function.setSelectedItem(FUNCTIONS.get(1)); // the function has got another name
        assertEquals("{{order.id}}", form.fields.get("order").getText());
        assertTrue(form.value().contains("\"payment\": {\"id\""), form.value());
        form.fields.get("payment").setText("p-1");
        form.function.setSelectedItem(FUNCTIONS.get(0));
        form.function.setSelectedItem(FUNCTIONS.get(1));
        assertTrue(form.value().contains("\"payment\": \"p-1\""), form.value());
    }

    @Test void onlyValuesThatCanBeReadAreOffered() {
        HttpResponse odd = ManualTestMessages.response("HTTP/1.1 200 OK\r\nX-Corestra-Result: {}\r\nSet-Cookie: a|b=1\r\n\r\n{\"x|y\": 1, \"{z}\": 2, \"ok\": 3}");
        List<String> offered = values(form(false, request(ORDER), odd, ""));
        assertTrue(offered.stream().anyMatch(value -> value.contains("{{response.json.ok}}")), offered.toString());
        assertTrue(offered.stream().noneMatch(value -> value.contains("Corestra-Result") || value.contains("|") || value.contains("{z}")), offered.toString());
    }

    @Test void anEmptyFieldIsNotGivenAndTwoQuotesAreAnEmptyValue() {
        CallDialog.Form form = form(true, request(""), null, "");
        assertEquals("as captured, 5", form.fields.get("amount").getClientProperty("JTextField.placeholderText"));
        assertEquals("key order = create_order", form.value());
        assertFalse(form.refused(), form.problem.getText());
        form.fields.get("amount").setText("\"\"");
        assertEquals("key order = create_order {\"amount\": \"\"}", form.value());

        HttpRequest request = request("X-Corestra-Before: k7f2 order = create_order {\"amount\": \"\"}\r\n");
        form = form(true, request, null, CallDialog.lines(request).getFirst().value());
        assertEquals("\"\"", form.fields.get("amount").getText(), "what the header says stays");
        assertEquals("key order = create_order {\"amount\": \"\"}", form.value());

        form = form(true, request(""), null, "");
        form.function.setSelectedItem(FUNCTIONS.get(1));
        assertEquals("needs a value", form.fields.get("order").getClientProperty("JTextField.placeholderText"));
        assertTrue(form.refused());
        assertTrue(form.problem.getText().contains("needs a value for “order”"), form.problem.getText());
    }

    @Test void aCallOfADeletedFunctionIsNotTurnedIntoAnotherOne() {
        HttpRequest request = request("X-Corestra-Before: k7f2 a = gone {\"x\": 1}\r\n");
        CallDialog.Form form = form(true, request, null, CallDialog.lines(request).getFirst().value());
        assertNull(form.function.getSelectedItem());
        assertTrue(form.refused());
        assertEquals("Choose a function.", form.problem.getText());
    }

    private static CallDialog.Form form(boolean before, HttpRequest request, HttpResponse response, String caret) {
        return new CallDialog.Form(before, FUNCTIONS, NOT_GIVEN, CallDialog.lines(request), caret, request, response, "key");
    }

    private static HttpRequest request(String calls) {
        return ManualTestMessages.parse(ManualTestMessages.service("shop.test", 443, true),
                "POST /pay HTTP/1.1\r\nHost: shop.test\r\n" + calls + "\r\n{\"amount\": 9, \"note\": \"" + dev.nquangit.corestra.http.WireText.of("ế") + "\"}");
    }

    private static HttpResponse response() {
        return ManualTestMessages.response("HTTP/1.1 201 OK\r\nLocation: /o/9\r\nSet-Cookie: sid=1; Path=/\r\n\r\n{\"data\":[{\"id\":7}]}");
    }

    private static List<String> values(CallDialog.Form form) {
        return IntStream.range(0, form.model.size()).mapToObj(i -> form.model.get(i).placeholder()).toList();
    }

    private static List<String> calls(HttpRequest request) {
        return request.headers().stream().filter(header -> CallHeaders.isCall(header.name())).map(header -> header.value()).toList();
    }

    private static String utf8(String wire) { return dev.nquangit.corestra.http.WireText.readable(wire); }

    private static ProjectFunction function(String name, List<String> params, List<String> returns) {
        Map<String, ProjectFunction.Slot> in = new LinkedHashMap<>(), out = new LinkedHashMap<>();
        params.forEach(param -> in.put(param, ProjectFunction.Slot.variable(param)));
        returns.forEach(result -> out.put(result, ProjectFunction.Slot.variable(result)));
        return new ProjectFunction(name, name, "flow", in, out);
    }
}
