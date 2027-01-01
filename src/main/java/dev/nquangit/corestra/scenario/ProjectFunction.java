package dev.nquangit.corestra.scenario;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A flow, some steps of it that follow each other, or calls of other functions ({@link FunctionSteps}), used like a function: defined once per project, reused by every scenario.
 *
 * @param params  parameter name → where its value goes in the flow
 * @param returns result name → where it is read
 * @param decides id of the step whose answer says whether a call was accepted; blank = the last step that changes something
 * @param steps   what it does when it is made of calls of other functions; null = of a flow. Then {@code flowId} is blank, each parameter is a
 *                variable of the steps, and the selector of a result is the text it gives back, such as {@code {{order.id}}}
 * @param from    id of the first step it runs, and {@code to} of the last one; both blank = the whole flow. Read a flow through {@link #of}
 */
public record ProjectFunction(String id, String name, String flowId, Map<String, Slot> params, Map<String, Slot> returns,
                              @JsonInclude(JsonInclude.Include.NON_EMPTY) String decides,
                              @JsonInclude(JsonInclude.Include.NON_EMPTY) String from, @JsonInclude(JsonInclude.Include.NON_EMPTY) String to,
                              @JsonInclude(JsonInclude.Include.NON_NULL) FunctionSteps steps) {
    public ProjectFunction(String id, String name, String flowId, Map<String, Slot> params, Map<String, Slot> returns, String decides, String from, String to) { this(id, name, flowId, params, returns, decides, from, to, null); }
    /** A function of steps. */
    public ProjectFunction(String id, String name, java.util.Collection<String> params, Map<String, String> gives, FunctionSteps steps) {
        this(id, name, "", slots(params), slots(gives), "", "", "", steps);
    }
    private static Map<String, Slot> slots(java.util.Collection<String> names) { Map<String, Slot> all = new LinkedHashMap<>(); names.forEach(name -> all.put(name, Slot.variable(name))); return all; }
    private static Map<String, Slot> slots(Map<String, String> texts) { Map<String, Slot> all = new LinkedHashMap<>(); texts.forEach((name, text) -> all.put(name, Slot.variable(text))); return all; }
    /** Whether it is made of steps, so that it has no flow of its own. */
    public boolean ofSteps() { return steps != null; }
    public ProjectFunction(String id, String name, String flowId, Map<String, Slot> params, Map<String, Slot> returns) { this(id, name, flowId, params, returns, ""); }
    public ProjectFunction(String id, String name, String flowId, Map<String, Slot> params, Map<String, Slot> returns, String decides) { this(id, name, flowId, params, returns, decides, "", ""); }
    public ProjectFunction withDecides(String stepId) { return new ProjectFunction(id, name, flowId, params, returns, stepId, from, to, steps); }
    public ProjectFunction withSteps(String first, String last) { return new ProjectFunction(id, name, flowId, params, returns, decides, first, last, steps); }
    public ProjectFunction {
        from = from == null ? "" : from; to = to == null ? "" : to;
        decides = decides == null ? "" : decides; flowId = steps != null ? "" : flowId;
        params = params == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(params));
        returns = returns == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(returns));
    }

    /** {@code wanted}, or with the first number behind it that no function has yet: a request in Repeater calls a function by its name. */
    public static String freeName(String wanted, java.util.Collection<ProjectFunction> known) {
        java.util.Set<String> taken = known.stream().map(ProjectFunction::name).collect(java.util.stream.Collectors.toSet());
        String name = wanted;
        for (int n = 2; taken.contains(name); n++) name = wanted + " " + n;
        return name;
    }
    /** This function as a new one with a name of its own. */
    public ProjectFunction copy(java.util.Collection<ProjectFunction> known) { return new ProjectFunction(java.util.UUID.randomUUID().toString(), freeName(name, known), flowId, params, returns, decides, from, to, steps); }

    public boolean whole() { return from.isEmpty() && to.isEmpty(); }

    /** The flow as this function runs it: every step outside its part is off. When the part no longer fits the flow all are, so that never the whole flow runs instead. */
    public FlowDefinition of(FlowDefinition flow) {
        if (whole()) return flow;
        int first = first(flow), last = last(flow);
        List<FlowStep> steps = new java.util.ArrayList<>();
        for (FlowStep step : flow.steps()) { int at = steps.size(); steps.add(first >= 0 && at >= first && at <= last ? step : step.withEnabled(false)); }
        return new FlowDefinition(flow.id(), flow.name(), flow.description(), flow.enabled(), steps, flow.rules(), flow.aggregation(), flow.triggerConfig());
    }

    /** Why its part cannot be run any more and what to do, or blank. */
    public String partProblem(FlowDefinition flow) {
        if (whole()) return "";
        int first = first(flow), last = last(flow);
        String why = first < 0 ? "the first of its steps was deleted from the flow" : last < 0 ? "the last of its steps was deleted from the flow"
                : first > last ? "its first step, " + flow.steps().get(first).name() + ", now comes after its last one, " + flow.steps().get(last).name() : "";
        if (!why.isEmpty()) return why + ". Choose its steps again in the function";
        return flow.steps().subList(first, last + 1).stream().noneMatch(FlowStep::enabled) ? "none of its steps is on. Turn one on in the flow, or choose its steps again in the function" : "";
    }

    /** " · steps 3–5" to write behind the name of the flow, or blank for the whole flow. */
    public String part(FlowDefinition flow) {
        if (whole()) return "";
        int first = first(flow), last = last(flow);
        return first < 0 || last < first ? " · its steps have to be chosen again" : first == last ? " · step " + (first + 1) : " · steps " + (first + 1) + "–" + (last + 1);
    }

    private int first(FlowDefinition flow) { return from.isEmpty() ? 0 : at(flow, from); }
    private int last(FlowDefinition flow) { return to.isEmpty() ? flow.steps().size() - 1 : at(flow, to); }
    static int at(FlowDefinition flow, String stepId) {
        for (int i = 0; i < flow.steps().size(); i++) if (flow.steps().get(i).id().equals(stepId)) return i;
        return -1;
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
