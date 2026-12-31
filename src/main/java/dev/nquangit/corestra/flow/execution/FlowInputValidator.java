package dev.nquangit.corestra.flow.execution;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.control.StepActionType;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.transform.ProfileValues;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Checks required injection inputs before protected flows and their individual steps can send requests. */
public final class FlowInputValidator {
    /** Execution metadata enabling mandatory injection inputs. */
    public static final String REQUIRE_INPUTS = "requireResolvedInjectionVariables";
    /** Execution metadata declaring aliases for unscoped extraction outputs. */
    public static final String OUTPUT_SCOPE = "extractedVariableScope";
    /** Terminal input errors cannot be bypassed by a step's continue or action policy. */
    public static final String FAILURE_PREFIX = "Required injection failed: ";
    private static final Set<String> OTHER_SCOPES = Set.of("env", "credentials", "data", "scenario", "runtime", "legacy");

    private FlowInputValidator() { }

    /**
     * Finds missing or blank external inputs, honoring step order and enabled extractors.
     * Declared outputs may satisfy later steps; actual values are checked again during execution.
     * Static analysis stops at a trigger action, whose nested flow may supply further inputs.
     *
     * @param flow flow to validate
     * @param variables caller's actor-specific inputs
     * @param outputScope optional namespace for unscoped extraction outputs
     * @return distinct missing input keys in declaration order
     */
    public static List<String> missingExternalVariables(FlowDefinition flow, Map<String, String> variables, String outputScope) {
        LinkedHashSet<String> available = new LinkedHashSet<>();
        dev.nquangit.corestra.flow.FlowStepEffective.withDefaults(flow, variables)
                .forEach((key, value) -> { if (value != null && !value.isBlank()) available.add(key); });
        LinkedHashSet<String> missing = new LinkedHashSet<>();
        for (FlowStep step : dev.nquangit.corestra.flow.FlowStepEffective.materialize(flow).steps()) {
            if (!step.enabled()) continue;
            for (String key : referencedKeys(step)) {
                if (!available.contains(key)) missing.add(key);
            }
            for (ExtractRule rule : step.extractRules()) {
                if (rule.enabled()) {
                    available.addAll(scopedOutputs(Map.of(rule.targetVariableName(), "produced"), outputScope).keySet());
                }
            }
            if (triggersFlow(step)) break;
        }
        return List.copyOf(missing);
    }

    /**
     * Outputs (all aliases) the flow extracts before any step reads them: an older value under the same name must not
     * stand in when that extractor fails. Steps with preconditions may be skipped, so they promise nothing; analysis
     * stops at a trigger action as in {@link #missingExternalVariables}.
     */
    public static Set<String> producedBeforeUse(FlowDefinition flow, String outputScope) {
        LinkedHashSet<String> read = new LinkedHashSet<>();
        LinkedHashSet<String> produced = new LinkedHashSet<>();
        for (FlowStep step : dev.nquangit.corestra.flow.FlowStepEffective.materialize(flow).steps()) {
            if (!step.enabled()) continue;
            referencedKeys(step).forEach(key -> read.addAll(scopedOutputs(Map.of(key, "read"), outputScope).keySet()));
            if (step.preconditions().isEmpty()) {
                step.extractRules().stream().filter(ExtractRule::enabled).forEach(rule ->
                        scopedOutputs(Map.of(rule.targetVariableName(), "produced"), outputScope).keySet().stream()
                                .filter(key -> !read.contains(key)).forEach(produced::add));
            }
            if (triggersFlow(step)) break;
        }
        return produced;
    }

    private static boolean triggersFlow(FlowStep step) {
        return step.conditionActionRules().stream().filter(rule -> rule.enabled()).flatMap(rule -> rule.actions().stream())
                .anyMatch(action -> action.enabled() && action.type() == StepActionType.TRIGGER_FLOW);
    }

    /** Returns missing or blank keys required by enabled injection rules of the current step. */
    public static List<String> missingStepVariables(FlowStep step, Map<String, String> variables) {
        return referencedKeys(step).stream()
                .filter(key -> variables.get(key) == null || variables.get(key).isBlank()).toList();
    }

    /**
     * Adds flat and scoped aliases for outputs, leaving other explicitly scoped values intact.
     *
     * @param outputs actual extraction values
     * @param scope optional output namespace
     * @return output values with aliases, so later steps can read either token or auth.token
     */
    public static Map<String, String> scopedOutputs(Map<String, String> outputs, String scope) {
        if (scope == null || scope.isBlank()) return outputs;
        LinkedHashMap<String, String> aliased = new LinkedHashMap<>();
        outputs.forEach((key, value) -> {
            aliased.put(key, value);
            if (key.startsWith(scope + ".")) {
                aliased.put(key.substring(scope.length() + 1), value);
            } else if (OTHER_SCOPES.stream().noneMatch(other -> key.startsWith(other + "."))) {
                aliased.put(scope + "." + key, value);
            }
        });
        return aliased;
    }

    /**
     * Why a step of a Flowise or Manual run that changes something must stay unsent: an earlier step of this run was to set a
     * value it uses and did not, and nothing else gives one, so the captured value (somebody else's record) would go out.
     *
     * @param step the step with the flow settings merged in
     * @param ran what this run has sent so far, steps of triggered flows included, without what a retry starts again
     * @return the reason to show, or null when the step may be sent
     */
    static String notGiven(FlowDefinition flow, FlowStep step, ExecutionContext context, List<Ran> ran) {
        String area = context.metadata().get(OrganizerLog.AREA);
        if (area == null || ran.isEmpty() || !changesSomething(step) || step.id().equals(context.metadata().get(StepExecutor.RENDER_ONLY_STEP))
                || step.id().equals(context.metadata().get(StepExecutor.REQUEST_OVERRIDE_STEP))) return null;
        boolean manual = OrganizerLog.MANUAL.equals(area);
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        if (manual) keys.addAll(dev.nquangit.corestra.flow.ManualRequestTemplate.variableKeys(step.requestTemplate()));
        if (!manual || step.manualInjectRulesEnabled()) for (InjectRule rule : step.injectRules()) if (rule.enabled() && replacesCaptured(rule, step.requestTemplate())) {
            keys.addAll(rule.referencedVariableKeys());
            for (String transform : rule.transformChain()) {
                try { keys.addAll(dev.nquangit.corestra.flow.rule.InjectValueTemplate.variableKeys(transform)); }
                catch (IllegalArgumentException malformed) { /* the rule itself reports it when it is applied */ }
            }
        }
        keys.removeIf(key -> context.variables().get(key) != null);
        if (keys.isEmpty()) return null;
        for (int i = ran.size() - 1; i >= 0; i--) {
            StepExecutionRecord record = ran.get(i).record();
            FlowDefinition of = ran.get(i).flow();
            boolean here = of.id().equals(flow.id());
            FlowStep giver = of.steps().stream().takeWhile(other -> !here || !other.id().equals(step.id())).filter(other -> other.id().equals(record.stepId())).findFirst().orElse(null);
            if (giver == null) continue;
            String key = dev.nquangit.corestra.flow.FlowStepEffective.of(of, giver).extractRules().stream().filter(ExtractRule::enabled)
                    .map(ExtractRule::targetVariableName).filter(keys::contains).findFirst().orElse(null);
            if (key == null) continue;
            String from = of.stepLabel(giver) + (here ? "" : " of '" + of.name() + "'"), how = record.responseStatusCode() > 0 ? "it answered " + record.responseStatusCode()
                    : record.renderedRequest().isEmpty() ? "it was not sent" : "it got no answer";
            return flow.stepLabel(step.id()) + " was not sent: " + from + " gave no " + key + " (" + how + ")"
                    + (manual ? ". Fix " + from + ", or give " + key + " a value in Variables"
                    : ", and the captured " + key + " could be somebody else's. Fix " + from + ", or give " + key + " a default value in Flow settings");
        }
        return null;
    }

    /** A step this run has executed and the flow it belongs to. */
    record Ran(FlowDefinition flow, StepExecutionRecord record) { }

    /** Whether {@code rule} would have replaced a value the request was captured with, which goes out when the rule has none. */
    private static boolean replacesCaptured(InjectRule rule, dev.nquangit.corestra.flow.StoredRequestTemplate request) {
        boolean sign = rule.target() == InjectRule.Target.REQUEST_AWS_SIGV4;
        if (!sign && rule.writeStrategy() != InjectRule.WriteStrategy.OVERWRITE) return false;
        String at = sign ? "Authorization" : java.util.Objects.requireNonNullElse(rule.targetSelector(), "").strip(), body = request.body();
        int query = request.pathAndQuery().indexOf('?');
        return switch (rule.target()) {
            case REQUEST_HEADER, REQUEST_AWS_SIGV4 -> request.headerLines().stream().map(line -> line.split(":", 2))
                    .anyMatch(header -> header.length == 2 && header[0].strip().equalsIgnoreCase(at) && !header[1].isBlank());
            case REQUEST_COOKIE -> !dev.nquangit.corestra.http.cookie.CookieJar.pairs(request.headerLines()).getOrDefault(at, "").isBlank();
            case REQUEST_QUERY_PARAMETER -> query >= 0 && holds(request.pathAndQuery().substring(query + 1), at);
            case REQUEST_FORM_FIELD -> holds(body, at);
            case REQUEST_PATH_PART -> dev.nquangit.corestra.http.inject.PathPart.span(request.pathAndQuery(), at) != null;
            case REQUEST_JSON_PATH -> dev.nquangit.corestra.http.json.JsonPathSelector.bodyValues(body, at).stream().anyMatch(value -> !value.isBlank());
            case REQUEST_REGEX_REPLACEMENT -> matches(rule.targetSelector(), body);
            case REQUEST_FULL_REGEX_REPLACEMENT -> matches(rule.targetSelector(), request.method() + " " + request.pathAndQuery() + " " + request.httpVersion() + "\r\n"
                    + String.join("\r\n", request.headerLines()) + "\r\n\r\n" + body);
            case REQUEST_RAW_BODY_REPLACE -> !body.isBlank();
            default -> false;
        };
    }

    private static boolean holds(String pairs, String name) {
        for (String pair : pairs.split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts.length == 2 && !parts[1].isBlank() && name.equals(decoded(parts[0]))) return true;
        }
        return false;
    }

    private static String decoded(String name) {
        try { return java.net.URLDecoder.decode(name, java.nio.charset.StandardCharsets.UTF_8); } catch (IllegalArgumentException raw) { return name; }
    }

    private static boolean matches(String regex, String text) {
        try { return dev.nquangit.corestra.http.Regexes.compile(regex, 0).matcher(dev.nquangit.corestra.http.Regexes.bounded(text)).find(); }
        catch (java.util.regex.PatternSyntaxException | dev.nquangit.corestra.http.Regexes.Timeout unusable) { return false; } // the rule itself reports it
    }

    /** By method; a GraphQL query sent with POST only reads. */
    private static boolean changesSomething(FlowStep step) {
        var request = step.requestTemplate();
        String method = request.method().strip().toUpperCase(java.util.Locale.ROOT);
        if (Set.of("GET", "HEAD", "OPTIONS").contains(method)) return false;
        String type = request.headerLines().stream().filter(line -> line.regionMatches(true, 0, "Content-Type:", 0, 13)).map(line -> line.substring(13).strip()).findFirst().orElse("");
        var operations = dev.nquangit.corestra.http.graphql.GraphQl.parseRequest(method, request.pathAndQuery(), type, request.body());
        return operations.isEmpty() || operations.stream().anyMatch(operation -> operation.type().isEmpty() || operation.type().equals("mutation"));
    }

    private static Set<String> referencedKeys(FlowStep step) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        for (InjectRule rule : step.injectRules()) {
            if (rule.enabled()) keys.addAll(rule.referencedVariableKeys());
        }
        if (step.targetRule() != null && step.targetRule().enabled()) step.targetRule().variableKeys().stream()
                .filter(key -> !ProfileValues.isProfileKey(key)).forEach(keys::add);
        return keys;
    }

    /** The {@code profile.*} keys the step's enabled rules read, plus those of its request when it is a Manual template. */
    public static Set<String> profileKeys(FlowStep step, boolean manualTemplate) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        step.injectRules().stream().filter(InjectRule::enabled).forEach(rule -> keys.addAll(rule.profileVariableKeys()));
        if (manualTemplate) {
            keys.addAll(ProfileValues.keysIn(step.requestTemplate().pathAndQuery()));
            step.requestTemplate().headerLines().forEach(line -> keys.addAll(ProfileValues.keysIn(line)));
            keys.addAll(ProfileValues.keysIn(step.requestTemplate().body()));
        } else if (step.targetRule() != null && step.targetRule().enabled()) {
            step.targetRule().variableKeys().stream().filter(ProfileValues::isProfileKey).forEach(keys::add);
        }
        return keys;
    }
}
