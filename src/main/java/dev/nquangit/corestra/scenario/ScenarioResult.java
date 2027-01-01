package dev.nquangit.corestra.scenario;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * Outcome of one case, kept in memory only.
 *
 * @param number  position in the run, from 1
 * @param label   what was changed, e.g. "Repeat 2 Apply coupon"; "Normal run" for the unchanged run
 * @param cell    {@code CHANGE:stepId} of a mutation, else blank
 * @param reasons one plain sentence per broken rule, or why there is no answer
 * @param focus   index in {@code sent} of the request to read first: the changed step, else one that decides (older runs: the first one that is not a value read)
 * @param values  values read, e.g. "balance.balance of me: 100 → 90"
 * @param findings what was found, in words that stay the same from run to run ({@link Allowed}); empty = nothing, or not known (cut short, or an older run)
 * @param tried  name → value of the lists this case took its values from ({@link Scenario.Block#varied()}), as they were filled in
 * @param path    which way its functions made of steps went, with the answers of their calls
 * @param open    why there would be no verdict without the findings; blank = nothing is open
 */
public record ScenarioResult(int number, String label, String cell, Verdict verdict, List<String> reasons, List<Value> values, List<Sent> sent, int focus,
                             @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> findings, @JsonInclude(JsonInclude.Include.NON_EMPTY) String open,
                             @JsonInclude(JsonInclude.Include.NON_EMPTY) java.util.Map<String, String> tried, @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Turn> path) {
    public ScenarioResult {
        reasons = List.copyOf(reasons); values = List.copyOf(values); sent = List.copyOf(sent);
        findings = findings == null ? List.of() : List.copyOf(findings); open = open == null ? "" : open;
        tried = tried == null ? java.util.Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(tried));
        path = path == null ? List.of() : List.copyOf(path);
    }
    public ScenarioResult(int number, String label, String cell, Verdict verdict, List<String> reasons, List<Value> values, List<Sent> sent, int focus, List<String> findings, String open, java.util.Map<String, String> tried) {
        this(number, label, cell, verdict, reasons, values, sent, focus, findings, open, tried, List.of());
    }
    public ScenarioResult(int number, String label, String cell, Verdict verdict, List<String> reasons, List<Value> values, List<Sent> sent, int focus) {
        this(number, label, cell, verdict, reasons, values, sent, focus, List.of(), "", java.util.Map.of());
    }
    public ScenarioResult(int number, String label, String cell, Verdict verdict, List<String> reasons, List<Value> values, List<Sent> sent, int focus, List<String> findings, String open) {
        this(number, label, cell, verdict, reasons, values, sent, focus, findings, open, java.util.Map.of());
    }
    public ScenarioResult named(int number, String label) { return new ScenarioResult(number, label, cell, verdict, reasons, values, sent, focus, findings, open, tried, path); }
    ScenarioResult judged(Verdict verdict, List<String> reasons) { return new ScenarioResult(number, label, cell, verdict, reasons, values, sent, focus, findings, open, tried, path); }
    ScenarioResult withSent(List<Sent> sent) { return new ScenarioResult(number, label, cell, verdict, reasons, values, sent, sent.isEmpty() ? 0 : focus, findings, open, tried, path); }
    ScenarioResult withOpen(String open) { return new ScenarioResult(number, label, cell, verdict, reasons, values, sent, focus, findings, open, tried, path); }

    ScenarioResult withFindings(List<String> findings) { return new ScenarioResult(number, label, cell, verdict, reasons, values, sent, focus, findings, open, tried, path); }
    ScenarioResult withTried(java.util.Map<String, String> tried) { return new ScenarioResult(number, label, cell, verdict, reasons, values, sent, focus, findings, open, tried, path); }

    ScenarioResult withPath(List<Turn> path) { return new ScenarioResult(number, label, cell, verdict, reasons, values, sent, focus, findings, open, tried, path); }

    /**
     * One thing a function made of steps did or decided.
     *
     * @param at   how many requests of the case were sent before it
     * @param text e.g. "If order.status (PENDING) = PAID: no"
     * @param took what it came to, to go the same way again: the answer of a condition or call, or the values of a For each; null = nothing was decided
     */
    public record Turn(int at, String text, @JsonInclude(JsonInclude.Include.NON_NULL) List<String> took) { public Turn { text = text == null ? "" : text; took = took == null ? null : List.copyOf(took); } }

    /** PROVEN = a rule was broken; CHECK = accepted where a person has to say whether that is right; NO_ANSWER = could not run, read or tell; OBSERVED = nothing says what must hold, so it is only shown. */
    public enum Verdict {
        PROVEN("Rule broken"), CHECK("Check"), NO_ANSWER("No verdict"), OK("OK"), OBSERVED("Observed");
        public final String words;
        Verdict(String words) { this.words = words; }
    }

    public record Value(String label, String before, String after) { }

    /**
     * One request to {@code origin} (scheme://host:port); texts are blank when dropped to save memory ({@code dropped}) or when it was not sent ({@code problem}).
     *
     * @param at     when it was sent, epoch milliseconds; 0 = not known
     * @param millis how long the answer took
     * @param person the name of that session then; blank = not known
     * @param answer how the answer was understood, e.g. "refused: 200, E409 Duplicate request"; blank when there was none
     * @param stepId the step of the flow, the same in every case; blank = not known (runs of older versions)
     */
    public record Sent(String step, String who, int status, String request, String response, String problem, boolean dropped, String origin, String answer, long at, long millis, String person,
                       @JsonInclude(JsonInclude.Include.NON_EMPTY) String stepId) {
        public Sent { answer = answer == null ? "" : answer; person = person == null ? "" : person; stepId = stepId == null ? "" : stepId; } // runs stored before answers were read
        public Sent(String step, String who, int status, String request, String response, String problem, boolean dropped, String origin) {
            this(step, who, status, request, response, problem, dropped, origin, "", 0, 0, "", "");
        }
        /** The same request under another name. */
        Sent named(String step) { return new Sent(step, who, status, request, response, problem, dropped, origin, answer, at, millis, person, stepId); }
        /** The same request with only the beginning of its texts, which say so. */
        Sent shortened(int most) { return new Sent(step, who, status, begin(request, most), begin(response, most), problem, dropped, origin, answer, at, millis, person, stepId); }
        private static String begin(String text, int most) { return text.length() <= most ? text : text.substring(0, most) + "… cut to save memory"; }
        /** The same request without its texts. */
        Sent bare() { return new Sent(step, who, status, "", "", problem, true, origin, answer, at, millis, person, stepId); }
        /** "me (Alice)": who a reader of the report has to look for. */
        public String whom() { return person.isBlank() || person.equals(who) ? who : who + " (" + person + ")"; }
    }
}
