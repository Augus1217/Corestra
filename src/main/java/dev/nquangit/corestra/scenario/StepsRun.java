package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.FlowStepEffective;
import dev.nquangit.corestra.flow.control.StepConditionOperator;
import dev.nquangit.corestra.http.Regexes;
import dev.nquangit.corestra.http.answer.Answer;
import dev.nquangit.corestra.scenario.ScenarioRunner.Call;
import dev.nquangit.corestra.scenario.ScenarioRunner.CallResult;
import dev.nquangit.corestra.scenario.ScenarioRunner.CaseState;
import dev.nquangit.corestra.scenario.ScenarioRunner.StepSent;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * One call of a function that is made of steps ({@link FunctionSteps}). Every request goes through the runner, so limits, sign-in and
 * Stop are the same as for a flow. A value that is missing or unclear ends the call with the reason; it never picks a way by itself.
 */
final class StepsRun {
    /** Ends the steps. {@code at} = the answer that did, or null; {@code missing} = the value nothing gave, or blank. */
    private static final class End extends RuntimeException {
        final StepSent at; final boolean decides; final String missing; /** The way already says it. */ boolean told;
        End(String why) { this(why, null, false, ""); }
        End(String why, StepSent at, boolean decides, String missing) { super(why, null, false, false); this.at = at; this.decides = decides; this.missing = missing; }
    }

    private final ScenarioRunner runner; private final ScenarioPlanner planner; private final CaseState state; private final StepsRun outer;
    private final ProjectFunction function; private final FunctionSteps steps; private final FunctionSteps.Step decider;
    private final Scenario.Who caller; private final boolean blocks, counts, endRefused; private final String path;
    private Map<String, String> values = new LinkedHashMap<>();
    /** Why a result has no value: "order.id" → ": the server answered 200, and this value was not in it". */
    private final Map<String, String> unread = new HashMap<>();
    private final long endsAt; private final int from; /** Requests kept for the clean-up, also that of functions inside. */ private int room; private int kept; private boolean cleaning;
    private String round = "", skipped = ""; /** Calls that were left out in this round, and why. */ private final Map<String, String> leftOut = new HashMap<>();
    /** Which call each result is from, by the name of the step; and what was known at the end of each round of a loop, for the clean-up. */
    private Map<String, Integer> serial = new HashMap<>(); private int serials; private final List<Round> rounds = new ArrayList<>();
    private record Round(Map<String, String> values, Map<String, Integer> serial) { }
    /** What the calls besides the one that decides did. */
    final List<ScenarioRunner.Inner> inside; private final boolean chosen;

    /** Each time the call that decides was made. */
    final List<Call> made = new ArrayList<>();
    /** The refused request that ended the function before the call that decides, or null. */
    StepSent before;
    /** Why it ended early, or blank; {@code byDecider} = because of the answer of the call that decides. */
    String problem = ""; boolean byDecider;
    private int status; private Answer.Meaning last = Answer.Meaning.ACCEPTED;
    /** What it gives back, also when Stop or a limit came in its clean-up; {@code finished} = its steps had all been made by then. */
    private Map<String, String> given = Map.of(); private boolean finished;
    /** Called by a clean-up: when it is cut short, it keeps its own steps that are left, so that nothing is sent twice later. */
    private boolean keepsRest;
    /** Which of the functions made of steps of this case it is: two of them may end one right after the other. */
    private final String id;

    /**
     * @param counts     whether its answer is the one the scenario asks for
     * @param endRefused an ended session is the refusal that is looked for
     * @param outer      the function whose step calls it, or null
     */
    StepsRun(ScenarioRunner runner, CaseState state, ProjectFunction function, Scenario.Who caller, boolean blocks, boolean counts, boolean endRefused, StepsRun outer) {
        id = blocks ? String.valueOf(++state.stepRuns) : ""; this.counts = counts; this.endRefused = endRefused;
        this.runner = runner; this.planner = runner.planner; this.state = state; this.function = function; this.steps = function.steps(); this.caller = caller; this.blocks = blocks; this.outer = outer;
        decider = planner.made().deciding(function); path = outer != null ? outer.path + function.name() + " › " : state.named == null || state.named.isBlank() ? "" : state.named + " › "; from = state.run.requests; endsAt = System.nanoTime() + steps.maxSeconds() * 1_000_000_000L;
        inside = outer == null ? new ArrayList<>() : outer.inside; chosen = outer != null ? outer.chosen : FunctionSteps.flatten(steps.run()).stream().anyMatch(FunctionSteps.Step::decides);
    }

    /** @param args what the function takes, by its own names, with the marks of each value */
    CallResult run(Map<String, String> args) {
        values.putAll(args);
        keep((int) Math.min(steps.maxRequests(), planner.made().cleanUp(steps)));
        int sent = state.answered.size(), at = 0;
        try {
            for (; at < steps.run().size(); at++) { doing = keepsRest ? steps.run().get(at) : null; rest = null; one(steps.run().get(at)); }
            doing = null; here();
        } catch (End end) { problem = end.getMessage(); byDecider = end.decides; if (!end.decides) before = end.at; ended(end.told, "Stopped: " + problem, ENDED); }
        catch (ScenarioRunner.Halt halt) {
            given = outputs(); boolean limit = halt instanceof ScenarioRunner.RequestLimit;
            ended(false, limit ? "Stopped: " + halt.getMessage() : "Stopped", limit ? LIMIT : HALTED);
            boolean untouched = (keepsRest || outer != null && outer.inCleanUp()) && state.answered.size() == sent; // the clean-up that calls it is offered as a whole
            boolean own = keepsRest && at < steps.run().size() && state.answered.size() > sent; List<Job> left = new ArrayList<>();
            if (own) {
                undone(left, new Job(steps.run().get(at), null, "", true), halt);
                if (limit && !halt.complete) state.cleanUp("Clean-up of " + function.name() + ": " + name(steps.run().get(at)) + " was not sent, because " + lower(halt.getMessage()));
                for (FunctionSteps.Step step : steps.run().subList(at + 1, steps.run().size())) left.add(new Job(step, null, "", true));
            }
            doing = null;
            if (!limit || untouched) { release(); cleaning = true; if (!untouched) left.addAll(jobs()); }
            leave(left, new java.util.IdentityHashMap<>(), false);
            if (limit && !untouched) try { end(); } catch (ScenarioRunner.RequestLimit again) { /* told, and kept for the user */ }
            halt.complete = own;
            throw halt;
        }
        doing = null; given = outputs(); finished = true; end();
        return new CallResult(given, problem, "");
    }
    /** What is left of a step that Stop or a limit cut short; nothing when its last request was answered, and it had worked. */
    private void undone(List<Job> left, Job job, ScenarioRunner.Halt halt) {
        if (!halt.problem.isEmpty()) state.cleanUp("Clean-up of " + function.name() + " did not work: " + halt.problem);
        if (rest != null) { if (!rest.each().isEmpty()) left.add(new Job(rest, job.own, job.label, job.shared)); }
        else if (!(halt.complete && halt.problem.isEmpty() && job.step.kind() == FunctionSteps.Kind.CALL)) left.add(job);
        halt.problem = "";
    }
    private Map<String, String> outputs() {
        Map<String, String> outputs = new LinkedHashMap<>();
        function.returns().forEach((name, slot) -> {
            try { outputs.put(name, ScenarioPlanner.render(slot.selector(), values)); }
            catch (IllegalArgumentException missing) { if (problem.isBlank()) unread.put(name, missing(missing)); }
        });
        return outputs;
    }
    /** In a case the clean-up waits until the values were read: they have to show what the case did. */
    private void end() { if (outer == null && blocks && state.later != null) state.later.addFirst(this); else cleanUp(); }

    /** Keeps requests for the clean-up, in the limits of this function, of those around it and of the run. */
    private void keep(int requests) { kept = requests; keepInAll(requests); }
    private void release() { keepInAll(-kept); kept = 0; }
    private void keepInAll(int requests) { state.run.reserved += requests; for (StepsRun each = this; each != null && !each.cleaning; each = each.outer) each.room += requests; }

    /** Notes where it ended, so that “Open in Manual Testing” ends there too. */
    private void ended(boolean told, String text, List<String> how) {
        if (told) return; // the call says it
        if (state.replay == null) state.took(blocks, path + text, mine(how));
        else if (next(how)) state.replay.poll();
    }
    /** In such a case: whether the run did this next. */
    private boolean next(List<String> how) { return state.replay != null && state.replay.peek() != null && state.replay.peek().took().equals(mine(how)); }
    private List<String> mine(List<String> how) { return List.of(how.getFirst(), id); }
    /** In such a case: ends where the run did. */
    private void here() {
        ScenarioResult.Turn next = state.replay == null ? null : state.replay.peek(); if (next == null) return;
        if (next(cleaning ? CLEANING_ENDED : ENDED) || next(NOT_NEEDED)) throw new End(next.text());
        if (next(cleaning ? CLEANING_LIMIT : LIMIT)) throw new ScenarioRunner.RequestLimit("The request limit", next.text());
        stoppedHere();
    }
    private void stoppedHere() { if (next(cleaning ? CLEANING_HALTED : HALTED)) throw new ScenarioRunner.Stopped(); }
    /** Why a result of the function could not be given, or blank. */
    String unread(String result) { return unread.getOrDefault(result, ""); }
    /** Why the call that decides was not made, although nothing went wrong. */
    String skipped() { return skipped.isEmpty() ? "nothing called it" : skipped; }

    /** Whether the call that decides was refused when the case ran, for a case that is only made into a flow. */
    boolean refused;

    /** Makes the clean-up that Stop left out. */
    CallResult finish(ScenarioRunner.CleanUp left) {
        List<Job> jobs = new ArrayList<>();
        for (ScenarioRunner.CleanUp.Part part : left.parts()) { Round own = part.shared() ? null : new Round(part.values(), Map.of()); if (own == null) values.putAll(part.values()); for (FunctionSteps.Step step : part.steps()) jobs.add(new Job(step, own, "", part.shared())); }
        cleanUp(jobs);
        return new CallResult(Map.of(), state.cleanUps.isEmpty() ? "" : state.cleanUps.getFirst(), "");
    }

    // --- the steps ----------------------------------------------------------------------------------------------------

    private void all(List<FunctionSteps.Step> list) { for (FunctionSteps.Step step : list) one(step); }

    private void one(FunctionSteps.Step step) {
        ScenarioRunner.checkStopped(); here();
        if (!step.onlyIf().isEmpty()) {
            Held held = holds(step.onlyIf(), step.any());
            if (!held.yes) {
                if (holdsDecider(step)) skipped = held.text + " was not true";
                StepsPlan.calls(step).forEach(name -> leftOut.put(name, held.text + " was not true"));
                if (step.stop()) throw new End(name(step) + " needs " + held.text + ", and that was not true, so " + function.name() + " stopped there");
                return;
            }
        }
        switch (step.kind()) { case CALL -> call(step); case EACH -> each(step); case REPEAT -> repeat(step); case WAIT -> waiting(step.seconds()); }
    }

    private void each(FunctionSteps.Step step) {
        List<String> items = new ArrayList<>(); String list = step.each().strip(); int all;
        ScenarioResult.Turn known = way();
        if (known != null) { items.addAll(known.took()); all = items.size(); }
        else {
            List<String> names = ScenarioPlanner.names(list); String only = names.size() == 1 && list.startsWith("{{") && list.indexOf("}}") == list.length() - 2 ? names.getFirst() : null;
            if (only != null && !values.containsKey(only)) throw new End("The list of “For each " + step.item() + "” cannot be read: {{" + only + "}} has no value" + why(only), null, false, only);
            String value = only == null ? null : values.get(only); List<String> json = value == null ? null : ScenarioRunner.listed(value);
            if (value != null && json == null && value.stripLeading().startsWith("[")) throw new End("The list of “For each " + step.item() + "” cannot be read: " + only + " starts like a JSON list, but is none");
            List<String> found;
            try { found = json != null ? json : value != null && only.contains(".") ? List.of(value) : ScenarioPlanner.values(value == null ? list : value, values); }
            catch (IllegalArgumentException bad) { throw new End("The list of “For each " + step.item() + "” cannot be read: " + bad.getMessage()); }
            if (json != null || only != null && only.contains(".")) found = found.stream().filter(each -> !each.isBlank()).distinct().toList(); // as a list read for a test
            all = found.size(); items.addAll(found.subList(0, Math.min(all, step.atMost())));
        }
        state.took(blocks, path + "For each " + step.item() + " of " + list + ": " + (all == 0 ? "no value" : String.join(", ", items.stream().limit(10).map(each -> ScenarioRunner.brief(each, 60)).toList()) + (all > 10 ? ", … " + all + " values" : "")), items);
        if (all == 0 && holdsDecider(step)) skipped = list + " has no value in it";
        boolean enough = false; int at = 0; String around = round;
        try {
            for (String item : items) {
                startRound(step);
                ScenarioRunner.put(values, List.of(step.item()), ScenarioPlanner.items(ScenarioPlanner.asReadItem(item), values)); round = around + " #" + ++at;
                all(step.steps());
                if (!step.until().isEmpty() && holds(step.until(), step.untilAny()).yes) { enough = true; break; }
            }
            if (!cleaning || !next(CLEANING_ENDED) && !next(NOT_NEEDED)) here(); // those are about a clean-up step after this one
        } catch (ScenarioRunner.Halt stopped) {
            // shortcut: a round of several steps starts again from its first one; keep the position inside it when somebody needs that
            if (step == doing && at > 0) rest = step.each(String.join(", ", items.subList(stopped.complete && stopped.problem.isEmpty() && step.steps().size() == 1 && step.steps().getFirst().kind() == FunctionSteps.Kind.CALL ? at : at - 1, items.size()).stream().map(ScenarioPlanner::asReadItem).toList()), step.item());
            throw stopped;
        } finally { round = around; ScenarioRunner.clear(values, step.item()); }
        if (!enough && all > items.size()) throw new End((all - items.size()) + " of " + all + " values of " + list + " were not tried: “For each " + step.item() + "” takes at most " + step.atMost());
    }

    private void repeat(FunctionSteps.Step step) {
        String around = round; Held held = null;
        try {
            for (int i = 1; i <= step.atMost(); i++) {
                if (i > 1 && !step.seconds().isEmpty()) waiting(step.seconds());
                startRound(step); round = around + " #" + i; all(step.steps());
                if ((held = holds(step.until(), step.untilAny())).yes) return;
            }
        } finally { round = around; }
        throw new End("After " + step.atMost() + (step.atMost() == 1 ? " round " : " rounds ") + held.text + " was still not true. Allow more rounds, or a longer wait between them");
    }

    /** What the steps of a loop gave is gone in its next round: nothing may work on the object of the round before by mistake. Only the clean-up still knows it. */
    private void startRound(FunctionSteps.Step loop) {
        List<String> names = StepsPlan.calls(loop);
        if (!cleaning && !steps.always().isEmpty() && names.stream().anyMatch(serial::containsKey)) rounds.add(new Round(new LinkedHashMap<>(values), new HashMap<>(serial)));
        for (String name : names) { forget(name); serial.remove(name); }
    }

    /** In a case that is only made into a flow: which way it went when it ran. Null = it runs now. */
    private ScenarioResult.Turn way() {
        if (state.replay == null) return null;
        here(); ScenarioResult.Turn turn = state.replay.poll(); if (turn == null) throw new End("the run ended here");
        return turn;
    }

    private void waiting(String text) {
        String read; BigDecimal seconds;
        try { read = ScenarioPlanner.render(text, values); } catch (IllegalArgumentException missing) { throw missed("How long to wait is not known: ", missing); }
        if (state.replay != null) { stoppedHere(); return; }
        seconds = ScenarioRunner.decimal(read);
        if (seconds == null || seconds.signum() < 0 || seconds.compareTo(BigDecimal.valueOf(FunctionSteps.MOST_SECONDS)) > 0) throw new End("“" + ScenarioRunner.brief(read, 60) + "” is no time to wait: write seconds, from 0 to " + FunctionSteps.MOST_SECONDS);
        long millis = seconds.movePointRight(3).longValue();
        if (!cleaning) for (StepsRun each = this; each != null; each = each.outer)
            if (!each.cleaning && System.nanoTime() + millis * 1_000_000 > each.endsAt) throw new End("Waiting " + seconds.toPlainString() + " s more would take longer than the " + each.steps.maxSeconds() + " s " + each.function.name() + " may take");
        if (millis > 0) state.waiting(seconds.toPlainString());
        ScenarioRunner.pause(millis);
    }

    private void call(FunctionSteps.Step step) {
        ProjectFunction called = planner.projectFunction(step.call()).orElse(null);
        if (called == null) throw new End(name(step) + " cannot be called: its function was deleted");
        int depth = 1;
        for (StepsRun each = this; each != null; each = each.outer, depth++) if (each.function.id().equals(called.id())) throw new End(called.name() + " calls itself, so nothing was sent");
        if (called.ofSteps() && depth > FunctionSteps.MAX_DEPTH) throw new End("Functions may call each other only " + FunctionSteps.MAX_DEPTH + " deep");
        here(); if (state.replay != null && state.replay.peek() == null) throw new End("the run ended here");
        forget(step.name());
        Map<String, String> args = new LinkedHashMap<>();
        step.with().forEach((name, text) -> {
            try { ScenarioRunner.argument(args, name, text, values, state); }
            catch (IllegalArgumentException missing) { throw missed(name(step) + " was not called: ", missing); }
        });
        Scenario.Who who = step.as().isBlank() ? caller : state.run.fixed(step.as());
        int answered = state.answered.size(), expected = state.blockExpected.size(); boolean decides = step == decider && !cleaning;
        String named = state.named, why; Answer.Meaning meaning; StepSent at; CallResult result; Map<String, String> bad = new HashMap<>(); List<Call> mine = List.of();
        mayStill(called.ofSteps() ? 1 + planner.made().cleanUp(called.steps()) : planner.made().sends(called, any -> true));
        boolean counted = decides && counts; ScenarioRunner.Halt halted = null; String answer = step.name() + "." + FunctionSteps.ANSWER;
        serial.put(step.name(), ++serials); values.put(answer, words(Answer.Meaning.NO_ANSWER)); // until it is known
        state.named = path + (cleaning ? "clean-up › " : "") + step.name() + round;
        try {
            if (called.ofSteps()) {
                StepsRun inside = new StepsRun(runner, state, called, who, blocks, counted, endRefused, this);
                inside.keepsRest = (cleaning || keepsRest) && doing != null && (doing == step || doing.kind() == FunctionSteps.Kind.EACH && doing.steps().size() == 1 && doing.steps().getFirst() == step);
                try { result = inside.run(args); }
                catch (ScenarioRunner.Halt halt) {
                    if (state.answered.size() == answered) { notSent(step.name()); throw halt; }
                    halted = halt; result = new CallResult(inside.given, "", "");
                } why = inside.problem;
                if (decides) { mine = inside.made; refused |= inside.refused; }
                if (decides && mine.isEmpty() && why.isBlank()) skipped = inside.skipped();
                Call counts = inside.made.isEmpty() ? null : inside.made.getLast();
                at = inside.before != null ? inside.before : counts == null ? null : counts.at();
                meaning = halted != null && !inside.finished && counts == null ? Answer.Meaning.NO_ANSWER : inside.before != null ? inside.before.answer().meaning() : !why.isBlank() && !inside.byDecider ? Answer.Meaning.NOT_SENT : counts == null ? inside.last : counts.decision().meaning();
                called.returns().keySet().forEach(name -> { if (!inside.unread(name).isEmpty()) bad.put(name, ": " + inside.unread(name)); });
            } else {
                state.endRefused = counted && endRefused;
                try { result = runner.callFunction(state, new Scenario.Fn(called.name(), List.copyOf(called.params().keySet()), List.copyOf(called.returns().keySet()), ""), called, new ScenarioSetup.Passed(called.id(), Map.of()), args, who, null, blocks); }
                catch (ScenarioRunner.Halt halt) {
                    if (state.answered.size() == answered) notSent(step.name());
                    if (state.answered.size() == answered || halt.outputs == null) throw halt;
                    halted = halt; result = new CallResult(halt.outputs, "", "");
                } catch (RuntimeException failed) { throw new End(name(step) + " ended with an error of Corestra: " + ScenarioRunner.shortMessage(failed)); }
                List<StepSent> sent = List.copyOf(state.answered.subList(answered, state.answered.size()));
                FlowDefinition flow = planner.flow(called).orElseThrow(); List<FlowStep> own = FlowStepEffective.materialize(flow).steps().stream().filter(FlowStep::enabled).toList();
                Call call = ScenarioRunner.decide(state.run, function.name() + " → " + step.name() + step.with().keySet().stream().collect(Collectors.toMap(name -> name, args::get, (a, b) -> a, LinkedHashMap::new)), who, own, ScenarioRunner.target(own, flow, called, planner), null, sent).of(null, args, result.outputs());
                if (blocks) ScenarioRunner.sentAgain(state, call);
                why = runner.tryProblem(state, flow, called, result.problem(), sent); if (why.isEmpty() && !result.ended().isEmpty() && !call.decided()) why = result.ended(); at = call.at(); meaning = call.decision().meaning();
                if (decides) mine = List.of(call);
                if (!counted && blocks) inside.add(new ScenarioRunner.Inner(call, function.id() + " " + step.name(), chosen, inCleanUp()));
                for (String name : called.returns().keySet()) bad.put(name, result.outputs().containsKey(name) ? runner.unread(state, called, new ScenarioSetup.Passed(called.id(), Map.of()), name, sent) : why.isBlank() ? ": the server answered " + state.lastAnswer.shown() + ", and this value was not in it" : ": " + why);
            }
        } finally { state.named = named; state.endRefused = false; }
        status = at == null ? 0 : at.record().responseStatusCode();
        ScenarioResult.Turn known = state.replay == null ? null : way();
        if (known != null && known.took().size() == 3) { // what the server had said, not what the stand-in says
            for (Answer.Meaning each : Answer.Meaning.values()) if (words(each).equals(known.took().getFirst())) meaning = each;
            status = Integer.parseInt(known.took().get(1)); why = known.took().getLast().isEmpty() ? "" : known.text();
        }
        made.addAll(mine); last = meaning; refused |= decides && !called.ofSteps() && meaning == Answer.Meaning.REFUSED;
        values.put(step.name() + "." + FunctionSteps.ANSWER, words(meaning)); values.put(step.name() + "." + FunctionSteps.STATUS, String.valueOf(status));
        Map<String, String> outputs = result.outputs();
        called.returns().keySet().forEach(name -> {
            String value = outputs.get(name), key = step.name() + "." + name;
            if (value != null && (state.replay != null || bad.getOrDefault(name, "").isEmpty())) { values.put(key, value); Boolean dots = state.run.dotsOf(new ScenarioRunner.ValueKey(called.name(), Map.copyOf(args), who, name)); if (dots != null) values.put(Calculation.DOTS + key, dots.toString()); }
            else unread.put(key, bad.getOrDefault(name, ""));
        });
        boolean goOn = !why.isBlank() && step.goOn() && (meaning == Answer.Meaning.REFUSED || meaning == Answer.Meaning.UNCLEAR);
        state.took(blocks, path + (cleaning ? "Clean-up: " : "") + name(step) + round + (who == caller ? "" : " as " + state.run.name(state.run.setup.person(who))) + ": " + words(meaning) + (at == null || status == 0 || meaning == Answer.Meaning.NOT_SENT ? "" : " (" + at.answer().shown() + ")") + (goOn ? ", went on" : ""), List.of(words(meaning), String.valueOf(status), why.isBlank() ? "" : "problem"));
        if (halted != null) {
            if (halted instanceof ScenarioRunner.Stopped && halted.complete && !why.isBlank() && !goOn) halted.problem = function.name() + " stopped at " + name(step) + ": " + why;
            throw halted;
        }
        stoppedHere();
        if (why.isBlank()) return;
        if (goOn) { while (state.blockExpected.size() > expected) state.blockExpected.removeLast(); return; }
        End end = new End(decides && mine.stream().anyMatch(call -> call.decided()) ? why : function.name() + " stopped at " + name(step) + ": " + why, at != null && meaning == Answer.Meaning.REFUSED ? at : null, decides, "");
        end.told = true; throw end;
    }
    private void notSent(String name) { values.remove(name + "." + FunctionSteps.ANSWER); serial.remove(name); }
    boolean cleansUp() { return !steps.always().isEmpty(); }
    private boolean inCleanUp() { for (StepsRun each = this; each != null; each = each.outer) if (each.cleaning) return true; return false; }

    /** Whether the limits of this function, and of those around it, leave room for so many more requests. */
    private void mayStill(long requests) {
        for (StepsRun each = this; each != null; each = each.outer) {
            if (each.cleaning) return;
            if (state.run.requests - each.from + requests > each.steps.maxRequests() - each.room) throw new End("The most requests " + each.function.name() + " may send, " + each.steps.maxRequests() + (each.room > 0 ? " with its clean-up" : "") + ", was reached");
            if (state.replay == null && System.nanoTime() > each.endsAt) throw new End(each.function.name() + " took longer than the " + each.steps.maxSeconds() + " s it may take");
        }
    }

    // --- clean-up -----------------------------------------------------------------------------------------------------

    /** Every step is tried, whatever becomes of the one before it. What goes wrong is told, and changes nothing about the answer of the function. */
    void cleanUp() { cleanUp(jobs()); }

    /**
     * One step of the clean-up for one object.
     *
     * @param own    what was known in the round that made the object; null = what is known now
     * @param label  " #2" when the step is made for several objects
     * @param shared what it gives is for all the others
     */
    private record Job(FunctionSteps.Step step, Round own, String label, boolean shared) { }

    /** A step that uses what a loop made is made for every round of it, the last one first; steps that follow each other stay together for one object. */
    private List<Job> jobs() {
        List<Job> jobs = new ArrayList<>(); List<StepsPlan.CleanUp> all = planner.made().cleanUps(steps); Round now = new Round(new LinkedHashMap<>(values), serial);
        List<Round> made = new ArrayList<>(List.of(now)); made.addAll(rounds.reversed());
        for (int i = 0; i < all.size(); ) {
            if (all.get(i).of().isEmpty()) { jobs.add(new Job(all.get(i++).step(), null, "", true)); continue; }
            int end = i; while (end < all.size() && !all.get(end).of().isEmpty()) end++;
            List<StepsPlan.CleanUp> group = all.subList(i, end); i = end;
            int first = jobs.size(); if (rounds.isEmpty()) group.forEach(each -> jobs.add(new Job(each.step(), now, "", false))); else jobs(made, group, jobs);
            for (StepsPlan.CleanUp each : group) if (jobs.subList(first, jobs.size()).stream().filter(job -> job.step == each.step()).count() > 1)
                for (int k = first, n = 0; k < jobs.size(); k++) if (jobs.get(k).step == each.step()) jobs.set(k, new Job(each.step(), jobs.get(k).own, " #" + ++n, false));
        }
        return jobs;
    }

    /** What the steps are made for in these rounds, the last first: what was made inside another thing goes before or after it, as the steps are written. */
    private static void jobs(List<Round> rounds, List<StepsPlan.CleanUp> group, List<Job> jobs) {
        StepsPlan.CleanUp widest = null; int least = Integer.MAX_VALUE;
        for (int i = 0; i < group.size(); i++) {
            StepsPlan.CleanUp each = group.get(i); int runs = 1;
            for (int k = 1; k < rounds.size(); k++) if (!objects(rounds.get(k), each).equals(objects(rounds.get(k - 1), each))) runs++;
            if (runs == 1) { // one thing in all of these rounds: the steps before it are made for every round first
                if (i > 0) jobs(rounds, group.subList(0, i), jobs);
                if (objects(rounds.getFirst(), each).stream().anyMatch(id -> id != 0)) jobs.add(new Job(each.step(), rounds.getFirst(), "", false));
                if (i + 1 < group.size()) jobs(rounds, group.subList(i + 1, group.size()), jobs);
                return;
            }
            if (runs < least) { least = runs; widest = each; }
        }
        for (int from = 0, to; from < rounds.size(); from = to) {
            for (to = from + 1; to < rounds.size() && objects(rounds.get(to), widest).equals(objects(rounds.get(from), widest)); ) to++;
            jobs(rounds.subList(from, to), group, jobs);
        }
    }
    private static List<Integer> objects(Round round, StepsPlan.CleanUp step) { return step.of().stream().map(name -> round.serial.getOrDefault(name, 0)).toList(); }

    /** The step of the clean-up that runs, and what is left of it when Stop comes in its loop. */
    private FunctionSteps.Step doing, rest;
    /** They are stored with the run. */
    private static final int MOST_LEFT = 200;
    private void cleanUp(List<Job> jobs) {
        release(); cleaning = true; ScenarioRunner.RequestLimit over = null; Map<String, String> now = values; Map<Round, Map<String, String>> own = new java.util.IdentityHashMap<>(); List<Job> open = new ArrayList<>();
        List<String> shared = jobs.stream().filter(Job::shared).flatMap(job -> StepsPlan.calls(job.step).stream()).toList();
        for (int i = 0; i < jobs.size(); i++) {
            Job job = jobs.get(i); FunctionSteps.Step step = job.step;
            if (next(NOT_NEEDED)) { state.replay.poll(); continue; }
            values = job.own == null ? now : own.computeIfAbsent(job.own, round -> new LinkedHashMap<>(round.values));
            if (job.own != null) now.forEach((key, value) -> { int dot = key.lastIndexOf('.'); if (dot > 0 && shared.contains(key.substring(0, dot).replaceFirst("^[^A-Za-z_]+", ""))) values.put(key, value); });
            round = job.label; rest = null; doing = step;
            try { one(step); }
            catch (End end) {
                if (!end.told && next(NOT_NEEDED)) { state.replay.poll(); continue; }
                if (notNeeded(end)) { state.took(blocks, path + "Clean-up: " + name(step) + round + " was not needed, because {{" + end.missing + "}} has no value", mine(NOT_NEEDED)); continue; }
                ended(end.told, "Clean-up: " + end.getMessage(), CLEANING_ENDED); open.add(job);
                state.cleanUp("Clean-up of " + function.name() + " did not work: " + end.getMessage());
            } catch (ScenarioRunner.RequestLimit limit) { over = limit; undone(open, job, limit); ended(false, "Clean-up: " + limit.getMessage(), CLEANING_LIMIT); if (!limit.complete) state.cleanUp("Clean-up of " + function.name() + ": " + name(step) + round + " was not sent, because " + lower(limit.getMessage())); }
            catch (ScenarioRunner.Stopped stopped) {
                ended(false, "Clean-up: stopped", CLEANING_HALTED); undone(open, job, stopped);
                open.addAll(jobs.subList(i + 1, jobs.size())); values = now; leave(open, own, false); stopped.complete = true; throw stopped;
            } finally { round = ""; doing = null; }
        }
        values = now; leave(open, own, true);
        if (over != null) { over.complete = true; throw over; }
    }

    /** The call that would have given the value was refused or never made, so there is nothing to put back. Without an answer nobody knows that. */
    private boolean notNeeded(End end) {
        int dot = end.missing.lastIndexOf('.'); if (dot <= 0) return false;
        String call = end.missing.substring(0, dot), answer = values.get(call + "." + FunctionSteps.ANSWER);
        return steps.always().stream().noneMatch(step -> StepsPlan.calls(step).contains(call)) && (answer == null || answer.equals(words(Answer.Meaning.REFUSED)) || answer.equals(words(Answer.Meaning.NOT_SENT)));
    }

    /** Nothing is sent any more: what is to clean up is kept for the user. */
    void leave() { release(); cleaning = true; leave(jobs(), new java.util.IdentityHashMap<>(), false); }
    private void leave(List<Job> jobs, Map<Round, Map<String, String>> own, boolean cleaned) {
        if (state.replay != null) return;
        List<String> missing = new ArrayList<>(); List<ScenarioRunner.CleanUp.Part> parts = new ArrayList<>(); List<FunctionSteps.Step> steps = new ArrayList<>();
        for (int i = 0; i < jobs.size(); i++) {
            Job job = jobs.get(i); Map<String, String> known = job.own == null ? values : own.getOrDefault(job.own, job.own.values), args = new LinkedHashMap<>(); boolean told = job.step.kind() != FunctionSteps.Kind.WAIT;
            try { for (var each : job.step.with().entrySet()) args.put(each.getKey(), ScenarioPlanner.render(each.getValue(), known)); } catch (IllegalArgumentException nothing) { told = false; if (!cleaned) unanswered(job, nothing, known); }
            if (told) missing.add(name(job.step) + given(args));
            steps.add(job.step);
            if (i + 1 == jobs.size() || jobs.get(i + 1).own != job.own || jobs.get(i + 1).shared != job.shared) { parts.add(new ScenarioRunner.CleanUp.Part(steps, known, job.shared)); steps = new ArrayList<>(); }
        }
        if (missing.isEmpty()) return;
        if (state.run.cleanUpLeft.size() >= MOST_LEFT) { state.cleanUp("Only the first " + MOST_LEFT + " clean-ups that are left can be made later. Not kept: " + function.name() + ", " + String.join(", ", missing)); return; }
        state.run.cleanUpLeft.add(new ScenarioRunner.CleanUp(function.id(), function.name(), parts, state.run.setup.person(caller), String.join(", ", missing)));
    }
    /** Says that nobody knows whether there is something to clean up, because the call that would have made it got no answer. */
    private void unanswered(Job job, IllegalArgumentException missing, Map<String, String> known) {
        String name = ScenarioPlanner.names(missing.getMessage()).stream().findFirst().orElse(""); int dot = name.lastIndexOf('.');
        if (dot > 0 && words(Answer.Meaning.NO_ANSWER).equals(known.get(name.substring(0, dot) + "." + FunctionSteps.ANSWER)))
            state.cleanUp(name.substring(0, dot) + " of " + function.name() + " got no answer, so nobody knows whether it was carried out; " + name(job.step) + " has no {{" + name + "}} to clean it up with");
    }
    /** " (id = 5, amount = 10)", or blank. */
    static String given(Map<String, String> args) {
        String all = args.entrySet().stream().filter(each -> !each.getKey().startsWith(ScenarioRunner.QUOTED)).map(each -> each.getKey() + " = " + ScenarioRunner.brief(each.getValue(), 60)).collect(Collectors.joining(", "));
        return all.isEmpty() ? "" : " (" + all + ")";
    }

    // --- conditions ---------------------------------------------------------------------------------------------------

    private record Held(boolean yes, String text) { }

    /** Whether the conditions hold. Ends the function when that hangs on a value nobody knows: no way would be right then. */
    private Held holds(List<FunctionSteps.Test> tests, boolean any) {
        ScenarioResult.Turn known = way();
        if (known != null) return new Held(known.took().equals(YES), known.text());
        List<String> texts = new ArrayList<>(); End unknown = null; Boolean all = !any;
        for (FunctionSteps.Test test : tests) {
            String[] text = {""}; Boolean yes;
            try { yes = holds(test, text); } catch (End cannot) { yes = null; unknown = unknown == null ? cannot : unknown; }
            texts.add(text[0]);
            if (yes != null && yes == any) { all = any; unknown = null; texts = new ArrayList<>(List.of(text[0])); break; } // one yes, or one no, settles it
        }
        if (unknown != null) throw unknown;
        String said = String.join(any ? " or " : " and ", texts);
        state.took(blocks, path + "If " + said + round + (all ? ": yes" : ": no"), all ? YES : NO);
        return new Held(all, said);
    }
    private static final List<String> YES = List.of("yes"), NO = List.of("no"), NOT_NEEDED = List.of("not needed"), ENDED = List.of("ended"), LIMIT = List.of("limit"), CLEANING_ENDED = List.of("clean-up ended"), CLEANING_LIMIT = List.of("clean-up limit"), HALTED = List.of("halted"), CLEANING_HALTED = List.of("clean-up halted");

    /** @param text gets the condition with the value that was compared: "order.status (PENDING) = PAID" */
    private Boolean holds(FunctionSteps.Test test, String[] text) {
        String value = null, than = test.than();
        IllegalArgumentException missing = null;
        try { value = ScenarioPlanner.render(test.value(), values); } catch (IllegalArgumentException none) { missing = none; }
        text[0] = says(test, value);
        if (test.is() == StepConditionOperator.EXISTS) return value != null;
        if (test.is() == StepConditionOperator.NOT_EXISTS) return value == null;
        String cannot = "Nobody can tell whether " + says(test, null) + ": ";
        if (value == null) throw missed(cannot, missing);
        try { if (test.is() != StepConditionOperator.IN) than = ScenarioPlanner.render(than, values); } catch (IllegalArgumentException none) { throw missed(cannot, none); }
        String mine = value.strip(), other = than.strip();
        return switch (test.is()) {
            case EQUALS -> same(mine, other);
            case NOT_EQUALS -> !same(mine, other);
            case CONTAINS -> mine.toLowerCase(java.util.Locale.ROOT).contains(other.toLowerCase(java.util.Locale.ROOT));
            case NOT_CONTAINS -> !mine.toLowerCase(java.util.Locale.ROOT).contains(other.toLowerCase(java.util.Locale.ROOT));
            case MATCHES_REGEX -> {
                try { yield Regexes.compile(other, 0).matcher(Regexes.bounded(value)).find(); }
                catch (java.util.regex.PatternSyntaxException | Regexes.Timeout bad) { throw new End(cannot + "the pattern “" + other + "” cannot be used: " + bad.getMessage()); }
            }
            case IN -> {
                List<String> list;
                try { list = ScenarioPlanner.values(than, values); } catch (IllegalArgumentException none) { throw missed(cannot, none); }
                yield list.stream().anyMatch(each -> same(mine, each.strip()));
            }
            case NUMERIC_GT, NUMERIC_GTE, NUMERIC_LT, NUMERIC_LTE -> {
                int order = number(test.value(), mine, cannot).compareTo(number(test.than(), other, cannot));
                yield switch (test.is()) { case NUMERIC_GT -> order > 0; case NUMERIC_GTE -> order >= 0; case NUMERIC_LT -> order < 0; default -> order <= 0; };
            }
            case EXISTS, NOT_EXISTS -> throw new IllegalStateException();
        };
    }
    /** As a rule of a scenario compares: 1.0 is 1, and Paid is PAID. */
    private static boolean same(String a, String b) {
        if (a.equalsIgnoreCase(b)) return true;
        return a.matches(PLAIN) && b.matches(PLAIN) && new BigDecimal(a).compareTo(new BigDecimal(b)) == 0;
    }
    private static final String PLAIN = "-?(?:0|[1-9]\\d{0,29})(\\.\\d{1,30})?";
    private BigDecimal number(String text, String value, String cannot) {
        List<String> names = ScenarioPlanner.names(text); String dots = names.size() == 1 ? values.get(Calculation.DOTS + names.getFirst()) : Calculation.is(text) || names.isEmpty() ? "false" : null;
        BigDecimal number = ScenarioRunner.number(value, dots == null ? null : Boolean.valueOf(dots));
        if (number == null) throw new End(cannot + "“" + ScenarioRunner.brief(value, 60) + "” is not clearly one number");
        return number;
    }

    private static final Map<StepConditionOperator, String> SIGNS = Map.of(StepConditionOperator.EQUALS, "=", StepConditionOperator.NOT_EQUALS, "≠", StepConditionOperator.CONTAINS, "contains", StepConditionOperator.NOT_CONTAINS, "does not contain",
            StepConditionOperator.IN, "is one of", StepConditionOperator.NUMERIC_GT, ">", StepConditionOperator.NUMERIC_GTE, "≥", StepConditionOperator.NUMERIC_LT, "<", StepConditionOperator.NUMERIC_LTE, "≤", StepConditionOperator.MATCHES_REGEX, "matches");
    /** A condition in words: "order.status = PAID"; with the value it was compared with behind its name. */
    static String says(FunctionSteps.Test test, String value) {
        String what = test.value().strip().replaceAll("\\{\\{\\s*([^{}]+?)\\s*}}", "$1"), than = test.than().strip().replaceAll("\\{\\{\\s*([^{}]+?)\\s*}}", "$1");
        String shown = (what.isEmpty() ? "…" : what) + (value == null || value.equals(what) || !test.is().needsValue() ? "" : " (" + (value.isEmpty() ? "empty" : ScenarioRunner.brief(value, 60)) + ")");
        return test.is() == StepConditionOperator.EXISTS ? shown + " has a value" : test.is() == StepConditionOperator.NOT_EXISTS ? shown + " has no value" : shown + " " + SIGNS.get(test.is()) + " " + (than.isEmpty() ? "“”" : than);
    }

    // --- small things -------------------------------------------------------------------------------------------------

    private boolean holdsDecider(FunctionSteps.Step step) { return !cleaning && FunctionSteps.flatten(List.of(step)).stream().anyMatch(each -> each == decider); }
    private static String name(FunctionSteps.Step step) { return StepsPlan.name(step); }
    /** Without a result of its own, what comes after a call must not work on the one of the round before. */
    private void forget(String name) {
        values.keySet().removeIf(key -> key.startsWith(name + ".") || key.startsWith(Calculation.DOTS + name + ".")); unread.keySet().removeIf(key -> key.startsWith(name + ".")); leftOut.remove(name);
    }
    private End missed(String what, IllegalArgumentException missing) {
        String name = ScenarioPlanner.names(missing.getMessage()).stream().findFirst().orElse("");
        return new End(what + missing(missing), null, false, missing instanceof Calculation.Bad ? "" : name);
    }
    private String missing(IllegalArgumentException missing) {
        String name = ScenarioPlanner.names(missing.getMessage()).stream().findFirst().orElse("");
        return missing.getMessage() + (missing instanceof Calculation.Bad || name.isEmpty() ? "" : why(name));
    }
    private String why(String key) {
        String why = unread.get(key); int dot = key.lastIndexOf('.'); String left = dot > 0 ? leftOut.get(key.substring(0, dot)) : null;
        return why != null ? why : left != null ? ": " + key.substring(0, dot) + " was left out, because " + left : dot > 0 && !values.containsKey(key.substring(0, dot) + "." + FunctionSteps.ANSWER) ? ": " + key.substring(0, dot) + " was not called" : "";
    }
    static String words(Answer.Meaning meaning) { return switch (meaning) { case ACCEPTED -> "accepted"; case REFUSED -> "refused"; case UNCLEAR -> "unclear"; case SESSION_LOST -> "session lost"; case NO_ANSWER -> "no answer"; case NOT_SENT -> "not sent"; }; }
    private static String lower(String text) { return text.isEmpty() ? text : Character.toLowerCase(text.charAt(0)) + text.substring(1); }
}
