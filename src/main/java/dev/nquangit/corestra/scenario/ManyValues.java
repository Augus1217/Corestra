package dev.nquangit.corestra.scenario;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * "Run with many values…": one call with one value of a list per case, other calls before and after it, and what must hold.
 * It becomes a test with a scenario of its own that is never in the Library, and is read back from it to be changed.
 *
 * @param main   the function under test
 * @param param  its parameter that gets one value of the list per case
 * @param filled its other parameters that get something, for example "{{order.id}}" of a call before it
 * @param before called before each value; an unaccepted one gives that case no verdict
 * @param after  called after each value
 * @param refuse every value must be refused
 * @param check  what must hold for a value a function reads; null = nothing
 */
public record ManyValues(ProjectFunction main, String param, Map<String, String> filled, List<Step> before, List<Step> after, boolean refuse, Check check) {
    /** Name of the input that holds the list. */
    public static final String LIST = "values";

    /** @param name what its results are read under: "order" for {{order.id}}; blank = under the name of the function */
    public record Step(ProjectFunction function, String name, Map<String, String> args) {
        public Step { name = name == null ? "" : name; args = args == null ? Map.of() : new LinkedHashMap<>(args); }
    }
    /** {@code get} of {@code function}, compared with what it was before the case. */
    public record Check(ProjectFunction function, String get, Scenario.Compare must, String than, Scenario.When when) { }

    public ManyValues {
        filled = filled == null ? Map.of() : new LinkedHashMap<>(filled);
        before = before == null ? List.of() : List.copyOf(before); after = after == null ? List.of() : List.copyOf(after);
    }

    /** The test with that name, on {@code list}, sent as the Session profile {@code me} (blank = as captured). {@code old} keeps its id, limits and what was allowed. */
    public ScenarioTest test(String title, String list, String me, ScenarioTest old) {
        Names names = new Names();
        List<Scenario.Block> blocks = new ArrayList<>();
        for (Step step : before) blocks.add(names.call(step).withMustAccept(true));
        String value = word(param);
        Map<String, String> args = new LinkedHashMap<>(filled);
        args.put(param, "{{" + value + "}}");
        blocks.add(names.call(new Step(main, "", args)).withAllow(refuse ? "0" : null));
        for (Step step : after) if (check == null || !step.function().id().equals(check.function().id()) || !step.args().isEmpty() || !step.name().isEmpty()) blocks.add(names.call(step)); // the check reads it by itself
        List<Scenario.Rule> rules = check == null ? List.of() : List.of(Scenario.Rule.change(names.function(check.function(), List.of()), names.of(check.function(), check.get()), check.must(), check.than(), check.when()));
        Scenario scenario = Scenario.create(old == null || old.scenario() == null ? UUID.randomUUID().toString() : old.scenario().id(), title)
                .withAbout("Made with “Run with many values…”").withFunctions(names.functions()).withInputs(List.of(new Scenario.Input(LIST, "", "One case per value")))
                .withRun(List.of(Scenario.Block.vary(value, "{{" + LIST + "}}", blocks))).withRules(rules);
        Map<String, String> inputs = Map.of(LIST, list);
        ScenarioSetup setup = (old == null ? ScenarioSetup.empty() : old.setup()).withFunctions(names.passed()).withInputs(inputs).withPerson(Scenario.Who.ME, me);
        return new ScenarioTest(old == null ? UUID.randomUUID().toString() : old.id(), scenario.id(), scenario, setup);
    }

    /** What the test was made with, or null when it was not made here, or its functions are gone. */
    public static ManyValues of(ScenarioTest test, Function<String, Optional<ProjectFunction>> functions) {
        Scenario scenario = test.scenario();
        if (scenario == null || scenario.run().size() != 1 || scenario.run().getFirst().vary() == null || scenario.rules().size() > 1 || !scenario.run().getFirst().values().equals("{{" + LIST + "}}")) return null;
        Scenario.Block vary = scenario.run().getFirst();
        if (vary.blocks().stream().anyMatch(block -> block.call() == null)) return null;
        String value = "{{" + vary.vary() + "}}";
        Back back = new Back(test.setup(), functions);
        List<Step> before = new ArrayList<>(), after = new ArrayList<>();
        Step main = null;
        String param = "";
        boolean refuse = false;
        for (Scenario.Block block : vary.blocks()) {
            Step step = back.step(block);
            if (step == null) return null;
            Optional<String> varied = main != null ? Optional.empty() : step.args().entrySet().stream().filter(arg -> arg.getValue().equals(value)).map(Map.Entry::getKey).findFirst();
            if (varied.isPresent()) { main = step; param = varied.get(); refuse = "0".equals(block.allow()); }
            else (main == null ? before : after).add(step);
        }
        if (main == null) return null;
        Check check = null;
        if (!scenario.rules().isEmpty()) {
            Scenario.Rule rule = scenario.rules().getFirst();
            ProjectFunction read = rule.value().size() == 1 ? back.function(rule.value().getFirst().call()) : null;
            if (read == null) return null;
            check = new Check(read, test.setup().functions().get(rule.value().getFirst().call()).name(rule.value().getFirst().get()), rule.must(), rule.than(), rule.when());
        }
        Map<String, String> filled = new LinkedHashMap<>(main.args());
        filled.remove(param);
        return new ManyValues(main.function(), param, filled, before, after, refuse, check);
    }

    private record Back(ScenarioSetup setup, Function<String, Optional<ProjectFunction>> functions) {
        ProjectFunction function(String name) { ScenarioSetup.Passed passed = setup.functions().get(name); return passed == null ? null : functions.apply(passed.functionId()).orElse(null); }
        Step step(Scenario.Block block) {
            ProjectFunction function = function(block.call());
            if (function == null) return null;
            Map<String, String> args = new LinkedHashMap<>();
            block.with().forEach((param, text) -> args.put(setup.functions().get(block.call()).name(param), text));
            return new Step(function, block.name(), args);
        }
    }

    /** Names a scenario may use for functions of the project, their parameters and results. One entry per function. */
    private static final class Names {
        private final Map<String, String> byId = new LinkedHashMap<>();
        private final Map<String, Scenario.Fn> functions = new LinkedHashMap<>();
        private final Map<String, ScenarioSetup.Passed> passed = new LinkedHashMap<>();

        Scenario.Block call(Step step) {
            Map<String, String> with = new LinkedHashMap<>();
            String function = function(step.function(), List.copyOf(step.args().keySet()));
            step.args().forEach((param, text) -> with.put(of(step.function(), param), text));
            return Scenario.Block.call(function, Scenario.Who.ME, with).withName(step.name());
        }
        String function(ProjectFunction function, List<String> params) {
            String name = byId.computeIfAbsent(function.id(), id -> free(word(function.name()), byId.values()));
            Scenario.Fn known = functions.get(name);
            List<String> all = new ArrayList<>(known == null ? List.of() : known.params());
            params.stream().map(param -> of(function, param)).filter(param -> !all.contains(param)).forEach(all::add);
            functions.put(name, new Scenario.Fn(name, all, function.returns().keySet().stream().map(result -> of(function, result)).toList(), ""));
            Map<String, String> names = new LinkedHashMap<>();
            for (String place : places(function)) if (!of(function, place).equals(place)) names.put(of(function, place), place);
            passed.put(name, new ScenarioSetup.Passed(function.id(), names));
            return name;
        }
        /** Word for a parameter or result: the same place always gets the same one, two places never share one. */
        String of(ProjectFunction function, String place) {
            List<String> taken = new ArrayList<>();
            for (String each : places(function)) {
                String word = free(word(each), taken);
                if (each.equals(place)) return word;
                taken.add(word);
            }
            return word(place);
        }
        private static List<String> places(ProjectFunction function) { return java.util.stream.Stream.concat(function.params().keySet().stream(), function.returns().keySet().stream()).distinct().toList(); }
        private static String free(String wanted, java.util.Collection<String> taken) { String name = wanted; for (int n = 2; taken.contains(name); n++) name = wanted + "_" + n; return name; }
        List<Scenario.Fn> functions() { return List.copyOf(functions.values()); }
        Map<String, ScenarioSetup.Passed> passed() { return passed; }
    }

    /** A name as a scenario may write it: letters, digits, _ and -. */
    public static String word(String name) {
        String word = java.text.Normalizer.normalize(name.strip().replace('đ', 'd').replace('Đ', 'D'), java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").replaceAll("[^A-Za-z0-9_-]+", "_").replaceAll("^_+|_+$", "");
        return word.isEmpty() ? "value" : Character.isLetter(word.charAt(0)) ? word : "v" + word;
    }
}
