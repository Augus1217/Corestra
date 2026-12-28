package dev.nquangit.corestra.scenario;

import burp.api.montoya.persistence.PersistedObject;
import burp.api.montoya.persistence.Persistence;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What is read back is what is stored, also while a save fails or takes long. */
class StoredScenarioProjectTest {
    private static final ProjectFunction PAY = new ProjectFunction("fn", "Pay", "f", Map.of(), Map.of());
    private final Map<String, String> data = new ConcurrentHashMap<>();
    private volatile String full;
    private volatile CountDownLatch storing, goOn;
    private final StoredScenarioProject project = new StoredScenarioProject(persistence());

    @Test
    void aSaveThatFailsChangesNothingAndSaysWhy() {
        ScenarioSetup bound = ScenarioSetup.empty().withFunctions(Map.of("act", new ScenarioSetup.Passed("fn", Map.of())));
        project.saveFunction(PAY);
        project.saveSetup("s", bound);
        full = "the project file is full";
        String reason = assertThrows(IllegalStateException.class, () -> project.saveSetup("s", bound.withLimits(60, 0))).getMessage();
        assertTrue(reason.contains("the project file is full"), reason);
        assertThrows(IllegalStateException.class, () -> project.saveFunction(new ProjectFunction("new", "New", "f", Map.of(), Map.of())));
        assertThrows(IllegalStateException.class, () -> project.deleteFunction("fn"));
        assertEquals(bound, project.setup("s"));
        assertEquals(List.of(PAY), project.functions());

        full = null;
        project.saveSetup("other", ScenarioSetup.empty().withLimits(7, 0));
        StoredScenarioProject again = new StoredScenarioProject(persistence());
        assertEquals(bound, again.setup("s"), "a later save does not bring the failed one along");
        assertEquals(List.of(PAY), again.functions());
    }

    @Test
    void readingDoesNotWaitForASaveThatTakesLong() throws Exception {
        project.saveFunction(PAY);
        storing = new CountDownLatch(1);
        goOn = new CountDownLatch(1);
        CompletableFuture<Void> save = CompletableFuture.runAsync(() -> project.saveSetup("s", ScenarioSetup.empty().withLimits(60, 0)));
        assertTrue(storing.await(5, TimeUnit.SECONDS));
        assertEquals(List.of(PAY), CompletableFuture.supplyAsync(project::functions).get(2, TimeUnit.SECONDS));
        assertEquals(ScenarioSetup.empty(), CompletableFuture.supplyAsync(() -> project.setup("s")).get(2, TimeUnit.SECONDS), "not stored yet");
        goOn.countDown();
        save.get(5, TimeUnit.SECONDS);
        assertEquals(60, project.setup("s").maxRequests());
    }

    @Test
    void whatAnImportOrACleanWroteIsReadAgain() {
        project.saveSetup("s", ScenarioSetup.empty().withLimits(60, 0));
        String imported = data.get(StoredScenarioProject.STORAGE_KEY).replace("60", "777");
        data.put(StoredScenarioProject.STORAGE_KEY, imported);
        assertEquals(777, project.setup("s").maxRequests());
        project.saveFunction(PAY);
        assertEquals(777, new StoredScenarioProject(persistence()).setup("s").maxRequests(), "and kept by the next save");
        data.clear();
        assertEquals(List.of(), project.functions());
    }

    private Persistence persistence() {
        PersistedObject stored = (PersistedObject) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PersistedObject.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getString" -> data.get((String) args[0]);
            case "setString" -> {
                if (storing != null) { storing.countDown(); goOn.await(); }
                if (full != null) throw new IllegalStateException(full);
                data.put((String) args[0], (String) args[1]);
                yield null;
            }
            case "deleteString" -> { data.remove((String) args[0]); yield null; }
            default -> null;
        });
        return (Persistence) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Persistence.class}, (proxy, method, args) -> method.getName().equals("extensionData") ? stored : null);
    }
}
