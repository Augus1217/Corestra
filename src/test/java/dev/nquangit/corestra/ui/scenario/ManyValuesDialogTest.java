package dev.nquangit.corestra.ui.scenario;

import burp.api.montoya.http.message.HttpRequestResponse;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import dev.nquangit.corestra.actions.FlowSender;
import dev.nquangit.corestra.integration.ManualTestMessages;
import dev.nquangit.corestra.scenario.LiveList;
import dev.nquangit.corestra.scenario.ManyValues;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFlows;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import javax.swing.SwingUtilities;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** "Run with many values…": what the request in Repeater becomes. */
@ResourceLock("MontoyaObjectFactory")
class ManyValuesDialogTest {
    private static final ProjectFunction ORDER = new ProjectFunction("o", "create_order", "f", Map.of("amount", ProjectFunction.Slot.variable("amount")), Map.of("id", ProjectFunction.Slot.variable("id")));
    private static final String CALLS = "X-Corestra-Before: k7f2 order = create_order {\"amount\": 5}\r\nX-Corestra-After: k7f2 gone = no_such\r\n";
    private MontoyaObjectFactory old;

    @BeforeEach void setUp() {
        old = ObjectFactoryLocator.FACTORY;
        MontoyaObjectFactory messages = ManualTestMessages.factory();
        ObjectFactoryLocator.FACTORY = (MontoyaObjectFactory) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{MontoyaObjectFactory.class}, (proxy, method, args) ->
                method.getName().equals("httpRequestResponse") ? pair((HttpRequest) args[0]) : method.invoke(messages, args));
    }
    @AfterEach void restore() { ObjectFactoryLocator.FACTORY = old; }

    @Test void theMarkedValueIsThePlaceAndTheCallsAreTakenOver() throws Exception {
        String raw = "POST /orders/{{order.id}}/pay HTTP/1.1\r\nHost: shop.test\r\nContent-Type: application/json\r\n" + CALLS + "\r\n{\"code\": \"SALE10\", \"n\": 1}";
        ManyValuesDialog.Source source = source(raw, "SALE10");
        ManyValuesDialog.Place chosen = source.places().get(source.chosen());
        assertEquals("REQUEST_JSON_PATH", chosen.choice().slot().kind(), chosen.toString());
        assertEquals("code", chosen.choice().slot().selector());
        assertEquals(List.of("create_order"), source.before().stream().map(step -> step.function().name()).toList());
        assertEquals(Map.of("order.id", "{{order.id}}"), source.filled());
        assertEquals(1, source.remarks().size(), "the unknown function is named: " + source.remarks());
        assertTrue(source.flow().steps().getFirst().requestTemplate().headerLines().stream().noneMatch(line -> line.contains("X-Corestra")));

        ManyValuesDialog.Made made = make(source, form -> { form.values.setText("A\nB"); form.must.setSelected(ManyValuesDialog.Must.OBSERVE); });
        assertEquals(source.flow(), made.flow());
        assertEquals("pay", made.main().name());
        ManyValues many = ManyValues.of(made.test(), id -> List.of(made.main(), ORDER).stream().filter(function -> function.id().equals(id)).findFirst());
        assertEquals("code", many.param());
        assertEquals(List.of(new ManyValues.Step(ORDER, "order", Map.of("amount", "5"))), many.before());
        assertNull(many.check());
    }

    @Test void aMarkedPartOfAValueBecomesAVariableOfTheFlow() throws Exception {
        ManyValuesDialog.Source source = source("GET /v1/files/report-2024.pdf?lang=vi HTTP/1.1\r\nHost: shop.test\r\n\r\n", "2024");
        assertTrue(source.places().get(source.chosen()).marked());
        ManyValuesDialog.Made made = make(source, form -> { form.param.setText("year"); form.values.setText("2020-2024"); });
        assertEquals("/v1/files/report-{{value}}.pdf?lang=vi", made.flow().steps().getFirst().requestTemplate().pathAndQuery());
        assertEquals(Map.of("year", ProjectFunction.Slot.variable("value")), made.main().params());
        assertEquals("files", made.main().name(), "a file name with a number is no name");
        assertEquals(Scenario.VERSION, 3);
    }

    @Test void nothingMarkedOffersThePlacesAndNoPlaceSaysWhatToDo() throws Exception {
        ManyValuesDialog.Source source = source("GET /items?id=7 HTTP/1.1\r\nHost: shop.test\r\n\r\n", null);
        assertTrue(source.places().stream().noneMatch(ManyValuesDialog.Place::marked));
        assertEquals("7", source.places().stream().filter(place -> place.choice().slot().selector().equals("id")).findFirst().orElseThrow().now());
    }

    @Test void aValueWithSpacesOrAnotherAlphabetIsStillFound() throws Exception {
        String raw = "POST /pay HTTP/1.1\r\nHost: shop.test\r\nContent-Type: application/json\r\n\r\n{\"note\": \"" + dev.nquangit.corestra.http.WireText.of("đơn ế") + "\"}";
        ManyValuesDialog.Source source = source(raw, dev.nquangit.corestra.http.WireText.of("đơn ế"));
        assertEquals("note", source.places().get(source.chosen()).choice().slot().selector());
    }

    @Test void theMethodOrTheVersionIsNoPlaceAndSaysSo() throws Exception {
        for (String marked : List.of("GET", "1.1")) {
            ManyValuesDialog.Source source = source("GET /items?id=7 HTTP/1.1\r\nHost: shop.test\r\n\r\n", marked);
            assertTrue(source.places().stream().noneMatch(ManyValuesDialog.Place::marked), marked);
            assertTrue(source.remarks().stream().anyMatch(each -> each.contains("the method and the HTTP version stay")), source.remarks().toString());
        }
    }

    @Test void ofTwoFieldsWithTheSameTextTheMarkedOneIsChosen() throws Exception {
        String raw = "POST /pay?from=5 HTTP/1.1\r\nHost: shop.test\r\nContent-Type: application/json\r\n\r\n{\"fee\": \"5\", \"amount\": \"5\"}";
        ManyValuesDialog.Source source = source(raw, "5", raw.lastIndexOf("\"5\"") + 1);
        assertEquals("amount", source.places().get(source.chosen()).choice().slot().selector());
    }

    @Test void textOfACallAndACallOfAnotherProjectAreNamed() throws Exception {
        String raw = "GET /items?id=7 HTTP/1.1\r\nHost: shop.test\r\nX-Corestra-Before: zzzz order = create_order {\"amount\": 5}\r\n\r\n";
        List<String> remarks = source(raw, "amount").remarks();
        assertTrue(remarks.stream().anyMatch(each -> each.startsWith("Written for another project")), remarks.toString());
        assertTrue(remarks.stream().anyMatch(each -> each.startsWith("The marked text belongs to a function call")), remarks.toString());
    }

    @Test void anotherPlaceBringsItsOwnValueUntilTheListWasTyped() throws Exception {
        ManyValuesDialog.Source source = source("GET /items?id=7&page=3 HTTP/1.1\r\nHost: shop.test\r\n\r\n", "7");
        make(source, form -> {
            assertEquals("7", form.values.getText());
            choose(form, "page"); assertEquals("3", form.values.getText()); assertEquals("page", form.param.getText());
            form.values.setText("1-9");
            choose(form, "id"); assertEquals("1-9", form.values.getText());
        });
    }
    private static void choose(ManyValuesDialog.Form form, String selector) {
        for (int i = 0; i < form.place.getItemCount(); i++) if (form.place.getItemAt(i).choice().slot().selector().equals(selector)) form.place.setSelectedIndex(i);
    }

    private static ManyValuesDialog.Source source(String raw, String marked) {
        return source(raw, marked, -1);
    }
    private static ManyValuesDialog.Source source(String raw, String marked, int where) {
        HttpRequest request = ManualTestMessages.parse(ManualTestMessages.service("shop.test", 443, true), raw);
        String text = request.toString();
        int at = where >= 0 ? where : marked == null ? 0 : text.indexOf(marked);
        return ManyValuesDialog.read(pair(request), marked == null ? null : new int[]{at, at + marked.length()}, FlowSender::asFlow, List.of(ORDER), "k7f2");
    }
    private static HttpRequestResponse pair(HttpRequest request) {
        return (HttpRequestResponse) Proxy.newProxyInstance(ManyValuesDialogTest.class.getClassLoader(), new Class<?>[]{HttpRequestResponse.class}, (proxy, method, args) -> switch (method.getName()) {
            case "request" -> request; case "response" -> null; case "timingData" -> Optional.empty(); case "hashCode" -> 1; case "equals" -> proxy == args[0];
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    private static ManyValuesDialog.Made make(ManyValuesDialog.Source source, java.util.function.Consumer<ManyValuesDialog.Form> fill) throws Exception {
        var project = new ScenariosPanelTest.MemoryProject();
        project.save(List.of(ORDER), List.of());
        ListBox.Source lists = new ListBox.Source() {
            @Override public List<String> results() { return List.of("create_order.id"); }
            @Override public List<Scenario.Who> people() { return List.of(Scenario.Who.ME); }
            @Override public ListBox.Read read(LiveList list) { throw new UnsupportedOperationException(); }
        };
        ManyValuesDialog dialog = new ManyValuesDialog(project, new ScenarioFlows(List::of, List::of, List::of), List::of, how -> lists, (made, anchor) -> { });
        ManyValuesDialog.Made[] made = new ManyValuesDialog.Made[1];
        SwingUtilities.invokeAndWait(() -> {
            ManyValuesDialog.Form form = dialog.new Form(source, null, null, new ManyValuesDialog.Sender("", ""));
            fill.accept(form);
            form.stop();
            made[0] = form.made(false);
        });
        return made[0];
    }

    @Test void whatACallBeforeGivesGoesIntoTheRequest() throws Exception {
        String raw = "POST /orders/88202/pay HTTP/1.1\r\nHost: shop.test\r\nContent-Type: application/json\r\n\r\n{\"coupon\": \"SALE10-X\", \"note\": \"hi\"}";
        for (String marked : List.of("SALE10-X", "SALE10")) { // a whole value, and a part of one: then the flow is another one
            ManyValuesDialog.Made made = make(source(raw, marked), form -> {
                assertEquals(0, form.given.getItemCount());
                form.before.add(new ManyValues.Step(ORDER, "", Map.of()));
                form.offerGiven();
                assertTrue(form.goes.getSelectedItem() instanceof ManyValuesDialog.Place path && path.now().equals("88202") && path.toString().startsWith("Path · part 2 "), "" + form.goes.getSelectedItem());
                for (int i = 0; i < form.goes.getItemCount(); i++) assertFalse(form.goes.getItemAt(i).toString().contains("SALE10"), "that place is taken");
            });
            ManyValues many = ManyValues.of(made.test(), id -> List.of(made.main(), ORDER).stream().filter(function -> function.id().equals(id)).findFirst());
            assertEquals(Map.of("id", "{{create_order.id}}"), many.filled());
            ProjectFunction.Slot slot = made.main().params().get("id");
            assertEquals("REQUEST_PATH_PART", slot.kind()); assertEquals(made.flow().steps().getFirst().id(), slot.stepId());
        }
        assertTrue(ManyValues.of(make(source(raw, "SALE10"), form -> { form.before.add(new ManyValues.Step(ORDER, "", Map.of())); form.offerGiven(); form.goes.setSelectedIndex(0); }).test(), id -> Optional.of(ORDER)).filled().isEmpty());
    }

    private static final ProjectFunction BOTH = new ProjectFunction("o", "create_order", "f", Map.of(), new java.util.TreeMap<>(Map.of("id", ProjectFunction.Slot.variable("id"), "token", ProjectFunction.Slot.variable("token"))));
    private static final ProjectFunction LOGIN = new ProjectFunction("l", "sign_in", "g", Map.of(), Map.of("code", ProjectFunction.Slot.variable("code")));
    private static void before(ManyValuesDialog.Form form, ProjectFunction function) { form.before.add(new ManyValues.Step(function, "", Map.of())); form.offerGiven(); }
    private static void into(ManyValuesDialog.Form form, String place) { assertTrue(form.goes.getSelectedItem().toString().startsWith(place), form.given.getSelectedItem() + " into " + form.goes.getSelectedItem()); }

    @Test void aResultIsPutOnlyWhereItsNameFits() throws Exception {
        String host = " HTTP/1.1\r\nHost: shop.test\r\nX-Request-Id: abc\r\nContent-Type: application/json\r\n\r\n";
        for (var each : Map.of("POST /pay" + host + "{\"coupon\": \"SALE10\", \"user_id\": \"7\"}", "Nowhere", "POST /users/5/pay" + host + "{\"coupon\": \"SALE10\"}", "Nowhere",
                "POST /orders/88202/pay" + host + "{\"coupon\": \"SALE10\"}", "Path · part 2", "POST /pay" + host + "{\"coupon\": \"SALE10\", \"order_id\": \"7\", \"user_id\": \"7\"}", "JSON order_id").entrySet())
            make(source(each.getKey(), "SALE10"), form -> { before(form, ORDER); into(form, each.getValue()); });
        for (var each : Map.of("create_order_item", "Nowhere", "get_order_users", "Nowhere", "create_user_order_2", "JSON order_id", "getUserForOrder", "Nowhere", "createOrderForUser", "JSON order_id").entrySet())
            make(source("POST /pay" + host + "{\"coupon\": \"SALE10\", \"order_id\": \"7\"}", "SALE10"), form -> { before(form, new ProjectFunction("x", each.getKey(), "f", Map.of(), Map.of("id", ProjectFunction.Slot.variable("id")))); into(form, each.getValue()); });
    }

    @Test void whereAResultGoesStaysAsTheUserChoseIt() throws Exception {
        String raw = "POST /orders/88202/pay HTTP/1.1\r\nHost: shop.test\r\nContent-Type: application/json\r\n\r\n{\"coupon\": \"SALE10\", \"token\": \"tok1\", \"ref\": \"x\"}";
        make(source(raw, "SALE10"), form -> {
            before(form, BOTH); into(form, "Path · part 2");
            form.given.setSelectedIndex(1); into(form, "JSON token"); // not the token into the path
            for (int i = 0; i < form.goes.getItemCount(); i++) if (form.goes.getItemAt(i).toString().startsWith("JSON ref")) form.goes.setSelectedIndex(i);
            before(form, LOGIN); into(form, "JSON ref"); assertEquals("create_order.token", form.given.getSelectedItem().toString());
            before(form, BOTH); assertEquals(3, form.given.getItemCount(), "a second call of the same name gives nothing more");
            form.before.add(new ManyValues.Step(BOTH, "", Map.of("amount", "5"))); form.offerGiven(); into(form, "JSON ref"); // the same result, now of a call with an argument
            form.before.clear(); before(form, ORDER); into(form, "Path · part 2");
        });
        make(source(raw, "SALE10"), form -> { before(form, ORDER); form.goes.setSelectedIndex(0); before(form, LOGIN); into(form, "Nowhere"); });
    }

    @Test void aMarkInsideANumberOfALargeBodyIsLookedUpOnce() throws Exception {
        StringBuilder body = new StringBuilder("{\"amount\": 1999770, \"blob\": \"" + "a".repeat(400_000) + "\"");
        for (int i = 0; i < 280; i++) body.append(", \"f").append(i).append("\": ").append(i);
        make(source("POST /orders/88202/pay HTTP/1.1\r\nHost: shop.test\r\nContent-Type: application/json\r\n\r\n" + body.append('}'), "99977"), form -> {
            before(form, ORDER); into(form, "Path · part 2");
            for (int i = 0; i < form.goes.getItemCount(); i++) assertFalse(form.goes.getItemAt(i).toString().startsWith("JSON amount"), "the mark is in it");
            long from = System.nanoTime();
            for (int i = 0; i < 5; i++) form.param.setText("other" + i);
            assertTrue(System.nanoTime() - from < 1_000_000_000L, "typing waited " + (System.nanoTime() - from) / 1_000_000 + " ms");
        });
    }
}
