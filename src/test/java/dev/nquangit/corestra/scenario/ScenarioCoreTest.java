package dev.nquangit.corestra.scenario;

import burp.api.montoya.persistence.PersistedObject;
import burp.api.montoya.persistence.Persistence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ScenarioCoreTest {
    @TempDir Path temp;

    @Test void validatesMissingArgumentsAndUnknownTemplates() {
        var scenario = new Scenario("scenario", 1, "sample", "Sample", "",
                List.of(new Scenario.Fn("transfer", List.of("amount"), List.of("value"), "")), List.of(),
                List.of(Scenario.Block.call("transfer", Scenario.Who.ME, Map.of())),
                List.of(Scenario.Rule.change("transfer", "value", Scenario.Compare.AT_MOST, "{{x}}", Scenario.When.ALWAYS)));
        var problems = ScenarioPlanner.problems(scenario);
        assertTrue(problems.stream().anyMatch(p -> p.contains("amount")));
        assertTrue(problems.stream().anyMatch(p -> p.contains("x")));
    }

    @Test void expandsRangesAndRoundingEdges() {
        assertEquals(List.of("1", "1.25", "1.5"), ScenarioPlanner.values("1..1.5 step .25", Map.of()));
        assertEquals(List.of("1000", "253", "378", "505", "630", "757", "882"),
                ScenarioPlanner.values("1000, rounding(100, 25200, 0.01)", Map.of()));
        assertEquals(List.of(""), ScenarioPlanner.values("\"\"", Map.of()));
    }

    @Test void quotesBracketsAndLinesKeepAValueWhole() {
        assertEquals(List.of("1,000", "say \"hi\"", "O'Brien", "[1, 2]", "{\"a\": 1, \"b\": 2}", "../1", "x"), ScenarioPlanner.values("\"1,000\", 'say \"hi\"', O'Brien, [1, 2], {\"a\": 1, \"b\": 2},\n../1\nx", Map.of()));
        assertEquals(List.of("A".repeat(300)), ScenarioPlanner.values("long(300)", Map.of()));
        assertEquals(List.of(true, false), ScenarioPlanner.items("\"null\", null", Map.of()).stream().map(ScenarioPlanner.Item::text).toList());
        for (String bad : List.of("\"open, 1", "a(b, 1", "long(0)", "long(9999999)")) assertThrows(IllegalArgumentException.class, () -> ScenarioPlanner.values(bad, Map.of()), bad);
        assertEquals("2 values", ScenarioPlanner.valuesHint("1, 2"));
        assertEquals("", ScenarioPlanner.valuesHint("1..{{most}}"));
        assertTrue(ScenarioPlanner.valuesHint("\"open").contains("quote"));
    }

    @Test void aRangeWithLeadingZerosKeepsItsWidth() {
        List<String> codes = ScenarioPlanner.values("0000..0099", Map.of());
        assertEquals(List.of("0000", "0042", "0099"), List.of(codes.get(0), codes.get(42), codes.get(99)));
        assertEquals(100, codes.size());
        assertEquals("99, 100", String.join(", ", ScenarioPlanner.values("00..100", Map.of()).subList(99, 101)));
        assertEquals(List.of("10", "09", "08"), ScenarioPlanner.values("10..08 step -1", Map.of()));
        assertEquals(List.of("007", "009"), ScenarioPlanner.values("{{from}}..010 step 2", Map.of("from", "007")));
        assertEquals(List.of("1", "2", "3"), ScenarioPlanner.values("1..3", Map.of()));
        assertEquals(List.of("0", "0.5", "1"), ScenarioPlanner.values("0..1 step 0.5", Map.of()));
        assertEquals("100 values", ScenarioPlanner.valuesHint("0000..0099"));
    }

    @Test void aNameInQuotesThatNothingGivesIsAText() {
        assertEquals(List.of("{{config}}", "x y", "5"), ScenarioPlanner.values("\"{{config}}\", '{{name}} y', {{n}}", Map.of("name", "x", "n", "5")));
        assertThrows(IllegalArgumentException.class, () -> ScenarioPlanner.values("{{config}}, 5", Map.of()));
        assertEquals("2 values", ScenarioPlanner.valuesHint("\"{{config}}\", 5"));
        var call = List.of(Scenario.Block.call("value", null, Map.of()));
        assertEquals(List.of(), ScenarioPlanner.problems(validScenario().withRun(List.of(Scenario.Block.vary("n", "\"{{config}}\", 5", call)))));
        assertEquals(List.of("{{config}} has no value"), ScenarioPlanner.problems(validScenario().withRun(List.of(Scenario.Block.vary("n", "\"{{x}}\", {{config}}", call)))));
    }

    /** Pasted from a list of payloads: every line is a value, whether it is written in the scenario or in an input. */
    @Test void everyLineIsAValue() {
        for (String end : List.of("\n", "\r\n")) {
            String lines = String.join(end, "one", "two, three", "\"four, five\"", "", "{\"a\": 1,", "\"b\": 2}");
            List<String> values = List.of("one", "two", "three", "four, five", "{\"a\": 1," + end + "\"b\": 2}");
            assertEquals(values, ScenarioPlanner.values(lines, Map.of()));
            assertEquals(values, ScenarioPlanner.values("{{list}}", Map.of("list", lines)));
        }
        String payloads = "' OR 1=1--\nadmin'--";
        assertTrue(assertThrows(IllegalArgumentException.class, () -> ScenarioPlanner.values(payloads, Map.of())).getMessage().startsWith("A quote is not closed: ' OR 1=1--."), "not one value of two lines");
    }

    @Test void whatOnlyFailsWithSomeValuesIsSaidBeforeTheRun() {
        var planner = new ScenarioPlanner(id -> java.util.Optional.empty(), id -> java.util.Optional.empty());
        java.util.function.Function<List<Scenario.Block>, List<String>> problems = run -> planner.estimate(validScenario().withInputs(List.of(new Scenario.Input("times", "x", ""))).withRun(run), ScenarioSetup.empty()).problems();
        var call = List.of(Scenario.Block.call("value", null, Map.of()));
        assertTrue(problems.apply(List.of(Scenario.Block.vary("a", "3, b", List.of(Scenario.Block.vary("b", "1..{{a}}", List.of(Scenario.Block.repeat("{{a}}", call))))))).stream().anyMatch(line -> line.startsWith("Range needs numeric ends")));
        assertTrue(problems.apply(List.of(Scenario.Block.repeat("{{times}}", call))).contains("Repeat {{times}} must be a whole number from 1 to 200, but it is “x”"));
        assertTrue(problems.apply(List.of(call.getFirst().withAllow("{{times}}"))).contains("How many calls of value may be accepted ({{times}}) must be a whole number, 0 or more, but it is “x”"));
    }

    @Test void parsesHumanNumbers() {
        assertEquals(new BigDecimal("1234.56"), ScenarioRunner.number("USD 1,234.56"));
        assertEquals(new BigDecimal("1234.56"), ScenarioRunner.number("EUR 1,234.56"));
        assertEquals(new BigDecimal("1E+3"), ScenarioRunner.number(" 1e3 "));
        assertNull(ScenarioRunner.number("abc"));
        assertEquals(new BigDecimal("1234.56"), ScenarioRunner.number("1.234,56 €"));
        assertEquals(new BigDecimal("1234567"), ScenarioRunner.number("1.234.567 đ"));
        assertEquals(new BigDecimal("1234567.5"), ScenarioRunner.number("1 234 567,5"));
        assertEquals(new BigDecimal("0.125"), ScenarioRunner.number("0,125"));
        assertEquals(new BigDecimal("1200"), ScenarioRunner.number("1,200"));
        assertEquals(new BigDecimal("1.200"), ScenarioRunner.number("1.200"));
        assertEquals(new BigDecimal("-5"), ScenarioRunner.number("-$5"));
        assertEquals(new BigDecimal("-5"), ScenarioRunner.number("USD -5"));
        assertEquals(0, new BigDecimal("50038000").compareTo(ScenarioRunner.number("5.0038E7")));
        for (String several : List.of("12 items, 5 left", "2026-12-24", "1.2.3", "")) assertNull(ScenarioRunner.number(several), several);
        assertEquals("1.200 VND (read as 1200)", ScenarioRunner.readAs("1.200 VND"));
        for (String dong : List.of("950.000 đ", "950.000₫", "VNĐ 950.000", "950.000 vnd", "Rp 950.000", "950.000 đồng"))
            assertEquals(new BigDecimal("950000"), ScenarioRunner.number(dong), dong);
        for (String dong : List.of("Rp950.000", "Rp. 950.000", "IDR950.000", "950.000VND", "950.000 đồng", "CLP 950.000", "₫950.000", "950.000đ/tháng"))
            assertEquals(new BigDecimal("950000"), ScenarioRunner.number(dong), dong);
        for (String dinar : List.of("KWD 12.500", "12.500 BHD")) assertEquals(new BigDecimal("12.500"), ScenarioRunner.number(dinar), dinar);
        assertEquals(new BigDecimal("1250.50"), ScenarioRunner.number("1\u2019250.50"));
        for (String unclear : List.of("950.000 €", "$1.250", "1.250 BTC", "Đã dùng 1.250 GB", "1.250 đô la", "1.250 USD được cộng", "Số dư: 1.250 BTC (đủ)")) assertNull(ScenarioRunner.number(unclear), unclear);
        assertEquals(new BigDecimal("0.950"), ScenarioRunner.number("0.950 BTC"));
        assertEquals(new BigDecimal("950.00"), ScenarioRunner.number("950.00 €"));
        assertEquals("950.000 (read as 950)", ScenarioRunner.readAs("950.000"), "without a unit people must see what the dot was taken for");
        assertEquals("12.5", ScenarioRunner.readAs("12.5"));
        for (String huge : List.of("1e99999999", "1e-99999999", "1e999999999999")) assertNull(ScenarioRunner.number(huge), huge);
        assertEquals("1200.5", ScenarioRunner.readAs("1200.5"));
    }

    @Test void movesNestedBlocksAndRejectsMovingIntoItself() {
        var a = Scenario.Block.call("a", null, Map.of());
        var b = Scenario.Block.call("b", null, Map.of());
        var c = Scenario.Block.call("c", null, Map.of());
        var container = Scenario.Block.repeat("2", List.of(a, b));
        var moved = BlockTree.move(List.of(container, a), List.of(0, 1), List.of(0, 0));
        assertNotNull(moved);
        assertEquals("b", BlockTree.get(moved.blocks(), List.of(0, 0)).call());
        assertNull(BlockTree.move(List.of(container), List.of(0), List.of(0, 1)));

        assertEquals(List.of(b, c, a), BlockTree.move(List.of(a, b, c), List.of(0), List.of(3)).blocks());
        assertEquals(List.of(c, a, b), BlockTree.move(List.of(a, b, c), List.of(2), List.of(0)).blocks());
        var nestedTarget = BlockTree.move(List.of(a, Scenario.Block.repeat("2", List.of(b, c))),
                List.of(0), List.of(1, 1));
        assertNotNull(nestedTarget);
        assertEquals(List.of(b, a, c), nestedTarget.blocks().getFirst().blocks());
        assertEquals(List.of(0, 1), nestedTarget.path());

        var orders = Scenario.Block.orders("2", List.of(a, b));
        assertEquals("c", BlockTree.replace(List.of(orders), List.of(0, 1), c).getFirst().blocks().get(1).call());
    }

    @Test void validatesTogetherAndOrdersLimits() {
        Scenario.Fn a = new Scenario.Fn("a", List.of(), List.of("value"), "");
        Scenario.Fn b = new Scenario.Fn("b", List.of("value"), List.of(), "");
        Scenario.Rule rule = Scenario.Rule.change("a", "value", Scenario.Compare.AT_MOST, "0", Scenario.When.ALWAYS);
        Scenario badTogether = new Scenario("scenario", 1, "same", "Same", "", List.of(a), List.of(),
                List.of(Scenario.Block.repeat("31", List.of(Scenario.Block.call("a", null, Map.of()),
                        Scenario.Block.call("a", null, Map.of()))).withTogether(true)), List.of(rule));
        assertTrue(ScenarioPlanner.problems(badTogether).contains("At the same time allows at most 30 calls"));
        Scenario mixed = badTogether.withRun(List.of(badTogether.run().getFirst().withRepeat("1")));
        assertEquals(List.of(), ScenarioPlanner.problems(mixed));
        assertTrue(ScenarioPlanner.problems(mixed.withRules(List.of(Scenario.Rule.refused(Scenario.Who.ME)))).stream().anyMatch(line -> line.contains("say how many of them may be accepted")));
        assertEquals(List.of(), ScenarioPlanner.problems(mixed.withRules(List.of())), "without a rule it is only observed");
        assertEquals(List.of(), ScenarioPlanner.problems(mixed.withRules(List.of()).withRun(List.of(mixed.run().getFirst().withAllow("1")))));
        assertNull(mixed.run().getFirst().withAllow("1").withTogether(false).allow());
        assertTrue(ScenarioPlanner.problems(mixed.withRun(List.of(Scenario.Block.repeat("1", List.of()).withTogether(true)))).stream().anyMatch(line -> line.contains("needs function calls inside")));
        assertTrue(ScenarioPlanner.problems(badTogether).contains("At the same time allows at most 30 calls"));

        Scenario validOrders = new Scenario("scenario", 1, "orders", "Orders", "", List.of(a, b),
                List.of(new Scenario.Input("longest", "2", "")), List.of(Scenario.Block.orders("{{longest}}", List.of(
                        Scenario.Block.call("b", null, Map.of("value", "{{a.value}}")),
                        Scenario.Block.repeat("2", List.of(Scenario.Block.call("a", null, Map.of())))))), List.of(rule));
        assertEquals(List.of(), ScenarioPlanner.problems(validOrders));

        Scenario badOrders = validOrders.withRun(List.of(Scenario.Block.orders("7", List.of(
                Scenario.Block.vary("x", "1", List.of(Scenario.Block.call("a", null, Map.of()))))),
                Scenario.Block.mutate("a", List.of(Scenario.Change.REPEAT))));
        List<String> problems = ScenarioPlanner.problems(badOrders);
        assertTrue(problems.contains("Every order: longest must be between 1 and 6"));
        assertTrue(problems.contains("Every order cannot contain For each value"));
        assertTrue(problems.contains("Every order cannot be used with Change the flow"));
    }

    @Test void estimatesOneHundredThousandCasesWithoutBuildingThem() {
        var value = new Scenario.Fn("value", List.of(), List.of("value"), "");
        var scenario = new Scenario("scenario", 1, "large", "Large", "", List.of(value), List.of(),
                List.of(Scenario.Block.vary("outer", "1..1000", List.of(
                        Scenario.Block.vary("inner", "1..100", List.of(Scenario.Block.call("value", null, Map.of())))))),
                List.of(Scenario.Rule.change("value", "value", Scenario.Compare.AT_MOST, "0", Scenario.When.ALWAYS)));
        var planner = new ScenarioPlanner(ignored -> java.util.Optional.empty(), ignored -> java.util.Optional.empty());
        assertTimeout(Duration.ofMillis(200), () -> assertEquals(100_000, planner.estimate(scenario, ScenarioSetup.empty()).cases()));
    }

    @Test void folderIsStrictAndDetectsExternalChanges() throws Exception {
        var scenario = validScenario();
        String yaml = ScenarioFolder.write(scenario);
        assertEquals(scenario, ScenarioFolder.read(yaml));
        assertThrows(Exception.class, () -> ScenarioFolder.read(yaml + "unknown: value\n"));
        assertThrows(Exception.class, () -> ScenarioFolder.read("corestra: scenario\nversion: 1\nid: a\nname: &n A\nabout: *n\nrules: []\n"));

        var folder = new ScenarioFolder(temp);
        var entry = folder.save(null, scenario, false);
        assertTrue(Files.isRegularFile(entry.path()));
        try (var files = Files.list(temp)) {
            assertTrue(files.noneMatch(path -> path.getFileName().toString().startsWith(".corestra-scenario-")));
        }
        assertThrows(Exception.class, () -> ScenarioFolder.read("corestra: scenario\ncorestra: scenario\nversion: 1\nid: a\nname: A\nrules: []\n"));
        Path broken = temp.resolve("broken.yaml");
        Files.writeString(broken, "corestra: scenario\nversion: 1\nunknown: true\n");
        assertTrue(folder.list().stream().anyMatch(found -> broken.equals(found.path()) && !found.problem().isBlank()));
        Files.writeString(entry.path(), yaml + "# changed\n");
        assertThrows(ScenarioFolder.Changed.class, () -> folder.save(entry, scenario, false));
        assertEquals("Mine", folder.save(entry, scenario.withIdentity("sample", "Mine"), true).scenario().name());
        assertEquals("Mine", ScenarioFolder.read(Files.readString(entry.path())).name());
    }

    @Test void textThatLooksLikeAnAnchorIsSavedAndReadBack() throws Exception {
        var folder = new ScenarioFolder(temp);
        for (String text : List.of("R &D", "5 *2", "a: &b", "&start", "*star", "x, *y", "<<", "it's &here", "# &no")) {
            var saved = folder.save(null, Scenario.create("a", text), false);
            assertEquals("", saved.problem(), text);
            assertEquals(text, saved.scenario().name());
            folder.delete(saved);
        }
        for (String bad : List.of("name: &n A\nabout: *n", "name: A\nrun: &r []", "name: A\n<<: {about: x}"))
            assertTrue(assertThrows(java.io.IOException.class, () -> ScenarioFolder.read("corestra: scenario\nversion: 1\nid: a\n" + bad + "\nrules: []\n"))
                    .getMessage().matches("Line [45]: YAML anchors and aliases are not allowed"), bad);
    }

    @Test void aScenarioThatCannotBeReadBackNeverReplacesTheFile() throws Exception {
        var folder = new ScenarioFolder(temp);
        var entry = folder.save(null, validScenario(), false); String before = Files.readString(entry.path());
        var tooBig = validScenario().withIdentity("sample", "x".repeat(300_000));
        assertTrue(assertThrows(java.io.IOException.class, () -> folder.save(entry, tooBig, false)).getMessage().contains("256 KB"));
        assertEquals(before, Files.readString(entry.path()));
        try (var files = Files.list(temp)) { assertEquals(1, files.count()); }
    }

    @Test @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
    void aSubFolderThatCannotBeReadHidesNothingElse() throws Exception {
        var folder = new ScenarioFolder(temp); folder.save(null, validScenario(), false);
        Path closed = Files.createDirectories(temp.resolve("closed"));
        org.junit.jupiter.api.Assumptions.assumeFalse("root".equals(System.getProperty("user.name")));
        Files.setPosixFilePermissions(closed, java.util.Set.of());
        try {
            var own = folder.list().stream().filter(entry -> !entry.bundled()).toList();
            assertEquals(2, own.size(), own.toString());
            assertTrue(own.stream().anyMatch(entry -> closed.equals(entry.path()) && !entry.problem().isBlank()));
        } finally { Files.setPosixFilePermissions(closed, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")); }
    }

    @Test void aHugeExponentIsRefusedAtOnce() {
        for (String huge : List.of("1e99999999..2", "1..2 step 1e-99999999", "rounding(1e99999999, 25000, 0.01)"))
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> { try { ScenarioPlanner.values(huge, java.util.Map.of()); } catch (IllegalArgumentException refused) { /* or taken as a text */ } }, huge);
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> ScenarioPlanner.problems(validScenario().withRun(List.of(Scenario.Block.repeat("1e99999999", List.of())))));
    }

    @Test void halfFilledBlocksSurviveAFileRoundTrip() throws Exception {
        var scenario = validScenario().withRun(List.of(Scenario.Block.vary("", "", List.of()), Scenario.Block.repeat("", List.of())));
        var read = ScenarioFolder.read(ScenarioFolder.write(scenario));
        assertEquals(scenario, read);
        assertFalse(ScenarioPlanner.problems(read).isEmpty());
        assertThrows(java.io.IOException.class, () -> ScenarioFolder.read(ScenarioFolder.write(scenario).replace("vary:", "call: x\n  vary:")));
    }

    @Test void projectStoreRoundTripsAndDeletingAFunctionLeavesTheChoiceToBeSaid() {
        Map<String, String> data = new HashMap<>(); Persistence persistence = persistence(data);
        var store = new StoredScenarioProject(persistence);
        store.saveFunction(new ProjectFunction("fn", "Function", "flow", Map.of(), Map.of()));
        store.saveTest(new ScenarioTest("t", "scenario", null, ScenarioSetup.empty().withFunctions(Map.of("action", new ScenarioSetup.Passed("fn", Map.of())))));
        var loaded = new StoredScenarioProject(persistence);
        assertEquals("Function", loaded.function("fn").orElseThrow().name());
        loaded.deleteFunction("fn");
        assertTrue(new StoredScenarioProject(persistence).functions().isEmpty());
        assertEquals("fn", new StoredScenarioProject(persistence).test("t").orElseThrow().setup().functions().get("action").functionId());
    }

    @Test void aSetupSavedBeforeResetExistedStillLoads() {
        Map<String, String> data = new HashMap<>(); Persistence persistence = persistence(data);
        new StoredScenarioProject(persistence).saveTest(new ScenarioTest("s", "s", null, ScenarioSetup.empty().withBefore("clear")));
        assertEquals("clear", new StoredScenarioProject(persistence).test("s").orElseThrow().setup().before());
        data.replaceAll((key, json) -> json.replaceAll(",?\\s*\"before\"\\s*:\\s*\"clear\"", ""));
        assertFalse(data.get(StoredScenarioProject.STORAGE_KEY).contains("before"));
        assertEquals("", new StoredScenarioProject(persistence).test("s").orElseThrow().setup().before());
        assertNull(data.get(StoredScenarioProject.STORAGE_KEY + ".quarantine"));
    }

    @Test void anUnknownFieldIsReportedOnItsOwnLine() {
        assertTrue(assertThrows(java.io.IOException.class, () -> ScenarioFolder.read("nope: 1")).getMessage().startsWith("Line 1: "));
        assertTrue(assertThrows(java.io.IOException.class, () -> ScenarioFolder.read("corestra: scenario\nversion: 1\nrun:\n  - call: pay\n    wiht: {amount: 1}\n")).getMessage().startsWith("Line 5: "));
    }

    @Test void anOptionInTheWrongPlaceIsRefusedOnItsLine() throws Exception {
        String head = "corestra: scenario\nversion: 2\nid: a\nname: A\nrun:\n";
        Map<String, String> wrong = new java.util.LinkedHashMap<>();
        wrong.put("  - repeat: 2\n    prepare-once: true\n    do:\n      - call: pay\n", "Line 7: “prepare-once” does nothing on a repeat. It belongs to a repeat with together: true; move it there or delete it");
        wrong.put("  - repeat: 2\n    do:\n      - call: pay\n        together: true\n", "Line 9: “together” does nothing on a call. It belongs to a repeat; move it there or delete it");
        wrong.put("  - repeat: 2\n    allow: 1\n    do:\n      - call: pay\n", "Line 7: “allow” does nothing on a repeat. It belongs to a call or a repeat with together: true; move it there or delete it");
        wrong.put("  - mutate: pay\n    changes: [skip]\n    must-accept: true\n", "Line 8: “must-accept” does nothing on a mutate. It belongs to a call; move it there or delete it");
        wrong.put("  - vary: x\n    values: 1, 2\n    as: other\n    do:\n      - call: pay\n", "Line 8: “as” does nothing on a vary. It belongs to a call or a mutate; move it there or delete it");
        wrong.put("  - call: pay\n    values: 1, 2\n", "Line 7: “values” does nothing on a call. It belongs to a vary; move it there or delete it");
        wrong.put("  - call: pay\nrules:\n  - refuse: other\n    than: 0\n", "Line 9: “than” does nothing beside “refuse”, which only says who must be refused. Delete it, or make it a rule of its own");
        for (String field : List.of("ended-is-refused: true", "blocked-after: 3", "blocked-text: locked", "with: {a: 1}", "name: x", "changes: [skip]"))
            wrong.put("  - orders: 2\n    do:\n      - call: pay\n    " + field + "\n", "Line 9: “" + field.split(":")[0] + "” does nothing on an orders. ");
        for (var each : wrong.entrySet()) {
            String said = assertThrows(java.io.IOException.class, () -> ScenarioFolder.read(head + each.getKey()), each.getKey()).getMessage();
            assertTrue(said.startsWith(each.getValue()), said);
        }
        for (String fine : List.of("  - repeat: 2\n    together: true\n    prepare-once: true\n    allow: 1\n    do:\n      - call: pay\n", "  - repeat: 2\n    together: false\n    prepare-once: false\n    do:\n      - call: pay\n        with: {a: 1}\n",
                "  - mutate: pay\n    as: other\n    with: {a: 1}\n    changes: [skip]\n", "  - call: pay\n    must-accept: true\n    values: ''\nrules:\n  - refuse: other\n"))
            assertNotNull(ScenarioFolder.read(head + fine), fine);
    }

    @Test void whatMustBeAcceptedCannotAlsoBeToBeRefused() {
        var call = Scenario.Block.call("action", null, Map.of()).withMustAccept(true);
        assertTrue(ScenarioPlanner.problems(validScenario().withRun(List.of(call))).stream().noneMatch(line -> line.contains("must be accepted")));
        assertTrue(ScenarioPlanner.problems(validScenario().withRun(List.of(call.withAllow("0")))).contains("action: it must be accepted, so it cannot also say how many calls may be accepted. Keep one of the two"));
        assertTrue(ScenarioPlanner.problems(validScenario().withRun(List.of(Scenario.Block.repeat("3", List.of(call.withBlocked("2", null)))))).contains("action: it must be accepted, so it cannot also have to be blocked after refused tries. Keep one of the two"));
        assertTrue(ScenarioPlanner.problems(validScenario().withRun(List.of(call.withEndRefused(true)))).contains("action: it must be accepted, so an ended session cannot count as its refusal. Keep one of the two"));
    }

    @Test void theLastRunIsStoredWithTheRequestsOfFindingsOnly() {
        Map<String, String> data = new HashMap<>(); Persistence persistence = persistence(data);
        var ok = new ScenarioResult(1, "a", "", ScenarioResult.Verdict.OK, List.of("fine"), List.of(), List.of(new ScenarioResult.Sent("1 x", "me", 200, "REQ", "RES", "", false, "https://t")), 0);
        var proven = new ScenarioResult(2, "b", "", ScenarioResult.Verdict.PROVEN, List.of("gain"), List.of(new ScenarioResult.Value("v", "1", "2")), ok.sent(), 0);
        var huge = new ScenarioResult(3, "c", "", ScenarioResult.Verdict.PROVEN, List.of(), List.of(), List.of(new ScenarioResult.Sent("1 x", "me", 200, "REQ", "R".repeat(ScenarioRun.STORED_TEXT), "", false, "")), 0);
        var summary = new ScenarioRunner.Summary(ScenarioRunner.End.DONE, 3, 3, "", List.of("doubt"));
        new StoredScenarioProject(persistence).saveRun("s", new ScenarioRun(5, summary, List.of(ok, proven, huge), Map.of("b", ScenarioResult.Verdict.OK)));
        ScenarioRun read = new StoredScenarioProject(persistence).lastRun("s").orElseThrow();
        assertEquals(summary, read.summary());
        assertEquals(proven, read.rows().get(1));
        assertTrue(read.rows().getFirst().sent().getFirst().dropped());
        assertTrue(read.rows().get(2).sent().getFirst().dropped());
        assertEquals(Map.of("b", ScenarioResult.Verdict.OK), read.before());
        new StoredScenarioProject(persistence).saveRun("s", null);
        assertTrue(data.isEmpty());
    }

    @Test void aCaseWithoutAVerdictKeepsWhatWasKnownOfIt() {
        java.util.function.BiFunction<String, ScenarioResult.Verdict, ScenarioResult> row = (label, verdict) -> new ScenarioResult(1, label, "", verdict, List.of(), List.of(), List.of(), 0);
        var run = new ScenarioRun(1, null, List.of(row.apply("a", ScenarioResult.Verdict.NO_ANSWER), row.apply("b", ScenarioResult.Verdict.PROVEN), row.apply(ScenarioRun.AGAIN + "b", ScenarioResult.Verdict.OK)),
                Map.of("a", ScenarioResult.Verdict.PROVEN));
        assertEquals(Map.of("a", ScenarioResult.Verdict.PROVEN, "b", ScenarioResult.Verdict.OK), run.known());
    }

    @Test void projectStoreQuarantinesUnreadableJson() {
        Map<String, String> data = new HashMap<>(); data.put(StoredScenarioProject.STORAGE_KEY, "{");
        new StoredScenarioProject(persistence(data));
        assertNull(data.get(StoredScenarioProject.STORAGE_KEY));
        assertEquals("{", data.get(StoredScenarioProject.STORAGE_KEY + ".quarantine"));
    }

    /** After the flow was recorded again: the value would go into a new field, the server would ignore it, and every case would read OK. */
    @Test void aPlaceThatIsNoLongerInTheRequestIsSaidBeforeTheRun() {
        record Place(String kind, String selector, String said) { }
        List<Place> gone = List.of(new Place("REQUEST_JSON_PATH", "amount", "JSON amount in 2 Pay, but that request has no such field"), new Place("REQUEST_FORM_FIELD", "amount", "form amount in 2 Pay, but that request has no such field"),
                new Place("REQUEST_QUERY_PARAMETER", "amount", "query amount in 2 Pay, but that request has no such field"), new Place("REQUEST_COOKIE", "amount", "cookie amount in 2 Pay, but that request has no such cookie"),
                new Place("REQUEST_HEADER", "X-Amount", "header X-Amount in 2 Pay, but that request has no such header"));
        for (Place place : gone) {
            var slot = new ProjectFunction.Slot("pay", place.kind(), place.selector());
            String problem = "pay: amount goes to " + place.said() + " any more. Choose its place again in the function";
            assertTrue(placed(slot, "/pay?total=1", List.of("X-Total: 1", "Cookie: total=1"), place.kind().contains("FORM") ? "total=1" : "{\"total\":1}", List.of()).contains(problem), place.kind());
            assertEquals(List.of(), placed(slot, "/pay?a%6Dount=1&x", List.of("x-amount: 1", "Cookie: a=1; amount=2"), place.kind().contains("FORM") ? "x=&amount=1" : "{\"amount\":null}", List.of()), place.kind());
        }
        var json = new ProjectFunction.Slot("pay", "REQUEST_JSON_PATH", "lines.0.amount");
        assertEquals(List.of(), placed(json, "/pay", List.of(), "{\"id\":{{id|number}},\"lines\":[{\"amount\":\"{{x}}\"}]}", List.of()), "a request of Manual Testing");
        assertEquals(1, placed(json, "/pay", List.of(), "{\"lines\":[]}", List.of()).size());
        var rule = new dev.nquangit.corestra.flow.rule.InjectRule("r", "Amount", true, dev.nquangit.corestra.flow.rule.InjectRule.Target.REQUEST_JSON_PATH, "amount",
                dev.nquangit.corestra.flow.rule.InjectRule.ValueSourceType.STATIC, "", "1", dev.nquangit.corestra.flow.rule.InjectRule.WriteStrategy.OVERWRITE, List.of());
        assertEquals(List.of(), placed(new ProjectFunction.Slot("pay", "REQUEST_JSON_PATH", "amount"), "/pay", List.of(), "{}", List.of(rule)), "a rule of the step adds that field on purpose");
    }

    private static List<String> placed(ProjectFunction.Slot slot, String path, List<String> headers, String body, List<dev.nquangit.corestra.flow.rule.InjectRule> rules) {
        java.util.function.BiFunction<String, dev.nquangit.corestra.flow.StoredRequestTemplate, dev.nquangit.corestra.flow.FlowStep> step = (name, request) -> new dev.nquangit.corestra.flow.FlowStep(name.toLowerCase(), name, true, "", request, List.of(), name.equals("Pay") ? rules : List.of(), List.of(), dev.nquangit.corestra.flow.FlowStep.StepErrorStrategy.FAIL_FLOW);
        var flow = new dev.nquangit.corestra.flow.FlowDefinition("flow", "Flow", "", true, List.of(step.apply("Cart", new dev.nquangit.corestra.flow.StoredRequestTemplate("GET", "https", "a.test", 443, "/", List.of(), "")),
                step.apply("Pay", new dev.nquangit.corestra.flow.StoredRequestTemplate("POST", "https", "a.test", 443, path, headers, body))), null, null, null);
        var function = new ProjectFunction("fn", "Pay", "flow", Map.of("amount", slot), Map.of());
        var planner = new ScenarioPlanner(id -> java.util.Optional.of(function), id -> java.util.Optional.of(flow));
        var scenario = new Scenario("scenario", 1, "s", "S", "", List.of(new Scenario.Fn("pay", List.of("amount"), List.of(), "")), List.of(), List.of(Scenario.Block.call("pay", null, Map.of("amount", "5")).withAllow("0")), List.of());
        List<String> problems = planner.estimate(scenario, ScenarioSetup.empty().withFunctions(Map.of("pay", new ScenarioSetup.Passed("fn", Map.of())))).problems();
        FlowCaller nobody = (called, person, values) -> { throw new AssertionError("nothing may be sent"); };
        if (!problems.isEmpty()) assertEquals(problems.getFirst().replaceFirst("pay: ", "Pay: "), new ScenarioRunner(planner, nobody).tryFunction(function, Map.of("amount", "5"), "").problem(), "Try once and Repeater say it too");
        return problems;
    }

    @Test void anOptionalFunctionLeftOutTakesOnlyItsRulesAway() throws Exception {
        var counts = new Scenario.Fn("spare", List.of(), List.of("value"), "", true);
        Scenario scenario = validScenario().withFunctions(List.of(validScenario().functions().getFirst(), counts)).withRules(List.of(validScenario().rules().getFirst(),
                Scenario.Rule.change("spare", "value", Scenario.Compare.AT_MOST, "0", Scenario.When.ALWAYS)));
        assertEquals(scenario, ScenarioFolder.read(ScenarioFolder.write(scenario)), "optional is kept in the file");
        assertFalse(ScenarioFolder.write(validScenario()).contains("optional"));
        assertEquals(List.of("spare"), ScenarioPlanner.leftOut(scenario, ScenarioSetup.empty()));
        assertEquals(validScenario(), ScenarioPlanner.used(scenario, ScenarioSetup.empty()));
        ScenarioSetup given = ScenarioSetup.empty().withFunctions(Map.of("spare", new ScenarioSetup.Passed("fn", Map.of())));
        assertEquals(scenario, ScenarioPlanner.used(scenario, given));

        assertTrue(new ScenarioPlanner(id -> java.util.Optional.empty(), id -> java.util.Optional.empty()).estimate(scenario, given).problems().contains("Choose another flow for spare: its function was deleted"), "deleted is not the same as not used");

        ScenarioSetup renamed = ScenarioSetup.empty().withFunctions(Map.of("extra", new ScenarioSetup.Passed("fn", Map.of())));
        assertTrue(new ScenarioPlanner(id -> java.util.Optional.empty(), id -> java.util.Optional.empty()).estimate(scenario, renamed).problems().contains("Choose a flow for spare, or “Do not use”: the scenario does not ask for extra any more"), "a renamed one is not left out unasked");

        String first = scenario.functions().getFirst().name();
        ScenarioSetup.Passed pay = new ScenarioSetup.Passed("fn", Map.of());
        assertEquals(List.of(), ScenarioPlanner.noLongerAsked(scenario, ScenarioSetup.empty().withFunctions(Map.of("before", pay, first, pay))), "renamed in the Library: its choice is there under the new name");

        Scenario.Fn asks = new Scenario.Fn("asks", List.of("amount"), List.of(), "", false);
        ScenarioSetup setup = ScenarioSetup.empty().withFunctions(Map.of("asks", pay));
        java.util.function.BiFunction<ScenarioSetup, Map<String, ProjectFunction.Slot>, String> settings = (its, places) -> ScenarioRun.settings(scenario.withFunctions(List.of(asks)), its, id -> java.util.Optional.of(new ProjectFunction("fn", "Pay", "flow", places, Map.of())));
        ProjectFunction.Slot a = ProjectFunction.Slot.variable("a"), b = ProjectFunction.Slot.variable("b");
        assertEquals(settings.apply(setup, Map.of("amount", a)), settings.apply(setup.withLimits(7, 7), Map.of("amount", a, "note", b)), "limits, and places only other tests need");
        assertNotEquals(settings.apply(setup, Map.of("amount", a)), settings.apply(setup, Map.of("amount", b)));
        assertNotEquals(settings.apply(setup, Map.of("amount", a)), settings.apply(setup.withPeople("x", ""), Map.of("amount", a)));

        Scenario alone = scenario.withRules(List.of(scenario.rules().getLast()));
        assertEquals(alone, ScenarioPlanner.used(alone, ScenarioSetup.empty()), "without a rule nothing could be concluded, so it is needed after all");
        Scenario called = scenario.withRun(List.of(Scenario.Block.call("spare", Scenario.Who.ME, Map.of())));
        assertEquals(List.of("spare is used by a step, so it cannot be optional"), ScenarioPlanner.problems(called));
    }

    private static Scenario validScenario() {
        return new Scenario("scenario", 1, "sample", "Sample", "",
                List.of(new Scenario.Fn("value", List.of(), List.of("value"), "")), List.of(),
                List.of(Scenario.Block.call("value", Scenario.Who.ME, Map.of())),
                List.of(Scenario.Rule.change("value", "value", Scenario.Compare.AT_MOST, "0", Scenario.When.ALWAYS)));
    }

    private static Persistence persistence(Map<String, String> values) {
        PersistedObject data = (PersistedObject) Proxy.newProxyInstance(PersistedObject.class.getClassLoader(), new Class<?>[]{PersistedObject.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getString" -> values.get((String) args[0]);
                    case "setString" -> { values.put((String) args[0], (String) args[1]); yield null; }
                    case "deleteString" -> { values.remove((String) args[0]); yield null; }
                    case "stringKeys" -> new HashSet<>(values.keySet());
                    case "toString" -> "scenario data";
                    default -> null;
                });
        return (Persistence) Proxy.newProxyInstance(Persistence.class.getClassLoader(), new Class<?>[]{Persistence.class},
                (proxy, method, args) -> method.getName().equals("extensionData") ? data : null);
    }

    @Test
    void aGroupIsRenamedWithItsFilesAndNeverMergedIntoAnother(@TempDir Path root) throws Exception {
        ScenarioFolder folder = new ScenarioFolder(root);
        assertEquals("Money", folder.create(Scenario.create("a", "Pay"), "Money").group());
        folder.create(Scenario.create("b", "Order"), "Orders");
        Files.createDirectories(root.resolve("Emptied"));
        folder.renameGroup("Money", "Emptied");
        folder.renameGroup("Emptied", "emptied");
        assertEquals(List.of("emptied", "Orders"), folder.list().stream().filter(entry -> !entry.bundled()).map(ScenarioFolder.Entry::group).toList());
        assertThrows(java.io.IOException.class, () -> folder.renameGroup("emptied", "Orders"));
        assertThrows(java.io.IOException.class, () -> folder.renameGroup("emptied", "a/b"));
        assertThrows(ScenarioFolder.Changed.class, () -> folder.renameGroup("Gone", "Else"));
        assertEquals(2, folder.list().stream().filter(entry -> !entry.bundled()).count());
        var unknown = assertThrows(java.io.IOException.class, () -> ScenarioFolder.read(ScenarioFolder.write(Scenario.create("c", "Typo")) + "wiht: 1\n"));
        assertTrue(unknown.getMessage().contains("Unknown field “wiht”; it can be about,"), unknown.getMessage());
        assertFalse(unknown.getMessage().contains("dev.nquangit"), unknown.getMessage());
    }

    @Test
    void anIssueShowsPlainTextEvenWhenTheServerSentHtml() {
        var sent = new ScenarioResult.Sent("1 Pay <b>", "me", 200, "POST / HTTP/1.1", "x", "", false, "https://a.test");
        String detail = ScenarioReport.issueDetail("Pay", "", new ScenarioResult(3, "n = <1>", "", ScenarioResult.Verdict.PROVEN,
                List.of("balance changed by +5 & more"), List.of(new ScenarioResult.Value("balance of me", "1", "<img src=x>")), List.of(sent), 0));
        assertTrue(detail.contains("#3 n = &lt;1&gt;") && detail.contains("+5 &amp; more") && detail.contains("1 Pay &lt;b&gt;, as me: 200"), detail);
        assertFalse(detail.contains("<img"), detail);
    }

    @Test
    void movingToAGroupKeepsTheFileAndNeverOverwrites(@TempDir Path root) throws Exception {
        ScenarioFolder folder = new ScenarioFolder(root);
        var first = folder.move(folder.save(null, Scenario.create("a", "Pay"), false), " Money ");
        var second = folder.move(folder.save(null, Scenario.create("b", "Pay"), false), "Money");
        assertEquals("Money", first.group());
        assertEquals(root.resolve("Money/pay.yaml").toAbsolutePath().normalize(), first.path());
        assertEquals("pay-2.yaml", second.path().getFileName().toString());
        assertEquals("a", ScenarioFolder.read(Files.readString(first.path())).id());
        assertEquals("Paid", folder.save(first, first.scenario().withIdentity("a", "Paid"), false).scenario().name(), "a moved scenario can be saved");
        assertThrows(ScenarioFolder.Changed.class, () -> folder.move(first, ""), "not the file that was read any more");
        assertEquals("", folder.move(second, "").group());
        assertFalse(Files.exists(second.path()));
        for (String bad : List.of("", " ", "..", "a/b", "a\\b", "x:y", "nul", "Com1.txt", "end.", "my scenarios")) {
            assertFalse(ScenarioFolder.groupProblem(bad).isEmpty(), bad);
            if (!bad.isBlank()) assertThrows(java.io.IOException.class, () -> folder.move(first, bad), bad);
        }
        for (String good : List.of("Money", "Chuyển tiền", "v2.1 (new)")) assertEquals("", ScenarioFolder.groupProblem(good));
    }
}
