package dev.nquangit.corestra.ui.component;

import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Rectangle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/** A rail view opened beside Burp's own tabs: its drawer lives in the layered pane of Burp's window. */
class BesideBurpTest {
    private final JTabbedPane burp = new JTabbedPane();
    private final JPanel repeater = new JPanel(new BorderLayout()), proxy = new JPanel(new BorderLayout()), corestra = new JPanel(new BorderLayout());
    private final JTabbedPane tabs = new JTabbedPane();
    private final OverlayHost own = new OverlayHost(tabs);
    private final ViewRail rail = new ViewRail(own, tabs);
    private final JPanel view = new JPanel();
    private final JLayeredPane layered = new JLayeredPane();
    private final OverlayHost beside;

    BesideBurpTest() {
        tabs.addTab("Flowise", new JPanel());
        own.setTabs(tabs);
        corestra.add(own);
        corestra.add(rail, BorderLayout.EAST);
        rail.addView("Sessions", ViewRail.Icon.SESSION, "Sessions title", view);
        repeater.add(new JLabel("request"));
        burp.addTab("Repeater", repeater);
        burp.addTab("Proxy", proxy);
        burp.addTab("Corestra", corestra);
        layered.setSize(1200, 700);
        burp.setBounds(0, 30, 1200, 640);
        layered.add(burp, JLayeredPane.DEFAULT_LAYER);
        burp.doLayout();
        beside = OverlayHost.besideTabs(burp, corestra);
        layered.add(beside, JLayeredPane.PALETTE_LAYER);
    }

    @Test
    void opensPinnedAtTheRightOfTheBurpTabWhichGivesItRoom() throws Exception {
        SwingUtilities.invokeAndWait(() -> rail.toggleBeside("Sessions", beside));
        SwingUtilities.invokeAndWait(() -> { }); // docking runs after the layout
        SwingUtilities.invokeAndWait(() -> {
            assertTrue(SwingUtilities.isDescendingFrom(view, beside));
            Rectangle tab = SwingUtilities.convertRectangle(burp, repeater.getBounds(), layered);
            assertEquals(tab.x + tab.width, beside.getX() + beside.getWidth());
            assertEquals(tab.y, beside.getY(), "Burp's tab strip stays free");
            assertEquals(tab.height, beside.getHeight());
            assertEquals(beside.getWidth(), repeater.getInsets().right, "Repeater shrinks instead of being covered");

            burp.setSelectedIndex(1);
        });
        SwingUtilities.invokeAndWait(() -> { });
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(0, repeater.getInsets().right);
            assertEquals(beside.getWidth(), proxy.getInsets().right, "it follows to the next Burp tab");
            rail.toggleBeside("Sessions", beside);
        });
        SwingUtilities.invokeAndWait(() -> {
            assertFalse(beside.holdsDrawers());
            assertEquals(0, beside.getWidth(), "nothing left over Burp");
            assertEquals(0, proxy.getInsets().right);
            assertNull(proxy.getBorder(), "Burp's own border is back");
        });
    }

    @Test
    void hiddenOnTheCorestraTabWhereTheRailTakesTheViewBack() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            rail.toggleBeside("Sessions", beside);
            burp.setSelectedComponent(corestra);
            assertEquals(0, beside.getWidth(), "never over Corestra itself");
            rail.toggle("Sessions");
            assertTrue(rail.shown("Sessions"));
            assertTrue(SwingUtilities.isDescendingFrom(view, own));
            assertFalse(beside.holdsDrawers());
        });
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(0, corestra.getInsets().right);
            burp.setSelectedIndex(0);
            rail.toggleBeside("Sessions", beside);
            assertTrue(SwingUtilities.isDescendingFrom(view, beside), "and Burp's tab takes it from the rail");
            assertFalse(rail.shown("Sessions"));
        });
    }

    @Test
    void unpinnedItFloatsAndLetsClicksOnItsShadowThrough() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            rail.toggleBeside("Sessions", beside);
            Drawer.Live live = beside.shownDrawer();
            live.togglePin();
        });
        SwingUtilities.invokeAndWait(() -> {
            Drawer.Live live = beside.shownDrawer();
            assertEquals(0, repeater.getInsets().right);
            assertTrue(live.panel.getX() > 0, "room for the shadow");
            assertFalse(beside.contains(1, 50));
            assertTrue(beside.contains(live.panel.getX() + 2, 50));
            live.togglePin();
        });
    }

    @Test
    void followsTheSizeOfTheBurpTab() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            rail.toggleBeside("Sessions", beside);
            burp.setBounds(0, 60, 1000, 500); // Burp's tab strip wrapped to a second line, the window shrank
            burp.doLayout();
            for (var listener : repeater.getComponentListeners()) listener.componentResized(null);
            Rectangle tab = SwingUtilities.convertRectangle(burp, repeater.getBounds(), layered);
            assertEquals(new Rectangle(tab.x + tab.width - beside.getWidth(), tab.y, beside.getWidth(), tab.height), beside.getBounds());
        });
    }

    @Test
    void askedForFromAnotherWindowItMovesThereAndTheNextKeyClosesIt() throws Exception {
        assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
        SwingUtilities.invokeAndWait(() -> {
            JFrame main = new JFrame(), detached = new JFrame();
            JTextField editor = new JTextField();
            main.setContentPane(layered);
            detached.add(editor);
            try {
                rail.toggleBeside("Sessions", beside);
                rail.toggleBeside("Sessions", editor);
                assertFalse(beside.holdsDrawers());
                assertSame(detached, SwingUtilities.getWindowAncestor(view).getOwner());
                rail.toggleBeside("Sessions", editor);
                assertFalse(SwingUtilities.getWindowAncestor(view).isShowing());
            } finally {
                rail.closeBeside();
                main.dispose();
                detached.dispose();
            }
        });
    }

    @Test
    void disposeLeavesNothingInBurpsWindow() throws Exception {
        int listeners = burp.getChangeListeners().length;
        SwingUtilities.invokeAndWait(() -> rail.toggleBeside("Sessions", beside));
        SwingUtilities.invokeAndWait(() -> { });
        SwingUtilities.invokeAndWait(() -> {
            beside.dispose();
            assertNull(beside.getParent());
            assertNull(repeater.getBorder());
            assertEquals(0, repeater.getComponentListeners().length);
            assertEquals(listeners - 1, burp.getChangeListeners().length);
        });
    }

    @Test
    void theHostIsFoundFromCorestrasOwnTabOnly() {
        assertSame(burp, OverlayHost.outerTabs(own, layered));
        assertNull(OverlayHost.outerTabs(new JPanel(), layered), "Corestra in a window of its own: no tabs of Burp to use");
        JComponent elsewhere = new JPanel();
        assertNull(OverlayHost.outerTabs(own, elsewhere));
    }
}
