package dev.nquangit.corestra.manual;

import burp.api.montoya.persistence.PersistedObject;
import dev.nquangit.corestra.flow.*;
import org.junit.jupiter.api.*;

import java.util.*;

import static dev.nquangit.corestra.integration.ManualTestMessages.proxy;
import static org.junit.jupiter.api.Assertions.*;

class ManualVersionStoreTest {
    private final Map<String, String> data = new LinkedHashMap<>();
    private final PersistedObject stored = proxy(PersistedObject.class, (p, m, a) -> switch (m.getName()) {
        case "getString" -> data.get(a[0]);
        case "setString" -> { data.put((String) a[0], (String) a[1]); yield null; }
        case "deleteString" -> { data.remove(a[0]); yield null; }
        case "stringKeys" -> new LinkedHashSet<>(data.keySet());
        default -> null;
    });
    private final ManualVersionStore store = new ManualVersionStore(stored);

    @AfterEach void close() { store.close(); }

    private static StoredRequestTemplate request(String body) {
        return new StoredRequestTemplate("POST", "https", "api.test", 443, "/x", List.of("X-A: 1"), body);
    }
    private static FlowStep step(String id, String body) {
        return new FlowStep(id, id, true, "", request(body), List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW);
    }
    private static FlowDefinition flow(FlowStep... steps) { return new FlowDefinition("f", "Flow", "", true, List.of(steps), null, null, null); }

    @Test void theFirstEditKeepsTheWholeFlowOnce() {
        store.keepFirst(flow(step("a", "1"), step("b", "1")), "a");
        store.keepFirst(flow(step("a", "broken"), step("b", "1")), "b"); // the second edit changes nothing in v1
        var history = store.history("f");
        assertEquals(1, history.versions().size());
        assertEquals("1", history.versions().getFirst().requests().get("a").body());
        assertEquals(1, history.base("b").orElseThrow().number());
    }

    @Test void aRequestAddedLaterJoinsTheOldestVersionAtItsFirstEdit() {
        store.keepFirst(flow(step("a", "1")), "a");
        store.save(flow(step("a", "2")));
        store.keepFirst(flow(step("a", "2"), step("new", "n")), "new");
        assertEquals("n", store.history("f").versions().getFirst().requests().get("new").body());
        assertEquals(1, store.history("f").base("new").orElseThrow().number());
        assertEquals(Set.of("new"), store.history("f").versions().getFirst().later());
        assertEquals(2, store.history("f").base("a").orElseThrow().number());
    }

    @Test void numbersAreNeverUsedTwiceAndADeletedVersionComesBack() {
        store.keepFirst(flow(step("a", "1")), "a");
        assertEquals(2, store.save(flow(step("a", "2"))).number());
        var three = store.save(flow(step("a", "3")));
        Runnable undo = store.delete("f", 3);
        assertEquals(2, store.history("f").base("a").orElseThrow().number(), "the request now counts from the version before");
        assertEquals(4, store.save(flow(step("a", "4"))).number());
        undo.run();
        assertEquals(List.of(1, 2, 3, 4), store.history("f").versions().stream().map(ManualVersionStore.Version::number).toList());
        assertEquals(4, store.history("f").base("a").orElseThrow().number(), "saved since: the undo leaves it");
        assertEquals(three, store.history("f").version(3).orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> store.delete("f", 1), "the first version stays");
    }

    @Test void everythingComesBackAfterAReloadAndEqualRequestsAreWrittenOnce() {
        String big = "x".repeat(10_000);
        var binary = new StoredRequestTemplate("POST", "https", "api.test", 8443, "/up", List.of(), "\u00ff\u0000", "HTTP/2", new byte[]{(byte) 0xff, 0});
        var steps = new FlowStep[]{step("a", big), step("b", "1").withRequestTemplate(binary)};
        store.keepFirst(flow(steps), "a");
        store.save(flow(steps[0], step("b", "2")));
        store.rename("f", 2, " Clean ");
        store.setBases("f", Map.of("a", 1));
        store.flush();
        assertEquals(1, data.get(ManualVersionStore.STORAGE_KEY).split(big, -1).length - 1);
        try (var again = new ManualVersionStore(stored)) {
            assertEquals(store.history("f"), again.history("f"));
            assertEquals("v2 · Clean", again.history("f").version(2).orElseThrow().label());
            assertArrayEquals(binary.rawBody(), again.history("f").version(1).orElseThrow().requests().get("b").rawBody());
        }
    }

    @Test void versionsGoWithTheirFlowAndTheKeyWithTheLastOne() {
        store.keepFirst(flow(step("a", "1")), "a");
        store.flush();
        assertTrue(data.containsKey(ManualVersionStore.STORAGE_KEY));
        store.remove("other");
        assertFalse(store.history("f").versions().isEmpty());
        store.remove("f");
        store.flush();
        assertFalse(data.containsKey(ManualVersionStore.STORAGE_KEY));
        assertTrue(store.history("f").versions().isEmpty());
    }

    @Test void aHostLineTheEditorAddsIsNoChange() {
        var captured = request("1");
        var typed = ManualRequestCodec.parse(ManualRequestCodec.origin(captured), ManualRequestCodec.format(captured), captured);
        assertNotEquals(captured, typed);
        assertTrue(ManualRequestCodec.same(captured, typed));
        assertFalse(ManualRequestCodec.same(captured, request("2")));
        assertTrue(ManualRequestCodec.same(request("ế"), request(dev.nquangit.corestra.http.WireText.of("ế"))), "typed and read back from the editor");
        assertFalse(ManualRequestCodec.same(captured, new StoredRequestTemplate("POST", "http", "api.test", 443, "/x", List.of("X-A: 1"), "1")));
    }
}
