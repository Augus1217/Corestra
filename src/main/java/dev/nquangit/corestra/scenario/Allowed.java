package dev.nquangit.corestra.scenario;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A finding the user looked at and accepts as right for this app. Verdicts are stored as the run gave them; this one is put on top
 * of them when they are shown and counted, so it can be taken back at any time.
 *
 * @param key    the case, as in {@link ScenarioSetup#refusalKey}
 * @param what   {@link ScenarioResult#findings} of the case then
 * @param seen   the sentence the user read
 * @param reason why it is right; may be blank
 */
public record Allowed(String key, List<String> what, String seen, String reason) {
    /** Start of a finding that broke a rule, of what a value did in a case with a finding, and of the inputs of the test then. */
    static final String BROKEN = "broken: ", MOVED = "moved: ", WITH = "with: ";
    private static final String BY_YOU = "Allowed by you";

    public Allowed { key = key == null ? "" : key; what = what == null ? List.of() : List.copyOf(what); seen = seen == null ? "" : seen; reason = reason == null ? "" : reason.strip(); }

    public static Allowed of(ScenarioResult row, String reason) { return new Allowed(key(row), row.findings(), row.reasons().isEmpty() ? "" : row.reasons().getFirst(), reason); }

    /** Whether there is a finding, and enough is known of it to tell it from another one. */
    public static boolean possible(ScenarioResult row) { return finding(row) && !row.findings().isEmpty(); }

    /** Whether a row that {@link #judged} gave is OK only because the user allows what it found. */
    public static boolean is(ScenarioResult judged) { return judged.verdict() == ScenarioResult.Verdict.OK && !judged.reasons().isEmpty() && judged.reasons().getFirst().startsWith(BY_YOU); }

    public static String key(ScenarioResult row) { return ScenarioSetup.refusalKey(row.cell(), ScenarioRun.label(row)); }

    public static Map<String, List<Allowed>> byKey(List<Allowed> all) { return all.stream().collect(Collectors.groupingBy(Allowed::key)); }

    /** The entry that allows what this case found, if any. */
    public static Optional<Allowed> of(ScenarioResult row, List<Allowed> all) {
        return possible(row) ? all.stream().filter(each -> each.key.equals(key(row)) && each.covers(row.findings())).findFirst() : Optional.empty();
    }

    /** Whether the user allowed something else for this case than what it found. */
    public static boolean differs(ScenarioResult row, List<Allowed> all) { return finding(row) && of(row, all).isEmpty() && all.stream().anyMatch(each -> each.key.equals(key(row))); }

    /** The row as the user judges it: an allowed finding is OK unless something else is open; a different one says so. */
    public static ScenarioResult judged(ScenarioResult row, List<Allowed> all) {
        List<String> reasons = new ArrayList<>(row.reasons());
        Allowed found = of(row, all).orElse(null);
        if (found != null) {
            String why = BY_YOU + (found.reason.isEmpty() ? "" : ": " + found.reason);
            reasons.addFirst(row.open().isBlank() ? why : why + (why.endsWith(".") ? "" : ".") + " But without that, this case has no verdict: " + row.open());
            return row.judged(row.open().isBlank() ? ScenarioResult.Verdict.OK : ScenarioResult.Verdict.NO_ANSWER, reasons);
        }
        if (!differs(row, all)) return row;
        String key = key(row);
        reasons.addFirst("You allowed “" + all.stream().filter(each -> each.key.equals(key)).reduce((a, b) -> b).orElseThrow().seen + "” for this case. "
                + (row.findings().isEmpty() ? "It is not known whether this is the same: run the case again" : "This is different"));
        return row.judged(row.verdict(), reasons);
    }

    private static boolean finding(ScenarioResult row) { return row.verdict() == ScenarioResult.Verdict.PROVEN || row.verdict() == ScenarioResult.Verdict.CHECK; }

    /** Fewer findings are allowed too, and one that is only a Check now; another movement of a value is not, and none is another one. */
    private boolean covers(List<String> found) {
        return seen(what).containsAll(found.stream().filter(each -> !each.startsWith(WITH)).toList()) && of(MOVED, what).equals(of(MOVED, found)) && given(what).equals(given(found));
    }

    /** An input as part of a finding; a long one by its ends, its length and its hash, because every finding of a run has it. */
    static String given(String input, String value) { return WITH + input + " = " + ScenarioRunner.brief(value, 200); }
    /** The inputs of a finding; what was stored before has them at full length. */
    private static Set<String> given(List<String> findings) {
        return of(WITH, findings).stream().map(each -> { int at = each.indexOf(" = "); return at < 0 ? each : given(each.substring(WITH.length(), at), each.substring(at + 3)); }).collect(Collectors.toSet());
    }

    private static Set<String> seen(List<String> what) {
        Set<String> seen = new LinkedHashSet<>(what);
        what.stream().filter(each -> each.startsWith(BROKEN)).map(each -> each.substring(BROKEN.length())).forEach(seen::add);
        return seen;
    }

    /** Whether a case that ran once more found something, and nothing but what it had found the first time, however far the values moved now; the other direction is another finding. */
    static boolean again(ScenarioResult first, ScenarioResult again) {
        return possible(first) && possible(again) && amountless(first).containsAll(amountless(again));
    }

    private static Set<String> amountless(ScenarioResult row) {
        return seen(row.findings()).stream().filter(each -> !each.startsWith(MOVED)).map(each -> each.replaceAll("(ended at |changed by )([+-]?)\\d[\\d.,]*", "$1$2")).collect(Collectors.toSet());
    }

    private static Set<String> of(String start, List<String> findings) { return findings.stream().filter(each -> each.startsWith(start)).collect(Collectors.toSet()); }
}
