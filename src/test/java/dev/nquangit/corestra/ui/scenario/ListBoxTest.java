package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.LiveList;
import dev.nquangit.corestra.scenario.Scenario;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ListBoxTest {
    private static ListBox.Source source(String... results) {
        return new ListBox.Source() {
            @Override public List<String> results() { return List.of(results); }
            @Override public List<Scenario.Who> people() { return List.of(Scenario.Who.ME, Scenario.Who.OTHER); }
            @Override public ListBox.Read read(LiveList list) { return new ListBox.Read(List.of("1"), 0, ""); }
        };
    }
    @Test void keepsTheTextOfEveryKindOfList() {
        for (String text : List.of("1, 2, 3", "a\nb", "", "each(list_orders.ids as other up to 200)", "1, each(list_orders.ids)")) {
            ListBox box = new ListBox(text, source("list_orders.ids"), () -> 1);
            assertEquals(text, box.getText());
            assertEquals("", box.problem());
        }
    }
    @Test void aListWhoseFunctionIsGoneStaysAndSaysSo() {
        ListBox box = new ListBox("each(old.ids)", source("list_orders.ids"), () -> 1);
        assertEquals("each(old.ids)", box.getText());
        assertTrue(box.problem().startsWith("old.ids does not exist any more"), box.problem());
    }
    @Test void typingIsReported() {
        ListBox box = new ListBox("1", source(), () -> 1);
        List<String> seen = new ArrayList<>();
        box.onChange(() -> seen.add(box.getText()));
        box.area().append(", 2");
        assertEquals(List.of("1, 2"), seen);
    }
    @Test void aLongOrLiveListIsAButtonThatSaysWhatItIs() {
        String many = IntStream.range(0, 38).mapToObj(i -> "code" + i).collect(Collectors.joining(", "));
        assertFalse(ListField.inPlace(many));
        assertEquals("38 values", ListField.states(many));
        assertEquals("list_orders.ids as other, at most 5", ListField.states("each(list_orders.ids as other up to 5)"));
        ListField field = new ListField("codes", new ValuesField("", 6, true), source(), text -> { });
        field.show(many, field.field::setText);
        assertEquals(many, field.text());
        field.show("1, 2", field.field::setText);
        field.field.setText("1, 2, 3");
        assertEquals("1, 2, 3", field.text());
    }
}
