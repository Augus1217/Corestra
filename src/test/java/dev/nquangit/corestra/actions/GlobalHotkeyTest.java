package dev.nquangit.corestra.actions;

import org.junit.jupiter.api.Test;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlobalHotkeyTest {
    private static final int CTRL_ALT = InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK;

    @Test
    void matchesExactModifiersAndKey() {
        assertTrue(GlobalHotkey.matches("Ctrl+Alt+O", CTRL_ALT, KeyEvent.VK_O));
        assertFalse(GlobalHotkey.matches("Ctrl+Alt+O", CTRL_ALT | InputEvent.SHIFT_DOWN_MASK, KeyEvent.VK_O));
        assertFalse(GlobalHotkey.matches("Ctrl+Alt+O", InputEvent.CTRL_DOWN_MASK, KeyEvent.VK_O));
        assertFalse(GlobalHotkey.matches("Ctrl+Alt+O", CTRL_ALT, KeyEvent.VK_P));
        // Mouse-button masks don't matter.
        assertTrue(GlobalHotkey.matches("Ctrl+Alt+O", CTRL_ALT | InputEvent.BUTTON1_DOWN_MASK, KeyEvent.VK_O));
    }

    @Test
    void altGrTypingIsNotAHotkey() {
        // Windows reports AltGr as Ctrl+Alt: AltGr+O on a Polish layout types 'ó' and must not open the picker.
        assertFalse(GlobalHotkey.isHotkeyPress(CTRL_ALT, 'ó'));
        assertFalse(GlobalHotkey.isHotkeyPress(CTRL_ALT | InputEvent.ALT_GRAPH_DOWN_MASK, KeyEvent.CHAR_UNDEFINED));
        assertTrue(GlobalHotkey.isHotkeyPress(CTRL_ALT, KeyEvent.CHAR_UNDEFINED));
        assertTrue(GlobalHotkey.isHotkeyPress(CTRL_ALT, (char) 0x0f)); // control character for Ctrl+O
        assertTrue(GlobalHotkey.isHotkeyPress(CTRL_ALT, 'o'));
    }

    @Test
    void observedPressesReachBurpOnceAndAMissedReleaseDoesNotSwallowTheNextOne() {
        int[] presses = {0};
        boolean[] keep = {false};
        try (GlobalHotkey hotkey = GlobalHotkey.observe("Ctrl+Alt+A", anchor -> { presses[0]++; return keep[0]; })) {
            assertFalse(hotkey.dispatcher.dispatchKeyEvent(key(KeyEvent.KEY_PRESSED, KeyEvent.VK_A)), "Burp gets the press");
            assertTrue(hotkey.dispatcher.dispatchKeyEvent(key(KeyEvent.KEY_PRESSED, KeyEvent.VK_A)), "a held key repeats");
            assertEquals(1, presses[0]);
            hotkey.dispatcher.dispatchKeyEvent(key(KeyEvent.KEY_PRESSED, KeyEvent.VK_CONTROL)); // released in another program
            keep[0] = true;
            assertTrue(hotkey.dispatcher.dispatchKeyEvent(key(KeyEvent.KEY_PRESSED, KeyEvent.VK_A)), "it closed the list");
            assertEquals(2, presses[0]);
        }
    }

    private static KeyEvent key(int id, int code) {
        return new KeyEvent(new javax.swing.JPanel(), id, 0, CTRL_ALT, code, KeyEvent.CHAR_UNDEFINED);
    }

    @Test
    void matchesDigitsAndFunctionKeys() {
        assertTrue(GlobalHotkey.matches("Ctrl+7", InputEvent.CTRL_DOWN_MASK, KeyEvent.VK_7));
        assertTrue(GlobalHotkey.matches("Ctrl+Shift+F5", InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK, KeyEvent.VK_F5));
        assertTrue(GlobalHotkey.matches("Meta+F13", InputEvent.META_DOWN_MASK, KeyEvent.VK_F13));
        assertTrue(GlobalHotkey.matches("Cmd+F24", InputEvent.META_DOWN_MASK, KeyEvent.VK_F24));
    }
}
