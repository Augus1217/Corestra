package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;

import java.util.List;

/** Lists the places of a flow a function parameter can fill or a result can be read from, and applies them. */
public final class FunctionSlots {
    private FunctionSlots() { }

    /** @param label e.g. "Step 2 Pay · JSON amount" or "Variable amount"; preview = current value */
    public record Choice(ProjectFunction.Slot slot, String label, String preview, String name) { }

    /** Flow variables the flow reads, then query, form, JSON, path-independent header fields of each request. */
    public static List<Choice> params(FlowDefinition flow) { throw new UnsupportedOperationException(); }
    /** Variables the flow extracts, then JSON leaves, status code and useful headers of each saved response. */
    public static List<Choice> returns(FlowDefinition flow) { throw new UnsupportedOperationException(); }
    /** Best choice for a parameter/result name (same name first, then same last segment), or null. */
    public static Choice best(List<Choice> choices, String name) { throw new UnsupportedOperationException(); }
}
