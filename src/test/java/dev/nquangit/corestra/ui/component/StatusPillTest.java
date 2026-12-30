package dev.nquangit.corestra.ui.component;

import org.junit.jupiter.api.Test;

import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class StatusPillTest {
    @Test
    void itsWidthHoldsTheWholeTextAtEveryFontSize() {
        for (int size = 9; size <= 32; size++) assertArrayEquals(paint(size, 200), paint(size, 0), "font size " + size);
    }

    private static int[] paint(int size, int spare) {
        BufferedImage image = new BufferedImage(500, 60, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setFont(new Font(Font.DIALOG, Font.PLAIN, size));
        StatusPill.paint(g, "expired", UiPalette.Tone.BAD, 0, 0, StatusPill.width("expired", g.getFontMetrics()) + spare, 60, 0f);
        g.dispose();
        return image.getRGB(0, 0, 500, 60, null, 0, 500);
    }
}
