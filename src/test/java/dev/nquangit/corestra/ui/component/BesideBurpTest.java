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

/** The rail and its drawers beside Burp's own tabs: they live in the layered pane of Burp's window. */
class BesideBurpTest {
    private final JTabbedPane burp = new JTabbedPane();
    private final JPanel repeater = new JPanel(new BorderLayout()), proxy = new JPanel(new BorderLayout()), corestra = new JPanel(new BorderLayout());
    private final JTabbedPane tabs = new JTabbedPane();
    private final JPanel flowise = new JPanel();
    private final OverlayHost own = new OverlayHost(tabs);
    private final ViewRail rail = new ViewRail(own, tabs);
    private final Edited view = new Edited();
    private final JLayeredPane layered = new JLayeredPane();
    private final int listenersBefore;
    private final OverlayHost beside;

    /** A view with an edit that is not saved yet. */
    private static final class Edited extends JPanel implements UnsavedChanges {
        boolean dirty;

        @Override public boolean hasUnsavedChanges() { return dirty; }
        @Override public boolean saveChanges() { dirty = false; return true; }
    }

    BesideBurpTest() throws Exception {
        tabs.addTab("Flowise", flowise);
        own.setTabs(tabs);
        corestra.add(own);
        corestra.add(rail, BorderLayout.EAST);
        rail.addView("Sessions", ViewRail.Icon.SESSION, "Sessions title", view);
        rail.addView("Log", ViewRail.Icon.LOG, "Log title", new JPanel());
        rail.addView("Trigger", ViewRail.Icon.TRIGGER, "Trigger title", new JPanel(), flowise, null);
        repeater.add(new JLabel("request"));
        burp.addTab("Repeater", repeater);
        burp.addTab("Proxy", proxy);
        burp.addTab("Corestra", corestra);
        layered.setSize(1200, 700);
        burp.setBounds(0, 30, 1200, 640);
        layered.add(burp, JLayeredPane.DEFAULT_LAYER);
        burp.doLayout();
        listenersBefore = burp.getChangeListeners().length;
        beside = OverlayHost.besideTabs(burp, corestra, rail);
        edt(() -> beside.install(layered));
        settle();
    }

    private static void edt(Runnable work) throws Exception {
        SwingUtilities.invokeAndWait(work);
    }

    /** Docking runs after the layout. */
    private static void settle() throws Exception {
        edt(() -> { });
        edt(() -> { });
    }

    private Rectangle tab(JPanel shown) {
        return SwingUtilities.convertRectangle(burp, shown.getBounds(), layered);
    }

    @Test
    void theRailStandsAtTheRightOfEveryBurpTabWhichGivesItRoom() throws Exception {
        edt(() -> {
            Rectangle tab = tab(repeater);
            assertEquals(new Rectangle(tab.x + tab.width - ViewRail.WIDTH, tab.y, ViewRail.WIDTH, tab.height), beside.getBounds());
            assertEquals(ViewRail.WIDTH, repeater.getInsets().right);
            rail.doLayout();
            assertFalse(item("rail.Trigger").isVisible(), "views of a Corestra tab stay in Corestra");
            assertTrue(item("rail.Log").isVisible());
            burp.setSelectedIndex(1);
        });
        settle();
        edt(() -> {
            assertNull(repeater.getBorder(), "Burp's own border is back");
            assertEquals(ViewRail.WIDTH, proxy.getInsets().right);
            burp.setSelectedComponent(corestra);
        });
        settle();
        edt(() -> {
            assertSame(corestra, rail.getParent());
            assertEquals(0, beside.getWidth(), "never over Corestra itself");
            assertNull(proxy.getBorder());
            assertEquals(0, corestra.getInsets().right);
            rail.doLayout();
            assertTrue(item("rail.Trigger").isVisible());
        });
    }

    private java.awt.Component item(String name) {
        for (java.awt.Component c : rail.getComponents()) if (name.equals(c.getName())) return c;
        throw new AssertionError(name);
    }

    @Test
    void aPinnedViewStandsLeftOfTheRailAndFollowsToTheNextBurpTab() throws Exception {
        edt(() -> {
            rail.toggle("Sessions");
            beside.shownDrawer().togglePin();
        });
        settle();
        edt(() -> {
            assertTrue(SwingUtilities.isDescendingFrom(view, beside));
            Rectangle tab = tab(repeater);
            assertEquals(tab.x + tab.width, beside.getX() + beside.getWidth());
            assertEquals(tab.y, beside.getY(), "Burp's tab strip stays free");
            assertEquals(beside.getWidth(), repeater.getInsets().right, "Repeater shrinks instead of being covered");
            assertEquals(rail.getX(), beside.shownDrawer().panel.getX() + beside.shownDrawer().panel.getWidth());
            burp.setSelectedIndex(1);
        });
        settle();
        edt(() -> {
            assertEquals(beside.getWidth(), proxy.getInsets().right);
            assertTrue(rail.shown("Sessions"));
            beside.shownDrawer().togglePin(); // the choice is remembered
            rail.toggle("Sessions");
        });
        settle();
        edt(() -> {
            assertFalse(beside.holdsDrawers());
            assertEquals(ViewRail.WIDTH, proxy.getInsets().right, "only the rail is left");
        });
    }

    @Test
    void aViewIsInOnePlaceAndItsIconBringsItToTheRail() throws Exception {
        edt(() -> {
            rail.toggle("Sessions");
            burp.setSelectedComponent(corestra);
            assertFalse(rail.shown("Sessions"));
            rail.toggle("Sessions");
            assertTrue(rail.shown("Sessions"));
            assertTrue(SwingUtilities.isDescendingFrom(view, own));
            assertFalse(beside.holdsDrawers());
            burp.setSelectedIndex(0);
            assertFalse(rail.shown("Sessions"));
            rail.toggle("Sessions");
            assertTrue(SwingUtilities.isDescendingFrom(view, beside));
            assertFalse(own.holdsDrawers());
        });
    }

    @Test
    void unsavedEditsAreMarkedInTheOtherPlaceAndComeBackWhenItIsTurnedOff() throws Exception {
        edt(() -> {
            rail.toggle("Sessions");
            view.dirty = true;
            burp.setSelectedComponent(corestra);
            String tip = ((JComponent) item("rail.Sessions")).getToolTipText();
            assertTrue(tip.contains("unsaved edits"), tip);
            beside.dispose();
            assertTrue(SwingUtilities.isDescendingFrom(view, own), "not lost with the place it was open in");
            assertTrue(rail.shown("Sessions"));
            assertTrue(view.dirty);
        });
    }

    @Test
    void aViewOpensOverTheBurpTabAndLetsClicksOnItsShadowThrough() throws Exception {
        edt(() -> rail.toggle("Sessions"));
        settle();
        edt(() -> {
            Drawer.Live live = beside.shownDrawer();
            assertEquals(ViewRail.WIDTH, repeater.getInsets().right);
            assertTrue(live.panel.getX() > 0, "room for the shadow");
            assertFalse(beside.contains(1, 50));
            assertTrue(beside.contains(live.panel.getX() + 2, 50));
            assertTrue(beside.contains(beside.getWidth() - 2, 50));
            java.awt.event.MouseEvent press = new java.awt.event.MouseEvent(repeater, java.awt.event.MouseEvent.MOUSE_PRESSED, 0, 0, 5, 5, 1, false);
            beside.outsideClick(press);
            assertFalse(beside.holdsDrawers(), "a click in Repeater closes it");
            rail.toggle("Sessions");
            view.dirty = true;
            beside.outsideClick(press);
            assertFalse(rail.shown("Sessions"));
            assertTrue(beside.holdsDrawers(), "kept with its unsaved edit");
        });
    }

    @Test
    void namesSlideOutOverTheBurpTabWithoutTakingMoreRoom() throws Exception {
        edt(() -> {
            for (int i = 0; i < ViewRail.OPEN_TICKS; i++) rail.hoverTick(true);
            assertTrue(rail.getWidth() > ViewRail.WIDTH);
            assertEquals(rail.getWidth(), beside.getWidth());
        });
        settle();
        edt(() -> {
            assertEquals(ViewRail.WIDTH, repeater.getInsets().right);
            for (int i = 0; i < ViewRail.CLOSE_TICKS; i++) rail.hoverTick(false);
            assertEquals(ViewRail.WIDTH, beside.getWidth());
            rail.setLabels(ViewRail.Labels.ALWAYS);
        });
        settle();
        edt(() -> assertEquals(rail.getWidth(), repeater.getInsets().right, "always shown: the tab makes room"));
    }

    @Test
    void followsTheSizeOfTheBurpTab() throws Exception {
        edt(() -> {
            burp.setBounds(0, 60, 1000, 500); // Burp's tab strip wrapped to a second line, the window shrank
            burp.doLayout();
            for (var listener : repeater.getComponentListeners()) listener.componentResized(null);
            Rectangle tab = tab(repeater);
            assertEquals(new Rectangle(tab.x + tab.width - beside.getWidth(), tab.y, beside.getWidth(), tab.height), beside.getBounds());
        });
    }

    @Test
    void askedForInADetachedToolItMovesThereAndTheNextKeyClosesIt() throws Exception {
        assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
        edt(() -> {
            JFrame main = new JFrame(), detached = new JFrame();
            JTextField editor = new JTextField();
            main.setContentPane(layered);
            detached.add(editor);
            try {
                rail.toggle("Sessions");
                rail.toggleWindow("Sessions", editor);
                assertFalse(beside.holdsDrawers());
                assertSame(detached, SwingUtilities.getWindowAncestor(view).getOwner());
                rail.toggleWindow("Sessions", editor);
                assertFalse(SwingUtilities.getWindowAncestor(view).isShowing());
                rail.toggleWindow("Sessions", editor);
                rail.toggle("Sessions");
                assertTrue(SwingUtilities.isDescendingFrom(view, beside), "the rail takes it back");
            } finally {
                rail.closeWindows();
                main.dispose();
                detached.dispose();
            }
        });
    }

    @Test
    void disposeLeavesNothingInBurpsWindow() throws Exception {
        edt(() -> rail.toggle("Sessions"));
        settle();
        edt(() -> {
            beside.dispose();
            assertNull(beside.getParent());
            assertSame(corestra, rail.getParent());
            assertNull(repeater.getBorder());
            assertEquals(0, repeater.getComponentListeners().length);
            assertEquals(listenersBefore, burp.getChangeListeners().length);
        });
        settle();
        edt(() -> assertNull(repeater.getBorder()));
    }

    @Test
    void aViewOfACorestraTabStaysInCorestra() throws Exception {
        edt(() -> {
            rail.toggle("Trigger"); // e.g. Compare at the end of a run, while the user is in Repeater
            assertTrue(rail.shown("Trigger"));
            assertTrue(own.holdsDrawers());
            assertFalse(beside.holdsDrawers());
            burp.setSelectedIndex(1);
        });
        settle();
        edt(() -> {
            assertNull(repeater.getBorder());
            assertEquals(ViewRail.WIDTH, proxy.getInsets().right);
        });
    }

    @Test
    void aFailureOnTheWayHomeStillLeavesNothingInBurpsWindow() throws Exception {
        edt(() -> {
            rail.toggle("Sessions");
            view.dirty = true;
        });
        settle();
        edt(() -> {
            own.setThemeApplier(c -> { throw new IllegalStateException("theme"); });
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, beside::dispose);
            assertNull(beside.getParent());
            assertSame(corestra, rail.getParent());
            assertNull(repeater.getBorder());
            assertEquals(0, repeater.getComponentListeners().length);
            assertEquals(listenersBefore, burp.getChangeListeners().length);
        });
        settle();
        edt(() -> assertNull(repeater.getBorder()));
    }

    @Test
    void theHostIsFoundFromCorestrasOwnTabOnly() {
        assertSame(burp, OverlayHost.outerTabs(own, layered));
        assertNull(OverlayHost.outerTabs(new JPanel(), layered), "Corestra in a window of its own: no tabs of Burp to use");
        JComponent elsewhere = new JPanel();
        assertNull(OverlayHost.outerTabs(own, elsewhere));
    }
}
