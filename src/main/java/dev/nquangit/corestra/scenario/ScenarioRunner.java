package dev.nquangit.corestra.scenario;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.nquangit.corestra.flow.*;
import dev.nquangit.corestra.flow.control.StepActionType;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.WireText;
import dev.nquangit.corestra.http.answer.Answer;
import dev.nquangit.corestra.http.csrf.ActorCsrf;
import dev.nquangit.corestra.http.csrf.CsrfFields;
import dev.nquangit.corestra.http.csrf.CsrfTokens;
import dev.nquangit.corestra.http.inject.InjectionService.MutableHttpRequest;
import dev.nquangit.corestra.http.diff.DiffIgnoreRules;
import dev.nquangit.corestra.http.diff.RawHttpMessage;
import dev.nquangit.corestra.http.extract.ContentDecoding;
import dev.nquangit.corestra.http.inject.RequestMutationResult;
import dev.nquangit.corestra.http.json.JsonPathSelector;
import dev.nquangit.corestra.http.transform.JsonCast;
import dev.nquangit.corestra.intel.flow.OneTimeValues;
import dev.nquangit.corestra.session.SessionCsrf;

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
    final ScenarioPlanner planner;
    /** What is known about functions made of steps without sending anything. */
    public StepsPlan made() { return planner.made(); }
    private final FlowCaller caller;
    private final Answers answers;
    /** This many cases in a row that went nowhere and gave no verdict: nothing can be concluded, so nothing more is sent. */
    private static final int MAX_BLIND = 10;
    /** Pause before values are read a second time, to see whether they move on their own. */
    long settleMillis = 500;
    /** How long the values are watched, once per run, after the first accepted case: some servers book with a delay. */
    long lateMillis = 8_000;
    /** How long after a sign-in a 403 is a refusal and not an ended session. {@code shortcut}: tokens that live shorter are not noticed. */
    private static final long FRESH_MILLIS = 300_000;
    /** Marks the id of a repeated copy of a step. */
    static final String COPY = "-scenario-";

    /** Understands what a server's answer means. */
    @FunctionalInterface
    public interface Answers {
        /** @param sessionProfileId who sent it; blank = as captured */
        Answer read(String sessionProfileId, StepExecutionRecord record);
    }

    /** Answers are understood by their status only. */
    public ScenarioRunner(ScenarioPlanner planner, FlowCaller caller) { this(planner, caller, (profile, record) -> Answer.byStatus(record.responseStatusCode())); }
    public ScenarioRunner(ScenarioPlanner planner, FlowCaller caller, Answers answers) { this(planner, caller, answers, id -> ""); }
    /** @param names name of a session by its id, for the report */
    public ScenarioRunner(ScenarioPlanner planner, FlowCaller caller, Answers answers, java.util.function.UnaryOperator<String> names) { this.planner = planner; this.caller = caller; this.answers = answers; this.names = names; }
    private final java.util.function.UnaryOperator<String> names;
    private volatile java.util.function.Supplier<List<DiffIgnoreRules.Rule>> ignoredEverywhere = List::of;
    /** Fields ignored in every comparison: they are left out, and named, where the other person's answer is compared with mine. */
    public void setIgnoredEverywhere(java.util.function.Supplier<List<DiffIgnoreRules.Rule>> rules) { ignoredEverywhere = Objects.requireNonNull(rules); }
    private static final String NOT_CHECKED = "Not checked: ";
    public enum End { DONE, STOPPED, REQUEST_LIMIT, FAILED }
    /** @param warnings what makes the results as a whole doubtful, e.g. every call was refused; one plain sentence each */
    public record Summary(End end, int cases, int requests, String note, List<String> warnings, @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY) List<CleanUp> cleanUp) {
        public Summary { warnings = List.copyOf(warnings); cleanUp = cleanUp == null ? List.of() : List.copyOf(cleanUp); }
        public Summary(End end, int cases, int requests, String note, List<String> warnings) { this(end, cases, requests, note, warnings, List.of()); }
        public Summary withWarnings(List<String> warnings) { return new Summary(end, cases, requests, note, warnings, cleanUp); }
        public Summary withCleanUp(List<CleanUp> cleanUp) { return new Summary(end, cases, requests, note, warnings, cleanUp); }
        /** Whether rules were left out because nothing was chosen for what they read. */
        public boolean partly() { return warnings.stream().anyMatch(line -> line.startsWith(NOT_CHECKED)); }
        /** Whether anything else makes the results doubtful. */
        public boolean doubtful() { return warnings.stream().anyMatch(line -> !line.startsWith(NOT_CHECKED)); }
        public Summary(End end, int cases, int requests, String note) { this(end, cases, requests, note, List.of()); }
    }
    public record Progress(int cases, int requests, String running) { }
    /**
     * Clean-up of a function made of steps that Stop left out, with all it needs to be made later ({@link #cleanUp}).
     *
     * @param parts the steps to make, as they were then: a change of the function since changes nothing about them
     * @param as    Session profile of who called the function; blank = as captured
     * @param shown what is missing, e.g. "cancel (id = 101)"
     */
    public record CleanUp(String functionId, String function, List<Part> parts, String as, String shown) {
        public CleanUp { parts = parts == null ? List.of() : List.copyOf(parts); as = as == null ? "" : as; shown = shown == null ? "" : shown; function = function == null ? "" : function; }
        /** @param shared what these steps give is for the other parts too; else each part has values of its own, those of one round of a loop */
        public record Part(List<FunctionSteps.Step> steps, Map<String, String> values, boolean shared) {
            public Part { steps = steps == null ? List.of() : List.copyOf(steps); values = values == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(values)); }
        }
    }

    public Summary run(Scenario scenario, ScenarioSetup setup, Consumer<ScenarioResult> results, Consumer<Progress> progress) {
        return run(scenario, setup, null, results, progress);
    }

    /** @param only labels of the cases to run, in the order of the plan (after the normal run, when the scenario has one); null = all */
    public Summary run(Scenario scenario, ScenarioSetup setup, Collection<String> only, Consumer<ScenarioResult> results, Consumer<Progress> progress) { return run(scenario, setup, only, new LinkedHashMap<>(), results, progress); }

    /** @param lists what lists from functions gave ({@link LiveList#text()} → values): those in it are used as they are, the others are read when the run starts and put in */
    public Summary run(Scenario scenario, ScenarioSetup setup, Collection<String> only, Map<String, List<String>> lists, Consumer<ScenarioResult> results, Consumer<Progress> progress) {
        Objects.requireNonNull(results); Objects.requireNonNull(progress);
        ScenarioRunner once = new ScenarioRunner(planner.frozen(), caller, answers, names);
        once.settleMillis = settleMillis; once.lateMillis = lateMillis; once.ignoredEverywhere = ignoredEverywhere;
        ScenarioSetup filled = setup == null ? ScenarioSetup.empty() : setup;
        Summary done = once.runFrozen(scenario, filled, only, lists, results, progress);
        List<String> left = ScenarioPlanner.leftOut(scenario, filled);
        if (left.isEmpty() || done.cases() == 0) return done;
        String unchecked = NOT_CHECKED + "the rules that read " + String.join(" and ", left) + ", because no flow was chosen for " + (left.size() == 1 ? "it" : "them");
        return new Summary(done.end(), done.cases(), done.requests(), done.note(), java.util.stream.Stream.concat(java.util.stream.Stream.of(unchecked), done.warnings().stream()).toList(), done.cleanUp());
    }

    private Summary runFrozen(Scenario whole, ScenarioSetup given, Collection<String> wanting, Map<String, List<String>> lists, Consumer<ScenarioResult> results, Consumer<Progress> progress) {
        var estimate = planner.estimate(whole, given);
        if (!estimate.problems().isEmpty()) return new Summary(End.FAILED, 0, 0, estimate.problems().getFirst());
        Scenario start = ScenarioPlanner.used(whole, given);
        Set<String> only = wanting == null ? null : wanting.stream().map(ScenarioRunner::plain).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        Set<String> gone = new LinkedHashSet<>(only == null ? Set.of() : only);
        RunState run = new RunState(start, given, results, progress, names);
        run.ignore = new DiffIgnoreRules(List.of(), ignoredEverywhere.get()); run.chosen = only != null; run.planned = only == null ? estimate.cases() : only.size();
        run.changingReads.addAll(start.rules().stream().filter(rule -> rule.refuse() == null).flatMap(rule -> rule.value().stream()).map(Scenario.Term::call).filter(name -> planner.decider(name, given) instanceof FlowStep step && ScenarioPlanner.changesState(step)).toList());
        for (String function : java.util.stream.Stream.concat(ScenarioPlanner.flatten(start.run()).stream().map(Scenario.Block::function).filter(Objects::nonNull), run.changingReads.stream()).toList()) {
            FlowStep decider = planner.decider(function, given);
            if (decider != null) run.deciders.put(decider.id(), decider.name());
        }
        try {
            Summary unread = readLists(run, lists);
            if (unread != null) return unread;
            Scenario scenario = run.scenario; ScenarioSetup setup = run.setup; boolean many = ScenarioPlanner.longLists(scenario, ScenarioPlanner.inputValues(scenario, setup)), recheck = ScenarioPlanner.rechecks(scenario, setup), refusedAgain = false;
            String unreadable = readFirst(run);
            if (unreadable != null) return run.end(End.FAILED, unreadable);
            List<Vary> varies = varies(scenario.run());
            Iterable<Map<String, String>> combinations = combinations(varies, ScenarioPlanner.inputValues(scenario, setup));
            Iterable<Variant> variants = variants(scenario, setup);
            boolean mutates = ScenarioPlanner.mutation(scenario) != null, worked = false;
            String failed = null;
            for (Map<String, String> values : combinations) {
                if (mutates) { // what the unchanged flow does with these very values is what the changes are compared with
                    String label = caseLabel(values, varies, UNCHANGED);
                    boolean wanted = false;
                    if (only != null) {
                        for (Variant variant : variants) { String one = caseLabel(values, varies, variant); wanted |= only.contains(one); gone.remove(one); }
                        if (!wanted && !only.contains(label)) continue;
                    }
                    gone.remove(label); run.done++;
                    String broken;
                    CaseOutcome normal = null;
                    try { normal = executeCase(run, values, UNCHANGED, label, true); run.emit(normal.result); broken = normal.unchangedFailure; }
                    catch (RequestLimit | Stopped ended) { throw ended; }
                    catch (RuntimeException unexpected) {
                        if (Thread.currentThread().isInterrupted()) throw new Stopped();
                        broken = unexpected(unexpected); run.emitUnfinished(broken);
                    }
                    if (broken != null) {
                        if (failed == null) failed = broken;
                        if (many && refusedAgain) return run.end(End.FAILED, "The unchanged flow stopped working, with these values and with the ones before. " + broken + run.notTried());
                        if (++run.failedNormal >= MAX_BLIND) return run.end(End.FAILED, !worked ? failed : "The unchanged flow did not work " + MAX_BLIND + " times in a row, so nothing more was sent. " + broken);
                        continue;
                    }
                    worked = true; refusedAgain = false; run.failedNormal = run.blind = 0;
                    run.normal = normal.measures; run.normalSteps = normal.steps;
                    if (only != null && !wanted) continue;
                }
                for (Variant variant : variants) {
                    String label = caseLabel(values, varies, variant);
                    if (only != null && !only.contains(label)) continue;
                    gone.remove(label);
                    if (run.done++ >= ScenarioPlanner.MAX_CASES) return run.end(End.FAILED, "A scenario may contain at most " + ScenarioPlanner.MAX_CASES + " cases");
                    try {
                        CaseOutcome outcome = executeCase(run, values, variant, label, false); boolean together = !run.current.bursts.isEmpty() || run.current.calls.stream().anyMatch(call -> call.atOnce > 0);
                        boolean observed = outcome.result.verdict() == ScenarioResult.Verdict.OBSERVED; Set<String> odd = !observed && outcome.result.verdict() != ScenarioResult.Verdict.CHECK ? Set.of()
                                : run.current.calls.stream().filter(call -> call.decision.is(Answer.Meaning.UNCLEAR) && (observed || call.at != null && call.at.record.responseStatusCode() == 500)).map(Call::key).collect(java.util.stream.Collectors.toSet());
                        run.emit(outcome.result);
                        if (outcome.whole) run.blamed.values().removeIf(outcome.called::containsAll); else if (!odd.isEmpty()) run.blamed.put(outcome.result, odd);
                        if (outcome.whole) run.unconfirmed.values().removeIf(outcome.called::containsAll); else if (!outcome.refusal.isEmpty()) run.unconfirmed.put(outcome.result, outcome.refusal);
                        boolean stays = !recheck || together || outcome.result.verdict() != ScenarioResult.Verdict.PROVEN || again(run, values, variant, label, outcome.result); // calls at the same time go another way each time, so not breaking again says nothing
                        Good once = new Good(label, stays, when -> confirm(run, values, variant, label, outcome.called, outcome.result, when)), had = run.good.get(outcome.called);
                        if (outcome.whole && !mutates && (fine(outcome.result) || had == null || stays && !had.stays)) run.good.put(outcome.called, once); // a finding is sent again only when nothing better was accepted; one that did not go through again as well: the refusals after it rest on it
                        run.runtimeFailures = 0;
                        run.blind = outcome.blind ? run.blind + 1 : 0;
                        if (run.blind >= MAX_BLIND) return run.end(End.FAILED, MAX_BLIND + " cases in a row went nowhere, so nothing more was sent. The last one: " + outcome.result.reasons().getFirst());
                    } catch (RequestLimit | Stopped ended) { throw ended; }
                    catch (RuntimeException unexpected) {
                        if (Thread.currentThread().isInterrupted()) throw new Stopped();
                        run.emitUnfinished(unexpected(unexpected));
                        if (++run.runtimeFailures >= 3) return run.end(End.FAILED, "Three cases failed unexpectedly in a row: " + shortMessage(unexpected));
                    }
                    if (many && !mutates && run.done % ScenarioPlanner.LONG_LIST == 0 && run.done < run.planned && confirm(run, "After " + run.done + " cases: "))
                        return run.end(End.FAILED, "A case that had been accepted was not accepted any more after " + run.done + " cases" + run.notTried());
                }
                if (mutates) refusedAgain = confirm(run, values, UNCHANGED, caseLabel(values, varies, UNCHANGED), null, null, AT_END);
            }
            confirm(run, AT_END);
            String lost = gone.isEmpty() ? "" : "This scenario no longer has the case" + (gone.size() == 1 ? " " : "s ") + String.join(", ", gone);
            if (only != null && gone.size() == only.size()) return run.end(End.FAILED, lost);
            if (!lost.isEmpty()) run.warnings.add(lost);
            if (mutates && !worked) return run.end(End.FAILED, failed);
            checkStopped(); // in the clean-up of the last case
            if (failed != null) run.warnings.add("With some values the unchanged flow did not work, so no change was tried with them. " + failed);
            watchLateChanges(run);
            return run.end(End.DONE, "");
        } catch (RequestLimit limit) {
            run.emitPartial(limit.what + " was reached" + MIDDLE);
            return run.end(End.REQUEST_LIMIT, limit.getMessage());
        } catch (Stopped stopped) {
            run.emitPartial("Stopped" + MIDDLE);
            Thread.currentThread().interrupt();
            return run.end(End.STOPPED, "Stopped");
        } catch (RuntimeException failed) {
            if (Thread.currentThread().isInterrupted()) return run.end(End.STOPPED, "Stopped");
            run.emitUnfinished(unexpected(failed));
            return run.end(End.FAILED, "Nothing more was sent: " + unexpected(failed));
        }
    }

    private static String unexpected(RuntimeException failed) { return "An unexpected error ended this case: " + shortMessage(failed); }

    /** Starts the label of a case that is run once more in the end, to see whether the refusals before it prove anything. */
    public static final String AT_END = "At the end: ";

    /** The same in the middle of a long list. */
    private static final java.util.regex.Pattern CONTROL = java.util.regex.Pattern.compile("^(?:" + AT_END + "|After \\d+ cases: )");
    /** Whether a row is such a case, and its label without that. */
    static boolean control(String label) { return CONTROL.matcher(label).find(); }
    static String plain(String label) { return CONTROL.matcher(label).replaceFirst(""); }

    /** Runs again what was accepted, for the refusals since. True = one of them was not accepted any more. */
    private static boolean confirm(RunState run, String when) {
        boolean failed = false;
        for (Set<String> called : run.goodOnes()) failed |= run.good.get(called).once.test(when);
        return failed;
    }

    /** A run looks at this many broken cases once more. */
    static final int MAX_AGAIN = 50;
    static final String NOT_AGAIN = "Broken once, but not when it was run again", BROKEN_AGAIN = "Broken again when run once more";

    /** Runs a case that broke a rule once more, on its own: what does not happen again is for a person to judge. False = it did not go through again. */
    private boolean again(RunState run, Map<String, String> values, Variant variant, String label, ScenarioResult first) {
        if (run.again == MAX_AGAIN) { run.again++; run.listNote += (run.listNote.isEmpty() ? "" : "; ") + "Only the first " + MAX_AGAIN + " cases that broke a rule were run once more"; }
        if (run.again > MAX_AGAIN) { List<String> reasons = new ArrayList<>(first.reasons()); reasons.add("Not run once more: that was done for " + MAX_AGAIN + " cases before it"); run.replace(with(first, first.verdict(), reasons)); return true; }
        run.again++;
        List<String> reasons = new ArrayList<>(first.reasons()); CaseOutcome second;
        run.mayBeLate = first.values().stream().anyMatch(value -> !value.before().equals(value.after()));
        try { second = executeCase(run, values, variant, label, false); }
        catch (RuntimeException ended) {
            boolean stopped = ended instanceof Stopped || Thread.currentThread().isInterrupted(); CaseState state = run.current; run.current = null;
            reasons.add("It was not run once more to the end: " + (stopped ? "the run was stopped" : ended instanceof RequestLimit limit ? limit.what + " was reached" : shortMessage(ended)));
            run.replace(both(with(first, first.verdict(), reasons), state == null ? List.of() : run.keep(state, true)));
            if (stopped) throw ended instanceof Stopped ? ended : new Stopped();
            if (ended instanceof RequestLimit) throw ended;
            return true;
        } finally { run.mayBeLate = false; }
        ScenarioResult row = second.result, merged; run.current = null; run.resting.remove(row.number());
        if (row.verdict() == ScenarioResult.Verdict.PROVEN) {
            boolean same = Allowed.again(first, row); reasons.add(BROKEN_AGAIN);
            if (!same) row.reasons().stream().filter(line -> !first.reasons().contains(line)).forEach(line -> reasons.add("The second time: " + line));
            merged = with(first, first.verdict(), reasons); if (!same) merged = merged.withFindings(java.util.stream.Stream.concat(first.findings().stream(), row.findings().stream()).distinct().toList());
        } else if (row.verdict() == ScenarioResult.Verdict.NO_ANSWER) { // the second run shows nothing, so it takes nothing back
            reasons.add("It could not be checked by running it once more: " + (row.reasons().isEmpty() ? "it has no verdict" : row.reasons().getFirst())); merged = with(first, first.verdict(), reasons);
        } else {
            reasons.addFirst("The second time: " + (row.reasons().isEmpty() ? "nothing was found" : row.reasons().getFirst())); reasons.addFirst(NOT_AGAIN);
            if (run.setup.before().isBlank()) reasons.add("If the case uses something up, such as a one-time code, choose a function under “Reset” that puts it back, and run it again");
            merged = with(first, ScenarioResult.Verdict.CHECK, reasons);
        }
        String open = !first.open().isBlank() ? first.open() : row.verdict() == ScenarioResult.Verdict.NO_ANSWER ? "" : row.open();
        ScenarioResult shown = both(merged.withOpen(run.movedLater.contains(first.number()) ? RunState.LATE : open), row.sent());
        run.quietRows.computeIfPresent(label, (any, old) -> new ArrayList<>(List.of(shown)));
        run.replace(shown);
        return second.whole;
    }
    /** The row with the requests of its second run after its own. */
    private static ScenarioResult both(ScenarioResult row, List<ScenarioResult.Sent> second) {
        return row.withSent(java.util.stream.Stream.concat(row.sent().stream(), second.stream().map(sent -> sent.named(sent.step() + " · run again"))).toList());
    }

    /**
     * A refusal proves nothing when the unchanged flow would be refused by now as well, e.g. because a coupon is used up. Unless a later
     * case went through, one that worked is therefore run once more; when it fails, the OK of the refusals before it is taken back.
     *
     * @param called what the case calls, which is all it can answer for; null = the unchanged flow
     * @param first  what it was before; null = the unchanged flow. When that was not OK, what it did then may be why it is refused now, so the refusals before it are for a person to judge
     * @param when   starts its label: {@link #AT_END}, or after how many cases
     * @return whether it did not work any more
     */
    private boolean confirm(RunState run, Map<String, String> values, Variant variant, String label, Set<String> called, ScenarioResult first, String when) {
        boolean end = when.equals(AT_END); String then = Character.toLowerCase(when.charAt(0)) + when.substring(1, when.indexOf(':'));
        boolean normal = called == null, fine = first == null || fine(first); run.first = first;
        List<ScenarioResult> open = run.unconfirmed.entrySet().stream().filter(row -> normal || called.containsAll(row.getValue())).map(Map.Entry::getKey).toList();
        java.util.function.Supplier<List<ScenarioResult>> failed = () -> run.blamed.entrySet().stream().filter(row -> normal || called.containsAll(row.getValue())).map(Map.Entry::getKey).toList();
        if (open.isEmpty() && failed.get().isEmpty()) return false; // it could not answer for any of them
        String count = open.isEmpty() ? "" : ", so the refusals before it count";
        CaseOutcome again;
        try { again = executeCase(run, values, variant, when + label, normal); }
        catch (RequestLimit limit) {
            run.emitPartial(limit.what + " was reached" + MIDDLE);
            run.unconfirmed(limit.getMessage());
            if (!end) throw limit;
            return false;
        }
        List<ScenarioResult> blamed = failed.get(); // some may have got another reason meanwhile
        open.forEach(run.unconfirmed::remove);
        blamed.forEach(run.blamed::remove);
        String name = normal ? "the unchanged flow" : "“" + label + "”";
        ScenarioResult row = again.result;
        if (first != null && Allowed.again(first, row)) { // one fault is one finding, and is allowed at one place
            List<String> reasons = new ArrayList<>(again.whole ? List.of() : row.reasons()); reasons.addFirst((again.whole ? "Accepted again" + count + ". " : "") + SAID + name);
            if (again.whole && !row.open().isBlank()) reasons.add(row.open());
            row = new ScenarioResult(row.number(), row.label(), row.cell(), row.open().isBlank() ? ScenarioResult.Verdict.OK : ScenarioResult.Verdict.NO_ANSWER, reasons, row.values(), row.sent(), row.focus()).withTried(row.tried()).withPath(row.path());
        } else if (again.whole) {
            List<String> reasons = new ArrayList<>(row.reasons()); reasons.addFirst("Run once more to see whether " + name + " still works: it does" + count);
            row = with(row, row.verdict(), reasons);
        }
        if (again.whole) {
            run.emit(row);
            ScenarioResult shown = row; run.quietRows.computeIfPresent(row.label(), (any, old) -> new ArrayList<>(List.of(shown)));
            return false;
        }
        run.resting.remove(row.number()); run.quietRows.remove(row.label());
        run.emit(with(row, fine(row) ? ScenarioResult.Verdict.NO_ANSWER : row.verdict(), row.reasons().stream().map(line -> line.replace("does not work yet", "does not work any more")).toList()));
        String why = again.refused != null ? name + " was refused as well when it was run again " + then + " (" + again.refused + "), so " + (run.block == null ? "" : run.block + " and that may still hold, or ") + "the server may refuse everything by now (a firewall or a limit), or something it needs may be used up, such as a one-time code. Under “Reset”, choose a function that puts it back"
                : name + " did not work either when it was run again " + then + " (" + row.reasons().getFirst() + ")";
        for (ScenarioResult each : open) {
            List<String> reasons = new ArrayList<>(each.reasons()); reasons.addFirst("Its refusal proves nothing: " + why);
            run.replace(with(each, fine || !end ? ScenarioResult.Verdict.NO_ANSWER : ScenarioResult.Verdict.CHECK, reasons));
        }
        for (ScenarioResult each : blamed) { // they stay what they are, but the value may not be why
            List<String> reasons = new ArrayList<>(each.reasons()); reasons.add(1, "The value may not be the reason: " + why);
            run.replace(with(each, each.verdict(), reasons));
        }
        return true;
    }

    /** Nothing was found in it and nothing is open. */
    private static boolean fine(ScenarioResult row) { return row.verdict() == ScenarioResult.Verdict.OK || row.verdict() == ScenarioResult.Verdict.OBSERVED; }
    private static final String SAID = "What was found in it is said at ";
    /** A case that was accepted, to be run once more later ({@code when}); true = it did not work any more. {@code stays} = it is not known to have failed since. */
    private record Good(String label, boolean stays, java.util.function.Predicate<String> once) { }

    private static ScenarioResult with(ScenarioResult row, ScenarioResult.Verdict verdict, List<String> reasons) {
        return row.judged(verdict, reasons);
    }

    static final String MIDDLE = " in the middle of this case";
    static final String NORMAL_RUN = "Normal run";
    /** How the label of an unchanged run ends. */
    public static final String NORMAL = NORMAL_RUN;
    private static final Variant UNCHANGED = new Variant(NORMAL_RUN, "", null, List.of());

    /** Names of the first {@code max} cases a run would make, in order; sends nothing. */
    public List<String> cases(Scenario scenario, ScenarioSetup setup, int max) {
        List<String> names = new ArrayList<>();
        boolean mutates = ScenarioPlanner.mutation(scenario) != null;
        List<Vary> varies = varies(scenario.run());
        Iterable<Variant> variants = variants(scenario, setup);
        for (Map<String, String> values : combinations(varies, ScenarioPlanner.inputValues(scenario, setup))) {
            if (mutates && names.size() < max) names.add(caseLabel(values, varies, UNCHANGED));
            for (Variant variant : variants) {
                if (names.size() >= max) return names;
                names.add(caseLabel(values, varies, variant));
            }
        }
        return names;
    }

    /**
     * One case as a flow that can be continued by hand; sends nothing.
     *
     * @throws IllegalArgumentException when the scenario cannot run or has no such case (any more)
     */
    public CaseFlow caseFlow(Scenario whole, ScenarioSetup setup, String row) { return caseFlow(whole, setup, Map.of(), row); }
    public CaseFlow caseFlow(Scenario asked, ScenarioSetup settings, Map<String, List<String>> lists, String row) { return caseFlow(asked, settings, lists, row, List.of()); }
    /**
     * @param lists what the lists of the run the case is from gave
     * @param path  which way its functions made of steps went ({@link ScenarioResult#path()})
     */
    public CaseFlow caseFlow(Scenario asked, ScenarioSetup settings, Map<String, List<String>> lists, String row, List<ScenarioResult.Turn> path) {
        var filled = ScenarioPlanner.filled(asked, settings, lists); Scenario whole = filled.scenario(); ScenarioSetup setup = filled.setup();
        CaseFlow.Recorder recorder = new CaseFlow.Recorder();
        ScenarioRunner dry = new ScenarioRunner(planner.frozen(), recorder, (person, record) -> Answer.byStatus(record.responseStatusCode()), names);
        return dry.madeFlow(whole, setup, plain(row), recorder, path);
    }

    private CaseFlow madeFlow(Scenario whole, ScenarioSetup setup, String label, CaseFlow.Recorder recorder, List<ScenarioResult.Turn> path) {
        var estimate = planner.estimate(whole, setup);
        if (!estimate.problems().isEmpty()) throw new IllegalArgumentException(estimate.problems().getFirst());
        Scenario scenario = ScenarioPlanner.used(whole, setup);
        List<Vary> varies = varies(scenario.run());
        List<Variant> variants = new ArrayList<>(); variants(scenario, setup).forEach(variants::add);
        if (ScenarioPlanner.mutation(scenario) != null) variants.addFirst(UNCHANGED);
        for (Map<String, String> values : combinations(varies, ScenarioPlanner.inputValues(scenario, setup))) for (Variant variant : variants) {
            if (!caseLabel(values, varies, variant).equals(label)) continue;
            Map<String, String> context = new LinkedHashMap<>(ScenarioPlanner.inputValues(scenario, setup)); context.putAll(values);
            CaseState state = new CaseState(new RunState(scenario, setup, ignored -> { }, ignored -> { }, names), context, variant, label);
            state.replay = new java.util.ArrayDeque<>(path.stream().filter(turn -> turn.took() != null).toList());
            if (path.isEmpty() && ScenarioPlanner.flatten(scenario.run()).stream().anyMatch(block -> block.function() != null && project(state, block.function()).ofSteps())) throw new IllegalArgumentException("Nothing says which way this case went through its functions made of steps. Run the test again, then open the case from its results");
            if (variant.mutation != null && (variant.mutation.change == Scenario.Change.SKIP || variant.mutation.change == Scenario.Change.BORROW)) recorder.skipped = variant.mutation.stepId;
            List<String> left = new ArrayList<>(); state.later = new java.util.ArrayDeque<>(); boolean halted = false;
            try {
                if (variant.mutation != null && variant.mutation.change == Scenario.Change.BORROW) prepareBorrow(state);
                executeBlocks(scenario.run(), state);
            } catch (RequestLimit limit) { left.add("Only the requests before the limit of the test are here: " + limit.getMessage()); }
            catch (Stopped stopped) { left.add("The run was stopped in the middle of this case. Only the requests before that are here"); halted = true; }
            cleanUpAfter(state, halted);
            if (state.answered.isEmpty()) throw new IllegalArgumentException(state.problems.isEmpty() ? "This case sends nothing" : state.problems.getFirst());
            if (state.stop && !state.problems.isEmpty()) left.add("Not every call is here: " + state.problems.getLast());
            if (state.notes.contains(REPEAT_ONCE)) left.add(REPEAT_ONCE);
            for (Burst burst : state.bursts) left.add(burst.calls.size() + " calls were sent at the same time. Here they are sent one after another");
            if (!setup.before().isBlank()) left.add(planner.projectFunction(setup.before()).map(ProjectFunction::name).orElse("A function") + " ran before the case. It is not part of this flow: run it yourself when it is needed");
            return CaseFlow.of(scenario.name() + " · " + label, "Made from a case of a scenario test.", state.answered, recorder, planner::manual, setup, names, left);
        }
        throw new IllegalArgumentException("The test has no case “" + label + "” now");
    }

    private Iterable<Variant> variants(Scenario scenario, ScenarioSetup setup) {
        Scenario.Block mutate = ScenarioPlanner.mutation(scenario);
        Scenario.Block orders = ScenarioPlanner.flatten(scenario.run()).stream().filter(b -> b.kind() == Scenario.Block.Kind.ORDERS).findFirst().orElse(null);
        return mutate != null ? mutations(mutate, setup).stream().map(m -> new Variant(m.label, m.cell, m, List.of())).toList()
                : orders != null ? orderVariants(scenario, orders, ScenarioPlanner.inputValues(scenario, setup))
                : List.of(new Variant("", "", null, List.of()));
    }

    /** Label of the row a run has when it could not begin with its cases. */
    public static final String NOTHING = "Nothing was tested";

    /** Reads every list of the run once and writes its values where they are asked for. Null = done, else how the run ended: shown as a row of its own, with what was sent. */
    private Summary readLists(RunState run, Map<String, List<String>> lists) {
        List<LiveList> all = ScenarioPlanner.lists(run.scenario, ScenarioPlanner.inputValues(run.scenario, run.setup));
        if (all.isEmpty()) return null;
        CaseState state = run.current = new CaseState(run, Map.of(), new Variant("", "", null, List.of()), NOTHING); Map<String, List<String>> used = new LinkedHashMap<>(); List<String> notes = new ArrayList<>(); String problem = null;
        for (LiveList list : all) {
            List<String> values = lists.get(list.text());
            if (values == null) try {
                if (!run.putBack) { problem = putBack(state); run.putBack = true; if (problem != null) break; }
                ProjectFunction from = planner.source(list, run.scenario, run.setup).function(); FlowStep changes = from == null ? null : planner.decider(from); if (changes != null && ScenarioPlanner.changesState(changes)) run.deciders.put(changes.id(), changes.name());
                ListRead read = read(state, list);
                if (!read.problem().isEmpty()) { problem = read.problem(); break; }
                lists.put(list.text(), values = read.values()); String left = read.left(); if (!left.isEmpty()) notes.add(list.shown() + ": " + left);
            } catch (RequestLimit limit) {
                run.emitUnfinished(limit.what + " was reached while " + list.shown() + " was read"); return run.end(End.REQUEST_LIMIT, limit.getMessage());
            }
            used.put(list.text(), values);
        }
        if (problem == null) {
            Map<String, String> inputs = ScenarioPlanner.inputValues(run.scenario, run.setup);
            for (Scenario.Block block : ScenarioPlanner.flatten(run.scenario.run())) if (block.vary() != null) for (LiveList list : ScenarioPlanner.lists(block, inputs)) if (list.as() != Scenario.Who.ME) {
                var source = planner.source(list, run.scenario, run.setup); String captured = planner.asCaptured(source.function(), source.passed(), List.of());
                if (!captured.isEmpty()) run.unsure.add(new Unsure(block.oneCase() ? "" : block.vary(), Set.copyOf(used.get(list.text())), "This is for you to judge: the list " + list.shown() + " was read" + list.as().as() + ", but with " + captured + ", so its values may not be theirs"));
            }
            var filled = ScenarioPlanner.filled(run.scenario, run.setup, used); run.scenario = filled.scenario(); run.setup = filled.setup(); run.listNote = String.join("; ", notes);
            var now = planner.estimate(run.scenario, run.setup); List<String> problems = now.problems(); if (!run.chosen) run.planned = now.cases(); // the values may be too many, or not what a calculation needs
            if (problems.isEmpty()) { run.current = null; return null; }
            problem = "With the values that were read: " + problems.getFirst();
        }
        run.emitUnfinished(problem);
        return run.end(End.FAILED, NOTHING + ". " + problem);
    }

    /**
     * What a list from a function gave.
     *
     * @param values  each once, none of them blank
     * @param leftOut how many were blank or there already
     * @param over    how many more there were than the list may have
     * @param one     it was no JSON list, so all of it is one value
     * @param sent    the requests that read it
     * @param problem why it cannot be used, or blank
     */
    public record ListRead(List<String> values, int leftOut, int over, boolean one, List<ScenarioResult.Sent> sent, String problem) {
        private ListRead(int leftOut, List<ScenarioResult.Sent> sent, String problem) { this(List.of(), leftOut, 0, false, sent, problem); }
        /** What of the answer is not used, or blank. */
        public String left() {
            return one ? "what it gave is no JSON list, so all of it is one value" : (leftOut == 0 ? "" : leftOut + " blank or double value" + (leftOut == 1 ? " was" : "s were") + " left out") + (leftOut > 0 && over > 0 ? ", " : "") + (over == 0 ? "" : "only the first " + values.size() + " of " + (values.size() + over) + " are used");
        }
    }

    /** Reads a list now, as a run of this test would. Sends real requests and blocks; an interrupt stops it. Never throws. */
    public ListRead readList(LiveList list, Scenario scenario, ScenarioSetup setup) {
        CaseState state = new CaseState(new RunState(scenario, setup, ignored -> { }, ignored -> { }, names), Map.of(), new Variant("", "", null, List.of()), "");
        String problem;
        try { return read(state, list); }
        catch (Stopped stopped) { Thread.currentThread().interrupt(); problem = "Stopped"; }
        catch (RequestLimit limit) { problem = "Request limit reached"; }
        catch (RuntimeException failed) { problem = shortMessage(failed); }
        return new ListRead(0, List.copyOf(state.sent), problem);
    }

    private ListRead read(CaseState state, LiveList list) {
        ScenarioPlanner.ListSource source = planner.source(list, state.run.scenario, state.run.setup); int from = state.sent.size(), answered = state.answered.size();
        if (!source.problem().isEmpty()) return new ListRead(0, List.of(), source.problem());
        CallResult called = callFunction(state, new Scenario.Fn(list.function(), List.of(), List.of(list.result()), ""), source.function(), source.passed(), Map.of(), list.as(), null, true);
        String gave = list.function() + " gave no " + list.result(), text = called.outputs.get(list.result());
        String problem = called.steps != null ? called.problem : tryProblem(state, planner.flow(source.function()).orElseThrow(), source.function(), called.problem, state.answered);
        if (called.steps != null) { if (problem.isEmpty() && text == null) problem = called.steps.unread(source.passed().name(list.result())); }
        else if (problem.isEmpty() && text != null && !text.isBlank()) problem = unread(state, source.function(), source.passed(), list.result(), state.answered.subList(answered, state.answered.size())).replaceFirst("^: ", "");
        List<ScenarioResult.Sent> sent = List.copyOf(state.sent.subList(from, state.sent.size()));
        if (!problem.isEmpty()) return new ListRead(0, sent, gave + ": " + problem);
        List<String> items = text == null ? List.of() : listed(text), all = items == null ? List.of(text) : items;
        if (items == null && text.stripLeading().startsWith("[")) return new ListRead(0, sent, gave + ": it starts like a JSON list, but cannot be read as one: " + (text.length() <= 60 ? text : text.substring(0, 60) + "…"));
        List<String> values = all.stream().filter(value -> !value.isBlank()).distinct().toList();
        if (values.isEmpty()) return new ListRead(all.size(), sent, gave + " (" + state.lastAnswer.shown() + ")");
        int most = list.limit() > 0 ? Math.min(list.limit(), values.size()) : values.size();
        return new ListRead(values.subList(0, most), all.size() - values.size(), values.size() - most, items == null, sent, most <= ScenarioPlanner.MAX_VALUES ? "" : list.shown() + " gave " + most + " values, and a list may have at most " + ScenarioPlanner.MAX_VALUES + ". Use only the first of them: each(" + list.shown() + " up to " + ScenarioPlanner.MAX_VALUES + ")");
    }

    /** The items of a JSON array; null = it is none. */
    static List<String> listed(String text) {
        JsonNode all;
        try { all = LIST.readTree(text); } catch (com.fasterxml.jackson.core.JsonProcessingException plain) { return null; }
        if (all == null || !all.isArray()) return null;
        List<String> values = new ArrayList<>(all.size());
        for (JsonNode each : all) values.add(each.isNull() ? "" : each.isBigDecimal() ? Math.abs((long) each.decimalValue().scale()) > 100 ? each.decimalValue().toString() : each.decimalValue().toPlainString() : each.isValueNode() ? each.asText() : each.toString());
        return values;
    }
    /** Numbers as they were written, and nothing after the array. 1e500000000 is no text of 500 million digits. */
    private static final com.fasterxml.jackson.databind.ObjectReader LIST = new ObjectMapper().setNodeFactory(com.fasterxml.jackson.databind.node.JsonNodeFactory.withExactBigDecimals(true)).reader()
            .with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    /** Reads the values once before anything is changed: null = they can be judged, else why not (shown as a row of its own). */
    private String readFirst(RunState run) {
        Map<String, String> inputs = ScenarioPlanner.inputValues(run.scenario, run.setup);
        List<Scenario.Rule> rules = run.scenario.rules().stream().filter(rule -> rule.refuse() == null).toList();
        // A read that needs a value of a case (e.g. an id under test) can only be made inside that case.
        if (rules.isEmpty() || rules.stream().flatMap(rule -> rule.with().values().stream()).anyMatch(text -> !renders(text, inputs))) return null;
        CaseState state = run.current = new CaseState(run, inputs, new Variant("", "", null, List.of()), "Read values first");
        String notReset = run.putBack ? null : putBack(state);
        if (notReset != null) {
            run.emitUnfinished(notReset);
            return "Nothing was tested. " + notReset;
        }
        Readings first = readValues(state, false);
        rules.forEach(rule -> run.readsLikeItsLimit(rule, inputs));
        for (Scenario.Rule rule : rules) for (Scenario.Term term : rule.value()) {
            String raw = value(first, rule, term, inputs);
            if (raw != null && !rule.must().text() && run.number(keyOf(rule, term, inputs), raw) == null) state.problems.add(notANumber(term, raw));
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
        if (function.ofSteps()) {
            StepsRun steps = new StepsRun(this, state, function, ScenarioPlanner.people(state.run.scenario, false).getFirst(), false, false, false, null);
            state.suffix = " · before the case"; try { steps.run(Map.of()); } finally { state.suffix = ""; }
            return steps.problem.isBlank() ? null : "Before each case, " + function.name() + " did not work: " + steps.problem;
        }
        Prepared prepared = prepare(planner.flow(function).orElseThrow(), new Scenario.Fn(function.name(), List.of(), List.of(), ""),
                function, new ScenarioSetup.Passed(function.id(), Map.of()), Map.of());
        var called = invoke(state, prepared.flow, ScenarioPlanner.people(state.run.scenario, false).getFirst(), prepared.variables, false, " · before the case");
        Answer answer = state.lastAnswer;
        // An answer rule that knows nothing about this request is no reason to stop; a refusal, a lost session or an error is.
        boolean worked = answer.is(Answer.Meaning.ACCEPTED) || answer.is(Answer.Meaning.UNCLEAR) && !called.records().isEmpty() && called.records().getLast().responseStatusCode() < 400;
        if (called.problem().isBlank() && worked) return null;
        return "Before each case, " + function.name() + " did not work: " + (!called.problem().isBlank() ? called.problem() : answer.is(Answer.Meaning.NO_ANSWER) ? "the server did not answer"
                : (answer.is(Answer.Meaning.REFUSED) ? "it was refused with " : "it answered ") + answer.shown());
    }

    /** The values once more after the last case: a late change would have been blamed on the next case, or on none. */
    private void watchLateChanges(RunState run) {
        if (!run.steady || run.after == null || !run.after.success || run.after.atRequests != run.requests) return;
        waitForQuiet(run, "Read values again");
        try { moved(run, "after the last case had been judged", "The server may work with a delay: raise the wait under Limits and test again."); }
        catch (RequestLimit limit) { run.warnings.add("The request limit left no room to check for late changes"); }
    }

    /** Waits until no case can change a value any more that was accepted without moving one. */
    private void waitForQuiet(RunState run, String label) {
        if (run.quietCases().isEmpty()) return;
        run.progress.accept(new Progress(run.cases, run.requests, label + " · waiting for late changes of " + run.quiet()));
        pause(lateMillis - (System.nanoTime() - run.quiet.values().stream().max(Long::compare).orElseThrow()) / 1_000_000);
    }

    /** Whether the values stay the same without a request in between; else a warning is added. */
    private boolean moved(RunState run, String when, String advice) {
        pause(settleMillis);
        CaseState state = run.current = new CaseState(run, ScenarioPlanner.inputValues(run.scenario, run.setup), new Variant("", "", null, List.of()), "Read values again");
        Readings again = readValues(state, true);
        boolean steady = true;
        for (var entry : run.after.values.entrySet()) {
            String now = again.values.get(entry.getKey());
            if (!other(run, entry.getKey(), entry.getValue(), now)) continue;
            steady = false; run.restless.add(entry.getKey());
            run.warnings.add(entry.getKey().function + "." + entry.getKey().result + " changed on its own " + when + ": " + display(entry.getValue()) + " → " + display(now) + ". " + advice);
        }
        if (!steady) run.doubtQuiet();
        if (again.success) run.after = again;
        return steady;
    }

    /** Whether every value of the text is there, be it one nobody can calculate with. */
    static boolean renders(String text, Map<String, String> values) {
        try { ScenarioPlanner.render(text, values); return true; } catch (Calculation.Bad bad) { return true; } catch (IllegalArgumentException missing) { return false; }
    }

    static void pause(long millis) {
        if (millis > 0) try { Thread.sleep(millis); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new Stopped(); }
    }

    private static final java.util.regex.Pattern NUMBER = java.util.regex.Pattern.compile(
            "(?:\\d{1,3}(?:([ \\u00a0\\u202f'\u2019.,])\\d{3})(?:\\1\\d{3})*+(?!\\d)|\\d+)(?:[.,]\\d+)?(?:[eE][+-]?\\d+)?(?![\\d])");

    /**
     * The one number in a text ("1.234,56 €" = 1234.56, "-$5" = -5); null when there is none, or more than one.
     * A single comma before three digits groups thousands. A single dot there does so in a currency without decimals ("950.000 đ"), and
     * is a decimal point in one with three of them and in a bare number. With any other unit nobody can tell: null. People see how a
     * value was read.
     *
     * @param dots what other readings of this value showed: true = its dots group thousands, false = they start the decimals, null = nothing
     */
    static BigDecimal number(String raw, Boolean dots) {
        if (raw == null || raw.length() > 200) return null;
        // "-R$\u00a05,00" is how a browser writes -R$ 5,00; an en dash right before a number is its sign, with a space after it a separator
        String text = raw.replaceAll("[\u200e\u200f\u061c]", "").replaceAll("\\p{Zs}", " ").strip().replace('\u2212', '-').replaceAll("\u2013(?=\\p{Sc}?\\d)", "-");
        var found = NUMBER.matcher(text);
        if (!found.find()) return null;
        String number = found.group(), before = text.substring(0, found.start()), after = text.substring(found.end());
        if (found.find()) return null;
        String exponent = "";
        int e = Math.max(number.indexOf('e'), number.indexOf('E'));
        if (e >= 0) { exponent = number.substring(e); number = number.substring(0, e); }
        number = number.replaceAll("[ \\u00a0\\u202f'\u2019]", "");
        int dot = number.lastIndexOf('.'), comma = number.lastIndexOf(',');
        if (dot >= 0 && comma >= 0) number = dot > comma ? number.replace(",", "") : number.replace(".", "").replace(',', '.');
        else if (comma >= 0) number = number.indexOf(',') < comma || !number.startsWith("0") && number.matches("\\d{1,3},\\d{3}") ? number.replace(",", "") : number.replace(',', '.');
        else if (dot >= 0 && (number.indexOf('.') < dot || e < 0 && number.matches("[1-9]\\d{0,2}\\.\\d{3}"))) {
            if (number.indexOf('.') < dot || Boolean.TRUE.equals(dots) || NO_DECIMALS.beside(before, after)) number = number.replace(".", "");
            else if (dots == null && !THREE_DECIMALS.beside(before, after) && !text.matches("[+-]?[\\d.]+")) return null;
        }
        if (before.matches("(?s).*\\p{L}-\\s?")) return null; // "USD-5" or "INV-5"
        boolean minus = before.matches("(?s)(?:.*[\\s(:=])?(?:\\p{L}{0,3}\\p{Sc}\\s?)?-\\s?\\p{Sc}?\\s?") || before.matches("(?s)-\\s?[\\p{L}\\p{Sc}./]{1,4}\\s?");
        if (!minus && before.matches("(?s).*-\\s?\\p{Sc}?\\s?")) return null; // "Rp.-5": a minus or a dash
        BigDecimal value = decimal(number + exponent);
        return value == null || !minus ? value : value.negate();
    }
    static BigDecimal number(String raw) { return number(raw, null); }
    /** A limit, fee or factor of a rule as a number; one that was calculated is read as it was written, whatever the dots of other values mean. */
    static BigDecimal number(String text, Map<String, String> context, Boolean dots) { return number(ScenarioPlanner.render(text, context), Calculation.made(text, context) ? Boolean.FALSE : dots); }
    /** Whether the dots of this very text group thousands (true) or start the decimals (false); null when it does not show. */
    private static Boolean dots(String raw) {
        if (raw.length() > 200 || number(raw, true) == null) return null;
        var found = NUMBER.matcher(raw); if (!found.find()) return null;
        String number = found.group(), before = raw.substring(0, found.start()), after = raw.substring(found.end());
        int dot = number.lastIndexOf('.'), comma = number.lastIndexOf(',');
        if (dot < 0 || number.matches(".*[eE].*")) return null;
        if (comma >= 0) return dot < comma;
        if (number.indexOf('.') < dot) return true;
        if (!number.matches("[1-9]\\d{0,2}\\.\\d{3}")) return false;
        return NO_DECIMALS.beside(before, after) ? Boolean.TRUE : THREE_DECIMALS.beside(before, after) ? Boolean.FALSE : null;
    }
    /** Currency names, which count only right beside the number: a letter such as đ is also part of ordinary words. */
    private record Units(java.util.regex.Pattern before, java.util.regex.Pattern after) {
        Units(String names) {
            this(java.util.regex.Pattern.compile("(?iu)(?<!\\p{L})(?:" + names + ")[\\s\\u00a0\\u202f]?[+-]?[\\s\\u00a0\\u202f]?$"), java.util.regex.Pattern.compile("(?iu)^[\\s\\u00a0\\u202f]?(?:" + names + ")(?!\\p{L})"));
        }
        boolean beside(String left, String right) { return before.matcher(left).find() || after.matcher(right).find(); }
    }
    private static final Units NO_DECIMALS = new Units("đ|₫|đồng|vn[dđ]|rp\\.?|idr|clp|pyg|isk|jpy|krw|₩"), THREE_DECIMALS = new Units("bhd|jod|kwd|lyd|omr|tnd");
    static final java.util.regex.Pattern ONE_DOT = java.util.regex.Pattern.compile("[+-]?[1-9]\\d{0,2}\\.\\d{3}");

    /** A plain number, or null; also for one such as 1e99999999, which nobody means and which would take minutes to write out, or one of thousands of digits, which is slow to read. */
    static BigDecimal decimal(String text) {
        if (text.length() > 1_000) return null;
        try { BigDecimal value = new BigDecimal(text.strip()); return Math.abs((long) value.scale()) > 100 ? null : value; }
        catch (NumberFormatException none) { return null; }
    }

    private CaseOutcome executeCase(RunState run, Map<String, String> varying, Variant variant, String label, boolean normal) {
        checkStopped(); run.current = null;
        try { return caseOutcome(run, varying, variant, label, normal); }
        catch (RuntimeException ended) { if (run.current != null) cleanUpAfter(run.current, ended instanceof Stopped || Thread.currentThread().isInterrupted()); throw ended; }
    }

    /** Makes the clean-up that waited until the values of the case were read, the last function first. After Stop nothing is sent any more: it is kept for the user. */
    private static void cleanUpAfter(CaseState state, boolean stopped) {
        for (StepsRun each; (each = state.later.poll()) != null; )
            if (stopped) each.leave(); else try { each.cleanUp(); } catch (RequestLimit said) { /* kept and told */ } catch (Stopped now) { stopped = true; }
    }

    private CaseOutcome caseOutcome(RunState run, Map<String, String> varying, Variant variant, String label, boolean normal) {
        Map<String, String> context = new LinkedHashMap<>(ScenarioPlanner.inputValues(run.scenario, run.setup)); context.putAll(varying);
        CaseState state = run.current = new CaseState(run, context, variant, label); state.later = new java.util.ArrayDeque<>();
        run.inNormal = normal;
        run.alive.removeAll(run.ended); run.ended.clear();
        run.alive.removeIf(who -> run.after == null || run.after.atRequests != run.requests || run.after.values.keySet().stream().noneMatch(key -> key.who == who)); // seen working just now, or not at all
        context.forEach((mark, how) -> { if (mark.startsWith(Calculation.HOW)) state.how.add(mark.substring(1) + " = " + context.get(mark.substring(1)) + ", calculated as " + how); });
        String uncalculated = context.entrySet().stream().filter(each -> each.getKey().startsWith(Calculation.BAD)).map(Map.Entry::getValue).findFirst().orElse(null);
        String notReset = uncalculated != null ? uncalculated : putBack(state);
        if (notReset != null) return new CaseOutcome(new ScenarioResult(run.cases + 1, label, variant.cell, ScenarioResult.Verdict.NO_ANSWER,
                List.of(notReset + ". The case itself was not sent."), List.of(), run.keep(state, true), 0).withTried(run.tried(state)), Map.of(), normal ? notReset : null, uncalculated == null, Map.of(), false, Set.of(), Set.of(), null);
        if (variant.mutation != null && variant.mutation.change == Scenario.Change.BORROW) prepareBorrow(state);
        boolean untouched = run.after != null && run.after.atRequests == run.requests && run.after.success;
        boolean fresh = run.after != null && run.after == run.cleaned && !(normal && run.moved && !run.quiet.isEmpty()); // read a moment ago, after the clean-up
        if (normal && run.moved) waitForQuiet(run, label); // a late change must not become part of what every other case is compared with; while nothing has moved at all, no 8 s for each value
        Readings before = untouched && (fresh || run.quiet.isEmpty()) ? run.after : readValues(state, true);
        if (!run.quiet.isEmpty() && before.success) {
            boolean came = untouched && differ(run, run.after, before);
            if (came) run.movedAfterQuiet();
            run.quiet.values().removeIf(since -> System.nanoTime() - since >= lateMillis * 1_000_000);
            run.quietRows.keySet().retainAll(run.quiet.keySet());
        }
        executeBlocks(run.scenario.run(), state);
        long acted = System.nanoTime();
        Readings after = run.after = readAfter(state, before);
        if (run.regrouped && !normal && run.normalBefore != null) run.normal = CaseJudge.measures(run, run.normalBefore, run.normalAfter, run.normalContext);
        run.regrouped = false;
        int problems = state.problems.size(), notes = state.notes.size();
        CaseJudge.Judged judged = CaseJudge.judge(state, before, after, normal);
        boolean look = judged.verdict() == ScenarioResult.Verdict.PROVEN && state.standing || (run.mayBeLate || run.cleanUpAlone && state.later.stream().anyMatch(StepsRun::cleansUp)) && !differ(run, before, after) || state.still && !run.stillWatched; run.stillWatched |= state.still; // once in a run: the end of it waits for what comes later than that
        if (look && lateMillis > 0 && !state.watched && state.through() && before.success && after.success) { // "did not change" is no proof after one look
            state.problems.subList(problems, state.problems.size()).clear(); state.notes.subList(notes, state.notes.size()).clear();
            run.after = after = watch(state, before, after, Math.max(run.setup.waitMillis(), run.lateBy)); notes = state.notes.size(); problems = state.problems.size();
            judged = CaseJudge.judge(state, before, after, normal);
        }
        if (judged.verdict() == ScenarioResult.Verdict.PROVEN && lateMillis > 0 && run.scenario.rules().stream().anyMatch(Scenario.Rule::twoPeople)) {
            Readings still = atRest(state, after);
            if (still != after) {
                state.problems.subList(problems, state.problems.size()).clear(); state.notes.subList(notes, state.notes.size()).clear();
                state.notes.add("The values were still moving after the first look, so they were read again until they stayed the same");
                run.after = after = still;
                judged = CaseJudge.judge(state, before, after, normal);
            }
        }
        if (normal && !run.quiet.isEmpty() && differ(run, before, after)) run.movedAfterQuiet(); // it was not waited for, see above
        if (normal) { run.normalBefore = before; run.normalAfter = after; run.normalContext = state.context; }
        if (!differ(run, before, after) && lateMillis > 0 && state.through() && !state.watched && !after.values.isEmpty()) run.quiet.put(label, acted);
        boolean observed = judged.verdict() == ScenarioResult.Verdict.OBSERVED, fine = observed || judged.verdict() == ScenarioResult.Verdict.OK;
        Set<String> refusal = !fine ? Set.of() : state.calls.stream().filter(call -> call.block.blockedAfter() == null) // the block it was after is its own proof
                .filter(call -> call.decision.is(Answer.Meaning.REFUSED) && (!state.through() || run.workedBefore(state, call))).map(Call::key).collect(java.util.stream.Collectors.toSet());
        run.count(state);
        // A 500 to a value is a finding, but while nothing of the server has worked in this run it may as well be broken.
        boolean blind = !state.through() && !state.endedByRule && (judged.verdict() == ScenarioResult.Verdict.NO_ANSWER || !run.answered && before.values.isEmpty() && (observed || judged.verdict() == ScenarioResult.Verdict.CHECK));
        String firstRefused = state.blockSent.stream().filter(each -> each.answer.is(Answer.Meaning.REFUSED)).findFirst().map(each -> each.answer.shown() + " on " + each.label).orElse(null);
        boolean watchedAll = state.watchedAll; int told = state.cleanUps.size(), requests = run.requests; cleanUpAfter(state, false);
        int noted = state.notes.size(); String moved = "";
        if (run.requests > requests && readAfterCleanUp(state, before, after)) {
            boolean other = differ(run, after, run.after), paid = differ(run, before, after); run.cleanUpMoves |= other;
            run.cleanUpLearned |= watchedAll && (other || paid && state.cleanUps.size() == told); // one that was refused, or had nothing to put back, shows nothing
            // back towards what it was before the case, or the same as behind a case that was watched to the end = the clean-up did that; anything else may as well be the late change of a case
            if (!cleanUpDid(run, before, after, run.after, watchedAll)) {
                run.cleanUpAlone |= !paid;
                if (state.through() || run.cleanUpLearned) { moved = paid ? MOVED_ON : MOVED_BY_CLEAN_UP; run.quiet.remove(label); }
                if (!run.quietRows.isEmpty()) run.movedAfterQuiet();
            }
            if (!other && paid && run.cleanUpMoves && state.cleanUps.size() == told) run.quiet.put(RunState.CLEAN_UP + label, System.nanoTime()); // it moved a value in other cases, so this may still come
        }
        ScenarioResult.Verdict verdict = !moved.isEmpty() && judged.verdict() == ScenarioResult.Verdict.OK ? ScenarioResult.Verdict.NO_ANSWER : judged.verdict(); fine &= verdict == judged.verdict();
        var sent = run.keep(state, !fine); List<String> reasons = withReads(state, judged.reasons()); if (verdict != judged.verdict()) reasons.addFirst(moved); reasons.addAll(state.cleanUps.subList(told, state.cleanUps.size())); state.notes.subList(noted, state.notes.size()).forEach(note -> reasons.add("Clean-up: " + note)); if (verdict != ScenarioResult.Verdict.OK) reasons.addAll(run.asCaptured(state));
        ScenarioResult result = new ScenarioResult(run.cases + 1, label, variant.cell, run.unsure(state, verdict, reasons), reasons, judged.values(), sent, Math.max(0, state.focus), judged.findings(), judged.open(), run.tried(state), state.path);
        if (!normal && fine) run.rests(state, result, judged.context());
        if (run.quiet.containsKey(label) && result.verdict() != ScenarioResult.Verdict.NO_ANSWER) run.quietRows.computeIfAbsent(label, any -> new ArrayList<>()).add(result);
        return new CaseOutcome(result,
                judged.measures(), judged.unchangedFailure(), blind, normal ? normalSteps(state) : Map.of(), whole(state) && judged.unchangedFailure() == null,
                refusal, state.calls.stream().map(Call::key).collect(java.util.stream.Collectors.toSet()), firstRefused);
    }

    private static final String MOVED_BY_CLEAN_UP = "This case moved no value, but a value moved during its clean-up. Nothing tells whether the clean-up did that or the case itself, late. Run this case again on its own: it is watched to the end then";
    private static final String MOVED_ON = "During the clean-up a value moved that it did not put back to where it was before the case. Nothing tells whether the clean-up did that or the case itself, late. Run this case again on its own: it is watched to the end then";
    /**
     * Whether the clean-up moved all that moved since {@code after}: back towards what it was {@code before} (it may give back only a part), or by as much as, or to
     * where, it was seen to do behind a case that was watched to the end.
     *
     * @param learn this case was
     */
    private static boolean cleanUpDid(RunState run, Readings before, Readings after, Readings now, boolean learn) {
        boolean all = true;
        for (ValueKey key : after.values.keySet()) {
            String was = before.values.get(key), left = after.values.get(key), is = now.values.get(key);
            if (!other(run, key, left, is)) continue;
            BigDecimal from = run.number(key, was), to = run.number(key, left), at = run.number(key, is); String place = key.who + " " + key.function + "." + key.result + " ";
            List<String> ways = to == null || at == null ? List.of(place + "is " + is) : from == null ? List.of(place + "by " + at.subtract(to).stripTrailingZeros())
                    : List.of(place + "by " + at.subtract(to).stripTrailingZeros(), place + "from " + at.subtract(from).stripTrailingZeros());
            boolean back = !other(run, key, was, is) || (from == null || to == null || at == null ? other(run, key, was, left) // a text has no “towards”
                    : at.compareTo(from.min(to)) >= 0 && at.compareTo(from.max(to)) <= 0);
            if (back) continue; // nothing to learn: a late change of the same amount must not pass for it
            if (learn) run.cleanUpWays.addAll(ways);
            all &= ways.stream().anyMatch(run.cleanUpWays::contains);
        }
        return all;
    }
    /** The values once the clean-up has done its work, which takes as long as that of a case: the next case starts from them, and whatever moves after that came late. */
    private boolean readAfterCleanUp(CaseState state, Readings before, Readings after) {
        RunState run = state.run; if (run.scenario.rules().stream().allMatch(rule -> rule.refuse() != null)) return false;
        int problems = state.problems.size();
        try {
            long waited = Math.max(run.setup.waitMillis(), run.lateBy); pause(waited);
            Readings now = readValues(state, false);
            if (now.success && before.success && after.success && !run.cleanUpWatched && lateMillis > 0 && differ(run, before, after)) { run.cleanUpWatched = true; now = watch(state, after, now, waited); } // once: how long it takes to put back what a case moved
            run.cleaned = run.after = now;
            if (!now.success && !run.quietCases().isEmpty() && !run.cleanUpUnread) { run.cleanUpUnread = true; run.warnings.add("A value could not be read after the clean-up of “" + state.label + "”" + (state.problems.size() > problems ? " (" + state.problems.getLast() + ")" : "") + ", so nothing shows whether " + run.quiet() + " changed it late"); }
            return now.success;
        } catch (RequestLimit limit) {
            String late = "The request limit left no room to check for late changes"; if (!run.quiet.isEmpty() && !run.warnings.contains(late)) run.warnings.add(late);
            return false;
        } catch (Stopped stopped) { return false; } // the case itself was done
        finally { state.problems.subList(problems, state.problems.size()).clear(); }
    }

    /** Adds how often a function that changes something was sent only to read its value. */
    private List<String> withReads(CaseState state, List<String> reasons) {
        List<String> all = new ArrayList<>(reasons);
        for (String function : state.run.changingReads) {
            FlowStep step = planner.decider(function, state.run.setup);
            long times = state.answered.stream().filter(sent -> sent.id().equals(step.id()) && state.blockSent.stream().noneMatch(each -> each == sent)).count();
            if (times > 0) all.add("Reading a value of " + function + " sent " + step.name() + " " + times + (times == 1 ? " time" : " times") + " in this case, and that changes something. Read the value with a function that only reads");
        }
        return all;
    }

    /** Whether every step of every call was sent and accepted, so that nothing the flow needs was used up. */
    private static boolean whole(CaseState state) {
        return !state.calls.isEmpty() && state.calls.stream().allMatch(call -> call.decision.is(Answer.Meaning.ACCEPTED) && (call.mutation == null || call.mutation.change != Scenario.Change.OTHER_PERSON)
                && (call.atOnce > 0 || call.steps.stream().allMatch(step -> call.sent.stream().anyMatch(each -> each.id().equals(step.id()) && fine(state.run, each))))
                && call.sent.stream().allMatch(each -> each.inner == null || fine(state.run, each)));
    }

    private static Map<String, NormalStep> normalSteps(CaseState state) {
        Map<String, NormalStep> steps = new HashMap<>();
        for (Call call : state.calls) for (StepSent sent : call.sent)
            steps.put(sent.key(), new NormalStep(cut(sent.record.receivedResponse()), CaseJudge.effective(state.run, sent).meaning(), CaseJudge.location(sent)));
        return steps;
    }

    /**
     * The values after a case. After the first accepted case of a run they are watched for up to {@link #lateMillis}, until they
     * have moved and stay where they are: how long that took is how long every later case waits. So is the first accepted case that
     * moves nothing after others did.
     */
    private Readings readAfter(CaseState state, Readings before) {
        RunState run = state.run;
        long waited = Math.max(run.setup.waitMillis(), run.lateBy);
        pause(waited);
        Readings now = readValues(state, false);
        boolean quiet = run.settled && run.moved && !run.quietWatched && !differ(run, before, now);
        boolean first = !run.cleanUpLearned && run.cleanUpTries < 3 && state.later.stream().anyMatch(StepsRun::cleansUp); // what its clean-up moves afterwards is then surely the clean-up's own doing
        if (run.settled && !quiet && !first || lateMillis <= 0 || !now.success || !before.success || !state.through()
                || run.scenario.rules().stream().noneMatch(rule -> rule.refuse() == null)) return now;
        run.settled = true; run.quietWatched |= quiet; if (first) run.cleanUpTries++;
        return watch(state, before, now, waited, first);
    }

    private Readings watch(CaseState state, Readings before, Readings now, long waited) { return watch(state, before, now, waited, false); }
    /** Reads the values until they have moved and stay where they are ({@code all} = to the end even then), for up to {@link #lateMillis}. When they cannot be read again, the last ones stay and {@code cutShort} says why. */
    private Readings watch(CaseState state, Readings before, Readings now, long waited, boolean all) {
        RunState run = state.run; state.watched = true; boolean stayed = false; int problems = state.problems.size(), reads = valueReads(run);
        boolean moved = arrived(run, before, now); long late = waited;
        for (long next = 250, spent = next; spent <= lateMillis; next *= 2, spent += next) {
            if (run.requests + reads > run.setup.maxRequests()) { state.cutShort = "the request limit left no room for it"; break; }
            run.progress.accept(new Progress(run.cases, run.requests, state.label + " · waiting for the values"));
            pause(next); waited += next;
            Readings again;
            try { again = readValues(state, false); } catch (RequestLimit limit) { state.cutShort = "the request limit left no room for it"; break; }
            if (!again.success) {
                var failed = state.problems.subList(problems, state.problems.size()); state.cutShort = failed.isEmpty() ? "it could not be read again" : failed.getFirst(); failed.clear();
                break;
            }
            boolean same = !differ(run, now, again);
            now = again;
            stayed = same && moved;
            if (stayed && !all) break;
            if (!same) { moved = arrived(run, before, now); late = waited; }
        }
        state.watchedAll = (all || !stayed) && state.cutShort == null;
        if (late > Math.max(run.setup.waitMillis(), run.lateBy)) {
            run.lateBy = late;
            state.notes.add("The values moved only " + new BigDecimal(late).movePointLeft(3).setScale(1, java.math.RoundingMode.CEILING) + " s after the answer, so every later case waits that long before they are read");
        }
        return now;
    }

    /** The values once they stay the same; {@code now} itself when they do already, or cannot be read again. Money may reach two people at different times. */
    private Readings atRest(CaseState state, Readings now) {
        RunState run = state.run; Readings last = now; int reads = valueReads(run);
        for (long next = 500, spent = next; spent <= lateMillis && run.requests + reads <= run.setup.maxRequests(); next *= 2, spent += next) {
            pause(next);
            Readings again;
            try { again = readValues(state, false); } catch (RequestLimit limit) { return last; }
            if (!again.success) return last;
            if (!differ(run, last, again)) return last == now ? now : again;
            last = again;
        }
        return last;
    }

    /** Requests of one look at the values. */
    private int valueReads(RunState run) { return Math.max(1, (int) ScenarioPlanner.valueReads(run.scenario, name -> planner.made().sends(planner.projectFunction(run.setup.functions().get(name).functionId()).orElseThrow(), any -> true))); }

    static boolean differ(RunState run, Readings a, Readings b) { return a.values.entrySet().stream().anyMatch(entry -> other(run, entry.getKey(), entry.getValue(), b.values.get(entry.getKey()))); }

    /** Whether one value is another now: by its number, or by its text where a rule compares that. */
    static boolean other(RunState run, ValueKey key, String from, String to) {
        if (from == null || to == null) return false;
        if (run.scenario.rules().stream().anyMatch(rule -> rule.refuse() == null && rule.must().text() && rule.value().stream().anyMatch(term -> term.call().equals(key.function) && term.get().equals(key.result)))) return !from.equals(to);
        BigDecimal a = run.number(key, from), b = run.number(key, to);
        return a != null && b != null && a.compareTo(b) != 0;
    }

    /** Whether every value a rule reads has moved: the money may be gone before the status says so, or before it reaches the other person. */
    private static boolean arrived(RunState run, Readings before, Readings now) {
        return differ(run, before, now) && before.values.keySet().stream().filter(key -> run.scenario.rules().stream().anyMatch(rule -> rule.refuse() == null && rule.value().stream().anyMatch(term -> key.reads(rule, term))))
                .allMatch(key -> other(run, key, before.values.get(key), now.values.get(key)));
    }

    /** @param early before the case: a value that is read with something the case creates does not exist yet, and is left out */
    private Readings readValues(CaseState state, boolean early) {
        Map<ValueKey, String> values = new LinkedHashMap<>(); boolean success = true; Set<ValueCall> calls = new LinkedHashSet<>();
        for (Scenario.Rule rule : state.run.scenario.rules()) if (rule.refuse() == null) for (Scenario.Term term : rule.value()) {
            Map<String, String> args = new LinkedHashMap<>();
            try { for (var e : rule.with().entrySet()) args.put(e.getKey(), ScenarioPlanner.render(e.getValue(), state.context)); }
            catch (Calculation.Bad bad) { state.problem(bad.getMessage()); success = false; continue; }
            catch (IllegalArgumentException missing) {
                if (!early && state.calls.stream().noneMatch(call -> call.decision.is(Answer.Meaning.REFUSED))) state.problems.add(missing.getMessage()); // a refused call created nothing to read
                success &= early;
                continue;
            }
            rule.with().forEach((name, text) -> state.calculated(name, text));
            calls.add(new ValueCall(term.call(), Map.copyOf(args), rule.person(term)));
        }
        for (ValueCall read : calls) {
            int from = state.answered.size();
            CallResult called = callFunction(state, read.function, read.args, read.who, null, false);
            List<StepSent> sent = state.answered.subList(from, state.answered.size());
            if (!called.problem.isBlank()) { state.problems.add(called.problem); success = false; }
            if (called.steps != null) for (Call each : called.steps.made) if (each.decided() && each.decision.is(Answer.Meaning.ACCEPTED)) state.run.accepted(read.function, each.at.id(), read.args, read.who);
            if (called.problem.isBlank() && called.steps == null) {
                List<FlowStep> steps = planner.steps(read.function, state.run.setup); FlowStep counts = steps.get(target(steps, read.function, state.run.setup).at);
                if (sent.stream().anyMatch(each -> each.id().equals(counts.id()) && each.answer.is(Answer.Meaning.ACCEPTED))) state.run.accepted(read.function, counts.id(), read.args, read.who);
            }
            Scenario.Fn fn = state.run.scenario.function(read.function); ScenarioSetup.Passed passed = state.run.setup.functions().get(read.function);
            Map<String, String> own = new HashMap<>(), outputs = new HashMap<>(called.outputs); // a flow that an If/Then rule runs may write the same variable: what is compared is what the function's own answer said
            for (StepSent each : sent) if (each.inner == null) own.putAll(each.record.extractedVariables());
            if (called.steps == null) outputs.putAll(outputs(fn, planner.projectFunction(passed.functionId()).orElseThrow(), passed, own));
            for (String result : fn.returns()) {
                String value = outputs.get(result), why = !called.problem.isBlank() ? "" : called.steps != null ? value != null ? "" : ": " + called.steps.unread(passed.name(result)) : value != null ? unread(state, read.function, result, sent) : "";
                if (value == null || !why.isEmpty()) {
                    if (why.isEmpty() && called.problem.isBlank() && state.lastStatus > 0) why = ": the server answered " + state.lastAnswer.shown();
                    state.problems.add(read.function + "." + result + " could not be read" + why); success = false;
                } else { values.put(new ValueKey(read.function, read.args, read.who, result), value); state.run.written(new ValueKey(read.function, read.args, read.who, result), value); }
            }
        }
        return new Readings(values, state.run.requests, success);
    }

    /**
     * Why a value is not what the server said just now, or blank. A refusal must not pass for a value, nor must the default of a
     * variable whose extractor found nothing; an answer no rule explains may still hold the value.
     */
    private String unread(CaseState state, String function, String result, List<StepSent> sent) {
        ScenarioSetup.Passed passed = state.run.setup.functions().get(function);
        return unread(state, planner.projectFunction(passed.functionId()).orElseThrow(), passed, result, sent);
    }
    String unread(CaseState state, ProjectFunction project, ScenarioSetup.Passed passed, String result, List<StepSent> sent) {
        ProjectFunction.Slot slot = project.returns().get(passed.name(result));
        String key = slot.isVariable() ? slot.selector() : "__out_" + result;
        StepSent source = null;
        for (StepSent each : sent) if (each.record.extractedVariables().containsKey(key) && (each.inner == null || source == null || source.inner != null)) source = each;
        boolean extracted = source != null || !slot.isVariable() || FlowStepEffective.materialize(planner.flow(project).orElseThrow()).steps().stream()
                .filter(FlowStep::enabled).flatMap(step -> step.extractRules().stream()).anyMatch(rule -> rule.enabled() && rule.targetVariableName().equals(key))
                || sent.stream().anyMatch(each -> each.inner != null && each.inner.step().extractRules().stream().anyMatch(rule -> rule.enabled() && rule.targetVariableName().equals(key)));
        Answer answer = source == null ? state.lastAnswer : source.answer; int status = source == null ? state.lastStatus : source.record.responseStatusCode();
        if (!answer.is(Answer.Meaning.ACCEPTED) && !(answer.is(Answer.Meaning.UNCLEAR) && status < 400)) return ": the server answered " + answer.shown();
        return source == null && extracted ? ": the server answered " + answer.shown() + ", and this value was not in it" : "";
    }

    private static final String REPEAT_ONCE = "The number of repeats comes from an answer of the server, so the calls of that Repeat are here only once. Add the others by hand";

    private void executeBlocks(List<Scenario.Block> blocks, CaseState state) {
        for (Scenario.Block block : blocks) {
            if (state.stop) { state.cut = true; return; }
            checkStopped();
            switch (block.kind()) {
                case CALL -> executeCall(block, state, null);
                case MUTATE -> executeCall(block, state, state.mutation);
                case REPEAT -> {
                    int count; state.calculated("The number of repeats", block.repeat());
                    try { String times = ScenarioPlanner.render(block.repeat(), state.context); count = Calculation.recorded(times) ? 1 : new BigDecimal(times).intValueExact(); if (Calculation.recorded(times)) state.notes.add(REPEAT_ONCE); }
                    catch (ArithmeticException | NumberFormatException bad) { state.problems.add("Repeat must be a whole number"); state.stop = state.cut = true; return; }
                    catch (IllegalArgumentException missing) { state.problems.add(missing.getMessage()); state.stop = state.cut = true; return; }
                    if (count < 1 || count > 200) { state.problems.add("Repeat must be between 1 and 200"); state.stop = state.cut = true; return; }
                    if (block.together()) try { executeTogether(block, count, state); } finally { state.endRefused = false; }
                    else { state.rounds++; try { for (int i = 0; i < count; i++) executeBlocks(block.blocks(), state); } finally { state.rounds--; } }
                }
                case ORDERS -> { for (int index : state.order) executeBlocks(List.of(block.blocks().get(index)), state); }
                case VARY -> { if (block.oneCase()) inOneCase(block, state); else executeBlocks(block.blocks(), state); }
            }
        }
    }

    /** Runs what is inside once for every value, one after the other, in this case. */
    private void inOneCase(Scenario.Block block, CaseState state) {
        List<String> names = block.varied(); List<List<ScenarioPlanner.Item>> all; String problem = null;
        try { all = ScenarioPlanner.tuples(names, block.values(), state.context); if (all.size() > ScenarioPlanner.MAX_IN_ONE) problem = ScenarioPlanner.tooMany(block, all.size()); }
        catch (IllegalArgumentException bad) { all = List.of(); problem = bad.getMessage(); }
        if (problem != null) { state.problem(problem); state.stop = state.cut = true; return; }
        String around = state.turn; state.rounds++;
        try {
            for (int i = 0; i < all.size(); i++) {
                if (state.stop) { state.cut = true; return; }
                put(state.context, names, all.get(i));
                names.forEach(name -> { state.tried.put(name, shown(state.context, name)); String how = state.context.get(Calculation.HOW + name); if (how != null) state.how.add(name + " = " + state.context.get(name) + ", calculated as " + how); });
                state.turn = around + " · #" + (i + 1) + " " + String.join(", ", names.stream().map(name -> name + " = " + state.tried.get(name)).toList());
                String bad = names.stream().map(name -> state.context.get(Calculation.BAD + name)).filter(Objects::nonNull).findFirst().orElse(null);
                if (bad != null) { state.problem(bad + ". Nothing was sent with this value"); state.cut = true; } else executeBlocks(block.blocks(), state);
            }
        } finally { state.rounds--; state.turn = around; for (String name : names) { clear(state.context, name); state.tried.remove(name); } }
    }

    private void prepareBorrow(CaseState state) {
        Scenario.Block block = ScenarioPlanner.flatten(state.run.scenario.run()).stream()
                .filter(candidate -> candidate.kind() == Scenario.Block.Kind.MUTATE).findFirst().orElseThrow();
        Map<String, String> args = new LinkedHashMap<>();
        try { for (var entry : block.with().entrySet()) { args.put(entry.getKey(), ScenarioPlanner.render(entry.getValue(), state.context)); state.calculated(entry.getKey(), entry.getValue()); } }
        catch (IllegalArgumentException missing) { state.problems.add(missing.getMessage()); state.stop = true; return; }
        Scenario.Fn fn = state.run.scenario.function(block.mutate()); ScenarioSetup.Passed passed = state.run.setup.functions().get(block.mutate());
        ProjectFunction project = planner.projectFunction(passed.functionId()).orElseThrow();
        Prepared prepared = prepare(planner.flow(project).orElseThrow(), fn, project, passed, args);
        int at = index(prepared.flow, state.mutation.stepId);
        FlowCaller.Called prefix = invoke(state, range(prepared.flow, 0, at), block.as() == null ? Scenario.Who.ME : block.as(), prepared.variables, true);
        StepSent bad = latest(state.run, state.blockSent).stream().filter(sent -> !fine(state.run, sent)).findFirst().orElse(null);
        if (bad != null) { state.problems.add("Not tested: there is no value to borrow, because " + bad.label + " answered " + bad.answer.shown()); state.stop = true; return; }
        if (!prefix.problem().isBlank()) { state.problem(prefix.problem()); state.stop = true; return; }
        if (prefix.ended() != null && prefix.records().stream().noneMatch(record -> record.stepId().equals(state.mutation.stepId))) { state.problems.add("Not tested: there is no value to borrow, because " + endedBy(state, prepared.flow, prefix)); state.stop = true; return; }
        Set<String> names = prepared.flow.steps().get(at).extractRules().stream().filter(ExtractRule::enabled)
                .map(ExtractRule::targetVariableName).collect(java.util.stream.Collectors.toSet());
        Map<String, String> borrowed = new LinkedHashMap<>(prepared.variables);
        prefix.variables().forEach((key, value) -> { if (names.contains(key)) borrowed.put(key, value); });
        state.borrowed = Map.copyOf(borrowed);
    }

    private void executeCall(Scenario.Block block, CaseState state, Mutation mutation) {
        Map<String, String> args = arguments(block, state);
        if (args == null) return;
        Scenario.Who who = block.as() == null ? Scenario.Who.ME : block.as();
        ProjectFunction project = project(state, block.function());
        if (project.ofSteps()) { executeSteps(block, state, project, args, who); return; }
        int from = state.blockSent.size();
        CallResult called; RequestLimit over = null;
        state.newRound(block);
        state.endRefused = block.endRefused(); state.calling = block.function(); state.named = block.name(); state.blocking = blocking(block, state);
        try { called = callFunction(state, block.function(), args, who, mutation, true); }
        catch (RequestLimit limit) { // what was sent before it still counts
            if (state.blockSent.size() == from) throw limit;
            over = limit; called = new CallResult(Map.of(), "", "");
        } finally { state.endRefused = false; state.blocking = null; }
        FlowDefinition flow = planner.flow(project).orElseThrow();
        List<FlowStep> steps = FlowStepEffective.materialize(flow).steps().stream().filter(FlowStep::enabled).toList();
        Call call = decide(state.run, block.function() + block.with(), who, steps, target(steps, block.function(), state.run.setup), mutation, List.copyOf(state.blockSent.subList(from, state.blockSent.size())));
        call = call.of(block, args, called.outputs);
        state.calls.add(call); state.run.afterBlock(state, List.of(call));
        sentAgain(state, call);
        if (over != null) throw over;
        if (!called.ended.isEmpty() && !call.decided() && !call.skipped) {
            state.endedByRule = true;
            if (call.decision.is(Answer.Meaning.NOT_SENT)) state.problem(call.decides.label + " was not sent: " + called.ended + ". If that answer means refused, " + CaseJudge.ASK_RULE);
        }
        // After a refusal the next step may have nothing to go on with: that is what a refusal does, not a problem of its own.
        boolean explained = call.blocker != null || call.decision.is(Answer.Meaning.REFUSED) || call.decision.is(Answer.Meaning.SESSION_LOST) || call.decision.is(Answer.Meaning.UNCLEAR);
        if (!called.problem.isBlank() && !explained) state.problem(called.problem);
        else if (called.problem.startsWith("If/Then rule") && !state.problems.contains(called.problem)) state.notes.add(called.problem);
        if (!called.problem.isBlank() && !call.decision.is(Answer.Meaning.REFUSED) || call.decision.is(Answer.Meaning.SESSION_LOST)) state.stop = true;
        called.outputs.forEach((name, value) -> state.gave(block, args, who, name, value));
    }

    private ProjectFunction project(CaseState state, String function) { return planner.projectFunction(state.run.setup.functions().get(function).functionId()).orElseThrow(); }

    /** The same for a function made of steps: each time the call that decides was made counts as a call of it. */
    private void executeSteps(Scenario.Block block, CaseState state, ProjectFunction project, Map<String, String> args, Scenario.Who who) {
        state.newRound(block); state.calling = block.function(); state.named = block.name(); state.blocking = blocking(block, state);
        state.took(true, (block.name() == null ? "" : block.name() + " = ") + block.function() + StepsRun.given(args) + who.as(), null);
        ScenarioSetup.Passed passed = state.run.setup.functions().get(block.function()); Scenario.Fn fn = state.run.scenario.function(block.function());
        StepsRun steps = new StepsRun(this, state, project, who, true, true, block.endRefused(), null); CallResult called; RequestLimit over = null;
        try { called = runSteps(steps, fn, project, passed, args); }
        catch (RequestLimit limit) {
            if (steps.made.isEmpty()) throw limit;
            over = limit; called = new CallResult(Map.of(), "", "");
        } finally { state.blocking = null; state.inner.addAll(steps.inside); steps.made.forEach(call -> state.around.put(call.at, steps.inside)); }
        Map<String, String> outputs = called.outputs; String name = block.function() + block.with();
        List<Call> made = steps.made.stream().map(call -> call.named(name + " → " + call.name).of(block, args, outputs)).toList();
        // “Must be accepted” asks whether it worked in the end: a “Repeat until” may have been refused before that.
        if (block.mustAccept() && made.stream().anyMatch(call -> call.decision.is(Answer.Meaning.ACCEPTED))) made = made.stream().filter(call -> call.decision.is(Answer.Meaning.ACCEPTED)).toList();
        state.calls.addAll(made); state.run.afterBlock(state, made);
        if (over != null) throw over;
        boolean refused = steps.byDecider && state.replay != null ? steps.refused : steps.byDecider && made.stream().anyMatch(call -> call.decided() && call.decision.is(Answer.Meaning.REFUSED));
        if (!called.problem.isBlank() && !refused) { state.problem(called.problem); state.stop = true; }
        else if (called.problem.isBlank() && made.isEmpty()) {
            FunctionSteps.Step decides = planner.made().deciding(project); state.run.leftOut.merge(project.name() + (decides == null ? "" : "." + decides.name()), 1, Integer::sum);
            state.problem(project.name() + " did not make the call that decides: " + steps.skipped() + ". So nothing shows what the server would have said to it");
        }
        if (called.problem.isBlank()) for (String result : fn.returns()) if (!outputs.containsKey(result)) state.notes.add(block.result() + "." + result + " has no value: " + steps.unread(passed.name(result)));
        outputs.forEach((result, value) -> state.gave(block, args, who, result, value));
    }

    /** Runs a function made of steps with the names the scenario uses for what it takes and gives. */
    private static CallResult runSteps(StepsRun steps, Scenario.Fn fn, ProjectFunction project, ScenarioSetup.Passed passed, Map<String, String> args) {
        Map<String, String> given = new LinkedHashMap<>();
        for (String param : fn.params()) if (args.get(param) != null) { given.put(passed.name(param), args.get(param)); if (args.containsKey(QUOTED + param)) given.put(QUOTED + passed.name(param), ""); }
        for (String param : project.params().keySet()) if (!given.containsKey(param)) return new CallResult(Map.of(), project.name() + " was not called: nothing gives “" + param + "” a value", "", steps);
        CallResult done = steps.run(given); Map<String, String> outputs = new LinkedHashMap<>();
        for (String result : fn.returns()) { String value = done.outputs.get(passed.name(result)); if (value != null) outputs.put(result, value); }
        return new CallResult(outputs, done.problem, "", steps);
    }

    /** Says that If/Then rules sent a request of this call more than once: the later answers do not undo the earlier ones. */
    static void sentAgain(CaseState state, Call call) {
        Map<String, List<StepSent>> steps = new LinkedHashMap<>();
        for (StepSent each : call.all) steps.computeIfAbsent(each.key(), any -> new ArrayList<>()).add(each);
        for (List<StepSent> one : steps.values()) if (one.size() > 1)
            state.notes.add(one.getFirst().label + " was sent " + one.size() + " times by an If/Then rule (" + String.join(", ", one.stream().map(each -> each.answer.shown()).toList()) + "); each of them counts");
    }

    /** Which If/Then rule of the flow ended it: “your If/Then rule “wrong code” on 1 check ended the flow there (it answered 200)”. */
    private String endedBy(CaseState state, FlowDefinition flow, FlowCaller.Called called) {
        FlowCaller.Acted rule = called.ended();
        StepSent at = state.answered.reversed().stream().filter(each -> each.inner == null && each.record.stepId().equals(rule.stepId())).findFirst().orElse(null);
        return "your If/Then rule" + quoted(rule.rule()) + " on " + label(flow, flow.steps().get(index(flow, rule.stepId()))) + " ended the flow there" + (at == null ? "" : " (it answered " + at.answer.shown() + ")");
    }
    private static String quoted(String name) { return name.isBlank() ? "" : " “" + name + "”"; }

    /** What counts as a block while this call runs, or null when it does not say when it must be blocked. */
    private Blocking blocking(Scenario.Block block, CaseState state) {
        if (block.blockedAfter() == null) return null;
        String text = "";
        try { text = ScenarioPlanner.fill(block.blockedText(), state.context); } catch (IllegalArgumentException missing) { state.problem(missing.getMessage()); }
        List<FlowStep> steps = planner.steps(block.function(), state.run.setup);
        return new Blocking(text.strip(), steps.get(target(steps, block.function(), state.run.setup).at).id());
    }

    /**
     * What a server answers when it blocks: 429, 423, or a text the user named, wherever upper and lower case differ.
     *
     * @param decider the step whose answer is searched for the text: a page before it may name every message there is
     */
    record Blocking(String text, String decider) {
        /** The answer in short when it is a block, else blank. */
        String in(StepExecutionRecord record) {
            int status = record.responseStatusCode();
            if (status == 429 || status == 423) return String.valueOf(status);
            return text.isEmpty() || !CaseJudge.base(record.stepId()).equals(decider) || !readable(record.receivedResponse()).contains(text.toLowerCase(Locale.ROOT)) ? "" : status + ", “" + text + "”";
        }
        private static String readable(String response) {
            RawHttpMessage message = RawHttpMessage.parse(Objects.requireNonNullElse(response, "").getBytes(StandardCharsets.ISO_8859_1));
            String body = WireText.readable(ContentDecoding.text(message.bodyLatin1(), Objects.requireNonNullElse(message.header("Content-Encoding"), "")));
            return ESCAPED.matcher(body).replaceAll(match -> java.util.regex.Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(match.group(1), 16)))).toLowerCase(Locale.ROOT);
        }
        private static final java.util.regex.Pattern ESCAPED = java.util.regex.Pattern.compile("\\\\u([0-9a-fA-F]{4})");
    }

    /**
     * What became of one call: the answer of its last step that changes something ({@code shortcut}: by method, so a POST that only
     * reads counts too unless it is a GraphQL query; the user can choose the step), or of the step another person took over.
     *
     * @param all every request of the call, also those an If/Then rule sent again
     */
    static Call decide(RunState run, String name, Scenario.Who who, List<FlowStep> steps, Target decides, Mutation mutation, List<StepSent> all) {
        List<StepSent> sent = latest(run, all);
        boolean other = mutation != null && mutation.change == Scenario.Change.OTHER_PERSON;
        FlowStep target = steps.get(other ? index(steps, mutation.stepId) : decides.at);
        boolean skipped = mutation != null && (mutation.change == Scenario.Change.SKIP || mutation.change == Scenario.Change.BORROW) && target.id().equals(mutation.stepId);
        StepSent at = other || !innerDecides(steps, decides) ? null : best(run, sent.stream().filter(StepSent::innerChange).toList());
        if (at == null) at = best(run, sent.stream().filter(each -> each.id().equals(target.id()) && (!other || each.who == Scenario.Who.OTHER)).toList());
        if (at == null && !skipped) at = sent.stream().filter(each -> !fine(run, each)).findFirst().orElse(null);
        StepSent copy = sent.stream().filter(each -> each.inner == null && each.record.stepId().contains(COPY)).findFirst().orElse(null);
        return new Call(name, who, steps, sent, all, mutation, at, at == null ? Answer.NOT_SENT : CaseJudge.effective(run, at), mutation == null ? null : blocker(run, steps, mutation, sent), copy, skipped, 0, null, Map.of(), Map.of(), decides);
    }

    /** Whether a request of a triggered flow is what counts: nothing of the function itself changes anything, and the user chose no step. */
    private static boolean innerDecides(List<FlowStep> steps, Target decides) { return !decides.chosen && steps.stream().noneMatch(ScenarioPlanner::changesState); }

    /** The one that counts of several: a request that went through is not undone by one that did not. Null when none was sent: then a step before them is what ended the call. */
    private static StepSent best(RunState run, List<StepSent> sent) {
        for (Answer.Meaning meaning : List.of(Answer.Meaning.ACCEPTED, Answer.Meaning.UNCLEAR, Answer.Meaning.NO_ANSWER, Answer.Meaning.SESSION_LOST, Answer.Meaning.REFUSED))
            for (StepSent each : sent) if (CaseJudge.effective(run, each).is(meaning)) return each;
        return null;
    }

    /** Position of the step that decides among those sent, whether the user chose it, and its name. */
    record Target(int at, boolean chosen, String label) { }
    /** What was sent at the same time; {@code block} is the step “At the same time” that holds the calls. */
    record Burst(Scenario.Block block, List<Call> calls) {
        boolean has(Call call) { return calls.stream().anyMatch(each -> each == call); }
    }
    private Target target(List<FlowStep> steps, String function, ScenarioSetup setup) {
        ProjectFunction project = planner.made().decidingFlow(planner.projectFunction(setup.functions().get(function).functionId()).orElseThrow());
        return target(steps, planner.flow(project).orElseThrow(), project, planner);
    }
    static Target target(List<FlowStep> steps, FlowDefinition part, ProjectFunction project, ScenarioPlanner planner) {
        FlowDefinition flow = planner.flow(part.id()).orElse(part);
        int last = steps.size() - 1;
        for (int i = 0; i < steps.size(); i++) if (steps.get(i).id().equals(project.decides())) return new Target(i, true, ScenarioPlanner.label(flow, steps.get(i))); else if (ScenarioPlanner.changesState(steps.get(i))) last = i;
        return new Target(last, false, ScenarioPlanner.label(flow, steps.get(last)));
    }

    /** The first step before the changed place that did not work; null = the change was reached. */
    private static StepSent blocker(RunState run, List<FlowStep> steps, Mutation mutation, List<StepSent> sent) {
        int at = index(steps, mutation.stepId);
        for (StepSent each : sent) {
            if (each.inner != null) continue;
            String id = each.record.stepId(), base = CaseJudge.base(id);
            boolean reached = switch (mutation.change) {
                case REPEAT, AGAIN_LATER -> id.contains(COPY);
                case SWAP -> base.equals(steps.get(at).id()) || base.equals(steps.get(at + 1).id());
                case OTHER_PERSON -> each.who == Scenario.Who.OTHER;
                case SKIP, BORROW -> index(steps, base) > at;
            };
            if (reached) return null;
            if (!fine(run, each)) return each;
        }
        return null;
    }

    /** Accepted, or as unexplained as it was in the normal run. */
    private static boolean fine(RunState run, StepSent sent) {
        Answer answer = CaseJudge.effective(run, sent); NormalStep mine = run.normalSteps.get(sent.id());
        return answer.is(Answer.Meaning.ACCEPTED) || answer.is(Answer.Meaning.UNCLEAR) && !answer.byStatus() && (mine == null || mine.meaning == Answer.Meaning.UNCLEAR);
    }

    /**
     * One entry per step. A step that an If/Then rule sent again counts with the answer that was accepted, else with its last one; a
     * refusal does not tell what became of an earlier try without a clear answer.
     */
    private static List<StepSent> latest(RunState run, List<StepSent> sent) {
        Map<String, StepSent> last = new LinkedHashMap<>();
        for (StepSent each : sent) {
            StepSent before = last.remove(each.key());
            last.put(each.key(), before != null && (CaseJudge.effective(run, before).is(Answer.Meaning.ACCEPTED) && !CaseJudge.effective(run, each).is(Answer.Meaning.ACCEPTED) || each.answer.is(Answer.Meaning.REFUSED) && before.open()) ? before : each);
        }
        return List.copyOf(last.values());
    }

    /** Adds one argument with its values filled in, and says what became of it when it looks like a calculation. */
    static void argument(Map<String, String> args, String name, String text, Map<String, String> context, CaseState state) {
        args.put(name, ScenarioPlanner.render(text, context)); state.calculated(name, text, context);
        if (ScenarioPlanner.nearly(text, context)) state.problem(name + " was sent as the text “" + args.get(name) + "”, not calculated, so what the server says to it, and what it did with it, may be about that text. For a calculation write a space on both sides of + - * / and a dot for decimals. To send it as a text, put it in quotes under For each value");
        else if (!ScenarioPlanner.calculation(text).isEmpty() || ScenarioPlanner.MINUS.matcher(text).matches()) state.notes.add(name + " was sent as the text “" + args.get(name) + "”, not calculated");
        String whole = text.strip(); // only a value that is the whole argument keeps its quotes
        if (whole.startsWith("{{") && whole.indexOf("}}") == whole.length() - 2 && context.containsKey(QUOTED + whole.substring(2, whole.length() - 2).strip())) args.put(QUOTED + name, "");
    }

    /** The arguments of a call with their templates filled in; null (case stopped) when one has no value. */
    private static Map<String, String> arguments(Scenario.Block block, CaseState state) {
        Map<String, String> args = new LinkedHashMap<>();
        try {
            for (var e : block.with().entrySet()) argument(args, e.getKey(), e.getValue(), state.context, state);
        }
        catch (Calculation.Bad bad) {
            state.problem(block.shown() + " was not sent, nor what comes after it: " + bad.getMessage());
            state.stop = state.cut = true;
            return null;
        }
        catch (IllegalArgumentException missing) {
            boolean refused = state.calls.stream().anyMatch(call -> call.decision.is(Answer.Meaning.REFUSED));
            String why = missing.getMessage() + state.dropped.stream().filter(key -> missing.getMessage().contains("{{" + key + "}}")).findFirst().map(key -> ": " + key.substring(0, key.indexOf('.')) + " gave none in this round").orElse("");
            if (refused) state.notes.add("The calls after it were not sent: " + why); else state.problems.add(why);
            state.stop = state.cut = true;
            return null;
        }
        block.with().forEach((name, text) -> { if (state.context.keySet().stream().noneMatch(key -> key.contains(".") && ScenarioPlanner.holds(text, key))) state.run.given.add(args.get(name)); });
        return args;
    }

    /** One function of a burst, ready to be sent {@code count} times. */
    private record Lane(Scenario.Block block, Map<String, String> args, Scenario.Fn fn, ScenarioSetup.Passed passed, ProjectFunction project, Prepared prepared, Scenario.Who who, Target decides) {
        List<FlowStep> steps() { return prepared.flow.steps(); }
        FlowDefinition decide() { return range(prepared.flow, decides.at, decides.at); }
        String name() { return block.call() + block.with(); }
    }
    /** One call of a burst: which function, which round of it (from 1), the values its earlier steps gave and what the server said to them. */
    private record Unit(Lane lane, int round, Map<String, String> variables, List<StepSent> before) { }

    /**
     * Calls every function inside {@code count} times so that all deciding requests leave at the same moment. The steps before them
     * are done first, function by function (prepared once: for all rounds together), and the ones after them later, call by call.
     */
    private void executeTogether(Scenario.Block block, int count, CaseState state) {
        int planned = count * block.blocks().size();
        if (planned > ScenarioPlanner.MAX_TOGETHER) { state.problems.add("At the same time allows at most 30 calls"); state.stop = state.cut = true; return; }
        boolean once = block.prepareOnce();
        List<Lane> lanes = new ArrayList<>(); long needs = 0;
        for (Scenario.Block each : block.blocks()) {
            Map<String, String> args = arguments(each, state);
            if (args == null) return;
            Scenario.Fn fn = state.run.scenario.function(each.call()); ScenarioSetup.Passed passed = state.run.setup.functions().get(each.call());
            ProjectFunction project = planner.projectFunction(passed.functionId()).orElseThrow();
            Prepared prepared = prepare(planner.flow(project).orElseThrow(), fn, project, passed, args);
            Lane lane = new Lane(each, args, fn, passed, project, prepared, each.as() == null ? Scenario.Who.ME : each.as(), target(prepared.flow.steps(), each.call(), state.run.setup));
            lanes.add(lane);
            needs += (once ? 1L : count) * lane.decides.at + (long) count * (lane.steps().size() - lane.decides.at);
        }
        if (state.run.requests + needs > state.run.setup.maxRequests()) throw new RequestLimit(); // never half a burst
        state.run.allowDeciding(lanes.stream().flatMap(lane -> lane.steps().stream()).toList(), count);
        lanes.forEach(lane -> state.newRound(lane.block));

        List<Unit> units = new ArrayList<>(); String problem = "", unprepared = "";
        boolean first = state.focus < 0;
        for (Lane lane : lanes) {
            state.endRefused = lane.block.endRefused(); state.calling = lane.block.call(); state.named = lane.block.name();
            for (int i = 1; i <= count; i++) {
                if (once && i > 1) { units.add(new Unit(lane, i, units.getLast().variables, units.getLast().before)); continue; }
                Map<String, String> own = lane.prepared.variables; int from = state.blockSent.size();
                if (lane.decides.at > 0) {
                    var before = invoke(state, range(lane.prepared.flow, 0, lane.decides.at - 1), lane.who, own, true, once ? "" : " · " + i + "/" + count);
                    String stopped = !before.problem().isBlank() ? before.problem() : before.ended() != null ? endedBy(state, lane.prepared.flow, before) : "";
                    if (!stopped.isEmpty()) { if (unprepared.isEmpty()) unprepared = stopped; if (once) break; continue; }
                    own = before.variables();
                }
                units.add(new Unit(lane, i, own, latest(state.run, state.blockSent.subList(from, state.blockSent.size()))));
            }
        }
        checkStopped();
        if (state.run.requests + units.size() > state.run.setup.maxRequests()) throw new RequestLimit(); // a sign-in on the way took some
        AtOnce burst = new AtOnce(units.size()); Gate gate = new Gate(state.run);
        List<FlowCaller.Called> answers = sendAtOnce(burst, units, state, gate); boolean cancelled = false;
        List<FlowStep> again = units.stream().flatMap(unit -> unit.lane.decide().steps().stream()).toList();
        boolean lost = sessionLost(state, units, answers), room = state.run.requests + 2L * answers.size() <= state.run.setup.maxRequests() && state.run.mayDecide(again, 2);
        if (lost && !room) state.notes.add("The calls at once were not sent again after a sign-in, because your limits leave no room for that");
        List<Scenario.Who> people = units.stream().map(unit -> unit.lane.who).distinct().toList();
        List<Scenario.Who> signedIn = new ArrayList<>();
        if (lost && room) for (Scenario.Who who : people) if (people.stream().noneMatch(state.run.renewalFailed::containsKey) && signIn(state.run, who, person(state, who))) signedIn.add(who);
        boolean everybody = signedIn.size() == people.size();
        if (lost && room && everybody) { // all were turned away, so all may go again
            people.forEach(state::renewed);
            for (int k = 0; k < answers.size(); k++) record(state, units.get(k), answers.get(k), k, planned);
            state.notes.add("Signed in again as " + named(people) + " and sent the calls at once again, because the first ones answered " + answers.stream().flatMap(called -> called.records().stream()).map(record -> String.valueOf(record.responseStatusCode())).distinct().collect(java.util.stream.Collectors.joining(", ")));
            burst = new AtOnce(units.size()); gate = new Gate(state.run);
            int replaced = answers.stream().mapToInt(called -> called.records().size()).sum();
            answers = sendAtOnce(burst, units, state, gate);
            for (int k = 0; k < replaced; k++) state.blockSent.removeLast(); // the answers below replace them
            if (sessionLost(state, units, answers)) people.forEach(who -> state.run.renewalFailed.put(who, STAYED));
        }
        if (first && !answers.isEmpty()) state.focus = state.sent.size();
        // One accepted call shows that the session worked at that very moment.
        for (int k = 0; k < answers.size(); k++) { Scenario.Who who = units.get(k).lane.who; if (answers.get(k).records().stream().anyMatch(record -> read(state, who, record).is(Answer.Meaning.ACCEPTED))) state.run.works(who, 10_000); }
        int answered = 0; Map<Lane, Map<String, String>> last = new LinkedHashMap<>(); Set<Lane> accepted = new HashSet<>();
        List<Unit> goOn = new ArrayList<>(), wentThrough = new ArrayList<>(); List<Call> made = new ArrayList<>();
        for (int k = 0; k < answers.size(); k++) {
            Unit unit = units.get(k); Lane lane = unit.lane; int from = state.blockSent.size();
            var called = record(state, unit, answers.get(k), k, planned);
            cancelled |= cancelled(called);
            List<StepSent> now = latest(state.run, state.blockSent.subList(from, state.blockSent.size())), all = new ArrayList<>(unit.before); all.addAll(state.blockSent.subList(from, state.blockSent.size()));
            StepSent inside = innerDecides(lane.steps(), lane.decides) ? best(state.run, now.stream().filter(StepSent::innerChange).toList()) : null, at = inside != null ? inside : now.stream().filter(each -> each.inner == null).findFirst().orElse(null);
            Answer answer = at == null ? Answer.NOT_SENT : CaseJudge.effective(state.run, at);
            made.add(new Call(lane.name(), lane.who, lane.steps(), latest(state.run, all), List.copyOf(all), null, at, answer, null, null, false, planned, lane.block, lane.args, outputs(lane.fn, lane.project, lane.passed, called.variables()), lane.decides));
            sentAgain(state, made.getLast());
            boolean ok = answer.is(Answer.Meaning.ACCEPTED), came = at != null && at.record.responseStatusCode() > 0;
            if (came) answered++; else if (problem.isEmpty()) problem = called.problem();
            if (ok || !accepted.contains(lane) && came) last.put(lane, called.variables());
            if (ok) accepted.add(lane);
            Unit next = new Unit(lane, unit.round, called.variables(), unit.before);
            if (called.problem().isBlank() && called.ended() == null) goOn.add(next); // “Stop flow” means that nothing more of it is sent
            if (ok) wentThrough.add(next);
        }
        state.calls.addAll(made); state.run.afterBlock(state, made);
        if (!made.isEmpty()) state.bursts.add(new Burst(block, List.copyOf(made)));
        if (cancelled) { state.open = (int) answers.stream().filter(called -> called.records().isEmpty()).count(); throw new Stopped(); }
        if (gate.hit != null) throw gate.hit;
        if (!everybody && !signedIn.isEmpty()) {
            signedIn.forEach(state::renewed);
            Scenario.Who failed = people.stream().filter(state.run.renewalFailed::containsKey).findFirst().orElseThrow();
            state.problems.add("The calls at once were turned away because a session had ended. Signed in again as " + named(signedIn) + ", but not as " + named(List.of(failed)) + " (" + state.run.renewalFailed.get(failed) + "), so they were not sent again. What comes after them runs in a new session: see to that sign-in and run this case again");
        }
        for (Call call : made) if (call.decision.is(Answer.Meaning.REFUSED)) usedUp(state, call.at, stepOf(call, call.at)); // only now is it known which one was accepted
        for (Scenario.Who who : people) usedTokens(state, made.stream().filter(call -> call.who == who).toList());
        if (!burst.batch().isEmpty()) state.notes.add(burst.batch());
        if (!burst.separately().isEmpty()) {
            String warning = "The calls “at the same time” were sent one by one, close together, because " + burst.separately() + ". A narrow race may be missed.";
            if (!state.run.warnings.contains(warning)) state.run.warnings.add(warning);
        }
        for (Unit unit : goOn) {
            Lane lane = unit.lane; if (lane.decides.at >= lane.steps().size() - 1) continue;
            state.endRefused = lane.block.endRefused(); state.calling = lane.block.call(); state.named = lane.block.name();
            var after = invoke(state, range(lane.prepared.flow, lane.decides.at + 1, lane.steps().size() - 1), lane.who, unit.variables, true, " · " + unit.round + "/" + count);
            if (after.problem().isBlank()) last.put(lane, after.variables());
            else if (wentThrough.contains(unit)) state.problem(after.problem()); // after a refusal there may be nothing to go on with
        }
        if (units.size() < planned) (units.size() > 1 ? state.notes : state.problems).add("Only " + units.size() + " of " + planned + " calls could be made at once: " + unprepared);
        if (lanes.stream().anyMatch(lane -> units.stream().noneMatch(unit -> unit.lane == lane)) && units.size() > 1) state.problems.add("One of the calls at once could not be prepared, so nothing shows what they do together: " + unprepared);
        // Refusing all but one round is the right answer to a race; a round without an answer is not, it makes "OK" unfounded.
        if (answered < units.size()) state.problems.add((units.size() - answered) + " of " + units.size() + " simultaneous calls got no answer" + (problem.isBlank() ? "" : ": " + problem));
        if (answered == 0) state.stop = true;
        if (units.isEmpty()) state.cut = true;
        lanes.sort(Comparator.comparing(accepted::contains)); // one function called twice at once: what an accepted call gave counts
        for (Lane lane : lanes) outputs(lane.fn, lane.project, lane.passed, last.getOrDefault(lane, lane.prepared.variables)).forEach((name, value) -> state.gave(lane.block, Map.of(), lane.who, name, value));
    }

    private static String named(List<Scenario.Who> people) { return people.stream().map(Scenario.Who::shown).collect(java.util.stream.Collectors.joining(" and ")); }

    private FlowCaller.Called record(CaseState state, Unit unit, FlowCaller.Called called, int at, int planned) {
        state.endRefused = unit.lane.block.endRefused(); state.named = unit.lane.block.name();
        return record(state, unit.lane.decide(), unit.lane.who, called, true, AT_ONCE + (at + 1) + "/" + planned);
    }

    /** All calls of a burst were turned away because the session had ended. */
    private boolean sessionLost(CaseState state, List<Unit> units, List<FlowCaller.Called> answers) {
        for (Lane lane : units.stream().map(Unit::lane).distinct().toList()) {
            state.endRefused = lane.block.endRefused();
            if (!sessionLost(state, lane.who, java.util.stream.IntStream.range(0, units.size()).filter(k -> units.get(k).lane.equals(lane)).mapToObj(answers::get).toList())) return false;
        }
        return !units.isEmpty();
    }

    /**
     * Says when a race may have been stopped by the CSRF check alone: the calls of a burst carry the newest token of the session, and
     * a server that takes a token once refuses all but one of them, whatever its payment code would have done.
     */
    private static void usedTokens(CaseState state, List<Call> burst) {
        List<Call> refused = burst.stream().filter(call -> call.decision.is(Answer.Meaning.REFUSED) && mayRefuseToken(call.at.record)).toList();
        if (refused.isEmpty() || refused.stream().anyMatch(call -> usedToken(call.at.record) && state.run.reusedToken.contains(tokens(call.at.record, call.steps.get(call.decides.at)))) || burst.stream().filter(call -> call.decision.is(Answer.Meaning.ACCEPTED)).count() > 1
                || burst.stream().allMatch(call -> call.at == null || SessionCsrf.sentBefore(call.at.record.receivedResponse()).isEmpty())) return;
        state.problems.add(refused.size() + " of " + burst.size() + " calls at once were refused with " + refused.getFirst().decision.shown() + ", but that proves nothing: their CSRF token had already been sent once, and some servers take a token only once. "
                + "Let the flow read the token itself (an extract rule on the page, an inject rule on this step), so that every call sends its own");
    }

    private static final String AT_ONCE = " · at once ";

    /** The step a request of a call was made from; null = unknown. */
    private static FlowStep stepOf(Call call, StepSent sent) { return sent.inner != null ? sent.inner.step() : call.steps.stream().filter(each -> each.id().equals(sent.id())).findFirst().orElse(null); }

    /** What was sent, or null when nobody can read it. */
    private static MutableHttpRequest request(StepExecutionRecord record, FlowStep step) {
        String[] raw = Objects.requireNonNullElse(record.renderedRequest(), "").split("\r?\n\r?\n", 2); List<String> head = raw[0].lines().toList();
        return step == null || head.isEmpty() || head.getFirst().split(" ").length < 2 ? null : new MutableHttpRequest(head.getFirst(), head.subList(1, head.size()), raw.length > 1 ? raw[1] : "", step.requestTemplate().authority());
    }

    /** Those of the CSRF fields {@code names} that nothing has written since the step was captured. */
    private static List<CsrfTokens.Field> captured(List<String> names, FlowStep step, MutableHttpRequest request) {
        var stored = step.requestTemplate();
        return CsrfTokens.captured(names, new MutableHttpRequest(stored.method() + " " + stored.pathAndQuery() + " HTTP/1.1", stored.headerLines(), stored.wireBody(), stored.authority()), request);
    }

    /** What a server may take only once, by origin and field: CSRF tokens, and ids the client makes up for each request. A value the scenario itself gives is left out: its repeat is meant. */
    private static Map<String, String> oneTime(RunState run, StepExecutionRecord record, FlowStep step) {
        MutableHttpRequest request = request(record, step); if (request == null) return Map.of();
        var stored = step.requestTemplate(); String origin = origin(record, step) + " "; Map<String, String> found = new LinkedHashMap<>();
        OneTimeValues.sent(stored.with(stored.method(), stored.scheme(), stored.host(), stored.port(), request.requestLine().split(" ")[1], request.headers(), request.body())).forEach((name, value) -> found.put(origin + name, value));
        CsrfTokens.fields(CsrfFields.COMMON, request).forEach(field -> found.put(origin + field.name(), field.value()));
        found.values().removeAll(run.given);
        return found;
    }

    /** Notes which one-time values of a refused request an accepted one of this run had sent as well. */
    private static void usedUp(CaseState state, StepSent sent, FlowStep step) {
        int status = sent.record.responseStatusCode();
        if (state.run.spent.isEmpty() || status == 401 || status == 404 || status >= 500) return;
        List<String> used = oneTime(state.run, sent.record, step).entrySet().stream().filter(field -> state.run.spent.getOrDefault(field.getKey(), Set.of()).contains(field.getValue())).map(Map.Entry::getKey)
                .filter(field -> !csrf(field) || mayRefuseToken(sent.record) && SessionCsrf.sentBefore(sent.record.receivedResponse()).isEmpty()).toList(); // the provider's own CSRF tokens are judged by usedToken()
        for (String place : used) if (OneTimeValues.maybeLogged(field(place)) && !state.run.proof.containsKey("again " + place) && state.notes.stream().noneMatch(note -> note.contains(" carried the same " + field(place)))) // most servers only log it, so the verdict stays
            state.notes.add(sent.label.replaceFirst(AT_ONCE + ".*", ", sent at once,") + " was refused with " + sent.answer.shown() + " and carried the same " + field(place) + " as an accepted request. If this server takes that as an idempotency key, the refusal proves nothing: give every request a new one, with an inject rule on this step that writes {{runtime.uuid}} there");
        used = used.stream().filter(place -> !OneTimeValues.maybeLogged(field(place))).toList();
        if (!used.isEmpty()) state.usedUp.put(sent, used);
    }
    private static String field(String place) { return place.substring(place.indexOf(' ') + 1); }
    private static boolean csrf(String place) { return CsrfFields.COMMON.contains(field(place)); }

    /** 409 names a conflict with the thing itself, so it is no token problem. */
    private static boolean mayRefuseToken(StepExecutionRecord record) { return record.responseStatusCode() != 409 && ActorCsrf.mayRefuseToken(record.responseStatusCode()); }
    private static boolean usedToken(StepExecutionRecord record) { return mayRefuseToken(record) && !SessionCsrf.sentBefore(record.receivedResponse()).isEmpty(); }
    /** The server and the CSRF fields that were sent with a used token: what one accepted request shows about reuse holds for these. */
    private static String tokens(StepExecutionRecord record, FlowStep step) { return origin(record, step) + " " + SessionCsrf.sentBefore(record.receivedResponse()); }

    /**
     * One thread per round; {@link AtOnce} holds the finished requests until all are ready. An interrupt of this thread stops
     * them and waits at most 5 seconds.
     */
    private List<FlowCaller.Called> sendAtOnce(AtOnce burst, List<Unit> units, CaseState state, Gate limit) {
        int count = units.size();
        FlowCaller.Called[] answers = new FlowCaller.Called[count];
        CountDownLatch ready = new CountDownLatch(count), gate = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        try {
            for (int i = 0; i < count; i++) {
                Unit unit = units.get(i); int at = i; FlowDefinition flow = unit.lane.decide(); String profile = person(state, unit.lane.who);
                Thread thread = new Thread(() -> {
                    try { ready.countDown(); gate.await(); answers[at] = burst.join(() -> caller.call(flow, profile, unit.variables, limit)); }
                    catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                    catch (RuntimeException | Error failed) { answers[at] = new FlowCaller.Called(List.of(), unit.variables, shortMessage(failed)); }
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
        for (int i = 0; i < count; i++) if (answers[i] == null) answers[i] = new FlowCaller.Called(List.of(), units.get(i).variables, "The request could not be sent");
        return List.of(answers);
    }

    /** Result of {@link #tryFunction}: what was read, what was sent, and why it did not work (blank = it did). */
    public record Tried(Map<String, String> outputs, List<ScenarioResult.Sent> sent, String problem, List<ScenarioResult.Turn> path, List<String> notes, List<CleanUp> cleanUp) {
        public Tried { outputs = Collections.unmodifiableMap(new LinkedHashMap<>(outputs)); sent = List.copyOf(sent); path = List.copyOf(path); notes = List.copyOf(notes); cleanUp = List.copyOf(cleanUp); }
        public Tried(Map<String, String> outputs, List<ScenarioResult.Sent> sent, String problem) { this(outputs, sent, problem, List.of(), List.of(), List.of()); }
        private static Tried of(Map<String, String> outputs, CaseState state, String problem) { return new Tried(outputs, state.sent, problem, state.path, state.cleanUps, state.run.cleanUpLeft); }
    }

    /** Makes the clean-up that Stop left out. Blocking; an interrupt stops it. Never throws. */
    public Tried cleanUp(CleanUp left) {
        List<FunctionSteps.Step> steps = left.parts().stream().flatMap(part -> part.steps().stream()).toList();
        ProjectFunction function = new ProjectFunction(left.functionId(), left.function(), List.of(), Map.of(), new FunctionSteps(List.of(), steps, FunctionSteps.MOST_REQUESTS, 0));
        CaseState state = alone(function, left.as());
        try { return Tried.of(Map.of(), state, new StepsRun(this, state, function, Scenario.Who.ME, true, false, false, null).finish(left).problem); }
        catch (Stopped stopped) { Thread.currentThread().interrupt(); return Tried.of(Map.of(), state, "Stopped"); }
        catch (RuntimeException failed) { return Tried.of(Map.of(), state, shortMessage(failed)); }
    }

    /** What a function needs to run outside any scenario. */
    private CaseState alone(ProjectFunction function, String sessionProfileId) {
        ScenarioSetup setup = ScenarioSetup.empty().withPeople(sessionProfileId == null ? "" : sessionProfileId, "");
        if (function.ofSteps()) setup = setup.withLimits(Math.max(setup.maxRequests(), function.steps().maxRequests()), setup.waitMillis());
        return new CaseState(new RunState(Scenario.create("try", "Try"), setup, ignored -> { }, ignored -> { }, names), new LinkedHashMap<>(), new Variant("", "", null, List.of()), "");
    }

    /** @param problem why it did not work, or blank; {@code unread} results are named there as well */
    private Tried trySteps(ProjectFunction function, Map<String, String> args, CaseState state) {
        List<String> wrong = planner.made().problems(function);
        if (!wrong.isEmpty()) return new Tried(Map.of(), List.of(), function.name() + ": " + wrong.getFirst());
        Scenario.Fn fn = new Scenario.Fn(function.name(), List.copyOf(function.params().keySet()), List.copyOf(function.returns().keySet()), "");
        StepsRun steps = new StepsRun(this, state, function, Scenario.Who.ME, true, true, false, null);
        CallResult called = runSteps(steps, fn, function, new ScenarioSetup.Passed(function.id(), Map.of()), args); String problem = called.problem;
        if (problem.isBlank()) problem = fn.returns().stream().filter(result -> !called.outputs.containsKey(result)).findFirst().map(result -> result + " could not be read: " + steps.unread(result)).orElse("");
        if (problem.isBlank() && steps.made.isEmpty()) problem = function.name() + " did not make the call that decides: " + steps.skipped();
        if (problem.isBlank() && steps.made.stream().noneMatch(call -> call.decision.is(Answer.Meaning.ACCEPTED))) problem = notAccepted(state.run, steps.made.getLast().at);
        if (problem.isBlank() && !state.problems.isEmpty() && steps.made.stream().noneMatch(call -> call.decision.is(Answer.Meaning.ACCEPTED))) problem = state.problems.getFirst();
        return Tried.of(called.outputs, state, problem);
    }

    /** Runs a project function once, outside any scenario; a parameter that {@code args} leaves out goes out as captured. Blocking; an interrupt stops it. Never throws. */
    public Tried tryFunction(ProjectFunction function, Map<String, String> args, String sessionProfileId) {
        Scenario.Fn fn = new Scenario.Fn(function.name(), List.copyOf(function.params().keySet()), List.copyOf(function.returns().keySet()), "");
        CaseState state = alone(function, sessionProfileId);
        try {
            if (function.ofSteps()) return trySteps(function, args, state);
            FlowDefinition flow = planner.flow(function).orElse(null);
            if (flow == null) return new Tried(Map.of(), List.of(), "The flow is missing");
            String part = planner.partProblem(function, planner.flow(function.flowId()).orElse(flow), function.params().values());
            for (var place : function.params().entrySet()) if (part.isEmpty()) part = ScenarioPlanner.placeProblem(flow, place.getKey(), place.getValue());
            if (!part.isEmpty()) return new Tried(Map.of(), List.of(), function.name() + ": " + part);
            if (flow.steps().stream().noneMatch(FlowStep::enabled)) return new Tried(Map.of(), List.of(), "The flow has no enabled steps");
            Map<String, String> filled = new LinkedHashMap<>();
            Map<String, FunctionSlots.NotGiven> captured = FunctionSlots.notGiven(flow, function);
            for (String param : fn.params()) if (args.get(param) != null) filled.put(param, args.get(param)); // the others go out as captured
                else if (!captured.containsKey(param)) return new Tried(Map.of(), List.of(), function.name() + ": “" + param + "” needs a value, because it is a variable of the flow without a default");
            CallResult called = callFunction(state, fn, function, new ScenarioSetup.Passed(function.id(), Map.of()), filled, Scenario.Who.ME, null, true);
            String unread = fn.returns().stream().filter(result -> !called.outputs.containsKey(result)).findFirst().map(result -> result + " could not be read").orElse("");
            return new Tried(called.outputs, state.sent, tryProblem(state, flow, function, called.problem.isBlank() ? unread : called.problem, state.answered));
        } catch (Stopped stopped) { Thread.currentThread().interrupt(); return Tried.of(Map.of(), state, "Stopped"); }
        catch (RequestLimit limit) { return Tried.of(Map.of(), state, "Request limit reached"); }
        catch (RuntimeException failed) { return Tried.of(Map.of(), state, shortMessage(failed)); }
    }

    /**
     * Why a function did not do its work, or "": {@code problem} with the refusal before it that may be its cause, else the
     * step that counts was not accepted: the one chosen as “Step that decides”, or any that changes something.
     *
     * @param answered what it sent
     */
    String tryProblem(CaseState state, FlowDefinition flow, ProjectFunction function, String problem, List<StepSent> answered) {
        Map<String, StepSent> last = new LinkedHashMap<>(); // a step sent again after a sign-in counts as it ended
        latest(state.run, answered).forEach(sent -> last.put(sent.id(), sent));
        List<StepSent> inside = last.values().stream().filter(StepSent::innerChange).toList();
        List<FlowStep> steps = flow.steps().stream().filter(FlowStep::enabled).toList();
        FlowStep decides = steps.stream().filter(step -> step.id().equals(function.decides())).findFirst().orElse(null);
        List<FlowStep> count = decides != null ? List.of(decides) : steps.stream().filter(ScenarioPlanner::changesState).toList();
        boolean none = count.stream().noneMatch(step -> last.containsKey(step.id()));
        // It only reads, or “find it, else create it” found it: the flow may end when it has what it needs.
        if (count.isEmpty() || none && decides == null && !function.returns().isEmpty()) count = steps.stream().filter(step -> last.containsKey(step.id())).reduce((first, second) -> second).map(List::of).orElse(List.of());
        else if (problem.isBlank() && none)
            problem = label(flow, count.getLast()) + " was not sent: the flow ended before it or left it out";
        for (FlowStep step : problem.isBlank() ? count : steps) {
            StepSent sent = last.get(step.id());
            String said = sent == null || !problem.isBlank() && sent.record.responseStatusCode() <= 0 ? "" : notAccepted(state.run, sent);
            if (!said.isEmpty()) return (problem.isBlank() ? said : problem + ". Before that, " + said)
                    + inside.stream().filter(each -> each.answer.is(Answer.Meaning.ACCEPTED)).findFirst().map(each -> ", but " + each.label + " inside it was accepted (" + each.answer.shown() + ")").orElse("");
        }
        if (problem.isBlank() && decides == null) for (StepSent each : inside) { String said = notAccepted(state.run, each); if (!said.isEmpty()) return said; }
        // An unclear answer (a redirect) is no success when something went wrong before it, such as a lost session.
        boolean accepted = count.stream().map(step -> last.get(step.id())).filter(java.util.Objects::nonNull).allMatch(sent -> sent.answer.is(Answer.Meaning.ACCEPTED));
        return problem.isBlank() && !accepted && !state.problems.isEmpty() ? state.problems.getFirst() : problem;
    }
    private static String notAccepted(RunState run, StepSent sent) {
        Answer answer = sent.answer; int status = sent.record.responseStatusCode();
        return switch (answer.meaning()) {
            case ACCEPTED -> "";
            case REFUSED -> sent.label + " was refused with " + answer.shown();
            case SESSION_LOST -> sent.label + " answered " + answer.shown() + ": the session has ended" + (run.renewalFailed.containsKey(sent.who) ? ", and signing in again did not help: " + run.renewalFailed.get(sent.who) : "");
            case UNCLEAR -> status < 400 && !answer.ruled() ? "" : sent.label + " answered " + answer.shown() + ", which does not say that it was accepted";
            case NO_ANSWER -> sent.label + " got no answer";
            case NOT_SENT -> sent.label + " was not sent";
        };
    }

    private CallResult callFunction(CaseState state, String functionName, Map<String, String> args, Scenario.Who who, Mutation mutation, boolean blocks) {
        ScenarioSetup.Passed passed = state.run.setup.functions().get(functionName);
        return callFunction(state, state.run.scenario.function(functionName), planner.projectFunction(passed.functionId()).orElseThrow(), passed, args, who, mutation, blocks);
    }

    CallResult callFunction(CaseState state, Scenario.Fn fn, ProjectFunction project, ScenarioSetup.Passed passed, Map<String, String> args,
                            Scenario.Who who, Mutation mutation, boolean blocks) {
        if (project.ofSteps()) return runSteps(new StepsRun(this, state, project, who, blocks, false, false, null), fn, project, passed, args);
        FlowDefinition source = planner.flow(project).orElseThrow();
        String left = FunctionSlots.sentAsCaptured(source, project, fn.params().stream().filter(param -> args.get(param) != null).map(passed::name).collect(java.util.stream.Collectors.toSet()));
        if (!left.isEmpty()) (blocks ? state.asCaptured : state.run.readAsCaptured).add(ScenarioPlanner.sentAs(fn.name(), who, left));
        Prepared prepared = prepare(source, fn, project, passed, args); String problem = "", ended = ""; Map<String, String> finalVariables;
        try {
        if (mutation != null && mutation.change == Scenario.Change.OTHER_PERSON) {
            int target = index(prepared.flow, mutation.stepId); Map<String, String> variables = prepared.variables; finalVariables = variables;
            for (int part = 0; part < 3; part++) {
                int from = part == 0 ? 0 : part == 1 ? target : target + 1, to = part == 0 ? target - 1 : part == 1 ? target : prepared.flow.steps().size() - 1;
                if (from > to) continue;
                var called = invoke(state, range(prepared.flow, from, to), part == 1 ? Scenario.Who.OTHER : who, variables, blocks);
                variables = called.variables(); finalVariables = variables;
                if (called.ended() != null) ended = endedBy(state, prepared.flow, called);
                if (!called.problem().isBlank() || !ended.isEmpty()) { problem = called.problem(); break; }
            }
        } else if (mutation != null && mutation.change == Scenario.Change.BORROW) {
            Map<String, String> variables = state.borrowed == null ? prepared.variables : state.borrowed;
            var second = invoke(state, mutate(prepared.flow, mutation), who, variables, blocks); finalVariables = second.variables(); problem = second.problem(); if (second.ended() != null) ended = endedBy(state, prepared.flow, second);
        } else {
            FlowDefinition flow = mutation == null ? prepared.flow : mutate(prepared.flow, mutation);
            var called = invoke(state, flow, who, prepared.variables, blocks);
            finalVariables = called.variables(); problem = called.problem(); if (called.ended() != null) ended = endedBy(state, flow, called);
        }
        } catch (Halt halt) { if (halt.variables != null) halt.outputs = outputs(fn, project, passed, halt.variables); throw halt; } // what was answered by then still counts for the clean-up
        return new CallResult(outputs(fn, project, passed, finalVariables), problem, ended); // as the flow ended: that is what its own next step would send
    }

    private static Map<String, String> outputs(Scenario.Fn fn, ProjectFunction project, ScenarioSetup.Passed passed, Map<String, String> variables) {
        Map<String, String> outputs = new LinkedHashMap<>();
        for (String result : fn.returns()) {
            ProjectFunction.Slot slot = project.returns().get(passed.name(result)); String key = slot.isVariable() ? slot.selector() : "__out_" + result;
            if (variables.containsKey(key)) outputs.put(result, variables.get(key));
        }
        return outputs;
    }

    private static String person(CaseState state, Scenario.Who who) { return state.run.setup.person(who); }

    private FlowCaller.Called invoke(CaseState state, FlowDefinition flow, Scenario.Who who, Map<String, String> variables, boolean blocks) {
        return invoke(state, flow, who, variables, blocks, state.suffix.isEmpty() ? "" : " (" + state.named + ")" + state.suffix);
    }

    private FlowCaller.Called invoke(CaseState state, FlowDefinition flow, Scenario.Who who, Map<String, String> variables, boolean blocks, String suffix) {
        checkStopped(); int steps = (int) flow.steps().stream().filter(FlowStep::enabled).count();
        if (state.run.requests + steps > state.run.setup.maxRequests() - state.run.reserved) throw new RequestLimit();
        state.run.allowDeciding(flow.steps(), 1);
        if (blocks) {
            for (FlowStep step : flow.steps()) if (step.enabled())
                state.blockExpected.add(new ExpectedStep(step.id(), label(flow, step)));
        }
        int from = state.answered.size(); Gate gate = new Gate(state.run);
        var called = record(state, flow, who, caller.call(flow, person(state, who), variables, gate), blocks, suffix);
        if (cancelled(called)) throw new Stopped(called, steps);
        if (gate.hit != null) throw gate.hit.knowing(called.variables());
        List<StepSent> sent = state.answered.subList(from, state.answered.size());
        int lost = lostFrom(sent, flow);
        if (lost < 0 || state.endRefused) return called;
        if (!mayHaveChanged(sent.subList(lost + 1, sent.size()), flow)) return signInAndGoOn(state, flow, who, called, lost, blocks, suffix);
        StepSent gone = sent.get(lost); String cell = state.mutation == null ? "" : state.mutation.cell, step = who + gone.id() + cell;
        boolean before = state.run.renewedFor.contains(step); // of a changed flow the change itself may be why, so that is tried once in a run
        if (before && cell.isEmpty()) state.run.renewalFailed.putIfAbsent(who, STAYED);
        boolean again = !before && signIn(state.run, who, person(state, who));
        if (again) { state.run.renewedFor.add(step); if (blocks) state.renewed(who); }
        state.problems.add("The session of " + who.shown() + " was lost at " + gone.label + " (it answered " + gone.answer.shown() + "). A later request may have been carried out all the same, so nothing was sent again"
                + (again ? "; signed in again for what comes next. Run this case again on its own" : before && !cell.isEmpty() ? "; signing in again was not tried: it did not help this change earlier in this run" : "; signing in again did not help: " + state.run.renewalFailed.get(who)));
        return called;
    }
    private static final String STAYED = "signing in again worked, but the answer stayed the same";

    /** Position of the answer that lost the session, else -1. */
    private static int lostFrom(List<StepSent> sent, FlowDefinition flow) {
        for (int i = 0; i < sent.size(); i++) {
            StepSent each = sent.get(i);
            if (each.inner != null) continue; // nothing can be sent again from the middle of a triggered flow
            if (!each.answer.is(Answer.Meaning.SESSION_LOST) && each.record.failureType() != dev.nquangit.corestra.flow.execution.ExecutionFailureType.SESSION_BINDING) continue;
            return flow.steps().stream().noneMatch(step -> step.id().equals(each.record.stepId())) ? -1 : i;
        }
        return -1;
    }

    /** Whether one of these requests may have changed something, so that it must not be sent twice. */
    private static boolean mayHaveChanged(List<StepSent> sent, FlowDefinition flow) {
        return sent.stream().anyMatch(later -> !later.answer.is(Answer.Meaning.REFUSED) && !later.answer.is(Answer.Meaning.SESSION_LOST) && !later.answer.is(Answer.Meaning.NOT_SENT)
                && (later.innerChange() || later.inner == null && flow.steps().stream().anyMatch(step -> step.id().equals(later.record.stepId()) && ScenarioPlanner.changesState(step))));
    }

    /**
     * Signs in again and sends the flow from the request that lost the session on, once. A person for whom that did not work is
     * not signed in again in this run: a server that says “refused” with 401 would get one login per request.
     */
    private FlowCaller.Called signInAndGoOn(CaseState state, FlowDefinition flow, Scenario.Who who, FlowCaller.Called called, int lost, boolean blocks, String suffix) {
        RunState run = state.run;
        String profile = person(state, who);
        if (!signIn(run, who, profile)) return called;
        if (blocks) state.renewed(who);
        StepSent gone = state.answered.get(state.answered.size() - called.records().size() + lost);
        FlowDefinition rest = range(flow, index(flow, gone.record.stepId()), flow.steps().size() - 1);
        if (run.requests + rest.steps().stream().filter(FlowStep::enabled).count() > run.setup.maxRequests() - run.reserved) throw new RequestLimit().knowing(called.variables());
        run.allowDeciding(rest.steps(), 1);
        if (blocks) for (int i = lost; i < called.records().size(); i++) state.blockSent.removeLast(); // the answers below replace them
        int from = state.answered.size(); Gate gate = new Gate(run);
        var again = record(state, rest, who, caller.call(rest, profile, called.variables(), gate), blocks, suffix);
        if (cancelled(again)) throw new Stopped(again, (int) rest.steps().stream().filter(FlowStep::enabled).count());
        if (gate.hit != null) throw gate.hit.knowing(again.variables());
        if (lostFrom(state.answered.subList(from, state.answered.size()), rest) >= 0) run.renewalFailed.put(who, STAYED);
        state.notes.add("Signed in again as " + who.shown() + " before " + gone.label + " (it answered " + gone.answer.shown() + "); " + (called.records().size() - lost > 1 ? "the flow was sent again from there" : "that request was sent once more"));
        List<StepExecutionRecord> records = new ArrayList<>(called.records().subList(0, lost)); records.addAll(again.records());
        Map<StepExecutionRecord, FlowCaller.Inner> inner = new IdentityHashMap<>(called.inner()); inner.putAll(again.inner());
        return new FlowCaller.Called(List.copyOf(records), again.variables(), again.problem(), inner, again.acted());
    }

    /** Signs a person in, unless that did not help before in this run; false = it did not work, and why is kept. */
    private boolean signIn(RunState run, Scenario.Who who, String profile) {
        if (run.renewalFailed.containsKey(who)) return false;
        String failed = profile.isBlank() ? "it cannot sign in again, because its requests go out as captured; choose a Session profile" : Objects.requireNonNullElse(caller.renew(profile), "");
        checkStopped();
        if (!failed.isBlank()) { run.renewalFailed.put(who, failed); return false; }
        run.works(who, FRESH_MILLIS);
        if (run.current != null) run.current.signIns.add(run.current.calls.size());
        return true;
    }

    /** Whether calls at once were all turned away, at least one of them because the session is gone; one without an answer may have been carried out. */
    private boolean sessionLost(CaseState state, Scenario.Who who, List<FlowCaller.Called> answers) {
        if (Thread.currentThread().isInterrupted()) return false;
        boolean lost = false;
        for (var called : answers) {
            if (called.records().isEmpty()) return false;
            for (StepExecutionRecord record : called.records()) {
                Answer answer = read(state, who, record);
                if (!answer.is(Answer.Meaning.SESSION_LOST) && !answer.is(Answer.Meaning.REFUSED)) return false;
                lost |= answer.is(Answer.Meaning.SESSION_LOST) && !called.inner().containsKey(record);
            }
        }
        return lost;
    }

    private static final String ENDED = "an ended session counts as refused here";
    /** {@link Answer#why()} of an answer that turned a try away before looking at it. */
    static final String BLOCKED = "it was blocked", MAYBE_BLOCKED = "text that means blocked is in it, but the status says accepted";

    private Answer read(CaseState state, Scenario.Who who, StepExecutionRecord record) {
        boolean unsent = record.renderedRequest() == null || record.renderedRequest().isBlank() || switch (record.failureType()) { case REQUEST_PREPARATION, INPUT_ERROR, SESSION_BINDING -> true; default -> false; };
        if (record.responseStatusCode() <= 0) return unsent ? Answer.NOT_SENT : Answer.NO_ANSWER;
        String block = state.blocking == null ? "" : state.blocking.in(record);
        Answer answer = answers.read(person(state, who), record);
        if (!block.isEmpty() && !answer.is(Answer.Meaning.ACCEPTED)) return new Answer(Answer.Meaning.REFUSED, block, BLOCKED, false);
        if (!block.isEmpty() && answer.byStatus()) return new Answer(Answer.Meaning.UNCLEAR, block, MAYBE_BLOCKED, false); // {"token": …, "locked": false} holds the text too
        if (state.endRefused && answer.is(Answer.Meaning.SESSION_LOST)) return new Answer(Answer.Meaning.REFUSED, answer.shown(), ENDED, answer.byStatus());
        return answer.mayBeLost() ? answer.resolved(!state.run.works(who)) : answer;
    }

    /** Why a refusal may have nothing to do with the person's rights, or blank. Not asked of a step that went through for me as it is. */
    private static String unproven(RunState run, Scenario.Who who, StepSent sent, FlowStep step) {
        NormalStep mine = run.normalSteps.get(sent.id()); StepExecutionRecord record = sent.record;
        if (who == Scenario.Who.ME && mine != null && mine.meaning == Answer.Meaning.ACCEPTED) return "";
        String session = record.skippedRules().stream().filter(note -> note.contains(RequestMutationResult.NO_COOKIE)).findFirst().orElse("");
        if (!session.isEmpty()) return "it was sent without a session, " + session.substring(session.indexOf(RequestMutationResult.NO_COOKIE));
        String token = ActorCsrf.mayRefuseToken(record.responseStatusCode()) ? SessionCsrf.notReplaced(record.receivedResponse()) : "";
        if (token.isEmpty()) return "";
        List<String> names = Arrays.stream(token.split("; ")).map(each -> each.split(":", 2)[0].strip()).toList(); MutableHttpRequest request = request(record, step);
        if (request != null && !CsrfTokens.fields(names, request).isEmpty() && captured(names, step, request).isEmpty()) return ""; // a rule of the flow wrote a new one
        return "it may be the CSRF check, because the token was sent as captured: " + token;
    }

    private static boolean cancelled(FlowCaller.Called called) {
        return Thread.currentThread().isInterrupted() || called.records().stream().anyMatch(r -> r.failureType() == dev.nquangit.corestra.flow.execution.ExecutionFailureType.CANCELLED);
    }

    /** Adds what one call sent to the case; only ever on the runner's own thread. */
    private FlowCaller.Called record(CaseState state, FlowDefinition flow, Scenario.Who who, FlowCaller.Called called, boolean blocks, String suffix) {
        if (called.records().isEmpty()) { state.lastAnswer = Answer.NOT_SENT; state.lastStatus = 0; }
        for (int i = 0; i < called.records().size(); i++) {
            StepExecutionRecord record = called.records().get(i); Answer answer = read(state, who, record);
            // A change accepted right after it shows that the session worked.
            if (answer.is(Answer.Meaning.SESSION_LOST) && called.records().subList(i + 1, called.records().size()).stream().anyMatch(later -> read(state, who, later).is(Answer.Meaning.ACCEPTED)
                    && step(flow, called, later) instanceof FlowStep change && ScenarioPlanner.changesState(change))) answer = answer.resolved(false);
            state.lastAnswer = answer; state.lastStatus = record.responseStatusCode();
            boolean refused = answer.is(Answer.Meaning.REFUSED) && !answer.why().equals(BLOCKED);
            FlowCaller.Inner inner = called.inner().get(record); StepSent bare = new StepSent(record, who, "", answer, inner);
            FlowStep step = step(flow, called, record);
            String doubt = blocks && refused ? unproven(state.run, who, bare, step) : "", key = who + bare.id();
            boolean alone = !suffix.contains(AT_ONCE); // the calls of a burst carry one token together: usedTokens() judges them
            String tokens = tokens(record, step);
            if (answer.is(Answer.Meaning.ACCEPTED)) {
                state.run.renewedFor.remove(key);
                if (alone && !SessionCsrf.sentBefore(record.receivedResponse()).isEmpty() && step != null && ScenarioPlanner.changesState(step)) state.run.reusedToken.add(tokens); // a read is accepted with any token
            }
            else if (alone && blocks && doubt.isEmpty() && refused && usedToken(record) && !state.run.reusedToken.contains(tokens))
                doubt = "its CSRF token had already been sent once, and some servers take a token only once. A flow that opens the page again before this request sends a new one";
            if (CaseJudge.effective(state.run, bare).is(Answer.Meaning.ACCEPTED)) { state.run.alive.add(who); state.run.ended.remove(who); }
            else if (answer.is(Answer.Meaning.SESSION_LOST)) state.run.alive.remove(who);
            else if (answer.why().equals(ENDED)) {
                state.run.ended.add(who);
                if (!state.run.alive.contains(who)) state.problems.add("The session of " + who.shown() + " had ended (" + answer.shown() + "), but it was not seen working before, so nothing shows that this case ended it. Add a call as " + (who == Scenario.Who.OTHER ? "other" : "me") + " that is accepted first");
            }
            if (who == Scenario.Who.OTHER) { state.run.otherAsked = true; state.run.otherAccepted |= answer.is(Answer.Meaning.ACCEPTED); }
            String label = step == null ? "request" : (inner == null ? label(flow, step) : inside(flow, inner)) + (blocks && state.named != null ? " (" + state.named + ")" : "") + (blocks ? state.turn : "") + suffix;
            state.sent.add(new ScenarioResult.Sent(label, who.name(), record.responseStatusCode(), cut(record.renderedRequest()), cut(record.receivedResponse()), record.errorMessage(), false, origin(record, step), record.responseStatusCode() > 0 ? answer.why().equals(BLOCKED) ? answer.words().replaceFirst("^refused", "blocked") : answer.words() : "", record.startedAtEpochMillis(), Math.max(0, record.completedAtEpochMillis() - record.startedAtEpochMillis()), state.run.name(person(state, who)), bare.id()));
            StepSent known = new StepSent(record, who, label, answer, inner);
            if (blocks && !state.tried.isEmpty()) state.triedWith.put(known, Map.copyOf(state.tried));
            if (blocks && inner != null && answer.is(Answer.Meaning.SESSION_LOST)) state.problem("The session of " + who.shown() + " was lost at " + label + " (it answered " + answer.shown() + "). That request belongs to a flow that an If/Then rule runs, so nothing was sent again. Run this case again once the session works");
            if (blocks && state.newSession.contains(who)) state.afterSignIn.add(known);
            if (!doubt.isEmpty()) (state.run.inNormal ? state.notes : state.problems).add(label + " was refused with " + answer.shown() + ", but that proves nothing: " + doubt);
            state.answered.add(known);
            if (blocks && (state.focus < 0 || !state.focusExact && state.mutation != null && inner == null && record.stepId().equals(state.mutation.stepId))) {
                state.focusExact = state.mutation != null && inner == null && record.stepId().equals(state.mutation.stepId); state.focus = state.sent.size() - 1;
            }
            if (blocks) state.blockSent.add(known);
            if (blocks && alone && refused) usedUp(state, known, step);
            if (step != null && ScenarioPlanner.changesState(step) && answer.is(Answer.Meaning.ACCEPTED)) oneTime(state.run, record, step).forEach((field, value) -> state.run.spend(field, value, who));
            if (!answer.is(Answer.Meaning.NOT_SENT)) { state.run.requests++; state.run.deciding.merge(CaseJudge.base(record.stepId()), 1, Integer::sum); }
        }
        state.run.progress.accept(new Progress(state.run.cases, state.run.requests, state.label));
        String problem = forPeople(called.problem());
        for (FlowCaller.Acted acted : called.acted()) if (!acted.failed().isBlank()) {
            FlowStep step = flow.steps().stream().filter(each -> each.id().equals(acted.stepId())).findFirst().orElse(null);
            String said = "If/Then rule" + quoted(acted.rule()) + (step == null ? "" : " on " + label(flow, step)) + " did not work: " + forPeople(acted.failed());
            problem = said + (acted.failed().contains("not found") ? ". Choose another flow in that rule, or turn it off" : "");
            boolean retried = acted.type() == StepActionType.RETRY_CURRENT_STEP || acted.type() == StepActionType.RETRY_FLOW_FROM_START; // it was sent as often as it may be: the last answer still counts
            if (blocks && !retried) state.problem(problem);
        }
        return new FlowCaller.Called(called.records(), called.variables(), problem, called.inner(), called.acted());
    }

    /** The step a record belongs to, of the flow itself or of one it triggered; null = unknown. */
    private static FlowStep step(FlowDefinition flow, FlowCaller.Called called, StepExecutionRecord record) {
        FlowCaller.Inner inner = called.inner().get(record);
        return inner != null ? inner.step() : flow.steps().stream().filter(each -> each.id().equals(record.stepId())).findFirst().orElse(null);
    }

    /** “2 approve → payOld”. */
    private String inside(FlowDefinition flow, FlowCaller.Inner inner) {
        FlowStep first = inner.via().getFirst();
        return java.util.stream.Stream.concat(java.util.stream.Stream.of(flow.steps().stream().filter(each -> each.id().equals(first.id())).findFirst().map(each -> label(flow, each)).orElse(first.name())),
                java.util.stream.Stream.concat(inner.via().stream().skip(1), java.util.stream.Stream.of(inner.step())).map(FlowStep::name)).collect(java.util.stream.Collectors.joining(" → "));
    }

    /** "[SESSION_BINDING] " and the like are codes for the log, not for people. */
    private static String forPeople(String problem) {
        return problem.replaceAll("\\[[A-Z_]+]\\s*", "").replace("failed: Request failed: ", "failed: ").replace("No response received from Montoya HTTP send", "the server did not answer")
                .replaceAll("Step '(.*?)' failed: Required injection failed: (?:missing variables|Missing manual variable): ([^;]*)(;.*)?", "Step '$1' could not be sent: it needs $2, which no step before it gave");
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
            if (value == null) continue; // not given: sent as captured
            if (slot.isVariable()) variables.put(slot.selector(), value);
            else {
                int at = index(steps, slot.stepId()); FlowStep step = steps.get(at); InjectRule.Target target = InjectRule.Target.valueOf(slot.kind()); List<InjectRule> rules = new ArrayList<>(step.injectRules());
                rules.removeIf(rule -> rule.enabled() && same(rule, target, slot.selector()));
                boolean quoted = args.containsKey(QUOTED + param), asText = quoted && !value.isBlank() && target == InjectRule.Target.REQUEST_JSON_PATH; // or "5" would become the number the field held
                rules.add(new InjectRule(UUID.randomUUID().toString(), "Scenario " + param, true, target, slot.selector(), value.isBlank() ? InjectRule.ValueSourceType.STATIC : InjectRule.ValueSourceType.VARIABLE, "__arg_" + param, value.isBlank() ? value : "", InjectRule.WriteStrategy.OVERWRITE, asText ? List.of("json") : quoted ? List.of() : jsonTransforms(step, target, slot.selector(), value)));
                variables.put("__arg_" + param, asText ? com.fasterxml.jackson.databind.node.TextNode.valueOf(value).toString() : value); steps.set(at, step.withInjectRules(rules));
            }
        }
        for (String result : fn.returns()) {
            ProjectFunction.Slot slot = project.returns().get(passed.name(result)); if (slot.isVariable()) continue;
            int at = index(steps, slot.stepId()); FlowStep step = steps.get(at); List<ExtractRule> rules = new ArrayList<>(step.extractRules());
            rules.add(new ExtractRule(UUID.randomUUID().toString(), "Scenario " + result, true, ExtractRule.SourceSide.RESPONSE, ExtractRule.ExtractorType.valueOf(slot.kind()), slot.selector(), "__out_" + result, List.of()).withJsonResultMode(FunctionSlots.every(slot) ? ExtractRule.JsonResultMode.ALL : ExtractRule.JsonResultMode.SINGLE));
            steps.set(at, step.withExtractRules(rules));
        }
        return new Prepared(copy(flow, steps), Map.copyOf(variables));
    }

    private static List<String> jsonTransforms(FlowStep step, InjectRule.Target target, String selector, String value) {
        if (target != InjectRule.Target.REQUEST_JSON_PATH) return List.of();
        try { List<JsonNode> found = JsonPathSelector.select(JSON.readTree(step.requestTemplate().body()), selector); if (!found.isEmpty() && found.getFirst().isNumber() && JsonCast.valid("number", value)) return List.of("number"); }
        catch (Exception ignored) { }
        String text = value.strip();
        return Set.of("null", "true", "false").contains(value) || (text.startsWith("[") || text.startsWith("{")) && JsonCast.valid("json", text) ? List.of("json") : List.of();
    }

    private static FlowDefinition mutate(FlowDefinition flow, Mutation mutation) {
        List<FlowStep> steps = new ArrayList<>(flow.steps()); int at = index(steps, mutation.stepId);
        switch (mutation.change) {
            case SKIP, BORROW -> {
                steps.set(at, steps.get(at).withEnabled(false));
                if (!mutation.lost.isEmpty()) steps = LostValue.send(steps, at, mutation.lost, mutation.empty);
            }
            case REPEAT -> steps.add(at + 1, copyId(steps.get(at), steps.get(at).id() + COPY + UUID.randomUUID()));
            case AGAIN_LATER -> steps.add(mutation.later + 1, copyId(steps.get(at), steps.get(at).id() + COPY + UUID.randomUUID()));
            case SWAP -> Collections.swap(steps, at, at + 1); case OTHER_PERSON -> { }
        }
        return copy(flow, steps);
    }

    private List<Mutation> mutations(Scenario.Block block, ScenarioSetup setup) {
        List<Mutation> result = new ArrayList<>(); var passed = setup.functions().get(block.mutate()); var project = planner.projectFunction(passed.functionId()).orElseThrow();
        FlowDefinition flow = FlowStepEffective.materialize(planner.flow(project).orElseThrow()); List<FlowStep> enabled = flow.steps().stream().filter(FlowStep::enabled).toList();
        for (var cell : planner.cells(block.mutate(), setup)) if (cell.on() && block.changes().contains(cell.change())) {
            int at = index(enabled, cell.stepId());
            boolean both = at + 1 < enabled.size() && ScenarioPlanner.changesState(enabled.get(at)) && ScenarioPlanner.changesState(enabled.get(at + 1));
            switch (cell.change()) {
                case SKIP -> {
                    Set<String> lost = LostValue.of(flow, enabled, at); String skip = "Skip " + cell.stepLabel(), names = String.join(", ", lost);
                    if (lost.isEmpty()) { result.add(new Mutation(cell.change(), cell.stepId(), -1, skip, cell.key(), both)); continue; }
                    if (LostValue.canLeaveOut(enabled, at, lost)) result.add(new Mutation(cell.change(), cell.stepId(), -1, skip + ", send no " + names, cell.key(), both, lost, false, LostValue.partly(enabled, at, lost)));
                    result.add(new Mutation(cell.change(), cell.stepId(), -1, skip + ", send " + (lost.size() == 1 ? "an empty " : "empty ") + names, cell.key(), both, lost, true, false));
                }
                case REPEAT -> result.add(new Mutation(cell.change(), cell.stepId(), -1, "Repeat " + cell.stepLabel(), cell.key(), both));
                case SWAP -> result.add(new Mutation(cell.change(), cell.stepId(), -1, "Swap " + cell.stepLabel() + " and " + label(flow, enabled.get(at + 1)), cell.key(), both));
                case BORROW -> result.add(new Mutation(cell.change(), cell.stepId(), -1, "Skip " + cell.stepLabel() + ", borrow " + enabled.get(at).extractRules().stream().filter(ExtractRule::enabled).map(ExtractRule::targetVariableName).distinct().collect(java.util.stream.Collectors.joining(", ")), cell.key(), both));
                case OTHER_PERSON -> result.add(new Mutation(cell.change(), cell.stepId(), -1, cell.stepLabel() + " as other person", cell.key(), both));
                case AGAIN_LATER -> { for (int later = at + 1; later < enabled.size(); later++) result.add(new Mutation(cell.change(), cell.stepId(), later, cell.stepLabel() + (later == enabled.size() - 1 ? " again at the end" : " again after " + label(flow, enabled.get(later))), cell.key(), both)); }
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
        return block.function() + (arguments && !block.with().isEmpty() ? "(" + String.join(", ", block.with().values()) + ")" : "") + (block.name() != null ? " (" + block.name() + ")" : "") + (block.as() == null ? "" : block.as().as());
    }

    static List<Vary> varies(List<Scenario.Block> blocks) { List<Vary> out = new ArrayList<>(); for (var block : blocks) { if (block.kind() == Scenario.Block.Kind.VARY && !block.oneCase()) out.add(new Vary(block.varied(), block.values())); out.addAll(varies(block.blocks())); } return out; }
    static Iterable<Map<String, String>> combinations(List<Vary> varies, Map<String, String> base) {
        return () -> new Iterator<>() {
            private final Map<String, String> current = new LinkedHashMap<>(base);
            private final List<List<List<ScenarioPlanner.Item>>> choices = new ArrayList<>();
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
                        choices.add(ScenarioPlanner.tuples(varies.get(depth).names, varies.get(depth).values, current));
                        indexes[depth] = 0;
                    }
                    List<List<ScenarioPlanner.Item>> values = choices.get(depth);
                    if (indexes[depth] < values.size()) {
                        put(current, varies.get(depth).names, values.get(indexes[depth]++));
                        depth++;
                        while (choices.size() > depth) choices.removeLast();
                    } else {
                        choices.removeLast(); varies.get(depth).names.forEach(name -> clear(current, name)); depth--;
                    }
                }
            }
        };
    }
    static void put(Map<String, String> context, List<String> names, List<ScenarioPlanner.Item> values) {
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i); ScenarioPlanner.Item item = values.get(i);
            clear(context, name); context.put(name, item.value()); if (item.text()) context.put(QUOTED + name, "");
            item.marks().forEach((mark, value) -> context.put(mark + name, value));
        }
    }
    static void clear(Map<String, String> context, String name) { for (String mark : List.of("", QUOTED, Calculation.INPUT, Calculation.DOTS, Calculation.HOW, Calculation.BAD, Calculation.NEAR)) context.remove(mark + name); }
    /** "null" in quotes is another case than null; a long text is named by its ends, its length and, unless it is one repeated letter, a mark of its own: a verdict hangs on the name. */
    static String shown(Map<String, String> values, String name) {
        String value = values.get(name), text = brief(value, 60);
        return value.isBlank() || values.containsKey(QUOTED + name) && !values.containsKey(Calculation.BAD + name) && (ScenarioPlanner.values(quote(value), Map.of()).size() != 1 || JsonCast.valid("json", value)) ? "\"" + text + "\"" : text;
    }
    private static String quote(String value) { return value.contains("\"") ? "'" + value.replace("'", "") + "'" : "\"" + value + "\""; }
    /** A text of more than {@code most} characters by its ends, its length and its hash; one that was shortened so already stays. */
    static String brief(String value, int most) {
        if (value.length() <= most || shortened(value)) return value;
        boolean same = value.chars().distinct().count() == 1;
        return value.substring(0, value.offsetByCodePoints(0, 20)) + "…" + (same ? "" : value.substring(value.offsetByCodePoints(value.length(), -10))) + " (" + value.length() + " characters" + (same ? ")" : String.format(", #%08x)", value.hashCode()));
    }
    static boolean shortened(String value) { return value.length() < 100 && BRIEF.matcher(value).matches(); }
    private static final java.util.regex.Pattern BRIEF = java.util.regex.Pattern.compile("(?s).{20}…(?:.{10} \\(\\d+ characters, #[0-9a-f]{8}| \\(\\d+ characters)\\)");
    private static String caseLabel(Map<String, String> values, List<Vary> varies, Variant variant) { List<String> parts = new ArrayList<>(); Set<String> names = new LinkedHashSet<>(); for (Vary vary : varies) for (String name : vary.names) if (names.add(name)) parts.add(name + " = " + shown(values, name)); if (!variant.label.isEmpty()) parts.add(variant.label); return parts.isEmpty() ? "Whole scenario" : String.join(", ", parts); }

    /** The value read for a term, or null when it was not read. */
    static String value(Readings readings, Scenario.Rule rule, Scenario.Term term, Map<String, String> context) {
        ValueKey key = keyOf(rule, term, context);
        return key == null ? null : readings.values.get(key);
    }
    /** Which value a term reads; null when it is asked with something the case did not give (readValues says so). */
    static ValueKey keyOf(Scenario.Rule rule, Scenario.Term term, Map<String, String> context) {
        Map<String, String> args = new LinkedHashMap<>();
        try { for (var e : rule.with().entrySet()) args.put(e.getKey(), ScenarioPlanner.render(e.getValue(), context)); }
        catch (IllegalArgumentException missing) { return null; }
        return new ValueKey(term.call(), Map.copyOf(args), rule.person(term), term.get());
    }

    static BigDecimal sum(RunState run, Scenario.Rule rule, Readings readings, Map<String, String> context, List<String> reasons) {
        BigDecimal sum = BigDecimal.ZERO;
        for (Scenario.Term term : rule.value()) {
            String raw = value(readings, rule, term, context); if (raw == null) return null;
            BigDecimal value = run.number(keyOf(rule, term, context), raw); if (value == null) { reasons.add(notANumber(term, raw)); return null; }
            BigDecimal times; try { times = term.times().isBlank() ? BigDecimal.ONE : run.number(term.times(), context, null); } catch (IllegalArgumentException missing) { reasons.add(missing.getMessage()); return null; }
            if (times == null) { reasons.add("The factor of " + term.get() + " is not a number that can be read for certain (" + ScenarioPlanner.render(term.times(), context) + ")"); return null; }
            String factor = ScenarioPlanner.render(term.times(), context).strip();
            if (ONE_DOT.matcher(factor).matches() && !Calculation.made(term.times(), context) && Boolean.TRUE.equals(run.dotsOf(rule, context))) { reasons.add("“" + factor + "” may mean " + plain(number(factor, true)) + " or " + plain(times) + ", because the values beside it group thousands with dots. Write " + plain(number(factor, true)) + " or " + plain(times)); return null; }
            sum = sum.add(value.multiply(times));
        }
        return sum;
    }

    static String text(RunState run, Readings readings, Scenario.Rule rule, Map<String, String> context) {
        List<String> values = new ArrayList<>();
        for (var term : rule.value()) { String raw = value(readings, rule, term, context); if (raw != null) values.add(readAs(raw, run.dotsOf(keyOf(rule, term, context)))); }
        return String.join(" + ", values);
    }
    /** A value as the server wrote it, plus the number it was taken for when that is not obvious: "1.200 VND (read as 1200)". */
    public static String readAs(String raw) { return readAs(raw, null); }
    private static String readAs(String raw, Boolean dots) {
        String text = raw.strip();
        BigDecimal number = text.matches("[+-]?\\d+(\\.\\d+)?([eE][+-]?\\d+)?") && !ONE_DOT.matcher(text).matches() ? null : number(raw, dots);
        return number == null ? display(raw) : plain(number).equals(text) ? raw : raw + " (read as " + plain(number) + ")";
    }
    /** Numbers as people write them: a JSON number read as a double comes back as 5.0038E7. */
    static String display(String raw) {
        return raw.matches("[+-]?\\d{1,30}(\\.\\d{1,30})?([eE][+-]?\\d{1,2})?") && raw.matches(".*[.eE].*") ? plain(new BigDecimal(raw)) : raw;
    }
    /** e.g. "balance.sent + received × 25200 of me": all of the sum, or a gain would be blamed on its first value. */
    static String valueLabel(Scenario.Rule rule, Map<String, String> context) {
        StringBuilder out = new StringBuilder(); String call = ""; boolean mixed = rule.value().stream().map(rule::person).distinct().count() > 1;
        for (Scenario.Term term : rule.value()) {
            if (!out.isEmpty()) out.append(" + ");
            if ((mixed || !term.call().equals(call)) && !term.call().equals(term.get())) out.append(term.call()).append('.'); // "balance", not "balance.balance"
            call = term.call(); out.append(term.get());
            if (!term.times().isBlank()) {
                String times; try { times = ScenarioPlanner.render(term.times(), context); } catch (IllegalArgumentException missing) { times = term.times(); }
                out.append(" × ").append(times);
            }
            if (mixed) out.append(" of " + rule.person(term));
        }
        return mixed ? out.toString() : out + (" of " + (rule.value().isEmpty() ? Scenario.Who.ME : rule.person(rule.value().getFirst())));
    }
    /** The smallest step each value of the rule was seen in, added up: what rounding once on every side can cost. */
    static BigDecimal unit(RunState run, Scenario.Rule rule, Map<String, String> context, Readings... all) {
        BigDecimal sum = BigDecimal.ZERO;
        for (Scenario.Term term : rule.value()) {
            int digits = 0;
            for (Readings readings : all) { BigDecimal read = run.number(keyOf(rule, term, context), value(readings, rule, term, context)); if (read != null) digits = Math.max(digits, read.scale()); }
            BigDecimal times = term.times().isBlank() ? BigDecimal.ONE : number(term.times(), context, null);
            sum = sum.add(BigDecimal.ONE.movePointLeft(digits).multiply(times.abs()));
        }
        return sum;
    }
    static String changed(Scenario.Rule rule, BigDecimal measured) { return !rule.changes() ? "ended at " + plain(measured) : measured.signum() == 0 ? "did not change" : "changed by " + signed(measured); }
    private static String notANumber(Scenario.Term term, String raw) {
        return term.call() + "." + term.get() + (number(raw, true) == null ? " is not one number: '" + shorten(raw) + "'"
                : " is “" + shorten(raw) + "”, and its dot may group thousands or start the decimals; let the function read a plain number" + (ONE_DOT.matcher(raw.strip()).matches() ? ". If it starts the decimals, write the limit with decimals too, such as -1.0 or -1.1250" : ""));
    }
    private static String signed(BigDecimal value) { return value.signum() > 0 ? "+" + plain(value) : plain(value); }
    static String plain(BigDecimal value) { value = value.stripTrailingZeros(); return value.scale() < 0 ? value.setScale(0).toPlainString() : value.toPlainString(); }
    private static String shorten(String value) { value = value.replaceAll("\\s+", " ").strip(); return value.length() <= 60 ? value : value.substring(0, 59) + "…"; }
    static String shortMessage(Throwable failed) { return shorten(Objects.requireNonNullElse(failed.getMessage(), failed.getClass().getSimpleName())); }
    static String cut(String value) { value = Objects.requireNonNullElse(value, ""); return value.length() <= TEXT_LIMIT ? value : value.substring(0, TEXT_LIMIT) + "… cut"; }
    static void checkStopped() { if (Thread.currentThread().isInterrupted()) throw new Stopped(); }
    private static boolean same(InjectRule rule, InjectRule.Target target, String selector) { return rule.target() == target && (target == InjectRule.Target.REQUEST_HEADER ? rule.targetSelector().equalsIgnoreCase(selector) : rule.targetSelector().equals(selector)); }
    private static int index(FlowDefinition flow, String id) { return index(flow.steps(), id); }
    private static int index(List<FlowStep> steps, String id) { for (int i = 0; i < steps.size(); i++) if (steps.get(i).id().equals(id)) return i; throw new IllegalArgumentException("Step is missing"); }
    /** A step as the flow it comes from numbers it. */
    private String label(FlowDefinition flow, FlowStep step) { return ScenarioPlanner.label(planner.flow(flow.id()).orElse(flow), step); }
    private static FlowDefinition copy(FlowDefinition flow, List<FlowStep> steps) { return new FlowDefinition(flow.id(), flow.name(), flow.description(), true, steps, flow.rules(), AggregationPlan.disabled(), FlowTriggerConfig.none()); }
    private static FlowDefinition range(FlowDefinition flow, int first, int last) { List<FlowStep> steps = new ArrayList<>(); for (int i = 0; i < flow.steps().size(); i++) steps.add(flow.steps().get(i).withEnabled(i >= first && i <= last && flow.steps().get(i).enabled())); return copy(flow, steps); }
    private static FlowStep copyId(FlowStep s, String id) { return new FlowStep(id, s.name(), s.enabled(), s.notes(), s.requestTemplate(), s.extractRules(), s.injectRules(), s.preconditions(), s.errorStrategy(), s.lastResponseRaw(), s.triggerRule(), s.includeInAggregation(), s.conditionActionRules(), s.sendModeOverride(), s.manualInjectRulesEnabled(), s.targetRule(), s.organizerLog()); }

    /** A list that makes cases; {@code names} = what one case takes from it. */
    record Vary(List<String> names, String values) { }
    /** Before the name of a value or argument: it was written in quotes, so it is sent as a text whatever it looks like. No name can start with it. */
    static final String QUOTED = "\"";
    /**
     * @param bothChange the step and the one after it both change something
     * @param lost       variables only the skipped step gives, which later steps send {@code empty} or not at all
     * @param partly     they are not sent, except where there is no request without them, such as in a path
     */
    record Mutation(Scenario.Change change, String stepId, int later, String label, String cell, boolean bothChange, Set<String> lost, boolean empty, boolean partly) {
        Mutation(Scenario.Change change, String stepId, int later, String label, String cell, boolean bothChange) { this(change, stepId, later, label, cell, bothChange, Set.of(), false, false); }
    }
    /** How one case differs from the others: a changed step, an order of blocks, or neither. */
    private record Variant(String label, String cell, Mutation mutation, List<Integer> order) { }
    private record Prepared(FlowDefinition flow, Map<String, String> variables) { }
    /** @param ended which If/Then rule ended the flow, or blank; {@code steps} is set when it was a function made of steps */
    record CallResult(Map<String, String> outputs, String problem, String ended, StepsRun steps) { CallResult(Map<String, String> outputs, String problem, String ended) { this(outputs, problem, ended, null); } }
    private record ValueCall(String function, Map<String, String> args, Scenario.Who who) { }
    record ValueKey(String function, Map<String, String> args, Scenario.Who who, String result) {
        /** Whether a term reads this value, whatever it is asked with. */
        boolean reads(Scenario.Rule rule, Scenario.Term term) { return term.call().equals(function) && term.get().equals(result) && rule.person(term) == who; }
    }
    record Readings(Map<ValueKey, String> values, int atRequests, boolean success) { }
    /** @param inner set when the request belongs to a flow that an If/Then rule of the function runs, else null */
    record StepSent(StepExecutionRecord record, Scenario.Who who, String label, Answer answer, FlowCaller.Inner inner) {
        /** The step within its function; {@code key} tells a repeated copy from the original. */
        String id() { return path(true) + CaseJudge.base(record.stepId()); }
        String key() { return path(false) + record.stepId(); }
        private String path(boolean base) { return inner == null ? "" : inner.via().stream().map(FlowStep::id).map(id -> base ? CaseJudge.base(id) : id).collect(java.util.stream.Collectors.joining(" → ")) + " → "; }
        boolean innerChange() { return inner != null && ScenarioPlanner.changesState(inner.step()); }
        /** Whether nobody can say what became of it; a limit says that it was turned away. */
        private boolean open() { int status = record.responseStatusCode(); return answer.is(Answer.Meaning.NO_ANSWER) || answer.is(Answer.Meaning.UNCLEAR) && status != 429 && status != 423; }
    }
    /** What the normal run got for a step. */
    record NormalStep(String response, Answer.Meaning meaning, String redirect) { }
    /**
     * One call of a function and what became of it.
     *
     * @param name     function and arguments as written in the scenario, so that approving two orders is the same call
     * @param steps    the enabled steps of its unchanged flow
     * @param sent     the answer that counts of each step that was sent, those of triggered flows included; {@code all} has every request
     * @param at       the request that decided; null = none was sent
     * @param blocker  the step before the changed place that did not work, so the change was not tested; else null
     * @param copy     the repeated request; null when nothing was repeated
     * @param skipped  the change leaves out the very step that decides
     * @param block    where it stands in the scenario; {@code args} is what it was asked with, {@code outputs} what it gave
     * @param decides  the step whose answer counts
     * @param atOnce   how many calls were made at the same time with this one; 0 = it was made alone
     */
    record Call(String name, Scenario.Who who, List<FlowStep> steps, List<StepSent> sent, List<StepSent> all, Mutation mutation, StepSent at, Answer decision, StepSent blocker, StepSent copy, boolean skipped, int atOnce, Scenario.Block block, Map<String, String> args, Map<String, String> outputs, Target decides) {
        /** The answer that turned this call away because of the tries before it, or null. */
        Answer blocked() { return decided() ? turnedAway() : null; }
        /** The same for the step the call ended at, which may come before the one that decides. */
        Answer turnedAway() { return at != null && at.answer.why().equals(BLOCKED) ? at.answer : null; }
        /** Whether the step that decides was answered. Else {@code at} is an earlier step that did not work, and nobody judged this call. */
        boolean decided() { return at != null && (at.inner == null ? at.id().equals(steps.get(decides.at).id()) : at.innerChange() && innerDecides(steps, decides)); }
        /** Each time the step that decides was sent, as a call of its own: once, unless an If/Then rule sent it again. */
        List<Call> tries(RunState run) {
            List<StepSent> each = !decided() ? List.of() : all.stream().filter(one -> one.id().equals(at.id())).toList();
            return each.size() < 2 ? List.of(this) : each.stream().map(one -> new Call(name, who, steps, sent, all, mutation, one, CaseJudge.effective(run, one), blocker, copy, skipped, atOnce, block, args, outputs, decides)).toList();
        }
        /** A step that was turned away in the same words while the one that decides still answered: a limit of its own, not this block. */
        StepSent otherBlock() { return turnedAway() != null ? null : sent.stream().filter(each -> (at == null || !each.id().equals(at.id())) && each.answer.why().equals(BLOCKED)).findFirst().orElse(null); }
        /** 429 or 423 where no answer rule says what that means. */
        boolean limited() { return decision.is(Answer.Meaning.UNCLEAR) && !decision.ruled() && at != null && (at.record.responseStatusCode() == 429 || at.record.responseStatusCode() == 423); }
        /** The person and the function. */
        String key() { return who + " " + function(); }
        Call of(Scenario.Block block, Map<String, String> args, Map<String, String> outputs) { return new Call(name, who, steps, sent, all, mutation, at, decision, blocker, copy, skipped, atOnce, block, args, outputs, decides); }
        Call named(String name) { return new Call(name, who, steps, sent, all, mutation, at, decision, blocker, copy, skipped, atOnce, block, args, outputs, decides); }
        String function() { return block == null ? name : block.function(); }
        boolean repeats() { return mutation != null && (mutation.change == Scenario.Change.REPEAT || mutation.change == Scenario.Change.AGAIN_LATER); }
        String label() { return at != null ? at.label : decides.label; }
    }
    record ExpectedStep(String id, String label) { }
    /**
     * @param whole   everything was sent and accepted
     * @param refusal it is OK only because it was refused
     * @param refused the first refusal, "403 on 3 Submit", or null
     */
    private record CaseOutcome(ScenarioResult result, Map<Integer, BigDecimal> measures, String unchangedFailure, boolean blind, Map<String, NormalStep> steps, boolean whole, Set<String> refusal, Set<String> called, String refused) { }
    /**
     * Nothing more may be sent. {@code variables} = what the flow knew when that came while it ran, {@code outputs} = what the function gives of it; null = nothing was sent.
     * {@code complete} = of this call nothing is left to do: every request of it was answered, or it keeps the rest itself. {@code problem} = what went wrong with it all the same.
     */
    abstract static class Halt extends RuntimeException {
        Map<String, String> variables, outputs; boolean complete; String problem = "";
        Halt(String text) { super(text); }
    }
    static final class RequestLimit extends Halt {
        final String what;
        RequestLimit() { this("The request limit", "Request limit reached"); }
        RequestLimit(String what, String note) { super(note); this.what = what; }
        RequestLimit knowing(Map<String, String> variables) { this.variables = variables; return this; }
    }
    /** Asked before every request of calls that run now, so that no If/Then rule goes past a limit. The calls of a burst share one, on their own threads. */
    private static final class Gate implements java.util.function.Function<FlowStep, String> {
        private final RunState run; private final Map<String, Integer> sent = new HashMap<>(); private int all;
        /** The limit that stopped a request, or null. */
        RequestLimit hit;
        Gate(RunState run) { this.run = run; }
        @Override public synchronized String apply(FlowStep step) {
            String id = CaseJudge.base(step.id());
            RequestLimit limit = run.requests + all >= run.setup.maxRequests() - run.reserved ? new RequestLimit() : run.overDeciding(id, sent.getOrDefault(id, 0) + 1);
            if (limit != null) { hit = limit; return limit.getMessage(); }
            all++; sent.merge(id, 1, Integer::sum);
            return "";
        }
    }
    static final class Stopped extends Halt {
        Stopped() { super(null); }
        Stopped(FlowCaller.Called called, int steps) {
            super(null); variables = called.variables();
            complete = called.records().size() >= steps && called.records().stream().noneMatch(each -> each.failureType() == dev.nquangit.corestra.flow.execution.ExecutionFailureType.CANCELLED);
        }
    }
    /**
     * A call that a function made of steps made besides the one that decides.
     *
     * @param step     which one, the same in every case
     * @param chosen   the user said which call decides, so this one does not
     * @param cleaning it was part of a clean-up
     */
    record Inner(Call call, String step, boolean chosen, boolean cleaning) { }
    static final class CaseState {
        final RunState run; final Map<String, String> context; final Mutation mutation; final List<Integer> order; final String label; final List<String> problems = new ArrayList<>(), notes = new ArrayList<>(); final List<ScenarioResult.Sent> sent = new ArrayList<>(); final List<StepSent> blockSent = new ArrayList<>(); final List<ExpectedStep> blockExpected = new ArrayList<>(); Map<String, String> borrowed; int lastStatus, focus = -1; /** Calls of a stopped burst without an answer. */ int open; boolean stop, focusExact, /** The values were watched for as long as a late change may take. */ watched, /** They were, to the very end, so what moves afterwards is not late. */ watchedAll, /** A rule is broken by a value that did not move. */ standing, /** Something that must be refused was accepted, and no value moved. */ still; /** Why the values were not watched to the end, or null. */ String cutShort; /** A planned call was not made. */ boolean cut;
        final List<Call> calls = new ArrayList<>(); /** Calls made at the same time, burst by burst. */ final List<Burst> bursts = new ArrayList<>(); /** Everything sent, value reads included. */ final List<StepSent> answered = new ArrayList<>(); Answer lastAnswer = Answer.NOT_SENT;
        CaseState(RunState run, Map<String, String> context, Variant variant, String label) { this.run = run; this.context = context; this.mutation = variant.mutation; this.order = variant.order; this.label = label; }
        /** The blocks of this case: of Every order only those in its sequence. */
        List<Scenario.Block> planned() { return planned(run.scenario.run()); }
        private List<Scenario.Block> planned(List<Scenario.Block> blocks) {
            return blocks.stream().flatMap(block -> block.kind() == Scenario.Block.Kind.ORDERS ? order.stream().distinct().map(block.blocks()::get) : java.util.stream.Stream.of(block)).toList();
        }
        /** Which way functions made of steps went, and what their calls answered; {@code replay} = the ways of an earlier run, when this case is only made into a flow. */
        final List<ScenarioResult.Turn> path = new ArrayList<>(); java.util.Deque<ScenarioResult.Turn> replay; int stepRuns; /** Behind the name of every request sent now. */ String suffix = "";
        void took(boolean blocks, String text, List<String> took) { if (blocks && replay == null) path.add(new ScenarioResult.Turn(sent.size(), text, took)); }
        void waiting(String seconds) { run.progress.accept(new Progress(run.cases, run.requests, (label.isEmpty() ? "" : label + " · ") + "waiting " + seconds + " s")); }
        /** What functions made of steps called besides what decides; and the same around each answer that decides. */
        final List<Inner> inner = new ArrayList<>(); final Map<StepSent, List<Inner>> around = new IdentityHashMap<>();
        /** Clean-up that waits until the values of this case were read, the last function first; null = it is made at once. */
        java.util.Deque<StepsRun> later;
        int position(StepSent sent) { for (int i = 0; i < answered.size(); i++) if (answered.get(i) == sent) return i; return -1; }
        /** Clean-up that did not work: this case keeps its verdict, the ones after it may start from another state. */
        final List<String> cleanUps = new ArrayList<>();
        void cleanUp(String why) {
            if (replay != null) return;
            cleanUps.add(why); notes.add(why); String all = why + ". The cases after it may start from another state";
            if (run.warnings.size() < 20 && !run.warnings.contains(all)) run.warnings.add(all);
        }
        /** The call that runs takes an ended session as the refusal it looks for. */
        boolean endRefused;
        /** Refused requests with one-time fields an accepted one had sent with the same value. */
        final Map<StepSent, List<String>> usedUp = new IdentityHashMap<>();
        /** People signed in again after something of this case had worked for them, and what was sent as them since: another session, which has not done what the old one did. */
        final Set<Scenario.Who> newSession = new HashSet<>(); final Set<StepSent> afterSignIn = Collections.newSetFromMap(new IdentityHashMap<>());
        /** Such a sign-in came at another function than the ones that had worked: one of those may have ended the session on purpose. */
        Blocking blocking; /** Position in {@code calls} of each call during which somebody was signed in again. */ final List<Integer> signIns = new ArrayList<>();
        boolean endedByCall; String calling = ""; /** Name of the call that runs, or null. */ String named;
        void renewed(Scenario.Who who) {
            endedByCall |= calls.stream().anyMatch(call -> call.who == who && call.decision.is(Answer.Meaning.ACCEPTED) && !call.name.startsWith(calling + "{"));
            if (blockSent.stream().anyMatch(each -> each.who == who && CaseJudge.effective(run, each).is(Answer.Meaning.ACCEPTED))) newSession.add(who);
        }
        void problem(String why) { if (!problems.contains(why)) problems.add(why); }
        /** How many Repeats are around the call that runs, and what its earlier rounds gave that is gone now. */
        int rounds; /** Which value of “All of them in one case” runs: " · #3 v = 10". */ String turn = ""; /** The same by name, and what each request was sent with. */ final Map<String, String> tried = new LinkedHashMap<>(); final Map<StepSent, Map<String, String>> triedWith = new IdentityHashMap<>(); final Set<String> dropped = new LinkedHashSet<>();
        /** An If/Then rule of the user ended a flow before the step that decides. */
        boolean endedByRule;
        /** In a Repeat a call starts afresh: without an id of its own, the calls after it must not work on the one of the round before. */
        void newRound(Scenario.Block block) {
            if (rounds == 0) return;
            List<String> gone = context.keySet().stream().filter(key -> key.startsWith(block.result() + ".")).toList();
            gone.forEach(key -> { context.remove(key); context.remove(Calculation.DOTS + key); });
            dropped.addAll(gone);
        }
        /** What its calls sent as captured because nobody gave it a value. */
        final Set<String> asCaptured = new LinkedHashSet<>();
        /** What was calculated in this case and how: "amount = 101, calculated as …". */
        final Set<String> how = new LinkedHashSet<>();
        /** Notes how {@code text} became a number, when Corestra calculated it or an input in it. */
        void calculated(String what, String text) { calculated(what, text, context); }
        void calculated(String what, String text, Map<String, String> context) {
            try {
                if (Calculation.is(text)) { var made = Calculation.of(text, context); how.add(what + " = " + plain(made.value()) + ", calculated as " + made.how()); }
                for (String name : ScenarioPlanner.names(text)) if (context.containsKey(Calculation.INPUT + name)) calculated(name, context.get(name), context);
            } catch (IllegalArgumentException open) { /* said where the value was needed */ }
        }
        /** At most five of them: a repeat may calculate another number in every round. */
        List<String> how() { List<String> all = List.copyOf(how); return all.size() <= 6 ? all : java.util.stream.Stream.concat(all.stream().limit(5), java.util.stream.Stream.of("… and " + (all.size() - 5) + " more calculated values; the requests show them")).toList(); }
        /** Keeps a result for the calls after it, with what is known by now about its dots. */
        void gave(Scenario.Block block, Map<String, String> args, Scenario.Who who, String name, String value) {
            String key = block.result() + "." + name; Boolean dots = run.dotsOf(new ValueKey(block.function(), Map.copyOf(args), who, name));
            context.put(key, value); if (dots == null) context.remove(Calculation.DOTS + key); else context.put(Calculation.DOTS + key, dots.toString());
        }
        boolean through() { return calls.stream().anyMatch(call -> call.decision.is(Answer.Meaning.ACCEPTED)); }
    }
    static final class RunState {
        /** Requests kept for clean-up that still has to be made. */
        int reserved;
        final List<CleanUp> cleanUpLeft = new ArrayList<>();
        /** How often the call that decides was left out, by function and call. */
        final Map<String, Integer> leftOut = new LinkedHashMap<>();
        /** Who a step of a function is always sent as: somebody of the test with this very session, whose sign-in it then shares, else a person of its own. */
        Scenario.Who fixed(String profile) {
            for (Scenario.Who who : java.util.stream.Stream.concat(java.util.stream.Stream.of(Scenario.Who.ME, Scenario.Who.OTHER), setup.people().keySet().stream().map(Scenario.Who::of)).toList()) if (setup.person(who).equals(profile)) return who;
            Set<String> taken = new HashSet<>(setup.people().keySet()); scenario.people().forEach(person -> taken.add(person.name()));
            String name = name(profile).isBlank() ? "a session that is not there" : name(profile).strip(), free = name;
            for (int i = 2; !Scenario.Who.of(free).named() || taken.contains(free); i++) free = name + " " + i;
            setup = setup.withPerson(Scenario.Who.of(free), profile); return Scenario.Who.of(free);
        }
        /** Both change once, when the lists that a function gives were read; the setup also when a function names a person of its own. */
        Scenario scenario; ScenarioSetup setup; /** What the inputs were when the run began, as part of every finding. */ final List<String> asGiven = new ArrayList<>(); String listNote = ""; /** The function before each case ran once already, for the lists. */ boolean putBack; final Consumer<ScenarioResult> results; final Consumer<Progress> progress; final Memory memory = new Memory(); int cases; int requests; int runtimeFailures, blind, failedNormal; Map<Integer, BigDecimal> normal = Map.of(); Map<String, NormalStep> normalSteps = Map.of(); Readings after; CaseState current;
        DiffIgnoreRules ignore = DiffIgnoreRules.builtIn();
        final List<String> warnings = new ArrayList<>(); final Map<String, Integer> refusals = new TreeMap<>(); int accepted; boolean steady;
        /** Why a person could not be signed in again. */
        final Map<Scenario.Who, String> renewalFailed = new HashMap<>();
        /** Until when (nanoTime) the session of a person is known to work. */
        private final Map<Scenario.Who, Long> works = new HashMap<>();
        void works(Scenario.Who who, long millis) { works.merge(who, System.nanoTime() + millis * 1_000_000, (a, b) -> a - b > 0 ? a : b); }
        boolean works(Scenario.Who who) { Long until = works.get(who); return until != null && until - System.nanoTime() > 0; }
        /** settled = the wait for late values is known ({@code lateBy}); moved = some accepted case has changed a value. */
        /** Server and CSRF field whose token was accepted a second time by a request that changes something, so it is no one-time token. */
        final Set<String> reusedToken = new HashSet<>();
        /** Values the scenario itself wrote as an argument, not one an answer gave. */
        final Set<String> given = new HashSet<>();
        /** Values of one-time fields in accepted requests that change something, by origin and field. */
        final Map<String, Set<String>> spent = new HashMap<>();
        void spend(String field, String value, Scenario.Who who) { if (!spent.computeIfAbsent(field, any -> new HashSet<>()).add(value)) proof.computeIfAbsent("again " + field, any -> new LinkedHashSet<>()).add(who); }
        /** {@code after} as it was read once a clean-up was done, or null. */ Readings cleaned;
        boolean inNormal, settled, moved, otherAsked, otherAccepted; long lateBy;
        /** Values that changed while nothing was sent. */
        final Set<ValueKey> restless = new HashSet<>();
        /** What the readings of a value showed about its dots, by value ({@link ValueKey} without the person) and by "balance.money" for all its arguments. */
        private final Map<Object, Dots> dots = new HashMap<>();
        private static final class Dots {
            /** Dots group thousands; dots start the decimals; "950.000" without a unit was seen; so was a whole number below 1000. */
            boolean thousands, decimals, open, small;
            Boolean known() { return thousands == decimals ? null : thousands; }
            /** Whether a bare "950.000" can be neither: it was seen beside both styles, or beside "0" or "751", which both styles write. */
            boolean unclear() { return thousands && decimals || known() == null && open && small; }
        }
        private static List<Object> places(ValueKey key) { return List.of(List.of(key.function, key.args, key.result), key.function + "." + key.result); }
        void written(ValueKey key, String raw) {
            String text = raw.strip(), name = key.function + "." + key.result; Boolean shown = dots(raw); boolean open = ONE_DOT.matcher(text).matches(), warned = false;
            for (Object place : places(key)) {
                Dots seen = dots.computeIfAbsent(place, ignored -> new Dots()); Boolean known = seen.known(); boolean unclear = seen.unclear();
                seen.open |= open; seen.small |= text.matches("[+-]?\\d{1,3}");
                seen.thousands |= Boolean.TRUE.equals(shown); seen.decimals |= Boolean.FALSE.equals(shown) || text.matches("[+-]?[1-9]\\d{3,}");
                boolean news = seen.open && known == null && (Boolean.TRUE.equals(seen.known()) || !unclear && seen.unclear());
                regrouped |= news;
                if (news && cases > 0 && !warned) { warned = true; warnings.add(name + (Boolean.TRUE.equals(seen.known()) ? " writes" : " may write") + " thousands with dots, which showed only in case " + (cases + 1) + " (" + shorten(raw) + "); before it, a value such as 950.000 was read as 950. Run the earlier cases again"); }
            }
        }
        BigDecimal number(ValueKey key, String raw) {
            Boolean known = dotsOf(key);
            return known == null && raw != null && key != null && ONE_DOT.matcher(raw.strip()).matches() && unclear(key) ? null : ScenarioRunner.number(raw, known);
        }
        private boolean unclear(ValueKey key) { return places(key).stream().map(dots::get).anyMatch(seen -> seen != null && seen.unclear()); }
        /** Whether the dots of a value group thousands (true) or start the decimals (false); null when it has not shown, or both did. */
        Boolean dotsOf(ValueKey key) {
            if (key == null) return null;
            for (Object place : places(key)) { Dots seen = dots.get(place); if (seen != null && (seen.thousands || seen.decimals && place instanceof List)) return seen.known(); } // decimals of another wallet say nothing about this one
            return null;
        }
        /** A limit written with decimals (-1.0) says that a bare 950.125 beside it has decimals as well. */
        void readsLikeItsLimit(Scenario.Rule rule, Map<String, String> context) {
            if (rule.refuse() != null || rule.must().text() || rule.againstNormal()) return;
            if (Calculation.made(rule.than(), context) || tries(rule.than(), context)) return; // Corestra wrote it, so it shows nothing
            try { if (!Boolean.FALSE.equals(ScenarioRunner.dots(ScenarioPlanner.render(rule.than(), context)))) return; } catch (IllegalArgumentException missing) { return; } // the judge says so
            for (Scenario.Term term : rule.value()) { ValueKey key = keyOf(rule, term, context); if (key != null) dots.computeIfAbsent(places(key).getFirst(), ignored -> new Dots()).decimals = true; }
        }
        /** The same for the money of a rule, which its limit is written like: -100.000. */
        Boolean dotsOf(Scenario.Rule rule, Map<String, String> context) {
            List<Boolean> all = rule.value().stream().map(term -> dotsOf(keyOf(rule, term, context))).toList();
            return all.contains(true) ? Boolean.TRUE : all.contains(false) ? Boolean.FALSE : null;
        }
        BigDecimal limit(Scenario.Rule rule, String text, Map<String, String> context) { return number(text, context, dotsOf(rule, context)); }
        /** The same as {@link ScenarioRunner#number}, but of a value this run tries only what is clearly one number counts: how the server reads 1.000 or 10% is what is tested. */
        BigDecimal number(String text, Map<String, String> context, Boolean dots) { return tries(text, context) ? Calculation.clear(ScenarioPlanner.render(text, context).strip(), null) : ScenarioRunner.number(text, context, dots); }
        /** Whether a value of a list stands in it as somebody typed it, not calculated. */
        private boolean tries(String text, Map<String, String> context) { return !Calculation.is(text) && ScenarioPlanner.names(text).stream().anyMatch(name -> triedNames().contains(name) && !"false".equals(context.get(Calculation.DOTS + name))); }
        /** Cases that were accepted and moved nothing, and when (nanoTime), while their change may still come. */
        final Map<String, Long> quiet = new LinkedHashMap<>();
        /** Those of them that got a verdict. */
        final Map<String, List<ScenarioResult>> quietRows = new HashMap<>();
        /** Starts the key of a clean-up that moved nothing although others did. */
        static final String CLEAN_UP = "the clean-up of ";
        List<String> quietCases() { return quiet.keySet().stream().filter(name -> !name.startsWith(CLEAN_UP)).toList(); }
        void movedAfterQuiet() {
            if (quietCases().isEmpty()) return; // a clean-up was late, and no row says anything about that
            warnings.add("The values moved after " + quiet() + " had been judged, so that row may be wrong. The server may work with a delay: raise the wait under Limits and test again");
            doubtQuiet();
        }
        private static final String LATE = "The values moved after this case had been judged, so it may have done that. Raise the wait under Limits and test again";
        /** Numbers of the rows that were doubted so. */
        final Set<Integer> movedLater = new HashSet<>();
        /** The values moved later: any of these cases may have done it, so their OK is taken back. */
        void doubtQuiet() {
            quiet.keySet().stream().map(quietRows::remove).filter(java.util.Objects::nonNull).flatMap(List::stream).forEach(row -> {
                unconfirmed.remove(row); blamed.remove(row);
                movedLater.add(row.number());
                List<String> reasons = new ArrayList<>(row.reasons()); reasons.addFirst(LATE);
                if (row.verdict() == ScenarioResult.Verdict.CHECK) row = with(row, row.verdict(), reasons); // it may say that nothing happened
                if (row.verdict() != ScenarioResult.Verdict.OK) { results.accept(row.withOpen(LATE)); return; } // the finding stands; when the user allows it, this is still open
                replace(with(row, ScenarioResult.Verdict.NO_ANSWER, reasons));
            });
        }
        String quiet() {
            List<String> all = quietCases(), last = all.subList(Math.max(0, all.size() - 3), all.size());
            return "“" + String.join("” or “", last) + "”" + (all.size() > 3 ? " or one of " + (all.size() - 3) + " before them" : "");
        }
        boolean quietWatched, stillWatched;
        /** A value was seen to move during a clean-up; the first clean-up after a case that moved one was watched; a value could not be read after one. */
        boolean cleanUpMoves, cleanUpWatched, cleanUpUnread;
        /** A case with a clean-up was watched to the end; how the clean-ups behind such cases moved each value. */
        boolean cleanUpLearned; int cleanUpTries; final Set<String> cleanUpWays = new HashSet<>();
        /** One moved a value after a case that had moved none, so from then on such a case is watched to the end: else nobody can tell which of them did it. */
        boolean cleanUpAlone;
        /** The case runs once more after its values moved: that they do not now is no difference after one look. */
        boolean mayBeLate;
        /** What the normal run read, to measure it again once it shows how its numbers are written ({@code regrouped}). */
        Readings normalBefore, normalAfter; Map<String, String> normalContext; boolean regrouped;
        /** Person, step and change for which a sign-in was made without sending the step again; an unchanged one until it is accepted. */
        final Set<String> renewedFor = new HashSet<>();
        /** Rules on a text that the unchanged flow itself does not keep, by position. */
        final Set<Integer> normalBreaks = new HashSet<>();
        /** The deciding steps (id, name) and how often each step was sent. */
        final Map<String, String> deciders = new HashMap<>(); final Map<String, Integer> deciding = new HashMap<>();
        boolean mayDecide(List<FlowStep> steps, int times) { return setup.maxDeciding() == 0 || over(steps, times) == null; }
        void allowDeciding(List<FlowStep> steps, int times) {
            String step = setup.maxDeciding() == 0 ? null : over(steps, times);
            if (step == null) return;
            throw limit(step, 0);
        }
        /** The limit that {@code more} requests of a step go past, or null. */
        RequestLimit overDeciding(String step, int more) { return setup.maxDeciding() > 0 && deciders.containsKey(step) && deciding.getOrDefault(step, 0) + more > setup.maxDeciding() ? limit(step, more - 1) : null; }
        private RequestLimit limit(String step, int now) {
            int sent = deciding.getOrDefault(step, 0) + now, most = setup.maxDeciding(); String name = deciders.get(step);
            return new RequestLimit("The limit for " + name, name + (sent >= most ? " was sent " + sent : " would be sent more than " + most) + (most == 1 ? " time" : " times") + ", the most you allow");
        }
        private String over(List<FlowStep> steps, int times) {
            for (String step : deciders.keySet()) {
                long now = steps.stream().filter(each -> each.enabled() && CaseJudge.base(each.id()).equals(step)).count() * times;
                if (now > 0 && deciding.getOrDefault(step, 0) + now > setup.maxDeciding()) return step;
            }
            return null;
        }
        private final java.util.function.UnaryOperator<String> names; private final Map<String, String> known = new HashMap<>();
        String name(String id) { return known.computeIfAbsent(id == null ? "" : id, one -> one.isBlank() ? "as captured" : Objects.toString(names.apply(one), "")); }
        RunState(Scenario scenario, ScenarioSetup setup, Consumer<ScenarioResult> results, Consumer<Progress> progress, java.util.function.UnaryOperator<String> names) { this.names = names; this.scenario = scenario; this.setup = setup; Map<String, String> inputs = ScenarioPlanner.inputValues(scenario, setup);
            scenario.inputs().forEach(input -> { String value = inputs.getOrDefault(input.name(), ""); if (!value.isBlank()) asGiven.add(Allowed.given(input.name(), value)); }); this.results = results; this.progress = progress; }
        /** The last call that was blocked after refused tries ("guess was blocked with 429 in “…”"), or null, and who and what was accepted since. */
        String block; private final Set<String> sinceBlock = new HashSet<>();
        /** Whom or what a block stops nobody can see: until the same person and function was accepted again, a refusal may be that block. */
        void afterBlock(CaseState state, List<Call> made) {
            for (Call call : made) if (call.decision.is(Answer.Meaning.ACCEPTED)) sinceBlock.add(call.key());
            for (Call call : made) if (call.turnedAway() != null) { block = call.block.shown() + " was blocked with " + call.turnedAway().shown() + " in “" + state.label + "”"; sinceBlock.clear(); }
                else if (block != null && (call.decision.is(Answer.Meaning.REFUSED) || call.limited()) && (call.block == null || call.block.blockedAfter() == null) && !sinceBlock.contains(call.key()))
                    state.problems.add(call.label() + (call.limited() ? " answered " : " was refused with ") + call.decision.shown() + ", but that proves nothing: " + block + ", and that block may still hold. Test this on its own, once the block is over");
        }
        /** Person and function of the calls that were accepted in the cases so far. */
        private final Set<String> worked = new HashSet<>();
        /** Whether anything was accepted or refused so far. */
        private boolean answered;
        boolean everWorked(Call call) { return worked.contains(call.key()); }
        /** Whether a refused call had been accepted in an earlier case and in no place of this one: what it needs may be used up since. */
        boolean workedBefore(CaseState state, Call refused) {
            return everWorked(refused) && state.calls.stream().noneMatch(call -> call.decision.is(Answer.Meaning.ACCEPTED) && refused.key().equals(call.key()));
        }
        /** Rows that are OK because of a refusal, while nothing has gone through after them. */
        final Map<ScenarioResult, Set<String>> unconfirmed = new LinkedHashMap<>(); // with the refused person and function
        /** Rows that say what the server did with a value without accepting or refusing it (500), likewise. */
        final Map<ScenarioResult, Set<String>> blamed = new LinkedHashMap<>();
        /** Without a changed flow: what the cases that were accepted had called, and the last such case that was OK, else the first. */
        final Map<Set<String>, Good> good = new LinkedHashMap<>();
        /** The most calls first: one run may answer for all. */
        List<Set<String>> goodOnes() { return good.keySet().stream().sorted(Comparator.comparing(Set::size)).toList().reversed(); }
        /** What the case that runs once more at the end was the first time, or null. */
        ScenarioResult first;
        /** Leaves them as they are, but says what was not checked. */
        void unconfirmed(String why) {
            boolean mutates = ScenarioPlanner.mutation(scenario) != null; Set<String> once = new LinkedHashSet<>();
            for (var open : unconfirmed.entrySet()) {
                ScenarioResult row = open.getKey(); String name = goodOnes().stream().filter(called -> called.containsAll(open.getValue())).findFirst().map(called -> "“" + good.get(called).label + "”").orElse("");
                if (!name.isEmpty()) once.add(name);
                List<String> reasons = new ArrayList<>(row.reasons()); reasons.add("Not checked: whether " + (mutates ? "the unchanged flow still works" : (name.isEmpty() ? "a call that was accepted" : name) + " is still accepted") + " after it (" + why + "). If something it needs is used up, this refusal proves nothing");
                replace(with(row, row.verdict(), reasons));
            }
            if (!unconfirmed.isEmpty()) warnings.add((unconfirmed.size() == 1 ? "One refusal was" : unconfirmed.size() + " refusals were") + " not checked by running " + (mutates ? "the unchanged flow" : once.isEmpty() ? "a case that was accepted" : String.join(" and ", once)) + " once more (" + why + "). If something " + (unconfirmed.size() == 1 ? "it needs" : "they need") + " is used up, such as a one-time code, " + (unconfirmed.size() == 1 ? "it proves" : "they prove") + " nothing.");
            unconfirmed.clear();
        }
        /** People whose session was seen working, and those whose session has ended in the case that runs. */
        final Set<Scenario.Who> alive = new HashSet<>(), ended = new HashSet<>();
        /** Functions a rule reads that change something each time. */
        final Set<String> changingReads = new LinkedHashSet<>();
        /** Who had what accepted in this run: a function; the same with its arguments; the same with the CSRF token it was captured with. */
        private final Map<String, Set<Scenario.Who>> proof = new HashMap<>();
        /** Rows that are OK because something was refused, by number, until the end shows whether that request can be accepted at all. */
        final Map<Integer, Resting> resting = new LinkedHashMap<>();
        private record Resting(ScenarioResult row, List<Claim> claims, List<String> context) { }
        /** @param why what to say when nobody had {@code needs} accepted; @param token it is about a captured token, so the refusal shows nothing at all */
        private record Claim(String needs, Scenario.Who who, String why, String token) { }

        private String proofOf(String function, String decides) { return setup.functions().get(function).functionId() + "|" + decides; }
        private String asked(String function, Map<String, String> args) {
            Map<String, String> places = new TreeMap<>(); args.forEach((name, value) -> { if (!name.startsWith(QUOTED)) places.put(setup.functions().get(function).name(name), value); });
            return "|with " + places;
        }
        void accepted(String function, String decides, Map<String, String> args, Scenario.Who who) {
            String key = proofOf(function, decides);
            for (String each : List.of(key, key + asked(function, args))) proof.computeIfAbsent(each, any -> new LinkedHashSet<>()).add(who);
        }

        /** The CSRF fields of a request of the call which nothing has written since it was captured, or blank. */
        private static String capturedToken(Call call, StepSent sent) {
            FlowStep step = stepOf(call, sent); MutableHttpRequest request = request(sent.record, step);
            if (request == null || !ScenarioPlanner.changesState(step)) return "";
            return captured(CsrfFields.COMMON, step, request).stream()
                    .filter(field -> field.checked(request)).map(field -> field.name() + "=" + field.value()).distinct().sorted().collect(java.util.stream.Collectors.joining("&"));
        }

        /** Notes what this OK rests on. With Change the flow, the normal run has shown that the flow works. */
        void rests(CaseState state, ScenarioResult row, List<String> context) {
            List<Claim> claims = new ArrayList<>();
            for (Call call : state.calls) {
                if (!call.decision.is(Answer.Meaning.REFUSED) || call.block.blockedAfter() != null || call.at.answer.why().equals(ENDED)) continue; // these say themselves why it was refused
                String function = call.block.function(), key = proofOf(function, call.steps.get(call.decides.at).id()), said = call.label() + call.who.as() + " was refused with " + call.decision.shown() + ", but "; int status = call.at.record.responseStatusCode();
                if (ScenarioPlanner.mutation(scenario) == null) claims.add(status == 404 || status == 410
                        ? new Claim(key + asked(function, call.args), call.who, said + "no " + function + " with the same values was accepted in this run, so it may not exist any more, or never did. Add a call of " + function + " with these values that must be accepted", "")
                        : new Claim(key, call.who, said + "no " + function + " was accepted in this run, so the refusal may have another reason (closed for everybody, wrong session, broken request). Add a call of " + function + " that must be accepted", ""));
                String token = mayRefuseToken(call.at.record) ? capturedToken(call, call.at) : "", names = token.replaceAll("=[^&]*", "").replace("&", ", ");
                if (!token.isEmpty()) claims.add(new Claim(key + "|token " + token, call.who, said + "that proves nothing: it may be the CSRF check, because the token was sent as captured: " + names + ". Let the flow read the token itself (an extract rule on the page, an inject rule on this step), or turn on CSRF tokens at the Auth Provider", names));
            }
            for (Call call : state.calls) if (call.block.blockedAfter() == null) for (StepSent each : java.util.stream.Stream.of(call.at, call.copy).filter(Objects::nonNull).distinct().toList()) for (String place : state.usedUp.getOrDefault(each, List.of()))
                claims.add(new Claim("again " + place, call.who, each.label.replaceFirst(AT_ONCE + ".*", ", sent at once,") + call.who.as() + " was refused with " + each.answer.shown() + ", but that proves nothing: its " + field(place) + " is the one an accepted request had sent as well, and some servers take such a value only once. "
                        + (csrf(place) ? "To give every request a new one, turn on CSRF tokens at the Auth Provider, or let the flow read it again before each of these requests" : "Give every request a new one: an inject rule on this step that writes {{runtime.uuid}} there"), field(place)));
            if (row.verdict() == ScenarioResult.Verdict.OBSERVED) claims.removeIf(claim -> claim.token.isEmpty()); // it says no more than that it was refused
            if (!claims.isEmpty()) resting.put(row.number(), new Resting(row, claims, context));
        }

        /** Another verdict or other words for a row that was given already. */
        void replace(ScenarioResult row) {
            results.accept(row);
            resting.computeIfPresent(row.number(), (number, old) -> fine(row) ? new Resting(row, old.claims, old.context) : null);
        }

        /** Takes back every OK that rests on a refusal of something nobody had accepted. */
        private void settle() {
            for (Resting each : resting.values()) {
                List<Claim> open = each.claims.stream().filter(claim -> !proof.containsKey(claim.needs)).toList();
                if (open.stream().anyMatch(claim -> !claim.token.isEmpty())) open = open.stream().filter(claim -> !claim.token.isEmpty()).toList(); // the likelier reason says enough
                List<String> reasons = new ArrayList<>(open.stream().map(Claim::why).distinct().toList()); reasons.addAll(each.row.reasons());
                each.claims.stream().filter(claim -> claim.needs.contains("|token ") && proof.containsKey(claim.needs) && !proof.get(claim.needs).contains(claim.who))
                        .map(claim -> "The CSRF token was sent as captured (" + claim.token + "). It was accepted from " + named(List.copyOf(proof.get(claim.needs))) + ", so it was not taken as the reason for the refusal; a server that ties it to one session would refuse " + claim.who.shown() + " for it").distinct().forEach(reasons::add);
                if (reasons.size() == each.row.reasons().size()) continue;
                ScenarioResult row = each.row; boolean nothing = open.stream().anyMatch(claim -> !claim.token.isEmpty());
                List<String> findings = open.isEmpty() || nothing ? List.of() : java.util.stream.Stream.concat(open.stream().map(Claim::why).distinct(), each.context.stream()).toList();
                results.accept(new ScenarioResult(row.number(), row.label(), row.cell(), open.isEmpty() ? row.verdict() : nothing ? ScenarioResult.Verdict.NO_ANSWER : ScenarioResult.Verdict.CHECK, reasons, row.values(), row.sent(), row.focus(), findings, row.open(), row.tried(), row.path()));
            }
            resting.clear();
        }
        /** How many cases there are and were begun, without those that are run once more. */
        long planned; int done; boolean chosen; /** Broken cases that were run once more. */ int again;
        String notTried() { long left = planned - done; return left <= 0 ? "" : ". " + left + (left == 1 ? " case was" : " cases were") + " not tried"; }
        /** What reading the values of the rules sends that nobody gave it. */
        final Set<String> readAsCaptured = new LinkedHashSet<>();
        List<String> asCaptured(CaseState state) { return java.util.stream.Stream.concat(state.asCaptured.stream(), readAsCaptured.stream()).distinct().toList(); }
        final List<Unsure> unsure = new ArrayList<>();
        /** A broken rule is only a Check when the case uses a value of a list that may belong to somebody else; {@code reasons} then says so. */
        ScenarioResult.Verdict unsure(CaseState state, ScenarioResult.Verdict verdict, List<String> reasons) {
            Unsure why = verdict != ScenarioResult.Verdict.PROVEN ? null : unsure.stream().filter(list -> list.name.isEmpty() || list.values.contains(state.context.get(list.name))).findFirst().orElse(null);
            if (why != null) reasons.add(1, why.why);
            return why == null ? verdict : ScenarioResult.Verdict.CHECK;
        }
        private List<String> triedNames;
        private List<String> triedNames() { if (triedNames == null) triedNames = varies(scenario.run()).stream().flatMap(vary -> vary.names.stream()).distinct().toList(); return triedNames; }
        /** What the lists that make the cases gave to this one. */
        Map<String, String> tried(CaseState state) {
            Map<String, String> values = new LinkedHashMap<>(); for (String name : triedNames()) if (state.context.get(name) instanceof String value) values.put(name, value);
            return values;
        }
        /**
         * What a case is about is a request that decides, not one that only prepares for it: of the first call which gets a value of a list, else of the last call that
         * says what it allows, else of the last one of a person who must be refused, else of the last one that need not be accepted. A call that was accepted
         * and should not have been comes before all of them. Not for a changed flow: there it is the change.
         */
        /** The first accepted call that should not have been: one more than its block allows, or one of a person who must be refused. */
        private Call tooMany(CaseState state) {
            Map<Scenario.Block, List<Call>> blocks = new java.util.IdentityHashMap<>(); List<Call> found = new ArrayList<>();
            for (Call call : state.calls) if (call.block.allow() != null) blocks.computeIfAbsent(call.block, any -> new ArrayList<>()).add(call);
            for (Burst burst : state.bursts) if (burst.block().allow() != null) blocks.put(burst.block(), burst.calls());
            blocks.forEach((block, calls) -> {
                List<Call> accepted = calls.stream().filter(call -> call.decision.is(Answer.Meaning.ACCEPTED)).toList();
                try { int most = ScenarioPlanner.whole(ScenarioPlanner.render(block.allow(), state.context)); if (most >= 0 && most < accepted.size()) found.add(accepted.get(most)); }
                catch (IllegalArgumentException unclear) { /* the judge says so */ }
            });
            // in a case that tries values, such a call of the same person may only prepare for the one that gets the value
            Call tried = tries(state);
            if (found.isEmpty()) for (Call call : state.calls) if ((tried == null || tried.who != call.who) && call.decision.is(Answer.Meaning.ACCEPTED) && !call.block.mustAccept() && scenario.rules().stream().anyMatch(rule -> rule.refuse() == call.who)) found.add(call);
            return found.stream().min(java.util.Comparator.comparingInt(call -> state.answered.indexOf(call.at))).orElse(null);
        }
        /** The first call that gets a value of a list, or null. */
        private Call tries(CaseState state) { return triedNames().isEmpty() ? null : state.calls.stream().filter(call -> call.block.with().values().stream().anyMatch(text -> ScenarioPlanner.namesIn(text).stream().anyMatch(triedNames()::contains))).findFirst().orElse(null); }
        private void lookAtTried(CaseState state, boolean hit) {
            if (state.mutation != null) return;
            List<Call> calls = state.calls;
            Call about = hit ? tooMany(state) : null; if (about == null) about = tries(state);
            for (java.util.function.Predicate<Call> counts : List.<java.util.function.Predicate<Call>>of(call -> call.block.allow() != null && !call.block.allow().isBlank(),
                    call -> !call.block.mustAccept() && scenario.rules().stream().anyMatch(rule -> rule.refuse() == call.who), call -> !call.block.mustAccept(), call -> true)) {
                if (about != null || calls.isEmpty()) break;
                Scenario.Block last = calls.stream().filter(counts).map(call -> call.block).reduce((one, next) -> next).orElse(null);
                about = calls.stream().filter(call -> call.block == last).findFirst().orElse(null); // of calls made again, the first
            }
            StepSent at = about != null && about.at != null ? about.at : state.blockSent.isEmpty() ? null : state.blockSent.getLast(); // it ended before the call that decides: what ended it
            for (int i = 0; i < state.answered.size(); i++) if (state.answered.get(i) == at) state.focus = i;
        }
        List<ScenarioResult.Sent> keep(CaseState state, boolean hit) { lookAtTried(state, hit); return memory.keep(state.sent, hit, Math.max(0, state.focus), planned <= ScenarioPlanner.LONG_LIST ? 1 : Math.min(1, done / (double) planned)); }
        void emit(ScenarioResult result) { current = null; results.accept(result); cases++; }
        /** Calls inside functions made of steps whose refusal did not matter: what decides was accepted after them all the same. */
        final Set<String> harmless = new HashSet<>();
        void count(CaseState state) {
            for (Call call : state.calls) if (call.decision.is(Answer.Meaning.ACCEPTED)) for (Inner each : state.around.getOrDefault(call.at, List.of())) if ((each.call.decision.is(Answer.Meaning.REFUSED) || each.call.decision.is(Answer.Meaning.UNCLEAR)) && state.position(each.call.at) < state.position(call.at)) harmless.add(each.step);
            for (Call call : state.calls) if (call.decision.is(Answer.Meaning.ACCEPTED)) {
                worked.add(call.key());
                if (call.decided()) accepted(call.block.function(), call.steps.get(call.decides.at).id(), call.args, call.who);
            }
            for (Call call : state.calls) for (StepSent each : call.sent) if (each.answer.is(Answer.Meaning.ACCEPTED)) {
                String token = capturedToken(call, each); if (!token.isEmpty()) proof.computeIfAbsent(proofOf(call.block.function(), call.steps.get(call.decides.at).id()) + "|token " + token, any -> new LinkedHashSet<>()).add(call.who);
            }
            answered |= state.calls.stream().anyMatch(call -> call.decision.is(Answer.Meaning.ACCEPTED) || call.decision.is(Answer.Meaning.REFUSED));
            if (state.through()) accepted++;
            else if (!state.calls.isEmpty() && state.calls.stream().allMatch(call -> call.decision.is(Answer.Meaning.REFUSED)) && state.blockSent.stream().noneMatch(each -> each.innerChange() && each.answer.is(Answer.Meaning.ACCEPTED))) refusals.merge(state.calls.getLast().decision.shown(), 1, Integer::sum);
        }
        /** The running case as it is, with everything it sent. */
        void emitUnfinished(String why) {
            CaseState state = current; if (state == null) return;
            String proof = CaseJudge.alreadyProved(state); boolean said = proof != null && control(state.label) && first != null && first.reasons().stream().anyMatch(line -> line.startsWith(proof));
            String proved = said ? null : proof; List<String> reasons = new ArrayList<>(proved != null ? List.of(proved, why) : said ? List.of(why, SAID + "“" + first.label() + "”") : List.of(why)); reasons.addAll(asCaptured(state));
            emit(new ScenarioResult(cases + 1, state.label, state.mutation == null ? "" : state.mutation.cell, unsure(state, proved == null ? ScenarioResult.Verdict.NO_ANSWER : ScenarioResult.Verdict.PROVEN, reasons),
                    reasons, List.of(), keep(state, true), Math.max(0, state.focus)).withTried(tried(state)).withPath(state.path));
        }
        /** Only when the case had begun to act: reading values alone changes nothing. */
        void emitPartial(String why) {
            if (current != null && (!current.blockSent.isEmpty() || current.open > 0)) emitUnfinished(why + ", after " + current.blockSent.size() + (current.blockSent.size() == 1 ? " request" : " requests") + " of it"
                    + (current.open > 0 ? " and with " + current.open + " more on their way, whose answers were not waited for" : "") + "; the server may have acted on them");
        }
        Summary end(End end, String note) {
            if (accepted > 0) unconfirmed(end == End.STOPPED ? "the run was stopped" : end == End.DONE ? "no case that was accepted could be run again" : "the run ended before");
            settle();
            if (accepted == 0 && !refusals.isEmpty() && block == null) warnings.addFirst("Every call was refused (" + refusals.entrySet().stream().map(e -> e.getKey() + (e.getValue() > 1 ? " × " + e.getValue() : "")).collect(java.util.stream.Collectors.joining(", "))
                    + "). If a normal call is refused too, nothing was really tested: try the function once under Functions, and check who it runs as.");
            if (otherAsked && !otherAccepted) warnings.add("Nothing was ever accepted from the other person. If their session does not work at all, “refused” proves nothing: try a function once as them under Functions.");
            leftOut.forEach((call, times) -> warnings.add(call + " decides, and it was not called in " + times + " of " + cases + (cases == 1 ? " case" : " cases") + ". A case without it has no verdict; its way says why"));
            return new Summary(end, cases, requests, note.isBlank() || listNote.isBlank() ? note + listNote : note + ". " + listNote, warnings, cleanUpLeft);
        }
    }
    /** A list that was read as somebody, but with a captured value nobody gave. @param name what its values are called, blank = every case has all of them */
    private record Unsure(String name, Set<String> values, String why) { }
    private static final class Memory {
        /** Characters of the deciding request and of its answer that a finding keeps when the budget is used up. */
        private static final int SHORT = 1_000;
        long ok, hits;
        /** @param part how far the run is, 0–1: half of what findings may take is given out only as it goes on, so that a late one has its texts too */
        List<ScenarioResult.Sent> keep(List<ScenarioResult.Sent> input, boolean hit, int focus, double part) { List<ScenarioResult.Sent> out = new ArrayList<>(input.size()); long used = hit ? hits : ok, most = hit ? (long) (TEXT_BUDGET * (0.5 + part / 2)) : TEXT_BUDGET; for (int i = 0; i < input.size(); i++) { var sent = input.get(i); boolean edge = i < 20 || i >= input.size() - 20; long size = sent.request().length() + sent.response().length(); if (!edge || used + size > most) out.add(hit && i == focus ? sent.shortened(SHORT) : sent.bare()); else { out.add(sent); used += size; } } if (hit) hits = used; else ok = used; return List.copyOf(out); }
    }
}
