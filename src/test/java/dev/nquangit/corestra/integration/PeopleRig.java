package dev.nquangit.corestra.integration;

import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import dev.nquangit.corestra.access.repository.InMemoryAccessRepository;
import dev.nquangit.corestra.auth.*;
import dev.nquangit.corestra.auth.runtime.*;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.*;
import dev.nquangit.corestra.flow.execution.*;
import dev.nquangit.corestra.flow.rule.*;
import dev.nquangit.corestra.http.extract.ExtractionService;
import dev.nquangit.corestra.http.inject.InjectionService;
import dev.nquangit.corestra.manual.*;
import dev.nquangit.corestra.persistence.HttpSendMode;
import dev.nquangit.corestra.session.*;

import java.time.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/** A maker, a checker and one provider, wired as in Burp: Flowise and Manual runs against a server the test writes. */
final class PeopleRig implements AutoCloseable {
    final CorestraLog log = new CorestraLog();
    final InMemoryAccessRepository access = new InMemoryAccessRepository();
    final SessionProfileRepository profiles = new SessionProfileRepository();
    final ExtractionService extraction = new ExtractionService();
    final InjectionService injection = new InjectionService();
    final List<HttpRequest> sent = new ArrayList<>();
    final SessionManager manager;
    final FlowEngine flowise;
    /** Flows a "Trigger flow" action can start, by id. */
    final Map<String, FlowDefinition> others = new HashMap<>();
    Function<HttpRequest, HttpResponse> server = request -> ManualTestMessages.response("{}");
    private final MontoyaObjectFactory previous = ObjectFactoryLocator.FACTORY;
    private final HttpClient target = new HttpClient() {
        @Override public HttpResponse send(HttpRequest request) { return send(request, null); }
        @Override public HttpResponse send(HttpRequest request, HttpSendMode mode) {
            TransportOptions.recordSent(request); sent.add(request); return server.apply(request);
        }
    };

    PeopleRig() {
        ObjectFactoryLocator.FACTORY = ManualTestMessages.factory();
        CorestraLog.install(log);
        profiles.saveProfile(SessionProfile.general().withEnabled(false));
        AuthManager auth = new AuthManager(access, (flowId, actor, provider, env, purpose, mode) -> { throw new AssertionError("must not log in"); },
                new AuthRuleEvaluator(), Clock.systemUTC());
        manager = new SessionManager(profiles, List::of, new FlowEngine(extraction, injection, request -> { throw new AssertionError("must not log in"); }),
                extraction, Clock.systemUTC(), access, auth, new AuthInjectionRuleRenderer());
        flowise = new FlowEngine(extraction, injection, new SessionAwareHttpClient(target, () -> manager, injection), id -> Optional.ofNullable(others.get(id)), millis -> { });
        provider(AuthInjectionLocation.COOKIE, "sid", "{{auth.sid}}");
        person("maker"); person("checker");
    }

    void provider(AuthInjectionLocation where, String at, String value) {
        access.saveAuthProvider(new AuthProvider("bank", "Bank", "", true, "login", "", "",
                List.of(new AuthInjectionRule("r", "Session", true, where, at, value, AuthInjectionMode.OVERRIDE)), List.of(), List.of(), null, null));
    }

    /** An Auth Profile with a session of its own and the Session profile Corestra generates for it. */
    String person(String who) {
        access.saveAuthProfile(new AuthProfile(who, who, "user", "bank", Map.of(),
                new AuthState(Map.of("sid", who + "-sid"), Map.of(), Map.of(), Long.MAX_VALUE, 1), true));
        return manager.createLinkedProfile(who, who, true).orElseThrow().id();
    }

    String session(String who) { return manager.linkedProfileOf(who).orElseThrow().id(); }

    static FlowStep step(String name, String method, String path, List<String> headers, List<ExtractRule> gives, InjectRule... puts) {
        return new FlowStep(name, name, true, "", new StoredRequestTemplate(method, "https", "bank.test", 443, path, headers,
                method.equals("GET") ? "" : "{}"), gives, List.of(puts), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
    }
    static ExtractRule gives(String name) {
        return new ExtractRule(name, name, true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.JSON_PATH, name, name, List.of());
    }
    static InjectRule put(InjectRule.Target where, String at, InjectRule.ValueSourceType from, String value) {
        boolean variable = from == InjectRule.ValueSourceType.VARIABLE;
        return new InjectRule(where + at, at.isEmpty() ? where.name() : at, true, where, at, from, variable ? value : "", variable ? "" : value, InjectRule.WriteStrategy.OVERWRITE);
    }
    static InjectRule as(String who) { return put(InjectRule.Target.REQUEST_HEADER, SessionManager.ACTOR_HEADER, InjectRule.ValueSourceType.STATIC, who); }
    static final InjectRule ID = put(InjectRule.Target.REQUEST_QUERY_PARAMETER, "id", InjectRule.ValueSourceType.VARIABLE, "id");
    static FlowDefinition flow(FlowStep... steps) { return new FlowDefinition("flow", "Flow", "", true, List.of(steps), null, null, null); }

    /** As the toolbar of Flowise starts a run. */
    ExecutionResult flowise(FlowDefinition flow, Map<String, String> variables, boolean strict) {
        Map<String, String> metadata = new HashMap<>(Map.of(OrganizerLog.AREA, OrganizerLog.FLOWISE));
        if (strict) metadata.put(FlowInputValidator.REQUIRE_INPUTS, "true");
        return flowise.execute(flow, new ExecutionContext("run", flow.id(), metadata, variables, "", Map.of(), 1, 0));
    }
    ExecutionResult flowise(FlowDefinition flow) { return flowise(flow, Map.of(), false); }

    ExecutionResult manual(FlowDefinition flow, ManualRunOptions options) { return manual(flow, options, SessionSelectionConfig.disabled()); }

    /** @param asked the project's "Send with session"; its question is answered with the maker */
    ExecutionResult manual(FlowDefinition flow, ManualRunOptions options, SessionSelectionConfig asked) {
        var transport = manualTransport(asked);
        return new ManualTestRunner(new FlowEngine(extraction, injection, transport), transport).run(flow, 0, flow.steps().size() - 1, false,
                Map.of(), ManualTestRunner.State.empty(), options, new AtomicBoolean()).result();
    }
    ManualSessionHttpClient manualTransport() { return manualTransport(SessionSelectionConfig.disabled()); }
    private ManualSessionHttpClient manualTransport(SessionSelectionConfig asked) {
        return new ManualSessionHttpClient(target, manager, new SessionSelectionService(manager, () -> asked,
                (context, choices, timeout) -> choices.stream().map(choice -> choice.profileId()).filter(session("maker")::equals).findFirst()), injection);
    }
    static ManualRunOptions options(ManualRunOptions.Mode mode, String profileId) { return new ManualRunOptions(mode, profileId, "REPEATER", List.of()); }

    List<String> paths() { return sent.stream().map(request -> request.method() + " " + request.path()).toList(); }
    List<String> warnings() {
        return log.snapshot().stream().filter(entry -> entry.level() == CorestraLog.Level.WARN).map(CorestraLog.Entry::message).toList();
    }

    List<String> infos() {
        return log.snapshot().stream().filter(entry -> entry.level() == CorestraLog.Level.INFO).map(CorestraLog.Entry::message).toList();
    }

    @Override public void close() {
        CorestraLog.install(null);
        ObjectFactoryLocator.FACTORY = previous;
    }
}
