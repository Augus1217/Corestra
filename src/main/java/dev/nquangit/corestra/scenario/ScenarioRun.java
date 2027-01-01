package dev.nquangit.corestra.scenario;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The last run of one scenario in this project.
 *
 * @param at     when it ended, epoch milliseconds
 * @param before what was last known of each case before this run, by case label; empty after the first run
 * @param used   {@link #settings} it ran with; blank = not known
 * @param lists  what each list read from a function gave ({@link LiveList#text()} → its values)
 * @param listsBefore what they gave the time before; null = this was the first time
 */
public record ScenarioRun(long at, ScenarioRunner.Summary summary, List<ScenarioResult> rows, Map<String, ScenarioResult.Verdict> before, String used,
                          @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY) Map<String, List<String>> lists,
                          @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Lists listsBefore) {
    /** The lists of the run that ended {@code at}. */
    public record Lists(long at, Map<String, List<String>> lists) {
        public Lists { lists = lists == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(lists)); }
    }
    public ScenarioRun(long at, ScenarioRunner.Summary summary, List<ScenarioResult> rows, Map<String, ScenarioResult.Verdict> before) { this(at, summary, rows, before, "", Map.of()); }
    public ScenarioRun(long at, ScenarioRunner.Summary summary, List<ScenarioResult> rows, Map<String, ScenarioResult.Verdict> before, String used) { this(at, summary, rows, before, used, Map.of()); }
    public ScenarioRun(long at, ScenarioRunner.Summary summary, List<ScenarioResult> rows, Map<String, ScenarioResult.Verdict> before, String used, Map<String, List<String>> lists) { this(at, summary, rows, before, used, lists, null); }

    /** The lists the next run is compared with. */
    public Lists lastLists() { return lists.isEmpty() ? listsBefore : new Lists(at, lists); }

    /** What a result is about: whose sessions, which values, and which places of which flows. Limits and switched off changes only decide how much was tried; “must be refused” is about one case, and offers to run it again. */
    public static String settings(Scenario scenario, ScenarioSetup setup, java.util.function.Function<String, java.util.Optional<ProjectFunction>> functions) {
        Scenario asked = ScenarioPlanner.asked(scenario, setup);
        List<String> parts = new ArrayList<>(List.of(setup.me(), ScenarioPlanner.usesOther(asked) ? setup.other() : ""));
        for (Scenario.Who who : ScenarioPlanner.people(asked)) if (who.named()) parts.add(who + "=" + setup.person(who));
        for (Scenario.Input input : scenario.inputs()) parts.add(input.name() + "=" + setup.inputs().getOrDefault(input.name(), input.value()));
        for (Scenario.Fn fn : scenario.functions()) {
            ScenarioSetup.Passed passed = setup.functions().get(fn.name());
            ProjectFunction function = passed == null ? null : functions.apply(passed.functionId()).orElse(null);
            parts.add(fn.name() + "=" + (function == null ? "" : flow(function, functions, 0) + (function.decides().isEmpty() ? "" : " decides " + function.decides()) // only its places: a shared function may have more, for other tests
                    + fn.params().stream().map(param -> function.params().get(passed.name(param))).toList() + fn.returns().stream().map(result -> function.returns().get(passed.name(result))).toList()));
        }
        parts.add(setup.before().isBlank() ? "" : functions.apply(setup.before()).map(function -> flow(function, functions, 0)).orElse(""));
        return String.join("\n", parts);
    }
    /** Which flow it is; of a function made of steps, its steps and what they call. */
    private static String flow(ProjectFunction function, java.util.function.Function<String, java.util.Optional<ProjectFunction>> functions, int deep) {
        if (!function.ofSteps()) return function.flowId() + part(function);
        StringBuilder out = new StringBuilder(function.steps().toString());
        if (deep <= FunctionSteps.MAX_DEPTH) for (FunctionSteps.Step step : function.steps().all()) if (step.kind() == FunctionSteps.Kind.CALL)
            functions.apply(step.call()).ifPresent(called -> out.append(' ').append(flow(called, functions, deep + 1)).append(called.params()).append(called.returns()).append(called.decides()));
        return out.toString();
    }
    private static String part(ProjectFunction function) { return function.whole() ? "" : " steps " + function.from() + "–" + function.to(); }

    /** Starts the label of a case that was run once more by hand. */
    public static final String AGAIN = "Again: ";
    /** Characters of requests and responses stored with the project per scenario; findings come first. */
    static final int STORED_TEXT = 1_000_000;
    /** Requests listed (without their text) for the cases that were OK. */
    static final int STORED_OK_REQUESTS = 5_000;

    public ScenarioRun {
        rows = rows == null ? List.of() : List.copyOf(rows);
        before = before == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(before));
        used = used == null ? "" : used;
        lists = lists == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(lists));
        summary = summary == null ? new ScenarioRunner.Summary(ScenarioRunner.End.STOPPED, rows.size(), 0, "") : summary;
    }

    /** The name of the case, also for a row that was run again. */
    public static String label(ScenarioResult row) { return row.label().startsWith(AGAIN) ? row.label().substring(AGAIN.length()) : row.label(); }

    private static final String EARLIER = "Not reached in the last run; this is from ", UNFINISHED = "Not finished in the last run; this is from ";

    /**
     * This run, which did not finish, with the rows of {@code earlier} for the cases it did not reach, or did not finish while
     * the earlier one gave them a verdict: stopping a run must not lose what an earlier one found.
     *
     * @param when how to name the time of the earlier run
     */
    public ScenarioRun over(ScenarioRun earlier, String when) {
        java.util.Map<String, Boolean> reached = rows.stream().collect(java.util.stream.Collectors.toMap(ScenarioRun::label, row -> !partial(row), Boolean::logicalOr));
        List<ScenarioResult> all = new ArrayList<>(rows);
        int number = rows.stream().mapToInt(ScenarioResult::number).max().orElse(0);
        for (ScenarioResult row : earlier.rows) {
            Boolean finished = reached.get(label(row));
            if (finished != null && (finished || row.verdict() == ScenarioResult.Verdict.NO_ANSWER)) continue;
            List<String> reasons = new ArrayList<>(row.reasons());
            if (!earlier(row)) reasons.add((finished == null ? EARLIER : UNFINISHED) + when);
            all.add(row.judged(row.verdict(), reasons).named(++number, row.label()));
        }
        return new ScenarioRun(at, summary, all, before, used, lists, listsBefore);
    }

    /** The same run, judged by an older scenario: that is said by {@code why}, so its settings are not compared any more. */
    public ScenarioRun doubted(String why) {
        if (summary.warnings().contains(why)) return this;
        List<String> warnings = new ArrayList<>(summary.warnings()); warnings.add(why);
        return new ScenarioRun(at, new ScenarioRunner.Summary(summary.end(), summary.cases(), summary.requests(), summary.note(), warnings), rows, before, "", lists, listsBefore);
    }

    /** Whether the row comes from a run before the last one. */
    public static boolean earlier(ScenarioResult row) { return !row.reasons().isEmpty() && (row.reasons().getLast().startsWith(EARLIER) || row.reasons().getLast().startsWith(UNFINISHED)); }

    private static boolean partial(ScenarioResult row) { return !row.reasons().isEmpty() && row.reasons().getFirst().contains(ScenarioRunner.MIDDLE); }

    /** The run as the user judges it, for showing and counting; what is stored and compared later stays as the run gave it. */
    public ScenarioRun judgedBy(List<Allowed> allowed) { 
        if (allowed.isEmpty()) return this;
        Map<String, List<Allowed>> byKey = Allowed.byKey(allowed);
        return new ScenarioRun(at, summary, rows.stream().map(row -> Allowed.judged(row, byKey.getOrDefault(Allowed.key(row), List.of()))).toList(), before, used, lists, listsBefore);
    }

    /** One row per case, for counting: a case run again by hand counts with its newest verdict, not twice. */
    public List<ScenarioResult> judged() {
        Map<String, ScenarioResult> again = new LinkedHashMap<>();
        for (ScenarioResult row : rows) if (row.label().startsWith(AGAIN) && row.verdict() != ScenarioResult.Verdict.NO_ANSWER) again.put(label(row), row);
        return rows.stream().filter(row -> !row.label().startsWith(AGAIN)).map(row -> again.getOrDefault(row.label(), row)).toList();
    }

    /** What is known of each case after this run. A case that got no verdict this time keeps the one it had. */
    public Map<String, ScenarioResult.Verdict> known() {
        Map<String, ScenarioResult.Verdict> known = new LinkedHashMap<>(before.size() > ScenarioPlanner.MAX_CASES ? Map.of() : before); // renamed cases do not pile up
        for (ScenarioResult row : rows) if (row.verdict() == ScenarioResult.Verdict.NO_ANSWER) known.putIfAbsent(label(row), row.verdict()); else known.put(label(row), row.verdict());
        return known;
    }

    /** Every verdict and reason, but request texts only for findings, and those and long tried values only up to {@link #STORED_TEXT} each; a longer value is then kept as the label has it. */
    ScenarioRun forStorage() {
        ScenarioResult[] out = new ScenarioResult[rows.size()];
        long[] left = {STORED_TEXT, STORED_TEXT};
        int listed = 0;
        for (ScenarioResult.Verdict verdict : ScenarioResult.Verdict.values()) for (int i = 0; i < out.length; i++) {
            ScenarioResult row = rows.get(i);
            if (row.verdict() != verdict) continue;
            boolean ok = verdict == ScenarioResult.Verdict.OK || verdict == ScenarioResult.Verdict.OBSERVED;
            if (ok && (listed += row.sent().size()) > STORED_OK_REQUESTS) {
                List<String> reasons = new ArrayList<>(row.reasons());
                reasons.add("Its requests were not stored with the project, to save space");
                out[i] = row.judged(verdict, reasons).withSent(List.of()).withPath(List.of());
            } else out[i] = row.withSent(row.sent().stream().map(sent -> {
                long size = sent.request().length() + (long) sent.response().length();
                if (ok || size > left[0]) return bare(sent);
                left[0] -= size;
                return sent;
            }).toList());
            if (row.tried().values().stream().anyMatch(value -> value.length() > 200)) {
                long size = row.tried().values().stream().mapToLong(String::length).sum();
                if (size <= left[1]) left[1] -= size; else { Map<String, String> tried = new LinkedHashMap<>(row.tried()); tried.replaceAll((name, value) -> ScenarioRunner.brief(value, 200)); out[i] = out[i].withTried(tried); }
            }
        }
        return new ScenarioRun(at, summary, List.of(out), before, used, lists, listsBefore);
    }

    public ScenarioRun withoutTexts() { return new ScenarioRun(at, summary, rows.stream().map(row -> row.withSent(row.sent().stream().map(ScenarioRun::bare).toList())).toList(), before, used, lists, listsBefore); }

    public long textSize() { return rows.stream().flatMap(row -> row.sent().stream()).mapToLong(sent -> sent.request().length() + (long) sent.response().length()).sum(); }

    private static ScenarioResult.Sent bare(ScenarioResult.Sent sent) {
        return sent.request().isEmpty() && sent.response().isEmpty() ? sent : sent.bare();
    }
}
