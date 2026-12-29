package dev.nquangit.corestra.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.nquangit.corestra.access.evaluate.OwnerDiff;
import dev.nquangit.corestra.access.retest.RetestBaselineStore;
import dev.nquangit.corestra.manual.ManualIgnoreRules;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Keys stored outside the section documents (ignore rules, retest baselines) and the newer settings travel with a project file. */
class ProjectExtrasExportTest {
    private final ProjectSerializer serializer = new ProjectSerializer(new FlowSerializer());

    private static ProjectDocument doc(Map<String, String> extras, ProjectSettings settings) {
        ProjectDocument base = new ProjectDocument(1, ProjectMetadata.createNew(), List.of());
        return new ProjectDocument(1, base.metadata(), settings, List.of(), base.accessWorkspace(), List.of(), null,
                Map.of(), List.of()).withExtras(extras);
    }

    @Test void aDocumentOfANewerVersionIsNamedInThePreview() {
        ProjectSerializer.ParsedProject file = serializer.readProject("{\"schemaVersion\":1,\"extras\":{\"corestra.of.tomorrow\":{}}}");
        var plan = new ProjectImportService(serializer).plan(file, doc(Map.of(), ProjectSettings.defaults()), Map.of());
        assertTrue(plan.results().get(ProjectSection.EXTRAS).warnings().stream().anyMatch(note -> note.contains("corestra.of.tomorrow")), plan.toString());
    }

    @Test void aListOfRulesThisVersionCannotReadLeavesTheLocalOneAlone() {
        String key = dev.nquangit.corestra.http.diff.IgnoredEverywhere.STORAGE_KEY, mine = "[{\"where\":\"JSON_PATH\",\"pattern\":\"$.a\",\"builtIn\":false}]";
        for (var mode : ProjectImportService.Mode.values()) if (mode != ProjectImportService.Mode.KEEP) for (String theirs : List.of("[{\"where\":\"XPATH\",\"pattern\":\"//a\"}]", "{\"rules\":[]}")) {
            var plan = new ProjectImportService(serializer).plan(serializer.readProject("{\"schemaVersion\":1,\"extras\":{\"" + key + "\":" + theirs + "}}"), doc(Map.of(key, mine), ProjectSettings.defaults()), Map.of(ProjectSection.EXTRAS, mode));
            assertTrue(plan.merged().extras().get(key).contains("$.a"), plan.merged().extras().toString());
            assertTrue(plan.results().get(ProjectSection.EXTRAS).warnings().getFirst().contains("cannot be read by this version"));
        }
    }

    @Test void extrasRoundTripAndOnlyKnownKeysAreRead() throws Exception {
        Map<String, String> extras = Map.of(
                OwnerDiff.STORAGE_KEY, "[{\"where\":\"HEADER\",\"pattern\":\"Date\"}]",
                RetestBaselineStore.STORAGE_KEY, "[{\"name\":\"b1\"}]",
                dev.nquangit.corestra.http.diff.IgnoredEverywhere.STORAGE_KEY, "[{\"where\":\"JSON_PATH\",\"pattern\":\"$.t\"}]",
                ManualIgnoreRules.STORAGE_KEY, "[{\"where\":\"JSON_KEY\",\"pattern\":\"ts\"}]");
        String json = serializer.serializeProject(doc(extras, ProjectSettings.defaults()));
        var parsed = serializer.readProject(json);
        assertTrue(parsed.importable().contains(ProjectSection.EXTRAS));
        ObjectMapper m = new ObjectMapper();
        assertEquals(extras.keySet(), parsed.document().extras().keySet());
        extras.forEach((k, v) -> {
            try { assertEquals(m.readTree(v), m.readTree(parsed.document().extras().get(k))); }
            catch (Exception e) { throw new AssertionError(e); }
        });

        // A file must never write arbitrary project keys.
        var hostile = serializer.readProject("{\"schemaVersion\":1,\"extras\":{\"corestra.flows.document\":{}}}");
        assertTrue(hostile.document().extras().isEmpty());
    }

    @Test void mergeAddsAndReplaceRemovesExtras() {
        var local = doc(Map.of(OwnerDiff.STORAGE_KEY, "[1]"), ProjectSettings.defaults());
        var file = serializer.readProject(serializer.serializeProject(doc(Map.of(RetestBaselineStore.STORAGE_KEY, "[2]"),
                ProjectSettings.defaults())));
        var service = new ProjectImportService(serializer);

        var merged = service.plan(file, local, Map.of(ProjectSection.EXTRAS, ProjectImportService.Mode.MERGE)).merged();
        assertEquals(Map.of(OwnerDiff.STORAGE_KEY, "[1]", RetestBaselineStore.STORAGE_KEY, "[2]"), merged.extras());
        var replaced = service.plan(file, local, Map.of(ProjectSection.EXTRAS, ProjectImportService.Mode.REPLACE)).merged();
        assertEquals(Map.of(RetestBaselineStore.STORAGE_KEY, "[2]"), replaced.extras());
    }

    @Test void shadowAndThrottleSettingsRoundTrip() throws Exception {
        ObjectMapper m = new ObjectMapper();
        var tree = (com.fasterxml.jackson.databind.node.ObjectNode) m.valueToTree(ProjectSettings.defaults());
        tree.set("shadow", m.readTree("{\"enabled\":true}"));
        tree.set("throttle", m.readTree("{\"enabled\":true}"));
        var root = m.createObjectNode().put("schemaVersion", 1);
        root.set("settings", tree);
        ProjectSettings read = serializer.readProject(root).document().settings();
        var back = serializer.readProject(serializer.serializeProject(doc(Map.of(), read))).document().settings();
        assertEquals(read, back);
        assertEquals(m.valueToTree(read).get("shadow"), m.valueToTree(back).get("shadow"));
        assertNotNull(m.valueToTree(back).get("throttle"));
    }

    @Test void mergeKeepsLocalItemsInsideEachDocument() {
        var local = doc(Map.of(RetestBaselineStore.STORAGE_KEY, "[{\"id\":\"b1\"},{\"id\":\"b2\"},{\"id\":\"b3\"}]",
                OwnerDiff.STORAGE_KEY, "[{\"where\":\"HEADER\",\"pattern\":\"Date\"}]"), ProjectSettings.defaults());
        var file = serializer.readProject(serializer.serializeProject(doc(Map.of(
                RetestBaselineStore.STORAGE_KEY, "[{\"id\":\"b3\"},{\"id\":\"b9\"}]",
                OwnerDiff.STORAGE_KEY, "[{\"where\":\"HEADER\",\"pattern\":\"Date\"},{\"where\":\"HEADER\",\"pattern\":\"X-Req\"}]"),
                ProjectSettings.defaults())));
        var plan = new ProjectImportService(serializer).plan(file, local, Map.of(ProjectSection.EXTRAS, ProjectImportService.Mode.MERGE));

        assertEquals("[{\"id\":\"b1\"},{\"id\":\"b2\"},{\"id\":\"b3\"},{\"id\":\"b9\"}]",
                plan.merged().extras().get(RetestBaselineStore.STORAGE_KEY));
        assertEquals("[{\"where\":\"HEADER\",\"pattern\":\"Date\"},{\"where\":\"HEADER\",\"pattern\":\"X-Req\"}]",
                plan.merged().extras().get(OwnerDiff.STORAGE_KEY));
        assertEquals("2 new · 2 unchanged", plan.results().get(ProjectSection.EXTRAS).summary());
    }

    @Test void scenarioFunctionsMergeOneByOneAndFollowACopiedFlow() throws Exception {
        String key = dev.nquangit.corestra.scenario.StoredScenarioProject.STORAGE_KEY;
        ObjectMapper m = new ObjectMapper();
        var local = new ProjectDocument(1, ProjectMetadata.createNew(), ProjectSettings.defaults(), List.of(flow("f", "mine")),
                dev.nquangit.corestra.access.workspace.AccessWorkspace.empty(), List.of(), null, Map.of(), List.of())
                .withExtras(Map.of(key, "{\"functions\":[{\"id\":\"a\",\"name\":\"mine\",\"flowId\":\"f\"}],\"setups\":{\"s1\":{\"me\":\"x\"}},\"tests\":[{\"id\":\"t1\",\"scenarioId\":\"s\"}]}"));
        var other = new ProjectDocument(1, ProjectMetadata.createNew(), ProjectSettings.defaults(), List.of(flow("f", "theirs")),
                dev.nquangit.corestra.access.workspace.AccessWorkspace.empty(), List.of(), null, Map.of(), List.of())
                .withExtras(Map.of(key, "{\"functions\":[{\"id\":\"b\",\"name\":\"theirs\",\"flowId\":\"f\"}],\"setups\":{\"s2\":{\"me\":\"y\"}},\"tests\":[{\"id\":\"t2\",\"scenarioId\":\"s\"}]}"));
        var file = serializer.readProject(serializer.serializeProject(other));

        var merged = new ProjectImportService(serializer, () -> 1L, () -> "copy").plan(file, local, Map.of(
                ProjectSection.FLOWS, ProjectImportService.Mode.MERGE, ProjectSection.EXTRAS, ProjectImportService.Mode.MERGE)).merged();

        var stored = m.readTree(merged.extras().get(key));
        assertEquals(List.of("a", "b"), stored.get("functions").findValuesAsText("id"));
        assertEquals(List.of("f", "copy"), stored.get("functions").findValuesAsText("flowId"), "the imported function calls the imported flow");
        assertEquals(List.of("t1", "s1", "t2", "s2"), stored.get("tests").findValuesAsText("id"), "setups of an older version are tests by now");
        assertEquals("x", stored.at("/tests/1/setup/me").asText());
        assertEquals("y", stored.at("/tests/3/setup/me").asText());
    }

    @Test void aPartOfAFlowStaysAPartWhenItsFlowIsImportedAsACopy() throws Exception {
        String key = dev.nquangit.corestra.scenario.StoredScenarioProject.STORAGE_KEY;
        java.util.function.Function<String, dev.nquangit.corestra.flow.FlowDefinition> flow = name -> new dev.nquangit.corestra.flow.FlowDefinition("f", name, "", true, java.util.stream.Stream.of("s1", "s2", "s3").map(id ->
                new dev.nquangit.corestra.flow.FlowStep(id, name + id, true, "", new dev.nquangit.corestra.flow.StoredRequestTemplate("POST", "https", "shop.test", 443, "/", List.of(), ""), List.of(), List.of(), List.of(), dev.nquangit.corestra.flow.FlowStep.StepErrorStrategy.FAIL_FLOW)).toList(), null, null, null);
        java.util.function.Function<String, ProjectDocument> project = name -> new ProjectDocument(1, ProjectMetadata.createNew(), ProjectSettings.defaults(), List.of(flow.apply(name)),
                dev.nquangit.corestra.access.workspace.AccessWorkspace.empty(), List.of(), null, Map.of(), List.of());
        var file = serializer.readProject(serializer.serializeProject(project.apply("theirs").withExtras(Map.of(key, "{\"functions\":[{\"id\":\"b\",\"name\":\"Pay\",\"flowId\":\"f\",\"from\":\"s2\",\"to\":\"s3\"}]}"))));
        var merged = new ProjectImportService(serializer).plan(file, project.apply("mine"), Map.of(ProjectSection.FLOWS, ProjectImportService.Mode.MERGE, ProjectSection.EXTRAS, ProjectImportService.Mode.MERGE)).merged();
        var function = new ObjectMapper().treeToValue(new ObjectMapper().readTree(merged.extras().get(key)).at("/functions/0"), dev.nquangit.corestra.scenario.ProjectFunction.class);
        var copy = merged.flows().stream().filter(each -> each.id().equals(function.flowId())).findFirst().orElseThrow();
        assertNotEquals("f", copy.id());
        assertEquals("", function.partProblem(copy));
        assertEquals(" · steps 2–3", function.part(copy));
    }

    /** The project was opened with this version and saved since; the file is from the one before. */
    @Test void aFileFromBeforeTestsExistedMeetsTheTestsItBecame() throws Exception {
        String key = dev.nquangit.corestra.scenario.StoredScenarioProject.STORAGE_KEY;
        String old = "{\"functions\":[],\"setups\":{\"s1\":{\"me\":\"x\"},\"never\":{}}}";
        String now = new ObjectMapper().writeValueAsString(dev.nquangit.corestra.scenario.StoredScenarioProject.withTests(new ObjectMapper().readTree(old)));
        for (boolean fileIsOld : List.of(true, false)) {
            var plan = new ProjectImportService(serializer).plan(serializer.readProject(serializer.serializeProject(doc(Map.of(key, fileIsOld ? old : now), ProjectSettings.defaults()))), doc(Map.of(key, fileIsOld ? now : old), ProjectSettings.defaults()), Map.of(ProjectSection.EXTRAS, ProjectImportService.Mode.MERGE));
            var tests = new ObjectMapper().readTree(plan.merged().extras().get(key)).get("tests");
            assertEquals(List.of("s1"), tests.findValuesAsText("id"));
            assertEquals("x", tests.at("/0/setup/me").asText());
            assertEquals("2 unchanged", plan.results().get(ProjectSection.EXTRAS).summary());
        }
    }

    private static dev.nquangit.corestra.flow.FlowDefinition flow(String id, String name) {
        return new dev.nquangit.corestra.flow.FlowDefinition(id, name, "", true, List.of(), null, null, null);
    }

    @Test void undoRefusesAndKeepsTheSnapshotWhenASavedSectionCannotBeRead() {
        Map<String, String> holder = new java.util.HashMap<>();
        ProjectImportService.UndoStore undo = new ProjectImportService.UndoStore() {
            @Override public String load() { return holder.get("u"); }
            @Override public void save(String snapshot) { holder.put("u", snapshot); }
            @Override public void clear() { holder.remove("u"); }
        };
        holder.put("u", "{\"at\":1,\"sections\":[\"EXTRAS\",\"WATCHES\"],\"project\":{\"schemaVersion\":1,"
                + "\"extras\":{},\"watches\":\"not a list\"}}");
        java.util.List<java.util.Set<ProjectSection>> writes = new java.util.ArrayList<>();
        ProjectImportService.Workspace workspace = new ProjectImportService.Workspace() {
            @Override public ProjectDocument current() { return doc(Map.of(), ProjectSettings.defaults()); }
            @Override public void write(ProjectDocument document, java.util.Set<ProjectSection> sections) { writes.add(sections); }
        };
        var failure = assertThrows(IllegalStateException.class, () -> new ProjectImportService(serializer).undo(workspace, undo));
        assertTrue(failure.getMessage().contains(ProjectSection.WATCHES.label()), failure.getMessage());
        assertTrue(writes.isEmpty(), "nothing is written");
        assertNotNull(holder.get("u"), "the snapshot is kept");
    }
}
