package dev.nquangit.corestra.http.answer;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.execution.ExecutionFailureType;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class AnswerGuessTest {
    private static final String REQUEST = "POST /a HTTP/1.1\r\nHost: Bank.test:8898\r\n\r\n";

    private static AnswerGuess.Sample sample(int status, String body) { return new AnswerGuess.Sample(REQUEST, status, AnswerRulesTest.json(status, body)); }
    private static List<AnswerGuess.Sample> codes(String... codes) { return Stream.of(codes).map(code -> sample(200, "{\"code\":\"" + code + "\",\"message\":\"m\",\"data\":null}")).toList(); }
    private static Optional<AnswerGuess> guess(List<AnswerGuess.Sample> samples) { return AnswerGuess.of(AnswerRules.NONE, List.of(), samples); }

    @Test void aServerThatAlwaysSays200IsAskedAbout() {
        AnswerGuess guess = guess(codes("00", "00", "00", "E409")).orElseThrow();
        assertTrue(guess.question().startsWith("bank.test:8898 answers 200 every time and says “code” in the body. It was 00 in 3 of 4 answers. Read an answer as accepted when code is 00, refused when it starts with E, and as unclear"), guess.question());
        AnswerRules rules = new AnswerRules(List.of(guess.rule()));
        assertEquals("refused: E401 m", rules.read(REQUEST, 200, codes("E401").getFirst().response()).words());
        assertEquals(Answer.Meaning.ACCEPTED, rules.read(REQUEST, 200, codes("00").getFirst().response()).meaning());
        assertEquals(Answer.Meaning.UNCLEAR, rules.read(REQUEST, 200, codes("17").getFirst().response()).meaning());
        assertTrue(AnswerGuess.of(rules, List.of(), codes("00", "00", "00")).isEmpty(), "there is a rule now");
        assertTrue(AnswerGuess.of(AnswerRules.NONE, List.of("bank.test:8898"), codes("00", "00", "00")).isEmpty(), "the status is enough");
    }

    @Test void aRefusalIsNeverTakenForAccepted() {
        assertTrue(guess(codes("E409", "E409", "E409", "E409", "00")).isEmpty());
        assertTrue(guess(codes("PENDING", "PENDING", "PENDING")).isEmpty());
        assertEquals("00", guess(codes("E409", "E409", "E409", "E409", "00", "00", "00")).orElseThrow().value());
        assertEquals("", guess(codes("0", "0", "0", "17")).orElseThrow().no(), "a number says nothing about the others");
    }

    @Test void aRuleThatOnlyKnowsAcceptedIsCompletedOnceARefusalIsSeen() {
        AnswerRules.Rule first = guess(codes("00", "00", "00")).orElseThrow().rule();
        assertTrue(first.refused().isEmpty());
        AnswerRules rules = new AnswerRules(List.of(first));
        AnswerGuess more = AnswerGuess.of(rules, List.of(), codes("00", "E410")).orElseThrow();
        assertEquals("bank.test:8898 also answered “E410 m”. Read an answer as refused when code starts with E? Until then it is unclear, so tests that got it have no verdict.", more.question());
        assertEquals(first.id(), more.rule().id(), "it replaces the rule");
        assertEquals(first.accepted(), more.rule().accepted());
        assertTrue(AnswerGuess.of(new AnswerRules(List.of(more.rule())), List.of(), codes("00", "E410")).isEmpty());
        assertTrue(AnswerGuess.of(rules, List.of(), codes("00", "PENDING")).isEmpty());
    }

    private static List<AnswerGuess.Sample> bodies(String... bodies) { return Stream.of(bodies).map(body -> sample(200, body)).toList(); }

    @Test void zeroAndOneMeanWhatTheNameSays() {
        assertEquals("1", guess(bodies("{\"success\":0}", "{\"success\":1}", "{\"success\":1}", "{\"success\":1}")).orElseThrow().value());
        assertTrue(guess(bodies("{\"success\":0}", "{\"success\":0}", "{\"success\":0}", "{\"success\":1}")).isEmpty());
        assertTrue(guess(bodies("{\"errno\":1}", "{\"errno\":1}", "{\"errno\":1}")).isEmpty());
        assertEquals("0", guess(bodies("{\"errno\":0}", "{\"errno\":0}", "{\"errno\":0}", "{\"errno\":1}")).orElseThrow().value());
        assertTrue(guess(bodies("{\"code\":0}", "{\"code\":0}", "{\"code\":0}", "{\"code\":1}")).isEmpty(), "either may be the refusal");
    }

    @Test void aCodeThatNeverChangesDoesNotHideTheFieldThatTells() {
        String yes = "{\"code\":200,\"success\":true}", no = "{\"code\":200,\"success\":false}";
        assertEquals("success", guess(bodies(yes, yes, yes, no)).orElseThrow().selector());
        String ok = "{\"status\":{\"code\":200},\"result\":{\"code\":\"00\"}}";
        assertEquals("result.code", guess(bodies(ok, ok, ok, ok.replace("00\"", "E51\""))).orElseThrow().selector());
        String fine = "{\"statusCode\":200,\"errorCode\":null}";
        assertTrue(guess(bodies(fine, fine, fine, fine.replace("null", "\"INSUFFICIENT\""))).isEmpty());
        assertEquals("statusCode", guess(bodies(fine, fine, fine)).orElseThrow().selector());
    }

    @Test void refusalsThatStartLikeTheAcceptedValueShowNoPattern() {
        assertEquals("", guess(codes("S0000", "S0000", "S0000", "S1001")).orElseThrow().no());
        AnswerRules rules = new AnswerRules(List.of(guess(codes("SUCCESS", "SUCCESS", "SUCCESS")).orElseThrow().rule()));
        assertTrue(AnswerGuess.of(rules, List.of(), codes("s51")).isEmpty());
    }

    @Test void trueAndFalseAreEnough() {
        AnswerGuess guess = guess(List.of(sample(200, "{\"success\":true}"), sample(200, "{\"success\":true}"), sample(200, "{\"success\":true}"))).orElseThrow();
        assertEquals(Answer.Meaning.REFUSED, new AnswerRules(List.of(guess.rule())).read(REQUEST, 200, AnswerRulesTest.json(200, "{\"success\":false}")).meaning());
    }

    @Test void noQuestionWhereTheStatusTellsOrTheAnswersDiffer() {
        List<AnswerGuess.Sample> mixed = new ArrayList<>(codes("00", "00", "00")); mixed.add(sample(403, "{\"code\":\"E403\"}"));
        assertTrue(guess(mixed).isEmpty());
        assertTrue(guess(codes("00", "00")).isEmpty());
        assertTrue(guess(List.of(sample(200, "{\"id\":1}"), sample(200, "{\"id\":2}"), sample(200, "[1]"))).isEmpty());
        assertTrue(guess(List.of(sample(200, "{\"status\":\"PAID\"}"), sample(200, "{\"status\":\"PAID\"}"), sample(200, "{\"status\":\"PAID\"}"))).isEmpty());
    }

    @Test void theChoiceForTheStatusIsKeptAndCanBeTakenBack() {
        Map<String, String> stored = new HashMap<>();
        AnswerRules.Store store = new AnswerRules.Store(AnswerRulesTest.data(stored));
        store.keepByStatus("Bank.test"); store.keepByStatus("bank.test"); store.keepByStatus("b");
        assertEquals(List.of("bank.test", "b"), store.byStatus());
        store.askAgain("bank.test"); store.askAgain("b");
        assertTrue(store.byStatus().isEmpty() && stored.isEmpty());
    }

    @Test void aRunNamesTheFirstRefusedStep() {
        AnswerRules rules = new AnswerRules(List.of(guess(codes("00", "00", "00", "E1")).orElseThrow().rule()));
        FlowDefinition flow = new FlowDefinition("f", "F", "", true, List.of(step("a", "Login"), step("b", "Quote"), step("c", "Submit")), null, null, null);
        assertTrue(AnswerGuess.refused(rules, flow, List.of(record("a", "00"), record("b", "E409"), record("b", "00"), record("c", "00"))).isEmpty(), "the last try counts");
        assertEquals(new AnswerGuess.Refused("b", "Refused at step 2 Quote: 200, E409 m (and 1 more)"), AnswerGuess.refused(rules, flow, List.of(record("a", "00"), record("b", "E409"), record("c", "E2"))).orElseThrow());
        assertEquals("Not read as accepted at step 1 Login: 200, 17 m", AnswerGuess.refused(rules, flow, List.of(record("a", "17"))).orElseThrow().text());
        assertEquals("c", AnswerGuess.refused(rules, flow, List.of(record("a", "17"), record("c", "E2"))).orElseThrow().stepId(), "a refusal says more than an unknown code");
        assertTrue(AnswerGuess.refused(AnswerRules.NONE, flow, List.of(record("b", "E409"))).isEmpty());
    }

    @Test void aRunNamesTheStepsThatHadNoSession() {
        FlowDefinition flow = new FlowDefinition("f", "F", "", true, List.of(step("a", "Login"), step("b", "Quote"), step("c", "Submit")), null, null, null);
        String signedIn = REQUEST.replaceFirst("\r\n", "\r\nCookie: sid=1\r\n"), unauthorized = "HTTP/1.1 401 Unauthorized\r\n\r\n";
        Map<String, String> lost = AnswerGuess.sessionLost(AnswerRules.NONE, List.of(answered("a", signedIn, 200, "HTTP/1.1 200 OK\r\n\r\n"),
                answered("b", signedIn, 401, unauthorized), answered("c", signedIn, 302, "HTTP/1.1 302 Found\r\nLocation: /login\r\n\r\n")));
        assertEquals(Map.of("b", "session lost or not signed in (401)", "c", "session lost or not signed in (302, sent to /login)"), lost, "a login of its own: nobody knows whether it ever worked");
        assertEquals(new AnswerGuess.Refused("b", "step 2 Quote: session lost or not signed in (401) (and 1 more)"), AnswerGuess.firstLost(flow, lost).orElseThrow());
        assertEquals(Map.of("a", "not signed in (401)"), AnswerGuess.sessionLost(AnswerRules.NONE, List.of(answered("a", REQUEST, 401, unauthorized))), "there was no session to lose");
        assertEquals(Map.of(), AnswerGuess.sessionLost(AnswerRules.NONE, List.of(answered("b", signedIn, 401, unauthorized), answered("b", signedIn, 200, "HTTP/1.1 200 OK\r\n\r\n"),
                answered("c", signedIn, 403, "HTTP/1.1 403 Forbidden\r\n\r\n"))), "the last try counts, and a 403 is a refusal");
        assertTrue(AnswerGuess.firstLost(flow, Map.of()).isEmpty());
    }

    @Test void aSessionIsLostOnlyWhenOneWasWritten() {
        String unauthorized = "HTTP/1.1 401 Unauthorized\r\n\r\n";
        for (String head : List.of("Cookie: _ga=1; lang=vi", "X-API-Key: app", "Accept: */*"))
            assertEquals(Map.of("a", "not signed in (401)"), AnswerGuess.sessionLost(AnswerRules.NONE, List.of(answered("a", "GET /a?api_key=app HTTP/1.1\r\nHost: h\r\n" + head + "\r\n\r\n", 401, unauthorized))), head);
        for (String head : List.of("Cookie: _ga=1; JSESSIONID=1", "Authorization: Bearer t", "X-Auth-Token: t"))
            assertEquals(Map.of("a", "session lost or not signed in (401)"), AnswerGuess.sessionLost(AnswerRules.NONE, List.of(answered("a", "GET /a HTTP/1.1\r\nHost: h\r\n" + head + "\r\n\r\n", 401, unauthorized))), head);
        var written = answered("a", REQUEST, 401, unauthorized).withSkippedRules(List.of(AnswerGuess.LOST_NOTE + "the request had a session and was answered 401"));
        assertEquals(Map.of("a", "session lost (401)"), AnswerGuess.sessionLost(AnswerRules.NONE, List.of(written)));
        assertEquals(List.of("session lost", "not signed in", "not signed in?", "wrong password?"), java.util.stream.Stream.of("session lost (401)", "not signed in (401)",
                "session lost or not signed in (401)", AnswerGuess.PASSWORD_OR_SESSION).map(AnswerGuess::brief).toList());
    }

    @Test void aLoginThatFailedLostNoSession() {
        String unauthorized = "HTTP/1.1 401 Unauthorized\r\n\r\n";
        for (String head : List.of("Cookie: lang=vi", "Cookie: JSESSIONID=before-login", "Authorization: Basic Y2xpZW50OnNlY3JldA=="))
            for (String body : List.of("{\"user\":\"a\",\"password\":\"wrong\"}", "user=a&passwd=wrong", "grant_type=password&username=a&pwd=wrong"))
                assertEquals(Map.of("a", "401: wrong password, or the session is lost"), AnswerGuess.sessionLost(AnswerRules.NONE, List.of(answered("a", "POST /login HTTP/1.1\r\nHost: h\r\n" + head + "\r\n\r\n" + body, 401, unauthorized))), head + " " + body);
        String change = "POST /password HTTP/1.1\r\nHost: h\r\nAuthorization: Bearer t\r\n\r\n{\"password\":\"new\"}";
        assertEquals(Map.of("a", "401: wrong password, or the session is lost"), AnswerGuess.sessionLost(AnswerRules.NONE, List.of(answered("a", change, 401, unauthorized))));
    }
    private static StepExecutionRecord answered(String step, String request, int status, String response) {
        return new StepExecutionRecord(step, request, response, status, true, "", 1, 1, Map.of(), ExecutionFailureType.NONE);
    }

    private static FlowStep step(String id, String name) {
        return new FlowStep(id, name, true, "", new StoredRequestTemplate("POST", "http", "bank.test", 8898, "/" + id, List.of(), ""), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
    }
    private static StepExecutionRecord record(String step, String code) {
        return new StepExecutionRecord(step, REQUEST, codes(code).getFirst().response(), 200, true, "", 1, 1, Map.of(), ExecutionFailureType.NONE);
    }
}
