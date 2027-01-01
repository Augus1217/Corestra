package dev.nquangit.corestra.ui.component;

import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WrappedTextHeightTest {
    /** A line of help below the fold changed while typing, and the form scrolled to it: the next click hit another field. */
    @Test
    void aNewTextDoesNotScrollTheForm() throws Exception {
        boolean[] scrolled = new boolean[1];
        WrappedText text = new WrappedText("One request.", 300) {
            @Override public void scrollRectToVisible(java.awt.Rectangle area) { scrolled[0] = true; }
        };
        SwingUtilities.invokeAndWait(() -> {
            text.setSize(300, 40);
            text.updateUI(); // the theme changed
            text.setText("Three requests.");
        });
        SwingUtilities.invokeAndWait(() -> { });
        assertFalse(scrolled[0]);
    }

    /** The last line of a question often says what is kept. A line that just fits was counted as one and drawn as two. */
    @Test
    void theLastLineIsNeverCut() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            String[] words = "Used by Break the flow copy on Bank transfer, Same request at once cannot run until you choose else there “pay” are stopped its 1000 ms".split(" ");
            Random random = new Random(1);
            for (int i = 0; i < 1500; i++) {
                StringBuilder text = new StringBuilder();
                for (int n = 6 + random.nextInt(50); n > 0; n--) text.append(words[random.nextInt(words.length)]).append(' ');
                WrappedText wrapped = new WrappedText(text.toString().strip(), 520);
                int height = wrapped.getPreferredSize().height;
                wrapped.setSize(520, height);
                try {
                    double drawn = wrapped.modelToView2D(wrapped.getDocument().getLength()).getMaxY();
                    assertTrue(drawn <= height, "drawn " + drawn + " in " + height + ": " + text);
                } catch (javax.swing.text.BadLocationException impossible) { throw new AssertionError(impossible); }
            }
        });
    }
}
