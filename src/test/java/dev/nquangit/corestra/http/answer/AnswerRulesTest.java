package dev.nquangit.corestra.http.answer;

import burp.api.montoya.persistence.PersistedObject;
import dev.nquangit.corestra.flow.control.StepConditionOperator;
import dev.nquangit.corestra.http.retry.RetryCondition;
import dev.nquangit.corestra.http.retry.RetryConditionSource;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static dev.nquangit.corestra.http.answer.Answer.Meaning.*;
import static org.junit.jupiter.api.Assertions.*;

class AnswerRulesTest {
    private static final String REQUEST = "POST /transfers/7/submit?x=1 HTTP/1.1\r\nHost: api.bank.test:8443\r\n\r\n{}";

    static RetryCondition code(StepConditionOperator operator, String value) {
        return RetryCondition.of(RetryConditionSource.RESPONSE_JSON_PATH, "code", operator, value);
    }
    static AnswerRules.Rule bank(String path) {
        return new AnswerRules.Rule("api.bank.test", path, "$.message", List.of(code(StepConditionOperator.EQUALS, "00")), List.of(code(StepConditionOperator.MATCHES_REGEX, "^E")));
    }
    static String json(int status, String body) { return "HTTP/1.1 " + status + " X\r\nContent-Type: application/json\r\n\r\n" + body; }

    @Test void withoutARuleOnlyTheStatusSpeaks() {
        Map<Integer, Answer.Meaning> expected = Map.of(200, ACCEPTED, 201, ACCEPTED, 302, UNCLEAR, 400, REFUSED, 403, REFUSED, 401, SESSION_LOST, 429, UNCLEAR, 503, UNCLEAR, 0, NO_ANSWER);
        expected.forEach((status, meaning) -> assertEquals(meaning, AnswerRules.NONE.read(REQUEST, status, json(status, "{}")).meaning(), "" + status));
        assertTrue(AnswerRules.NONE.read(REQUEST, 200, "").byStatus());
    }

    @Test void aRedirectToTheLoginPageIsALostSession() {
        java.util.function.Function<String, Answer> to = place -> AnswerRules.NONE.read(REQUEST, 302, "HTTP/1.1 302 Found\r\nLocation: " + place + "\r\n\r\n");
        assertEquals(SESSION_LOST, to.apply("https://www.bank.test/Login?next=/transfers").meaning());
        assertEquals(SESSION_LOST, to.apply("/account/sign-in.php").meaning());
        assertEquals(UNCLEAR, to.apply("/orders/12/done").meaning());
    }

    @Test void aRefusalSentAs200IsRead() {
        AnswerRules rules = new AnswerRules(List.of(bank("")));
        assertEquals(ACCEPTED, rules.read(REQUEST, 200, json(200, "{\"code\":\"00\"}")).meaning());
        Answer refused = rules.read(REQUEST, 200, json(200, "{\"code\":\"E409\",\"message\":\"Duplicate request\"}"));
        assertEquals(new Answer(REFUSED, "200, E409 Duplicate request", "answer rule for api.bank.test", false), refused);
        assertEquals(UNCLEAR, rules.read(REQUEST, 200, json(200, "{\"code\":\"17\"}")).meaning(), "a code nobody explained is never a success");
        assertEquals(UNCLEAR, rules.read(REQUEST, 200, json(200, "<html>")).meaning());
        assertEquals(SESSION_LOST, rules.read(REQUEST, 401, json(401, "")).meaning());
        assertTrue(rules.read(REQUEST.replace("api.bank", "www.bank"), 200, json(200, "{\"code\":\"E1\"}")).byStatus(), "another host");
    }

    @Test void aNegativeConditionSaysNothingAboutAGatewayPage() {
        AnswerRules rules = new AnswerRules(List.of(new AnswerRules.Rule("api.bank.test", "", "", List.of(code(StepConditionOperator.NOT_EXISTS, "")), List.of(code(StepConditionOperator.NOT_EQUALS, "0")))));
        for (int status : new int[]{200, 302, 429, 502, 503}) for (String body : new String[]{"<html>Bad gateway</html>", "502 Bad Gateway", ""})
            assertEquals(UNCLEAR, rules.read(REQUEST, status, json(status, body)).meaning(), status + body);
        AnswerRules only = new AnswerRules(List.of(new AnswerRules.Rule("api.bank.test", "", "", List.of(), List.of(code(StepConditionOperator.NOT_EQUALS, "0")))));
        assertEquals(REFUSED, only.read(REQUEST, 200, json(200, "{\"code\":\"7\"}")).meaning());
        Answer limited = only.read(REQUEST, 429, json(429, "{\"code\":\"7\"}"));
        assertEquals(UNCLEAR, limited.meaning()); assertTrue(limited.why().contains("does not name status 429"), limited.why());
        AnswerRules named = new AnswerRules(List.of(new AnswerRules.Rule("api.bank.test", "", "", List.of(), List.of(RetryCondition.of(RetryConditionSource.STATUS, "", StepConditionOperator.EQUALS, "500")))));
        assertEquals(REFUSED, named.read(REQUEST, 500, json(500, "")).meaning(), "the user has said so");
    }

    @Test void aRuleAbout200AnswersTakesNothingFromThePlainStatus() {
        AnswerRules rules = new AnswerRules(List.of(bank("")));
        for (int status : new int[]{403, 404, 409}) for (String body : new String[]{"", "<html>Forbidden</html>", "{\"error\":\"Forbidden\"}"})
            assertEquals(REFUSED, rules.read(REQUEST, status, json(status, body)).meaning(), status + body);
        assertEquals(ACCEPTED, rules.read(REQUEST, 403, json(403, "{\"code\":\"00\"}")).meaning(), "the rule goes first");
        assertEquals(SESSION_LOST, rules.read(REQUEST, 302, "HTTP/1.1 302 Found\r\nLocation: /login?next=/a\r\n\r\n").meaning());
        Answer gateway = rules.read(REQUEST, 503, json(503, "<html>"));
        assertEquals(UNCLEAR, gateway.meaning()); assertTrue(gateway.byStatus() && gateway.ruled(), "so a normal run with it has failed, and a race with it is not proven");
        assertFalse(rules.read(REQUEST, 403, json(403, "")).ruled());
    }

    @Test void aPathEntryBeatsTheOneOfTheHost() {
        AnswerRules.Rule submit = new AnswerRules.Rule("API.bank.test:8443", "^/transfers/[^/]+/submit$", "", List.of(code(StepConditionOperator.EQUALS, "E409")), List.of());
        AnswerRules rules = new AnswerRules(List.of(bank(""), submit));
        assertEquals(ACCEPTED, rules.read(REQUEST, 200, json(200, "{\"code\":\"E409\"}")).meaning());
        assertEquals(REFUSED, rules.read(REQUEST.replace("/submit", ""), 200, json(200, "{\"code\":\"E409\"}")).meaning());
    }

    @Test void bothListsMatchingIsUnclear() {
        AnswerRules.Rule odd = new AnswerRules.Rule("api.bank.test", "", "", List.of(code(StepConditionOperator.EXISTS, "")), List.of(code(StepConditionOperator.MATCHES_REGEX, "^E")));
        assertEquals(UNCLEAR, AnswerRules.read(odd, REQUEST, 200, json(200, "{\"code\":\"E1\"}")).meaning());
    }

    @Test void rulesSurviveSavingAndABadDocumentIsPutAside() {
        Map<String, String> stored = new HashMap<>();
        PersistedObject data = data(stored);
        AnswerRules.Store store = new AnswerRules.Store(data);
        store.put(bank("")); store.put(bank("^/a"));
        assertEquals(List.of(bank(""), bank("^/a")), new AnswerRules.Store(data).rules().rules());
        assertTrue(stored.get(AnswerRules.STORAGE_KEY).contains("\"id\":\"api.bank.test ^/a\""), "import merges by it");
        store.remove(bank("^/a")); store.put(bank("^/b"));
        assertEquals(List.of("api.bank.test", "api.bank.test ^/b"), store.rules().rules().stream().map(AnswerRules.Rule::id).toList());
        assertThrows(IllegalArgumentException.class, () -> store.put(new AnswerRules.Rule("h", "(", "", bank("").accepted(), List.of())));
        assertThrows(IllegalArgumentException.class, () -> store.put(new AnswerRules.Rule("h", "", "", List.of(), List.of())));
        store.remove(bank("")); store.remove(bank("^/b"));
        assertFalse(stored.containsKey(AnswerRules.STORAGE_KEY));
        stored.put(AnswerRules.STORAGE_KEY, "{broken");
        assertEquals(List.of(), store.rules().rules());
        assertEquals("{broken", stored.get(AnswerRules.STORAGE_KEY + ".quarantine"));
    }

    static PersistedObject data(Map<String, String> stored) {
        return (PersistedObject) Proxy.newProxyInstance(AnswerRulesTest.class.getClassLoader(), new Class<?>[]{PersistedObject.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getString" -> stored.get((String) args[0]);
            case "setString" -> { stored.put((String) args[0], (String) args[1]); yield null; }
            case "deleteString" -> { stored.remove((String) args[0]); yield null; }
            case "stringKeys" -> java.util.Set.copyOf(stored.keySet());
            default -> null;
        });
    }
}
