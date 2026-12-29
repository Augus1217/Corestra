package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.ScenarioResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SentViewTest {
    private static ScenarioResult.Sent sent(String request, String response, String problem, boolean dropped) {
        return new ScenarioResult.Sent("Pay", "me", response.isBlank() ? 0 : 200, request, response, problem, dropped, "http://127.0.0.1:1");
    }

    @Test
    void anEmptyMessageSaysWhy() {
        SentView view = new SentView(null, () -> "x");
        view.show(List.of(sent("GET / HTTP/1.1", "HTTP/1.1 200 OK", "", false), sent("", "", "", true),
                sent("", "", "needs quoteId", false), sent("GET / HTTP/1.1", "", "timed out", false)), 0);
        assertFalse(view.empty.isVisible());
        view.list.setSelectedIndex(1);
        assertTrue(view.empty.isVisible());
        assertTrue(view.empty.getText().contains("not kept"), view.empty.getText());
        view.list.setSelectedIndex(2);
        assertEquals("Not sent: needs quoteId", view.empty.getText());
        view.list.setSelectedIndex(3);
        assertEquals("No answer: timed out", view.empty.getText());
        view.show(List.of(), 0);
        assertFalse(view.empty.isVisible());
    }
}
