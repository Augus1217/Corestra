package dev.nquangit.corestra.ui.component;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import java.awt.Dimension;
import java.awt.LayoutManager;

/** The line over a request or response editor. Two paired bars are as high as the higher one, so both editors start on one line at any font size. */
public final class EditorBar extends JPanel {
    private static final int HEIGHT_AT_LEAST = 36;
    private EditorBar twin = this;

    /** Creates a bar. */
    public EditorBar(LayoutManager layout) {
        super(layout);
        setBorder(BorderFactory.createEmptyBorder(4, 0, 4, 8));
    }

    /** Gives both bars one height. */
    public static void pair(EditorBar a, EditorBar b) {
        a.twin = b;
        b.twin = a;
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(100, Math.max(HEIGHT_AT_LEAST, Math.max(needed(), twin.needed())));
    }

    private int needed() {
        return getLayout().preferredLayoutSize(this).height;
    }
}
