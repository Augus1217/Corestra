package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowRuleSet;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.FlowStepEffective;
import dev.nquangit.corestra.flow.ManualRequestTemplate;
import dev.nquangit.corestra.flow.OrganizerLogMode;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.execution.ExecutionFailureType;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.flow.rule.InjectValueTemplate;
import dev.nquangit.corestra.manual.ManualFlowImporter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * One case as a flow of its own: its steps in the order they are sent, with its values as default variables. Made by running the
 * case against a {@link Recorder}, which sends nothing, so it follows whatever a run does.
 *
 * @param people Session profile ids of the senders; blank = as captured
 * @param left   what this flow does not do the way the case did, one sentence each
 */
public record CaseFlow(FlowDefinition flow, List<String> people, List<String> left) {
    static final int MAX_STEPS = 200;
    /** Starts a {@link #LINK}; no answer of a server holds it. */
    static final String MARK = "{{\uE002#";
    /** Stands for a value that call {@code n} would have read: {{#n name}}. */
    private static final Pattern LINK = Pattern.compile("\\{\\{\uE002#(\\d+) ([^}]*)}}"), PLAIN = Pattern.compile("\\{\\{([^{}|]*)}}");
    private static final String ARG = "__arg_", OUT = "__out_";
    /** Stands for the {{ of a manual flow while the importer runs: it takes {{ for text of a captured request. */
    private static final String OPEN = "\uE000\uE001";

    /** One step as it would be sent; {@code variables} = what its call started with. */
    record Step(FlowStep step, FlowDefinition flow, int call, Map<String, String> variables) { }

    /** Takes every request for accepted and gives {@link #LINK}s for the values it would read. */
    static final class Recorder implements FlowCaller {
        final Map<StepExecutionRecord, Step> steps = new IdentityHashMap<>();
        /** The step a case leaves out: kept, switched off. */
        String skipped = "";
        private int calls;

        @Override public synchronized Called call(FlowDefinition flow, String person, Map<String, String> variables) {
            int call = ++calls;
            Map<String, String> given = new LinkedHashMap<>(FlowStepEffective.withDefaults(flow, variables)), known = new LinkedHashMap<>(given);
            List<StepExecutionRecord> records = new ArrayList<>();
            for (FlowStep step : flow.steps()) {
                if (!step.enabled() && !step.id().equals(skipped)) continue;
                Map<String, String> read = new LinkedHashMap<>();
                if (step.enabled()) for (ExtractRule rule : step.extractRules()) if (rule.enabled()) read.put(rule.targetVariableName(), MARK + call + " " + rule.targetVariableName() + "}}");
                StepExecutionRecord record = new StepExecutionRecord(step.id(), "GET / HTTP/1.1\r\n\r\n", "HTTP/1.1 200 OK\r\n\r\n", 200, true, "", 1, 1, read, ExecutionFailureType.NONE);
                known.putAll(read); records.add(record);
                steps.put(record, new Step(step, flow, call, given));
            }
            return new Called(List.copyOf(records), known, "");
        }
    }

    /** Puts the steps of all calls into one flow; a name that means another value in a later call gets a number there. */
    static final class Maker {
        private final Predicate<String> manual;
        private final Map<String, String> defaults = new LinkedHashMap<>();
        private final Set<String> taken = new HashSet<>(), left = new LinkedHashSet<>();
        /** Call → name in its flow → text that gives the value here. */
        private final Map<Integer, Map<String, String>> texts = new HashMap<>();
        /** Name here → the call that read it last. */
        private final Map<String, Integer> readBy = new HashMap<>();
        /** Flow and result → name here. */
        private final Map<String, String> results = new HashMap<>();
        private final Map<String, String> ids = new HashMap<>();
        /** "call name" of a value that was read → the last call that starts with it. */
        private final Map<String, Integer> neededBy = new HashMap<>();
        private final List<FlowStep> steps = new ArrayList<>();

        Maker(Predicate<String> manual, java.util.Collection<Step> all) {
            this.manual = manual;
            for (Step each : all) {
                each.variables.values().forEach(value -> LINK.matcher(value).results().forEach(link -> neededBy.merge(link.group(1) + " " + link.group(2), each.call, Math::max)));
                each.variables.keySet().stream().filter(name -> !name.startsWith(ARG)).forEach(taken::add);
                each.step.extractRules().forEach(rule -> { if (!rule.targetVariableName().startsWith(OUT)) taken.add(rule.targetVariableName()); });
                each.step.injectRules().forEach(rule -> {
                    if (rule.valueSourceType() == InjectRule.ValueSourceType.VARIABLE && !rule.valueSourceKey().startsWith(ARG)) taken.add(rule.valueSourceKey());
                    if (rule.valueSourceType() == InjectRule.ValueSourceType.TEMPLATE) taken.addAll(InjectValueTemplate.variableKeys(rule.staticValue()));
                });
                if (manual.test(each.flow.id())) taken.addAll(ManualRequestTemplate.variableKeys(each.step.requestTemplate()));
            }
        }

        void add(Step each, String person) {
            Map<String, String> names = texts.computeIfAbsent(each.call, call -> new HashMap<>());
            if (names.isEmpty()) each.variables.forEach((name, value) -> { if (!(name.startsWith(ARG) && value.isBlank())) names.put(name, text(name, value)); });
            FlowStep step = each.step; Map<String, String> sends = new HashMap<>(names); // what this step reads itself is there only after it was sent
            for (ExtractRule rule : step.extractRules()) {
                String name = rule.targetVariableName();
                if (name.startsWith(OUT)) {
                    String key = each.flow.id() + " " + name, held = results.get(key);
                    if (held == null || needed(held, name, each.call)) results.put(key, held = forResult(name.substring(OUT.length())));
                    names.put(name, "{{" + held + "}}");
                } else if (plain(names.get(name)) == null || readBy.getOrDefault(plain(names.get(name)), each.call) != each.call) names.put(name, "{{" + (needed(name, name, each.call) ? forResult(name) : name) + "}}");
                if (rule.enabled() && step.enabled()) readBy.put(plain(names.get(name)), each.call);
            }
            Map<String, String> renamed = new HashMap<>();
            sends.forEach((name, text) -> { String now = plain(text); if (now != null && !now.equals(name)) renamed.put(name, now); });
            StoredRequestTemplate request = step.requestTemplate();
            if (manual.test(each.flow.id())) request = texts(request, text -> InjectValueTemplate.rename(text, renamed).replace("{{", OPEN));
            step = step.withRequestTemplate(request)
                    .withExtractRules(step.extractRules().stream().map(rule -> new ExtractRule(rule.id(), rule.name(), rule.enabled(), rule.sourceSide(), rule.extractorType(), rule.sourceSelector(),
                            plain(names.get(rule.targetVariableName())), rule.transformChain(), rule.regexSource(), rule.regexGroupIndex(), rule.ruleType(), rule.jsonResultMode())).toList())
                    .withInjectRules(step.injectRules().stream().map(rule -> renamed(rule, sends, renamed)).toList());
            for (String name : names.keySet()) if (!name.startsWith(ARG) && !name.startsWith(OUT)) {
                if (!("{{" + name + "}}").equals(names.get(name)) && readElsewhere(each.step, name))
                    left.add("“" + name + "” is " + names.get(name) + " in step " + each.step.name() + ", but an If/Then rule or a transform there still reads “" + name + "”. Change it by hand");
                String sent = sends.get(name);
                if (sent != null && plain(sent) == null && readInText(each, name)) left.add("“" + name + "” is " + sent + " in step " + each.step.name() + ", but a text there still sends “" + name + "”. Change it by hand");
            }
            String id = "c" + each.call + "/" + each.step.id();
            ids.put(each.step.id(), id);
            if (step.organizerLog() == null && each.flow.rules().organizerLog() != OrganizerLogMode.FULL) step = step.withOrganizerLog(each.flow.rules().organizerLog());
            steps.add(new FlowStep(id, step.name() + (person.isBlank() ? "" : " · " + person), step.enabled(), step.notes(), step.requestTemplate(), step.extractRules(), step.injectRules(),
                    step.preconditions().stream().filter(needs -> needs.preconditionType() != FlowStep.PreconditionType.STEP_COMPLETED || ids.containsKey(needs.subjectKey()))
                            .map(needs -> needs.preconditionType() != FlowStep.PreconditionType.STEP_COMPLETED ? needs : new FlowStep.StepPrecondition(needs.preconditionType(), ids.get(needs.subjectKey()), needs.description())).toList(),
                    step.errorStrategy(), step.lastResponseRaw(), step.triggerRule(), step.includeInAggregation(), step.conditionActionRules(), step.sendModeOverride(), step.manualInjectRulesEnabled(), null, step.organizerLog()));
        }

        /** Whether a call after this one still uses what another call read into {@code here}. */
        private boolean needed(String here, String name, int call) {
            Integer by = readBy.get(here);
            return by != null && by != call && neededBy.getOrDefault(by + " " + name, 0) >= call;
        }

        /** What gives the value of a variable a call starts with: a default variable, or what an earlier call read. */
        private String text(String name, String value) {
            Matcher links = LINK.matcher(value);
            if (!links.find()) {
                String here = name.startsWith(ARG) ? free(name.substring(ARG.length()), true, value) : free(name, false, value);
                defaults.put(here, value);
                return "{{" + here + "}}";
            }
            String filled = LINK.matcher(value).replaceAll(link -> {
                int call = Integer.parseInt(link.group(1));
                String here = plain(texts.get(call).get(link.group(2)));
                if (readBy.getOrDefault(here, call) != call) left.add("“" + here + "” is read again before a later call uses it, so that call gets the newer value here");
                return Matcher.quoteReplacement("{{" + here + "}}");
            });
            if (Calculation.is(filled)) left.add((name.startsWith(ARG) ? name.substring(ARG.length()) : name) + " is “" + filled + "”, which Manual Testing sends as it stands and does not calculate. Write the number there by hand");
            return filled;
        }

        /** The name itself, or with a number when it means something else already. */
        private String free(String name, boolean argument, String value) {
            String here = name;
            for (int n = 2; !(value.equals(defaults.get(here)) && !readBy.containsKey(here)
                    || !defaults.containsKey(here) && !readBy.containsKey(here) && (!argument && here.equals(name) || !taken.contains(here))); n++) here = name + "_" + n;
            return here;
        }
        private String forResult(String name) {
            String here = name;
            for (int n = 2; taken.contains(here) || defaults.containsKey(here) || results.containsValue(here); n++) here = name + "_" + n;
            taken.add(here);
            return here;
        }

        private static String plain(String text) { if (text == null) return null; Matcher whole = PLAIN.matcher(text); return whole.matches() ? whole.group(1) : null; }

        private static InjectRule renamed(InjectRule rule, Map<String, String> names, Map<String, String> renamed) {
            if (rule.valueSourceType() == InjectRule.ValueSourceType.TEMPLATE)
                return with(rule, rule.valueSourceType(), "", InjectValueTemplate.rename(rule.staticValue(), renamed));
            String text = rule.valueSourceType() == InjectRule.ValueSourceType.VARIABLE ? names.get(rule.valueSourceKey()) : null;
            if (text == null) return rule;
            String name = plain(text);
            return name != null ? with(rule, rule.valueSourceType(), name, rule.staticValue()) : with(rule, InjectRule.ValueSourceType.TEMPLATE, "", text);
        }
        private static InjectRule with(InjectRule rule, InjectRule.ValueSourceType type, String key, String text) {
            return new InjectRule(rule.id(), rule.name(), rule.enabled(), rule.target(), rule.targetSelector(), type, key, text, rule.writeStrategy(), rule.transformChain());
        }

        /** A text around a name can be given another name, not more text. */
        private boolean readInText(Step each, String name) {
            return manual.test(each.flow.id()) && ManualRequestTemplate.variableKeys(each.step.requestTemplate()).contains(name)
                    || each.step.injectRules().stream().anyMatch(rule -> rule.enabled() && rule.valueSourceType() == InjectRule.ValueSourceType.TEMPLATE && InjectValueTemplate.variableKeys(rule.staticValue()).contains(name));
        }

        /** Places {@link #renamed} does not reach. */
        private static boolean readElsewhere(FlowStep step, String name) {
            String placeholder = "{{" + name;
            return step.injectRules().stream().filter(InjectRule::enabled).anyMatch(rule -> rule.transformChain().stream().anyMatch(each -> each.contains(placeholder)))
                    || step.conditionActionRules().stream().filter(each -> each.enabled()).flatMap(each -> each.conditions().stream()).anyMatch(each -> name.equals(each.selector()) || name.equals(each.expectedValue()));
        }
    }

    /** @param sent the requests of the case in order, with who sends them */
    static CaseFlow of(String name, String about, List<ScenarioRunner.StepSent> sent, Recorder recorder, Predicate<String> manual, ScenarioSetup setup, UnaryOperator<String> names, List<String> notes) {
        List<ScenarioRunner.StepSent> kept = sent.subList(0, Math.min(sent.size(), MAX_STEPS));
        List<Scenario.Who> people = kept.stream().map(ScenarioRunner.StepSent::who).distinct().sorted().toList();
        UnaryOperator<String> person = id -> id.isBlank() ? "as captured" : names.apply(id).isBlank() ? "a deleted session" : names.apply(id);
        Maker maker = new Maker(manual, kept.stream().map(each -> recorder.steps.get(each.record())).toList());
        for (ScenarioRunner.StepSent each : kept) maker.add(recorder.steps.get(each.record()), people.size() < 2 ? "" : person.apply(id(setup, each.who())));
        List<String> left = new ArrayList<>(notes);
        if (sent.size() > MAX_STEPS) left.add("Only the first " + MAX_STEPS + " of " + sent.size() + " requests are here");
        if (people.size() > 1) left.add((people.size() == 2 ? "Two" : String.valueOf(people.size())) + " people take part. Each step names its person: choose that actor before you run the step");
        long targets = kept.stream().map(each -> recorder.steps.get(each.record()).step()).filter(step -> step.targetRule() != null && step.targetRule().enabled()).count();
        if (targets > 0) left.add("Manual Testing has no target rules, so " + (targets == 1 ? "1 step goes" : targets + " steps go") + " to the address in the captured request");
        left.addAll(maker.left);
        FlowDefinition flow = new FlowDefinition("case", name, about + " Sent by " + people.stream().map(who -> person.apply(id(setup, who))).collect(Collectors.joining(" and ")) + ".", true, maker.steps,
                FlowRuleSet.empty().withDefaultVariables(maker.defaults), null, null);
        return new CaseFlow(flow, people.stream().map(who -> id(setup, who)).distinct().toList(), List.copyOf(left));
    }

    private static String id(ScenarioSetup setup, Scenario.Who who) { return setup.person(who); }

    /** A new manual flow, and copies of the flows its If/Then rules run. Nothing is stored. */
    public ManualFlowImporter.Result toManual(ScenarioFlows flows) {
        List<FlowDefinition> known = flows.all().stream().map(each -> flows.manual(each.id()) ? texts(each, text -> text.replace("{{", OPEN)) : each).toList();
        ManualFlowImporter.Result copy = new ManualFlowImporter().copy(flow, known);
        List<FlowDefinition> made = new ArrayList<>(copy.flows().stream().map(each -> texts(each, text -> text.replace(OPEN, "{{"))).toList());
        FlowDefinition first = made.getFirst();
        made.set(0, new FlowDefinition(first.id(), flow.name(), first.description(), true, first.steps(), first.rules(), first.aggregation(), first.triggerConfig()));
        return new ManualFlowImporter.Result(made, copy.notices(), copy.inlined());
    }

    private static FlowDefinition texts(FlowDefinition flow, UnaryOperator<String> change) {
        return new FlowDefinition(flow.id(), flow.name(), flow.description(), flow.enabled(), flow.steps().stream().map(step -> step.withRequestTemplate(texts(step.requestTemplate(), change))).toList(), flow.rules(), flow.aggregation(), flow.triggerConfig());
    }
    private static StoredRequestTemplate texts(StoredRequestTemplate request, UnaryOperator<String> change) {
        return request.with(request.method(), request.scheme(), request.host(), request.port(), change.apply(request.pathAndQuery()), request.headerLines().stream().map(change).toList(), change.apply(request.body()));
    }
}
