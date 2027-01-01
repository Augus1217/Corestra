package dev.nquangit.corestra.integration.calls;

import dev.nquangit.corestra.http.json.JsonPathSelector;
import dev.nquangit.corestra.http.transform.ValueTransformService;
import dev.nquangit.corestra.integration.calls.CallHeaders.Call;
import dev.nquangit.corestra.scenario.FunctionSlots;
import dev.nquangit.corestra.scenario.ProjectFunction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/** The calls of one request with their functions, checked as far as that is possible before anything is sent. */
public record CallPlan(List<Step> before, List<Step> after) {
    public CallPlan { before = List.copyOf(before); after = List.copyOf(after); }

    public record Step(Call call, ProjectFunction function) { }

    private enum Where { REQUEST, BEFORE, AFTER }

    /**
     * @param calls     in the order of the headers
     * @param notGiven  what goes out for the parameters of a function that a call leaves out; one that is missing there has to be given
     * @param request   the texts of the request that results may go into
     * @param problems  gets one line per mistake; with any, nothing may be called
     */
    public static CallPlan of(List<Call> calls, List<ProjectFunction> functions, Function<ProjectFunction, Map<String, FunctionSlots.NotGiven>> notGiven, List<String> request, List<String> problems) {
        List<Step> before = new ArrayList<>(), after = new ArrayList<>();
        Set<String> names = new HashSet<>(), seen = new HashSet<>();
        for (Call call : calls) {
            names.add(call.name());
            if (!seen.add(call.name().toLowerCase(Locale.ROOT))) problems.add("The name “" + call.name().toLowerCase(Locale.ROOT) + "” is used by two calls. Give each its own name");
            ProjectFunction function = function(call, functions, notGiven, problems);
            if (function != null) (call.before() ? before : after).add(new Step(call, function));
        }
        Map<String, ProjectFunction> known = new HashMap<>();
        for (Step step : before) check(step, Where.BEFORE, known, names, problems);
        for (String text : request) check("", text, Where.REQUEST, known, names, problems);
        for (Step step : after) check(step, Where.AFTER, known, names, problems);
        return new CallPlan(before, after);
    }

    private static ProjectFunction function(Call call, List<ProjectFunction> functions, Function<ProjectFunction, Map<String, FunctionSlots.NotGiven>> notGiven, List<String> problems) {
        List<ProjectFunction> named = functions.stream().filter(function -> function.name().equals(call.function())).toList();
        if (named.size() == 1) {
            ProjectFunction function = named.getFirst();
            for (String argument : call.args().keySet()) if (!function.params().containsKey(argument))
                problems.add(call.shown() + ": the function has no parameter “" + argument + "”. It has " + list(function.params().keySet(), "none"));
            if (!call.args().keySet().containsAll(function.params().keySet())) {
                Map<String, FunctionSlots.NotGiven> captured = notGiven.apply(function);
                for (String param : function.params().keySet()) if (!call.args().containsKey(param) && !captured.containsKey(param))
                    problems.add(call.shown() + ": the function needs a value for “" + param + "”, " + (function.ofSteps() ? "because it is made of steps" : "which is a variable of its flow without a default") + ". Write \"\" for an empty one");
            }
            return function;
        }
        problems.add(named.isEmpty() ? call.name() + ": there is no function “" + call.function() + "” in this project. Functions, on Corestra's icon rail, lists them"
                : call.name() + ": two functions are named “" + call.function() + "”. Rename one of them in Functions, on Corestra's icon rail");
        return null;
    }

    private static void check(Step step, Where where, Map<String, ProjectFunction> known, Set<String> names, List<String> problems) {
        step.call().texts().forEach((argument, text) -> check(step.call().shown() + ", " + argument + ": ", text, where, known, names, problems));
        known.put(step.call().name(), step.function());
    }

    private static void check(String place, String text, Where where, Map<String, ProjectFunction> known, Set<String> names, List<String> problems) {
        CallPlaceholders.replace(text, found -> {
            String problem = problem(found, where, known, names);
            if (problem != null && !problems.contains(place + found.shown() + ": " + problem)) problems.add(place + found.shown() + ": " + problem);
            return null;
        });
    }

    private static String problem(CallPlaceholders.Found found, Where where, Map<String, ProjectFunction> known, Set<String> names) {
        String problem = switch (found.kind(names)) {
            case TEXT, LITERAL -> null;
            case SESSION -> where == Where.REQUEST ? null : "not available in an argument. A function sends its own session";
            case UNKNOWN -> "there is no call named “" + found.head() + "”" + (names.isEmpty() ? "" : ". The calls are: " + list(names, "")) + found.asText();
            case CALL -> result(found, known);
            case REQUEST -> where == Where.REQUEST ? "the request cannot read itself. Use this in the arguments of a call" + found.asText() : part(found, false);
            case RESPONSE -> where != Where.AFTER ? "the response is known only after the request was sent. Use this in an " + CallHeaders.AFTER + " call" + (where == Where.REQUEST ? found.asText() : "") : part(found, true);
        };
        CallPlaceholders.Kind kind = found.kind(names);
        if (problem != null || kind == CallPlaceholders.Kind.TEXT || kind == CallPlaceholders.Kind.LITERAL || kind == CallPlaceholders.Kind.SESSION) return problem;
        return found.malformed() != null ? found.malformed() : found.transforms().isEmpty() ? null
                : CallPlaceholders.TRANSFORMS.validateTextChain(found.transforms()).orElseGet(() -> unknown(found.transforms()));
    }

    private static String unknown(List<String> transforms) {
        for (String transform : transforms) {
            var tried = ValueTransformService.preview().apply("1", List.of(transform));
            if (!tried.success() && tried.error().endsWith("unknown transform")) return "there is no transform “" + transform + "”";
        }
        return null;
    }

    private static String result(CallPlaceholders.Found found, Map<String, ProjectFunction> known) {
        String name = found.head().isEmpty() ? found.key() : found.head();
        ProjectFunction function = known.get(name);
        if (function == null) return "“" + name + "” runs later. Calls run from top to bottom, " + CallHeaders.AFTER + " ones when the response is there";
        if (function.returns().isEmpty()) return function.name() + " gives nothing back";
        if (found.head().isEmpty()) return "say which result: " + list(function.returns().keySet().stream().map(result -> name + "." + result).toList(), "");
        return function.returns().containsKey(found.rest()) ? null : function.name() + " gives " + list(function.returns().keySet(), "") + ", not " + found.rest();
    }

    /** request.json.<path>, response.cookie.<name> … */
    private static String part(CallPlaceholders.Found found, boolean response) {
        String rest = found.rest();
        if (rest.startsWith("json.")) return JsonPathSelector.validate(rest.substring(5)).orElse(null);
        if (rest.startsWith("header.") && rest.length() > 7) return null;
        if (response && (rest.equals("status") || rest.equals("body") || rest.startsWith("cookie.") && rest.length() > 7)) return null;
        return response ? "write response.json.<path>, response.header.<Name>, response.cookie.<name>, response.status or response.body"
                : "write request.json.<path> or request.header.<Name>";
    }

    private static String list(java.util.Collection<String> names, String none) {
        return Optional.of(String.join(", ", names)).filter(text -> !text.isEmpty()).orElse(none);
    }
}
