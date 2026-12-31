package dev.nquangit.corestra.http.answer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.control.StepConditionOperator;
import dev.nquangit.corestra.flow.execution.StepExecutionRecord;
import dev.nquangit.corestra.http.inject.IdentityScrubber;
import dev.nquangit.corestra.http.retry.RetryCondition;
import dev.nquangit.corestra.http.retry.RetryConditionSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Notices a server that answers 200 whatever happened and says in the body what it means. Only a question for the user:
 * nothing is read differently until they agree.
 *
 * @param selector JSON path of the field that tells; {@code value} is what it said {@code count} times in {@code of} answers
 * @param no       how the other values seen read: a regex, "false", or blank when they show no pattern
 * @param message  JSON path of the server's own words; may be blank
 * @param example  one of the answers, to try a rule on
 */
public record AnswerGuess(String host, String selector, String value, int count, int of, String no, String message, Sample example) {
    /** One request with its answer, raw. */
    public record Sample(String request, int status, String response) { }

    /** Fewer answers than this show no habit. */
    public static final int ENOUGH = 3;
    private static final int LARGEST = 1 << 20;
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Names a result code goes by, most telling first. A plain "status" or "state" is mostly that of an order or a user. */
    private static final List<String> CODES = List.of("code", "resultCode", "result_code", "responseCode", "response_code", "respCode", "resp_code", "returnCode", "return_code", "retCode", "retcode", "ret",
            "errorCode", "error_code", "errCode", "errcode", "err_code", "errno", "statusCode", "status_code", "success", "isSuccess", "is_success", "succeeded", "ok");
    private static final List<String> WORDS = List.of("message", "msg", "errorMessage", "error_message", "errMsg", "errmsg", "description", "desc", "error");
    /** Anything else may be a refusal that came often, such as the same request sent again and again. */
    private static final java.util.regex.Pattern GOOD = java.util.regex.Pattern.compile("(?i)ok|s0+|success(ful(ly)?)?|succeeded|approved|completed");

    /** 0 and 1 mean the opposite in "errno" and in "success". */
    private static boolean good(String name, String value) {
        String low = name.toLowerCase(java.util.Locale.ROOT);
        return GOOD.matcher(value).matches() || value.matches(low.startsWith("err") ? "0+|20\\d0*" : low.matches("(is_?)?success|succeeded|ok") ? "(?i)1|true|y|yes" : "(?i)0+|1|20\\d0*|true|y|yes");
    }
    private static final List<String> INSIDE = List.of("", "status.", "result.", "header.", "meta.", "error.");

    /** The rule for {@code value} is there; only what the refusals look like is new. */
    public boolean completes() { return count == 0; }

    public String question() {
        if (completes()) return host + " also answered " + AnswerRules.read(rule(), example.request(), example.status(), example.response()).shown().replaceFirst("^\\d+, ", "“") + "”. Read an answer as refused when " + selector + " starts with " + no.substring(1) + "? Until then it is unclear, so tests that got it have no verdict.";
        String refusal = no.isEmpty() ? "" : no.equals("false") ? ", refused when it is false" : ", refused when it starts with " + no.substring(1);
        return host + " answers 200 every time and says “" + selector + "” in the body. It was " + value + " in " + count + " of " + of + " answers. Read an answer as accepted when " + selector + " is " + value
                + refusal + (no.equals("false") ? "" : ", and as unclear for any other value") + "? This only changes what Corestra tells you about an answer; no flow runs differently.";
    }

    public AnswerRules.Rule rule() {
        return new AnswerRules.Rule(host, "", message, List.of(when(StepConditionOperator.EQUALS, value)),
                no.isEmpty() ? List.of() : List.of(no.equals("false") ? when(StepConditionOperator.EQUALS, no) : when(StepConditionOperator.MATCHES_REGEX, no)));
    }

    private RetryCondition when(StepConditionOperator operator, String expected) { return RetryCondition.of(RetryConditionSource.RESPONSE_JSON_PATH, selector, operator, expected); }

    /** The first host with such a habit that has no rule yet, and for which the user did not say that the status is enough. */
    public static Optional<AnswerGuess> of(AnswerRules rules, Collection<String> byStatus, List<Sample> samples) {
        Map<String, List<Sample>> hosts = new LinkedHashMap<>();
        for (Sample sample : samples) if (sample.status() > 0) hosts.computeIfAbsent(AnswerRules.host(sample.request()).toLowerCase(java.util.Locale.ROOT), host -> new ArrayList<>()).add(sample);
        for (var host : hosts.entrySet()) {
            Optional<AnswerGuess> refusals = completing(rules, host.getKey(), host.getValue());
            if (refusals.isPresent()) return refusals;
            if (host.getKey().isBlank() || host.getValue().size() < ENOUGH || byStatus.contains(host.getKey())
                    || host.getValue().stream().anyMatch(sample -> sample.status() != 200) // its status does tell something
                    || rules.rules().stream().anyMatch(rule -> rule.isFor(host.getKey()))) continue;
            Optional<AnswerGuess> guess = read(host.getKey(), host.getValue());
            if (guess.isPresent()) return guess;
        }
        return Optional.empty();
    }

    /** A rule that knows only the accepted value of a field, now that other values were seen in it. */
    private static Optional<AnswerGuess> completing(AnswerRules rules, String host, List<Sample> samples) {
        AnswerRules.Rule rule = rules.rules().stream().filter(each -> each.host().equals(host) && each.path().isEmpty()).findFirst().orElse(null);
        if (rule == null || !rule.refused().isEmpty() || rule.accepted().size() != 1) return Optional.empty();
        RetryCondition only = rule.accepted().getFirst();
        if (!only.enabled() || only.negate() || only.source() != RetryConditionSource.RESPONSE_JSON_PATH || only.operator() != StepConditionOperator.EQUALS) return Optional.empty();
        Set<String> others = new LinkedHashSet<>(); Sample example = null;
        for (Sample sample : samples) {
            int at = sample.response().indexOf("\r\n\r\n");
            if (sample.status() != 200 || at < 0 || sample.response().length() - at > LARGEST) continue;
            for (String value : dev.nquangit.corestra.http.json.JsonPathSelector.bodyValues(sample.response().substring(at + 4), only.selector()))
                if (!value.isBlank() && !value.equalsIgnoreCase(only.value()) && others.add(value) && example == null) example = sample;
        }
        String no = refusals(only.value(), List.copyOf(others));
        return no.isEmpty() ? Optional.empty() : Optional.of(new AnswerGuess(host, only.selector(), only.value(), 0, samples.size(), no, rule.message(), example));
    }

    /** Codes such as E409 and E12 have a pattern; words such as PENDING have none that says "refused". */
    private static String refusals(String accepted, List<String> others) {
        return others.isEmpty() || accepted.regionMatches(true, 0, others.getFirst(), 0, 1) || !Character.isLetter(others.getFirst().charAt(0)) || others.stream().anyMatch(value -> value.charAt(0) != others.getFirst().charAt(0) || value.chars().noneMatch(Character::isDigit))
                ? "" : "^" + others.getFirst().charAt(0);
    }

    private static Optional<AnswerGuess> read(String host, List<Sample> samples) {
        List<JsonNode> bodies = new ArrayList<>();
        for (Sample sample : samples) {
            JsonNode body = body(sample.response());
            if (body == null) return Optional.empty();
            bodies.add(body);
        }
        // Every field that may be the code, with its values; null where an answer lacks it.
        record Field(String inside, String name, List<String> values) {
            boolean constant() { return values.stream().distinct().count() == 1; }
        }
        List<Field> fields = new ArrayList<>();
        for (String inside : INSIDE) for (String name : CODES) {
            List<String> values = new ArrayList<>();
            for (JsonNode body : bodies) values.add(scalar(at(body, inside), name));
            if (values.stream().anyMatch(java.util.Objects::nonNull)) fields.add(new Field(inside, name, values));
        }
        // A code that never changes says nothing while another field does tell the answers apart.
        boolean another = fields.stream().anyMatch(field -> !field.constant() && field.values().stream().anyMatch(value -> value != null && !good(field.name(), value)));
        for (Field field : fields) {
            if (field.values().contains(null) || another && field.constant()) continue;
            String inside = field.inside(), name = field.name();
            Map<String, Integer> seen = new LinkedHashMap<>();
            field.values().forEach(value -> seen.merge(value, 1, Integer::sum));
            if (seen.containsKey("0") && seen.containsKey("1") && good(name, "0") && good(name, "1")) continue; // one of them is a refusal, but which?
            var most = seen.entrySet().stream().filter(value -> good(name, value.getKey())).max(Map.Entry.comparingByValue()).orElse(null);
            if (most == null || most.getValue() < ENOUGH) continue;
            List<String> others = seen.keySet().stream().filter(value -> !good(name, value)).toList();
            String no = most.getKey().equalsIgnoreCase("true") ? "false" : refusals(most.getKey(), others);
            String words = WORDS.stream().filter(word -> bodies.stream().anyMatch(body -> at(body, inside).path(word).isTextual())).findFirst().map(word -> inside + word).orElse("");
            return Optional.of(new AnswerGuess(host, inside + name, most.getKey(), most.getValue(), bodies.size(), no, words, samples.getLast()));
        }
        return Optional.empty();
    }

    private static JsonNode at(JsonNode body, String inside) { return inside.isEmpty() ? body : body.path(inside.substring(0, inside.length() - 1)); }

    private static String scalar(JsonNode object, String name) {
        JsonNode value = object.path(name);
        return value.isValueNode() && !value.isNull() && !value.asText().isBlank() && value.asText().length() <= 40 ? value.asText() : null;
    }

    private static JsonNode body(String response) {
        int at = response.indexOf("\r\n\r\n");
        if (at < 0 || response.length() - at > LARGEST) return null;
        try { JsonNode body = JSON.readTree(response.substring(at + 4)); return body != null && body.isObject() ? body : null; } catch (com.fasterxml.jackson.core.JsonProcessingException other) { return null; }
    }

    public static List<Sample> samples(List<StepExecutionRecord> records) {
        return records.stream().filter(record -> record.responseStatusCode() > 0).map(record -> new Sample(record.renderedRequest(), record.responseStatusCode(), record.receivedResponse())).toList();
    }

    /** The answers saved with the steps of a flow, so the question can come before anything is sent. */
    public static List<Sample> samples(FlowDefinition flow) {
        List<Sample> out = new ArrayList<>();
        for (FlowStep step : flow.steps()) if (step.lastResponseRaw() != null && !step.lastResponseRaw().isBlank()) {
            String raw;
            try { raw = new String(Base64.getDecoder().decode(step.lastResponseRaw()), StandardCharsets.UTF_8); } catch (IllegalArgumentException damaged) { continue; }
            var status = java.util.regex.Pattern.compile("^HTTP/\\S+ (\\d{3})").matcher(raw);
            var request = step.requestTemplate();
            if (status.find()) out.add(new Sample(request.method() + " " + request.pathAndQuery() + " HTTP/1.1\r\nHost: " + request.authority() + "\r\n\r\n", Integer.parseInt(status.group(1)), raw));
        }
        return out;
    }

    /**
     * What an answer rule says about the last answer of each step, for a run that is "OK" because every request was answered.
     *
     * @param stepId the first step that was refused, else the first whose answer the rule cannot place
     * @param text   e.g. "Refused at step 5 Quote: 200, E409 Duplicate request"
     */
    public record Refused(String stepId, String text) { }

    /** Starts the note of a send whose answer a failure rule of its session reads as the end of that session. */
    public static final String LOST_NOTE = "Session lost: ";

    /** Said of a 401 to a request that hands in a password: it may be the password that was refused. */
    public static final String PASSWORD_OR_SESSION = "401: wrong password, or the session is lost";

    /** {@link #sessionLost} in few words, for beside the status: "session lost", "not signed in", or with "?" when it is not known which. */
    public static String brief(String lost) {
        return lost.equals(PASSWORD_OR_SESSION) ? "wrong password?" : lost.startsWith(EITHER) ? "not signed in?" : lost.split(" \\(", 2)[0];
    }
    private static final String EITHER = "session lost or not signed in";

    /** {@link #LOST_NOTE} of an answer that by its status alone says so. */
    public static final String HAD_SESSION = LOST_NOTE + "the request had a session and was answered ";

    private static final java.util.regex.Pattern PASSWORD = java.util.regex.Pattern.compile("(?i)(?:passw(?:or)?d|passcode|\\bpwd|\\bpass)\"?\\s*[:=]");

    private static final IdentityScrubber LOGINS = new IdentityScrubber().knowingUsersOf(IdentityScrubber.ANY_PROVIDER);

    /** Whether the head of a raw request holds a login: not just any cookie, nor the key of an application. */
    private static boolean hasLogin(String head) {
        List<String> lines = List.of(head.split("\\r?\\n"));
        return LOGINS.identity(lines.getFirst(), lines.subList(1, lines.size()), "", false).keySet().stream().anyMatch(field -> !LOGINS.isApplicationKey(field));
    }

    /**
     * The steps whose last answer says that nobody was signed in, with the words for it: "session lost (401)" when their session wrote
     * something into the request or a rule says so, "not signed in (401)" when the request had no login, else that it may be either.
     */
    public static Map<String, String> sessionLost(AnswerRules rules, List<StepExecutionRecord> records) {
        Map<String, String> lost = new LinkedHashMap<>();
        for (StepExecutionRecord record : records) {
            lost.remove(record.stepId()); // sent again: only the last answer counts
            if (record.responseStatusCode() <= 0) continue;
            Answer answer = rules.read(record.renderedRequest(), record.responseStatusCode(), record.receivedResponse());
            String note = record.skippedRules().stream().filter(text -> text.startsWith(LOST_NOTE)).findFirst().orElse("");
            if (!answer.is(Answer.Meaning.SESSION_LOST) && (note.isEmpty() || answer.ruled())) continue;
            boolean byRule = !answer.byStatus() && !answer.why().contains(AnswerRules.UNDECIDED);
            String[] request = java.util.Objects.requireNonNullElse(record.renderedRequest(), "").split("\\r?\\n\\r?\\n", 2);
            if (!byRule && record.responseStatusCode() == 401 && request.length > 1 && PASSWORD.matcher(request[1]).find()) {
                lost.put(record.stepId(), PASSWORD_OR_SESSION);
                continue;
            }
            lost.put(record.stepId(), (byRule || !note.isEmpty() ? "session lost" : hasLogin(request[0]) ? EITHER : "not signed in") + " (" + answer.shown()
                    + (answer.is(Answer.Meaning.SESSION_LOST) ? "" : ", " + note.substring(LOST_NOTE.length())) + ")");
        }
        return lost;
    }

    /** The first of {@link #sessionLost} in the order of the flow: "step 2 approve: session lost (401)". */
    public static Optional<Refused> firstLost(FlowDefinition flow, Map<String, String> lost) {
        for (int i = 0; i < flow.steps().size(); i++) {
            FlowStep step = flow.steps().get(i);
            if (lost.containsKey(step.id())) return Optional.of(new Refused(step.id(), "step " + (i + 1) + " " + step.name() + ": " + lost.get(step.id())
                    + (lost.size() == 1 ? "" : " (and " + (lost.size() - 1) + " more)")));
        }
        return Optional.empty();
    }

    /** Empty when every answer reads as accepted, or no answer rule covers it: then the status on screen says all there is. */
    public static Optional<Refused> refused(AnswerRules rules, FlowDefinition flow, List<StepExecutionRecord> records) {
        if (rules.rules().isEmpty()) return Optional.empty();
        Map<String, StepExecutionRecord> last = new LinkedHashMap<>();
        records.forEach(record -> last.put(record.stepId(), record));
        Refused first = null; int more = -1; boolean clear = false;
        for (int i = 0; i < flow.steps().size(); i++) {
            FlowStep step = flow.steps().get(i); StepExecutionRecord record = last.get(step.id());
            if (record == null) continue;
            Answer answer = rules.read(record.renderedRequest(), record.responseStatusCode(), record.receivedResponse());
            boolean refused = answer.is(Answer.Meaning.REFUSED);
            if (!answer.ruled() || !refused && !answer.is(Answer.Meaning.UNCLEAR)) continue;
            more++;
            if (first == null || refused && !clear) first = new Refused(step.id(), (refused ? "Refused at step " : "Not read as accepted at step ") + (i + 1) + " " + step.name() + ": " + answer.shown());
            clear |= refused;
        }
        return first == null ? Optional.empty() : Optional.of(more == 0 ? first : new Refused(first.stepId(), first.text() + " (and " + more + " more)"));
    }
}
