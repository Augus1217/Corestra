package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.http.answer.Answer;
import dev.nquangit.corestra.http.diff.DiffIgnoreRules;
import dev.nquangit.corestra.http.diff.RawHttpMessage;
import dev.nquangit.corestra.http.diff.ResponseDiff;
import dev.nquangit.corestra.scenario.ScenarioRunner.Burst;
import dev.nquangit.corestra.scenario.ScenarioRunner.Call;
import dev.nquangit.corestra.scenario.ScenarioRunner.CaseState;
import dev.nquangit.corestra.scenario.ScenarioRunner.Mutation;
import dev.nquangit.corestra.scenario.ScenarioRunner.Readings;
import dev.nquangit.corestra.scenario.ScenarioRunner.RunState;
import dev.nquangit.corestra.scenario.ScenarioRunner.StepSent;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static dev.nquangit.corestra.http.answer.Answer.Meaning.*;
import static dev.nquangit.corestra.scenario.ScenarioRunner.*;

/**
 * Decides what one case shows. A rule is called broken only when a request went through or a value moved against it, and a case is
 * OK only when the server refused it or when values that are known to move did not; everything else is "Check" or "No verdict",
 * with the reason.
 */
final class CaseJudge {
    static final String ASK_RULE = "right-click that request and choose “What does this answer mean?”", TEXT_BUT_ACCEPTED = "the text that means blocked is in it, but the status says accepted. To say which it is, " + ASK_RULE;
    private final RunState run;
    private final CaseState state;
    private final Readings before, after;
    /** One plain sentence each: broken rules, what a person has to decide, why nothing can be concluded, what was as it should be. */
    private final List<String> proofs = new Findings(Allowed.BROKEN), checks = new Findings(""), unknown = new ArrayList<>(), held = new ArrayList<>();
    private final List<ScenarioResult.Value> shown = new ArrayList<>();
    private final Map<Integer, BigDecimal> measures = new HashMap<>();

    /** What was found, in words that stay the same when only a count, an id or a time differs from run to run. */
    private final LinkedHashSet<String> findings = new LinkedHashSet<>();
    /** What the next finding is about, where its sentence says more than that; null = the sentence itself. */
    private String about;
    /** What had to be accepted and was not: nothing after it shows anything. */
    private String control;
    /** That a call was blocked in time, said even when something else leaves the case without a verdict. */
    private String inTime;

    private final class Findings extends ArrayList<String> {
        private final String kind;
        private Findings(String kind) { this.kind = kind; }
        @Override public boolean add(String text) { findings.add(kind + (about == null ? text : about).replaceAll(" · at once \\d+/\\d+", "")); return super.add(text); }
    }

    private void about(String what, Runnable finding) {
        String outer = about; about = what;
        try { finding.run(); } finally { about = outer; }
    }

    private CaseJudge(CaseState state, Readings before, Readings after) { this.run = state.run; this.state = state; this.before = before; this.after = after; }

    /**
     * @param measures         what each rule measured, by its position
     * @param unchangedFailure why the normal run cannot be compared with, else null
     * @param context          what the values did and what the inputs were: part of every finding of this case
     */
    record Judged(ScenarioResult.Verdict verdict, List<String> reasons, List<ScenarioResult.Value> values, Map<Integer, BigDecimal> measures, String unchangedFailure, List<String> findings, String open, List<String> context) { }

    static Judged judge(CaseState state, Readings before, Readings after, boolean normal) {
        CaseJudge judge = new CaseJudge(state, before, after);
        if (ScenarioPlanner.observes(state.run.scenario) && !judge.mustBeRefused()) return judge.observed();
        String unchanged = null;
        state.run.moved |= differ(state.run, before, after); // the values themselves: a sum such as sent + received may rightly stay the same
        if (normal) unchanged = judge.normalRun(); else judge.changedCase();
        judge.unknown.addAll(state.problems);
        if (unchanged != null) judge.unknown.add(unchanged);
        if (judge.control != null) { judge.control += judge.proofs.isEmpty() ? ", so nothing after it shows anything" : ". What is said above stands all the same"; judge.unknown.addFirst(judge.control); }
        if (judge.control != null && judge.proofs.isEmpty()) judge.findings.clear();
        ScenarioResult.Verdict verdict = !judge.proofs.isEmpty() ? ScenarioResult.Verdict.PROVEN : judge.control != null ? ScenarioResult.Verdict.NO_ANSWER : !judge.checks.isEmpty() ? ScenarioResult.Verdict.CHECK
                : !judge.unknown.isEmpty() ? ScenarioResult.Verdict.NO_ANSWER : ScenarioResult.Verdict.OK;
        LinkedHashSet<String> reasons = new LinkedHashSet<>(judge.proofs);
        if (judge.control != null) reasons.add(judge.control);
        reasons.addAll(judge.checks); reasons.addAll(judge.unknown);
        if (verdict == ScenarioResult.Verdict.OK) reasons.addAll(normal ? List.of("The unchanged flow works; the other cases are compared with it") : judge.held);
        reasons.addAll(state.notes); reasons.addAll(state.how());
        if (judge.inTime != null && !reasons.contains(judge.inTime)) reasons.add(judge.inTime);
        List<String> context = judge.context();
        if (!judge.findings.isEmpty()) judge.findings.addAll(context);
        return new Judged(verdict, List.copyOf(reasons), List.copyOf(new LinkedHashSet<>(judge.shown)), judge.measures, unchanged, List.copyOf(judge.findings), judge.unknown.isEmpty() ? "" : judge.unknown.getFirst(), context);
    }

    /** Nothing says what must hold, so nothing is judged: what happened is told, and only what nobody can tell has no verdict. */
    private Judged observed() {
        control = control(); if (control != null) unknown.add(control + ", so nothing after it shows anything");
        Map<String, Integer> said = new LinkedHashMap<>(); Map<ValueKey, ScenarioResult.Value> read = new LinkedHashMap<>(); List<String> told = new ArrayList<>();
        for (Call call : state.calls) {
            Answer answer = call.decision();
            if (answer.is(SESSION_LOST) || answer.is(NO_ANSWER) || answer.is(NOT_SENT)) { unclear(call); continue; }
            if (answer.is(REFUSED) && state.afterSignIn.contains(call.at())) unknown.add(refusedAfterSignIn(call));
            inside(call);
            StepSent earlier = answer.is(ACCEPTED) && !call.decides().chosen() ? refusedBefore(call) : null;
            if (earlier != null) state.notes.add("Before it, " + earlier.label() + " was refused with " + effective(run, earlier).shown());
            String what = answer.is(ACCEPTED) ? "accepted (" + answer.shown() + ")" : answer.is(REFUSED) ? "refused (" + answer.shown() + ")"
                    : !tried(call).isEmpty() ? "server error 500 " + (state.calls.size() == 1 ? "on this value" : "with " + tried(call)) : (call.at().record().responseStatusCode() == 500 && !answer.ruled() ? "server error " : "answered ") + answer.shown();
            said.merge((state.calls.size() == 1 ? "" : called(call) + (call.atOnce() > 1 ? ", at once: " : ": ")) + what + (call.decided() ? "" : " on " + call.label()), 1, Integer::sum);
            if (call.outputs() != null) call.outputs().forEach((name, value) -> read.merge(new ValueKey(call.block().function(), call.args(), call.who(), name), new ScenarioResult.Value(call.block().function() + "." + name + call.who().as(), "", value == null ? "" : value),
                    (old, now) -> new ScenarioResult.Value(old.label(), old.before().isEmpty() ? old.after() : old.before(), now.after())));
        }
        String all = String.join("; ", said.entrySet().stream().map(each -> each.getKey() + (each.getValue() > 1 ? " × " + each.getValue() : "")).toList());
        if (!all.isEmpty()) told.add(state.calls.size() == 1 ? Character.toUpperCase(all.charAt(0)) + all.substring(1) : all);
        read.values().stream().filter(value -> !value.before().isEmpty() && !value.before().equals(value.after())).forEach(value -> told.add(value.label() + ": " + few(value.before()) + " → " + few(value.after())));
        unknown.addAll(state.problems);
        if (state.calls.isEmpty() && unknown.isEmpty()) unknown.add("Nothing was called");
        LinkedHashSet<String> reasons = new LinkedHashSet<>(unknown); reasons.addAll(told); reasons.addAll(checks); reasons.addAll(state.notes); reasons.addAll(state.how());
        return new Judged(unknown.isEmpty() ? ScenarioResult.Verdict.OBSERVED : ScenarioResult.Verdict.NO_ANSWER, List.copyOf(reasons),
                read.values().stream().map(value -> new ScenarioResult.Value(value.label(), few(value.before()), few(value.after()))).toList(), measures, null, List.of(), "", List.of());
    }
    /** What the scenario calls, and as whom; who sent the request that decides is told when that is somebody else. */
    private static String called(Call call) {
        Scenario.Who by = call.block().as() == null ? Scenario.Who.ME : call.block().as();
        return call.block().shown() + by.as() + (by == call.who() ? "" : " (" + call.label() + " was sent as " + (call.who() == Scenario.Who.ME ? "me" : call.who().shown()) + ")");
    }
    /** Enough of a value to know it by; the answer that gave it is kept as a whole. */
    private static String few(String value) { return value.length() <= 300 ? value : value.substring(0, 300) + "… (" + value.length() + " characters)"; }

    private static String refusedAfterSignIn(Call call) { return call.label() + " was refused with " + call.decision().shown() + " after a sign-in in the middle of this case; the new session has not done what the old one did before, and that may be why. Run this case again on its own"; }

    private List<String> context() {
        List<String> context = new ArrayList<>();
        whatMoved(context); givenInputs(context);
        return context;
    }

    /** The inputs of the test: what was allowed with an amount of 1 is another finding with 1000000. */
    private void givenInputs(List<String> findings) {
        findings.addAll(run.asGiven);
    }

    /** What the values did in a case with a finding: the same answer that moves another amount is not the same finding. */
    private void whatMoved(List<String> findings) {
        for (Scenario.Rule rule : run.scenario.rules()) {
            if (rule.refuse() != null || run.restless.stream().anyMatch(key -> rule.value().stream().anyMatch(term -> key.reads(rule, term)))) continue;
            String label = valueLabel(rule, state.context);
            if (rule.must().text()) {
                String from = ScenarioRunner.value(before, rule, rule.value().getFirst(), state.context), to = ScenarioRunner.value(after, rule, rule.value().getFirst(), state.context);
                if (to != null && !to.equals(from)) findings.add(Allowed.MOVED + label + " to “" + to.strip() + "”");
                continue;
            }
            BigDecimal from = sum(run, rule, before, state.context, new ArrayList<>()), to = sum(run, rule, after, state.context, new ArrayList<>());
            if (from != null && to != null && from.compareTo(to) != 0) findings.add(Allowed.MOVED + label + " by " + plain(to.subtract(from)));
        }
    }

    // --- the unchanged flow -------------------------------------------------------------------------------------------

    /** Null when the other cases can be compared with this one, else why not. */
    private String normalRun() {
        boolean compared = false; run.normalBreaks.clear();
        for (int i = 0; i < run.scenario.rules().size(); i++) {
            Scenario.Rule rule = run.scenario.rules().get(i);
            if (rule.refuse() == null && rule.must().text()) {
                String ended = ended(rule);
                if (ended != null && rule.when() != Scenario.When.REFUSED && !allows(rule, ended)) { // the unchanged flow is accepted
                    run.normalBreaks.add(i);
                    state.notes.add("The normal run itself ends with " + valueLabel(rule, state.context) + " “" + ended + "”, which a rule does not allow: a case that ends the same way is a Check, not a broken rule");
                }
            } else if (rule.refuse() == null) measure(i, rule);
            compared |= rule.againstNormal();
        }
        String broken = "The unchanged flow does not work yet: step ";
        for (StepSent sent : state.calls.stream().flatMap(call -> call.sent().stream()).toList()) {
            Answer answer = effective(run, sent);
            boolean decides = state.calls.stream().anyMatch(call -> call.at() == sent);
            if (answer.is(ACCEPTED) || answer.is(UNCLEAR) && !decides && !answer.byStatus()) continue;
            if (answer.is(REFUSED) && state.calls.stream().anyMatch(call -> refusedAsItMust(call) && call.sent().contains(sent))) continue;
            return broken + sent.label() + (answer.is(NOT_SENT) ? " was not sent" + (state.problems.isEmpty() ? "" : ": " + state.problems.getFirst())
                    : answer.is(NO_ANSWER) ? " got no answer" + (state.problems.isEmpty() ? "" : ": " + state.problems.getFirst())
                    : " answered " + answer.shown() + (answer.is(SESSION_LOST) ? ". " + sessionGone(sent.who()) : answer.is(UNCLEAR) ? ", and that says neither accepted nor refused; " + ASK_RULE : ""));
        }
        var missing = state.blockExpected.stream().filter(expected -> state.blockSent.stream().noneMatch(sent -> sent.key().equals(expected.id())))
                .filter(expected -> state.calls.stream().noneMatch(call -> refusedAsItMust(call) && call.steps().stream().anyMatch(step -> step.id().equals(expected.id())))).findFirst();
        if (missing.isPresent()) return broken + missing.get().label() + " was not sent" + (state.problems.isEmpty() ? "" : ": " + state.problems.getFirst());
        if (!state.problems.isEmpty()) return "The normal run cannot be judged: " + state.problems.getFirst();
        if (!unknown.isEmpty()) return "The normal run cannot be judged: " + unknown.getFirst();
        if (compared && !differ(run, before, after)) return "The normal run changed none of the values, so there is nothing to compare the other cases with. Choose a value that this flow changes, or raise the wait under Limits if the server needs more time";
        for (Call call : state.calls) if (call.at() != null && redirected(call.at()))
            state.notes.add(call.at().label() + " answered " + call.at().record().responseStatusCode() + "; that is taken as accepted, because the normal run got it");
        allowed();
        return null;
    }

    // --- a case -------------------------------------------------------------------------------------------------------

    private void changedCase() {
        boolean through = false, allRefused = !state.calls.isEmpty(), unclear = false;
        control = control();
        for (Call call : state.calls) {
            if (call.skipped() && call.blocker() == null) { allRefused = false; continue; }
            through |= call.decision().is(ACCEPTED);
            allRefused &= call.decision().is(REFUSED);
            unclear |= !call.decision().is(ACCEPTED) && !call.decision().is(REFUSED);
            if (call.mutation() == null) said(call); else changed(call);
            inside(call);
            if (call.decision().is(REFUSED) && state.afterSignIn.contains(call.at()) && !countsTries(call)) unknown.add(refusedAfterSignIn(call));
        }
        for (int i = 0; i < run.scenario.rules().size(); i++) {
            Scenario.Rule rule = run.scenario.rules().get(i);
            if (rule.refuse() == null) value(i, rule, through, allRefused, unclear);
            else if (rule.refuse() == Scenario.Who.OTHER) otherPerson();
            else refused(rule.refuse());
        }
        allowed();
        blockedAfter();
        change(through);
        atOnce();
        if (control == null && proofs.isEmpty() && checks.isEmpty() && unknown.isEmpty() && state.problems.isEmpty()) refusedBefore();
    }

    /** The first call that had to be accepted and was not, as a sentence, or null. */
    private String control() {
        for (Scenario.Block block : ScenarioPlanner.flatten(state.planned())) if (block.mustAccept()) {
            List<Call> calls = state.calls.stream().filter(call -> call.block() == block).toList();
            Call failed = calls.stream().filter(call -> !call.decision().is(ACCEPTED) && calls.stream().noneMatch(other -> other.decision().is(ACCEPTED) && sameBurst(call, other))).findFirst().orElse(null); // of calls at once one is enough
            if (failed == null && !calls.isEmpty()) continue;
            return block.shown() + (block.as() == null ? "" : block.as().as()) + " had to be accepted, but it " + (failed == null ? "was not called" : became(failed.decision()));
        }
        return null;
    }

    /** A refusal after a preparing call that was refused as well may only say that there was nothing to act on. */
    private void refusedBefore() {
        List<Call> refused = state.calls.stream().filter(call -> call.decision().is(REFUSED) && !countsTries(call)).toList();
        if (refused.isEmpty()) return;
        for (Call each : refused) {
            ScenarioRunner.Inner inside = state.inner.stream().filter(one -> !one.cleaning() && !run.harmless.contains(one.step()) && refusedFor(one, call -> true, each)).findFirst().orElse(null);
            if (inside == null) continue;
            checks.add(each.label() + each.who().as() + " was refused with " + each.decision().shown() + ", but before it " + inside.call().label() + inside.call().who().as() + " " + became(inside.call().decision()) + ", so that may be the only reason. If that one does not matter, make it only when it is needed (“Only if”)");
            return;
        }
        Call last = refused.getLast();
        Call before = refused.stream().filter(call -> !call.function().equals(last.function()) && call.mutation() == null && !byDesign(call) && call.block().allow() == null && !sameBurst(call, last) && !inOrders(call.block())).findFirst().orElse(null);
        if (before != null) checks.add(last.label() + last.who().as() + " was refused with " + last.decision().shown() + ", but before it " + before.label() + before.who().as() + " was refused with " + before.decision().shown() + ", so that may be the only reason. Set “Must be accepted” at " + before.block().shown());
    }

    private boolean inOrders(Scenario.Block block) {
        return ScenarioPlanner.flatten(run.scenario.run()).stream().anyMatch(each -> each.kind() == Scenario.Block.Kind.ORDERS && ScenarioPlanner.flatten(each.blocks()).stream().anyMatch(inner -> inner == block));
    }

    /** Whether a refusal of this call is what the scenario looks for, or did not matter because the same call was accepted as well. */
    private boolean byDesign(Call call) {
        if (countsTries(call) || mustRefuse(state, call) || call.block() != null && call.block().endRefused()) return true;
        Call last = state.calls.stream().filter(each -> each.who() == call.who()).reduce((first, second) -> second).orElse(call);
        if (run.scenario.rules().stream().anyMatch(rule -> rule.refuse() == call.who()) && (call == last || sameBurst(call, last) || call.who() == Scenario.Who.OTHER)) return true;
        return state.calls.stream().anyMatch(each -> each.decision().is(ACCEPTED) && each.key().equals(call.key()) && each.name().equals(call.name()));
    }

    private static boolean changes(Call call) { return call.steps().stream().anyMatch(ScenarioPlanner::changesState) || call.sent().stream().anyMatch(StepSent::innerChange); }

    /**
     * Whether a value that did not move proves nothing, which is then said: a call that should have moved it did not go through.
     * A value that only has to stay below something, or away from something, needs nobody to move it.
     */
    private boolean notMovedBecause(Scenario.Rule rule, String finding) {
        if (moved(rule) || rule.when() == Scenario.When.REFUSED || !rule.changes() && !java.util.Set.of(Scenario.Compare.IS, Scenario.Compare.AT_LEAST, Scenario.Compare.EXACTLY).contains(rule.must())) return false;
        if (rule.when() == Scenario.When.ACCEPTED && !rule.againstNormal() && !state.cut && onlyPrepared()) { held.add("It was not accepted; " + finding + " (only checked when accepted)"); return true; } // only a call that prepared for it was
        List<Call> changing = state.calls.stream().filter(CaseJudge::changes).toList();
        Call failed = changing.stream().filter(call -> !call.decision().is(ACCEPTED) && !byDesign(call)).findFirst()
                .orElse(changing.stream().noneMatch(call -> call.decision().is(ACCEPTED)) ? changing.stream().findFirst().orElse(null) : null);
        if (failed == null && !state.cut) {
            Call refused = changing.stream().filter(call -> call.decision().is(REFUSED)).reduce((first, second) -> second).orElse(null);
            if (rule.when() != Scenario.When.ACCEPTED || rule.againstNormal() || refused == null || changing.stream().anyMatch(call -> call.decision().is(ACCEPTED) && call.function().equals(refused.function()))) return false;
            Call other = java.util.stream.Stream.concat(changing.stream(), state.calls.stream()).filter(call -> call.decision().is(ACCEPTED) && !prepares(call)).findFirst().orElse(null);
            if (other == null) unknown.add(finding + ". That proves nothing: " + refused.label() + refused.who().as() + " was refused as it must be, and what was accepted only prepares the case");
            else checks.add(finding + ", but " + refused.label() + refused.who().as() + " was refused as it must be. If " + other.name() + " is not expected to change the value, set it to “Must be accepted”: then this is no finding. If it is, this is one");
            return true;
        }
        unknown.add(finding + ". That proves nothing: " + (failed == null ? "not every call of this case was made" : failed.label() + failed.who().as() + " " + became(failed.decision()) + (failed.decision().is(SESSION_LOST) ? " and the session was lost" : "")) + ", so nothing may have been there to move it");
        return true;
    }

    /** Whether a value of the rule is another one after the case. */
    private boolean moved(Scenario.Rule rule) {
        return before.values().keySet().stream().filter(key -> rule.value().stream().anyMatch(term -> key.reads(rule, term))).anyMatch(key -> other(run, key, before.values().get(key), after.values().get(key)));
    }

    /** The values the rules read, when none of them moved: “view.status of me stayed “PENDING””. Blank when one did, or none can tell. */
    private String stayed() {
        LinkedHashSet<String> stayed = new LinkedHashSet<>();
        for (Scenario.Rule rule : run.scenario.rules()) if (rule.refuse() == null) for (Scenario.Term term : rule.value()) {
            ValueKey key = keyOf(rule, term, state.context); String from = key == null ? null : before.values().get(key), to = key == null ? null : after.values().get(key);
            if (to == null || run.restless.contains(key)) continue;
            if (from == null) { // the case made it: only a rule on where it may end says whether something happened to it
                if (!rule.must().text()) continue;
                try { if (!allows(rule, to.strip())) return ""; } catch (IllegalArgumentException missing) { continue; }
            } else if (other(run, key, from, to)) return "";
            stayed.add(term.call() + "." + term.get() + rule.person(term).as() + " stayed “" + ScenarioRunner.readAs(to.strip()) + "”");
        }
        return String.join(" and ", stayed);
    }

    /** What an accepted request proves; only a hint when another step may be the one that decides, and nothing about a session that was replaced meanwhile. */
    private void proved(Call call, String text) { about(about == null ? text : about, () -> proof(call, text)); }

    private void proof(Call call, String text) {
        String doubt = doubt(state, call);
        String stayed = doubt == null && call.at() != null && changes(call) ? stayed() : "";
        if (!stayed.isEmpty()) { state.still = true; checks.add(text + ". But " + stayed + ": look whether anything happened"); }
        else if (doubt == null) proofs.add(text);
        else if (state.afterSignIn.contains(call.at())) unknown.add(text + doubt);
        else checks.add(text + doubt);
    }

    /** Why the answer to a call may not be what it looks like, or null. */
    private static String doubt(CaseState state, Call call) {
        if (state.afterSignIn.contains(call.at())) return ". But that was after a sign-in in the middle of this case" + SIGNED_IN;
        StepSent each = call.decides().chosen() ? null : refusedBefore(state, call);
        if (each == null) {
            Call other = state.around.getOrDefault(call.at(), List.of()).stream().filter(one -> !one.chosen() && !one.cleaning() && refusedFor(state, one, CaseJudge::changes, call)).map(ScenarioRunner.Inner::call).findFirst().orElse(null);
            return other == null ? null : ". But before it, " + other.label() + " " + became(other.decision()) + ": if that is the request that counts, turn on “Its answer decides” at it in the function; if not, turn it on at the accepted one";
        }
        return each == null ? null : ". But before it, " + each.label() + " was refused with " + effective(state.run, each).shown() + ": if that is the request that counts, choose it as the “Step that decides” of the function";
    }

    /** Whether this call of a function made of steps was refused, or answered something unclear such as a 500, before {@code later} was answered, and not accepted in between. */
    private boolean refusedFor(ScenarioRunner.Inner one, java.util.function.Predicate<Call> which, Call later) { return refusedFor(state, one, which, later); }
    private static boolean refusedFor(CaseState state, ScenarioRunner.Inner one, java.util.function.Predicate<Call> which, Call later) {
        int at = state.position(one.call().at()), end = state.position(later.at());
        return at >= 0 && at < end && (one.call().decision().is(REFUSED) || one.call().decision().is(UNCLEAR)) && which.test(one.call())
                && state.inner.stream().noneMatch(other -> other.step().equals(one.step()) && other.call().decision().is(ACCEPTED) && state.position(other.call().at()) > at && state.position(other.call().at()) < end);
    }

    /** A request of the call that changes something and was refused before the one that decides, or null. */
    private static StepSent refusedBefore(CaseState state, Call call) {
        for (StepSent each : call.sent()) {
            if (each == call.at()) break;
            FlowStep step = call.steps().stream().filter(one -> one.id().equals(each.id())).findFirst().orElse(null);
            if (step != null && ScenarioPlanner.changesState(step) && !call.at().id().equals(step.id()) && effective(state.run, each).is(REFUSED)) return each;
        }
        return null;
    }
    private StepSent refusedBefore(Call call) { return refusedBefore(state, call); }
    private static final String SIGNED_IN = ". If the end of the session is what you test, turn on “An ended session counts as refused” at that call; if not, run this case again on its own";

    /** What an ordinary call says; the calls of one burst are counted together. */
    private void said(Call call) {
        if (call.atOnce() > 1 || countsTries(call) && (call.decision().is(REFUSED) || call.block().allow() == null)) return;
        if (call.decision().is(REFUSED)) held.add("It was refused with " + call.decision().shown() + " on " + call.label());
        else if (!call.decision().is(ACCEPTED)) unclear(call);
    }

    /** What flows that an If/Then rule ran inside a call did, where that is not what became of the call itself. */
    private void inside(Call call) {
        for (StepSent each : call.sent()) {
            if (each.inner() == null || each == call.at()) continue;
            Answer answer = effective(run, each); String what = each.label() + " inside it ";
            if (call.decision().is(ACCEPTED)) {
                if (!answer.is(ACCEPTED) && !answer.is(SESSION_LOST)) state.notes.add(call.label() + " was accepted, but " + what + became(answer));
            } else if (each.innerChange() && answer.is(ACCEPTED)) checks.add(call.label() + " " + became(call.decision()) + ", but " + what + "was accepted (" + answer.shown() + "): look what that one did");
            else if (each.innerChange() && (answer.is(UNCLEAR) || answer.is(NO_ANSWER))) unknown.add(call.label() + " " + became(call.decision()) + ", but " + what + became(answer) + ", so nothing shows whether that one was carried out");
            else if (answer.is(REFUSED)) state.notes.add(each.label() + " was refused with " + answer.shown());
        }
    }

    /** “was refused with 403”. */
    private static String became(Answer answer) {
        return switch (answer.meaning()) { case NOT_SENT -> "was not sent"; case NO_ANSWER -> "got no answer"; case REFUSED -> "was refused with " + answer.shown(); case ACCEPTED -> "was accepted (" + answer.shown() + ")"; default -> "answered " + answer.shown(); };
    }

    private void unclear(Call call) {
        String at = call.label();
        switch (call.decision().meaning()) {
            case SESSION_LOST -> unknown.add(at + " answered " + call.decision().shown() + ". " + sessionGone(call.at().who()));
            case UNCLEAR -> { if (call.limited() && run.block != null && state.problems.stream().anyMatch(problem -> problem.startsWith(at + " answered "))) return; if (call.decision().why().equals(MAYBE_BLOCKED)) unknown.add(at + " answered " + call.decision().shown() + ": " + TEXT_BUT_ACCEPTED); else if (!tried(call).isEmpty()) checks.add(notHandled(call)); else unknown.add(at + " answered " + call.decision().shown() + ": " + (call.decision().ruled() ? "the " + call.decision().why() : "that status says neither accepted nor refused") + "; to teach Corestra, " + ASK_RULE); }
            case NO_ANSWER -> { if (state.problems.isEmpty()) unknown.add(at + " got no answer"); }
            case NOT_SENT -> { if (state.problems.isEmpty()) unknown.add(at + " was not sent"); }
            default -> { }
        }
    }

    /** "amount = null" when the server failed on a request that carried a value this scenario tries; else blank. */
    private String tried(Call call) {
        if (!call.decision().is(UNCLEAR) || call.at() == null || call.at().record().responseStatusCode() != 500 || call.decision().ruled() || call.block() == null) return "";
        Map<String, String> inside = state.triedWith.getOrDefault(call.at(), Map.of());
        return java.util.stream.Stream.concat(ScenarioRunner.varies(state.planned()).stream().flatMap(vary -> vary.names().stream()), inside.keySet().stream().sorted()).distinct().filter(name -> call.block().with().values().stream().anyMatch(text -> ScenarioPlanner.holds(text, name)))
                .map(name -> name + " = " + (inside.containsKey(name) ? inside.get(name) : ScenarioRunner.shown(state.context, name))).collect(java.util.stream.Collectors.joining(", "));
    }

    private String notHandled(Call call) { return call.label() + " answered " + call.decision().shown() + " with " + tried(call) + ": the server did not handle this value. Read its answer; when every value gets it, the request itself is broken"; }

    private String sessionGone(Scenario.Who who) {
        String person = who.shown(), failed = run.renewalFailed.get(who);
        return "The session of " + person + " looks lost" + (failed == null ? "" : ": " + failed) + ". If this answer means “refused” here, " + ASK_RULE;
    }

    /** The call whose flow was changed: was the change reached at all, and what became of it. */
    private void changed(Call call) {
        if (call.blocker() != null) {
            Answer answer = effective(run, call.blocker());
            String what = call.blocker().label() + " " + became(answer);
            boolean through = call.decision().is(ACCEPTED) && !firstNotAccepted(call);
            if (through) state.notes.add("Before the change, " + what);
            else unknown.add("Not tested: " + what + " before the change" + (answer.is(SESSION_LOST) ? ". " + sessionGone(call.blocker().who()) : "; use “Before each case” if the last case left something behind"));
            if (!through) return;
        }
        if (call.decision().is(ACCEPTED) && firstNotAccepted(call)) unknown.add("Not tested: the first of the two requests was not accepted");
        else if (call.decision().is(REFUSED)) held.add((call.mutation().change() == Scenario.Change.OTHER_PERSON ? "other was refused with " : "It was refused with ") + call.decision().shown() + " on " + call.label());
        else if (!call.decision().is(ACCEPTED)) unclear(call);
        else if (call.copy() != null && !effective(run, call.copy()).is(ACCEPTED)) {
            Answer copy = effective(run, call.copy());
            if (copy.is(REFUSED)) held.add("The second " + call.copy().label().replaceFirst("^\\d+ ", "") + " was refused with " + copy.shown());
            else unclear(new Call(call.name(), call.who(), call.steps(), call.sent(), call.all(), call.mutation(), call.copy(), copy, null, null, false, 0, null, Map.of(), Map.of(), call.decides()));
        } else if (call.copy() == null && call.repeats() && state.problems.isEmpty()) unknown.add("The second request was not sent");
    }

    /** A repeat shows nothing when the request it repeats did not work: the second one is then the first that counts. */
    private boolean firstNotAccepted(Call call) {
        return call.repeats() && call.sent().stream().noneMatch(sent -> sent.key().equals(call.mutation().stepId()) && effective(run, sent).is(ACCEPTED));
    }

    /** A rule on a text: only what the case itself brought about breaks it. */
    private void textRule(int i, Scenario.Rule rule, boolean through, boolean allRefused, boolean unclear) {
        String ended = ended(rule), label = valueLabel(rule, state.context), first = ScenarioRunner.value(before, rule, rule.value().getFirst(), state.context);
        if (ended == null) return;
        String moved = label + " ended as “" + ended + "”", finding = moved + " (must " + (rule.must() == Scenario.Compare.IS_NOT ? "not " : "") + "be one of: " + ScenarioPlanner.renderList(rule.than(), state.context) + ")";
        boolean holds = allows(rule, ended);
        if (!applies(rule, through, allRefused)) notApplied(rule, finding, moved, holds, through, unclear);
        else if (cleanedUp(finding, holds)) return;
        else if (!holds && byRefused(rule, finding)) return;
        else if (!holds && notMovedBecause(rule, finding + (first == null ? "" : "; it was already “" + ended + "” before this case"))) return;
        else if (holds && through && rule.when() != Scenario.When.REFUSED && !run.moved && first != null) unknown.add(moved + " as before, and no value has changed in any accepted case so far: it may be the wrong value, or the server needs more time (raise the wait under Limits)");
        else if (holds) held.add(finding);
        else if (first == null && !before.success()) unknown.add(finding + "; it could not be read before this case, so the case does not show who did that");
        else if (first != null && ended.equals(first.strip())) unknown.add(finding + "; it was already “" + ended + "” before this case, so the case does not show who did that. Use “Before each case” or a new object");
        else if (run.normalBreaks.contains(i)) checks.add(finding + ", and so did the normal run");
        else broken(rule, finding);
    }

    /** The text a value has after the case; null when it was not read, which is then said. */
    private String ended(Scenario.Rule rule) {
        String from = ScenarioRunner.value(before, rule, rule.value().getFirst(), state.context), to = ScenarioRunner.value(after, rule, rule.value().getFirst(), state.context);
        shown.add(new ScenarioResult.Value(valueLabel(rule, state.context), from == null ? "" : from, to == null ? "" : to));
        if (to == null) notRead(rule);
        try { if (to != null) ScenarioPlanner.renderList(rule.than(), state.context); } catch (IllegalArgumentException missing) { unknown.add(missing.getMessage()); return null; }
        return to == null ? null : to.strip();
    }

    /** Upper and lower case are the same, and so are 1 and 1.0. */
    private boolean allows(Scenario.Rule rule, String ended) {
        boolean named = ScenarioPlanner.texts(rule.than(), state.context).stream().anyMatch(text -> text.equalsIgnoreCase(ended)
                || text.matches(PLAIN) && ended.matches(PLAIN) && new BigDecimal(text).compareTo(new BigDecimal(ended)) == 0);
        return named == (rule.must() == Scenario.Compare.IS);
    }
    private static final String PLAIN = "-?\\d{1,30}(\\.\\d{1,30})?";

    private boolean applies(Scenario.Rule rule, boolean through, boolean allRefused) {
        return rule.when() == Scenario.When.ALWAYS || rule.when() == Scenario.When.ACCEPTED && through || rule.when() == Scenario.When.REFUSED && (allRefused || lastRefused());
    }

    /** Whether the call the case is about was refused: the last one that changes something, with all that were sent at the same moment. */
    private boolean lastRefused() {
        Call last = state.calls.stream().filter(CaseJudge::changes).reduce((first, second) -> second).orElse(null);
        return last != null && state.calls.stream().filter(call -> call == last || sameBurst(call, last)).allMatch(call -> call.decision().is(REFUSED));
    }

    /** Whether the calls the case is about were all refused, and what was accepted only prepared for them, which the scenario itself says: “Must be accepted”. */
    private boolean onlyPrepared() {
        java.util.Map<Boolean, List<Call>> calls = state.calls.stream().collect(java.util.stream.Collectors.partitioningBy(CaseJudge::prepares));
        return !calls.get(false).isEmpty() && calls.get(false).stream().allMatch(call -> call.decision().is(REFUSED) && calls.get(true).stream().noneMatch(before -> before.function().equals(call.function())));
    }
    private static boolean prepares(Call call) { return call.mutation() == null && call.block() != null && call.block().mustAccept(); }

    /** A value that moved although the last call was refused may have been moved by a call before it that was accepted: for a person to judge. */
    private boolean byRefused(Scenario.Rule rule, String finding) {
        Call before = rule.when() != Scenario.When.REFUSED ? null : state.calls.stream().filter(call -> changes(call) && call.decision().is(ACCEPTED)).findFirst().orElse(null);
        if (before != null) { checks.add(finding + ". But " + before.label() + before.who().as() + " was accepted before the refused call, so it may have done that"); return true; }
        List<String> others = rule.when() != Scenario.When.REFUSED ? List.of() : state.inner.stream().map(ScenarioRunner.Inner::call).filter(call -> changes(call) && call.decision().is(ACCEPTED)).map(call -> call.label() + call.who().as()).distinct().toList();
        if (!others.isEmpty()) checks.add(finding + ". But " + String.join(", ", others.subList(0, Math.min(3, others.size()))) + (others.size() > 3 ? " and " + (others.size() - 3) + " more" : "") + (others.size() == 1 ? " was accepted in this case too, so it may have done that" : " were accepted in this case too, so they may have done that"));
        return !others.isEmpty();
    }

    /** Whether a function inside had cleaned up before the values were read: then they do not show what the case did. */
    private boolean cleanedUp(String finding, boolean holds) {
        Call undone = state.inner.stream().filter(ScenarioRunner.Inner::cleaning).map(ScenarioRunner.Inner::call).filter(call -> changes(call) && !call.decision().is(REFUSED) && !call.decision().is(NOT_SENT)).findFirst().orElse(null);
        if (undone == null) return false;
        (holds ? unknown : checks).add(finding + ". But part of this case was cleaned up again before the value was read (" + undone.label() + "), so it does not show what the case did. Move that clean-up to “Always at the end” of the function this test calls: there it waits until the values were read");
        return true;
    }

    private void notApplied(Scenario.Rule rule, String finding, String moved, boolean holds, boolean through, boolean unclear) {
        String only = rule.when() == Scenario.When.ACCEPTED ? "accepted" : "refused";
        if (unclear && !through) { if (!holds) checks.add(finding + ". This breaks the rule if the request was " + only + ", which its answer does not say"); }
        else held.add((through ? "It was accepted" : "It was not accepted") + "; " + moved + " (only checked when " + only + ")");
    }

    private void value(int i, Scenario.Rule rule, boolean through, boolean allRefused, boolean unclear) {
        if (rule.must().text()) { textRule(i, rule, through, allRefused, unclear); return; }
        run.readsLikeItsLimit(rule, state.context);
        rule.value().forEach(term -> state.calculated("The factor of " + term.get(), term.times()));
        BigDecimal measured = measure(i, rule);
        if (measured == null) return;
        String label = valueLabel(rule, state.context), moved = label + " " + ScenarioRunner.changed(rule, measured);
        boolean change = rule.changes();
        BigDecimal limit;
        if (rule.againstNormal()) limit = run.normal.get(i);
        else try { limit = run.limit(rule, rule.than(), state.context); state.calculated("The limit", rule.than()); }
        catch (IllegalArgumentException missing) { unknown.add(missing.getMessage()); return; }
        if (limit == null) { unknown.add(rule.againstNormal() ? "What the normal run changed could not be read as a number, so there is nothing to compare " + label + " with" : "The limit of " + label + " is not a number that can be read for certain (" + ScenarioPlanner.render(rule.than(), state.context) + ")"); return; }
        if (!rule.againstNormal() && thousandTimesTooSmall(rule, limit)) {
            unknown.add(label + " was read as less than 1000, because a dot in a number without a unit starts the decimals, but the limit is " + plain(limit) + ". If the dot groups thousands here, nothing was compared rightly: let the function read a plain number. If it does start the decimals, write the limit as " + plain(limit) + ".0");
            return;
        }
        boolean holds = rule.must().holds(measured, limit);
        String finding = moved + " (" + (rule.againstNormal() ? "normal run: " : "limit: " + rule.must().words + " ") + plain(limit) + times(rule, measured, limit) + ")";
        if ((rule.againstNormal() || applies(rule, through, allRefused)) && cleanedUp(finding, holds)) return;
        if (rule.againstNormal() && through && !holds && oneSide(rule, finding)) return;
        if (rule.againstNormal()) { againstNormal(rule, finding, moved, measured, limit, holds, through, unclear); return; }

        if (!applies(rule, through, allRefused)) notApplied(rule, finding, moved, holds, through, unclear);
        else if (!holds && (byRefused(rule, finding) || notMovedBecause(rule, finding + (change || !same(measured, endBefore(rule)) ? "" : "; it was already " + plain(measured) + " before this case")))) return;
        else if (rule.twoPeople() && differ(run, before, after)) between(rule, finding, measured, limit, holds);
        else if (!holds && !change && same(measured, endBefore(rule))) unknown.add(finding + "; it was already " + plain(measured) + " before this case, so the case does not show who did that. Use “Before each case” or a new object");
        else if (!holds && change && measured.signum() == 0 && through && !run.moved) checks.add(finding + ". It has not changed in any accepted case so far, so it may also be the wrong value: check that a normal call changes it");
        else if (!holds) broken(rule, finding);
        else if (change && measured.signum() == 0 && through && rule.when() != Scenario.When.REFUSED && !run.moved)
            unknown.add(label + " did not change, and it has not changed in any accepted case so far: it may be the wrong value, or the server needs more time (raise the wait under Limits)");
        else {
            held.add(finding);
            // Where a value ends says enough by itself, and it was watched for late changes; still, it may be the wrong value.
            if (!change && through && !run.moved && same(measured, endBefore(rule))) state.notes.add(label + " has not changed in any accepted case so far; if a normal call should change it, it may be the wrong value");
        }
    }

    private static boolean same(BigDecimal one, BigDecimal other) { return other != null && one.compareTo(other) == 0; }

    /** What an end value was before the case, or null. */
    private BigDecimal endBefore(Scenario.Rule rule) { return sum(run, rule, before, state.context, new ArrayList<>()); }

    /** Whether every reading looks like "950.000" without a unit while the limit is far above what that can be as a decimal. */
    private boolean thousandTimesTooSmall(Scenario.Rule rule, BigDecimal limit) {
        return limit.abs().compareTo(BigDecimal.valueOf(1000)) >= 0 && rule.value().stream().allMatch(term -> term.times().isBlank() && run.dotsOf(keyOf(rule, term, state.context)) == null
                && java.util.stream.Stream.of(before, after).map(readings -> ScenarioRunner.value(readings, rule, term, state.context)).filter(java.util.Objects::nonNull).allMatch(raw -> ONE_DOT.matcher(raw.strip()).matches()));
    }

    /** What two people gained and lost together. While only one side moved, the other may be late: that is neither proof nor OK. */
    private void between(Scenario.Rule rule, String finding, BigDecimal measured, BigDecimal limit, boolean holds) {
        if (oneSide(rule, finding)) return;
        if (!holds) { broken(rule, finding); return; }
        BigDecimal fee = BigDecimal.ZERO;
        if (!rule.fee().isBlank()) try { fee = run.limit(rule, rule.fee(), state.context); state.calculated("The fee", rule.fee()); } catch (IllegalArgumentException missing) { unknown.add(missing.getMessage()); return; }
        if (fee == null) { unknown.add("The fee is not a number"); return; }
        BigDecimal lost = limit.min(BigDecimal.ZERO).subtract(measured); // a gain that is allowed but did not come is no loss
        if (rule.must() == Scenario.Compare.AT_MOST && lost.compareTo(fee.abs().add(unit(run, rule, state.context, before, after))) > 0)
            checks.add(finding + ": " + plain(lost) + " was lost on the way, more than the fee" + (rule.fee().isBlank() ? " (none is filled in)" : " of " + plain(fee.abs())) + " and rounding explain");
        else held.add(finding);
    }

    /** Whether only one of two people had a change, which is then for a person to judge. */
    private boolean oneSide(Scenario.Rule rule, String finding) {
        List<Scenario.Who> moved = rule.value().stream().filter(term -> { ValueKey key = keyOf(rule, term, state.context); BigDecimal from = run.number(key, ScenarioRunner.value(before, rule, term, state.context)), to = run.number(key, ScenarioRunner.value(after, rule, term, state.context)); return from != null && to != null && from.compareTo(to) != 0; })
                .map(rule::person).distinct().toList();
        if (rule.twoPeople() && moved.size() == 1) { checks.add("Only " + moved.getFirst().whose() + " value moved: " + finding + ". The other side may need more time (raise the wait under Limits), or the money went somewhere else"); return true; }
        return false;
    }

    /** Calls that say themselves how many of them may be accepted. */
    private void allowed() {
        java.util.Set<Scenario.Block> blocks = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Call each : state.calls) {
            if (each.block() == null || each.block().allow() == null || !blocks.add(each.block())) continue;
            int most;
            try { most = ScenarioPlanner.whole(ScenarioPlanner.render(each.block().allow(), state.context)); state.calculated("The number of accepted calls", each.block().allow()); } catch (IllegalArgumentException missing) { unknown.add(missing.getMessage()); continue; }
            if (most < 0) { unknown.add("How many calls of " + each.block().shown() + " may be accepted is not a whole number"); continue; }
            counted(most, state.calls.stream().filter(call -> call.block() == each.block()).toList(), "of " + each.block().shown());
        }
        for (Burst burst : state.bursts) if (burst.block().allow() != null) {
            int most;
            try { most = ScenarioPlanner.whole(ScenarioPlanner.render(burst.block().allow(), state.context)); state.calculated("The number of accepted calls", burst.block().allow()); } catch (IllegalArgumentException missing) { unknown.add(missing.getMessage()); continue; }
            if (most < 0) unknown.add("How many of the calls at once may be accepted is not a whole number"); else counted(most, burst.calls(), "at once");
        }
        for (Scenario.Block block : ScenarioPlanner.flatten(state.planned()))
            if (block.call() != null && block.allow() != null && !blocks.contains(block)) unknown.add(block.shown() + " was not called, so nothing shows whether it would be accepted");
            else if (block.together() && block.allow() != null && state.bursts.stream().noneMatch(burst -> burst.block() == block) && state.problems.isEmpty()) unknown.add("The calls at once were not made, so nothing shows how many would be accepted");
    }

    /** Whether the call must be blocked after refused tries: {@link #blockedAfter()} then says what its answers mean. */
    private static boolean countsTries(Call call) { return call.block() != null && call.block().blockedAfter() != null; }

    private void blockedAfter() {
        for (Scenario.Block block : ScenarioPlanner.flatten(state.planned())) if (block.blockedAfter() != null) {
            int most;
            try { most = ScenarioPlanner.whole(ScenarioPlanner.render(block.blockedAfter(), state.context)); state.calculated("The number of refused tries", block.blockedAfter()); } catch (IllegalArgumentException missing) { unknown.add(missing.getMessage()); continue; }
            List<Try> tries = java.util.stream.IntStream.range(0, state.calls.size()).filter(i -> state.calls.get(i).block() == block).boxed().flatMap(i -> state.calls.get(i).tries(run).stream().map(one -> new Try(one, i))).toList();
            if (most < 1) unknown.add("After how many refused tries " + block.shown() + " must be blocked is not a whole number, 1 or more");
            else if (!tries.isEmpty()) blockedAfter(block, most, tries);
            else if (block.allow() == null) unknown.add(block.shown() + " was not called, so nothing shows whether it would be blocked");
        }
    }

    /** One request that counts as a try; {@code at} is the position of its call in the case. */
    private record Try(Call call, int at) { }

    /**
     * Whether the server blocked after {@code most} refused tries. An accepted try and a new session both start the count again, so what
     * counts is the longest row of refused tries; an answer nobody can read may have been one of them, or the block itself. A server that
     * counts for the account goes on after a new session, so that one never makes a block come in time.
     *
     * @param tries every request that counts, also those an If/Then rule sent again
     */
    private void blockedAfter(Scenario.Block block, int most, List<Try> tries) {
        int row = 0, open = 0, longest = 0, longestOpen = 0, blockedAt = -1, again = -1, acceptedAt = -1, unclearAt = -1, murky = -1, total = 0; boolean renewed = false; StepSent other = null;
        for (int k = 0; k < tries.size(); k++) {
            Call call = tries.get(k).call; int from = tries.get(Math.max(0, k - 1)).at, to = tries.get(k).at;
            boolean accepted = call.decision().is(ACCEPTED), refused = call.decision().is(REFUSED) && call.decided();
            if (accepted && acceptedAt < 0) acceptedAt = k;
            if (blockedAt >= 0) { if (call.turnedAway() == null) { if (accepted || refused) { if (again < 0) again = k; } else if (murky < 0) murky = k; } continue; }
            if (state.signIns.stream().anyMatch(at -> at > from && at <= to)) { renewed = true; row = open = 0; }
            if (call.blocked() != null) { blockedAt = k; continue; }
            if (other == null) other = call.otherBlock();
            if (block.allow() == null && call.decision().why().equals(MAYBE_BLOCKED)) unclear(call); // may be the right value
            if (accepted) row = open = total = 0; else { total++; open++; if (refused) row++; else if (unclearAt < 0) unclearAt = k; }
            longest = Math.max(longest, row); longestOpen = Math.max(longestOpen, open);
        }
        String name = block.shown(), all = " of " + tries.size(), refused = longest == 0 ? "with no refused try before it" : "after " + longest + (longest == 1 ? " refused try" : " refused tries") + (acceptedAt >= 0 || renewed ? " in a row" : "");
        if (other != null) state.notes.add(other.label() + " answered " + other.answer().shown() + ", but " + tries.getFirst().call.label() + " still answered as before: that limit is not the block of these tries");
        if (acceptedAt >= 0 && block.allow() == null) state.notes.add("Try " + (acceptedAt + 1) + all + " was accepted (" + tries.get(acceptedAt).call.decision().shown() + "). Whether it may be is judged by “Accepted” at that call, which says “Not judged”");
        if (blockedAt >= 0) {
            String shown = tries.get(blockedAt).call.blocked().shown(), at = name + " was blocked at try " + (blockedAt + 1) + all + " (" + shown + ")";
            String lateText = name + " was blocked only at try " + (blockedAt + 1) + all + " (" + shown + "), " + refused + "; it must be blocked after " + most;
            boolean judged = longest > 0 || acceptedAt >= 0 && acceptedAt < blockedAt; // else that block may be older than this case
            if (!judged) unknown.add(at + (blockedAt == 0 ? "" : ", but no try before it was accepted or refused by " + tries.get(blockedAt).call.decides().label()) + ", so this case does not show how many tries that takes: a run before it may have left the block" + (shown.contains(", ") ? ", or every answer contains that text" : "") + ". Run it again once the block is over");
            else if (again >= 0) { boolean late = longest > most; String usual = (late ? "; it must be blocked after " + most + ". And try " : ", but try ") + (again + 1) + " was answered as usual again (" + tries.get(again).call.decision().shown() + "), so the block did not hold"; about(name + (late ? " was blocked only after " + longest + " refused tries, not after " + most : " was blocked after at most " + most + " refused tries") + ", and the block did not hold", () -> checks.add(at + ", " + refused + usual)); }
            else if (longest <= most && murky >= 0) unknown.add(at + ", but try " + (murky + 1) + " " + (tries.get(murky).call.decided() || tries.get(murky).call.at() == null ? "has no clear answer" : "ended at " + tries.get(murky).call.at().label()) + " (" + tries.get(murky).call.decision().shown() + "), so nothing shows whether the block held");
            else if (blockedAt <= most || longest > 0 && longestOpen <= most && total <= most) { inTime = at + ", " + refused + "; at most " + most + " may come before the block"; held.add(inTime); }
            else if (longest == 0 || longest > most) about(name + " was blocked only after " + (longest == 0 ? blockedAt : longest) + " tries, not after " + most, () -> checks.add(lateText));
            else if (longestOpen <= most) unknown.add(at + ", " + refused + ", but " + total + " were refused with those before the sign-in in between. The server may count these too, and then the block came after more than " + most);
            else unknown.add(at + ", but not every try before it has a clear answer, so nothing shows whether more than " + most + " were refused");
        } else if (unclearAt >= 0) {
            Call call = tries.get(unclearAt).call; Answer answer = call.decision();
            unknown.add(name + " was not seen blocked, but try " + (unclearAt + 1) + all + (answer.is(NO_ANSWER) ? " got no answer" : answer.is(NOT_SENT) ? " was not sent" : call.decided() ? " answered " + answer.shown() : " ended at " + call.at().label() + " (" + answer.shown() + "), so " + call.decides().label() + " was not sent and nobody judged that try. If " + call.at().label() + " is what judges a try, choose it as “Step that decides”. To try only " + call.decides().label() + ", let the function start there: Steps from … to …")
                    + (!call.decided() ? "" : answer.why().equals(MAYBE_BLOCKED) ? ": " + TEXT_BUT_ACCEPTED : answer.is(NO_ANSWER) ? ", and that may be the block" : answer.is(UNCLEAR) ? ", and that may be the block. If it is, write a part of that answer under “Or it contains”" : ""));
            if (block.allow() == null) unclear(call);
        } else if (longest > most && state.problems.isEmpty()) { String text = name + ": " + longest + " refused tries" + (longest < tries.size() ? " in a row" : "") + ", never blocked; it must be blocked after " + most + ". A server may block without saying so: see whether the right value still works now"; about(name + " was never blocked after more than " + most + " refused tries", () -> checks.add(text)); }
        else if (longest > most) unknown.add(name + " was never blocked in " + tries.size() + " tries, but what is said here about them leaves it open whether the server counted them");
        else unknown.add(name + ": only " + longest + (longest == 1 ? " refused try" : " refused tries") + (acceptedAt >= 0 ? " in a row, because try " + (acceptedAt + 1) + " was accepted" : renewed ? " in one session, because of a sign-in in between" : "") + ", and the block is due after " + most + ", so nothing shows whether it comes");
    }

    private void counted(int most, List<Call> calls, String what) {
            List<Call> accepted = calls.stream().filter(call -> call.decision().is(ACCEPTED)).toList();
            if (most == 0) {
                if (accepted.isEmpty() && calls.size() > 1 && calls.stream().allMatch(call -> call.decision().is(REFUSED))) held.add("All " + calls.size() + " calls " + what + " were refused, as they must be");
                if (!accepted.isEmpty()) { Call shown = accepted.stream().filter(call -> doubt(state, call) == null).findFirst().orElse(accepted.getFirst()); proved(shown, acceptedAnyway(shown)); }
                return;
            }
            String count = accepted.size() + " of " + calls.size() + (calls.size() == 1 ? " call " : " calls ") + what + (accepted.size() == 1 ? " was" : " were") + " accepted, at most " + most + " may be";
            if (accepted.isEmpty() && calls.size() > 1) { if (calls.stream().allMatch(call -> call.decision().is(REFUSED))) unknown.add("All " + calls.size() + " calls were refused, so nothing shows whether more than " + most + " could be. Check that the flow still works on its own, e.g. that nothing in it is used up"); }
            else if (accepted.size() <= most) {
                long sent = calls.stream().flatMap(call -> call.tries(run).stream()).filter(call -> call.decision().is(ACCEPTED)).count(); // also those an If/Then rule sent again
                if (sent <= most) held.add(count);
                else about("more than " + most + " requests " + what + " accepted (" + callers(accepted) + ")", () -> checks.add(sent + " requests of " + calls.size() + (calls.size() == 1 ? " call " : " calls ") + what + " were accepted, because an If/Then rule sent them again; at most " + most + " may be"));
            } else {
                String ids = ids(accepted);
                about("more than " + most + " of the calls " + what + " accepted (" + callers(accepted) + ")" + (ids.isEmpty() ? "" : ids.startsWith("; all") ? ", all with one id" : ", each with its own id"), () ->
                        checks.add(count + (accepted.stream().map(Call::name).distinct().count() > 1 ? ": " + String.join(", ", accepted.stream().map(call -> call.label().replaceFirst(" · at once .*", "")).toList()) : ids)));
            }
    }

    /** Which calls they are, without how often each was made. */
    private static String callers(List<Call> calls) { return calls.stream().map(call -> call.name() + call.who().as()).distinct().sorted().collect(java.util.stream.Collectors.joining(", ")); }

    private static String acceptedAnyway(Call call) { return call.label() + call.who().as() + " was accepted (" + call.decision().shown() + "), and it must be refused"; }

    /** Whether none of these calls may be accepted: said at the call, or at the burst it was part of. */
    static boolean mustRefuse(CaseState state, Call call) {
        return none(state, call.block()) || state.bursts.stream().anyMatch(burst -> burst.has(call) && none(state, burst.block()));
    }
    private static boolean none(CaseState state, Scenario.Block block) {
        try { return block != null && block.allow() != null && ScenarioPlanner.whole(ScenarioPlanner.render(block.allow(), state.context)) == 0; }
        catch (IllegalArgumentException missing) { return false; }
    }
    private boolean refusedAsItMust(Call call) { return call.decision().is(REFUSED) && mustRefuse(state, call); }

    /** What a case that was cut short has proved already, or null: a call that must be refused was accepted. */
    static String alreadyProved(CaseState state) { return state.calls.stream().filter(call -> call.decision().is(ACCEPTED) && mustRefuse(state, call) && doubt(state, call) == null).findFirst().map(CaseJudge::acceptedAnyway).orElse(null); }

    /** Different ids are different objects; one id again is what a safe reply to a repeated request looks like. */
    private static String ids(List<Call> calls) {
        for (String name : calls.getFirst().outputs().keySet()) {
            if (!name.matches("(?i)id|ref|.*([_-](id|ref)|reference|number)") && !name.matches(".*[a-z](Id|ID|Ref|No)")) continue;
            List<String> ids = calls.stream().map(call -> call.outputs().get(name)).filter(java.util.Objects::nonNull).toList();
            if (ids.size() < calls.size()) continue; // one without an id may be anything
            ids = ids.stream().distinct().toList();
            if (ids.size() == 1) return "; all gave the same " + name + " (" + ids.getFirst() + "), so the later ones may only repeat the first answer";
            if (ids.size() == calls.size()) return "; each gave another " + name + " (" + ids.stream().limit(5).collect(java.util.stream.Collectors.joining(", ")) + (ids.size() > 5 ? ", …" : "") + ")";
        }
        return "";
    }

    /** ", 10 × the limit" when a change is a whole multiple of what is allowed: that many effects instead of one. */
    private static String times(Scenario.Rule rule, BigDecimal measured, BigDecimal limit) {
        if (rule.againstNormal() || !rule.changes() || limit.signum() == 0) return "";
        BigDecimal[] parts = measured.divideAndRemainder(limit);
        return parts[1].signum() == 0 && parts[0].compareTo(BigDecimal.ONE) > 0 ? ", " + plain(parts[0]) + " × the limit" : "";
    }

    private void againstNormal(Scenario.Rule rule, String finding, String moved, BigDecimal measured, BigDecimal normal, boolean holds, boolean through, boolean unclear) {
        if (!through) {
            if (measured.signum() != 0) checks.add((unclear ? "The answer does not say whether it was accepted, but " : "It was not accepted, but ") + finding);
            else held.add("It was not accepted, and " + moved);
            return;
        }
        Call call = state.calls.stream().filter(each -> each.mutation() != null).findFirst().orElse(null);
        boolean twice = call != null && call.repeats() && normal.signum() != 0 && measured.signum() == normal.signum() && measured.abs().compareTo(normal.abs().multiply(BigDecimal.TWO)) >= 0;
        if (twice) {
            boolean refusedCopy = call.copy() != null && effective(run, call.copy()).is(REFUSED);
            String shared = sharedValue(call);
            String text = "The repeated step counted more than once: " + finding + (shared.isEmpty() ? "" : ", with the same " + shared);
            if (!holds && (refusedCopy || !shared.isEmpty())) broken(rule, refusedCopy ? text + ", although the second one was refused" : text);
            else checks.add(text + ". Repeating it may be allowed; if it is not, choose “This must be refused”");
        } else if (!holds && innerTwice(call) instanceof String inner) checks.add(finding + ". But " + inner + " was accepted more than once in this case, because the repeated step starts it, so it may have done that");
        else if (!holds) broken(rule, finding);
        else if (measured.compareTo(normal) != 0) checks.add("It went through with another result: " + finding);
        else held.add(finding);
    }

    /** What a repeated step started again and what changes something of its own, or null. */
    private static String innerTwice(Call call) {
        if (call == null || !call.repeats()) return null;
        List<String> inner = call.all().stream().filter(each -> each.innerChange() && each.answer().is(ACCEPTED)).map(StepSent::label).toList();
        return inner.stream().filter(label -> java.util.Collections.frequency(inner, label) > 1).findFirst().orElse(null);
    }

    private void broken(Scenario.Rule rule, String finding) { about(finding, () -> breaks(rule, finding)); }

    private void breaks(Scenario.Rule rule, String finding) {
        if (run.restless.stream().anyMatch(key -> rule.value().stream().anyMatch(term -> key.reads(rule, term)))) { unknown.add(finding + ". This value also changed while nothing was sent, so the case proves nothing"); return; }
        boolean moved = moved(rule);
        if (!moved && control != null || notMovedBecause(rule, finding)) { unknown.add(finding); return; }
        state.standing |= !moved;
        List<Call> accepted = state.calls.stream().filter(call -> call.decision().is(ACCEPTED)).toList();
        if (!moved && !accepted.isEmpty() && accepted.stream().allMatch(call -> !state.afterSignIn.contains(call.at()) && doubt(state, call) != null)) { checks.add(finding + ", although " + accepted.getFirst().label() + " was accepted" + doubt(state, accepted.getFirst())); return; }
        if (!moved) accepted.stream().filter(call -> call.mutation() != null && !call.decides().chosen() && call.steps().stream().filter(ScenarioPlanner::changesState).count() > 1).findFirst()
                .ifPresent(call -> state.notes.add(call.label() + " was taken as the step that decides, because it is the last one that changes something. If another step is, choose it in the function"));
        if (moved && !run.quiet.isEmpty()) {
            checks.add(finding + ". " + (run.quietCases().isEmpty() ? "An earlier clean-up moved no value back, although others did. If" : "An earlier case, " + run.quiet() + ", was accepted without moving a value. If")
                    + " this server sometimes works with a delay, its change may show here: run this case again on its own");
            run.doubtQuiet();
            return;
        }
        if (!moved && state.cutShort != null) { checks.add(finding + ". It was not watched to the end (" + state.cutShort + "), so its change may still come: run this case again"); return; }
        if (state.endedByCall && state.afterSignIn.stream().anyMatch(each -> each.answer().is(ACCEPTED))) { checks.add(finding + ". But I signed in again in the middle of this case" + SIGNED_IN); return; }
        proofs.add(finding);
        state.notes.add("Seen once. If someone else uses these accounts, run this case again before you report it");
    }

    /** A variable that an earlier step gave to the repeated one: the server could have known that it was used already. */
    private static String sharedValue(Call call) {
        for (FlowStep step : call.steps()) {
            if (step.id().equals(call.mutation().stepId())) {
                for (FlowStep earlier : call.steps()) {
                    if (earlier == step) return "";
                    for (var rule : earlier.extractRules()) if (rule.enabled() && ScenarioPlanner.usesAny(step, java.util.Set.of(rule.targetVariableName()))) return rule.targetVariableName();
                }
            }
        }
        return "";
    }

    private void otherPerson() {
        boolean asked = false;
        for (Call call : state.calls) {
            if (call.mutation() != null ? call.mutation().change() != Scenario.Change.OTHER_PERSON : call.who() != Scenario.Who.OTHER) continue;
            if (call.at() == null || call.blocker() != null) { asked |= call.blocker() != null; continue; }
            asked = true;
            if (call.decision().is(ACCEPTED) && call.mutation() == null) otherAccepted(call);
            else if (call.decision().is(REFUSED) && call.mutation() == null) held.add("other was refused with " + call.decision().shown() + " on " + call.label());
        }
        if (!asked && state.problems.isEmpty()) unknown.add("Nothing was sent as the other person");
    }

    private void otherAccepted(Call call) {
        var mine = run.normalSteps.get(call.at().id());
        String response = call.at().record().receivedResponse(), got = "other got " + call.decision().shown() + " on " + call.label() + "; ";
        String text = got + comparedWithMine(mine == null ? null : mine.response(), response, run.ignore);
        about(got + likeMine(mine == null ? null : mine.response(), response), () -> { if (mustBeRefused()) proved(call, text + ". You said this must be refused"); else checks.add(text); });
    }

    /**
     * "I must be refused" (or one of the scenario's own people): the last thing that person did may not have been accepted, e.g. approving my own request. Calls at once are one
     * thing; when the same call was accepted earlier, only a person knows whether the first one was allowed.
     */
    private void refused(Scenario.Who who) {
        String i = who == Scenario.Who.ME ? "I" : who.name();
        List<Call> mine = state.calls.stream().filter(call -> call.who() == who).toList();
        if (mine.isEmpty()) { unknown.add("Nothing was sent as " + who.shown()); return; }
        Call last = mine.getLast(); int at = mine.size() - 1;
        while (at >= 0 && !(mine.get(at).name().equals(last.name()) && mine.get(at).decision().is(ACCEPTED))) at--;
        Call found = at < 0 ? null : mine.get(at);
        List<Call> together = mine.stream().filter(call -> sameBurst(last, call)).toList(), passed = together.stream().filter(call -> call.decision().is(ACCEPTED)).toList();
        if (!state.cut && !passed.isEmpty() && together.stream().anyMatch(call -> mustRefuse(state, call))) return; // allowed() judges the calls that say so
        if (!state.cut && !passed.isEmpty() && !passed.stream().map(Call::name).toList().containsAll(together.stream().map(Call::name).toList())) { // which of them is the last is only the order they are written in
            checks.add("Of " + who.whose() + " different calls at once, " + String.join(", ", passed.stream().map(Call::name).distinct().toList()) + " was accepted and " + String.join(", ", together.stream().filter(call -> !passed.contains(call)).map(Call::name).distinct().toList()) + " was not. Only you know which of them must be refused: set “Must be refused” at that call");
            return;
        }
        boolean atEnd = found != null && (found == last || sameBurst(last, found)); // the last call, or one sent at the same time
        if (state.cut && (at < 0 || atEnd)) unknown.add("The last call was not made, so nothing shows whether " + i + " would be refused there");
        if (at < 0 || state.cut && atEnd) return;
        String said = mine.get(at).label() + " answered " + mine.get(at).decision().shown();
        if (atEnd) proved(mine.get(at), i + " was not refused: " + said);
        else checks.add("The last call was " + (last.decision().is(REFUSED) ? "refused" : "not accepted") + ", but the same call was accepted before: " + said + ". If no such call may be accepted, this breaks the rule");
    }

    private boolean sameBurst(Call one, Call other) { return state.bursts.stream().anyMatch(burst -> burst.has(one) && burst.has(other)); }

    private boolean mustBeRefused() { return run.setup.mustRefuse().contains(ScenarioSetup.refusalKey(state.mutation == null ? "" : state.mutation.cell(), state.label)); }

    /** What only a person can judge: a changed flow that still went through. */
    private void change(boolean through) {
        Call call = state.calls.stream().filter(each -> each.mutation() != null).findFirst().orElse(null);
        if (call == null) {
            boolean other = run.scenario.rules().stream().anyMatch(rule -> rule.refuse() == Scenario.Who.OTHER) && state.calls.stream().anyMatch(each -> each.who() == Scenario.Who.OTHER);
            if (through && !other && mustBeRefused()) proved(state.calls.stream().filter(each -> each.decision().is(ACCEPTED)).min(java.util.Comparator.comparing(each -> doubt(state, each) != null)).orElseThrow(), "It was accepted, and you said this must be refused");
            return;
        }
        Mutation mutation = call.mutation();
        FlowStep step = call.steps().stream().filter(each -> each.id().equals(mutation.stepId())).findFirst().orElseThrow();
        String went;
        if (call.skipped() && mutation.change() == Scenario.Change.BORROW) { // the borrowed value replaces the step that decides, so what comes after shows whether it works
            StepSent last = call.sent().isEmpty() ? null : call.sent().getLast(); Answer answer = last == null ? Answer.NOT_SENT : effective(run, last);
            String said = last == null ? "" : last.label() + " answered " + answer.shown();
            if (answer.is(REFUSED)) held.add("The value from an earlier run was refused: " + said);
            else if (!answer.is(ACCEPTED)) unknown.add("Nothing shows whether the value from an earlier run still works" + (said.isEmpty() ? ": no later step was sent" : ": " + said));
            if (!answer.is(ACCEPTED)) return;
            went = " went on (" + said + ")";
        } else {
            if (call.skipped()) { held.add("The step that decides was left out, so nothing went through"); return; }
            if (!call.decision().is(ACCEPTED)) return;
            went = " went through (" + call.label() + " answered " + call.decision().shown() + ")";
        }
        String text = switch (mutation.change()) {
            case OTHER_PERSON -> { otherAccepted(call); yield null; }
            case SKIP -> "The flow" + went + " although " + step.name() + " was left out" + (mutation.lost().isEmpty() ? "" : " and " + String.join(", ", mutation.lost()) + (mutation.lost().size() == 1 ? " was" : " were") + (mutation.empty() ? " sent empty" : mutation.partly() ? " sent empty where it cannot be left out" : " not sent"));
            case BORROW -> "The flow" + went + " with a value from an earlier run in place of " + step.name();
            case SWAP -> "The flow" + went + " in the wrong order";
            case REPEAT, AGAIN_LATER -> firstNotAccepted(call) || call.copy() == null || !effective(run, call.copy()).is(ACCEPTED) ? null : step.name() + " was accepted twice";
        };
        if (text == null) return;
        if (mustBeRefused()) { about(text, () -> { if (call.at() == null) proofs.add(text + ". You said this must be refused"); else proved(call, text + ". You said this must be refused"); }); return; }
        boolean harmless = switch (mutation.change()) {
            case SKIP -> !ScenarioPlanner.changesState(step) && mutation.lost().isEmpty(); // a server that takes the request without its value never looks at it
            case SWAP -> !mutation.bothChange();
            case REPEAT, AGAIN_LATER -> secondDidNotCount();
            default -> false;
        };
        if (harmless) held.add(text + (mutation.change() == Scenario.Change.SKIP ? "; that step only reads" : mutation.change() == Scenario.Change.SWAP ? "; one of the two steps only reads" : ""));
        else about(text, () -> checks.add(text + ". If the server should have refused that, choose “This must be refused”"));
    }

    /**
     * Whether the values show that only one of two accepted requests counted: they all ended as in the normal run, and the normal
     * run moves at least one. A value that only has to end somewhere is not compared, so it leaves the question open. What an
     * “as in the normal run” rule has to say was said by {@link #againstNormal}.
     */
    private boolean secondDidNotCount() {
        boolean one = false;
        for (var each : measures.entrySet()) {
            Scenario.Rule rule = run.scenario.rules().get(each.getKey()); BigDecimal normal = run.normal.get(each.getKey()), measured = each.getValue();
            if (!rule.changes()) return false;
            if (normal == null) continue;
            if (!rule.againstNormal() && measured.compareTo(normal) != 0) return false;
            one |= normal.signum() != 0 && measured.signum() != 0;
        }
        return one;
    }

    /** Each burst on its own: one that was refused as a whole must not hide behind another. */
    private void atOnce() {
        for (Burst burst : state.bursts) atOnce(burst.block(), burst.calls(), state.bursts.size() > 1 ? "calls of " + functions(burst.calls()) + " at once" : "calls at once");
    }

    private static String functions(List<Call> calls) { return String.join(" and ", calls.stream().map(call -> call.block().call()).distinct().toList()); }

    private void atOnce(Scenario.Block block, List<Call> burst, String calls) {
        if (burst.getFirst().atOnce() == 1) return; // an ordinary call: said() has it
        for (Answer.Meaning meaning : List.of(UNCLEAR, SESSION_LOST)) {
            List<Call> some = burst.stream().filter(call -> call.decision().is(meaning)).toList();
            burst.stream().filter(call -> meaning == UNCLEAR && !tried(call).isEmpty()).findFirst().ifPresent(call -> checks.add(notHandled(call)));
            if (some.isEmpty() || meaning == UNCLEAR && some.stream().noneMatch(call -> tried(call).isEmpty())) continue;
            unknown.add(some.size() + " of " + burst.size() + " " + calls + " answered " + some.getFirst().decision().shown() + (meaning == UNCLEAR ? ", which says neither accepted nor refused" : ". " + sessionGone(some.getFirst().who())));
        }
        long accepted = burst.stream().filter(call -> call.decision().is(ACCEPTED)).count(), refused = burst.stream().filter(call -> call.decision().is(REFUSED)).count();
        String count = accepted + " of " + burst.size() + " " + calls + " were accepted";
        if (refused == burst.size() && block.allow() == null && !mayBeRefused(burst)) { unknown.add("All " + refused + " " + calls + " were refused, so nothing shows whether more than one could be accepted. Check that the flow still works on its own, e.g. that nothing in it is used up"); return; }
        Call never = accepted > 0 && proofs.isEmpty() && burst.stream().noneMatch(call -> call.decision().is(ACCEPTED) && refusedBefore(call) != null) ? burst.stream().filter(call -> call.decision().is(REFUSED) && refusedBefore(call) != null).findFirst().orElse(null) : null;
        if (never != null) unknown.add(burst.stream().filter(call -> call.decision().is(REFUSED) && refusedBefore(call) != null).count() + " of " + burst.size() + " " + calls + " never had a chance: " + refusedBefore(never).label() + " before it was refused with " + effective(run, refusedBefore(never)).shown() + ". So nothing shows whether more could be accepted at once. If that request is the one that counts, choose it as the “Step that decides” of the function");
        burst.stream().filter(call -> call.decision().is(REFUSED) && !mustRefuse(state, call) && accepted > 0 && !run.everWorked(call) && burst.stream().noneMatch(other -> other.key().equals(call.key()) && other.decision().is(ACCEPTED))).findFirst()
                .ifPresent(call -> state.notes.add(call.name() + " has not been accepted in this run so far, so check that it works on its own"));
        if (block.allow() != null || burst.stream().allMatch(call -> call.block().allow() != null)) return; // allowed() has counted them
        boolean each = burst.stream().filter(call -> call.decision().is(ACCEPTED)).map(call -> call.who() + call.name()).distinct().count() == accepted;
        if (accepted > 1 && proofs.isEmpty() && each && burst.stream().map(Call::name).distinct().count() > 1) { // different requests may all be right; a check of a value says more
            held.add(count + ": " + String.join(", ", burst.stream().filter(call -> call.decision().is(ACCEPTED)).map(call -> call.label().replaceFirst(" · at once .*", "")).distinct().toList()));
        } else if (accepted > 1 && proofs.isEmpty()) {
            String values = String.join("; ", moves());
            about("more than one of the " + calls + " accepted (" + callers(burst.stream().filter(call -> call.decision().is(ACCEPTED)).toList()) + ")", () -> checks.add(count + (values.isEmpty() ? "" : "; in total, " + values) + ". Safe replies and lost updates look the same here: check what each call really did, e.g. at the receiver"));
        } else if (refused > 0 || accepted > 0) (proofs.isEmpty() ? held : state.notes).add(count + (refused > 0 ? ", " + refused + " were refused" : ""));
    }

    /** Whether the scenario itself has something to say when all of a burst is refused. */
    private boolean mayBeRefused(List<Call> burst) {
        return run.scenario.rules().stream().anyMatch(rule -> rule.refuse() == null && rule.when() == Scenario.When.REFUSED)
                || burst.stream().allMatch(call -> mustRefuse(state, call)
                || call.block() != null && call.block().allow() != null && burst.stream().filter(other -> other.block() == call.block()).count() > 1 // counted() says it for these
                || run.scenario.rules().stream().anyMatch(rule -> rule.refuse() != null && rule.refuse() == call.who()));
    }

    private List<String> moves() {
        List<String> out = new ArrayList<>();
        measures.forEach((i, measured) -> { Scenario.Rule rule = run.scenario.rules().get(i); out.add(valueLabel(rule, state.context) + " " + ScenarioRunner.changed(rule, measured)); });
        return List.copyOf(new LinkedHashSet<>(out));
    }

    /** What a rule measures; null when it could not be read, which is then said. */
    private BigDecimal measure(int i, Scenario.Rule rule) {
        boolean end = !rule.changes();
        BigDecimal from = sum(run, rule, before, state.context, end ? new ArrayList<>() : unknown), to = sum(run, rule, after, state.context, unknown);
        boolean total = rule.value().size() > 1 || !rule.value().getFirst().times().isBlank();
        shown.add(new ScenarioResult.Value(valueLabel(rule, state.context), text(run, before, rule, state.context) + (total && from != null ? " → " + plain(from) : ""),
                text(run, after, rule, state.context) + (total && to != null ? " → " + plain(to) : "")));
        if (to == null || !end && from == null) {
            notRead(rule);
            return null;
        }
        BigDecimal measured = end ? to : to.subtract(from);
        measures.put(i, measured);
        return measured;
    }

    /** What the rules measure between two readings; without those that cannot be read. */
    static Map<Integer, BigDecimal> measures(RunState run, Readings before, Readings after, Map<String, String> context) {
        Map<Integer, BigDecimal> measures = new HashMap<>();
        for (int i = 0; i < run.scenario.rules().size(); i++) {
            Scenario.Rule rule = run.scenario.rules().get(i); if (rule.refuse() != null || rule.must().text()) continue;
            BigDecimal to = sum(run, rule, after, context, new ArrayList<>()), from = rule.changes() ? sum(run, rule, before, context, new ArrayList<>()) : BigDecimal.ZERO;
            if (to != null && from != null) measures.put(i, to.subtract(from));
        }
        return measures;
    }

    private void notRead(Scenario.Rule rule) {
        boolean nothingToRead = !state.through() && state.calls.stream().anyMatch(call -> call.decision().is(REFUSED)) && rule.with().values().stream().anyMatch(text -> !renders(text, state.context));
        if (nothingToRead) held.add(valueLabel(rule, state.context) + " was not read, because the refused request created nothing to read");
        else if (unknown.isEmpty() && state.problems.isEmpty()) unknown.add(valueLabel(rule, state.context) + " could not be read");
    }

    // --- answers ------------------------------------------------------------------------------------------------------

    /** Step id without the mark of a repeated copy. */
    static String base(String stepId) { return stepId.split(COPY, 2)[0]; }

    private static boolean redirected(StepSent sent) { int status = sent.record().responseStatusCode(); return sent.answer().is(UNCLEAR) && sent.answer().byStatus() && status >= 300 && status <= 399; }

    /** The answer, where a redirect like the one of the normal run counts as accepted: a form that worked sends people on. */
    static Answer effective(RunState run, StepSent sent) {
        if (!redirected(sent)) return sent.answer();
        var mine = run.normalSteps.get(sent.id());
        return run.inNormal || mine != null && samePlace(mine.redirect(), location(sent)) ? new Answer(ACCEPTED, sent.answer().shown(), "as in the normal run", true) : sent.answer();
    }

    static String location(StepSent sent) {
        int status = sent.record().responseStatusCode();
        return status + " " + dev.nquangit.corestra.http.answer.AnswerRules.location(status, sent.record().receivedResponse());
    }

    /**
     * Whether two redirects ("302 /orders/12/done") say the same: only what is surely an id may differ. Anything else may carry the
     * result (?paid=0, /checkout/2, a signed or encoded text), and guessing wrong would prove a bug that is not there.
     * shortcut: ids of other shapes give no verdict, until an answer rule can name the redirect that means accepted.
     */
    static boolean samePlace(String a, String b) {
        String[] mine = a.split("(?=[/?&#=])|(?<=[/?&#=])"), theirs = b.split("(?=[/?&#=])|(?<=[/?&#=])");
        if (mine.length != theirs.length) return false;
        for (int i = 0; i < mine.length; i++) {
            if (mine[i].equals(theirs[i])) continue;
            if (i < 2 || !(mine[i].matches(TOKEN) && theirs[i].matches(TOKEN)) && !sameId(mine[i - 1], mine[i - 2], mine[i], theirs[i])) return false;
        }
        return true;
    }

    /** A UUID, or 16 and more hex characters with a letter among them. */
    private static final String TOKEN = "[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}|(?=.*\\d)(?=.*[a-fA-F])[0-9a-fA-F]{16,}";
    private static final String THING = "(order|invoice|payment|transaction|txn|booking|ticket|transfer|receipt)";

    /** Two numbers, or ORD-1042 and ORD-1043, right after the thing they name: /orders/12, ?id=12, ?order_id=12. 0 and 1 may mean no and yes. */
    private static boolean sameId(String delimiter, String name, String mine, String theirs) {
        String id = "([A-Z]{1,4}[-_]?(?=\\d{3}))?\\d+";
        return mine.matches(id) && theirs.matches(id) && mine.replaceAll("\\d+$", "").equals(theirs.replaceAll("\\d+$", "")) && !mine.matches("0*[01]?") && !theirs.matches("0*[01]?")
                && name.matches(delimiter.equals("/") ? "(?i)" + THING + "s" : delimiter.equals("=") ? "(?i)(" + THING + "[_-]?)?(id|no|number)" : "(?!)");
    }

    /**
     * How the other person's answer relates to the one I got for the same step in the normal run. A hint for the reader, never
     * a verdict: a public page looks the same to everybody, and a refusal may come as 200. It names what the ignore rules left out.
     */
    static String comparedWithMine(String mine, String theirs, DiffIgnoreRules rules) {
        ResponseDiff.Result diff = against(mine, theirs, rules);
        if (diff == null) return "compare the response";
        String leftOut = diff.leftOut(false).toString(), ignored = names(diff.fields().stream().filter(field -> field.ignored() && field.change() != ResponseDiff.Change.SAME).map(CaseJudge::name).toList());
        return compared(diff) + (leftOut.isEmpty() ? "" : "; " + leftOut + (ignored.isEmpty() ? "" : ": " + ignored))
                + (diff.truncated() && !diff.bodiesIdentical() ? "; only the first " + ResponseDiff.MAX_FIELDS + " fields were compared" : "");
    }

    private static String compared(ResponseDiff.Result diff) {
        if (diff.bodiesIdentical()) return diff.refSize() == 0 ? "the answer is empty, as mine was in the normal run" : "the answer is the same as mine in the normal run";
        if (diff.bodyBy() != null) return "the answer is the same as mine in the normal run only after the ignore rules";
        if (!diff.json()) return "the answer differs from mine in the normal run (" + diff.otherSize() + " bytes, mine " + diff.refSize() + "); compare the response";
        long same = diff.count(ResponseDiff.Change.SAME), changed = diff.count(ResponseDiff.Change.CHANGED);
        String missing = names(diff, ResponseDiff.Change.REMOVED), extra = names(diff, ResponseDiff.Change.ADDED);
        if (missing.isEmpty() && extra.isEmpty()) return "the answer has the same fields as mine in the normal run" + (changed == 0 ? "" : "; other values in " + names(diff, ResponseDiff.Change.CHANGED));
        boolean ignoredShared = diff.fields().stream().anyMatch(field -> field.ignored() && (field.change() == ResponseDiff.Change.SAME || field.change() == ResponseDiff.Change.CHANGED));
        if (same + changed == 0) return "the answer has none of the fields I got in the normal run" + (ignoredShared ? " except ignored ones" : "") + ", only " + (extra.isEmpty() ? "an empty body" : extra) + ": this may be a refusal sent as a success";
        return "the answer differs from mine in the normal run: " + (missing.isEmpty() ? "" : "without " + missing) + (missing.isEmpty() || extra.isEmpty() ? "" : ", ") + (extra.isEmpty() ? "" : "with " + extra + " added");
    }

    private static ResponseDiff.Result against(String mine, String theirs, DiffIgnoreRules rules) {
        if (mine == null || mine.isBlank() || theirs == null || theirs.isBlank()) return null;
        return ResponseDiff.diff(RawHttpMessage.parse(mine.getBytes(StandardCharsets.UTF_8)), RawHttpMessage.parse(cut(theirs).getBytes(StandardCharsets.UTF_8)), rules);
    }

    /** {@link #comparedWithMine} for {@link Allowed}: every field that differs, without values; the size of other bodies only roughly. */
    private static String likeMine(String mine, String theirs) {
        ResponseDiff.Result diff = against(mine, theirs, DiffIgnoreRules.builtIn()); // a rule added later must not make what was allowed look new
        if (diff == null) return "not compared";
        if (diff.bodiesIdentical()) return "same as mine";
        if (!diff.json()) return "another body, about " + Math.round(10.0 * diff.otherSize() / Math.max(1, diff.refSize())) + "/10 of mine";
        return "other values in " + fields(diff, ResponseDiff.Change.CHANGED) + ", without " + fields(diff, ResponseDiff.Change.REMOVED) + ", with " + fields(diff, ResponseDiff.Change.ADDED);
    }

    private static List<String> fields(ResponseDiff.Result diff, ResponseDiff.Change change) {
        return diff.fields().stream().filter(field -> !field.ignored() && field.change() == change).map(CaseJudge::name).toList();
    }

    private static String name(ResponseDiff.Field field) { return field.path().replaceFirst("^\\$\\.", ""); }

    private static String names(ResponseDiff.Result diff, ResponseDiff.Change change) {
        return names(fields(diff, change));
    }

    private static String names(List<String> names) {
        return names.stream().limit(3).collect(java.util.stream.Collectors.joining(", ")) + (names.size() > 3 ? " and " + (names.size() - 3) + " more" : "");
    }
}
