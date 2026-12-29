package dev.nquangit.corestra.ui.retry;

import dev.nquangit.corestra.http.answer.AnswerGuess;
import dev.nquangit.corestra.http.answer.AnswerRules;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class AnswerQuestionTest {
    private static final AnswerGuess GUESS = new AnswerGuess("bank.test", "code", "00", 3, 3, "^E", "message", new AnswerGuess.Sample("GET / HTTP/1.1\r\nHost: bank.test\r\n\r\n", 200, "HTTP/1.1 200 OK\r\n\r\n{}"));

    @Test void eachButtonAnswersOnceAndThePageListsTheChoice() throws Exception {
        Map<String, String> stored = new HashMap<>();
        AnswerRules.Store store = new AnswerRules.Store(data(stored));
        SwingUtilities.invokeAndWait(() -> {
            AnswerQuestion question = new AnswerQuestion();
            int[] answered = {0};
            question.setStore(store, () -> answered[0]++);
            assertFalse(question.isVisible());
            question.show(GUESS); button(question, "HTTP status is enough").doClick();
            assertEquals(List.of("bank.test"), store.byStatus());
            assertFalse(question.isVisible());
            AnswerRulesPage page = new AnswerRulesPage(store);
            JTable table = all(page).filter(JTable.class::isInstance).map(JTable.class::cast).findFirst().orElseThrow();
            assertEquals("HTTP status only", table.getValueAt(0, 2));
            store.askAgain("bank.test");
            question.show(GUESS); button(question, "Use it").doClick();
            assertEquals(List.of(GUESS.rule()), store.rules().rules());
            page.reload();
            assertEquals(1, table.getRowCount());
            assertEquals("code = \"00\"", table.getValueAt(0, 2));
            assertEquals("code starts with E", table.getValueAt(0, 3));
            assertEquals(2, answered[0]);
        });
    }

    @Test void aRuleMadeElsewhereIsNotReplaced() throws Exception {
        AnswerRules.Store store = new AnswerRules.Store(data(new HashMap<>()));
        AnswerRules.Rule own = new AnswerRules.Rule("bank.test", "", "message", GUESS.rule().refused(), List.of());
        SwingUtilities.invokeAndWait(() -> {
            AnswerQuestion question = new AnswerQuestion(); question.setStore(store, () -> { });
            question.show(GUESS); AbstractButton use = button(question, "Use it");
            store.put(own);
            use.doClick();
            assertEquals(List.of(own), store.rules().rules());
            assertFalse(question.isVisible());
        });
        AnswerQuestion second = new AnswerQuestion();
        SwingUtilities.invokeAndWait(() -> { store.remove(own); second.setStore(store, () -> { }); second.show(GUESS); store.put(own); });
        SwingUtilities.invokeAndWait(() -> assertFalse(second.isVisible(), "the other tabs stop asking"));
    }

    @Test void aLookThatFindsNothingClosesTheQuestion() throws Exception {
        AnswerRules.Store store = new AnswerRules.Store(data(new HashMap<>()));
        AnswerQuestion question = new AnswerQuestion();
        SwingUtilities.invokeAndWait(() -> { question.setStore(store, () -> { }); question.show(GUESS); question.offer(() -> List.of(GUESS.example())); });
        settle(); SwingUtilities.invokeAndWait(() -> assertTrue(question.isVisible(), "one answer is too few to tell"));
        AnswerGuess.Sample other = new AnswerGuess.Sample("GET / HTTP/1.1\r\nHost: other.test\r\n\r\n", 200, "HTTP/1.1 200 OK\r\n\r\n{}");
        SwingUtilities.invokeAndWait(() -> question.offer(() -> List.of(other)));
        for (int i = 0; i < 50 && question.isVisible(); i++) settle();
        assertFalse(question.isVisible());
    }
    private static void settle() throws Exception { Thread.sleep(100); SwingUtilities.invokeAndWait(() -> { }); }

    private static burp.api.montoya.persistence.PersistedObject data(Map<String, String> stored) {
        return (burp.api.montoya.persistence.PersistedObject) java.lang.reflect.Proxy.newProxyInstance(AnswerQuestionTest.class.getClassLoader(), new Class<?>[]{burp.api.montoya.persistence.PersistedObject.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getString" -> stored.get((String) args[0]);
            case "setString" -> { stored.put((String) args[0], (String) args[1]); yield null; }
            case "deleteString" -> { stored.remove((String) args[0]); yield null; }
            default -> null;
        });
    }

    private static AbstractButton button(Container in, String text) { return all(in).filter(AbstractButton.class::isInstance).map(AbstractButton.class::cast).filter(button -> text.equals(button.getText())).findFirst().orElseThrow(); }
    private static Stream<Component> all(Container in) { return Stream.of(in.getComponents()).flatMap(child -> Stream.concat(Stream.of(child), child instanceof Container more ? all(more) : Stream.empty())); }
}
