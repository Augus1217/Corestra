package dev.nquangit.corestra.ui.scenario;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScenarioHistoryTest {
    @Test
    void consecutiveTypingInOneFieldIsOneUndoStep() {
        ScenarioHistory<String> history = new ScenarioHistory<>(100);
        history.record("a", "name", true);
        history.record("ab", "name", true);

        assertEquals("a", history.undo("abc"));
        assertFalse(history.canUndo());
        assertTrue(history.canRedo());
        assertEquals("abc", history.redo("a"));
    }

    @Test
    void anotherFieldAndNonTypingEditsStartNewSteps() {
        ScenarioHistory<String> history = new ScenarioHistory<>(2);
        history.record("a", "name", true);
        history.record("ab", "about", true);
        history.record("abc", "about", false);

        assertEquals("abc", history.undo("abcd"));
        assertEquals("ab", history.undo("abc"));
        assertFalse(history.canUndo(), "history is capped at two snapshots");
    }
}
