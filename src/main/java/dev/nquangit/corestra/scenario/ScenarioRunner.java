package dev.nquangit.corestra.scenario;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.nquangit.corestra.flow.*;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.diff.DiffIgnoreRules;
import dev.nquangit.corestra.http.diff.RawHttpMessage;
import dev.nquangit.corestra.http.diff.ResponseDiff;
import dev.nquangit.corestra.http.json.JsonPathSelector;
import dev.nquangit.corestra.http.transform.JsonCast;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;

/** Runs a scenario on the calling thread; interrupt that thread to stop. Never touches Swing. */
public final class ScenarioRunner {
    private static final int TEXT_LIMIT = 256 * 1024;
    private static final long TEXT_BUDGET = 32L * 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final ScenarioPlanner planner;
    private final FlowCaller caller;
    /** This many cases in a row without an answer or a readable value: nothing can be concluded, so nothing more is sent. */
    private static final int MAX_BLIND = 10;
    /** Pause before values are read a second time, to see whether they move on their own. */
    long settleMillis = 500;

    public ScenarioRunner(ScenarioPlanner planner, FlowCaller caller) { this.planner = planner; this.caller = caller; }
    public enum End { DONE, STOPPED, REQUEST_LIMIT, FAILED }
    /** @param warnings what makes the results as a whole doubtful, e.g. every call was refused; one plain sentence each */
    public record Summary(End end, int cases, int requests, String note, List<String> warnings) {
        public Summary { warnings = List.copyOf(warnings); }
        public Summary(End end, int cases, int requests, String note) { this(end, cases, requests, note, List.of()); }
    }
    public record Progress(int cases, int requests, String running) { }

    public Summary run(Scenario scenario, ScenarioSetup setup, Consumer<ScenarioResult> results, Consumer<Progress> progress) {
        return run(scenario, setup, null, results, progress);
    }

    /** @param only label of the one case to run (after the normal run, when the scenario has one); null = all */
    public Summary run(Scenario scenario, ScenarioSetup setup, String only, Consumer<ScenarioResult> results, Consumer<Progress> progress) {
        Objects.requireNonNull(results); Objects.requireNonNull(progress);
        setup = setup == null ? ScenarioSetup.empty() : setup;
        var estimate = planner.estimate(scenario, setup);
        if (!estimate.problems().isEmpty()) return new Summary(End.FAILED, 0, 0, estimate.problems().getFirst());
        RunState run = new RunState(scenario, setup, results, progress);
        try {
            String unreadable = readFirst(run);
            if (unreadable != null) return run.end(End.FAILED, unreadable);
            List<Vary> varies = varies(scenario.run());
            Iterable<Map<String, String>> combinations = combinations(varies, ScenarioPlanner.inputValues(scenario, setup));
            Iterable<Variant> variants = variants(scenario, setup);
            if (ScenarioPlanner.mutation(scenario) != null) {
                Iterator<Map<String, String>> firstCase = combinations.iterator();
                Map<String, String> first = firstCase.hasNext() ? firstCase.next() : ScenarioPlanner.inputValues(scenario, setup);
                CaseOutcome normal = executeCase(run, first, new Variant("", "", null, List.of()), NORMAL_RUN, true);
                run.emit(normal.result);
                if (normal.unchangedFailure != null) return run.end(End.FAILED, normal.unchangedFailure);
                run.normal = normal.measures;
                run.normalAnswers = Map.copyOf(normal.answers);
            }
            boolean found = only == null || only.equals(NORMAL_RUN);
            for (Map<String, String> values : combinations) {
                for (Variant variant : variants) {
                    String label = caseLabel(values, varies, variant);
                    if (only != null && !only.equals(label)) continue;
                    found = true;
                    if (run.cases >= ScenarioPlanner.MAX_CASES) return run.end(End.FAILED, "A scenario may contain at most 5000 cases");
                    try {
                        CaseOutcome outcome = executeCase(run, values, variant, label, false);
                        run.emit(outcome.result);
                        run.runtimeFailures = 0;
                        run.blind = outcome.blind ? run.blind + 1 : 0;
                        if (run.blind >= MAX_BLIND) return run.end(End.FAILED, MAX_BLIND + " cases in a row without an answer: " + outcome.result.reasons().getFirst());
                    } catch (RequestLimit | Stopped ended) { throw ended; }
                    catch (RuntimeException failed) {
                        if (Thread.currentThread().isInterrupted()) throw new Stopped();
                        run.emitUnfinished(shortMessage(failed));
                        if (++run.runtimeFailures >= 3) return run.end(End.FAILED, "Three cases failed unexpectedly in a row: " + shortMessage(failed));
                    }
                }
            }
            if (!found) return run.end(End.FAILED, "This scenario no longer has the case " + only);
            watchLateChanges(run);
            return run.end(End.DONE, "");
        } catch (RequestLimit limit) {
            run.emitPartial("The request limit was reached in the middle of this case");
            return run.end(End.REQUEST_LIMIT, "Request limit reached");
        } catch (Stopped stopped) {
            run.emitPartial("Stopped in the middle of this case");
            Thread.currentThread().interrupt();
            return run.end(End.STOPPED, "Stopped");
        } catch (RuntimeException failed) {
            return Thread.currentThread().isInterrupted() ? run.end(End.STOPPED, "Stopped") : run.end(End.FAILED, shortMessage(failed));
        }
    }

    static final String NORMAL_RUN = "Normal run";

    /** Names of the first {@code max} cases a run would make, in order; sends nothing. */
    public List<String> cases(Scenario scenario, ScenarioSetup setup, int max) {
        List<String> names = new ArrayList<>();
        if (ScenarioPlanner.mutation(scenario) != null) names.add(NORMAL_RUN);
        List<Vary> varies = varies(scenario.run());
        Iterable<Variant> variants = variants(scenario, setup);
        for (Map<String, String> values : combinations(varies, ScenarioPlanner.inputValues(scenario, setup)))
            for (Variant variant : variants) {
                if (names.size() >= max) return names;
                names.add(caseLabel(values, varies, variant));
            }
        return names;
    }

    private Iterable<Variant> variants(Scenario scenario, ScenarioSetup setup) {
        Scenario.Block mutate = ScenarioPlanner.mutation(scenario);
        Scenario.Block orders = ScenarioPlanner.flatten(scenario.run()).stream().filter(b -> b.kind() == Scenario.Block.Kind.ORDERS).findFirst().orElse(null);
        return mutate != null ? mutations(mutate, setup).stream().map(m -> new Variant(m.label, m.cell, m, List.of())).toList()
                : orders != null ? orderVariants(scenario, orders, ScenarioPlanner.inputValues(scenario, setup))
                : List.of(new Variant("", "", null, List.of()));
    }

    /** Reads the values once before anything is changed: null = they can be judged, else why not (shown as a row of its own). */
    private String readFirst(RunState run) {
        Map<String, String> inputs = ScenarioPlanner.inputValues(run.scenario, run.setup);
        List<Scenario.Rule> rules = run.scenario.rules().stream().filter(rule -> rule.refuse() == null).toList();
        // A read that needs a value of a case (e.g. an id under test) can only be made inside that case.
        if (rules.isEmpty() || rules.stream().flatMap(rule -> rule.with().values().stream()).anyMatch(text -> !renders(text, inputs))) return null;
        CaseState state = run.current = new CaseState(run, inputs, new Variant("", "", null, List.of()), "Read values first");
        String notReset = putBack(state);
        if (notReset != null) {
            run.emitUnfinished(notReset);
            return "Nothing was tested. " + notReset;
        }
        Readings first = readValues(state);
        for (Scenario.Rule rule : rules) for (Scenario.Term term : rule.value()) {
            String raw = value(first, rule, term, inputs);
            if (raw != null && number(raw) == null) state.problems.add(notANumber(term, raw));
        }
        if (!state.problems.isEmpty()) {
            run.emitUnfinished(state.problems.getFirst());
            return "Nothing was tested, because a value could not be read: " + state.problems.getFirst();
        }
        run.after = first;
        run.steady = moved(run, "before anything was tested", "Changes in the results may not come from the cases.");
        return null;
    }

    /** Runs the function chosen under Before each case; null = done or none chosen, else what went wrong. */
    private String putBack(CaseState state) {
        ScenarioSetup setup = state.run.setup;
        if (setup.before().isBlank()) return null;
        ProjectFunction function = planner.projectFunction(setup.before()).orElseThrow();
        Prepared prepared = prepare(planner.flow(function.flowId()).orElseThrow(), new Scenario.Fn(function.name(), List.of(), List.of(), ""),
                function, new ScenarioSetup.Passed(function.id(), Map.of()), Map.of());
        var called = invoke(state, prepared.flow, Scenario.Who.ME, prepared.variables, false, " · before the case");
        int status = called.records().isEmpty() ? 0 : called.records().getLast().responseStatusCode();
        if (called.problem().isBlank() && status > 0 && status < 400) return null;
        return "Before each case, " + function.name() + " did not work: " + (!called.problem().isBlank() ? called.problem() : status == 0 ? "the server did not answer" : "it was refused with " + status);
    }

    /** The values once more after the last case: a late change would have been blamed on the next case, or on none. */
    private void watchLateChanges(RunState run) {
        if (!run.steady || run.after == null || !run.after.success || run.after.atRequests != run.requests) return;
        try { moved(run, "after the last case had been judged", "The server may work with a delay: raise the wait under Limits and test again."); }
        catch (RequestLimit limit) { run.warnings.add("The request limit left no room to check for late changes"); }
    }

    /** Whether the values stay the same without a request in between; else a warning is added. */
    private boolean moved(RunState run, String when, String advice) {
        pause(settleMillis);
        CaseState state = run.current = new CaseState(run, ScenarioPlanner.inputValues(run.scenario, run.setup), new Variant("", "", null, List.of()), "Read values again");
        Readings again = readValues(state);
        boolean steady = true;
        for (var entry : run.after.values.entrySet()) {
            String now = again.values.get(entry.getKey());
            BigDecimal from = number(entry.getValue()), to = number(now);
            if (from == null || to == null || from.compareTo(to) == 0) continue;
            steady = false;
            run.warnings.add(entry.getKey().function + "." + entry.getKey().result + " changed on its own " + when + ": " + display(entry.getValue()) + " → " + display(now) + ". " + advice);
        }
        if (again.success) run.after = again;
        return steady;
    }

    private static boolean renders(String text, Map<String, String> values) {
        try { ScenarioPlanner.render(text, values); return true; } catch (IllegalArgumentException missing) { return false; }
    }

    private static void pause(long millis) {
        if (millis > 0) try { Thread.sleep(millis); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new Stopped(); }
    }

    private static final java.util.regex.Pattern NUMBER = java.util.regex.Pattern.compile(
            "(?:\\d{1,3}(?:([ \\u00a0\\u202f'.,])\\d{3})(?:\\1\\d{3})*+(?!\\d)|\\d+)(?:[.,]\\d+)?(?:[eE][+-]?\\d+)?(?![\\d])");

    /**
     * The one number in a text ("1.234,56 €" = 1234.56, "-$5" = -5); null when there is none, or more than one.
     * A single dot is a decimal point and a single comma before three digits groups thousands; people see how a value was read.
     */
    static BigDecimal number(String raw) {
        if (raw == null || raw.length() > 200) return null;
        String text = raw.strip().replace('\u2212', '-');
        var found = NUMBER.matcher(text);
        if (!found.find()) return null;
        String number = found.group(), before = text.substring(0, found.start());
        if (found.find()) return null;
        String exponent = "";
        int e = Math.max(number.indexOf('e'), number.indexOf('E'));
        if (e >= 0) { exponent = number.substring(e); number = number.substring(0, e); }
        number = number.replaceAll("[ \\u00a0\\u202f']", "");
        int dot = number.lastIndexOf('.'), comma = number.lastIndexOf(',');
        if (dot >= 0 && comma >= 0) number = dot > comma ? number.replace(",", "") : number.replace(".", "").replace(',', '.');
        else if (comma >= 0) number = number.indexOf(',') < comma || !number.startsWith("0") && number.matches("\\d{1,3},\\d{3}") ? number.replace(",", "") : number.replace(',', '.');
        else if (dot >= 0 && number.indexOf('.') < dot) number = number.replace(".", "");
        boolean minus = before.matches("(?s)(?:.*[\\s(:=])?-\\s?\\p{Sc}?\\s?") || before.matches("(?s)-\\s?[\\p{L}\\p{Sc}.]{1,4}\\s?");
        try { BigDecimal value = new BigDecimal(number + exponent); return minus ? value.negate() : value; }
        catch (NumberFormatException invalid) { return null; }
    }

    private CaseOutcome executeCase(RunState run, Map<String, String> varying, Variant variant, String label, boolean normal) {
        checkStopped();
        Map<String, String> context = new LinkedHashMap<>(ScenarioPlanner.inputValues(run.scenario, run.setup)); context.putAll(varying);
        CaseState state = run.current = new CaseState(run, context, variant, label);
        String notReset = putBack(state);
        if (notReset != null) return new CaseOutcome(new ScenarioResult(run.cases + 1, label, variant.cell, ScenarioResult.Verdict.NO_ANSWER,
                List.of(notReset + ". The case itself was not sent."), List.of(), run.memory.keep(state.sent, true), 0), Map.of(), normal ? notReset : null, true, Map.of());
        if (variant.mutation != null && variant.mutation.change == Scenario.Change.BORROW) prepareBorrow(state);
        Readings before = run.after != null && run.after.atRequests == run.requests && run.after.success ? run.after : readValues(state);
        executeBlocks(run.scenario.run(), state);
        pause(run.setup.waitMillis());
        Readings after = readValues(state); run.after = after;
        List<String> reasons = new ArrayList<>(state.problems), proofs = new ArrayList<>(), held = new ArrayList<>(); List<ScenarioResult.Value> shown = new ArrayList<>();
        Map<Integer, BigDecimal> measures = new HashMap<>(); ScenarioResult.Verdict verdict = ScenarioResult.Verdict.OK;
        for (int i = 0; i < run.scenario.rules().size(); i++) {
            Scenario.Rule rule = run.scenario.rules().get(i);
            if (rule.refuse() != null) {
                if (normal || rule.refuse() != Scenario.Who.OTHER) continue;
                boolean asked = false;
                for (StepSent sent : state.blockSent) if (sent.who == Scenario.Who.OTHER) {
                    int status = sent.record.responseStatusCode(); asked = true;
                    if (status >= 200 && status <= 299) {
                        verdict = higher(verdict, ScenarioResult.Verdict.CHECK);
                        reasons.add("other got " + status + " on " + sent.label + "; " + comparedWithMine(run.normalAnswers.get(sent.record.stepId()), sent.record.receivedResponse()));
                    } else if (status > 0) held.add("other was refused with " + status + " on " + sent.label);
                }
                if (!asked) { verdict = higher(verdict, ScenarioResult.Verdict.NO_ANSWER); reasons.add("Nothing was sent as the other person"); }
                continue;
            }
            BigDecimal from = sum(rule, before, state.context, reasons), to = sum(rule, after, state.context, reasons);
            String valueLabel = valueLabel(rule, state.context); boolean total = rule.value().size() > 1 || !rule.value().getFirst().times().isBlank();
            shown.add(new ScenarioResult.Value(valueLabel, text(before, rule, state.context) + (total && from != null ? " → " + plain(from) : ""), text(after, rule, state.context) + (total && to != null ? " → " + plain(to) : "")));
            if (from == null || to == null) { verdict = higher(verdict, ScenarioResult.Verdict.NO_ANSWER); continue; }
            BigDecimal measured = rule.measure() == Scenario.Measure.END ? to : to.subtract(from); measures.put(i, measured);
            if (normal) continue;
            if (!applies(rule.when(), state)) {
                held.add((state.accepted ? "It was accepted" : "It was refused" + (state.lastStatus > 0 ? " with " + state.lastStatus : "")) + "; " + valueLabel + " " + changed(rule, measured) + " (only checked when "
                        + (rule.when() == Scenario.When.ACCEPTED ? "accepted" : "refused") + ")");
                continue;
            }
            BigDecimal limit;
            if (rule.againstNormal()) limit = run.normal.get(i);
            else try { limit = number(ScenarioPlanner.render(rule.than(), state.context)); }
            catch (IllegalArgumentException missing) { reasons.add(missing.getMessage()); verdict = higher(verdict, ScenarioResult.Verdict.NO_ANSWER); continue; }
            if (limit == null) { reasons.add("Rule limit is not a number"); verdict = higher(verdict, ScenarioResult.Verdict.NO_ANSWER); }
            else {
                String finding = valueLabel + " " + changed(rule, measured) + " (" + (rule.againstNormal() ? "normal run: " : "limit: " + rule.must().words + " ") + plain(limit) + ")";
                if (rule.must().holds(measured, limit)) held.add(finding);
                else { verdict = ScenarioResult.Verdict.PROVEN; proofs.add(finding); }
            }
        }
        if (!state.problems.isEmpty()) verdict = higher(verdict, ScenarioResult.Verdict.NO_ANSWER);
        String unchanged = null;
        if (normal) {
            verdict = reasons.isEmpty() ? ScenarioResult.Verdict.OK : ScenarioResult.Verdict.NO_ANSWER;
            StepSent broken = state.blockSent.stream().filter(s -> s.record.renderedRequest().isBlank() || s.record.responseStatusCode() >= 400 || !s.record.success()).findFirst().orElse(null);
            ExpectedStep missing = state.blockExpected.stream().filter(expected -> state.blockSent.stream()
                    .noneMatch(sent -> sent.record.stepId().equals(expected.id))).findFirst().orElse(null);
            if (broken != null) {
                unchanged = "The unchanged flow does not work yet: step " + broken.label + (broken.record.responseStatusCode() > 0 ? " answered " + broken.record.responseStatusCode()
                        : " was not sent" + (state.problems.isEmpty() ? "" : ": " + state.problems.getFirst()));
                reasons.add(unchanged);
            } else if (missing != null) {
                unchanged = "The unchanged flow does not work yet: step " + missing.label + " was not sent";
                reasons.add(unchanged);
            } else if (state.problems.isEmpty() && !reasons.isEmpty()) { // nothing to compare the other cases with
                unchanged = "The normal run cannot be judged: " + reasons.getFirst();
            } else if (!state.problems.isEmpty()) {
                Scenario.Block changed = ScenarioPlanner.flatten(run.scenario.run()).stream()
                        .filter(block -> block.kind() == Scenario.Block.Kind.MUTATE).findFirst().orElse(null);
                unchanged = "The unchanged flow does not work yet: step " + (changed == null ? "request" : changed.mutate()) + " was not sent";
                reasons.add(unchanged);
            }
        }
        if (unchanged != null) verdict = ScenarioResult.Verdict.NO_ANSWER;
        run.count(state);
        boolean blind = !after.success || state.blockSent.stream().noneMatch(s -> s.record.responseStatusCode() > 0);
        reasons.addAll(0, proofs);
        if (!state.accepted && state.lastStatus >= 400 && held.stream().noneMatch(line -> line.contains("refused"))) held.addFirst("The server refused it with " + state.lastStatus);
        if (verdict == ScenarioResult.Verdict.OK) reasons.addAll(normal ? List.of("The unchanged flow works; the other cases are compared with it") : held);
        reasons.addAll(state.notes);
        var sent = run.memory.keep(state.sent, verdict != ScenarioResult.Verdict.OK);
        return new CaseOutcome(new ScenarioResult(run.cases + 1, label, variant.cell, verdict, List.copyOf(new LinkedHashSet<>(reasons)), List.copyOf(new LinkedHashSet<>(shown)), sent, Math.max(0, state.focus)), measures, unchanged, blind, normal ? answers(state) : Map.of());
    }

    private static Map<String, String> answers(CaseState state) {
        Map<String, String> answers = new HashMap<>();
        for (StepSent sent : state.blockSent) answers.put(sent.record.stepId(), cut(sent.record.receivedResponse()));
        return answers;
    }

    /**
     * How the other person's answer relates to the one I got for the same step in the normal run. A hint for the reader, never
     * a verdict: a public page looks the same to everybody, and a refusal may come as 200.
     */
    static String comparedWithMine(String mine, String theirs) {
        if (mine == null || mine.isBlank() || theirs == null || theirs.isBlank()) return "compare the response";
        RawHttpMessage a = RawHttpMessage.parse(mine.getBytes(StandardCharsets.UTF_8)), b = RawHttpMessage.parse(cut(theirs).getBytes(StandardCharsets.UTF_8));
        ResponseDiff.Result diff = ResponseDiff.diff(a, b, DiffIgnoreRules.builtIn());
        if (diff.bodiesIdentical()) return diff.refSize() == 0 ? "the answer is empty, as mine was in the normal run" : "the answer is the same as mine in the normal run";
        if (!diff.json()) return "the answer differs from mine in the normal run (" + diff.otherSize() + " bytes, mine " + diff.refSize() + "); compare the response";
        long same = diff.count(ResponseDiff.Change.SAME), changed = diff.count(ResponseDiff.Change.CHANGED);
        String missing = names(diff, ResponseDiff.Change.REMOVED), extra = names(diff, ResponseDiff.Change.ADDED);
        if (missing.isEmpty() && extra.isEmpty()) return "the answer has the same fields as mine in the normal run" + (changed == 0 ? "" : "; other values in " + names(diff, ResponseDiff.Change.CHANGED));
        if (same + changed == 0) return "the answer has none of the fields I got in the normal run, only " + (extra.isEmpty() ? "an empty body" : extra) + ": this may be a refusal sent as a success";
        return "the answer differs from mine in the normal run: " + (missing.isEmpty() ? "" : "without " + missing) + (missing.isEmpty() || extra.isEmpty() ? "" : ", ") + (extra.isEmpty() ? "" : "with " + extra + " added");
    }

    private static String names(ResponseDiff.Result diff, ResponseDiff.Change change) {
        List<String> names = diff.fields().stream().filter(field -> !field.ignored() && field.change() == change).map(field -> field.path().replaceFirst("^\\$\\.", "")).toList();
        return names.stream().limit(3).collect(java.util.stream.Collectors.joining(", ")) + (names.size() > 3 ? " and " + (names.size() - 3) + " more" : "");
    }

    private Readings readValues(CaseState state) {
        Map<ValueKey, String> values = new LinkedHashMap<>(); boolean success = true; Set<ValueCall> calls = new LinkedHashSet<>();
        for (Scenario.Rule rule : state.run.scenario.rules()) if (rule.refuse() == null) for (Scenario.Term term : rule.value()) {
            Map<String, String> args = new LinkedHashMap<>();
            try { for (var e : rule.with().entrySet()) args.put(e.getKey(), ScenarioPlanner.render(e.getValue(), state.context)); }
            catch (IllegalArgumentException missing) { state.problems.add(missing.getMessage()); success = false; }
            calls.add(new ValueCall(term.call(), Map.copyOf(args), rule.of() == null ? Scenario.Who.ME : rule.of()));
        }
        for (ValueCall read : calls) {
            CallResult called = callFunction(state, read.function, read.args, read.who, null, false);
            if (!called.problem.isBlank()) { state.problems.add(called.problem); success = false; }
            Scenario.Fn fn = state.run.scenario.function(read.function);
            for (String result : fn.returns()) {
                String value = called.outputs.get(result);
                if (value == null) { state.problems.add(read.function + "." + result + " could not be read"); success = false; }
                else values.put(new ValueKey(read.function, read.args, read.who, result), value);
            }
        }
        return new Readings(values, state.run.requests, success);
    }

    private void executeBlocks(List<Scenario.Block> blocks, CaseState state) {
        for (Scenario.Block block : blocks) {
            if (state.stop) return;
            checkStopped();
            switch (block.kind()) {
                case CALL -> executeCall(block, state, null);
                case MUTATE -> executeCall(block, state, state.mutation);
                case REPEAT -> {
                    int count;
                    try { count = new BigDecimal(ScenarioPlanner.render(block.repeat(), state.context)).intValueExact(); }
                    catch (ArithmeticException bad) { state.problems.add("Repeat must be a whole number"); return; }
                    catch (IllegalArgumentException missing) { state.problems.add(missing.getMessage()); return; }
                    if (count < 1 || count > 200) { state.problems.add("Repeat must be between 1 and 200"); return; }
                    if (block.together()) executeTogether(block.blocks().getFirst(), count, state);
                    else for (int i = 0; i < count; i++) executeBlocks(block.blocks(), state);
                }
                case ORDERS -> { for (int index : state.order) executeBlocks(List.of(block.blocks().get(index)), state); }
                case VARY -> executeBlocks(block.blocks(), state);
            }
            if (state.stop) return;
        }
    }

    private void prepareBorrow(CaseState state) {
        Scenario.Block block = ScenarioPlanner.flatten(state.run.scenario.run()).stream()
                .filter(candidate -> candidate.kind() == Scenario.Block.Kind.MUTATE).findFirst().orElseThrow();
        Map<String, String> args = new LinkedHashMap<>();
        try { for (var entry : block.with().entrySet()) args.put(entry.getKey(), ScenarioPlanner.render(entry.getValue(), state.context)); }
        catch (IllegalArgumentException missing) { state.problems.add(missing.getMessage()); state.stop = true; return; }
        Scenario.Fn fn = state.run.scenario.function(block.mutate()); ScenarioSetup.Passed passed = state.run.setup.functions().get(block.mutate());
        ProjectFunction project = planner.projectFunction(passed.functionId()).orElseThrow();
        Prepared prepared = prepare(planner.flow(project.flowId()).orElseThrow(), fn, project, passed, args);
        int at = index(prepared.flow, state.mutation.stepId);
        FlowCaller.Called prefix = invoke(state, range(prepared.flow, 0, at), block.as() == null ? Scenario.Who.ME : block.as(), prepared.variables, true);
        if (!prefix.problem().isBlank()) { state.problems.add(prefix.problem()); state.stop = true; return; }
        Set<String> names = prepared.flow.steps().get(at).extractRules().stream().filter(ExtractRule::enabled)
                .map(ExtractRule::targetVariableName).collect(java.util.stream.Collectors.toSet());
        Map<String, String> borrowed = new LinkedHashMap<>(prepared.variables);
        prefix.variables().forEach((key, value) -> { if (names.contains(key)) borrowed.put(key, value); });
        state.borrowed = Map.copyOf(borrowed);
    }

    private void executeCall(Scenario.Block block, CaseState state, Mutation mutation) {
        Map<String, String> args = arguments(block, state);
        if (args == null) return;
        CallResult called = callFunction(state, block.function(), args, block.as() == null ? Scenario.Who.ME : block.as(), mutation, true);
        if (state.lastStatus > 0 && state.lastStatus < 400) state.accepted = true;
        if (mutation != null) { // the flow went through when its own last step did; a refused extra copy after that undoes nothing
            var steps = planner.flow(planner.projectFunction(state.run.setup.functions().get(block.function()).functionId()).orElseThrow().flowId()).orElseThrow().steps().stream().filter(FlowStep::enabled).toList();
            String last = steps.getLast().id();
            state.accepted |= state.blockSent.stream().anyMatch(s -> s.record.stepId().equals(last) && s.record.responseStatusCode() > 0 && s.record.responseStatusCode() < 400);
        }
        if (!called.problem.isBlank()) { state.problems.add(called.problem); state.stop = true; }
        called.outputs.forEach((name, value) -> state.context.put(block.function() + "." + name, value));
    }

    /** The arguments of a call with their templates filled in; null (case stopped) when one has no value. */
    private static Map<String, String> arguments(Scenario.Block block, CaseState state) {
        Map<String, String> args = new LinkedHashMap<>();
        try { for (var e : block.with().entrySet()) args.put(e.getKey(), ScenarioPlanner.render(e.getValue(), state.context)); }
        catch (IllegalArgumentException missing) { state.problems.add(missing.getMessage()); state.stop = true; return null; }
        return args;
    }

    /**
     * Calls one function {@code count} times so that its deciding request (the last one that changes something) leaves at the
     * same moment in every round. The steps before it are done first and the ones after it later, round by round.
     */
    private void executeTogether(Scenario.Block block, int count, CaseState state) {
        if (count > ScenarioPlanner.MAX_TOGETHER) { state.problems.add("At the same time allows at most 30 calls"); state.stop = true; return; }
        Map<String, String> args = arguments(block, state);
        if (args == null) return;
        Scenario.Fn fn = state.run.scenario.function(block.call()); ScenarioSetup.Passed passed = state.run.setup.functions().get(block.call());
        ProjectFunction project = planner.projectFunction(passed.functionId()).orElseThrow();
        Prepared prepared = prepare(planner.flow(project.flowId()).orElseThrow(), fn, project, passed, args);
        Scenario.Who who = block.as() == null ? Scenario.Who.ME : block.as();
        List<FlowStep> steps = prepared.flow.steps();
        int target = steps.size() - 1;
        for (int i = 0; i < steps.size(); i++) if (ScenarioPlanner.changesState(steps.get(i))) target = i;
        if (state.run.requests + (long) count * steps.size() > state.run.setup.maxRequests()) throw new RequestLimit(); // never half a burst

        List<Integer> rounds = new ArrayList<>(); List<Map<String, String>> variables = new ArrayList<>(); String problem = "";
        boolean first = state.focus < 0;
        for (int i = 1; i <= count; i++) {
            Map<String, String> own = prepared.variables;
            if (target > 0) {
                var before = invoke(state, range(prepared.flow, 0, target - 1), who, own, true, " · " + i + "/" + count);
                if (!before.problem().isBlank()) { if (problem.isEmpty()) problem = before.problem(); continue; }
                own = before.variables();
            }
            rounds.add(i); variables.add(own);
        }
        checkStopped();
        FlowDefinition decide = range(prepared.flow, target, target);
        AtOnce burst = new AtOnce(variables.size());
        List<FlowCaller.Called> answers = sendAtOnce(burst, decide, person(state, who), variables); boolean cancelled = false;
        if (first && !answers.isEmpty()) state.focus = state.sent.size();
        int status = 0, answered = 0; Map<String, String> last = prepared.variables; boolean accepted = false;
        List<Integer> goOn = new ArrayList<>(); List<Map<String, String>> goOnWith = new ArrayList<>();
        for (int k = 0; k < answers.size(); k++) {
            var called = record(state, decide, who, answers.get(k), true, " · at once " + rounds.get(k) + "/" + count);
            cancelled |= cancelled(called);
            int code = called.records().isEmpty() ? 0 : called.records().getLast().responseStatusCode();
            boolean ok = code > 0 && code < 400;
            if (code > 0) answered++; else if (problem.isEmpty()) problem = called.problem();
            if (ok || !accepted && code > 0) { status = code; last = called.variables(); }
            accepted |= ok;
            if (called.problem().isBlank()) { goOn.add(rounds.get(k)); goOnWith.add(called.variables()); }
        }
        if (cancelled) throw new Stopped();
        if (!burst.batch().isEmpty()) state.notes.add(burst.batch());
        if (!burst.separately().isEmpty()) {
            String warning = "The calls “at the same time” were sent one by one, close together, because " + burst.separately() + ". A narrow race may be missed.";
            if (!state.run.warnings.contains(warning)) state.run.warnings.add(warning);
        }
        if (target < steps.size() - 1) for (int k = 0; k < goOn.size(); k++) {
            var after = invoke(state, range(prepared.flow, target + 1, steps.size() - 1), who, goOnWith.get(k), true, " · " + goOn.get(k) + "/" + count);
            if (after.problem().isBlank()) last = after.variables();
        }
        state.lastStatus = status; state.accepted |= accepted;
        // Refusing all but one round is the right answer to a race; a round without an answer is not, it makes "OK" unfounded.
        if (answered < count) state.problems.add((count - answered) + " of " + count + " simultaneous calls got no answer" + (problem.isBlank() ? "" : ": " + problem));
        if (answered == 0) state.stop = true;
        outputs(fn, project, passed, last).forEach((name, value) -> state.context.put(block.call() + "." + name, value));
    }

    /**
     * One thread per round; {@link AtOnce} holds the finished requests until all are ready. An interrupt of this thread stops
     * them and waits at most 5 seconds.
     */
    private List<FlowCaller.Called> sendAtOnce(AtOnce burst, FlowDefinition flow, String profile, List<Map<String, String>> variables) {
        int count = variables.size();
        FlowCaller.Called[] answers = new FlowCaller.Called[count];
        CountDownLatch ready = new CountDownLatch(count), gate = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        try {
            for (int i = 0; i < count; i++) {
                int at = i;
                Thread thread = new Thread(() -> {
                    try { ready.countDown(); gate.await(); answers[at] = burst.join(() -> caller.call(flow, profile, variables.get(at))); }
                    catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                    catch (RuntimeException failed) { answers[at] = new FlowCaller.Called(List.of(), variables.get(at), shortMessage(failed)); }
                }, "corestra-scenario-together-" + (i + 1));
                thread.setDaemon(true);
                thread.start();
                threads.add(thread);
            }
            ready.await();
            gate.countDown();
            for (Thread thread : threads) thread.join();
        } catch (InterruptedException stopped) {
            threads.forEach(Thread::interrupt);
            long end = System.nanoTime() + 5_000_000_000L;
            try { for (Thread thread : threads) thread.join(Math.max(1, (end - System.nanoTime()) / 1_000_000)); }
            catch (InterruptedException again) { /* leaving anyway */ }
            Thread.currentThread().interrupt(); // what did come back is still recorded by the caller, which then stops
        } finally {
            threads.forEach(thread -> { if (thread.isAlive()) thread.interrupt(); });
        }
        for (int i = 0; i < count; i++) if (answers[i] == null) answers[i] = new FlowCaller.Called(List.of(), variables.get(i), "The request could not be sent");
        return List.of(answers);
    }

    /** Result of {@link #tryFunction}: what was read, what was sent, and why it did not work (blank = it did). */
    public record Tried(Map<String, String> outputs, List<ScenarioResult.Sent> sent, String problem) {
        public Tried { outputs = Collections.unmodifiableMap(new LinkedHashMap<>(outputs)); sent = List.copyOf(sent); }
    }

    /** Runs a project function once, outside any scenario. Blocking; an interrupt stops it. Never throws. */
    public Tried tryFunction(ProjectFunction function, Map<String, String> args, String sessionProfileId) {
        Scenario.Fn fn = new Scenario.Fn(function.name(), List.copyOf(function.params().keySet()), List.copyOf(function.returns().keySet()), "");
        ScenarioSetup setup = ScenarioSetup.empty().withPeople(sessionProfileId == null ? "" : sessionProfileId, "");
        CaseState state = new CaseState(new RunState(Scenario.create("try", "Try"), setup, ignored -> { }, ignored -> { }),
                Map.of(), new Variant("", "", null, List.of()), "");
        try {
            FlowDefinition flow = planner.flow(function.flowId()).orElse(null);
            if (flow == null) return new Tried(Map.of(), List.of(), "The flow is missing");
            if (flow.steps().stream().noneMatch(FlowStep::enabled)) return new Tried(Map.of(), List.of(), "The flow has no enabled steps");
            Map<String, String> filled = new LinkedHashMap<>();
            fn.params().forEach(param -> filled.put(param, args.getOrDefault(param, "")));
            CallResult called = callFunction(state, fn, function, new ScenarioSetup.Passed(function.id(), Map.of()), filled, Scenario.Who.ME, null, true);
            String unread = fn.returns().stream().filter(result -> !called.outputs.containsKey(result)).findFirst().map(result -> result + " could not be read").orElse("");
            return new Tried(called.outputs, state.sent, called.problem.isBlank() ? unread : called.problem);
        } catch (Stopped stopped) { Thread.currentThread().interrupt(); return new Tried(Map.of(), state.sent, "Stopped"); }
        catch (RequestLimit limit) { return new Tried(Map.of(), state.sent, "Request limit reached"); }
        catch (RuntimeException failed) { return new Tried(Map.of(), state.sent, shortMessage(failed)); }
    }

    private CallResult callFunction(CaseState state, String functionName, Map<String, String> args, Scenario.Who who, Mutation mutation, boolean blocks) {
        ScenarioSetup.Passed passed = state.run.setup.functions().get(functionName);
        return callFunction(state, state.run.scenario.function(functionName), planner.projectFunction(passed.functionId()).orElseThrow(), passed, args, who, mutation, blocks);
    }

    private CallResult callFunction(CaseState state, Scenario.Fn fn, ProjectFunction project, ScenarioSetup.Passed passed, Map<String, String> args,
                                    Scenario.Who who, Mutation mutation, boolean blocks) {
        FlowDefinition source = planner.flow(project.flowId()).orElseThrow();
        Prepared prepared = prepare(source, fn, project, passed, args); String problem = ""; Map<String, String> finalVariables;
        if (mutation != null && mutation.change == Scenario.Change.OTHER_PERSON) {
            int target = index(prepared.flow, mutation.stepId); Map<String, String> variables = prepared.variables; finalVariables = variables; boolean refused = false;
            for (int part = 0; part < 3; part++) {
                int from = part == 0 ? 0 : part == 1 ? target : target + 1, to = part == 0 ? target - 1 : part == 1 ? target : prepared.flow.steps().size() - 1;
                if (from > to) continue;
                var called = invoke(state, range(prepared.flow, from, to), part == 1 ? Scenario.Who.OTHER : who, variables, blocks);
                variables = called.variables(); finalVariables = variables;
                // Refusing the other person is the wanted answer: the flow has nothing to go on with, and that is not a failure.
                if (part == 1) refused = called.records().stream().anyMatch(r -> r.responseStatusCode() >= 300 && r.responseStatusCode() <= 499);
                if (!called.problem().isBlank()) { if (!refused) problem = called.problem(); break; }
            }
        } else if (mutation != null && mutation.change == Scenario.Change.BORROW) {
            Map<String, String> variables = state.borrowed == null ? prepared.variables : state.borrowed;
            var second = invoke(state, mutate(prepared.flow, mutation), who, variables, blocks); finalVariables = second.variables(); problem = second.problem();
        } else {
            var called = invoke(state, mutation == null ? prepared.flow : mutate(prepared.flow, mutation), who, prepared.variables, blocks);
            finalVariables = called.variables(); problem = called.problem();
        }
        return new CallResult(outputs(fn, project, passed, finalVariables), problem);
    }

    private static Map<String, String> outputs(Scenario.Fn fn, ProjectFunction project, ScenarioSetup.Passed passed, Map<String, String> variables) {
        Map<String, String> outputs = new LinkedHashMap<>();
        for (String result : fn.returns()) {
            ProjectFunction.Slot slot = project.returns().get(passed.name(result)); String key = slot.isVariable() ? slot.selector() : "__out_" + result;
            if (variables.containsKey(key)) outputs.put(result, variables.get(key));
        }
        return outputs;
    }

    private static String person(CaseState state, Scenario.Who who) { return who == Scenario.Who.OTHER ? state.run.setup.other() : state.run.setup.me(); }

    private FlowCaller.Called invoke(CaseState state, FlowDefinition flow, Scenario.Who who, Map<String, String> variables, boolean blocks) {
        return invoke(state, flow, who, variables, blocks, "");
    }

    private FlowCaller.Called invoke(CaseState state, FlowDefinition flow, Scenario.Who who, Map<String, String> variables, boolean blocks, String suffix) {
        checkStopped(); int steps = (int) flow.steps().stream().filter(FlowStep::enabled).count();
        if (state.run.requests + steps > state.run.setup.maxRequests()) throw new RequestLimit();
        if (blocks) {
            int position = 0;
            for (FlowStep step : flow.steps()) if (step.enabled())
                state.blockExpected.add(new ExpectedStep(step.id(), ++position + " " + step.name()));
        }
        var called = record(state, flow, who, caller.call(flow, person(state, who), variables), blocks, suffix);
        if (cancelled(called)) throw new Stopped();
        return called;
    }

    private static boolean cancelled(FlowCaller.Called called) {
        return Thread.currentThread().isInterrupted() || called.records().stream().anyMatch(r -> r.failureType() == dev.nquangit.corestra.flow.execution.ExecutionFailureType.CANCELLED);
    }

    /** Adds what one call sent to the case; only ever on the runner's own thread. */
    private static FlowCaller.Called record(CaseState state, FlowDefinition flow, Scenario.Who who, FlowCaller.Called called, boolean blocks, String suffix) {
        state.run.requests += called.records().size();
        for (StepExecutionRecord record : called.records()) {
            FlowStep step = flow.steps().stream().filter(s -> s.id().equals(record.stepId())).findFirst().orElse(null);
            String label = step == null ? "request" : (flow.steps().indexOf(step) + 1) + " " + step.name() + suffix;
            state.sent.add(new ScenarioResult.Sent(label, who == Scenario.Who.OTHER ? "other" : "me", record.responseStatusCode(), cut(record.renderedRequest()), cut(record.receivedResponse()), record.errorMessage(), false, origin(record, step)));
            if (blocks && (state.focus < 0 || !state.focusExact && state.mutation != null && record.stepId().equals(state.mutation.stepId))) {
                state.focusExact = state.mutation != null && record.stepId().equals(state.mutation.stepId); state.focus = state.sent.size() - 1;
            }
            if (blocks) { state.blockSent.add(new StepSent(record, who, label)); state.lastStatus = record.responseStatusCode(); }
        }
        state.run.progress.accept(new Progress(state.run.cases, state.run.requests, state.label));
        // "[SESSION_BINDING] " and the like are codes for the log, not for people.
        return new FlowCaller.Called(called.records(), called.variables(), called.problem().replaceAll("\\[[A-Z_]+]\\s*", "").replace("failed: Request failed: ", "failed: ").replace("No response received from Montoya HTTP send", "the server did not answer")
                .replaceAll("Step '(.*?)' failed: Required injection failed: (?:missing variables|Missing manual variable): ([^;]*)(;.*)?", "Step '$1' could not be sent: it needs $2, which no step before it gave"));
    }

    private static String origin(StepExecutionRecord record, FlowStep step) {
        if (record.target() != null) return record.target().split(" · ", 2)[0];
        return step == null ? "" : EngineFlowCaller.origin(step.requestTemplate());
    }

    private Prepared prepare(FlowDefinition source, Scenario.Fn fn, ProjectFunction project, ScenarioSetup.Passed passed, Map<String, String> args) {
        FlowDefinition flow = FlowStepEffective.materialize(source);
        // Steps that are off are left out: a swap or a repeat must hit the next step that is really sent.
        List<FlowStep> steps = new ArrayList<>(flow.steps().stream().filter(FlowStep::enabled).toList()); Map<String, String> variables = new LinkedHashMap<>();
        for (String param : fn.params()) {
            String value = args.get(param); ProjectFunction.Slot slot = project.params().get(passed.name(param));
            if (slot.isVariable()) variables.put(slot.selector(), value);
            else {
                int at = index(steps, slot.stepId()); FlowStep step = steps.get(at); InjectRule.Target target = InjectRule.Target.valueOf(slot.kind()); List<InjectRule> rules = new ArrayList<>(step.injectRules());
                rules.removeIf(rule -> rule.enabled() && same(rule, target, slot.selector()));
                rules.add(new InjectRule(UUID.randomUUID().toString(), "Scenario " + param, true, target, slot.selector(), value.isBlank() ? InjectRule.ValueSourceType.STATIC : InjectRule.ValueSourceType.VARIABLE, "__arg_" + param, value.isBlank() ? value : "", InjectRule.WriteStrategy.OVERWRITE, jsonTransforms(step, target, slot.selector(), value)));
                variables.put("__arg_" + param, value); steps.set(at, step.withInjectRules(rules));
            }
        }
        for (String result : fn.returns()) {
            ProjectFunction.Slot slot = project.returns().get(passed.name(result)); if (slot.isVariable()) continue;
            int at = index(steps, slot.stepId()); FlowStep step = steps.get(at); List<ExtractRule> rules = new ArrayList<>(step.extractRules());
            rules.add(new ExtractRule(UUID.randomUUID().toString(), "Scenario " + result, true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.valueOf(slot.kind()), slot.selector(), "__out_" + result, List.of()));
            steps.set(at, step.withExtractRules(rules));
        }
        return new Prepared(copy(flow, steps), Map.copyOf(variables));
    }

    private static List<String> jsonTransforms(FlowStep step, InjectRule.Target target, String selector, String value) {
        if (target != InjectRule.Target.REQUEST_JSON_PATH) return List.of();
        try { List<JsonNode> found = JsonPathSelector.select(JSON.readTree(step.requestTemplate().body()), selector); if (!found.isEmpty() && found.getFirst().isNumber() && JsonCast.valid("number", value)) return List.of("number"); }
        catch (Exception ignored) { }
        return Set.of("null", "true", "false").contains(value) ? List.of("json") : List.of();
    }

    private static FlowDefinition mutate(FlowDefinition flow, Mutation mutation) {
        List<FlowStep> steps = new ArrayList<>(flow.steps()); int at = index(steps, mutation.stepId);
        switch (mutation.change) {
            case SKIP, BORROW -> steps.set(at, steps.get(at).withEnabled(false));
            case REPEAT -> steps.add(at + 1, copyId(steps.get(at), steps.get(at).id() + "-scenario-" + UUID.randomUUID()));
            case AGAIN_LATER -> steps.add(mutation.later + 1, copyId(steps.get(at), steps.get(at).id() + "-scenario-" + UUID.randomUUID()));
            case SWAP -> Collections.swap(steps, at, at + 1); case OTHER_PERSON -> { }
        }
        return copy(flow, steps);
    }

    private List<Mutation> mutations(Scenario.Block block, ScenarioSetup setup) {
        List<Mutation> result = new ArrayList<>(); var passed = setup.functions().get(block.mutate()); var project = planner.projectFunction(passed.functionId()).orElseThrow();
        FlowDefinition flow = FlowStepEffective.materialize(planner.flow(project.flowId()).orElseThrow()); List<FlowStep> enabled = flow.steps().stream().filter(FlowStep::enabled).toList();
        for (var cell : planner.cells(block.mutate(), setup)) if (cell.on() && block.changes().contains(cell.change())) {
            int at = index(enabled, cell.stepId());
            switch (cell.change()) {
                case SKIP -> result.add(new Mutation(cell.change(), cell.stepId(), -1, "Skip " + cell.stepLabel(), cell.key()));
                case REPEAT -> result.add(new Mutation(cell.change(), cell.stepId(), -1, "Repeat " + cell.stepLabel(), cell.key()));
                case SWAP -> result.add(new Mutation(cell.change(), cell.stepId(), -1, "Swap " + cell.stepLabel() + " and " + (at + 2) + " " + enabled.get(at + 1).name(), cell.key()));
                case BORROW -> result.add(new Mutation(cell.change(), cell.stepId(), -1, "Skip " + cell.stepLabel() + ", borrow " + enabled.get(at).extractRules().stream().filter(ExtractRule::enabled).map(ExtractRule::targetVariableName).distinct().collect(java.util.stream.Collectors.joining(", ")), cell.key()));
                case OTHER_PERSON -> result.add(new Mutation(cell.change(), cell.stepId(), -1, cell.stepLabel() + " as other person", cell.key()));
                case AGAIN_LATER -> { for (int later = at + 1; later < enabled.size(); later++) result.add(new Mutation(cell.change(), cell.stepId(), later, cell.stepLabel() + (later == enabled.size() - 1 ? " again at the end" : " again after " + (later + 1) + " " + enabled.get(later).name()), cell.key())); }
            }
        }
        return List.copyOf(result);
    }

    /** One case per sequence, named after its blocks: "buy → sellBack"; made one at a time. */
    private static Iterable<Variant> orderVariants(Scenario scenario, Scenario.Block block, Map<String, String> inputs) {
        List<String> names = block.blocks().stream().map(child -> name(child, false)).toList();
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) labels.add(Collections.frequency(names, names.get(i)) > 1 ? name(block.blocks().get(i), true) : names.get(i));
        Iterable<List<Integer>> orders = ScenarioPlanner.orders(scenario, block, ScenarioPlanner.longest(block, inputs));
        return () -> {
            Iterator<List<Integer>> each = orders.iterator();
            return new Iterator<>() {
                @Override public boolean hasNext() { return each.hasNext(); }
                @Override public Variant next() {
                    List<Integer> order = each.next();
                    return new Variant(order.stream().map(labels::get).collect(java.util.stream.Collectors.joining(" → ")), "", null, order);
                }
            };
        };
    }

    private static String name(Scenario.Block block, boolean arguments) {
        if (block.kind() == Scenario.Block.Kind.REPEAT) return block.repeat() + " × " + block.blocks().stream().map(child -> name(child, arguments)).collect(java.util.stream.Collectors.joining(", ")) + (block.together() ? " at once" : "");
        return block.function() + (arguments && !block.with().isEmpty() ? "(" + String.join(", ", block.with().values()) + ")" : "") + (block.as() == Scenario.Who.OTHER ? " as other" : "");
    }

    private static List<Vary> varies(List<Scenario.Block> blocks) { List<Vary> out = new ArrayList<>(); for (var block : blocks) { if (block.kind() == Scenario.Block.Kind.VARY) out.add(new Vary(block.vary(), block.values())); out.addAll(varies(block.blocks())); } return out; }
    private static Iterable<Map<String, String>> combinations(List<Vary> varies, Map<String, String> base) {
        return () -> new Iterator<>() {
            private final Map<String, String> current = new LinkedHashMap<>(base);
            private final List<List<String>> choices = new ArrayList<>();
            private final int[] indexes = new int[varies.size()];
            private int depth;
            private Map<String, String> next;
            { advance(); }
            @Override public boolean hasNext() { return next != null; }
            @Override public Map<String, String> next() {
                if (next == null) throw new NoSuchElementException();
                Map<String, String> result = next; advance(); return result;
            }
            private void advance() {
                next = null;
                while (depth >= 0) {
                    if (depth == varies.size()) { next = Map.copyOf(current); depth--; return; }
                    if (choices.size() == depth) {
                        choices.add(ScenarioPlanner.values(varies.get(depth).values, current));
                        indexes[depth] = 0;
                    }
                    List<String> values = choices.get(depth);
                    if (indexes[depth] < values.size()) {
                        current.put(varies.get(depth).name, values.get(indexes[depth]++));
                        depth++;
                        while (choices.size() > depth) choices.removeLast();
                    } else {
                        choices.removeLast(); current.remove(varies.get(depth).name); depth--;
                    }
                }
            }
        };
    }
    private static String caseLabel(Map<String, String> values, List<Vary> varies, Variant variant) { List<String> parts = new ArrayList<>(); Set<String> names = new LinkedHashSet<>(); for (Vary vary : varies) if (names.add(vary.name)) parts.add(vary.name + " = " + (values.get(vary.name).isBlank() ? "\"" + values.get(vary.name) + "\"" : values.get(vary.name))); if (!variant.label.isEmpty()) parts.add(variant.label); return parts.isEmpty() ? "Whole scenario" : String.join(", ", parts); }

    /** The value read for a term, or null when it was not read. */
    private static String value(Readings readings, Scenario.Rule rule, Scenario.Term term, Map<String, String> context) {
        Map<String, String> args = new LinkedHashMap<>();
        try { for (var e : rule.with().entrySet()) args.put(e.getKey(), ScenarioPlanner.render(e.getValue(), context)); }
        catch (IllegalArgumentException missing) { return null; } // readValues has already said so
        return readings.values.get(new ValueKey(term.call(), Map.copyOf(args), rule.of() == null ? Scenario.Who.ME : rule.of(), term.get()));
    }

    private static BigDecimal sum(Scenario.Rule rule, Readings readings, Map<String, String> context, List<String> reasons) {
        BigDecimal sum = BigDecimal.ZERO;
        for (Scenario.Term term : rule.value()) {
            String raw = value(readings, rule, term, context); if (raw == null) return null;
            BigDecimal value = number(raw); if (value == null) { reasons.add(notANumber(term, raw)); return null; }
            BigDecimal times; try { times = term.times().isBlank() ? BigDecimal.ONE : number(ScenarioPlanner.render(term.times(), context)); } catch (IllegalArgumentException missing) { reasons.add(missing.getMessage()); return null; }
            if (times == null) { reasons.add("Term times is not a number"); return null; } sum = sum.add(value.multiply(times));
        }
        return sum;
    }

    private static String text(Readings readings, Scenario.Rule rule, Map<String, String> context) {
        List<String> values = new ArrayList<>();
        for (var term : rule.value()) { String raw = value(readings, rule, term, context); if (raw != null) values.add(readAs(raw)); }
        return String.join(" + ", values);
    }
    /** A value as the server wrote it, plus the number it was taken for when that is not obvious: "1.200 VND (read as 1.2)". */
    public static String readAs(String raw) {
        BigDecimal number = raw.strip().matches("[+-]?\\d+(\\.\\d+)?([eE][+-]?\\d+)?") ? null : number(raw);
        return display(raw) + (number == null ? "" : " (read as " + plain(number) + ")");
    }
    /** Numbers as people write them: a JSON number read as a double comes back as 5.0038E7. */
    static String display(String raw) {
        return raw.matches("[+-]?\\d{1,30}(\\.\\d{1,30})?([eE][+-]?\\d{1,2})?") && raw.matches(".*[.eE].*") ? plain(new BigDecimal(raw)) : raw;
    }
    /** e.g. "balance.sent + received × 25200 of me": all of the sum, or a gain would be blamed on its first value. */
    private static String valueLabel(Scenario.Rule rule, Map<String, String> context) {
        StringBuilder out = new StringBuilder(); String call = "";
        for (Scenario.Term term : rule.value()) {
            if (!out.isEmpty()) out.append(" + ");
            if (!term.call().equals(call) && !term.call().equals(term.get())) out.append(term.call()).append('.'); // "balance", not "balance.balance"
            call = term.call(); out.append(term.get());
            if (!term.times().isBlank()) {
                String times; try { times = ScenarioPlanner.render(term.times(), context); } catch (IllegalArgumentException missing) { times = term.times(); }
                out.append(" × ").append(times);
            }
        }
        return out + " of " + (rule.of() == null || rule.of() == Scenario.Who.ME ? "me" : "other");
    }
    /** Accepted = at least one call of the case was: a refused last call does not undo what the ones before it did. */
    private static boolean applies(Scenario.When when, CaseState state) { return when == Scenario.When.ALWAYS || when == Scenario.When.ACCEPTED && state.accepted || when == Scenario.When.REFUSED && !state.accepted && state.lastStatus >= 400; }
    private static String changed(Scenario.Rule rule, BigDecimal measured) { return rule.measure() == Scenario.Measure.END ? "ended at " + plain(measured) : measured.signum() == 0 ? "did not change" : "changed by " + signed(measured); }
    private static String notANumber(Scenario.Term term, String raw) { return term.call() + "." + term.get() + " is not one number: '" + shorten(raw) + "'"; }
    private static ScenarioResult.Verdict higher(ScenarioResult.Verdict a, ScenarioResult.Verdict b) { return rank(b) > rank(a) ? b : a; }
    private static int rank(ScenarioResult.Verdict v) { return switch (v) { case OK -> 0; case NO_ANSWER -> 1; case CHECK -> 2; case PROVEN -> 3; }; }
    private static String signed(BigDecimal value) { return value.signum() > 0 ? "+" + plain(value) : plain(value); }
    private static String plain(BigDecimal value) { value = value.stripTrailingZeros(); return value.scale() < 0 ? value.setScale(0).toPlainString() : value.toPlainString(); }
    private static String shorten(String value) { value = value.replaceAll("\\s+", " ").strip(); return value.length() <= 60 ? value : value.substring(0, 59) + "…"; }
    private static String shortMessage(Throwable failed) { return shorten(Objects.requireNonNullElse(failed.getMessage(), failed.getClass().getSimpleName())); }
    private static String cut(String value) { value = Objects.requireNonNullElse(value, ""); return value.length() <= TEXT_LIMIT ? value : value.substring(0, TEXT_LIMIT) + "… cut"; }
    private static void checkStopped() { if (Thread.currentThread().isInterrupted()) throw new Stopped(); }
    private static boolean same(InjectRule rule, InjectRule.Target target, String selector) { return rule.target() == target && (target == InjectRule.Target.REQUEST_HEADER ? rule.targetSelector().equalsIgnoreCase(selector) : rule.targetSelector().equals(selector)); }
    private static int index(FlowDefinition flow, String id) { return index(flow.steps(), id); }
    private static int index(List<FlowStep> steps, String id) { for (int i = 0; i < steps.size(); i++) if (steps.get(i).id().equals(id)) return i; throw new IllegalArgumentException("Step is missing"); }
    private static FlowDefinition copy(FlowDefinition flow, List<FlowStep> steps) { return new FlowDefinition(flow.id(), flow.name(), flow.description(), true, steps, flow.rules(), AggregationPlan.disabled(), FlowTriggerConfig.none()); }
    private static FlowDefinition range(FlowDefinition flow, int first, int last) { List<FlowStep> steps = new ArrayList<>(); for (int i = 0; i < flow.steps().size(); i++) steps.add(flow.steps().get(i).withEnabled(i >= first && i <= last && flow.steps().get(i).enabled())); return copy(flow, steps); }
    private static FlowStep copyId(FlowStep s, String id) { return new FlowStep(id, s.name(), s.enabled(), s.notes(), s.requestTemplate(), s.extractRules(), s.injectRules(), s.preconditions(), s.errorStrategy(), s.lastResponseRaw(), s.triggerRule(), s.includeInAggregation(), s.conditionActionRules(), s.sendModeOverride(), s.manualInjectRulesEnabled(), s.targetRule(), s.organizerLog()); }

    private record Vary(String name, String values) { }
    private record Mutation(Scenario.Change change, String stepId, int later, String label, String cell) { }
    /** How one case differs from the others: a changed step, an order of blocks, or neither. */
    private record Variant(String label, String cell, Mutation mutation, List<Integer> order) { }
    private record Prepared(FlowDefinition flow, Map<String, String> variables) { }
    private record CallResult(Map<String, String> outputs, String problem) { }
    private record ValueCall(String function, Map<String, String> args, Scenario.Who who) { }
    private record ValueKey(String function, Map<String, String> args, Scenario.Who who, String result) { }
    private record Readings(Map<ValueKey, String> values, int atRequests, boolean success) { }
    private record StepSent(StepExecutionRecord record, Scenario.Who who, String label) { }
    private record ExpectedStep(String id, String label) { }
    private record CaseOutcome(ScenarioResult result, Map<Integer, BigDecimal> measures, String unchangedFailure, boolean blind, Map<String, String> answers) { }
    private static final class RequestLimit extends RuntimeException { }
    private static final class Stopped extends RuntimeException { }
    private static final class CaseState {
        final RunState run; final Map<String, String> context; final Mutation mutation; final List<Integer> order; final String label; final List<String> problems = new ArrayList<>(), notes = new ArrayList<>(); final List<ScenarioResult.Sent> sent = new ArrayList<>(); final List<StepSent> blockSent = new ArrayList<>(); final List<ExpectedStep> blockExpected = new ArrayList<>(); Map<String, String> borrowed; int lastStatus, focus = -1; boolean stop, focusExact, accepted;
        CaseState(RunState run, Map<String, String> context, Variant variant, String label) { this.run = run; this.context = context; this.mutation = variant.mutation; this.order = variant.order; this.label = label; }
    }
    private static final class RunState {
        final Scenario scenario; final ScenarioSetup setup; final Consumer<ScenarioResult> results; final Consumer<Progress> progress; final Memory memory = new Memory(); int cases; int requests; int runtimeFailures, blind; Map<Integer, BigDecimal> normal = Map.of(); Map<String, String> normalAnswers = Map.of(); Readings after; CaseState current;
        final List<String> warnings = new ArrayList<>(); final Map<Integer, Integer> refusals = new TreeMap<>(); int accepted; boolean steady;
        RunState(Scenario scenario, ScenarioSetup setup, Consumer<ScenarioResult> results, Consumer<Progress> progress) { this.scenario = scenario; this.setup = setup; this.results = results; this.progress = progress; }
        void emit(ScenarioResult result) { current = null; results.accept(result); cases++; }
        void count(CaseState state) { if (state.accepted) accepted++; else if (state.lastStatus > 0) refusals.merge(state.lastStatus, 1, Integer::sum); }
        /** The running case as it is, with everything it sent. */
        void emitUnfinished(String why) {
            CaseState state = current; if (state == null) return;
            emit(new ScenarioResult(cases + 1, state.label, state.mutation == null ? "" : state.mutation.cell, ScenarioResult.Verdict.NO_ANSWER,
                    List.of(why), List.of(), memory.keep(state.sent, true), Math.max(0, state.focus)));
        }
        /** Only when the case had begun to act: reading values alone changes nothing. */
        void emitPartial(String why) {
            if (current != null && !current.blockSent.isEmpty()) emitUnfinished(why + ", after " + current.blockSent.size() + (current.blockSent.size() == 1 ? " request" : " requests") + " of it; the server may have acted on them. No verdict.");
        }
        Summary end(End end, String note) {
            if (accepted == 0 && !refusals.isEmpty()) warnings.addFirst("Every call was refused (" + refusals.entrySet().stream().map(e -> e.getKey() + (e.getValue() > 1 ? " × " + e.getValue() : "")).collect(java.util.stream.Collectors.joining(", "))
                    + "). If a normal call is refused too, nothing was really tested: try the function once under Functions, and check who it runs as.");
            return new Summary(end, cases, requests, note, warnings);
        }
    }
    private static final class Memory {
        long ok, hits;
        List<ScenarioResult.Sent> keep(List<ScenarioResult.Sent> input, boolean hit) { List<ScenarioResult.Sent> out = new ArrayList<>(input.size()); long used = hit ? hits : ok; for (int i = 0; i < input.size(); i++) { var sent = input.get(i); boolean edge = i < 20 || i >= input.size() - 20; long size = sent.request().length() + sent.response().length(); if (!edge || used + size > TEXT_BUDGET) out.add(new ScenarioResult.Sent(sent.step(), sent.who(), sent.status(), "", "", sent.problem(), true, sent.origin())); else { out.add(sent); used += size; } } if (hit) hits = used; else ok = used; return List.copyOf(out); }
    }
}
