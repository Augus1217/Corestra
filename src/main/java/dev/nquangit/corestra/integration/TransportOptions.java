package dev.nquangit.corestra.integration;

import burp.api.montoya.http.message.requests.HttpRequest;

import dev.nquangit.corestra.http.inject.RequestMutationResult;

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

    private static final class Capture {
        private HttpRequest request;
        private final Set<String> notes = new LinkedHashSet<>();
        private String named = "";
    }

    private static final ThreadLocal<Capture> SENT = new ThreadLocal<>();

    /** A send's result, the request the transport actually put on the wire (null when it did not say), what its session left out and the person it was sent as because it names them (blank = no). */
    public record Sent<T>(T value, HttpRequest request, Set<String> notes, String named) { }

    /**
     * Runs {@code send} and captures the request the transport reports via {@link #recordSent}: decorators (session
     * injection) and Burp's own session-handling rules may change it after Corestra rendered it.
     */
    public static <T> Sent<T> capturingSent(Supplier<T> send) {
        Capture previous = SENT.get(), slot = new Capture();
        SENT.set(slot);
        try {
            T value = send.get();
            return new Sent<>(value, slot.request, slot.notes, slot.named);
        } finally {
            if (previous == null) SENT.remove(); else SENT.set(previous);
        }
    }

    /** Called by a transport with the request it sent; ignored when nobody captures on this thread. */
    public static void recordSent(HttpRequest request) {
        Capture slot = SENT.get();
        if (slot != null && request != null) slot.request = request;
    }

    /** Called by a session decorator that sends a request as {@code person} because the request names them. */
    public static void sentAs(String person) {
        Capture slot = SENT.get();
        if (slot != null) slot.named = person;
    }

    /** Called by a session decorator with something the user must see on the step. */
    public static void note(String text) {
        Capture slot = SENT.get();
        if (slot != null) slot.notes.add(text);
    }

    /** Called by a session decorator with its problems: that the session has no cookie for this host is shown on the step. */
    public static void note(List<String> problems) {
        Capture slot = SENT.get();
        if (slot != null) problems.stream().filter(problem -> problem.contains(RequestMutationResult.NO_COOKIE)).forEach(slot.notes::add);
    }
}
