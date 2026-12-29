package dev.nquangit.corestra.shadow;

import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.http.answer.Answer;
import dev.nquangit.corestra.http.answer.AnswerRules;
import dev.nquangit.corestra.http.csrf.ActorCsrf;
import dev.nquangit.corestra.http.diff.DiffIgnoreRules;
import dev.nquangit.corestra.manual.ManualIgnoreRules;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Replays queued requests as every chosen actor: a bounded queue ({@link ShadowConfig#queueSize}; a full queue drops
 * and counts), {@link ShadowConfig#concurrency} workers, a pause of {@link ShadowConfig#hostDelayMillis} between two
 * sends to one host, and pause/resume. A row is added when a request is queued; each actor's result fills its cell.
 */
public final class ShadowEngine implements AutoCloseable {
    /** Renders the request an actor sends; throws with a readable reason when the actor cannot send. */
    @FunctionalInterface
    public interface Preparer {
        ShadowRequest prepare(String actorId, ShadowRequest original);

        /** {@link #prepare}, with what the CSRF fields hold; the answer goes to {@link #received}. */
        default Prepared fitted(String actorId, ShadowRequest original) {
            return new Prepared(prepare(actorId, original), ActorCsrf.Fit.of(null));
        }

        /** The raw answer to a request made by {@link #fitted}. */
        default void received(ActorCsrf.Fit fit, byte[] response) { }

        /** The login page the raw answer redirects to, or blank ({@link ActorCsrf#loginRedirect}). */
        default String loginRedirect(ActorCsrf.Fit fit, byte[] response) { return ""; }
    }

    /** A request ready to be sent as an actor. */
    public record Prepared(ShadowRequest request, ActorCsrf.Fit csrf) { }

    /** Sends one request (marked as Corestra traffic, outside the Session Handler) and returns the raw response. */
    @FunctionalInterface
    public interface Sender {
        byte[] send(ShadowRequest request);
    }

    /** Waits; injectable for tests. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /** Counters shown in the view. */
    public record Stats(int queued, int running, long replayed, long dropped, boolean paused) { }

    private final Supplier<ShadowConfig> config;
    private final Preparer preparer;
    private final Sender sender;
    private final ShadowStore store;
    private final Function<String, String> actorNames;
    private final Clock clock;
    private final Sleeper sleeper;
    private final ThreadPoolExecutor workers;
    private final AtomicInteger queued = new AtomicInteger();
    private final AtomicInteger running = new AtomicInteger();
    private final AtomicLong replayed = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final Map<String, Long> nextSendAt = new HashMap<>();
    private final Object pauseLock = new Object();
    private volatile Supplier<AnswerRules> answers = () -> AnswerRules.NONE;
    private volatile Supplier<List<DiffIgnoreRules.Rule>> ignoredEverywhere = List::of;
    private volatile ManualIgnoreRules comparedWith;
    private final AtomicInteger rulesVersion = new AtomicInteger();
    private volatile boolean paused;
    private volatile boolean closed;

    /**
     * @param actorNames Auth Profile id → name (null when deleted)
     */
    public ShadowEngine(Supplier<ShadowConfig> config, Preparer preparer, Sender sender, ShadowStore store,
                        Function<String, String> actorNames, Clock clock, Sleeper sleeper) {
        this.config = Objects.requireNonNull(config);
        this.preparer = Objects.requireNonNull(preparer);
        this.sender = Objects.requireNonNull(sender);
        this.store = Objects.requireNonNull(store);
        this.actorNames = Objects.requireNonNull(actorNames);
        this.clock = Objects.requireNonNull(clock);
        this.sleeper = Objects.requireNonNull(sleeper);
        AtomicInteger threadNumber = new AtomicInteger();
        workers = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), runnable -> {
            Thread thread = new Thread(runnable, "Corestra Shadow " + threadNumber.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        workers.allowCoreThreadTimeOut(true);
    }

    /**
     * Queues {@code request} (with the live response it got) for every chosen actor. Returns false when it was
     * dropped: queue full, engine closed or no actor chosen.
     */
    public boolean submit(ShadowRequest request, byte[] originalResponse) {
        ShadowConfig current = config.get();
        if (closed || current.actors().isEmpty()) return false;
        if (queued.incrementAndGet() > current.queueSize()) {
            queued.decrementAndGet();
            long count = dropped.incrementAndGet();
            CorestraLog.warn(CorestraLog.Area.SHADOW, "Queue", "Queue full: live request not replayed",
                    CorestraLog.details("Queue size", current.queueSize(), "Dropped so far", count));
            return false;
        }
        List<String> actors = current.actors();
        List<String> names = new ArrayList<>();
        for (String actor : actors) names.add(Objects.requireNonNullElse(actorNames.apply(actor), "(deleted profile)"));
        ShadowStore.Row row = store.add(clock.millis(), request, originalResponse, actors, names);
        resize(current.concurrency());
        try {
            workers.execute(() -> replay(row, request, originalResponse));
        } catch (RuntimeException rejected) { // closed meanwhile
            queued.decrementAndGet();
            dropped.incrementAndGet();
            return false;
        }
        return true;
    }

    private void replay(ShadowStore.Row row, ShadowRequest original, byte[] originalResponse) {
        try {
            awaitResumed();
        } catch (InterruptedException interrupted) {
            queued.decrementAndGet();
            Thread.currentThread().interrupt();
            return;
        }
        queued.decrementAndGet();
        running.incrementAndGet();
        try {
            for (ShadowStore.Result pending : row.results().values()) {
                if (closed || Thread.currentThread().isInterrupted()) return;
                int rules = rulesVersion.get();
                store.update(row.id(), replayAs(pending, original, originalResponse));
                if (rules != rulesVersion.get()) compareKept(rulesVersion.get()); // compared with the older rules, and maybe missed by the pass over the kept rows
            }
            replayed.incrementAndGet();
            CorestraLog.debug(CorestraLog.Area.SHADOW, "Replay", "Replayed " + original.method() + " " + original.url(),
                    () -> CorestraLog.details("Actors", row.results().size()));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            running.decrementAndGet();
        }
    }

    private ShadowStore.Result replayAs(ShadowStore.Result pending, ShadowRequest original, byte[] originalResponse)
            throws InterruptedException {
        Prepared fitted;
        try {
            fitted = preparer.fitted(pending.actorId(), original);
        } catch (RuntimeException failure) {
            CorestraLog.warn(CorestraLog.Area.SHADOW, pending.actorName(), "Not replayed: " + failure.getMessage(), "");
            return failed(pending, null, failure.getMessage());
        }
        ShadowRequest prepared = fitted.request();
        waitForHost(original.host().toLowerCase(java.util.Locale.ROOT));
        byte[] response;
        try {
            response = sender.send(prepared);
        } catch (RuntimeException failure) {
            String reason = Objects.requireNonNullElse(failure.getMessage(), failure.getClass().getSimpleName());
            CorestraLog.warn(CorestraLog.Area.SHADOW, pending.actorName(), "Replay failed: " + reason, "");
            return failed(pending, prepared, reason);
        }
        if (response == null || response.length == 0) return failed(pending, prepared, "no response");
        try {
            preparer.received(fitted.csrf(), response);
        } catch (RuntimeException failure) { // the answer itself is still worth showing
            CorestraLog.warn(CorestraLog.Area.SHADOW, pending.actorName(), "CSRF tokens and cookies of the answer not read: " + failure, "");
        }
        ShadowStore.Compared compared = ShadowStore.compared(originalResponse, response, rules());
        ShadowStore.Marker marker = compared.marker();
        int status = ShadowStore.status(response);
        String stale = fitted.csrf().stale(), doubt = fitted.csrf().doubt();
        Answer answer = answer(prepared.raw(), response);
        boolean refused = ActorCsrf.mayRefuseToken(status) && (answer == null ? marker == ShadowStore.Marker.DIFFERENT && status >= 300
                : marker != ShadowStore.Marker.SAME && answer.is(Answer.Meaning.REFUSED)); // a rule may say "refused" of a 200
        String csrf = !refused || stale.isEmpty() && doubt.isEmpty() ? null : "HTTP " + status + " may be the CSRF check, not access control: "
                + (stale.isEmpty() ? doubt : stale);
        String login = preparer.loginRedirect(fitted.csrf(), response);
        if (!login.isEmpty()) csrf = "answered with a redirect to the login page " + login + ": this user's session may be over, which says nothing about access control";
        return new ShadowStore.Result(pending.actorId(), pending.actorName(), marker,
                ShadowStore.Message.of(prepared.raw(), response), null, csrf, refused && !stale.isEmpty(), answer == null ? "" : answer.words(),
                compared.ignored(), false);
    }

    /** The ignore rules a comparison uses now. */
    public ManualIgnoreRules rules() { return config.get().comparison(ignoredEverywhere.get()); }

    /** Fields ignored in every comparison of the project, beside those of the Shadow settings. */
    public void setIgnoredEverywhere(Supplier<List<DiffIgnoreRules.Rule>> rules) {
        ignoredEverywhere = Objects.requireNonNull(rules);
        comparedWith = rules();
    }

    /** The ignore rules changed: compares the kept answers again on its own thread; a later change takes over. */
    public void rulesChanged() {
        ManualIgnoreRules now = rules(), before = comparedWith;
        comparedWith = now;
        if (before != null && before.userRules().equals(now.userRules()) && before.everywhereRules().equals(now.everywhereRules())) return;
        compareKept(rulesVersion.incrementAndGet());
    }

    private void compareKept(int version) {
        Thread.ofPlatform().daemon().name("Corestra Shadow compare").start(() -> store.compareAgain(rules(), () -> closed || version != rulesVersion.get()));
    }

    /** What the answer rule for this request says, null when none covers it. */
    private Answer answer(byte[] request, byte[] response) {
        var answer = answers.get().read(new String(request, java.nio.charset.StandardCharsets.UTF_8), ShadowStore.status(response),
                new String(response, java.nio.charset.StandardCharsets.UTF_8));
        return answer.ruled() ? answer : null;
    }

    /** What the answers of each host mean; shown beside the marker, never a verdict. */
    public void setAnswerRules(Supplier<AnswerRules> rules) { answers = Objects.requireNonNull(rules); }

    private static ShadowStore.Result failed(ShadowStore.Result pending, ShadowRequest prepared, String reason) {
        return new ShadowStore.Result(pending.actorId(), pending.actorName(), ShadowStore.Marker.FAILED,
                prepared == null ? null : ShadowStore.Message.of(prepared.raw(), null), reason);
    }

    /** Reserves the next send slot of {@code host} and sleeps until it starts. */
    private void waitForHost(String host) throws InterruptedException {
        long delay = config.get().hostDelayMillis();
        if (delay <= 0) return;
        long now = clock.millis();
        long start;
        synchronized (nextSendAt) {
            start = Math.max(now, nextSendAt.getOrDefault(host, 0L));
            nextSendAt.put(host, start + delay);
        }
        if (start > now) sleeper.sleep(start - now);
    }

    private void awaitResumed() throws InterruptedException {
        synchronized (pauseLock) {
            while (paused && !closed) pauseLock.wait();
        }
    }

    private synchronized void resize(int size) {
        if (workers.getMaximumPoolSize() == size) return;
        if (size > workers.getMaximumPoolSize()) {
            workers.setMaximumPoolSize(size);
            workers.setCorePoolSize(size);
        } else {
            workers.setCorePoolSize(size);
            workers.setMaximumPoolSize(size);
        }
    }

    /** Holds queued replays (running ones finish their current actor list). */
    public void pause() {
        paused = true;
        CorestraLog.info(CorestraLog.Area.SHADOW, "Queue", "Shadow replay paused", "");
    }

    public void resume() {
        synchronized (pauseLock) {
            paused = false;
            pauseLock.notifyAll();
        }
        CorestraLog.info(CorestraLog.Area.SHADOW, "Queue", "Shadow replay resumed", "");
    }

    public Stats stats() {
        return new Stats(Math.max(0, queued.get()), running.get(), replayed.get(), dropped.get(), paused);
    }

    /** Stops every worker; queued replays are dropped. */
    @Override
    public void close() {
        closed = true;
        synchronized (pauseLock) { pauseLock.notifyAll(); }
        workers.shutdownNow();
    }
}
