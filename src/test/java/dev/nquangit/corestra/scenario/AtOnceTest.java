package dev.nquangit.corestra.scenario;

import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import dev.nquangit.corestra.integration.HttpTransportException;
import dev.nquangit.corestra.integration.ManualTestMessages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.IntConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ResourceLock("MontoyaObjectFactory")
@Timeout(20)
class AtOnceTest {
    private MontoyaObjectFactory old;
    private final ConcurrentLinkedQueue<String> alone = new ConcurrentLinkedQueue<>(), got = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<List<HttpRequest>> batches = new ConcurrentLinkedQueue<>();
    private String obstacle = "";
    private final AtOnce.Client client = new AtOnce.Client(request -> { alone.add(request.path()); return ManualTestMessages.response("alone"); },
            calls -> obstacle, requests -> {
        batches.add(requests);
        return requests.stream().map(request -> request.path().equals("/lost") ? null : ManualTestMessages.response("for " + request.path())).toList();
    });

    @BeforeEach void setup() { old = ObjectFactoryLocator.FACTORY; ObjectFactoryLocator.FACTORY = ManualTestMessages.factory(); }
    @AfterEach void restore() { ObjectFactoryLocator.FACTORY = old; }

    @Test void allRequestsLeaveInOneBatchAndEachCallGetsItsOwnAnswer() throws Exception {
        AtOnce burst = new AtOnce(3);
        run(burst, 3, i -> got.add(send("/" + i)));
        assertEquals(1, batches.size());
        assertEquals(3, batches.peek().size());
        assertTrue(batches.peek().stream().allMatch(request -> request.headers().isEmpty()), "Corestra's own headers stay here");
        assertEquals(java.util.Set.of("for /0", "for /1", "for /2"), java.util.Set.copyOf(got));
        assertTrue(alone.isEmpty());
        assertEquals("", burst.separately());
        assertTrue(burst.batch().startsWith("3 requests left together in one batch"), burst.batch());
    }

    @Test void aCallThatNeverSendsDoesNotHoldTheOthersAndASecondRequestIsSentAsUsual() throws Exception {
        AtOnce burst = new AtOnce(3);
        run(burst, 3, i -> { if (i > 0) { send("/" + i); send("/again" + i); } });
        assertEquals(2, batches.peek().size());
        assertEquals(java.util.Set.of("/again1", "/again2"), java.util.Set.copyOf(alone));
    }

    @Test void whenABatchIsNotPossibleEachIsSentByItselfAndTheReasonIsKept() throws Exception {
        obstacle = "the throttle allows 1 at a time";
        AtOnce burst = new AtOnce(2);
        run(burst, 2, i -> send("/" + i));
        assertEquals(2, alone.size());
        assertTrue(batches.isEmpty());
        assertEquals(obstacle, burst.separately());
    }

    @Test void aMissingAnswerFailsOnlyItsOwnCall() throws Exception {
        run(new AtOnce(2), 2, i -> {
            try { got.add(send(i == 0 ? "/lost" : "/ok")); } catch (HttpTransportException none) { got.add(none.getMessage()); }
        });
        assertEquals(java.util.Set.of("for /ok", "No response received from Montoya HTTP send"), java.util.Set.copyOf(got));
    }

    @Test void anErrorInTheBatchReachesEveryCallInsteadOfHangingThem() throws Exception {
        var broken = new AtOnce.Client(request -> null, calls -> "", requests -> { throw new NoSuchMethodError("sendRequests"); });
        run(new AtOnce(2), 2, i -> {
            try { broken.send(ManualTestMessages.request(ManualTestMessages.service("api.test", 443, true), "POST", "/" + i, List.of(), "")); }
            catch (HttpTransportException failed) { got.add(failed.getMessage()); }
        });
        assertEquals(List.of("sendRequests", "sendRequests"), List.copyOf(got));
    }

    @Test void stoppingWhileRequestsAreHeldSendsNothing() throws Exception {
        AtOnce burst = new AtOnce(3); // the third call never comes
        List<Thread> threads = start(burst, 2, i -> { try { send("/" + i); } catch (HttpTransportException stopped) { got.add("stopped"); } });
        while (threads.stream().anyMatch(thread -> thread.getState() != Thread.State.WAITING)) Thread.sleep(5);
        threads.forEach(Thread::interrupt);
        for (Thread thread : threads) thread.join();
        assertEquals(List.of("stopped", "stopped"), List.copyOf(got));
        assertTrue(batches.isEmpty() && alone.isEmpty());
    }

    private String send(String path) {
        HttpRequest request = ManualTestMessages.request(ManualTestMessages.service("api.test", 443, true), "POST", path, List.of(ManualTestMessages.header("X-Corestra-Before", "k a = b")), "");
        HttpResponse response = client.send(request);
        return response.bodyToString();
    }

    private static void run(AtOnce burst, int calls, IntConsumer call) throws InterruptedException {
        for (Thread thread : start(burst, calls, call)) thread.join();
    }

    private static List<Thread> start(AtOnce burst, int calls, IntConsumer call) {
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < calls; i++) {
            int at = i;
            Thread thread = new Thread(() -> burst.join(() -> { call.accept(at); return null; }));
            thread.start();
            threads.add(thread);
        }
        return threads;
    }
}
