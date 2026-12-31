package dev.nquangit.corestra.scenario;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LiveListTest {
    @Test void readsAndWritesTheSameText() {
        for (String text : List.of("each(list_orders.ids)", "each(list_orders.ids as other)", "each(list_orders.ids up to 200)", "each(list_orders.ids as maker up to 5)", "each(list orders 2.ids as other)", "each(v1.2.ids)"))
            assertEquals(text, LiveList.of(text).text());
        assertEquals(Scenario.Who.OTHER, LiveList.of(" each( a.b  as other ) ").as());
        for (String text : List.of("each(ids)", "each(a.b) x", "each(a.b as)", "'each(a.b)'", "", "each(a.b up to all)")) assertNull(LiveList.of(text), text);
    }
    @Test void standsBetweenTypedValuesButNotInQuotes() {
        assertEquals(List.of("each(a.b)", "each(c.d up to 3)"), LiveList.all("1, each(a.b)\n2, each(c.d up to 3)").stream().map(LiveList::text).toList());
        assertFalse(LiveList.in("1, 'each(a.b)', reach(a.b)"));
    }
}
