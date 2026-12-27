package dev.nquangit.corestra.intel.flow;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.manual.ManualFlowImporter;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OneTimeValuesTest {
    private static final String A = "0b7e9a52-2f6e-4a0c-9a35-6d1f0a4b8c11", B = "5c1d7e34-91ab-4f3e-8a77-2e90d4c6b522", C = "9f2e6b10-77cd-4e2b-b1a4-13c5f7a9d833";

    @Test void anIdThatIsNewInEveryRequestIsFoundAndMadeNew() {
        FlowDefinition flow = flow(step("1", "X-Request-Id: " + A, "{}", "{}"), step("2", "x-request-id: " + B, "{}", "{}"));
        List<OneTimeValues.Field> found = OneTimeValues.find(flow);
        assertEquals(List.of(new OneTimeValues.Field(InjectRule.Target.REQUEST_HEADER, "X-Request-Id", "runtime.uuid", "", List.of("1", "2"))), found);
        FlowDefinition fixed = OneTimeValues.apply(flow, found);
        assertTrue(fixed.steps().stream().allMatch(step -> step.injectRules().size() == 1 && step.injectRules().getFirst().valueSourceKey().equals("runtime.uuid")));
        assertTrue(OneTimeValues.find(fixed).isEmpty());
        assertEquals("{{runtime.uuid}}", new ManualFlowImporter().inlineChangedInjectRules(flow, fixed).steps().getFirst().requestTemplate().headerLines().getFirst().split(": ")[1]);
    }

    @Test void oneMoreRequestIsAskedAboutWhenTheOthersAreAlreadyNew() {
        FlowDefinition first = flow(step("1", "X-Request-Id: " + A, "{}", "{}"), step("2", "X-Request-Id: " + B, "{}", "{}"));
        FlowDefinition fixed = OneTimeValues.apply(first, OneTimeValues.find(first));
        FlowStep added = step("3", "X-Request-Id: " + C, "{}", "{}");
        assertEquals(List.of("3"), OneTimeValues.find(flow(fixed.steps().get(0), fixed.steps().get(1), added)).getFirst().stepIds());
        assertEquals(List.of("3"), OneTimeValues.find(flow(step("1", "X-Request-Id: {{runtime.uuid}}", "{}", "{}"), added)).getFirst().stepIds(), "Manual Testing keeps it in the text");
    }

    @Test void oneRequestOrTheSameValueShowsNothing() {
        assertTrue(OneTimeValues.find(flow(step("1", "X-Request-Id: " + A, "{}", "{}"))).isEmpty());
        assertTrue(OneTimeValues.find(flow(step("1", "X-Request-Id: " + A, "{}", "{}"), step("2", "X-Request-Id: " + A, "{}", "{}"))).isEmpty());
    }

    @Test void anIdTheServerGaveIsLeftAlone() {
        assertTrue(OneTimeValues.find(flow(step("1", "A: b", "{}", "{\"id\":\"" + A + "\",\"next\":\"" + B + "\"}"),
                step("2", "A: b", "{\"requestId\":\"" + A + "\"}", "{}"), step("3", "A: b", "{\"requestId\":\"" + B + "\"}", "{}"))).isEmpty());
        assertEquals(1, OneTimeValues.find(flow(step("1", "A: b", "{\"requestId\":\"" + A + "\"}", "{\"requestId\":\"" + A + "\"}"), step("2", "A: b", "{\"requestId\":\"" + B + "\"}", "{}"))).size(), "an echo is not a gift");
    }

    @Test void aSignatureIsNotAnId() {
        String x = "9f86d081884c7d659a2feaa0c55ad015", y = "a3bf4f1b2b0b822cd15d6c15b0f00a08";
        assertTrue(OneTimeValues.find(flow(step("1", "X-Signature: " + x, "{}", "{}"), step("2", "X-Signature: " + y, "{}", "{}"))).isEmpty());
        assertEquals("runtime.randomHex.32", OneTimeValues.find(flow(step("1", "X-Nonce: " + x, "{}", "{}"), step("2", "X-Nonce: " + y, "{}", "{}"))).getFirst().value());
    }

    private static List<String> forms(String name, String... values) {
        FlowStep[] steps = new FlowStep[values.length];
        for (int i = 0; i < values.length; i++) steps[i] = step("" + i, "A: b", "{\"meta\":{\"" + name + "\":\"" + values[i] + "\"}}", "{}");
        return OneTimeValues.find(flow(steps)).stream().map(field -> field.selector() + " " + field.value() + (field.letters().isEmpty() ? "" : " " + field.letters())).toList();
    }

    @Test void theNewValueHasTheFormOfTheCapturedOnes() {
        assertEquals(List.of("meta.requestId runtime.randomDigits.17"), forms("requestId", "80261227101112131", "39114227101113444"));
        assertEquals(List.of("meta.nonce runtime.epoch"), forms("nonce", "1798299689", "1798299701"));
        assertEquals(List.of("meta.nonce runtime.timestamp"), forms("nonce", "1798299689123", "1798299701456"));
        assertEquals(List.of("meta.requestId runtime.randomAlnum.16 uppercase"), forms("requestId", "K7Q2ZX91LMN4PRST", "9BC3DW77TYU5HJKM"));
        assertEquals(List.of(), forms("requestId", "20261227101112131", "20261227101113444"), "a date");
        assertEquals(List.of(), forms("requestId", "MBAPP20261227A81", "MBAPP20261227B92"), "a prefix");
    }

    @Test void anIdOfAThingIsNotOffered() {
        for (String name : List.of("productId", "client_id", "clientId", "lastMessageId", "originalRequestId", "parentTransactionId")) assertEquals(List.of(), forms(name, A, B), name);
        assertEquals(List.of("meta.transactionId runtime.uuid"), forms("transactionId", A, B));
        FlowStep unknown = step("1", "A: b", "{\"transactionId\":\"" + A + "\"}", "{}").withLastResponseRaw("");
        assertEquals(List.of(), OneTimeValues.find(flow(unknown, step("2", "A: b", "{\"transactionId\":\"" + B + "\"}", "{}"))), "its answer may have given the second one");
    }

    @Test void aSignatureNextToItIsNamed() {
        FlowDefinition flow = flow(step("1", "X-Signature: abc", "{\"requestId\":\"" + A + "\"}", "{}"), step("2", "X-Signature: def", "{\"requestId\":\"" + B + "\"}", "{}"));
        assertEquals("X-Signature", OneTimeValues.signature(flow, OneTimeValues.find(flow)));
        assertEquals("", OneTimeValues.signature(flow, List.of()));
    }

    @Test void manyLargeAnswersAreReadQuickly() {
        String large = "{\"x\":\"" + "abcdefgh".repeat(1 << 16) + "\"}"; FlowStep[] steps = new FlowStep[60];
        for (int i = 0; i < steps.length; i++) steps[i] = step("" + i, "X-Request-Id: " + java.util.UUID.randomUUID(), "{\"nonce\":\"" + java.util.UUID.randomUUID() + "\"}", large);
        FlowDefinition flow = flow(steps); long start = System.nanoTime();
        assertEquals(2, OneTimeValues.find(flow).size());
        assertTrue(System.nanoTime() - start < 3_000_000_000L, "each answer is read once");
    }

    private static FlowStep step(String id, String header, String body, String answer) {
        return new FlowStep(id, id, true, "", new StoredRequestTemplate("POST", "https", "app.test", 443, "/" + id, List.of(header), body), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW)
                .withLastResponseRaw(Base64.getEncoder().encodeToString(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n" + answer).getBytes(StandardCharsets.UTF_8)));
    }
    private static FlowDefinition flow(FlowStep... steps) { return new FlowDefinition("f", "F", "", true, List.of(steps), null, null, null); }
}
