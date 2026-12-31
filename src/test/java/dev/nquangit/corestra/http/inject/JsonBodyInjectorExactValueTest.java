package dev.nquangit.corestra.http.inject;

import dev.nquangit.corestra.flow.rule.InjectRule.WriteStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/** The server gets the JSON value the user typed, character by character, not Corestra's own way to write it. */
class JsonBodyInjectorExactValueTest {
    private static JsonBodyInjector.InjectionOutcome inject(String body, String path, String value, String cast) {
        return new JsonBodyInjector().inject(body, path, value, WriteStrategy.OVERWRITE, cast);
    }
    private static String sent(String body, String path, String value, String cast) {
        var outcome = inject(body, path, value, cast);
        assertTrue(outcome.succeeded(), outcome.toString());
        return outcome.body();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"id\":7,\"id\":8}", "{\"\\u0069d\":7}", "{ \"id\" : 7 }", "[[7]]", "\"7\"", "\"\\u0037\"", "7e0", "-0", "null", "{\"a\":1e2}"})
    void jsonIsSentAsTyped(String typed) {
        assertEquals("{\"a\": " + typed + ", \"b\": 1}", sent("{\"a\": 1, \"b\": 1}", "a", typed, "json"));
        assertEquals("{\"a\": " + typed + "}", sent("{\"a\": 1}", "a", "  " + typed + "\n", "json"), "white space around it is not part of the value");
    }

    @ParameterizedTest
    @ValueSource(strings = {"-0", "7e0", "1e2", "1E+2", "1e999", "7.0", "1.50", "9007199254740993", "100000000000000000000"})
    void aNumberIsSentAsTyped(String typed) {
        assertEquals("{\"a\":" + typed + "}", sent("{\"a\":\"x\"}", "a", typed, "number"));
    }

    @Test
    void withoutACastANumberFieldKeepsPlainNumbersAsTypedAndTheRestIsText() {
        for (String typed : new String[] {"-0", "1.50", "100000000000000000000"}) assertEquals("{\"a\":" + typed + "}", sent("{\"a\":1}", "a", typed, null));
        for (String typed : new String[] {"1e2", "007", "+5"}) assertEquals("{\"a\":\"" + typed + "\"}", sent("{\"a\":1}", "a", typed, null));
        assertEquals("{\"a\":\"-0\"}", sent("{\"a\":\"x\"}", "a", "-0", null));
        assertEquals("{\"a\":false}", sent("{\"a\":true}", "a", "false", null));
    }

    @Test
    void itStaysAsTypedWhereverItIsWritten() {
        String typed = "{\"id\":7,\"id\":8}";
        assertEquals("{\"u\":{\"p\":{\"r\":" + typed + "}}}", sent("{}", "u.p.r", typed, "json"), "inside objects that did not exist");
        assertEquals("{\"x\":1,\"a\":" + typed + "}", sent("{\"x\":1}", "a", typed, "json"), "a new field");
        assertEquals("[1," + typed + "]", sent("[1,2]", "[1]", typed, "json"));
        assertEquals("{\"id\":-0,\"b\":{\"id\":-0}}", sent("{\"id\":1,\"b\":{\"id\":2}}", "$..id", "-0", "number"));
    }

    @Test
    void itStaysAsTypedWhenTheBodyHasToBeWrittenAgain() {
        var outcome = inject("{\"a\":{\"a\":1}}", "$..a", "{\"id\":7,\"id\":8}", "json"); // one match lies inside the other
        assertEquals("{\"a\":{\"id\":7,\"id\":8}}", outcome.body());
        assertNotNull(outcome.note());
    }

    @Test
    void whatIsNotAValueOfThatTypeIsRefused() {
        for (String typed : new String[] {"{\"a\":1} x", "{", "", "1 2", "{\"a\":1,}"}) assertFalse(inject("{\"a\":1}", "a", typed, "json").succeeded(), typed);
        for (String typed : new String[] {"007", "1.", "NaN", "0x1"}) assertFalse(inject("{\"a\":1}", "a", typed, "number").succeeded(), typed);
        assertFalse(inject("{\"a\":true}", "a", "yes", "bool").succeeded());
    }

    @Test
    void theWrittenValueIsFoundAgain() {
        String body = sent("{\"a\": 1, \"b\": 2}", "a", "{ \"id\":7,\"id\":8 }", "json");
        int[] span = JsonBodyInjector.valueSpans(body, "a").getFirst();
        assertEquals("{ \"id\":7,\"id\":8 }", body.substring(span[0], span[1]));
    }
}
