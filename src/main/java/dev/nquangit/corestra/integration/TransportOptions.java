package dev.nquangit.corestra.integration;

import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;

import dev.nquangit.corestra.http.answer.Answer;
import dev.nquangit.corestra.http.answer.AnswerGuess;
import dev.nquangit.corestra.http.answer.AnswerRules;
import dev.nquangit.corestra.http.inject.RequestMutationResult;
import dev.nquangit.corestra.session.SessionManager;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Per-send transport options set by the step executor for the duration of one synchronous send. A
 * thread-local scope avoids threading a new parameter through every {@link HttpClient} decorator;
 * every decorator sends on the calling thread.
 */
public final class TransportOptions {
    private static final ThreadLocal<String> SNI = new ThreadLocal<>();

    private TransportOptions() { }

    /** Runs {@code send} with a custom TLS SNI, or plainly when {@code sni} is null. */
    public static <T> T withSni(String sni, Supplier<T> send) {
        if (sni == null) return send.get();
        String previous = SNI.get();
        SNI.set(sni);
        try { return send.get(); }
        finally { if (previous == null) SNI.remove(); else SNI.set(previous); }
    }

    /** Returns the custom SNI of the current send, or null. */
    public static String sni() {
        return SNI.get();
    }

    /** What the session decorators say about the request of one step; it is there for the step executor also when the send fails. */
    public static final class About {
        private final Set<String> own, notes = new LinkedHashSet<>(), removed = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER), kept = new LinkedHashSet<>();
        private HttpRequest request;
        private String named = "";

        /** @param own the fields ({@code IdentityScrubber.fields}) the step wrote itself; null = not a step that names a person */
        public About(Set<String> own) { this.own = own; }
        Set<String> own() { return own; }
        void sentAs(String person) { named = person; }
        /** What its session left out, and what the user must know of the send. */
        public Set<String> notes() { return notes; }
        /** The person it is sent as because the step names them; blank = no. */
        public String named() { return named; }
        /** Captured identity that was taken out and that the person's session did not write again. */
        public Set<String> removed() { return removed; }
        /** Identity the step wrote itself and the person's session leaves. */
        public Set<String> kept() { return kept; }
    }

    private static final ThreadLocal<About> SENT = new ThreadLocal<>();

    /** A send's result, the request the transport actually put on the wire (null when it did not say) and what its session left out. */
    public record Sent<T>(T value, HttpRequest request, Set<String> notes) { }

    /**
     * Runs {@code send} and captures the request the transport reports via {@link #recordSent}: decorators (session
     * injection) and Burp's own session-handling rules may change it after Corestra rendered it.
     */
    public static <T> Sent<T> capturingSent(Supplier<T> send) { return capturingSent(new About(null), send); }

    /** As above, with {@code slot} filled also by a send that fails. */
    public static <T> Sent<T> capturingSent(About slot, Supplier<T> send) {
        About previous = SENT.get();
        slot.request = null;
        SENT.set(slot);
        try {
            T value = send.get();
            return new Sent<>(value, slot.request, slot.notes);
        } finally {
            if (previous == null) SENT.remove(); else SENT.set(previous);
        }
    }

    /** Called by a transport with the request it sent; ignored when nobody captures on this thread. */
    public static void recordSent(HttpRequest request) {
        About slot = SENT.get();
        if (slot != null && request != null) slot.request = request;
    }

    /** The step being sent on this thread; null outside one. */
    static About about() { return SENT.get(); }

    /** Called by a session decorator with something the user must see on the step. */
    public static void note(String text) {
        About slot = SENT.get();
        if (slot != null) slot.notes.add(text);
    }

    /** Whether {@code note} says that the step names a person: it was sent as somebody else, or with a login of its own. */
    public static boolean aboutPerson(String note) {
        return note.contains("his step names ");
    }

    /**
     * Called by a session decorator with the answer to a request of session {@code profileId}: a failure rule may tell more than its status.
     *
     * @param rules what the session wrote into the request: it may be a field nobody would take for a login
     */
    public static void noteLost(SessionManager manager, String profileId, List<dev.nquangit.corestra.flow.rule.InjectRule> rules, HttpRequest request, HttpResponse response) {
        if (SENT.get() == null || response == null) return;
        try {
            String raw = response.toString();
            var lost = Answer.Meaning.SESSION_LOST;
            Answer read = manager.answer(profileId, AnswerRules.NONE, "", response.statusCode(), raw);
            if (!read.is(lost)) return;
            if (!AnswerRules.NONE.read("", response.statusCode(), raw).is(lost)) note(AnswerGuess.LOST_NOTE + read.why());
            // The cookie jar may have had none for this host, and these others only take something out.
            else if (rules.stream().anyMatch(rule -> switch (rule.target()) { case REQUEST_COOKIE_JAR, REQUEST_STRIP_IDENTITY, REQUEST_REMOVE_HEADER -> false; default -> true; })
                    && !AnswerGuess.hasLogin(request.toString())) note(AnswerGuess.LOST_NOTE + "the request had a session and was answered " + response.statusCode());
        } catch (RuntimeException ignored) { /* The answer is there: what is said about it must not lose it. */ }
    }

    /** Called by a session decorator with its problems: that the session has no cookie for this host is shown on the step. */
    public static void note(List<String> problems) {
        About slot = SENT.get();
        if (slot != null) problems.stream().filter(problem -> problem.contains(RequestMutationResult.NO_COOKIE)).forEach(slot.notes::add);
    }
}
