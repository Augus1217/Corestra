package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.http.answer.Answer;
import dev.nquangit.corestra.http.diff.DiffIgnoreRules;
import dev.nquangit.corestra.http.diff.RawHttpMessage;
import dev.nquangit.corestra.http.diff.ResponseDiff;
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
    private static final String ASK_RULE = "right-click that request and choose “What does this answer mean?”";
    private final RunState run;
    private final CaseState state;
    private final Readings before, after;
    /** One plain sentence each: broken rules, what a person has to decide, why nothing can be concluded, what was as it should be. */
    private final List<String> proofs = new ArrayList<>(), checks = new ArrayList<>(), unknown = new ArrayList<>(), held = new ArrayList<>();
    private final List<ScenarioResult.Value> shown = new ArrayList<>();
    private final Map<Integer, BigDecimal> measures = new HashMap<>();

    private CaseJudge(CaseState state, Readings before, Readings after) { this.run = state.run; this.state = state; this.before = before; this.after = after; }

    /** @param measures what each rule measured, by its position; @param unchangedFailure why the normal run cannot be compared with, else null */
    record Judged(ScenarioResult.Verdict verdict, List<String> reasons, List<ScenarioResult.Value> values, Map<Integer, BigDecimal> measures, String unchangedFailure) { }

    static Judged judge(CaseState state, Readings before, Readings after, boolean normal) {
        CaseJudge judge = new CaseJudge(state, before, after);
        String unchanged = null;
        state.run.moved |= differ(before, after); // the values themselves: a sum such as sent + received may rightly stay the same
        if (normal) unchanged = judge.normalRun(); else judge.changedCase();
        judge.unknown.addAll(state.problems);
        if (unchanged != null) judge.unknown.add(unchanged);
        ScenarioResult.Verdict verdict = !judge.proofs.isEmpty() ? ScenarioResult.Verdict.PROVEN : !judge.checks.isEmpty() ? ScenarioResult.Verdict.CHECK
                : !judge.unknown.isEmpty() ? ScenarioResult.Verdict.NO_ANSWER : ScenarioResult.Verdict.OK;
        LinkedHashSet<String> reasons = new LinkedHashSet<>(judge.proofs);
        reasons.addAll(judge.checks); reasons.addAll(judge.unknown);
        if (verdict == ScenarioResult.Verdict.OK) reasons.addAll(normal ? List.of("The unchanged flow works; the other cases are compared with it") : judge.held);
        reasons.addAll(state.notes);
        return new Judged(verdict, List.copyOf(reasons), List.copyOf(new LinkedHashSet<>(judge.shown)), judge.measures, unchanged);
    }

    // --- the unchanged flow -------------------------------------------------------------------------------------------

    /** Null when the other cases can be compared with this one, else why not. */
    private String normalRun() {
        boolean compared = false;
        for (int i = 0; i < run.scenario.rules().size(); i++) {
            Scenario.Rule rule = run.scenario.rules().get(i);
            if (rule.refuse() == null) measure(i, rule);
            compared |= rule.againstNormal();
        }
        String broken = "The unchanged flow does not work yet: step ";
        for (StepSent sent : state.calls.stream().flatMap(call -> call.sent().stream()).toList()) {
            Answer answer = effective(run, sent);
            boolean decides = state.calls.stream().anyMatch(call -> call.at() == sent);
            if (answer.is(ACCEPTED) || answer.is(UNCLEAR) && !decides && !answer.byStatus()) continue;
            return broken + sent.label() + (answer.is(NOT_SENT) ? " was not sent" + (state.problems.isEmpty() ? "" : ": " + state.problems.getFirst())
                    : answer.is(NO_ANSWER) ? " got no answer" + (state.problems.isEmpty() ? "" : ": " + state.problems.getFirst())
                    : " answered " + answer.shown() + (answer.is(SESSION_LOST) ? ". " + sessionGone(sent.who()) : answer.is(UNCLEAR) ? ", and that says neither accepted nor refused; " + ASK_RULE : ""));
        }
        var missing = state.blockExpected.stream().filter(expected -> state.blockSent.stream().noneMatch(sent -> sent.record().stepId().equals(expected.id()))).findFirst();
        if (missing.isPresent()) return broken + missing.get().label() + " was not sent" + (state.problems.isEmpty() ? "" : ": " + state.problems.getFirst());
        if (!state.problems.isEmpty()) return "The normal run cannot be judged: " + state.problems.getFirst();
        if (!unknown.isEmpty()) return "The normal run cannot be judged: " + unknown.getFirst();
        if (compared && !differ(before, after)) return "The normal run changed none of the values, so there is nothing to compare the other cases with. Choose a value that this flow changes, or raise the wait under Limits if the server needs more time";
        for (Call call : state.calls) if (call.at() != null && redirected(call.at()))
            state.notes.add(call.at().label() + " answered " + call.at().record().responseStatusCode() + "; that is taken as accepted, because the normal run got it");
        return null;
    }

    // --- a case -------------------------------------------------------------------------------------------------------

    private void changedCase() {
        boolean through = false, allRefused = !state.calls.isEmpty(), unclear = false;
        for (Call call : state.calls) {
            if (call.skipped() && call.blocker() == null) { allRefused = false; continue; }
            through |= call.decision().is(ACCEPTED);
            allRefused &= call.decision().is(REFUSED);
            unclear |= !call.decision().is(ACCEPTED) && !call.decision().is(REFUSED);
            if (call.mutation() == null) said(call); else changed(call);
        }
        for (int i = 0; i < run.scenario.rules().size(); i++) {
            Scenario.Rule rule = run.scenario.rules().get(i);
            if (rule.refuse() == null) value(i, rule, through, allRefused, unclear);
            else if (rule.refuse() == Scenario.Who.OTHER) otherPerson();
            else meRefused();
        }
        change(through);
        atOnce();
    }

    /** What an ordinary call says; the calls of one burst are counted together. */
    private void said(Call call) {
        if (call.atOnce() > 1) return;
        if (call.decision().is(REFUSED)) held.add("It was refused with " + call.decision().shown() + " on " + call.label());
        else if (!call.decision().is(ACCEPTED)) unclear(call);
    }

    private void unclear(Call call) {
        String at = call.label();
        switch (call.decision().meaning()) {
            case SESSION_LOST -> unknown.add(at + " answered " + call.decision().shown() + ". " + sessionGone(call.at().who()));
            case UNCLEAR -> unknown.add(at + " answered " + call.decision().shown() + ": " + (call.decision().ruled() ? "the " + call.decision().why() : "that status says neither accepted nor refused") + "; to teach Corestra, " + ASK_RULE);
            case NO_ANSWER -> { if (state.problems.isEmpty()) unknown.add(at + " got no answer"); }
            case NOT_SENT -> { if (state.problems.isEmpty()) unknown.add(at + " was not sent"); }
            default -> { }
        }
    }

    private String sessionGone(Scenario.Who who) {
        String person = who == Scenario.Who.OTHER ? "the other person" : "me", failed = run.renewalFailed.get(who);
        return "The session of " + person + " looks lost" + (failed == null ? "" : ": " + failed) + ". If this answer means “refused” here, " + ASK_RULE;
    }

    /** The call whose flow was changed: was the change reached at all, and what became of it. */
    private void changed(Call call) {
        if (call.blocker() != null) {
            Answer answer = effective(run, call.blocker());
            String what = call.blocker().label() + (answer.is(NOT_SENT) ? " was not sent" : answer.is(NO_ANSWER) ? " got no answer" : answer.is(REFUSED) ? " was refused with " + answer.shown() : " answered " + answer.shown());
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
            else unclear(new Call(call.name(), call.who(), call.steps(), call.sent(), call.mutation(), call.copy(), copy, null, null, false, 0));
        } else if (call.copy() == null && call.repeats() && state.problems.isEmpty()) unknown.add("The second request was not sent");
    }

    /** A repeat shows nothing when the request it repeats did not work: the second one is then the first that counts. */
    private boolean firstNotAccepted(Call call) {
        return call.repeats() && call.sent().stream().noneMatch(sent -> sent.record().stepId().equals(call.mutation().stepId()) && effective(run, sent).is(ACCEPTED));
    }

    private void value(int i, Scenario.Rule rule, boolean through, boolean allRefused, boolean unclear) {
        BigDecimal measured = measure(i, rule);
        if (measured == null) return;
        String label = valueLabel(rule, state.context), moved = label + " " + ScenarioRunner.changed(rule, measured);
        boolean change = rule.measure() == Scenario.Measure.CHANGE;
        BigDecimal limit;
        if (rule.againstNormal()) limit = run.normal.get(i);
        else try { limit = number(ScenarioPlanner.render(rule.than(), state.context)); }
        catch (IllegalArgumentException missing) { unknown.add(missing.getMessage()); return; }
        if (limit == null) { unknown.add("Rule limit is not a number"); return; }
        boolean holds = rule.must().holds(measured, limit);
        String finding = moved + " (" + (rule.againstNormal() ? "normal run: " : "limit: " + rule.must().words + " ") + plain(limit) + times(rule, measured, limit) + ")";
        if (rule.againstNormal()) { againstNormal(finding, moved, measured, limit, holds, through, unclear); return; }

        boolean applies = rule.when() == Scenario.When.ALWAYS || rule.when() == Scenario.When.ACCEPTED && through || rule.when() == Scenario.When.REFUSED && allRefused;
        if (!applies) {
            String only = rule.when() == Scenario.When.ACCEPTED ? "accepted" : "refused";
            if (unclear && !through) { if (!holds) checks.add(finding + ". This breaks the rule if the request was " + only + ", which its answer does not say"); }
            else held.add((through ? "It was accepted" : "It was not accepted") + "; " + moved + " (only checked when " + only + ")");
        } else if (!holds) broken(finding);
        else if (change && measured.signum() == 0 && through && !run.moved)
            unknown.add(label + " did not change, and it has not changed in any accepted case so far: it may be the wrong value, or the server needs more time (raise the wait under Limits)");
        else held.add(finding);
    }

    /** ", 10 × the limit" when a change is a whole multiple of what is allowed: that many effects instead of one. */
    private static String times(Scenario.Rule rule, BigDecimal measured, BigDecimal limit) {
        if (rule.againstNormal() || rule.measure() == Scenario.Measure.END || limit.signum() == 0) return "";
        BigDecimal[] parts = measured.divideAndRemainder(limit);
        return parts[1].signum() == 0 && parts[0].compareTo(BigDecimal.ONE) > 0 ? ", " + plain(parts[0]) + " × the limit" : "";
    }

    private void againstNormal(String finding, String moved, BigDecimal measured, BigDecimal normal, boolean holds, boolean through, boolean unclear) {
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
            if (!holds && (refusedCopy || !shared.isEmpty())) broken(refusedCopy ? text + ", although the second one was refused" : text);
            else checks.add(text + ". Repeating it may be allowed; if it is not, choose “This must be refused”");
        } else if (!holds) broken(finding);
        else if (measured.compareTo(normal) != 0) checks.add("It went through with another result: " + finding);
        else held.add(finding);
    }

    private void broken(String finding) {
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
        var mine = run.normalSteps.get(base(call.at().record().stepId()));
        String text = "other got " + call.decision().shown() + " on " + call.label() + "; " + comparedWithMine(mine == null ? null : mine.response(), call.at().record().receivedResponse());
        if (mustBeRefused()) proofs.add(text + ". You said this must be refused"); else checks.add(text);
    }

    /**
     * "I must be refused": the last thing I did may not have been accepted, e.g. approving my own request. Calls at once are one
     * thing; when the same call was accepted earlier, only a person knows whether the first one was allowed.
     */
    private void meRefused() {
        List<Call> mine = state.calls.stream().filter(call -> call.who() == Scenario.Who.ME).toList();
        if (mine.isEmpty()) { unknown.add("Nothing was sent as me"); return; }
        Call last = mine.getLast();
        Call accepted = mine.stream().filter(call -> call.name().equals(last.name()) && call.decision().is(ACCEPTED)).reduce((a, b) -> b).orElse(null);
        if (state.cut && (accepted == null || accepted == last)) unknown.add("The last call was not made, so nothing shows whether I would be refused there");
        if (accepted == null || state.cut && accepted == last) return;
        String said = accepted.label() + " answered " + accepted.decision().shown();
        if (accepted == last || last.atOnce() > 1 && accepted.atOnce() > 1) proofs.add("I was not refused: " + said);
        else checks.add("The last call was " + (last.decision().is(REFUSED) ? "refused" : "not accepted") + ", but the same call was accepted before: " + said + ". If no such call may be accepted, this breaks the rule");
    }

    private boolean mustBeRefused() { return run.setup.mustRefuse().contains(ScenarioSetup.refusalKey(state.mutation == null ? "" : state.mutation.cell(), state.label)); }

    /** What only a person can judge: a changed flow that still went through. */
    private void change(boolean through) {
        Call call = state.calls.stream().filter(each -> each.mutation() != null).findFirst().orElse(null);
        if (call == null) {
            boolean other = run.scenario.rules().stream().anyMatch(rule -> rule.refuse() == Scenario.Who.OTHER) && state.calls.stream().anyMatch(each -> each.who() == Scenario.Who.OTHER);
            if (through && !other && mustBeRefused()) proofs.add("It was accepted, and you said this must be refused");
            return;
        }
        Mutation mutation = call.mutation();
        FlowStep step = call.steps().stream().filter(each -> each.id().equals(mutation.stepId())).findFirst().orElseThrow();
        if (call.skipped()) { held.add("The step that decides was left out, so nothing went through"); return; }
        if (!call.decision().is(ACCEPTED)) return;
        String went = " went through (" + call.label() + " answered " + call.decision().shown() + ")";
        String text = switch (mutation.change()) {
            case OTHER_PERSON -> { otherAccepted(call); yield null; }
            case SKIP -> "The flow" + went + " although " + step.name() + " was left out";
            case BORROW -> "The flow" + went + " with a value from an earlier run in place of " + step.name();
            case SWAP -> "The flow" + went + " in the wrong order";
            case REPEAT, AGAIN_LATER -> firstNotAccepted(call) || call.copy() == null || !effective(run, call.copy()).is(ACCEPTED) ? null : step.name() + " was accepted twice";
        };
        if (text == null) return;
        if (mustBeRefused()) { proofs.add(text + ". You said this must be refused"); return; }
        boolean harmless = switch (mutation.change()) {
            case SKIP -> !ScenarioPlanner.changesState(step);
            case SWAP -> !mutation.bothChange();
            case REPEAT, AGAIN_LATER -> secondDidNotCount();
            default -> false;
        };
        if (harmless) held.add(text + (mutation.change() == Scenario.Change.SKIP ? "; that step only reads" : mutation.change() == Scenario.Change.SWAP ? "; one of the two steps only reads" : ""));
        else checks.add(text + ". If the server should have refused that, choose “This must be refused”");
    }

    /**
     * Whether the values show that only one of two accepted requests counted: they all ended as in the normal run, and the normal
     * run moves at least one. What an “as in the normal run” rule has to say was said by {@link #againstNormal}.
     */
    private boolean secondDidNotCount() {
        boolean one = false;
        for (var each : measures.entrySet()) {
            Scenario.Rule rule = run.scenario.rules().get(each.getKey()); BigDecimal normal = run.normal.get(each.getKey()), measured = each.getValue();
            if (rule.measure() != Scenario.Measure.CHANGE || normal == null) continue;
            if (!rule.againstNormal() && measured.compareTo(normal) != 0) return false;
            one |= normal.signum() != 0 && measured.signum() != 0;
        }
        return one;
    }

    private void atOnce() {
        List<Call> burst = state.calls.stream().filter(call -> call.atOnce() > 1).toList();
        for (Answer.Meaning meaning : List.of(UNCLEAR, SESSION_LOST)) {
            List<Call> some = burst.stream().filter(call -> call.decision().is(meaning)).toList();
            if (some.isEmpty()) continue;
            unknown.add(some.size() + " of " + burst.size() + " calls at once answered " + some.getFirst().decision().shown() + (meaning == UNCLEAR ? ", which says neither accepted nor refused" : ". " + sessionGone(some.getFirst().who())));
        }
        long accepted = burst.stream().filter(call -> call.decision().is(ACCEPTED)).count(), refused = burst.stream().filter(call -> call.decision().is(REFUSED)).count();
        if (burst.isEmpty()) return;
        String count = accepted + " of " + burst.size() + " calls at once were accepted";
        if (accepted > 1 && proofs.isEmpty()) {
            String values = String.join("; ", moves());
            checks.add(count + (values.isEmpty() ? "" : "; in total, " + values) + ". Safe replies and lost updates look the same here: check what each call really did, e.g. at the receiver");
        } else if (refused > 0 || accepted > 0) (proofs.isEmpty() ? held : state.notes).add(count + (refused > 0 ? ", " + refused + " were refused" : ""));
    }

    private List<String> moves() {
        List<String> out = new ArrayList<>();
        measures.forEach((i, measured) -> { Scenario.Rule rule = run.scenario.rules().get(i); out.add(valueLabel(rule, state.context) + " " + ScenarioRunner.changed(rule, measured)); });
        return List.copyOf(new LinkedHashSet<>(out));
    }

    /** What a rule measures; null when it could not be read, which is then said. */
    private BigDecimal measure(int i, Scenario.Rule rule) {
        boolean end = rule.measure() == Scenario.Measure.END;
        BigDecimal from = sum(rule, before, state.context, end ? new ArrayList<>() : unknown), to = sum(rule, after, state.context, unknown);
        boolean total = rule.value().size() > 1 || !rule.value().getFirst().times().isBlank();
        shown.add(new ScenarioResult.Value(valueLabel(rule, state.context), text(before, rule, state.context) + (total && from != null ? " → " + plain(from) : ""),
                text(after, rule, state.context) + (total && to != null ? " → " + plain(to) : "")));
        if (to == null || !end && from == null) {
            boolean nothingToRead = !state.through() && state.calls.stream().anyMatch(call -> call.decision().is(REFUSED)) && rule.with().values().stream().anyMatch(text -> !renders(text, state.context));
            if (nothingToRead) held.add(valueLabel(rule, state.context) + " was not read, because the refused request created nothing to read");
            else if (unknown.isEmpty() && state.problems.isEmpty()) unknown.add(valueLabel(rule, state.context) + " could not be read");
            return null;
        }
        BigDecimal measured = end ? to : to.subtract(from);
        measures.put(i, measured);
        return measured;
    }

    // --- answers ------------------------------------------------------------------------------------------------------

    /** Step id without the mark of a repeated copy. */
    static String base(String stepId) { return stepId.split(COPY, 2)[0]; }

    private static boolean redirected(StepSent sent) { int status = sent.record().responseStatusCode(); return sent.answer().is(UNCLEAR) && sent.answer().byStatus() && status >= 300 && status <= 399; }

    /** The answer, where a redirect like the one of the normal run counts as accepted: a form that worked sends people on. */
    static Answer effective(RunState run, StepSent sent) {
        if (!redirected(sent)) return sent.answer();
        var mine = run.normalSteps.get(base(sent.record().stepId()));
        return run.inNormal || mine != null && samePlace(mine.redirect(), location(sent)) ? new Answer(ACCEPTED, sent.answer().shown(), "as in the normal run", true) : sent.answer();
    }

    static String location(StepSent sent) {
        int status = sent.record().responseStatusCode();
        return status + " " + dev.nquangit.corestra.http.answer.AnswerRules.location(status, sent.record().receivedResponse());
    }

    /**
     * Whether two redirects ("302 /orders/12/done") say the same: only ids may differ. When in doubt they differ, so that ?paid=0
     * never passes for ?paid=1; that costs a verdict, not a wrong one.
     */
    static boolean samePlace(String a, String b) {
        String[] mine = a.split("(?=[/?&#=])|(?<=[/?&#=])"), theirs = b.split("(?=[/?&#=])|(?<=[/?&#=])");
        if (mine.length != theirs.length) return false;
        for (int i = 0; i < mine.length; i++) {
            if (mine[i].equals(theirs[i])) continue;
            if (i < 2 || !(token(mine[i]) && token(theirs[i])) && !sameId(mine[i - 1], mine[i - 2], mine[i], theirs[i])) return false;
        }
        return true;
    }

    /** A UUID, hex, or 16 characters and more with digits and nothing that could be a word. */
    private static boolean token(String text) {
        return text.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}|(?=.*\\d)[0-9a-fA-F]{16,}")
                || text.matches("(?=.*\\d.*\\d)[A-Za-z0-9_.-]{16,}") && !text.matches(".*([a-z]{5}|[A-Z]{5}|[A-Z][a-z]{4}).*|(.*[_.-])?[A-Za-z]{3,}([_.-].*)?");
    }

    /**
     * Two numbers, or ORD-1042 and ORD-1043, where only an id can stand: in a path after a word that is not a result or a step, in a
     * parameter whose name says id or order; a long number (a time) in any other one. 0 and 1 may mean no and yes.
     */
    private static boolean sameId(String delimiter, String name, String mine, String theirs) {
        String id = "([A-Z]{1,4}[-_]?(?=\\d{3}))?\\d+";
        if (!mine.matches(id) || !theirs.matches(id) || !mine.replaceAll("\\d+$", "").equals(theirs.replaceAll("\\d+$", "")) || mine.matches("0*[01]?") || theirs.matches("0*[01]?")
                || name.matches("(?i).*(stat|code|step|stage|phase|page|err|fail|succe|result|reason|msg|flag|valid|paid|void).*|.*\\b(ok|rc|ret)")) return false;
        return delimiter.equals("/") || delimiter.equals("=") && (name.matches("(?i).*(id|order|invoice|payment|transaction|txn|booking|ticket|ref|number|num|no)") || mine.length() > 8 && theirs.length() > 8);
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
}
