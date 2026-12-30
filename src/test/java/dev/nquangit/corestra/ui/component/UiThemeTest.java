package dev.nquangit.corestra.ui.component;

import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UiThemeTest {
    @Test
    void paintedTextTakesTheSmoothingOfTheLookAndFeelsLabels() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Object text = UIManager.get(RenderingHints.KEY_TEXT_ANTIALIASING);
            Object contrast = UIManager.get(RenderingHints.KEY_TEXT_LCD_CONTRAST);
            Graphics2D g = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics();
            try {
                UIManager.put(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);
                UIManager.put(RenderingHints.KEY_TEXT_LCD_CONTRAST, 120);
                UiTheme.smoothText(g);
                assertEquals(RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB, g.getRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING));
                assertEquals(120, g.getRenderingHint(RenderingHints.KEY_TEXT_LCD_CONTRAST));
            } finally {
                UIManager.put(RenderingHints.KEY_TEXT_ANTIALIASING, text);
                UIManager.put(RenderingHints.KEY_TEXT_LCD_CONTRAST, contrast);
                g.dispose();
            }
        });
    }
}
