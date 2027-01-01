package dev.nquangit.corestra.scenario;

import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.control.*;
import dev.nquangit.corestra.flow.execution.FlowEngine;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.extract.ExtractionService;
import dev.nquangit.corestra.http.inject.InjectionService;
import dev.nquangit.corestra.integration.ManualTestMessages;
import dev.nquangit.corestra.manual.ManualSessionHttpClient;
import dev.nquangit.corestra.session.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.util.*;
import java.util.function.Function;

import static dev.nquangit.corestra.scenario.ScenarioResult.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

/** What If/Then rules of a flow send belongs to the call: shown, counted, judged and held to the limits. The real engine, only the network is faked. */
@ResourceLock("MontoyaObjectFactory")
class ScenarioThroughTheEngineTest {
    private static final StepActionType TRIGGER = StepActionType.TRIGGER_FLOW, RETRY = StepActionType.RETRY_CURRENT_STEP, STOP = StepActionType.BREAK_FLOW;
    private MontoyaObjectFactory old;
    private final List<String> wire = Collections.synchronizedList(new ArrayList<>());
    private final List<FlowDefinition> flows = new ArrayList<>();
    private final Map<String, ProjectFunction> functions = new HashMap<>();
    private List<ScenarioResult> rows = new ArrayList<>();
    private ScenarioRunner.Summary end;
    private int money = 100, count;
    private HttpRequest asked;

    @BeforeEach void setup() {
        old = ObjectFactoryLocator.FACTORY; ObjectFactoryLocator.FACTORY = ManualTestMessages.factory();
        flow("balance", get("me", "money")); functions.put("balance", new ProjectFunction("balance", "balance", "balance", Map.of(), Map.of("money", ProjectFunction.Slot.variable("money")), ""));
    }
    @AfterEach void restore() { ObjectFactoryLocator.FACTORY = old; }

    private static FlowStep post(String id, StepConditionActionRule... rules) { return step(id, "POST", rules); }
    private static FlowStep step(String id, String method, StepConditionActionRule... rules) {
        return new FlowStep(id, id, true, "", new StoredRequestTemplate(method, "https", "api.test", 443, "/" + id, List.of("Content-Type: application/json"), method.equals("GET") ? "" : "{}"), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW).withConditionActionRules(List.of(rules));
    }
    private static FlowStep get(String id, String gives, StepConditionActionRule... rules) {
        return step(id, "GET", rules).withExtractRules(List.of(new ExtractRule("x", "x", true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.JSON_PATH, gives, gives, List.of())));
    }
    /** If the answer is {@code status}, do that. */
    private static StepConditionActionRule on(String status, StepActionType type, Map<String, String> params) {
        return new StepConditionActionRule("r" + type, "on " + status, true, ConditionMatchPolicy.ALL, List.of(new StepCondition("c", "c", true, StepConditionSource.RESPONSE_STATUS, "", StepConditionOperator.EQUALS, ConditionValueSource.STATIC, status, false, false)),
                List.of(new StepAction("a" + type, "a", true, type, params)));
    }
    private static StepConditionActionRule run(String status, String flow) { return on(status, TRIGGER, Map.of("flowId", flow)); }
    private void flow(String id, FlowStep... steps) { flows.removeIf(flow -> flow.id().equals(id)); flows.add(new FlowDefinition(id, id, "", true, List.of(steps), null, null, null)); functions.putIfAbsent(id, new ProjectFunction(id, id, id, Map.of(), Map.of(), "")); }

    private ScenarioRunner runner(Function<String, String> server) {
        Function<HttpRequest, HttpResponse> answer = request -> { synchronized (wire) {
            asked = request;
            String name = request.path().substring(1).replaceFirst("\\?.*", ""), said = name.equals("me") ? "200 {\"money\":" + money + "}" : server.apply(name); String[] parts = said.split(" ", 2);
            wire.add(name + " " + parts[0]);
            return ManualTestMessages.response("HTTP/1.1 " + parts[0] + " X\r\nContent-Type: application/json\r\n\r\n" + (parts.length > 1 ? parts[1] : "{}"));
        } };
        var extraction = new ExtractionService(); var injection = new InjectionService();
        var manager = new SessionManager(new SessionProfileRepository(), List::of, new FlowEngine(extraction, injection, r -> null), extraction, java.time.Clock.systemUTC());
        var http = new ManualSessionHttpClient(EngineFlowCaller.together(answer::apply, calls -> "", all -> all.stream().map(answer).toList()), manager, new SessionSelectionService(manager, SessionSelectionConfig::disabled, (c, o, t) -> Optional.empty()), injection);
        ScenarioFlows known = new ScenarioFlows(() -> flows, List::of, List::of);
        FlowCaller real = new EngineFlowCaller(new FlowEngine(extraction, injection, http, known::resolve, ignored -> { }), http, known::manual);
        ScenarioRunner runner = new ScenarioRunner(new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), known::resolve), new FlowCaller() {
            @Override public Called call(FlowDefinition flow, String person, Map<String, String> variables) { throw new AssertionError("the limits must be asked"); }
            @Override public Called call(FlowDefinition flow, String person, Map<String, String> variables, Function<FlowStep, String> limit) { return real.call(flow, "", variables, limit); }
        });
        runner.lateMillis = 0; runner.settleMillis = 0;
        return runner;
    }

    /** @param run the blocks of the scenario as YAML */
    private void run(String run, String rules, ScenarioSetup setup, Function<String, String> server) {
        wire.clear(); rows = new ArrayList<>(); count = 0; money = 100;
        StringBuilder named = new StringBuilder(); Map<String, ScenarioSetup.Passed> passed = new HashMap<>();
        functions.values().stream().filter(function -> run.contains(": " + function.name() + "\n") || rules.contains(": " + function.name() + "\n")).forEach(function -> {
            named.append("  - name: ").append(function.name()).append(function.params().isEmpty() ? "" : "\n    params: " + function.params().keySet()).append(function.returns().isEmpty() ? "\n" : "\n    returns: [" + String.join(", ", function.returns().keySet()) + "]\n"); passed.put(function.name(), new ScenarioSetup.Passed(function.id(), Map.of())); });
        Scenario scenario;
        try { scenario = ScenarioFolder.read("corestra: scenario\nversion: 1\nid: p.x\nname: X\nfunctions:\n" + named + "run:\n" + run + (rules.isEmpty() ? "rules: []\n" : "rules:\n" + rules)); }
        catch (java.io.IOException bad) { throw new AssertionError(bad); }
        end = runner(server).run(scenario, setup.withFunctions(passed), rows::add, ignored -> { });
        assertFalse(rows.isEmpty(), end.toString());
        assertEquals(wire.size(), end.requests(), "every request is counted: " + wire);
    }
    private static final String REFUSED = "    allow: '0'\n";
    private static final String GAIN = "  - value:\n      - call: balance\n        get: money\n    measure: change\n    must: at-least\n    than: '0'\n    when: always\n";

    private String why(ScenarioResult.Verdict verdict) { return why(verdict, rows.getLast()); }
    private String why(ScenarioResult.Verdict verdict, ScenarioResult row) { assertEquals(verdict, row.verdict(), row.toString()); return String.join("\n", row.reasons()); }
    private static void has(String text, String part) { assertTrue(text.contains(part), "“" + part + "” is not in: " + text); }

    @Test void anAcceptedRequestInATriggeredFlowIsShownCountedAndJudged() {
        flow("payOld", post("old")); flow("pay", post("submit", run("403", "payOld")));
        run("  - call: pay\n" + REFUSED, "", ScenarioSetup.empty(), step -> step.equals("old") ? "200" : "403");
        has(why(CHECK), "1 submit was refused with 403, but 1 submit → old inside it was accepted (200)");
        assertEquals(List.of("1 submit", "1 submit → old"), rows.getLast().sent().stream().map(ScenarioResult.Sent::step).toList());
        assertEquals(List.of("submit 403", "old 200"), wire); assertFalse(end.warnings().toString().contains("Every call was refused"), end.toString());

        flow("pay", step("open", "GET", run("200", "payOld"))); // nothing of the flow itself changes anything, so the inner step is the one that decides
        run("  - call: pay\n" + REFUSED, "", ScenarioSetup.empty(), step -> "200");
        has(why(PROVEN), "1 open → old was accepted (200), and it must be refused");
        run("  - repeat: '3'\n    together: true\n    allow: '1'\n    do:\n      - call: pay\n", "", ScenarioSetup.empty(), step -> "200");
        has(why(CHECK), "3 of 3 calls at once were accepted, at most 1 may be");
    }

    @Test void aRefusalInsideAnInnerFunctionIsNamedWithItsPath() {
        flow("confirm", post("confirm")); flow("pay", post("submit", run("200", "confirm")));
        run("  - call: pay\n", GAIN, ScenarioSetup.empty(), step -> { if (step.equals("submit")) money--; return step.equals("confirm") ? "403" : "200"; });
        has(why(PROVEN), "1 submit was accepted, but 1 submit → confirm inside it was refused with 403");
        run("  - mutate: pay\n    changes: [repeat]\n", GAIN, ScenarioSetup.empty(), step -> step.equals("confirm") ? "403" : "200");
        has(why(NO_ANSWER, rows.getFirst()), "The unchanged flow does not work yet: step 1 submit → confirm answered 403");
        flow("pay", post("submit", run("403", "confirm")));
        run("  - call: pay\n", GAIN, ScenarioSetup.empty(), step -> "403");
        has(String.join("\n", rows.getLast().reasons()), "1 submit → confirm was refused with 403");
    }

    @Test void aValueThatATriggeredFlowGivesIsReadLikeAnyOther() {
        flow("fresh", get("me", "money")); flow("balance", step("open", "GET", run("200", "fresh"))); flow("pay", post("submit"));
        run("  - call: pay\n", GAIN, ScenarioSetup.empty(), step -> { if (step.equals("submit")) money -= 7; return "200"; });
        has(why(PROVEN), "money of me changed by -7");
        run("  - call: pay\n", GAIN, ScenarioSetup.empty(), step -> "200");
        assertTrue(rows.getLast().values().toString().contains("100"), rows.toString());
    }

    @Test void anAcceptedAttemptBeforeARefusedRetryIsNotOk() {
        flow("pay", post("submit", on("202", RETRY, Map.of("maxAttempts", "3"))));
        run("  - call: pay\n" + REFUSED, "", ScenarioSetup.empty(), step -> ++count == 1 ? "202" : "409");
        String why = why(PROVEN);
        has(why, "1 submit was accepted (202), and it must be refused"); has(why, "1 submit was sent 2 times by an If/Then rule (202, 409); each of them counts");
        run("  - call: pay\n    allow: '1'\n", GAIN, ScenarioSetup.empty(), step -> ++count < 3 ? "202" : "200");
        has(why(CHECK), "3 requests of 1 call of pay were accepted, because an If/Then rule sent them again; at most 1 may be");
        flow("pay", post("submit", on("500", RETRY, Map.of("maxAttempts", "3"))));
        run("  - call: pay\n" + REFUSED, "", ScenarioSetup.empty(), step -> ++count == 1 ? "500" : "409"); // the first one may have been carried out
        has(why(NO_ANSWER), "1 submit answered 500");
    }

    @Test void everyRetryCountsAsATryOfBlockedAfter() {
        flow("guess", post("otp", on("403", RETRY, Map.of("maxAttempts", "10"))));
        String six = "  - repeat: '6'\n    do:\n      - call: guess\n        allow: '0'\n        blocked-after: '5'\n";
        run(six, "", ScenarioSetup.empty(), step -> ++count > 20 ? "429" : "403");
        String why = why(CHECK);
        has(why, "guess was blocked only at try 21 of "); has(why, "after 20 refused tries; it must be blocked after 5");
        run(six, "", ScenarioSetup.empty(), step -> ++count > 5 ? "429" : "403");
        has(String.join("\n", rows.getLast().reasons()), "guess was blocked at try 6 of ");
    }

    @Test void aRetryIsNoOtherLimitThanTheBlockItself() {
        flow("guess", post("otp", on("403", RETRY, Map.of("maxAttempts", "1"))));
        run("  - repeat: '6'\n    do:\n      - call: guess\n        allow: '0'\n        blocked-after: '5'\n", "", ScenarioSetup.empty(), step -> ++count == 6 ? "429" : "403"); // a retry was blocked: what is said about it must be true
        assertFalse(rows.getLast().reasons().toString().contains("that limit is not the block"), rows.getLast().toString());
    }

    /** What the flow of order → confirm says when the order is refused: confirm needs its id and is never sent. */
    @Test void aRefusedStepBeforeOneThatNeedsItsValueIsTheRefusal() {
        flow("pay", get("form", "csrf"), order(), needs("confirm", "id"));
        java.util.function.IntFunction<Function<String, String>> good = most -> step -> switch (step) {
            case "form" -> "200 {\"csrf\":\"t\"}";
            case "order" -> !asked.bodyToString().contains("\"csrf_token\":\"t\"") || ++count > most ? "403" : "200 {\"id\":\"o\"}";
            default -> "200";
        };
        run("  - call: pay\n    name: mine\n  - call: pay\n" + REFUSED, "", ScenarioSetup.empty(), good.apply(1));
        has(why(NO_ANSWER), "2 order was refused with 403, but that proves nothing: its csrf_token"); // the same token
        flow("pay", order().withInjectRules(List.of()), needs("confirm", "id")); // as captured, and accepted twice: it is no one-time token, whatever step carries it
        run("  - call: pay\n    name: a\n  - call: pay\n    name: b\n  - call: pay\n" + REFUSED, "", ScenarioSetup.empty(), step -> step.equals("order") && ++count > 2 ? "403" : "200 {\"id\":\"o\"}");
        has(why(OK), "It was refused with 403 on 1 order");
        flow("pay", get("order", "id").withRequestTemplate(post("order").requestTemplate()), needs("confirm", "id"));
        Function<String, String> once = step -> step.equals("order") ? ++count > 1 ? "403" : "200 {\"id\":\"o\"}" : "200";
        run("  - call: pay\n    name: mine\n  - call: pay\n" + REFUSED, "", ScenarioSetup.empty(), once);
        has(why(OK), "It was refused with 403 on 1 order");
        run("  - repeat: '3'\n    do:\n      - call: pay\n        allow: '1'\n", "", ScenarioSetup.empty(), once);
        has(why(OK), "1 of 3 calls of pay was accepted"); assertEquals(List.of("order 200", "confirm 200", "order 403", "order 403"), wire);
        run("  - call: pay\n", GAIN.replace("when: always", "when: refused"), ScenarioSetup.empty(), step -> { money -= 5; return "403"; });
        has(why(PROVEN), "money of me changed by -5");
        flow("pay", get("form", "csrf"), order(), needs("confirm", "id"));
        run("  - mutate: pay\n    changes: [skip]\n", "", ScenarioSetup.empty(), good.apply(100));
        for (String label : List.of("Skip 1 form, send no csrf", "Skip 1 form, send an empty csrf"))
            has(why(OK, last(label)), "It was refused with 403 on 2 order");
    }
    private static FlowStep order() { return put(get("order", "id").withRequestTemplate(post("order").requestTemplate()), "csrf_token", "csrf"); }
    private static FlowStep needs(String id, String value) { return put(post(id), value, value); }
    private static FlowStep put(FlowStep step, String at, String variable) {
        var old = step.requestTemplate();
        return step.withRequestTemplate(old.with(old.method(), old.scheme(), old.host(), old.port(), old.pathAndQuery(), old.headerLines(), "{\"" + at + "\":\"captured\"}"))
                .withInjectRules(List.of(new InjectRule("p", "p", true, InjectRule.Target.REQUEST_JSON_PATH, at, InjectRule.ValueSourceType.VARIABLE, variable, "", InjectRule.WriteStrategy.OVERWRITE)));
    }

    /** A server that takes every token once and never checks whether the coupon is used up. */
    private String onceEach(Set<String> open, String step) {
        if (step.equals("form")) { open.add("t" + ++count); return "200 {\"csrf\":\"t" + count + "\"}"; }
        return open.removeIf(token -> asked.bodyToString().contains("\"" + token + "\"")) ? "200" : "403";
    }

    @Test void aUsedOneTimeTokenIsNoProofOfARefusal() {
        flow("pay", get("form", "csrf"), put(post("redeem"), "csrf_token", "csrf")); String five = "  - repeat: '5'\n    together: true\n    prepare-once: true\n    do:\n      - call: pay\n        allow: '1'\n";
        Set<String> open = new HashSet<>();
        run(five, "", ScenarioSetup.empty(), step -> onceEach(open, step));
        String why = why(NO_ANSWER);
        has(why, "2 redeem, sent at once, was refused with 403, but that proves nothing: its csrf_token is the one an accepted request had sent as well"); has(why, "turn on CSRF tokens at the Auth Provider");
        assertEquals(1, rows.getLast().reasons().stream().filter(reason -> reason.contains("csrf_token")).count(), why);
        run("  - mutate: pay\n    changes: [repeat]\n", "", ScenarioSetup.empty(), step -> onceEach(open, step));
        has(why(NO_ANSWER, last("Repeat 2 redeem")), "2 redeem was refused with 403, but that proves nothing: its csrf_token");
        run(five.replace("    prepare-once: true\n", ""), "", ScenarioSetup.empty(), step -> onceEach(open, step)); // each call has its own
        has(why(CHECK), "5 of 5 calls of pay were accepted, at most 1 may be");

        run(five, "", ScenarioSetup.empty(), step -> step.equals("form") ? "200 {\"csrf\":\"s\"}" : ++count > 1 ? "409" : "200"); // a conflict is about the thing itself
        has(why(OK), "1 of 5 calls of pay was accepted");
        run("  - call: pay\n    name: a\n  - call: pay\n    name: b\n  - call: pay\n" + REFUSED, "", ScenarioSetup.empty(), step -> step.equals("form") ? "200 {\"csrf\":\"s\"}" : ++count > 2 ? "403" : "200"); // one token for the whole session
        has(why(OK), "It was refused with 403 on 2 redeem");
        flow("pay", get("form", "csrf"), put(post("redeem"), "orderId", "csrf"));
        run(five, "", ScenarioSetup.empty(), step -> step.equals("form") ? "200 {\"csrf\":\"77\"}" : ++count > 1 ? "403" : "200"); // an ordinary id
        has(why(OK), "1 of 5 calls of pay was accepted");
    }
    private ScenarioResult last(String label) { return rows.stream().filter(row -> row.label().equals(label)).reduce((a, b) -> b).orElseThrow(() -> new AssertionError(label + " in " + rows)); }

    @Test void aUsedRequestIdIsNoProofEither() {
        FlowStep redeem = post("redeem"); var old = redeem.requestTemplate();
        flow("pay", redeem.withRequestTemplate(old.with("POST", "https", "api.test", 443, "/redeem", List.of("Idempotency-Key: 8f14e45f"), "")));
        run("  - repeat: '3'\n    do:\n      - call: pay\n        allow: '1'\n", "", ScenarioSetup.empty(), step -> ++count > 1 ? "409" : "200");
        String why = why(NO_ANSWER);
        has(why, "its Idempotency-Key is the one an accepted request had sent as well"); has(why, "{{runtime.uuid}}");
    }

    @Test void aValueIsTheOneOfTheFunctionsOwnAnswer() {
        flow("cached", get("old", "money")); flow("balance", get("me", "money", run("200", "cached"))); flow("pay", post("submit"));
        run("  - call: pay\n", GAIN, ScenarioSetup.empty(), step -> { if (step.equals("submit")) money -= 7; return "200 {\"money\":100}"; });
        has(why(PROVEN), "money of me changed by -7");
    }

    /** What a call gives to the next one is what the flow itself would go on with, also when an If/Then rule fetched it. */
    @Test void aCallGivesWhatTheFlowEndedWith() {
        flow("fetch", get("real", "id")); flow("create", get("create", "id", run("202", "fetch")).withRequestTemplate(post("create").requestTemplate())); header("approve", "id", "X-Id");
        functions.put("create", new ProjectFunction("create", "create", "create", Map.of(), Map.of("id", ProjectFunction.Slot.variable("id")), ""));
        Function<String, String> server = step -> switch (step) { case "create" -> "202 {\"id\":\"TEMP\"}"; case "real" -> "200 {\"id\":\"REAL\"}"; default -> "REAL".equals(asked.headerValue("X-Id")) || "1".equals(asked.headerValue("X-Id")) ? "200" : "403"; };
        String mine = "  - call: approve\n    name: mine\n    with: {id: '1'}\n", next = "  - call: approve\n    with: {id: '{{create.id}}'}\n" + REFUSED;
        run(mine + "  - call: create\n" + next, "", ScenarioSetup.empty(), server);
        has(why(PROVEN), "1 approve was accepted (200), and it must be refused");
        run(mine + "  - repeat: '2'\n    together: true\n    do:\n      - call: create\n" + next, "", ScenarioSetup.empty(), server);
        has(why(PROVEN), "1 approve was accepted (200), and it must be refused");
        assertEquals("REAL", runner(server).tryFunction(functions.get("create"), Map.of(), "").outputs().get("id"), "Try once and Repeater");
    }
    /** A function of one POST request that sends its argument in a header. */
    private void header(String id, String param, String header, String... more) {
        FlowStep step = post(id); var old = step.requestTemplate(); List<String> lines = new ArrayList<>(List.of(more)); lines.add(header + ": captured");
        flow(id, step.withRequestTemplate(old.with(old.method(), old.scheme(), old.host(), old.port(), old.pathAndQuery(), lines, "{}")));
        functions.put(id, new ProjectFunction(id, id, id, Map.of(param, new ProjectFunction.Slot(id, "REQUEST_HEADER", header)), Map.of(), ""));
    }

    @Test void aRepeatOfAnArgumentIsMeant() {
        header("pay", "key", "Idempotency-Key"); String key = "  - call: pay\n    with: {key: 'K1'}\n";
        run(key + key + REFUSED, "", ScenarioSetup.empty(), step -> ++count > 1 ? "409" : "200");
        has(why(OK), "It was refused with 409 on 1 pay");
        header("pay", "token", "X-CSRF-Token"); flow("form", get("form", "token")); functions.put("form", new ProjectFunction("form", "form", "form", Map.of(), Map.of("token", ProjectFunction.Slot.variable("token")), ""));
        run("  - call: form\n  - repeat: '3'\n    do:\n      - call: pay\n        with: {token: '{{form.token}}'}\n        allow: '1'\n", "", ScenarioSetup.empty(), step -> step.equals("form") ? "200 {\"token\":\"t1\"}" : ++count > 1 ? "403" : "200");
        has(why(NO_ANSWER), "its X-CSRF-Token is the one an accepted request had sent as well"); // the server gave it, so it may be what was used up
    }

    @Test void anIdForTracingIsNoOneTimeValue() {
        String three = "  - repeat: '3'\n    do:\n      - call: pay\n        with: {n: '5'}\n        allow: '1'\n";
        for (String id : List.of("X-Correlation-Id", "Correlation-Id", "Trace-Id", "X-B3-TraceId", "traceparent", "X-Request-Id", "Request-Id")) {
            header("pay", "n", "X-N", id + ": s-1");
            run(three, "", ScenarioSetup.empty(), step -> ++count > 1 ? "409" : "200");
            String why = why(OK); has(why, "1 of 3 calls of pay was accepted");
            assertEquals(id.contains("Request-Id") ? 1 : 0, rows.getLast().reasons().stream().filter(reason -> reason.contains("carried the same " + id + " as an accepted request")).count(), id + ": " + why);
        }
        run(three.replace("allow: '1'", "allow: '3'"), "", ScenarioSetup.empty(), step -> ++count > 2 ? "409" : "200"); // it was taken twice, so it is no key
        assertFalse(rows.getLast().reasons().toString().contains("carried the same"), rows.toString());
    }

    @Test void aLimitBeforeTheClosingRunNamesTheCase() {
        header("pay", "id", "X-Id"); header("log", "id", "X-Id");
        String list = "  - vary: n\n    values: '0..3'\n    do:\n      - call: pay\n        with: {id: '{{n}}'}\n        allow: '0'\n", more = "      - call: log\n        with: {id: '{{n}}'}\n";
        Function<String, String> server = step -> step.equals("log") || "0".equals(asked.headerValue("X-Id")) ? "200" : "403";
        run(list, "", ScenarioSetup.empty().withLimits(4, 0), server);
        has(why(OK), "Not checked: whether “n = 0” is still accepted after it (Request limit reached)"); has(end.warnings().toString(), "3 refusals were not checked by running “n = 0” once more");
        assertFalse((rows + " " + end).contains("unchanged flow") || end.toString().contains("normal run"), rows + " " + end);
        run(list + more, "", ScenarioSetup.empty().withLimits(9, 0), server); // the limit is reached inside it: what it did again is no second finding
        assertEquals(1, rows.stream().filter(row -> row.verdict() == PROVEN).count(), rows.toString());
        has(why(NO_ANSWER, last("At the end: n = 0")), "What was found in it is said at “n = 0”"); has(why(OK, last("n = 3")), "whether “n = 0” is still accepted after it");
    }

    @Test void whatAnIfThenRuleRunsIsNamedBeforeTheRun() {
        flow("deep", post("d1")); flow("child", post("c1", run("200", "deep")), post("c2")); flow("pay", post("submit", run("403", "child")));
        run("  - call: pay\n" + REFUSED, "", ScenarioSetup.empty(), step -> "403");
        ScenarioFlows known = new ScenarioFlows(() -> flows, List::of, List::of);
        var estimate = new ScenarioPlanner(id -> Optional.ofNullable(functions.get(id)), known::resolve).estimate(Scenario.create("s", "S").withFunctions(List.of(new Scenario.Fn("pay", List.of(), List.of(), ""))).withRun(List.of(Scenario.Block.call("pay", null, Map.of()).withAllow("0"))),
                ScenarioSetup.empty().withFunctions(Map.of("pay", new ScenarioSetup.Passed("pay", Map.of()))));
        assertEquals(1, estimate.requests());
        assertEquals(List.of("pay may send more than is counted here: its If/Then rules can run child and deep, 3 more requests each time"), estimate.notes());
    }

    @Test void aFailedActionIsSaidEvenAfterARefusal() {
        flow("pay", post("submit", run("403", "gone")));
        run("  - call: pay\n" + REFUSED, "", ScenarioSetup.empty(), step -> "403");
        has(why(NO_ANSWER), "If/Then rule “on 403” on 1 submit did not work: Triggered flow not found (deleted). Choose another flow in that rule, or turn it off");
        flow("other", post("inner", run("200", "pay"))); flow("pay", post("submit", run("403", "other")));
        run("  - call: pay\n" + REFUSED, "", ScenarioSetup.empty(), step -> step.equals("inner") ? "200" : "403");
        has(why(CHECK), "cycle detected for 'pay'");
    }

    @Test void aStoppedFlowSendsNothingMoreInABurstOrAsTheOtherPerson() {
        java.util.function.UnaryOperator<FlowStep> of = step -> step.withRequestTemplate(new StoredRequestTemplate("POST", "https", "api.test", 443, "/" + step.id() + "?orderId=1234", List.of(), "")); // or there is no change to another person
        flow("pay", step("quote", "GET", on("202", STOP, Map.of())), of.apply(post("submit")), post("notify"));
        functions.put("pay", new ProjectFunction("pay", "pay", "pay", Map.of(), Map.of(), "submit"));
        Function<String, String> no = step -> step.equals("quote") ? "202" : "200";
        run("  - repeat: '2'\n    together: true\n    allow: '1'\n    do:\n      - call: pay\n", "", ScenarioSetup.empty(), no);
        assertEquals(List.of("quote 202", "quote 202"), wire);
        has(why(NO_ANSWER), "your If/Then rule “on 202” on 1 quote ended the flow there (it answered 202)");
        run("  - mutate: pay\n    changes: [other-person]\n", "", ScenarioSetup.empty().withPeople("", "bob"), no);
        assertEquals(List.of("quote 202"), wire);

        flow("pay", step("quote", "GET"), of.apply(post("submit", on("202", STOP, Map.of()))), post("notify"));
        run("  - repeat: '2'\n    together: true\n    allow: '1'\n    do:\n      - call: pay\n", "", ScenarioSetup.empty(), step -> step.equals("submit") ? "202" : "200");
        assertEquals(0, wire.stream().filter(line -> line.startsWith("notify")).count(), wire.toString());
        run("  - mutate: pay\n    changes: [other-person]\n", "", ScenarioSetup.empty().withPeople("", "bob"), step -> step.equals("submit") ? "202" : "200");
        assertEquals(0, wire.stream().filter(line -> line.startsWith("notify")).count(), wire.toString());
    }

    @Test void noRequestLeavesOnceALimitIsReachedWhoeverSendsIt() {
        flow("pay", post("submit", on("503", RETRY, Map.of("maxAttempts", "10"))));
        run("  - call: pay\n    allow: '1'\n", GAIN, ScenarioSetup.empty().withLimits(5, 0), step -> "503");
        assertEquals(List.of("me 200", "me 200", "submit 503", "submit 503", "submit 503"), wire); assertEquals(ScenarioRunner.End.REQUEST_LIMIT, end.end());
        has(why(NO_ANSWER), "The request limit was reached in the middle of this case, after 3 requests of it");
        run("  - call: pay\n    allow: '1'\n", GAIN, ScenarioSetup.empty().withMaxDeciding(2), step -> "503");
        assertEquals(List.of("me 200", "me 200", "submit 503", "submit 503"), wire); has(end.note(), "submit was sent 2 times, the most you allow");
        run("  - repeat: '2'\n    together: true\n    allow: '1'\n    do:\n      - call: pay\n", "", ScenarioSetup.empty().withMaxDeciding(3), step -> "503");
        assertEquals(3, wire.size(), wire.toString());

        flow("twice", post("c1"), post("c2")); flow("pay", post("submit", run("200", "twice")));
        run("  - call: pay\n" + REFUSED, "", ScenarioSetup.empty().withLimits(2, 0), step -> "200");
        assertEquals(List.of("submit 200", "c1 200"), wire);
        has(why(PROVEN), "1 submit was accepted (200), and it must be refused"); // what was proved before the limit stands
    }

    @Test void aRepeatDoesNotUseTheIdOfTheRoundBefore() {
        flow("create", get("make", "id")); functions.put("create", new ProjectFunction("create", "create", "create", Map.of(), Map.of("id", ProjectFunction.Slot.variable("id")), ""));
        flow("pay", post("submit").withRequestTemplate(new StoredRequestTemplate("POST", "https", "api.test", 443, "/submit", List.of("Content-Type: application/json"), "{\"order\":1}"))); functions.put("pay", new ProjectFunction("pay", "pay", "pay", Map.of("order", new ProjectFunction.Slot("submit", "REQUEST_JSON_PATH", "order")), Map.of(), ""));
        Scenario scenario = Scenario.create("s", "S").withFunctions(List.of(new Scenario.Fn("create", List.of(), List.of("id"), ""), new Scenario.Fn("pay", List.of("order"), List.of(), "")))
                .withRun(List.of(Scenario.Block.repeat("3", List.of(Scenario.Block.call("create", null, Map.of()), Scenario.Block.call("pay", null, Map.of("order", "{{create.id}}")).withAllow("3")))));
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of("create", new ScenarioSetup.Passed("create", Map.of()), "pay", new ScenarioSetup.Passed("pay", Map.of())));
        end = runner(step -> step.equals("make") ? ++count == 2 ? "200 {}" : "200 {\"id\":" + count + "}" : "200").run(scenario, setup, rows::add, ignored -> { });
        assertEquals(List.of("make 200", "submit 200", "make 200"), wire, end.toString());
        has(why(NO_ANSWER), "{{create.id}} has no value: create gave none in this round");
    }

    @Test void aStopRuleOfTheUserIsNoFailureOfTheRun() {
        flow("redeem", post("check", on("202", STOP, Map.of())), post("take"));
        run("  - vary: code\n    values: 1..15\n    do:\n      - call: redeem\n" + "        allow: '0'\n", "", ScenarioSetup.empty(), step -> "202");
        assertEquals(15, rows.size(), end.toString());
        has(why(NO_ANSWER), "2 take was not sent: your If/Then rule “on 202” on 1 check ended the flow there (it answered 202). If that answer means refused, right-click that request");
    }

    @Test void whatARepeatedStepStartsAgainIsNoProofAgainstTheServer() {
        flow("tip", post("tip")); flow("pay", post("submit", run("200", "tip")));
        run("  - mutate: pay\n    changes: [repeat]\n", "  - value:\n      - call: balance\n        get: money\n    measure: change\n    must: at-least\n    than: normal\n    when: accepted\n", ScenarioSetup.empty(), step -> {
            count++; // submit, tip; submit, tip, submit, tip: the second of two submits books nothing
            money -= step.equals("tip") ? 5 : count == 5 ? 0 : 10;
            return "200";
        });
        has(why(CHECK), "balance.money of me changed by -20 (normal run: -15). But 1 submit → tip was accepted more than once in this case, because the repeated step starts it, so it may have done that");
    }

    @Test void aFunctionCalledFromRepeaterSaysWhatItsInnerFlowsDid() {
        flow("payOld", post("old")); flow("pay", post("submit", run("403", "payOld")));
        has(runner(step -> step.equals("old") ? "200" : "403").tryFunction(functions.get("pay"), Map.of(), "").problem(), "1 submit was refused with 403, but 1 submit → old inside it was accepted (200)");
        flow("pay", post("submit", run("200", "payOld")));
        has(runner(step -> step.equals("old") ? "403" : "200").tryFunction(functions.get("pay"), Map.of(), "").problem(), "1 submit → old was refused with 403");
        flow("pay", post("submit", run("200", "gone")));
        has(runner(step -> "200").tryFunction(functions.get("pay"), Map.of(), "").problem(), "did not work: Triggered flow not found (deleted)");
        flow("pay", post("submit", on("202", RETRY, Map.of("maxAttempts", "3"))));
        assertEquals("", runner(step -> ++count == 1 ? "202" : "409").tryFunction(functions.get("pay"), Map.of(), "").problem());
    }

    /** "owner is not alice" was true when no owner could be read, so a refund went out on a guess. */
    @Test void anIfThenRuleAboutAValueThatIsNotThereGivesNoVerdict() {
        StepConditionActionRule refund = new StepConditionActionRule("r", "foreign order", true, ConditionMatchPolicy.ALL, List.of(new StepCondition("c", "c", true, StepConditionSource.RESPONSE_JSON_PATH, "owner", StepConditionOperator.NOT_EQUALS, ConditionValueSource.STATIC, "alice", false, false)),
                List.of(new StepAction("a", "a", true, TRIGGER, Map.of("flowId", "refund"))));
        flow("refund", post("refund")); flow("pay", post("submit", refund));
        run("  - call: pay\n", GAIN, ScenarioSetup.empty(), step -> "200 {}");
        has(why(NO_ANSWER), "Nobody can tell whether If/Then rule 'foreign order' of step 'submit' applies: owner has no value");
        assertFalse(wire.toString().contains("refund"), wire.toString());
        has(runner(step -> "200 {}").tryFunction(functions.get("pay"), Map.of(), "").problem(), "owner has no value");
        wire.clear();
        assertEquals("", runner(step -> step.equals("refund") ? "200" : "200 {\"owner\":\"bob\"}").tryFunction(functions.get("pay"), Map.of(), "").problem());
        assertEquals(List.of("submit 200", "refund 200"), wire);
    }
}
