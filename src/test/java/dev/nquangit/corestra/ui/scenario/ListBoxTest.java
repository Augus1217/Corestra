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
    @Test void aFunctionNameMayHaveDotsAndBrackets() {
        for (String name : List.of("GET /v1.0/orders", "Login (copy)")) {
            String text = "each(" + name + ".ids as other up to 5)";
            ListBox box = new ListBox(text, source(name + ".ids"), () -> 1);
            assertEquals(text, box.getText()); assertEquals("", box.problem());
            assertEquals(name, dev.nquangit.corestra.scenario.LiveList.of(text).function());
        }
    }
    @Test void aListThatIsReadCanBeStoppedAndHoldsTheFormMeanwhile() throws Exception {
        var began = new java.util.concurrent.CountDownLatch(1); var ended = new java.util.concurrent.CountDownLatch(1);
        ListBox.Source slow = new ListBox.Source() {
            @Override public List<String> results() { return List.of("list_orders.ids"); }
            @Override public List<dev.nquangit.corestra.scenario.Scenario.Who> people() { return List.of(dev.nquangit.corestra.scenario.Scenario.Who.ME); }
            @Override public ListBox.Read read(dev.nquangit.corestra.scenario.LiveList list) {
                began.countDown();
                try { Thread.sleep(60_000); } catch (InterruptedException stopped) { ended.countDown(); }
                return new ListBox.Read(List.of(), 0, "stopped");
            }
        };
        ListBox[] box = new ListBox[1];
        javax.swing.SwingUtilities.invokeAndWait(() -> { box[0] = new ListBox("each(list_orders.ids)", slow, () -> 1); button(box[0], "Read now").doClick(); });
        assertTrue(began.await(5, java.util.concurrent.TimeUnit.SECONDS));
        javax.swing.SwingUtilities.invokeAndWait(() -> { assertFalse(box[0].problem().isEmpty(), "OK waits"); button(box[0], "Stop").doClick(); });
        assertTrue(ended.await(5, java.util.concurrent.TimeUnit.SECONDS), "the requests stop");
        String[] held = {"?"};
        for (int i = 0; i < 100 && !held[0].isEmpty(); i++) { Thread.sleep(20); javax.swing.SwingUtilities.invokeAndWait(() -> held[0] = box[0].problem()); }
        assertEquals("", held[0]);
        javax.swing.SwingUtilities.invokeAndWait(() -> assertTrue(button(box[0], "Read now").isEnabled()));
    }
    private static javax.swing.AbstractButton button(java.awt.Container in, String text) {
        for (java.awt.Component each : in.getComponents()) {
            if (each instanceof javax.swing.AbstractButton found && text.equals(found.getText())) return found;
            if (each instanceof java.awt.Container inner) { var found = button(inner, text); if (found != null) return found; }
        }
        return null;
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
        assertFalse(ListField.states(many + ", {{x}}").isBlank());
        assertEquals("list_orders.ids as other, at most 5", ListField.states("each(list_orders.ids as other up to 5)"));
        ListField field = new ListField("codes", new ValuesField("", 6, true), source(), text -> { });
        field.show(many, field.field::setText);
        assertEquals(many, field.text());
        field.show("1, 2", field.field::setText);
        field.field.setText("1, 2, 3");
        assertEquals("1, 2, 3", field.text());
    }
}
