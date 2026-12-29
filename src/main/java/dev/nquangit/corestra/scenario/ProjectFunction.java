package dev.nquangit.corestra.scenario;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A Flowise flow used like a function: defined once per project, reused by every scenario.
 *
 * @param params  parameter name → where its value goes in the flow
 * @param returns result name → where it is read
 * @param decides id of the step whose answer says whether a call was accepted; blank = the last step that changes something
 */
public record ProjectFunction(String id, String name, String flowId, Map<String, Slot> params, Map<String, Slot> returns,
                              @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY) String decides) {
    public ProjectFunction(String id, String name, String flowId, Map<String, Slot> params, Map<String, Slot> returns) { this(id, name, flowId, params, returns, ""); }
    public ProjectFunction withDecides(String stepId) { return new ProjectFunction(id, name, flowId, params, returns, stepId); }
    public ProjectFunction {
        decides = decides == null ? "" : decides;
        params = params == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(params));
        returns = returns == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(returns));
    }

    /**
     * A place in the flow. {@code stepId} blank = the flow variable named {@code selector} (set before the run, or read after
     * it); else {@code kind} is an {@code InjectRule.Target} name (params) or {@code ExtractRule.ExtractorType} name (returns)
     * and {@code selector} its selector in that step.
     */
    public record Slot(String stepId, String kind, String selector) {
        public Slot { stepId = stepId == null ? "" : stepId; kind = kind == null ? "" : kind; selector = selector == null ? "" : selector; }
        public static Slot variable(String name) { return new Slot("", "", name); }
        @com.fasterxml.jackson.annotation.JsonIgnore public boolean isVariable() { return stepId.isEmpty(); }
    }
}
