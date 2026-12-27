package dev.nquangit.corestra.ui.component;

import org.junit.jupiter.api.Test;

import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WrappedTextFocusTest {
    @Test
    void guidanceIsNoTabStopButCanBeSelectedWithTheMouse() {
        WrappedText text = new WrappedText("Which requests start this step.");
        assertFalse(text.isFocusable());

        var press = new MouseEvent(text, MouseEvent.MOUSE_PRESSED, 0, 0, 1, 1, 1, false, MouseEvent.BUTTON1);
        text.getMouseListeners()[text.getMouseListeners().length - 1].mousePressed(press);
        assertTrue(text.isFocusable(), "Ctrl+C needs the focus");

        for (var listener : text.getFocusListeners()) listener.focusLost(new FocusEvent(text, FocusEvent.FOCUS_LOST));
        assertFalse(text.isFocusable());
    }
}
