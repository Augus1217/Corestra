package dev.nquangit.corestra.ui.component;

import javax.swing.JTextField;
import javax.swing.Timer;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * Keys pressed between the hotkey and the moment the popup's filter has the focus: they would go into the request behind
 * it. They are kept and typed into the filter. After a second without a popup they are given back. EDT only.
 */
final class EarlyKeys implements KeyEventDispatcher {
    private static final int LONGEST_MILLIS = 1000;
    private static EarlyKeys current;

    private final List<KeyEvent> keys = new ArrayList<>();
    private final Timer giveUp = new Timer(LONGEST_MILLIS, event -> release());

    private EarlyKeys() {
        giveUp.setRepeats(false);
        giveUp.start();
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(this);
    }

    /** Starts keeping keys, or goes on when it already does. */
    static EarlyKeys hold() {
        if (current == null) current = new EarlyKeys();
        else current.giveUp.restart();
        return current;
    }

    /** Hands everything over once {@code filter} has the focus. */
    void giveTo(JTextField filter) {
        filter.addFocusListener(new FocusAdapter() {
            @Override public void focusGained(FocusEvent event) {
                filter.removeFocusListener(this);
                release();
            }
        });
    }

    /** Ends keeping; the keys go to whatever has the focus now. */
    private void release() {
        if (current != this) return;
        current = null;
        giveUp.stop();
        KeyboardFocusManager manager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
        manager.removeKeyEventDispatcher(this);
        for (KeyEvent key : keys) {
            java.awt.Component owner = manager.getFocusOwner();
            if (owner != null) owner.dispatchEvent(new KeyEvent(owner, key.getID(), key.getWhen(), key.getModifiersEx(),
                    key.getKeyCode(), key.getKeyChar(), key.getKeyLocation()));
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getID() == KeyEvent.KEY_RELEASED) return false;
        if ((event.getModifiersEx() & (InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK | InputEvent.META_DOWN_MASK)) != 0) {
            return event.getID() == KeyEvent.KEY_TYPED; // the letter of the hotkey itself is not text
        }
        int code = event.getKeyCode();
        if (event.getID() == KeyEvent.KEY_PRESSED && (code == KeyEvent.VK_SHIFT || code == KeyEvent.VK_CONTROL || code == KeyEvent.VK_ALT)) return false;
        keys.add(event);
        return true;
    }
}
