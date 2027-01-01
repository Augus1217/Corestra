package dev.nquangit.corestra.scenario;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import dev.nquangit.corestra.flow.control.StepConditionOperator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a function does that is made of calls of other functions instead of a flow. Its texts may use {@code {{amount}}} (what the
 * function takes, or the value of a For each around it) and {@code {{order.id}}} (what the call named “order” gave).
 *
 * @param run         from first to last; a call that is not accepted ends the function unless {@link Step#goOn()}
 * @param always      clean-up: made after {@code run} however that ended, except after Stop
 * @param maxRequests the most requests of one run of the function, the clean-up included
 * @param maxSeconds  how long {@code run} may take; what Repeater waits for a call of it
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record FunctionSteps(List<Step> run, List<Step> always, @JsonProperty("max-requests") int maxRequests, @JsonProperty("max-seconds") int maxSeconds) {
    public static final int REQUESTS = 50, MOST_REQUESTS = 5_000, SECONDS = 120, MOST_SECONDS = 300, ROUNDS = 10, MOST_ROUNDS = 200, MAX_DEPTH = 5;
    /** What every call gives besides its own results: “accepted”, “refused”, “unclear”, “session lost” or “no answer”, and the HTTP status. */
    public static final String ANSWER = "answer", STATUS = "http-status";

    public FunctionSteps {
        run = run == null ? List.of() : List.copyOf(run); always = always == null ? List.of() : List.copyOf(always);
        maxRequests = maxRequests <= 0 ? REQUESTS : Math.min(maxRequests, MOST_REQUESTS); maxSeconds = maxSeconds <= 0 ? SECONDS : Math.min(maxSeconds, MOST_SECONDS);
    }
    public FunctionSteps(List<Step> run, List<Step> always) { this(run, always, 0, 0); }
    public FunctionSteps withRun(List<Step> value) { return new FunctionSteps(value, always, maxRequests, maxSeconds); }
    public FunctionSteps withAlways(List<Step> value) { return new FunctionSteps(run, value, maxRequests, maxSeconds); }

    /** The functions it calls, by id, in their order. */
    public List<String> calls() { return all().stream().filter(step -> step.kind() == Kind.CALL).map(Step::call).distinct().toList(); }
    /** Every step, the ones inside others right after them; those of the clean-up last. */
    public List<Step> all() { List<Step> all = new ArrayList<>(flatten(run)); all.addAll(flatten(always)); return all; }
    static List<Step> flatten(List<Step> steps) {
        List<Step> all = new ArrayList<>();
        for (Step step : steps) { all.add(step); all.addAll(flatten(step.steps())); }
        return all;
    }

    /** One comparison: a text with {@code {{…}}} in it, how, and with what. */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Test(String value, StepConditionOperator is, String than) {
        public Test { value = value == null ? "" : value; is = is == null ? StepConditionOperator.EQUALS : is; than = than == null ? "" : than; }
    }

    public enum Kind { @JsonProperty("call") CALL, @JsonProperty("for-each") EACH, @JsonProperty("repeat") REPEAT, @JsonProperty("wait") WAIT }

    /**
     * @param call    id of the function it calls
     * @param name    what its results are read under, {@code {{name.result}}}
     * @param with    what the called function takes → text
     * @param as      Session profile id it is sent as; blank = whoever calls this function
     * @param decides its answer says whether the function was accepted; without such a step the last call that changes something does
     * @param goOn    an answer that is not “accepted” does not end the function
     * @param onlyIf  the step is left out when these are not true; {@code any} = one of them is enough
     * @param stop    not true ends the function instead of leaving the step out
     * @param each    EACH: a typed list, a parameter that holds one, or a result that is a JSON list
     * @param item    EACH: the name of the value of this round
     * @param atMost  EACH: the most values, REPEAT: the most rounds
     * @param until   REPEAT: after which round it ends; EACH: when the other values are not needed any more ({@code untilAny} = one is enough)
     * @param seconds WAIT: seconds; REPEAT: seconds between two rounds
     * @param steps   EACH and REPEAT: what is done in every round
     */
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    public record Step(Kind kind, String call, String name, Map<String, String> with, String as, boolean decides, @JsonProperty("go-on") boolean goOn,
                       @JsonProperty("only-if") List<Test> onlyIf, boolean any, boolean stop, String each, String item, @JsonProperty("at-most") int atMost,
                       List<Test> until, @JsonProperty("until-any") boolean untilAny, @JsonProperty("wait") String seconds, @JsonProperty("do") List<Step> steps) {
        public Step {
            kind = kind == null ? Kind.CALL : kind; call = text(call); name = text(name).strip(); as = text(as); each = text(each); item = text(item).strip(); seconds = text(seconds).strip();
            with = with == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(with));
            onlyIf = onlyIf == null ? List.of() : List.copyOf(onlyIf); until = until == null ? List.of() : List.copyOf(until); steps = steps == null ? List.of() : List.copyOf(steps);
            atMost = kind != Kind.EACH && kind != Kind.REPEAT ? 0 : atMost <= 0 ? ROUNDS : atMost;
        }
        private static String text(String value) { return value == null ? "" : value; }

        public static Step call(String function, String name, Map<String, String> with) { return new Step(Kind.CALL, function, name, with, "", false, false, null, false, false, "", "", 0, null, false, "", null); }
        public static Step each(String list, String item, int atMost, List<Step> steps) { return new Step(Kind.EACH, "", "", null, "", false, false, null, false, false, list, item, atMost, null, false, "", steps); }
        public static Step repeat(List<Test> until, int atMost, String wait, List<Step> steps) { return new Step(Kind.REPEAT, "", "", null, "", false, false, null, false, false, "", "", atMost, until, false, wait, steps); }
        public static Step wait(String seconds) { return new Step(Kind.WAIT, "", "", null, "", false, false, null, false, false, "", "", 0, null, false, seconds, null); }

        public Step as(String profileId) { return new Step(kind, call, name, with, profileId, decides, goOn, onlyIf, any, stop, each, item, atMost, until, untilAny, seconds, steps); }
        public Step with(Map<String, String> value) { return new Step(kind, call, name, value, as, decides, goOn, onlyIf, any, stop, each, item, atMost, until, untilAny, seconds, steps); }
        public Step named(String value) { return new Step(kind, call, value, with, as, decides, goOn, onlyIf, any, stop, each, item, atMost, until, untilAny, seconds, steps); }
        public Step decides(boolean value) { return new Step(kind, call, name, with, as, value, goOn, onlyIf, any, stop, each, item, atMost, until, untilAny, seconds, steps); }
        public Step goOn(boolean value) { return new Step(kind, call, name, with, as, decides, value, onlyIf, any, stop, each, item, atMost, until, untilAny, seconds, steps); }
        public Step onlyIf(List<Test> tests, boolean any, boolean stop) { return new Step(kind, call, name, with, as, decides, goOn, tests, any, stop, each, item, atMost, until, untilAny, seconds, steps); }
        public Step each(String list, String item) { return new Step(kind, call, name, with, as, decides, goOn, onlyIf, any, stop, list, item, atMost, until, untilAny, seconds, steps); }
        public Step atMost(int value) { return new Step(kind, call, name, with, as, decides, goOn, onlyIf, any, stop, each, item, value, until, untilAny, seconds, steps); }
        public Step until(List<Test> tests, boolean any) { return new Step(kind, call, name, with, as, decides, goOn, onlyIf, this.any, stop, each, item, atMost, tests, any, seconds, steps); }
        public Step waiting(String value) { return new Step(kind, call, name, with, as, decides, goOn, onlyIf, any, stop, each, item, atMost, until, untilAny, value, steps); }
        public Step steps(List<Step> value) { return new Step(kind, call, name, with, as, decides, goOn, onlyIf, any, stop, each, item, atMost, until, untilAny, seconds, value); }
    }
}
