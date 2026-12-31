package dev.nquangit.corestra.scenario;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ValueFileTest {
    private static List<String> values(String content) throws IOException { return ScenarioPlanner.values(ValueFile.of(content, "codes.txt", 1).text(), Map.of()); }

    @Test void aLineIsOneValueWhateverIsInIt() throws IOException {
        assertEquals(List.of("SPRING10", "a,b", "' OR 1=1--", "1..5", "long(3)", "{{7*7}}", "each(a.b)"), values("SPRING10\r\na,b\n\n' OR 1=1--\n1..5\nlong(3)\n{{7*7}}\neach(a.b)\n"));
    }
    @Test void aJsonArrayGivesItsItemsWithTheirType() throws IOException {
        List<ScenarioPlanner.Item> items = ScenarioPlanner.items(ValueFile.of("[88190, \"88214\", null, \"x,y\", 1.50]", "ids.json", 1).text(), Map.of());
        assertEquals(List.of("88190", "88214", "null", "x,y", "1.50"), items.stream().map(ScenarioPlanner.Item::value).toList());
        assertEquals(List.of(false, true, false, true, false), items.stream().map(ScenarioPlanner.Item::text).toList());
        assertEquals("[{\"id\":1}]", values("[{\"id\":1}]").getFirst());
    }
    @Test void saysWhatCountsOnceAndWhatWasLeftOut() throws IOException {
        assertEquals("2 values from codes.txt · 1 line was there before and counts once", ValueFile.of("a\nb\na", "codes.txt", 1).says());
        ValueFile many = ValueFile.of(IntStream.range(0, 10_003).mapToObj(i -> "c" + i).collect(Collectors.joining("\n")), "big.txt", 1);
        assertEquals("10,000 values from big.txt · the last 3 were left out: a list may have 10,000", many.says());
        assertThrows(IOException.class, () -> ValueFile.of("\n \n", "empty.txt", 1));
    }
    @Test void rowsKeepTheirCells() throws IOException {
        ValueFile rows = ValueFile.of("alice,pw1\nbob,\"p,2\"", "accounts.csv", 2);
        assertEquals("2 rows from accounts.csv", rows.says());
        assertEquals(List.of("alice", "pw1", "bob", "p,2"), ScenarioPlanner.values(rows.text(), Map.of()));
    }
}
