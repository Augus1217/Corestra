package dev.nquangit.corestra.integration;

import burp.api.montoya.core.ToolSource;
import burp.api.montoya.core.ToolType;
import burp.api.montoya.http.handler.HttpRequestToBeSent;
import burp.api.montoya.http.handler.RequestAction;
import burp.api.montoya.http.handler.RequestToBeSentAction;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import dev.nquangit.corestra.auth.AuthInjectionLocation;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.execution.ExecutionResult;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.inject.InjectionService;
import dev.nquangit.corestra.manual.ManualRunOptions;
import dev.nquangit.corestra.session.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static dev.nquangit.corestra.integration.PeopleRig.*;
import static dev.nquangit.corestra.manual.ManualRunOptions.Mode.*;
import static org.junit.jupiter.api.Assertions.*;

/** A step that names a person goes out as that person alone, and says so when it does not. */
@ResourceLock("MontoyaObjectFactory")
class NamedPersonIdentityTest {
    private static final InjectRule BEARER = put(InjectRule.Target.REQUEST_HEADER, "Authorization", InjectRule.ValueSourceType.TEMPLATE, "Bearer {{token}}");
    private final PeopleRig rig = new PeopleRig();

    @AfterEach void close() { rig.close(); }

    private static List<String> captured(String... more) {
        List<String> headers = new ArrayList<>(List.of("Authorization: Bearer cap", "Cookie: sid=cap; lang=vi", "Content-Type: application/json"));
        headers.addAll(List.of(more));
        return headers;
    }
    private static void isChecker(HttpRequest sent) {
        assertNull(sent.headerValue("Authorization"), "the maker's captured token could win over the checker's cookie");
        assertEquals("lang=vi; sid=checker-sid", sent.headerValue("Cookie"));
    }

    @Test void theCapturedIdentityGoesInFlowiseAndManualWhateverTheProviderSays() {
        assertTrue(rig.flowise(flow(step("approve", "POST", "/approve", captured(), List.of(), as("checker")))).success());
        isChecker(rig.sent.getLast());
        assertTrue(rig.manual(flow(step("approve", "POST", "/approve", captured("X-Corestra-User: checker"), List.of())), options(SCOPED, "")).success());
        isChecker(rig.sent.getLast());
    }

    @Test void aStepThatNamesNobodyKeepsWhatItWasCapturedWith() {
        assertTrue(rig.manual(flow(step("approve", "POST", "/approve", captured(), List.of())), options(FIXED, rig.session("checker"))).success());
        assertEquals("Bearer cap", rig.sent.getLast().headerValue("Authorization"), "a fixed actor: the provider option decides, as before");
        assertTrue(rig.flowise(flow(step("approve", "POST", "/approve", captured(), List.of()))).success());
        assertEquals("sid=cap; lang=vi", rig.sent.getLast().headerValue("Cookie"));
    }

    @Test void theMakersTokenOfTheFlowGivesWayAndTheStepSaysSo() {
        rig.server = request -> ManualTestMessages.response("{\"token\":\"maker-token\"}");
        FlowStep login = step("login", "POST", "/login", List.of(), List.of(gives("token")));
        String note = "Authorization of the flow was left out: this step names checker";
        ExecutionResult result = rig.flowise(flow(login, step("approve", "POST", "/approve", List.of(), List.of(), as("checker"), BEARER)));
        isNoted(result, note);
        rig.sent.clear();
        result = rig.manual(flow(login, step("approve", "POST", "/approve", List.of("Authorization: Bearer {{token}}", "X-Corestra-User: checker"), List.of())), options(SCOPED, ""));
        isNoted(result, note);
        rig.provider(AuthInjectionLocation.HEADER, "Authorization", "Bearer {{auth.sid}}");
        rig.sent.clear();
        result = rig.flowise(flow(login, step("approve", "POST", "/approve", List.of(), List.of(), as("checker"), BEARER)));
        assertEquals("Bearer checker-sid", rig.sent.getLast().headerValue("Authorization"));
        assertEquals(List.of("Authorization of the flow was replaced: this step names checker"), result.stepRecords().get(1).skippedRules());
    }
    private void isNoted(ExecutionResult result, String note) {
        assertTrue(result.success(), result.failureMessage());
        assertNull(rig.sent.getLast().headerValue("Authorization"));
        assertEquals(List.of(note), result.stepRecords().get(1).skippedRules());
    }

    @Test void aBodyValueOfThisRunStaysAndACapturedOneGoes() {
        rig.server = request -> ManualTestMessages.response("{\"token\":\"payment-7\"}");
        FlowStep pay = step("pay", "POST", "/pay", List.of("Content-Type: application/json"), List.of(gives("token")));
        for (String sent : List.of("payment-7", "captured")) {
            FlowStep confirm = step("confirm", "POST", "/confirm", List.of("Content-Type: application/json"), List.of(), as("checker"));
            StoredRequestTemplate t = confirm.requestTemplate();
            confirm = confirm.withRequestTemplate(t.with(t.method(), t.scheme(), t.host(), t.port(), t.pathAndQuery(), t.headerLines(), "{\"token\":\"" + sent + "\",\"n\":1}"));
            assertTrue(rig.flowise(flow(pay, confirm)).success());
            assertEquals(sent.equals("captured") ? "{\"n\":1}" : "{\"token\":\"payment-7\",\"n\":1}", rig.sent.getLast().bodyToString());
        }
    }

    // --- live traffic ---

    private final SessionDecisions decisions = new SessionDecisions();
    private HttpRequest live(String raw) {
        CorestraSessionHttpHandler handler = new CorestraSessionHttpHandler(rig.manager, new InjectionService());
        handler.setDecisions(decisions);
        MontoyaObjectFactory messages = ManualTestMessages.factory(); // the rig puts Burp's own back
        ObjectFactoryLocator.FACTORY = ManualTestMessages.proxy(MontoyaObjectFactory.class, (p, m, a) -> m.getName().equals("requestResult")
                ? ManualTestMessages.proxy(RequestToBeSentAction.class, (q, n, b) -> n.getName().equals("request") ? a.length == 4 ? a[1] : a[0]
                        : n.getName().equals("action") ? a.length == 4 ? a[0] : RequestAction.CONTINUE : null)
                : java.lang.reflect.Proxy.getInvocationHandler(messages).invoke(messages, m, a));
        HttpRequest request = ManualTestMessages.parse(ManualTestMessages.service("bank.test", 443, true), raw);
        ToolSource repeater = ManualTestMessages.proxy(ToolSource.class, (p, m, a) -> ToolType.REPEATER);
        return handler.handleHttpRequestToBeSent(ManualTestMessages.proxy(HttpRequestToBeSent.class, (p, m, a) -> switch (m.getName()) {
            case "messageId" -> 1;
            case "toolSource" -> repeater;
            default -> java.lang.reflect.Proxy.getInvocationHandler(request).invoke(request, m, a);
        })).request();
    }

    @Test void aLiveRequestThatNamesSomebodyLosesTheCapturedIdentityToo() {
        String captured = "Authorization: Bearer cap\r\nCookie: sid=cap; lang=vi\r\nContent-Type: application/json\r\n\r\n{\"token\":\"of-page\"}";
        HttpRequest sent = live("POST /approve HTTP/1.1\r\nX-Corestra-User: checker\r\n" + captured);
        isChecker(sent);
        assertEquals("{\"token\":\"of-page\"}", sent.bodyToString(), "the page in use sends its one-time values in the body");
        assertEquals("Other identity removed: the request names a user", decisions.snapshot().getFirst().rules().getFirst());

        rig.manager.setPwnFoxColours(() -> Map.of("green", "checker"));
        isChecker(live("POST /approve HTTP/1.1\r\nX-PwnFox-Color: green\r\n" + captured));

        sent = live("POST /approve HTTP/1.1\r\nX-Corestra-User: checker\r\nAuthorization: Bearer {{auth.sid}}\r\n\r\n");
        assertEquals("Bearer checker-sid", sent.headerValue("Authorization"), "written by the user, not captured");
        assertEquals(List.of("Session"), decisions.snapshot().getFirst().rules());
    }

    @Test void aLiveRequestThatNamesNobodyFollowsTheProviderOption() {
        SessionProfile checker = rig.manager.profiles().stream().filter(p -> p.name().equals("checker")).findFirst().orElseThrow();
        rig.manager.saveProfile(checker.withConfig("checker", SessionScope.custom(List.of(new SessionScopeCriterion(SessionCriterionType.HOST, "", "bank.test"))),
                checker.authConfig(), checker.scheduler(), checker.injectionRules(), checker.extractionRules()));
        HttpRequest sent = live("POST /approve HTTP/1.1\r\nAuthorization: Bearer cap\r\nCookie: sid=cap; lang=vi\r\n\r\n");
        assertEquals("Bearer cap", sent.headerValue("Authorization"));
        assertEquals("sid=checker-sid; lang=vi", sent.headerValue("Cookie"));
    }

    // --- a lane that sends everything as one actor ---

    private static final String ADVICE = ". Choose Session Handler for this actor to send each step as the person it names";
    private static FlowStep named(String step, String who) { return step(step, "POST", "/" + step, List.of("X-Corestra-User: " + who), List.of()); }

    @Test void aFixedActorSaysWhomTheStepNamedOncePerRunAndStep() {
        FlowDefinition flow = flow(named("create", "maker"), named("approve", "checker"));
        for (int run = 1; run <= 2; run++) {
            ExecutionResult result = rig.manual(flow, options(FIXED, rig.session("maker")));
            assertTrue(result.success(), result.failureMessage());
            assertEquals(List.of(), result.stepRecords().get(0).skippedRules(), "the same name says nothing");
            assertEquals(List.of("This step names checker, but the actor of this lane is maker: it was sent as maker" + ADVICE), result.stepRecords().get(1).skippedRules());
            assertEquals("sid=maker-sid", rig.sent.getLast().headerValue("Cookie"));
        }
        long told = rig.log.snapshot().stream().filter(entry -> entry.message().equals("Step 'approve' names checker, but the actor of this lane is maker: it was sent as maker" + ADVICE)).count();
        assertEquals(2, told, "once in each run: " + rig.warnings());
    }

    @Test void aHeaderTheFixedActorReplacedIsNotSaidToBeThePersonNamed() {
        rig.provider(AuthInjectionLocation.HEADER, "Authorization", "Bearer {{auth.sid}}");
        FlowStep approve = step("approve", "POST", "/approve", List.of("Authorization: Bearer {{token}}", "X-Corestra-User: checker"), List.of());
        FlowDefinition flow = flow(step("login", "POST", "/login", List.of(), List.of(gives("token"))), approve);
        rig.server = request -> ManualTestMessages.response("{\"token\":\"t\"}");
        List<String> notes = rig.manual(flow, options(FIXED, rig.session("maker"))).stepRecords().get(1).skippedRules();
        assertEquals("Bearer maker-sid", rig.sent.getLast().headerValue("Authorization"));
        assertEquals(List.of("This step names checker, but the actor of this lane is maker: it was sent as maker" + ADVICE), notes);
    }

    @Test void asCapturedAndWithoutASessionSayItToo() {
        assertEquals(List.of("This step names checker, but this run sends every step as captured: it was sent as captured" + ADVICE),
                rig.manual(flow(named("approve", "checker")), options(NONE, "")).stepRecords().getFirst().skippedRules());
        assertEquals(List.of("This step names checker, but this run has no session: it was sent without one" + ADVICE),
                rig.manual(flow(named("approve", "checker")), new ManualRunOptions(NONE, "", "REPEATER", List.of(), true)).stepRecords().getFirst().skippedRules());
        assertEquals(List.of(), rig.manual(flow(named("approve", "checker")), options(SCOPED, "")).stepRecords().getFirst().skippedRules());
    }

    @Test void anAnswerAFailureRuleReadsAsTheEndOfTheSessionIsSaidOnTheStep() {
        var bank = rig.access.authProvider("bank").orElseThrow();
        rig.access.saveAuthProvider(new dev.nquangit.corestra.auth.AuthProvider("bank", "Bank", "", true, "login", "", "", bank.injectionRules(), List.of(),
                List.of(new dev.nquangit.corestra.auth.AuthFailureRule("gone", "Session gone", true, dev.nquangit.corestra.auth.AuthRuleType.BODY_CONTAINS, "", "please sign in")), null, null));
        rig.server = request -> ManualTestMessages.response("please sign in");
        for (ExecutionResult result : List.of(rig.flowise(flow(step("approve", "POST", "/approve", List.of(), List.of(), as("checker")))),
                rig.manual(flow(step("approve", "POST", "/approve", List.of(), List.of())), options(FIXED, rig.session("checker"))))) {
            assertTrue(result.success(), "only what is said about the run changes");
            String lost = dev.nquangit.corestra.http.answer.AnswerGuess.sessionLost(dev.nquangit.corestra.http.answer.AnswerRules.NONE, result.stepRecords()).get("approve");
            assertTrue(lost != null && lost.startsWith("session lost (200, failure rule “"), lost + " " + result.stepRecords().getFirst().skippedRules());
        }
    }

    // --- two profiles that match the name ---

    private void loosen(String who, String pattern) {
        SessionProfile profile = rig.manager.profiles().stream().filter(p -> p.name().equals(who)).findFirst().orElseThrow();
        rig.manager.saveProfile(profile.withConfig(who, SessionScope.custom(List.of(new SessionScopeCriterion(SessionCriterionType.HEADER, SessionManager.ACTOR_HEADER, pattern))),
                profile.authConfig(), profile.scheduler(), profile.injectionRules(), profile.extractionRules()));
    }

    @Test void theProfileCalledExactlyThatWinsOverAnEarlierLoosePattern() {
        String second = rig.person("checker2");
        loosen("checker", "checker");
        FlowDefinition flow = flow(step("approve", "POST", "/approve", List.of(), List.of(), as("checker2")));
        assertTrue(rig.flowise(flow).success());
        assertEquals("sid=checker2-sid", rig.sent.getLast().headerValue("Cookie"));
        assertEquals(List.of(), rig.warnings());

        rig.manager.saveProfile(rig.manager.profiles().stream().filter(p -> p.id().equals(second)).findFirst().orElseThrow().withEnabled(false));
        rig.sent.clear();
        ExecutionResult off = rig.flowise(flow);
        assertTrue(off.failureMessage().contains("session 'checker2' is off"), off.failureMessage());
        assertEquals(List.of(), rig.sent, "off: never as checker instead");
    }

    @Test void severalLoosePatternsKeepTheOrderAndAreToldInEveryRun() {
        loosen("maker", "team"); loosen("checker", "team");
        FlowDefinition flow = flow(step("one", "GET", "/one", List.of(), List.of(), as("team-x")), step("two", "GET", "/two", List.of(), List.of(), as("team-x")));
        for (int run = 1; run <= 2; run++) {
            assertTrue(rig.flowise(flow, Map.of(), false).success());
            assertEquals("sid=maker-sid", rig.sent.getLast().headerValue("Cookie"));
            assertEquals(run, rig.log.snapshot().stream().filter(entry -> entry.message().startsWith("Several session profiles match")).count());
        }
    }
}
