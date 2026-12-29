package dev.nquangit.corestra.ui.component;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/** Where the keyboard focus goes when a view opened from the palette closes. */
@ResourceLock("CorestraPromptDialogs")
class DrawerFocusReturnTest {
    private final JTabbedPane tabs = new JTabbedPane();
    private final JTextField top = new JTextField("first stop"), here = new JTextField("working here"), other = new JTextField("other tab");
    private final OverlayHost host = new OverlayHost(tabs);
    private Drawer.Handle drawer;
    private JFrame frame;

    @AfterEach
    void close() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            MenuSelectionManager.defaultManager().clearSelectedPath();
            if (frame != null) frame.dispose();
        });
    }

    @Test
    void aViewPickedInThePaletteGivesTheFocusBack() throws Exception {
        open();
        focus(here);
        pick(() -> { });
        close(drawer);
        waitFor(here);
    }

    @Test
    void fromAnotherTabItGoesToTheFirstStopOfTheTabOnScreenNotToBurp() throws Exception {
        open();
        focus(here);
        pick(() -> tabs.setSelectedIndex(1));
        close(drawer);
        waitFor(other);
    }

    private void open() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        SwingUtilities.invokeAndWait(() -> {
            JPanel first = new JPanel(new BorderLayout()), second = new JPanel();
            first.add(top, BorderLayout.NORTH);
            first.add(here, BorderLayout.SOUTH);
            second.add(other);
            tabs.addTab("First", first);
            tabs.addTab("Second", second);
            tabs.setFocusable(false); // Burp does this
            host.setTabs(tabs);
            frame = new JFrame();
            frame.add(new JButton("Burp's menu"), BorderLayout.NORTH);
            frame.add(host);
            frame.setSize(900, 600);
            frame.setVisible(true);
        });
    }

    private void pick(Runnable before) throws Exception {
        SwingUtilities.invokeAndWait(() -> ChooserPopup.show(host, "Command palette", "", List.of(new ChooserPopup.Option("Open view", "", false, false, () -> {
            before.run();
            drawer = Drawer.open(host, new Drawer.Spec("View").body(new JTextField("in the view")).key("view"));
        }))));
        JTextField filter = find((Container) MenuSelectionManager.defaultManager().getSelectedPath()[0]);
        waitFor(filter);
        SwingUtilities.invokeAndWait(() -> filter.getActionMap().get(filter.getInputMap().get(javax.swing.KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0)))
                .actionPerformed(null));
        for (int i = 0; i < 100 && !inDrawer(); i++) Thread.sleep(20);
        org.junit.jupiter.api.Assertions.assertTrue(inDrawer(), "the view has the focus, not " + owner());
    }

    private static boolean inDrawer() { return Drawer.insideDrawer(owner()); }

    private static void close(Drawer.Handle drawer) throws Exception { SwingUtilities.invokeAndWait(drawer::close); }

    private static void focus(Component part) throws Exception {
        SwingUtilities.invokeAndWait(part::requestFocusInWindow);
        waitFor(part);
    }

    private static void waitFor(Component part) throws Exception {
        for (int i = 0; i < 100 && owner() != part; i++) Thread.sleep(20);
        assertSame(part, owner());
    }

    private static Component owner() { return KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner(); }

    private static JTextField find(Container root) {
        for (Component child : root.getComponents()) {
            if (child instanceof JTextField field) return field;
            if (child instanceof Container nested && find(nested) instanceof JTextField field) return field;
        }
        return null;
    }
}
