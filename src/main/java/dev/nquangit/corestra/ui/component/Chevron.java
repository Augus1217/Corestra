package dev.nquangit.corestra.ui.component;

import javax.swing.Icon;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;

/** The fold mark of a group heading: ▾ open, ▸ folded; painted in the component's own text colour. */
public record Chevron(boolean folded, int size) implements Icon {
    @Override public int getIconWidth() { return size; }
    @Override public int getIconHeight() { return size; }
    @Override public void paintIcon(Component component, Graphics graphics, int x, int y) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(component.getForeground());
        g.translate(x, y);
        g.fill(folded ? new Polygon(new int[]{size / 4, size, size / 4}, new int[]{0, size / 2, size}, 3)
                : new Polygon(new int[]{0, size, size / 2}, new int[]{size / 4, size / 4, size}, 3));
        g.dispose();
    }
}
