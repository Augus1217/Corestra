package dev.nquangit.corestra.auth.runtime;

import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.http.cookie.CookieJar;
import dev.nquangit.corestra.flow.execution.FlowCookies;
import dev.nquangit.corestra.auth.AuthProfile;
import dev.nquangit.corestra.auth.AuthProvider;
import dev.nquangit.corestra.variable.RenderMode;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.execution.ExecutionContext;
import dev.nquangit.corestra.flow.execution.ExecutionResult;
import dev.nquangit.corestra.flow.execution.FlowEngine;
import dev.nquangit.corestra.flow.execution.FlowInputValidator;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import dev.nquangit.corestra.persistence.FlowRepository;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Executes configured AuthProvider flows through the existing FlowEngine.
 */
public final class AuthFlowExecutor implements AuthFlowRunner {
    private final FlowRepository flowRepository;
    private final FlowEngine flowEngine;
    private final Clock clock;

    /**
     * Creates an auth flow executor.
     *
     * @param flowRepository repository used to look up flow definitions
     * @param flowEngine flow engine used to execute definitions
     * @param clock clock used for execution context timestamps
     */
    public AuthFlowExecutor(FlowRepository flowRepository, FlowEngine flowEngine, Clock clock) {
        this.flowRepository = Objects.requireNonNull(flowRepository, "flowRepository");
        this.flowEngine = Objects.requireNonNull(flowEngine, "flowEngine");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Runs an auth flow by id.
     *
     * @param flowId flow id to run
     * @param profile auth profile
     * @param provider auth provider
     * @param env environment variables
     * @param purpose flow purpose
     * @param renderMode render mode requested by the caller
     * @return auth flow run result
     */
    @Override
    public AuthFlowRunResult runAuthFlow(
            String flowId,
            AuthProfile profile,
            AuthProvider provider,
            Map<String, String> env,
            AuthFlowPurpose purpose,
            RenderMode renderMode) {
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(purpose, "purpose");
        if (flowId == null || flowId.isBlank()) {
            return AuthFlowRunResult.notExecuted("No " + purposeName(purpose) + " flow configured");
        }

        Optional<FlowDefinition> flow = flowRepository.loadAll().stream()
                .filter(candidate -> candidate.id().equals(flowId.strip()))
                .findFirst();
        if (flow.isEmpty()) {
            return AuthFlowRunResult.notExecuted("Auth flow not found (deleted)");
        }
        if (!flow.get().enabled()) {
            return AuthFlowRunResult.notExecuted("Auth flow is disabled: " + flow.get().name());
        }

        try {
            // VALIDATE/KEEP_ALIVE run inside the current session: its values stay usable when a step returns no new one.
            Set<String> replaced = purpose == AuthFlowPurpose.LOGIN || purpose == AuthFlowPurpose.REFRESH
                    ? FlowInputValidator.producedBeforeUse(flow.get(), "auth") : Set.of();
            Map<String, String> variables = initialVariables(profile, env, replaced);
            List<String> missing = FlowInputValidator.missingExternalVariables(flow.get(), variables, "auth");
            if (!missing.isEmpty()) {
                return AuthFlowRunResult.notExecuted("Auth " + purposeName(purpose)
                        + " flow cannot run: missing required injection variables: " + String.join(", ", missing));
            }
            ExecutionContext context = new ExecutionContext(
                    "auth-" + purpose.name().toLowerCase(Locale.ROOT) + "-" + UUID.randomUUID(),
                    flow.get().id(),
                    metadata(profile, provider, purpose),
                    variables,
                    "",
                    Map.of(),
                    clock.millis(),
                    0L);
            if (!provider.keepsCookies()) return toRunResult(flowEngine.execute(flow.get(), context), variables);
            CookieJar held = CookieJar.parse(profile.state().variables().get(CookieJar.KEY));
            FlowCookies cookies = new FlowCookies(flow.get(), purpose == AuthFlowPurpose.LOGIN ? CookieJar.EMPTY : held, clock,
                    (running, step) -> TargetAuthFailureDetector.sendsCredentials(running, step, profile.credentials().keySet()));
            ExecutionResult result = cookies.during(() -> flowEngine.execute(flow.get(), context));
            AuthFlowRunResult run = toRunResult(result, variables);
            LinkedHashMap<String, String> outputs = new LinkedHashMap<>(run.extractedVariables());
            outputs.put(CookieJar.KEY, cookies.jar().hasCookies(clock.millis()) ? cookies.jar().text() : "");
            // The provider's own success rules decide alone, and a keep-alive counts only when one of its rules says so.
            boolean judged = run.success() && purpose != AuthFlowPurpose.KEEP_ALIVE && provider.successRules().stream().noneMatch(rule -> rule.enabled());
            String refusal = !run.success() ? null : purpose != AuthFlowPurpose.LOGIN && cookies.jar().lostSession(held, clock.millis())
                    ? "The target deleted the session cookies: the session is over" : judged ? cookies.refusal() : null;
            String doubt = judged && refusal == null && purpose == AuthFlowPurpose.LOGIN && cookies.jar().hasCookies(clock.millis()) ? cookies.doubt() : null;
            if (doubt != null) {
                CorestraLog.warn(CorestraLog.Area.AUTH, provider.name(), "The login of '" + provider.name() + "' " + doubt + ":"
                        + " Corestra cannot tell whether it worked. Add a success rule to the Auth Provider", CorestraLog.details("User", profile.name(), "Flow", flow.get().name()));
            }
            return AuthFlowRunResult.executed(run.success() && refusal == null, refusal == null ? run.reason() : refusal,
                    run.finalStatusCode(), outputs, run.finalResponseRaw(), run.warnings());
        } catch (RuntimeException exception) {
            return AuthFlowRunResult.executed(
                    false,
                    "Auth flow failed: " + exception.getMessage(),
                    0,
                    Map.of(),
                    "",
                    List.of());
        }
    }

    @Override
    public Optional<FlowDefinition> flow(String flowId) {
        return flowRepository.loadAll().stream().filter(flow -> flow.id().equals(flowId)).findFirst();
    }

    private AuthFlowRunResult toRunResult(ExecutionResult result, Map<String, String> inputs) {
        LinkedHashMap<String, String> extracted = new LinkedHashMap<>();
        // Triggered child flows keep no step records in the parent result; their outputs only live in the
        // final context. Anything there that is new or changed versus the inputs was produced by an extractor.
        result.finalContext().ifPresent(context -> context.variables().forEach((key, value) -> {
            if (!Objects.equals(inputs.get(key), value)) extracted.put(key, value);
        }));
        int statusCode = 0;
        String finalResponse = "";
        for (StepExecutionRecord record : result.stepRecords()) {
            extracted.putAll(record.extractedVariables());
            statusCode = record.responseStatusCode();
            finalResponse = record.receivedResponse();
        }
        String reason = result.success()
                ? "Auth flow executed successfully"
                : Objects.requireNonNullElse(result.failureMessage(), "Auth flow failed");
        return AuthFlowRunResult.executed(
                result.success(),
                reason,
                statusCode,
                extracted,
                finalResponse,
                warnings(result));
    }

    private List<String> warnings(ExecutionResult result) {
        return result.stepRecords().stream()
                .filter(record -> !record.success())
                .map(record -> "Step '" + stepLabel(result.flowId(), record.stepId()) + "' failed: " + record.errorMessage())
                .toList();
    }

    private String stepLabel(String flowId, String stepId) {
        return flowRepository.loadAll().stream().filter(flow -> flow.id().equals(flowId)).findFirst()
                .map(flow -> flow.stepLabel(stepId)).orElse("(deleted)");
    }

    private Map<String, String> metadata(AuthProfile profile, AuthProvider provider, AuthFlowPurpose purpose) {
        return Map.of(
                "authProfileId", profile.id(),
                "authProviderId", provider.id(),
                "authFlowPurpose", purpose.name(),
                FlowInputValidator.REQUIRE_INPUTS, "true",
                FlowInputValidator.OUTPUT_SCOPE, "auth");
    }

    private Map<String, String> initialVariables(AuthProfile profile, Map<String, String> env, Set<String> replaced) {
        LinkedHashMap<String, String> state = new LinkedHashMap<>(profile.state().variables());
        state.keySet().removeIf(key -> replaced.contains("auth." + key.strip()));
        LinkedHashMap<String, String> variables = new LinkedHashMap<>();
        addFlatAndPrefixed(variables, "", env);
        addFlatAndPrefixed(variables, "env.", env);
        addFlatAndPrefixed(variables, "", profile.credentials());
        addFlatAndPrefixed(variables, "credentials.", profile.credentials());
        addFlatAndPrefixed(variables, "", state);
        addFlatAndPrefixed(variables, "auth.", state);
        addFlatAndPrefixed(variables, "auth.header.", profile.state().headers());
        addFlatAndPrefixed(variables, "auth.cookie.", profile.state().cookies());
        variables.put("authProfileId", profile.id());
        variables.put("authProviderId", profile.providerId());
        return Map.copyOf(variables);
    }

    private void addFlatAndPrefixed(Map<String, String> target, String prefix, Map<String, String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        values.forEach((key, value) -> {
            if (key != null && !key.isBlank()) {
                target.put(prefix + key.strip(), Objects.requireNonNullElse(value, ""));
            }
        });
    }

    private static String purposeName(AuthFlowPurpose purpose) {
        return purpose.name().toLowerCase(Locale.ROOT);
    }
}
