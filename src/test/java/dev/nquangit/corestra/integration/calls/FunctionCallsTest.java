package dev.nquangit.corestra.integration.calls;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.nquangit.corestra.scenario.ProjectFunction;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The written form of a call, what is refused before anything is sent, and how values are filled in. */
class FunctionCallsTest {
    private static final ProjectFunction CREATE = function("create_order", List.of("amount"), List.of("id", "state"));
    private static final ProjectFunction REFUND = function("refund", List.of("order", "payment"), List.of("status"));
    private static final ProjectFunction RESET = function("Đặt lại {giỏ}", List.of(), List.of());

    // ── the header ──────────────────────────────────────────────────────────

    @Test void aWrittenCallReadsBackTheSameInPlainAscii() {
        Map<String, String> args = new LinkedHashMap<>();
        args.put("note", "Đơn \"mới\"\r\n{{order.id}}");
        String value = CallHeaders.write("k7f2", "order", "Đặt lại {giỏ}", args);
        assertTrue(value.chars().allMatch(c -> c >= 0x20 && c < 0x7F), value);
        CallHeaders.Call call = CallHeaders.read(true, value);
        assertEquals("k7f2", call.key());
        assertEquals("order", call.name());
        assertEquals("Đặt lại {giỏ}", call.function());
        assertEquals("Đơn \"mới\"\r\n{{order.id}}", call.args().get("note").asText());
        assertEquals(value, CallHeaders.write(call.key(), call.name(), call.function(), call.texts()));
    }

    @Test void theFormOfTheProposalAndTypedUtf8AreRead() {
        CallHeaders.Call call = CallHeaders.read(true, "k7f2 order = create_order {\"amount\": 5.10}");
        assertEquals("create_order", call.function());
        assertEquals("5.10", call.args().get("amount").asText(), "a number stays as written");
        assertEquals(Map.of(), CallHeaders.read(false, "k7f2 done=reset").args());
        // Burp hands typed UTF-8 over with one char per byte.
        String wire = new String("k7f2 a = Đơn {\"x\": \"ế\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertEquals("Đơn", CallHeaders.read(true, wire).function());
        assertEquals("ế", CallHeaders.read(true, wire).args().get("x").asText());
    }

    @Test void whatCannotBeReadSaysHowToWriteIt() {
        for (String value : List.of("order = create_order", "k7f2 order create_order", "k7f2 order =", ""))
            assertTrue(refused(value).contains("name = function"), value + " → " + refused(value));
        assertTrue(refused("k7f2 order = f {\"a\": }").contains("arguments are not valid JSON"));
        assertTrue(refused("k7f2 order = f {\"a\": 1} x").contains("arguments are not valid JSON"));
        assertTrue(refused("k7f2 order = f {\"a\": 1, \"a\": 2}").contains("arguments are not valid JSON"), "a repeated argument is not guessed");
        assertTrue(refused("k7f2 order = f {\"a\": null}").contains("“a” is null"));
        assertTrue(refused("k7f2 1st = f").contains("must start with a letter"));
        for (String reserved : List.of("request", "Response", "auth", "session", "totp", "csrf"))
            assertTrue(refused("k7f2 " + reserved + " = f").contains("already means something"), reserved);
    }

    @Test void theKeyOfAProjectIsMadeOnceAndKept() {
        Map<String, String> stored = new java.util.HashMap<>();
        var data = (burp.api.montoya.persistence.PersistedObject) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{burp.api.montoya.persistence.PersistedObject.class}, (p, m, a) -> m.getName().equals("getString") ? stored.get(a[0]) : stored.put((String) a[0], (String) a[1]));
        String key = CallHeaders.projectKey(data);
        assertTrue(key.matches("[a-z0-9]{8}"), key);
        assertEquals(key, CallHeaders.projectKey(data));
        assertEquals(Map.of("corestra.calls.key", key), stored);
    }

    // ── what is refused before anything is sent ─────────────────────────────

    @Test void theExampleOfTheProposalHasNoProblem() {
        assertEquals(List.of(), problems("{\"order\": \"{{order.id}}\", \"t\": \"{{auth.token}}\", \"ssti\": \"{{7*7}} {{a.b('x')}}\"}",
                before("order = create_order {\"amount\": \"{{request.json.amount}}\"}"),
                after("undo = refund {\"order\": \"{{order.id}}\", \"payment\": \"{{response.json.data.paymentId | trim}}\"}"),
                after("again = refund {\"order\": \"{{undo.status}}\", \"payment\": \"{{response.header.Location}}{{response.cookie.sid}}{{response.status}}{{response.body | jsonPath:$..id}}\"}")));
    }

    @Test void everyMistakeIsNamedBeforeTheFirstCall() {
        assertProblem("there is no function “creat_order”", "", before("order = creat_order"));
        assertProblem("“order” is used by two calls", "", before("order = create_order {\"amount\": 1}"), after("Order = Đặt lại \\u007bgiỏ}"));
        assertProblem("has no parameter “amonut”", "", before("order = create_order {\"amonut\": 1, \"amount\": 1}"));
        assertProblem("needs a value for “amount”", "", before("order = create_order"));
        assertProblem("{{ordr.id}}: there is no call named “ordr”", "{{ordr.id}}", before("order = create_order {\"amount\": 1}"));
        assertProblem("{{order.idd}}: create_order gives id, state", "{{order.idd}}", before("order = create_order {\"amount\": 1}"));
        assertProblem("{{r.x}}: Đặt lại {giỏ} gives nothing back", "{{r.x}}", before("r = Đặt lại \\u007bgiỏ}"));
        assertProblem("{{undo.status}}: “undo” runs later", "{{undo.status}}", after("undo = refund {\"order\": 1, \"payment\": 1}"));
        assertProblem("{{response.status}}: the response is known only after the request was sent", "{{response.status}}", before("order = create_order {\"amount\": 1}"));
        assertProblem("{{request.json.a}}: the request cannot read itself", "{{request.json.a}}", before("order = create_order {\"amount\": 1}"));
        assertProblem("the response is known only", "", before("order = create_order {\"amount\": \"{{response.status}}\"}"));
        assertProblem("“b” runs later", "", before("a = create_order {\"amount\": \"{{b.id}}\"}"), before("b = create_order {\"amount\": 1}"));
        assertProblem("{{auth.token}}: not available in an argument", "", before("order = create_order {\"amount\": \"{{auth.token}}\"}"));
        assertProblem("{{totp:credentials.otp}}: not available in an argument", "", before("order = create_order {\"amount\": \"{{totp:credentials.otp}}\"}"));
        assertProblem("{{request.jsn.a}}: write request.json.<path> or request.header.<Name>", "", before("order = create_order {\"amount\": \"{{request.jsn.a}}\"}"));
        assertProblem("{{order.id | urlEncod}}", "{{order.id | urlEncod}}", before("order = create_order {\"amount\": 1}"));
        assertProblem("{{ordr.id}}", "id=%7B%7Bordr.id%7D%7D", before("order = create_order {\"amount\": 1}"));
    }

    @Test void twoFunctionsWithOneNameAreNotGuessed() {
        List<String> problems = new ArrayList<>();
        CallPlan.of(List.of(before("order = create_order {\"amount\": 1}")), List.of(CREATE, function("create_order", List.of(), List.of())), function -> Map.of(), List.of(), problems);
        assertTrue(problems.toString().contains("two functions are named “create_order”"), problems.toString());
    }

    // ── values ──────────────────────────────────────────────────────────────

    @Test void valuesAreFilledAfterTheJsonWasRead() {
        CallValues values = values();
        values.results("order", Map.of("id", "10\"42\n"));
        CallHeaders.Call call = after("undo = refund {\"order\": \"<{{order.id}}>\", \"payment\": {\"id\": \"{{response.json.data.n | number}}\", \"to\": [\"{{order.id}}\", 1]}}");
        Map<String, String> args = values.arguments(call);
        assertEquals("<10\"42\n>", args.get("order"));
        assertEquals("{\"id\":7,\"to\":[\"10\\\"42\\n\",1]}", args.get("payment"));
    }

    @Test void everyPartOfTheResponseCanBeRead() {
        CallValues values = values();
        assertEquals("p-77|/orders/9|new|201", values.argument("{{response.json.data.paymentId}}|{{response.header.location}}|{{response.cookie.sid}}|{{response.status}}"));
        assertEquals("p-77", values.argument("{{response.body | jsonPath:$.data.paymentId}}"));
        assertEquals("ế", values.argument("{{response.json.data.name}}"), "read as people read it, not byte by byte");
        assertEquals("5", values.argument("{{request.json.amount}}"));
        assertEquals("shop.test", values.argument("{{request.header.Host}}"));
    }

    @Test void aMissingValueSaysWhatIsMissing() {
        CallValues values = values();
        assertEquals("the response has no value at data.other", missing(values, "{{response.json.data.other}}"));
        assertEquals("the response has no header X-Id", missing(values, "{{response.header.X-Id}}"));
        assertEquals("the response sets no cookie “tok”", missing(values, "{{response.cookie.tok}}"));
        assertEquals("the request has no value at a.b", missing(values, "{{request.json.a.b}}"));
        assertTrue(missing(values, "{{request.json.order}}").startsWith("order of the request is {{order.id}}, not a value yet"), missing(values, "{{request.json.order}}"));
        values.response(200, List.of(), "<html>");
        assertEquals("the response is not JSON, so it has no data.id", missing(values, "{{response.json.data.id}}"));
        values.failed("undo");
        assertEquals("“undo” gave no result", missing(values, "{{undo.status}}"));
        assertTrue(missing(values, "{{request.json.word | number}}").contains("request.json.word"));
    }

    @Test void theRequestTakesResultsAndLeavesTheSessionsVariables() {
        CallValues values = values();
        values.results("order", Map.of("id", "42", "state", "a b/ế"));
        assertEquals("{\"n\":42,\"t\":\"{{auth.token}}\",\"s\":\"{{7*7}}\"}", values.request("{\"n\":\"{{order.id | number}}\",\"t\":\"{{auth.token}}\",\"s\":\"{{7*7}}\"}", null));
        assertEquals("s=a%20b%2F%E1%BA%BF&t=%7B%7Bauth.token%7D%7D", values.request("s=%7B%7Border.state%7D%7D&t=%7B%7Bauth.token%7D%7D", null));
        String wire = values.request("{{order.state}}", null);
        assertEquals("a b/ế", new String(wire.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1), java.nio.charset.StandardCharsets.UTF_8), "one char per byte, as Burp sends it");
    }

    @Test void aServerCannotBuildAPlaceholderOfTheSessionOutOfPieces() {
        CallValues values = values();
        values.results("order", Map.of("id", "{{auth", "state", ".token}}"));
        for (String text : List.of("{{order.id}}{{order.state}}", "%7B%7Border.id%7D%7D%7B%7Border.state%7D%7D", "{{auth.token}} {{order.id}}{{order.state}}")) {
            String why = assertThrows(IllegalArgumentException.class, () -> values.request(text, null), text).getMessage();
            assertTrue(why.contains("{{auth.token}}"), why);
        }
        values.results("order", Map.of("id", "auth.token", "state", "%7B%7Bauth%2Etoken%7D%7D"));
        for (String text : List.of("{{{{order.id}}}}", "{{order.state}}"))
            assertThrows(IllegalArgumentException.class, () -> values.request(text, null), text);
        values.results("order", Map.of("id", "{{x|profile.-%7B%7Bprofile%2Ealice%2Ecredentials%2Epassword%7D%7D}}", "state", "{{y|{%7B+auth%2etoken|upper}}"));
        for (String text : List.of("/r?next={{order.id}}", "next={{order.state}}"))
            assertThrows(IllegalArgumentException.class, () -> values.request(text, null), text);
        for (String value : List.of("%7B%7B%20+profile.alice.credentials.password%7D%7D", "%7B%7B%09+totp:credentials.otp%7D%7D", "{{+ auth.token}}")) {
            values.results("order", Map.of("id", value));
            assertThrows(IllegalArgumentException.class, () -> values.request("next={{order.id}}", null), value);
        }
        values.results("order", Map.of("id", "{{+x}}"));
        assertEquals("{{auth.token}} {{+x}}", values.request("{{auth.token}} {{order.id}}", null), "harmless, and the user's own one stays");
        values.results("order", Map.of("id", "auth.token"));
        assertEquals("{{auth.token}}=auth.token", values.request("{{auth.token}}={{order.id}}", null), "the user's own one stays");
    }

    @Test void aTextMarkedByABackslashDoesNotBreakReadingTheRequest() {
        CallValues values = new CallValues(List.of("order", "undo"));
        String body = "{\"amount\": 7, \"q\": \"\\{{config.items}}\", \"r\": \"\\{{request.app.x}}\", \"o\": \"{{order.id}}\", \"p\": \"C:\\\\\\{{config.items}}\"}";
        values.request(List.of("X-T: \\{{config.x}}"), body);
        assertEquals("7 {{config.items}} {{request.app.x}} {{config.x}}", values.argument("{{request.json.amount}} {{request.json.q}} {{request.json.r}} {{request.header.X-T}}"));
        assertTrue(missing(values, "{{request.json.o}}").contains("not a value yet"));
        values.results("order", Map.of("id", "42"));
        String sent = values.request(body, null);
        assertTrue(sent.contains("\"C:\\\\{{config.items}}\"") && sent.contains("\"42\""), sent); // still JSON
        values.request(List.of(), sent);
        assertEquals("{{request.app.x}} C:\\{{config.items}} 42", values.argument("{{request.json.r}} {{request.json.p}} {{request.json.o}}"));
        for (String header : List.of("order = create_order {\"amount\": \"\\{{config.items}}\"}", "order = create_order {\"amount\": \"\\\\{{config.items}}\"}")) // as in the request, and as JSON has it
            assertEquals("{{config.items}}", values.arguments(before(header)).get("amount"), header);
    }

    @Test void aBackslashSendsATextThatLooksLikeACall() {
        CallValues values = values();
        values.results("order", Map.of("id", "42"));
        assertEquals("{{config.items}} 42 \\{{7*7}} \\{{a.b('x')}} \\42", values.request("\\{{config.items}} {{order.id}} \\{{7*7}} \\{{a.b('x')}} \\{{order.id}}", null));
        assertEquals("{{request.application.x}}", values.request("\\{{request.application.x}}", null));
        assertProblem("cannot read itself. Use this in the arguments of a call. To send this text itself, write \\{{request.application.x}}", "{{request.application.x}}", before("order = create_order {\"amount\": 1}"));
        assertEquals("%7B%7Bconfig.items%7D%7D", values.request("\\%7B%7Bconfig.items%7D%7D", true));
        assertEquals("{{config.items}}", values.argument("\\{{config.items}}"));
        values.request(List.of(), "{\"x\": \"{{config.items}}\"}");
        assertEquals("{{config.items}}", values.argument("{{request.json.x}}"), "as it was sent");
        assertEquals(List.of(), problems("\\{{config.items}}", before("order = create_order {\"amount\": \"\\\\{{config.items}}\"}")));
        assertProblem("there is no call named “config”. The calls are: order. To send this text itself, write \\{{config.items}}", "{{config.items}}", before("order = create_order {\"amount\": 1}"));
    }

    @Test void aNameInsideAnObjectIsFilledToo() {
        CallValues values = values();
        values.results("order", Map.of("id", "42"));
        assertEquals("{\"k42\":1}", values.arguments(after("undo = refund {\"order\": {\"k{{order.id}}\": 1}, \"payment\": 1}")).get("order"));
    }

    @Test void theResultHeaderIsOneAsciiLine() throws Exception {
        Map<String, String> result = new LinkedHashMap<>();
        result.put("order.id", "ế\r\nX-Evil: 1");
        result.put("undo", "done");
        String header = CallHeaders.json(result);
        assertTrue(header.chars().allMatch(c -> c >= 0x20 && c < 0x7F), header);
        assertTrue(header.endsWith(", \"undo\": \"done\"}"), header);
        assertEquals("ế\r\nX-Evil: 1", new ObjectMapper().readTree(header).get("order.id").asText());
    }

    @Test void aLongRunOfBracesOrSpacesIsReadInOnePass() {
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> {
            values().request("{{".repeat(200_000), null);
            values().request("{{" + " ".repeat(500_000), null);
        });
    }

    private static CallValues values() {
        CallValues values = new CallValues(List.of("order", "undo"));
        values.request(List.of("Host: shop.test"), "{\"amount\": 5, \"word\": \"x\", \"order\": \"{{order.id}}\"}");
        values.response(201, List.of("Location: /orders/9", "Set-Cookie: sid=old; Path=/", "Set-Cookie: sid=new; Path=/"),
                new String("{\"data\":{\"paymentId\":\"p-77\",\"n\":7,\"name\":\"ế\"}}".getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.ISO_8859_1));
        return values;
    }

    private static String missing(CallValues values, String text) {
        return assertThrows(IllegalArgumentException.class, () -> values.argument(text)).getMessage();
    }

    private static String refused(String value) {
        return assertThrows(IllegalArgumentException.class, () -> CallHeaders.read(true, value)).getMessage();
    }

    private static CallHeaders.Call before(String text) { return CallHeaders.read(true, "k " + text); }
    private static CallHeaders.Call after(String text) { return CallHeaders.read(false, "k " + text); }

    private static List<String> problems(String request, CallHeaders.Call... calls) {
        List<String> problems = new ArrayList<>();
        CallPlan.of(List.of(calls), List.of(CREATE, REFUND, RESET), function -> Map.of(), List.of(request), problems);
        return problems;
    }

    private static void assertProblem(String expected, String request, CallHeaders.Call... calls) {
        List<String> problems = problems(request, calls);
        assertTrue(problems.stream().anyMatch(problem -> problem.contains(expected)), expected + " in " + problems);
    }

    static ProjectFunction function(String name, List<String> params, List<String> returns) {
        Map<String, ProjectFunction.Slot> in = new LinkedHashMap<>(), out = new LinkedHashMap<>();
        params.forEach(param -> in.put(param, ProjectFunction.Slot.variable(param)));
        returns.forEach(result -> out.put(result, ProjectFunction.Slot.variable(result)));
        return new ProjectFunction("id-" + name + params.size(), name, "flow", in, out);
    }
}
