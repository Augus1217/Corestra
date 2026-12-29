package dev.nquangit.corestra.http.diff;

import burp.api.montoya.persistence.PersistedObject;
import dev.nquangit.corestra.access.evaluate.OwnerDiff;
import dev.nquangit.corestra.http.diff.DiffIgnoreRules.Origin;
import dev.nquangit.corestra.http.diff.DiffIgnoreRules.Rule;
import dev.nquangit.corestra.http.diff.DiffIgnoreRules.Where;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.nquangit.corestra.integration.ManualTestMessages.proxy;
import static org.junit.jupiter.api.Assertions.*;

class IgnoredEverywhereTest {
    private final Map<String, String> values = new HashMap<>();
    private final PersistedObject stored = proxy(PersistedObject.class, (p, m, a) -> switch (m.getName()) {
        case "getString" -> values.get(a[0]);
        case "setString" -> values.put((String) a[0], (String) a[1]);
        case "deleteString" -> values.remove(a[0]);
        case "stringKeys" -> values.keySet();
        default -> null;
    });

    static Rule path(String path) { return new Rule(Where.JSON_PATH, path, false); }

    private static ResponseDiff.Result diff(String type, String a, String b, DiffIgnoreRules rules) {
        return ResponseDiff.diff(message(type, a), message(type, b), rules);
    }

    private static RawHttpMessage message(String type, String body) {
        return RawHttpMessage.parse(("HTTP/1.1 200 OK\r\nContent-Type: " + type + "\r\nX-Node: " + body.length() + "\r\n\r\n" + body).getBytes(StandardCharsets.UTF_8));
    }

    @Test void aFieldIsCountedEverywhereOnlyWhenNoOtherRuleCoversIt() {
        DiffIgnoreRules rules = new DiffIgnoreRules(List.of(path("$.a")), List.of(path("$.a"), path("$.b"), path("$.updatedAt")));
        assertEquals(List.of(path("$.a")), rules.userRules());
        assertEquals(3, rules.everywhereRules().size());
        var diff = diff("application/json", "{\"a\":1,\"b\":1,\"updatedAt\":1,\"c\":1,\"d\":1}", "{\"a\":2,\"b\":2,\"updatedAt\":2,\"c\":1,\"d\":2}", rules);
        Map<String, Origin> by = new HashMap<>();
        diff.fields().forEach(field -> by.put(field.path(), field.by()));
        assertEquals(Origin.HERE, by.get("$.a"));
        assertEquals(Origin.EVERYWHERE, by.get("$.b"));
        assertEquals(Origin.BUILT_IN, by.get("$.updatedAt"));
        assertNull(by.get("$.d"));
        assertEquals("3 fields ignored (1 everywhere)", diff.leftOut(false).toString());
    }

    @Test void aRuleForAParentAndTheSameValuesAreCountedRight() {
        var diff = diff("application/json", "{\"m\":{\"x\":1,\"y\":1}}", "{\"m\":{\"x\":2,\"y\":1}}", new DiffIgnoreRules(List.of(path("$.m.x")), List.of(path("$.m"))));
        assertEquals("1 field ignored", diff.leftOut(false).toString(), "x is ignored here too; y is the same");
        assertEquals("", diff("application/json", "{\"a\":1}", "{\"a\":1}", new DiffIgnoreRules(List.of(), List.of(path("$.a")))).leftOut(false).toString());
    }

    @Test void aTextBodyEqualOnlyAfterABodyRegexSaysSo() {
        DiffIgnoreRules rules = new DiffIgnoreRules(List.of(), List.of(new Rule(Where.BODY_REGEX, "build \\d+", false)));
        var diff = diff("text/html", "<p>build 12</p>", "<p>build 34</p>", rules);
        assertEquals(Origin.EVERYWHERE, diff.bodyBy());
        assertEquals("1 field ignored (1 everywhere)", diff.leftOut(false).toString());
        assertEquals("same as owner* · 1 field ignored (1 everywhere)", OwnerDiff.shown(diff));
        assertNull(diff("text/html", "<p>build 12</p>", "<b>build 34</b>", rules).bodyBy());
        assertNull(diff("text/html", "<p>x</p>", "<p>x</p>", rules).bodyBy());
    }

    @Test void theOwnerSummaryIsNeverPlainWhenSomethingWasLeftOut() {
        DiffIgnoreRules rules = new DiffIgnoreRules(List.of(), List.of(path("$.t"), new Rule(Where.HEADER, "X-Node", false)));
        var same = diff("application/json", "{\"t\":1,\"a\":1}", "{\"t\":22,\"a\":1}", rules);
        assertEquals("same as owner", OwnerDiff.summary(same), "the text Retest compares does not change");
        assertEquals("same as owner* · 2 fields ignored (2 everywhere)", OwnerDiff.shown(same));
        assertEquals("differs in 1 field · 1 field ignored (1 everywhere)", OwnerDiff.shown(diff("application/json", "{\"t\":1,\"a\":1}", "{\"t\":2,\"a\":2}", rules)));
        assertEquals("same as owner", OwnerDiff.shown(diff("application/json", "{}", "{}", rules)));
    }

    @Test void aFieldOfAListBecomesARuleForEveryElement() {
        String a = "{\"items\":[{\"id\":7,\"ts\":1},{\"id\":8,\"ts\":1}],\"a.b\":1}", b = "{\"items\":[{\"id\":7,\"ts\":2},{\"id\":8,\"ts\":2}],\"a.b\":2}";
        var changed = diff("application/json", a, b, DiffIgnoreRules.builtIn()).fields().stream().filter(field -> field.change() != ResponseDiff.Change.SAME && !field.ignored()).toList();
        assertEquals(3, changed.size(), changed.toString());
        for (var field : changed) {
            Rule rule = DiffIgnoreRules.forPath(field.path());
            var after = diff("application/json", a, b, new DiffIgnoreRules(List.of(rule))).fields();
            assertTrue(after.stream().filter(f -> f.path().equals(field.path())).allMatch(ResponseDiff.Field::ignored), field.path() + " by " + rule);
        }
        assertEquals("$.items[*].ts", DiffIgnoreRules.forPath("$.items[id=7].ts").pattern());
        assertEquals("$.a[*]['items[0]']", DiffIgnoreRules.forPath("$.a[3]['items[0]']").pattern(), "brackets of a key are no element");
        assertEquals("$['[id=3]'].x", DiffIgnoreRules.forPath("$['[id=3]'].x").pattern());
        assertTrue(assertThrows(IllegalArgumentException.class, () -> new Rule(Where.BODY_REGEX, "(a", false).validated()).getMessage().contains("“(a” is no valid regex"));
        assertThrows(IllegalArgumentException.class, () -> DiffIgnoreRules.forPath("$"));
        String odd = "{\"items\":[{\"id\":7,\"end\\\\\":1,\"it's\":1,\"n\":1}]}";
        for (String key : List.of("end\\\\", "it\\'s")) {
            var after = diff("application/json", odd, odd.replace(":1", ":2"), new DiffIgnoreRules(List.of(DiffIgnoreRules.forPath("$.items[id=7]['" + key + "']")))).fields();
            assertEquals(1, after.stream().filter(ResponseDiff.Field::ignored).count(), key + " and nothing beside it: " + after);
        }
        for (String key : List.of("it's", "a\\b", "x]y", "a.b")) {
            String one = "{\"x y\":{\"" + key.replace("\\", "\\\\") + "\":[1,2],\"z\":1}}", two = one.replace("2]", "3]");
            String field = diff("application/json", one, two, DiffIgnoreRules.builtIn()).fields().stream().filter(each -> each.change() != ResponseDiff.Change.SAME).findFirst().orElseThrow().path();
            assertTrue(diff("application/json", one, two, new DiffIgnoreRules(List.of(DiffIgnoreRules.forPath(field)))).fields().stream().allMatch(each -> each.ignored() || each.change() == ResponseDiff.Change.SAME), field);
        }
    }

    @Test void theListIsStoredUnderItsOwnKeyAndTellsTheViews() {
        IgnoredEverywhere list = new IgnoredEverywhere(stored);
        AtomicInteger told = new AtomicInteger();
        list.onChange(() -> { throw new IllegalStateException("one view fails"); });
        list.onChange(told::incrementAndGet);
        assertEquals(List.of(), list.rules());
        list.save(List.of());
        assertEquals(0, told.get());
        assertTrue(values.isEmpty(), "nothing is written for an empty list");
        list.save(List.of(path("$.t"), path("$.t")));
        assertEquals(List.of(path("$.t")), list.rules());
        assertEquals(1, told.get());
        assertEquals(List.of(path("$.t")), new IgnoredEverywhere(stored).rules());
        assertThrows(RuntimeException.class, () -> list.save(List.of(new Rule(Where.BODY_REGEX, "(", false))));
        assertEquals(List.of(path("$.t")), list.rules());
        values.put(IgnoredEverywhere.STORAGE_KEY, "[{\"where\":\"JSON_PATH\",\"pattern\":\"$.imported\"}]"); // an import writes the document itself
        assertEquals(List.of(path("$.imported")), list.rules());
        values.put(IgnoredEverywhere.STORAGE_KEY, "{broken");
        assertEquals(List.of(), list.rules());
        assertEquals("{broken", values.get(IgnoredEverywhere.STORAGE_KEY + ".quarantine"));
    }
}
