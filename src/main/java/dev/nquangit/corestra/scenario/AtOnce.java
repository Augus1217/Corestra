package dev.nquangit.corestra.scenario;

import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import dev.nquangit.corestra.flow.execution.ExecutionFailureType;
import dev.nquangit.corestra.integration.HttpClient;
import dev.nquangit.corestra.integration.HttpTransportException;
import dev.nquangit.corestra.integration.TransportOptions;
import dev.nquangit.corestra.integration.calls.CallHeaders;
import dev.nquangit.corestra.persistence.HttpSendMode;
import dev.nquangit.corestra.session.SessionManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/**
 * One burst of simultaneous calls. Each call runs on its own thread and is held where its finished request would leave, until
 * all of them are there (or gave up); then they leave together. A second request of the same call is sent as usual.
 */
final class AtOnce {
    private static final ThreadLocal<AtOnce> CURRENT = new ThreadLocal<>();
    private final List<Held> held = new ArrayList<>();
    private int expected;
    private boolean cancelled;
    private String separately = "", batch = "";

    AtOnce(int calls) { expected = calls; }

    /** Runs one of the calls on this thread. */
    <T> T join(Supplier<T> call) {
        CURRENT.set(this);
        try { return call.get(); }
        finally { if (CURRENT.get() == this) { CURRENT.remove(); gaveUp(false); } }
    }

    /** Why the requests did not leave as one batch; blank = they did, or nothing was held. */
    synchronized String separately() { return separately; }
    /** How the batch was sent, for people; blank = there was none. */
    synchronized String batch() { return batch; }

    private void gaveUp(boolean stop) {
        List<Held> ready;
        synchronized (this) { expected--; cancelled |= stop; ready = ready(); }
        release(ready);
    }

    /** The held requests once nobody is missing; the caller releases them outside the lock. */
    private List<Held> ready() {
        if (held.isEmpty() || held.size() < expected) return List.of();
        List<Held> all = List.copyOf(held);
        held.clear();
        return all;
    }

    private void release(List<Held> all) {
        if (all.isEmpty()) return;
        try {
            boolean stopped;
            synchronized (this) { stopped = cancelled; }
            if (stopped) throw new HttpTransportException(ExecutionFailureType.CANCELLED, "Stopped before it was sent", null);
            Client client = all.getFirst().client;
            String why = all.size() < 2 ? "only one call got as far as sending" : client.notTogether(all);
            if (!why.isEmpty()) {
                synchronized (this) { separately = why; }
                all.forEach(one -> one.answer.complete(new Answer(false, null)));
                return;
            }
            List<HttpResponse> answers = client.sendAll.apply(all.stream().map(Held::request).toList());
            String version = answers.stream().filter(Objects::nonNull).map(HttpResponse::httpVersion).filter(Objects::nonNull).findFirst().orElse("");
            synchronized (this) { batch = all.size() + " requests left together in one batch" + (version.isBlank() ? "" : " over " + version); }
            for (int i = 0; i < all.size(); i++) all.get(i).answer.complete(new Answer(true, i < answers.size() ? answers.get(i) : null));
        } catch (RuntimeException | Error failed) { // an Error too, or the others would wait forever
            all.forEach(one -> one.answer.completeExceptionally(failed)); // those already answered keep their answer
        }
    }

    private Answer hold(Held mine) {
        List<Held> ready;
        synchronized (this) { held.add(mine); ready = ready(); }
        release(ready);
        try { return mine.answer.get(); }
        catch (InterruptedException stopped) {
            boolean waiting;
            synchronized (this) { waiting = held.remove(mine); }
            if (waiting) gaveUp(true); // nothing of a stopped burst may leave any more
            Thread.currentThread().interrupt();
            throw new HttpTransportException(ExecutionFailureType.CANCELLED, "Stopped", stopped);
        } catch (ExecutionException failed) {
            throw new HttpTransportException(HttpTransportException.classify(failed.getCause()),
                    Objects.requireNonNullElse(failed.getCause().getMessage(), "The batch could not be sent"), failed.getCause());
        }
    }

    private record Held(Client client, HttpRequest request, HttpSendMode mode, String sni, CompletableFuture<Answer> answer) { }
    private record Answer(boolean sent, HttpResponse response) { }

    /** Transport that holds the first request of each call of a burst; every other request passes straight through. */
    static final class Client implements HttpClient {
        private final HttpClient delegate;
        private final IntFunction<String> obstacle;
        private final Function<List<HttpRequest>, List<HttpResponse>> sendAll;

        Client(HttpClient delegate, IntFunction<String> obstacle, Function<List<HttpRequest>, List<HttpResponse>> sendAll) {
            this.delegate = Objects.requireNonNull(delegate); this.obstacle = Objects.requireNonNull(obstacle); this.sendAll = Objects.requireNonNull(sendAll);
        }

        @Override public HttpResponse send(HttpRequest request) { return send(request, null); }

        @Override public HttpResponse send(HttpRequest request, HttpSendMode mode) {
            AtOnce burst = CURRENT.get();
            if (burst == null) return delegate.send(request, mode);
            CURRENT.remove();
            HttpRequest plain = request;
            for (String marker : List.of(SessionManager.ACTOR_HEADER, SessionManager.PWNFOX_HEADER, CallHeaders.BEFORE, CallHeaders.AFTER)) // as RoutingHttpClient: never reaches the target
                if (plain.hasHeader(marker)) plain = plain.withRemovedHeader(marker);
            Answer answer = burst.hold(new Held(this, plain, mode, TransportOptions.sni(), new CompletableFuture<>()));
            if (!answer.sent) return delegate.send(request, mode);
            TransportOptions.recordSent(plain);
            if (answer.response == null) throw new HttpTransportException(ExecutionFailureType.NO_RESPONSE, "No response received from Montoya HTTP send", null);
            return answer.response;
        }

        private String notTogether(List<Held> all) {
            if (all.stream().anyMatch(one -> one.mode == HttpSendMode.PROXY_PIPELINE)) return "the step sends through the proxy pipeline, which has no parallel send";
            if (all.stream().anyMatch(one -> one.sni != null)) return "a target rule sets its own TLS server name, which a batch cannot carry";
            if (all.stream().map(one -> one.request.httpService()).map(to -> to.host() + ":" + to.port() + to.secure()).distinct().count() > 1) return "the calls go to different hosts";
            return obstacle.apply(all.size());
        }
    }
}
