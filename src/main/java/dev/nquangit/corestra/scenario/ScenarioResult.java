package dev.nquangit.corestra.scenario;

import java.util.List;

/**
 * Outcome of one case, kept in memory only.
 *
 * @param number  position in the run, from 1
 * @param label   what was changed, e.g. "Repeat 2 Apply coupon"; "Normal run" for the unchanged run
 * @param cell    {@code CHANGE:stepId} of a mutation, else blank
 * @param reasons one plain sentence per broken rule, or why there is no answer
 * @param focus   index in {@code sent} of the request to read first: the changed step, else the first one that is not a value read
 * @param values  values read, e.g. "balance.balance of me: 100 → 90"
 */
public record ScenarioResult(int number, String label, String cell, Verdict verdict, List<String> reasons,
                             List<Value> values, List<Sent> sent, int focus) {
    public ScenarioResult { reasons = List.copyOf(reasons); values = List.copyOf(values); sent = List.copyOf(sent); }

    /** PROVEN = a value broke a rule; CHECK = a person was not refused, look at the response; NO_ANSWER = could not run or read. */
    public enum Verdict {
        PROVEN("Proven"), CHECK("Check"), NO_ANSWER("No verdict"), OK("OK");
        public final String words;
        Verdict(String words) { this.words = words; }
    }

    public record Value(String label, String before, String after) { }

    /** One request to {@code origin} (scheme://host:port); texts are blank when dropped to save memory ({@code dropped}) or when it was not sent ({@code problem}). */
    public record Sent(String step, String who, int status, String request, String response, String problem, boolean dropped, String origin) { }
}
