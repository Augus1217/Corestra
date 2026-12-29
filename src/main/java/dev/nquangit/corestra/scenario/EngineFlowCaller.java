package dev.nquangit.corestra.scenario;

import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.ManualRequestTemplate;
import dev.nquangit.corestra.flow.execution.ExecutionContext;
import dev.nquangit.corestra.flow.execution.FlowEngine;
import dev.nquangit.corestra.flow.execution.FlowInputValidator;
import dev.nquangit.corestra.integration.HttpClient;
import dev.nquangit.corestra.manual.ManualRequestCodec;
import dev.nquangit.corestra.manual.ManualRunOptions;
import dev.nquangit.corestra.manual.ManualSessionHttpClient;
import dev.nquangit.corestra.session.SessionBindingException;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Predicate;

/** Production scenario caller backed by the Flowise engine and Manual Testing session boundary. */
public final class EngineFlowCaller implements FlowCaller {
    private final FlowEngine engine;
    private final ManualSessionHttpClient transport;
    private final Predicate<String> manual;
    private final Function<String, String> renew;

    /** @param manual whether the flow with this id comes from Manual Testing, so {@code {{name}}} in its requests is filled in */
    public EngineFlowCaller(FlowEngine engine, ManualSessionHttpClient transport, Predicate<String> manual) {
        this(engine, transport, manual, id -> "it cannot sign in by itself");
    }

    /** @param renew signs a Session profile in again: blank = done, else why it could not */
    public EngineFlowCaller(FlowEngine engine, ManualSessionHttpClient transport, Predicate<String> manual, Function<String, String> renew) {
        this.renew = Objects.requireNonNull(renew);
        this.manual = Objects.requireNonNull(manual);
        this.engine = Objects.requireNonNull(engine); this.transport = Objects.requireNonNull(transport);
    }

    /**
     * The transport to put under the session boundary, so that calls “at the same time” leave as one batch.
     *
     * @param obstacle why this many requests cannot be sent as one batch right now; blank = they can
     * @param sendAll  sends all requests together; answers in the same order, null where none came
     */
    public static HttpClient together(HttpClient delegate, IntFunction<String> obstacle, Function<List<HttpRequest>, List<HttpResponse>> sendAll) {
        return new AtOnce.Client(delegate, obstacle, sendAll);
    }

    /** scheme://host:port, or blank when the host is not a plain one (filled in by a target rule at send time). */
    static String origin(dev.nquangit.corestra.flow.StoredRequestTemplate template) {
        try { return ManualRequestCodec.origin(template); } catch (IllegalArgumentException templated) { return ""; }
    }

    @Override public String renew(String sessionProfileId) { return renew.apply(sessionProfileId); }

    @Override public Called call(FlowDefinition flow, String sessionProfileId, Map<String, String> variables) {
        String profile = Objects.requireNonNullElse(sessionProfileId, "");
        ManualRunOptions.Mode mode = profile.isBlank() ? ManualRunOptions.Mode.NONE : ManualRunOptions.Mode.FIXED;
        List<String> origins = flow.steps().stream().map(step -> origin(step.requestTemplate())).filter(origin -> !origin.isEmpty()).distinct().toList();
        var options = new ManualRunOptions(mode, profile, "REPEATER", origins, !profile.isBlank()); // blank = as captured
        String runId = UUID.randomUUID().toString();
        var context = ExecutionContext.start(runId, flow.id(), Map.of(FlowInputValidator.REQUIRE_INPUTS, "true",
                ManualRequestTemplate.ENABLED, String.valueOf(manual.test(flow.id()))), System.currentTimeMillis());
        for (var entry : Objects.requireNonNullElse(variables, Map.<String, String>of()).entrySet()) context = context.withVariable(entry.getKey(), entry.getValue());
        try (var ignored = transport.begin(runId, options, Map.of(), new AtomicBoolean(false))) {
            var result = engine.execute(flow, context);
            Map<String, String> output = result.finalContext().orElse(context).variables();
            return new Called(result.stepRecords(), output, result.success() ? "" : Objects.requireNonNullElse(result.failureMessage(), "Flow stopped"));
        } catch (SessionBindingException refused) {
            return new Called(List.of(), variables == null ? Map.of() : Map.copyOf(variables), Objects.requireNonNullElse(refused.getMessage(), "Session could not be used"));
        }
    }
}
