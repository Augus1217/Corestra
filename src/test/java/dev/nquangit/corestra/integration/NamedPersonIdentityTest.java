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

    private static FlowStep body(FlowStep step, String body) {
        StoredRequestTemplate t = step.requestTemplate();
        return step.withRequestTemplate(t.with(t.method(), t.scheme(), t.host(), t.port(), t.pathAndQuery(), t.headerLines(), body));
    }

    @Test void onlyWhatIsSurelyAPersonsGoesAndTheLogNamesIt() {
        String body = "{ \"token\":\"fcm-device\", \"amount\": 12345678901234567.89, \"n\": 1.10 }";
        List<String> captured = captured("X-API-Key: mobile-app-key", "X-Amz-Date: 20260101T000000Z");
        FlowStep flowise = body(step("register", "POST", "/register?api_key=APP", captured, List.of(), as("checker")), body);
        List<String> named = new ArrayList<>(captured); named.add("X-Corestra-User: checker");
        FlowStep manual = body(step("register", "POST", "/register?api_key=APP", named, List.of()), body);
        for (boolean typed : List.of(false, true)) {
            ExecutionResult result = typed ? rig.manual(flow(manual), options(SCOPED, "")) : rig.flowise(flow(flowise));
            assertTrue(result.success(), result.failureMessage());
            isChecker(rig.sent.getLast());
            assertNull(rig.sent.getLast().headerValue("X-Amz-Date"));
            assertEquals("mobile-app-key", rig.sent.getLast().headerValue("X-API-Key"), "an application's key is nobody's login");
            assertEquals("/register?api_key=APP", rig.sent.getLast().path());
            assertEquals(body, rig.sent.getLast().bodyToString());
            // In Manual Testing it may have been typed by hand, so the step says it.
            assertEquals(!typed ? List.of() : List.of("Not sent: Authorization, X-Amz-Date. It is written in this request, but this step names checker. To send it, remove the X-Corestra-User header"),
                    result.stepRecords().getFirst().skippedRules());
        }
        assertEquals(2, rig.infos().stream().filter("Authorization, X-Amz-Date left out: captured with the request, and this step names checker"::equals).count(), rig.infos().toString());
    }

    @Test void aFieldTheProviderSetsGoesAsWell() {
        rig.access.saveAuthProvider(new dev.nquangit.corestra.auth.AuthProvider("bank", "Bank", "", true, "login", "", "", List.of(
                new dev.nquangit.corestra.auth.AuthInjectionRule("r", "Session", true, AuthInjectionLocation.COOKIE, "sid", "{{auth.sid}}", dev.nquangit.corestra.auth.AuthInjectionMode.OVERRIDE),
                new dev.nquangit.corestra.auth.AuthInjectionRule("t", "Tenant", true, AuthInjectionLocation.HEADER, "X-Tenant-User", "{{auth.tenant}}", dev.nquangit.corestra.auth.AuthInjectionMode.OVERRIDE)), List.of(), List.of(), null, null));
        rig.manual(flow(step("approve", "POST", "/approve", captured("X-Tenant-User: maker", "X-Corestra-User: checker"), List.of())), options(SCOPED, ""));
        rig.sent.forEach(sent -> assertNull(sent.headerValue("X-Tenant-User")));
    }

    @Test void aCapturedLoginARuleCouldNotReplaceGoesToo() {
        FlowStep approve = step("approve", "GET", "/approve", captured(), List.of(), as("checker"), BEARER);
        assertTrue(rig.flowise(flow(approve)).success());
        isChecker(rig.sent.getLast());
        FlowStep skips = step("approve", "GET", "/approve", captured(), List.of(), as("checker"), new InjectRule("b", "b", true, InjectRule.Target.REQUEST_HEADER, "Authorization",
                InjectRule.ValueSourceType.STATIC, "", "Bearer own", InjectRule.WriteStrategy.SKIP_IF_PRESENT));
        assertTrue(rig.flowise(flow(skips)).success());
        isChecker(rig.sent.getLast());
    }

    private static final String CHECK = "This step names checker, but its own rule writes Authorization. Check that it is checker's: a server may go by it instead of the session";

    @Test void whatTheStepWroteItselfStaysAndTheStepAsksToCheckIt() {
        rig.server = request -> ManualTestMessages.response("{\"token\":\"maker-token\"}");
        FlowStep login = step("login", "POST", "/login", List.of(), List.of(gives("token")));
        ExecutionResult result = rig.flowise(flow(login, step("approve", "POST", "/approve", captured(), List.of(), as("checker"), BEARER)));
        assertEquals("Bearer maker-token", rig.sent.getLast().headerValue("Authorization"));
        assertEquals("lang=vi; sid=checker-sid", rig.sent.getLast().headerValue("Cookie"));
        assertEquals(List.of(CHECK), result.stepRecords().get(1).skippedRules());

        result = rig.manual(flow(login, step("approve", "POST", "/approve", List.of("Authorization: Bearer {{token}}", "X-Corestra-User: checker"), List.of())), options(SCOPED, ""));
        assertEquals("Bearer maker-token", rig.sent.getLast().headerValue("Authorization"));
        assertEquals(List.of(CHECK.replace("its own rule", "its own {{token}}")), result.stepRecords().get(1).skippedRules());

        rig.provider(AuthInjectionLocation.HEADER, "Authorization", "Bearer {{auth.sid}}");
        result = rig.flowise(flow(login, step("approve", "POST", "/approve", List.of(), List.of(), as("checker"), BEARER)));
        assertEquals("Bearer checker-sid", rig.sent.getLast().headerValue("Authorization"), "the session writes it: it wins, as ever");
        assertEquals(List.of(), result.stepRecords().get(1).skippedRules());
        rig.server = request -> ManualTestMessages.response("{\"token\":\"checker-sid\"}");
        result = rig.flowise(flow(login, step("approve", "POST", "/approve", List.of(), List.of(), as("checker"), BEARER)));
        assertEquals(List.of(), result.stepRecords().get(1).skippedRules(), "the same value from both");
    }

    @Test void staticValuesSignaturesAndRegexesStayToo() {
        var sign = put(InjectRule.Target.REQUEST_AWS_SIGV4, "", InjectRule.ValueSourceType.STATIC, "accessKey=AKIA\nsecretKey=secret\nregion=eu-west-1\nservice=execute-api");
        for (InjectRule rule : List.of(sign, put(InjectRule.Target.REQUEST_HEADER, "Authorization", InjectRule.ValueSourceType.STATIC, "Basic typed"),
                put(InjectRule.Target.REQUEST_FULL_REGEX_REPLACEMENT, "Bearer cap", InjectRule.ValueSourceType.STATIC, "Bearer typed"))) {
            ExecutionResult result = rig.flowise(flow(step("approve", "POST", "/approve", captured(), List.of(), as("checker"), rule)));
            assertTrue(result.success(), result.failureMessage());
            assertNotNull(rig.sent.getLast().headerValue("Authorization"), rule.toString());
            assertNotEquals("Bearer cap", rig.sent.getLast().headerValue("Authorization"));
            assertEquals(List.of(CHECK), result.stepRecords().getFirst().skippedRules());
        }
    }

    @Test void aTokenTheSamePersonGotInThisRunNeedsNoCheck() {
        rig.server = request -> ManualTestMessages.response("{\"token\":\"step-up\"}");
        FlowStep approve = step("approve", "POST", "/approve", List.of(), List.of(), as("checker"), BEARER);
        for (String who : List.of("checker", "maker")) {
            ExecutionResult result = rig.flowise(flow(step("otp", "POST", "/otp", List.of(), List.of(gives("token")), as(who)), approve));
            assertEquals("Bearer step-up", rig.sent.getLast().headerValue("Authorization"));
            assertEquals(who.equals("checker") ? List.of() : List.of(CHECK), result.stepRecords().get(1).skippedRules(), who);
        }
        ExecutionResult manual = rig.manual(flow(step("otp", "POST", "/otp", List.of("X-Corestra-User: checker"), List.of(gives("token"))),
                step("approve", "POST", "/approve", List.of("Authorization: Bearer {{token}}", "X-Corestra-User: checker"), List.of())), options(SCOPED, ""));
        assertEquals(List.of(), manual.stepRecords().get(1).skippedRules());
    }

    // --- live traffic ---

    private final SessionDecisions decisions = new SessionDecisions();
    private final CorestraSessionHttpHandler handler = new CorestraSessionHttpHandler(rig.manager, new InjectionService());

    private HttpRequest live(String raw) {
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

    private static String stays(String field) {
        return field + " stays as written: the session of checker does not set it. A server may take that identity instead; turn on \"Strip captured identity\" in the provider to remove it";
    }

    @Test void whatALiveRequestCarriesGoesOutAndTheReasonSaysSo() {
        String typed = "Authorization: Bearer ' OR 1=1--\r\nX-API-Key: ../../etc\r\nCookie: sid=cap; lang=vi; remember=admin\r\nContent-Type: application/json\r\n\r\n{\"token\":\"of-page\"}";
        rig.manager.setPwnFoxColours(() -> Map.of("green", "checker"));
        for (String who : List.of("X-Corestra-User: checker", "X-PwnFox-Color: green")) {
            HttpRequest sent = live("POST /approve?api_key=pay HTTP/1.1\r\n" + who + "\r\n" + typed);
            assertEquals("Bearer ' OR 1=1--", sent.headerValue("Authorization"));
            assertEquals("../../etc", sent.headerValue("X-API-Key"));
            assertEquals("sid=checker-sid; lang=vi; remember=admin", sent.headerValue("Cookie"));
            assertEquals("/approve?api_key=pay", sent.path());
            assertEquals("{\"token\":\"of-page\"}", sent.bodyToString());
            assertEquals(List.of("Session"), decisions.snapshot().getFirst().rules());
            assertEquals(List.of(stays("Authorization"), stays("Cookie remember"), stays("Query parameter api_key"), stays("X-API-Key")), decisions.snapshot().getFirst().skipped());
        }
        assertEquals(1, rig.warnings().stream().filter(stays("Authorization")::equals).count(), "once per profile and field");
        assertEquals(4, rig.warnings().size(), rig.warnings().toString());
    }

    @Test void nothingIsSaidOfWhatTheUserWroteAsThatPersonOrTheOptionRemoves() {
        HttpRequest sent = live("POST /approve HTTP/1.1\r\nX-Corestra-User: checker\r\nAuthorization: Bearer {{auth.sid}}\r\nCookie: sid=checker-sid\r\n\r\n");
        assertEquals("Bearer checker-sid", sent.headerValue("Authorization"));
        assertEquals(List.of(), decisions.snapshot().getFirst().skipped());

        var bank = rig.access.authProvider("bank").orElseThrow();
        rig.access.saveAuthProvider(bank.withLiveResend(bank.liveResend().withStripCapturedIdentity(true)));
        isChecker(live("POST /approve HTTP/1.1\r\nX-Corestra-User: checker\r\nAuthorization: Bearer cap\r\nCookie: sid=cap; lang=vi\r\n\r\n"));
        assertEquals(List.of(), decisions.snapshot().getFirst().skipped());
        assertEquals(List.of(), rig.warnings());
    }

    @Test void aLiveRequestThatNamesNobodyFollowsTheProviderOption() {
        SessionProfile checker = rig.manager.profiles().stream().filter(p -> p.name().equals("checker")).findFirst().orElseThrow();
        rig.manager.saveProfile(checker.withConfig("checker", SessionScope.custom(List.of(new SessionScopeCriterion(SessionCriterionType.HOST, "", "bank.test"))),
                checker.authConfig(), checker.scheduler(), checker.injectionRules(), checker.extractionRules()));
        HttpRequest sent = live("POST /approve HTTP/1.1\r\nAuthorization: Bearer cap\r\nCookie: sid=cap; lang=vi\r\n\r\n");
        assertEquals("Bearer cap", sent.headerValue("Authorization"));
        assertEquals("sid=checker-sid; lang=vi", sent.headerValue("Cookie"));
        assertEquals(List.of(), decisions.snapshot().getFirst().skipped(), "it names nobody: the option is all there is to say");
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

    @Test void theSessionPickedForTheWholeRunIsNotToldToChooseWhatItUses() {
        var asks = new SessionSelectionConfig(true, SessionScope.custom(List.of(new SessionScopeCriterion(SessionCriterionType.HOST, "", "bank.test"))), List.of("REPEATER"), 300, "");
        assertEquals(List.of("This step names checker, but \"Send with session\" sends this whole run as maker: it was sent as maker. Turn off \"Send with session\" in Session Handler to send each step as the person it names"),
                rig.manual(flow(named("approve", "checker")), options(SCOPED, ""), asks).stepRecords().getFirst().skippedRules());
    }

    @Test void aSendThatFailedStillSaysAsWhom() {
        rig.server = request -> { throw new RuntimeException("connection reset"); };
        ExecutionResult result = rig.manual(flow(named("approve", "checker")), options(FIXED, rig.session("maker")));
        assertFalse(result.success());
        assertEquals(List.of("This step names checker, but the actor of this lane is maker: it was sent as maker" + ADVICE), result.stepRecords().getFirst().skippedRules());
        result = rig.flowise(flow(step("approve", "POST", "/approve", List.of(), List.of(), as("checker"), put(InjectRule.Target.REQUEST_HEADER, "Authorization", InjectRule.ValueSourceType.STATIC, "Basic typed"))));
        assertEquals(List.of(CHECK), result.stepRecords().getFirst().skippedRules());
    }

    @Test void aSessionInAnyHeaderCanBeLostAndAFailedLoginHasNone() {
        rig.provider(AuthInjectionLocation.HEADER, "X-Bank-Ticket", "{{auth.sid}}");
        rig.server = request -> ManualTestMessages.response("HTTP/1.1 401 No\r\n\r\n{}");
        for (ExecutionResult result : List.of(rig.flowise(flow(step("approve", "POST", "/approve", List.of(), List.of(), as("checker")))),
                rig.manual(flow(step("approve", "POST", "/approve", List.of("X-Corestra-User: checker"), List.of())), options(SCOPED, "")),
                rig.manual(flow(step("approve", "POST", "/approve", List.of(), List.of())), options(FIXED, rig.session("checker")))))
            assertEquals(Map.of("approve", "session lost (401)"), dev.nquangit.corestra.http.answer.AnswerGuess.sessionLost(dev.nquangit.corestra.http.answer.AnswerRules.NONE, result.stepRecords()));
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

    @Test void twoRunsAtOnceAreToldOnceEach() {
        loosen("maker", "team"); loosen("checker", "team");
        var context = new SessionTrafficContext("REPEATER", true, "GET", "bank.test", "/", List.of("X-Corestra-User: team-x"), "", "https", 443);
        for (int i = 0; i < 10; i++) for (String run : List.of("M-1", "M-2"))
            try (var trace = dev.nquangit.corestra.diagnostics.LogTrace.open(run)) { rig.manager.selectProfile(context); }
        assertEquals(2, rig.log.snapshot().stream().filter(entry -> entry.message().startsWith("Several session profiles match")).count(), rig.warnings().toString());
    }
}
