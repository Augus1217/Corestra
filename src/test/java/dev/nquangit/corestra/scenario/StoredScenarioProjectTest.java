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
        project.saveTest(test("s", bound));
        full = "the project file is full";
        String reason = assertThrows(IllegalStateException.class, () -> project.saveTest(test("s", bound.withLimits(60, 0)))).getMessage();
        assertTrue(reason.contains("the project file is full"), reason);
        assertThrows(IllegalStateException.class, () -> project.saveFunction(new ProjectFunction("new", "New", "f", Map.of(), Map.of())));
        assertThrows(IllegalStateException.class, () -> project.deleteFunction("fn"));
        assertEquals(bound, project.test("s").orElseThrow().setup());
        assertEquals(List.of(PAY), project.functions());

        full = null;
        project.saveTest(test("other", ScenarioSetup.empty().withLimits(7, 0)));
        StoredScenarioProject again = new StoredScenarioProject(persistence());
        assertEquals(bound, again.test("s").orElseThrow().setup(), "a later save does not bring the failed one along");
        assertEquals(List.of(PAY), again.functions());
    }

    @Test
    void readingDoesNotWaitForASaveThatTakesLong() throws Exception {
        project.saveFunction(PAY);
        storing = new CountDownLatch(1);
        goOn = new CountDownLatch(1);
        CompletableFuture<Void> save = CompletableFuture.runAsync(() -> project.saveTest(test("s", ScenarioSetup.empty().withLimits(60, 0))));
        assertTrue(storing.await(5, TimeUnit.SECONDS));
        assertEquals(List.of(PAY), CompletableFuture.supplyAsync(project::functions).get(2, TimeUnit.SECONDS));
        assertEquals(List.of(), CompletableFuture.supplyAsync(project::tests).get(2, TimeUnit.SECONDS), "not stored yet");
        goOn.countDown();
        save.get(5, TimeUnit.SECONDS);
        assertEquals(60, project.test("s").orElseThrow().setup().maxRequests());
    }

    @Test
    void whatAnImportOrACleanWroteIsReadAgain() {
        project.saveTest(test("s", ScenarioSetup.empty().withLimits(60, 0)));
        String imported = data.get(StoredScenarioProject.STORAGE_KEY).replace("60", "777");
        data.put(StoredScenarioProject.STORAGE_KEY, imported);
        assertEquals(777, project.test("s").orElseThrow().setup().maxRequests());
        project.saveFunction(PAY);
        assertEquals(777, new StoredScenarioProject(persistence()).test("s").orElseThrow().setup().maxRequests(), "and kept by the next save");
        data.clear();
        assertEquals(List.of(), project.functions());
    }

    @Test
    void whatTheListsOfARunGaveIsKeptWithTheRunBeforeIt() {
        ScenarioRunner.Summary done = new ScenarioRunner.Summary(ScenarioRunner.End.DONE, 0, 0, "");
        ScenarioRun first = new ScenarioRun(5, done, List.of(), Map.of(), "", Map.of("each(a.ids)", List.of("1", "2")));
        project.saveRun("t", new ScenarioRun(9, done, List.of(), Map.of(), "", Map.of("each(a.ids)", List.of("2")), first.lastLists()));
        ScenarioRun read = new StoredScenarioProject(persistence()).lastRun("t").orElseThrow();
        assertEquals(List.of("2"), read.lists().get("each(a.ids)"));
        assertEquals(first.lastLists(), read.listsBefore()); assertEquals(5, read.withoutTexts().doubted("x").listsBefore().at());
        assertEquals(9, read.lastLists().at());
        assertEquals(5, new ScenarioRun(12, done, List.of(), Map.of(), "", Map.of(), first.lastLists()).lastLists().at(), "a run that read none does not forget them");
    }

    @Test
    void everySetupOfAnOlderVersionBecomesATestThatKeepsItsRun() {
        data.put(StoredScenarioProject.STORAGE_KEY, "{\"functions\":[],\"setups\":{\"a\":{\"me\":\"x\"},\"ran\":{},\"untouched\":{}}}");
        ScenarioRun run = new ScenarioRun(5, new ScenarioRunner.Summary(ScenarioRunner.End.DONE, 0, 0, ""), List.of(), Map.of());
        new StoredScenarioProject(persistence()).saveRun("ran", run);
        assertEquals(List.of("a", "ran"), project.tests().stream().map(ScenarioTest::id).toList(), "nothing was ever filled in or run for the third");
        assertEquals("a", project.test("a").orElseThrow().scenarioId());
        assertEquals("x", project.test("a").orElseThrow().setup().me());
        assertTrue(project.lastRun("ran").isPresent());

        project.saveTest(project.test("a").orElseThrow().withSetup(ScenarioSetup.empty().withPeople("y", "")));
        assertTrue(!data.get(StoredScenarioProject.STORAGE_KEY).contains("setups"), data.get(StoredScenarioProject.STORAGE_KEY));
        StoredScenarioProject again = new StoredScenarioProject(persistence());
        assertEquals("y", again.test("a").orElseThrow().setup().me());
        assertEquals(2, again.tests().size());
    }

    @Test
    void aScenarioHasAsManyTestsAsTheUserWantsAndEachIsDeletedWithItsRun() {
        Scenario scenario = Scenario.create("s", "Swap");
        ScenarioSetup bound = ScenarioSetup.empty().withFunctions(Map.of("act", new ScenarioSetup.Passed("fn", Map.of())));
        project.save(List.of(PAY), List.of(new ScenarioTest("1", "s", scenario, bound), new ScenarioTest("2", "s", scenario, bound)));
        project.saveRun("1", new ScenarioRun(5, new ScenarioRunner.Summary(ScenarioRunner.End.DONE, 0, 0, ""), List.of(), Map.of()));
        assertEquals(scenario, new StoredScenarioProject(persistence()).test("2").orElseThrow().scenario());
        project.deleteTest("1");
        assertEquals(List.of("2"), project.tests().stream().map(ScenarioTest::id).toList());
        assertTrue(project.lastRun("1").isEmpty());
        project.deleteFunction("fn");
        assertEquals(bound, project.test("2").orElseThrow().setup(), "the test can say that its function is gone");
    }

    @Test
    void aScenarioCopyOfANewerVersionCostsOnlyThatCopy() {
        Scenario scenario = Scenario.create("s", "Swap").withRules(List.of(Scenario.Rule.change("f", "v", Scenario.Compare.AT_MOST, "0", null)));
        project.save(List.of(PAY), List.of(new ScenarioTest("1", "s", scenario, ScenarioSetup.empty().withPeople("x", "")), new ScenarioTest("2", "s", Scenario.create("s", "Swap"), null)));
        data.compute(StoredScenarioProject.STORAGE_KEY, (key, text) -> text.replaceFirst("\"must\"\\s*:\\s*\"at-most\"", "\"must\":\"SOMEBODY\""));
        assertTrue(data.get(StoredScenarioProject.STORAGE_KEY).contains("SOMEBODY"), data.get(StoredScenarioProject.STORAGE_KEY));
        StoredScenarioProject again = new StoredScenarioProject(persistence());
        assertEquals("x", again.test("1").orElseThrow().setup().me());
        assertEquals(null, again.test("1").orElseThrow().scenario());
        assertEquals("Swap", again.test("2").orElseThrow().scenario().name());
        assertEquals(1, again.functions().size());
        assertTrue(data.get(StoredScenarioProject.STORAGE_KEY + ".quarantine").contains("SOMEBODY"), "the next save is without the copy");
        assertTrue(data.containsKey(StoredScenarioProject.STORAGE_KEY));
    }

    private static ScenarioTest test(String id, ScenarioSetup setup) { return new ScenarioTest(id, "scenario", null, setup); }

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
