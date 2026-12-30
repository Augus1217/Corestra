package burp;

import javax.swing.DefaultListCellRenderer;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JTable;
import javax.swing.JTextArea;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;

/** Does what Burp's theme customizer does to a tree (seen with javap on burpsuite.jar); lives in package burp like it. */
public final class FakeBurpTheme {
    public static final class Renderer extends DefaultListCellRenderer {
    }

    /** A part of Burp's own, such as its message editor. */
    public static final class Part extends javax.swing.JPanel {
    }

    /** A new font size: Burp hands the look and feel's own fonts down the tree. */
    public static void font(Component component, javax.swing.plaf.FontUIResource font) {
        if (component instanceof javax.swing.JPanel) component.setFont(font);
        if (component instanceof Container container) for (Component child : container.getComponents()) font(child, font);
    }

    private FakeBurpTheme() {
    }

    public static void apply(Component component) {
        if (component instanceof JList<?> list) {
            list.setFocusable(false);
            list.setCellRenderer(new Renderer());
        } else if (component instanceof JComboBox<?> combo) {
            combo.setFocusable(false);
            combo.setRenderer(new Renderer());
        } else if (component instanceof javax.swing.JTabbedPane tabs) {
            tabs.setFocusable(false);
        } else if (component instanceof javax.swing.AbstractButton) {
            component.setFocusable(false);
        } else if (component instanceof JTable table) {
            table.setRowHeight(18);
        } else if (component instanceof JTextArea area) {
            area.setFont(new Font(Font.DIALOG, Font.PLAIN, 12));
        }
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) apply(child);
        }
    }
}
