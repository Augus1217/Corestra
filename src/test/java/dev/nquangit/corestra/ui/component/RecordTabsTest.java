package dev.nquangit.corestra.ui.component;

import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class RecordTabsTest {

    private static RecordTabs tabs(List<String> events) {
        RecordTabs tabs = new RecordTabs("profile")
                .onSelect(i -> events.add("select " + i))
                .onAdd(() -> events.add("add"))
                .onRename((i, name) -> events.add("rename " + i + " " + name))
                .onDuplicate(i -> events.add("duplicate " + i))
                .onMove((from, to) -> events.add("move " + from + " " + to))
                .onDelete(i -> events.add("delete " + i))
                .onClearAll(() -> events.add("clear"));
        tabs.setTabs(List.of(new RecordTabs.Tab("A", UiPalette.Tone.OK, "first"),
                new RecordTabs.Tab("B", UiPalette.Tone.MUTED, null), new RecordTabs.Tab("C", null, null)));
        return tabs;
    }

    @Test
    void tabsWiderThanTheStripLeaveRoomForTheScrollBar() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RecordTabs tabs = tabs(new ArrayList<>());
            int height = tabs.getPreferredSize().height;
            for (int width : new int[]{2000, 60}) {
                tabs.setSize(width, height);
                tabs.doLayout();
                assertEquals(width == 60, tabs.getPreferredSize().height > height, "width " + width);
            }
        });
    }

    @Test
    void theStripIsLaidOutAgainWhenItsBarComesAndGoes() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        JFrame[] frame = {null}; RecordTabs[] tabs = {null};
        SwingUtilities.invokeAndWait(() -> {
            tabs[0] = tabs(new ArrayList<>());
            tabs[0].setTabs(java.util.stream.IntStream.range(0, 6).mapToObj(n -> new RecordTabs.Tab("Record " + n, null, null)).toList());
            frame[0] = new JFrame(); JPanel page = new JPanel(new BorderLayout()); page.add(tabs[0], BorderLayout.NORTH);
            frame[0].setContentPane(page); frame[0].setSize(900, 300); frame[0].setVisible(true);
        });
        try {
            int[] heights = new int[4];
            for (int i = 0; i < 4; i++) {
                int step = i;
                SwingUtilities.invokeAndWait(() -> {
                    if (step == 1) frame[0].setSize(200, 300);
                    if (step == 2) frame[0].setSize(900, 300);
                    if (step == 3) tabs[0].setTabs(java.util.stream.IntStream.range(0, 40).mapToObj(n -> new RecordTabs.Tab("Record " + n, null, null)).toList());
                });
                Thread.sleep(300);
                SwingUtilities.invokeAndWait(() -> { assertEquals(tabs[0].getPreferredSize().height, tabs[0].getHeight(), "step " + step); heights[step] = tabs[0].getHeight(); });
            }
            assertTrue(heights[1] > heights[0] && heights[2] == heights[0] && heights[3] == heights[1], Arrays.toString(heights));
        } finally { SwingUtilities.invokeAndWait(frame[0]::dispose); }
    }

    @Test
    void userActionsGoToCallbacksAndSelectionStaysWithTheOwner() throws Exception {
        List<String> events = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> {
            RecordTabs tabs = tabs(events);
            tabs.select(1);
            assertEquals(-1, tabs.selectedIndex(), "the owner decides whether the selection changes");
            tabs.setSelectedIndex(1);
            assertEquals(1, tabs.selectedIndex());
            tabs.select(7);
            tabs.create();
            tabs.reorder(0, 2);
            tabs.reorder(2, 3);
            tabs.reorder(1, 1);
        });
        assertEquals(List.of("select 1", "add", "move 0 2"), events);
    }

    @Test
    void deleteAndClearAllAskFirst() throws Exception {
        List<String> events = new ArrayList<>();
        List<String> asked = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> {
            RecordTabs tabs = tabs(events);
            tabs.confirm = message -> { asked.add(message); return asked.size() > 1; };
            tabs.delete(0);
            tabs.delete(2);
            tabs.clearAll();
        });
        assertEquals(List.of("delete 2", "clear"), events);
        assertEquals("Delete profile \"A\"?", asked.get(0));
        assertTrue(asked.get(2).startsWith("Delete all 3 profiles?"), asked.get(2));
    }

    @Test
    void inlineRenameCommitsThroughTheCallback() throws Exception {
        List<String> events = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> {
            RecordTabs tabs = tabs(events);
            InlineEditor editor = tabs.startRename(1);
            editor.field().setText(" Renamed ");
            editor.commit();
            tabs.startRename(0).cancel();
        });
        assertEquals(List.of("rename 1 Renamed"), events);
    }

    @Test
    void menuOffersTheRecordActionsAndMovesWithinBounds() throws Exception {
        List<String> events = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> {
            RecordTabs tabs = tabs(events);
            tabs.confirm = message -> true;
            JPopupMenu menu = tabs.menu(0);
            List<JMenuItem> items = Arrays.stream(menu.getComponents()).filter(JMenuItem.class::isInstance)
                    .map(JMenuItem.class::cast).toList();
            assertEquals(List.of("New profile", "Duplicate", "Rename", "Move left", "Move right", "Delete…", "Clear all…"),
                    items.stream().map(JMenuItem::getText).toList());
            assertFalse(items.get(3).isEnabled(), "first tab cannot move left");
            for (int i : List.of(0, 1, 4, 5)) items.get(i).doClick();
        });
        assertEquals(List.of("add", "duplicate 0", "move 0 1", "delete 0"), events);
    }

    /** Presses {@code stroke} on the strip, as it reaches it while it has the focus. */
    private static void press(RecordTabs tabs, String stroke) {
        Object name = tabs.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke(stroke));
        assertNotNull(name, stroke);
        tabs.getActionMap().get(name).actionPerformed(new ActionEvent(tabs, ActionEvent.ACTION_PERFORMED, stroke));
    }

    @Test
    void keysOpenMoveRenameAndDeleteTheOpenTab() throws Exception {
        List<String> events = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> {
            RecordTabs tabs = tabs(events).onSelect(i -> events.add("select " + i));
            tabs.confirm = message -> true;
            press(tabs, "DELETE"); // nothing open: nothing happens
            press(tabs, "F2");
            press(tabs, "alt RIGHT");
            press(tabs, "RIGHT");
            tabs.setSelectedIndex(2);
            press(tabs, "RIGHT"); // round the end, as the flow tabs
            press(tabs, "LEFT");
            press(tabs, "HOME");
            press(tabs, "END");
            press(tabs, "alt RIGHT"); // already last
            press(tabs, "alt LEFT");
            press(tabs, "alt UP"); // the key of every list
            press(tabs, "DELETE");
            press(tabs, "F2");
            assertNotNull(find(tabs, "inlineEditor"));
        });
        assertEquals(List.of("select 0", "select 0", "select 1", "select 0", "select 2", "move 2 1", "move 2 1", "delete 2"), events);
    }

    private static Component find(Container root, String name) {
        for (Component child : root.getComponents()) {
            if (name.equals(child.getName())) return child;
            Component found = child instanceof Container nested ? find(nested, name) : null;
            if (found != null) return found;
        }
        return null;
    }

    @Test
    void theStripIsOneTabStopAndHasTheFocusAgainAfterARename() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        JTextField before = new JTextField("before"), after = new JTextField("after");
        RecordTabs[] strip = new RecordTabs[1];
        JFrame[] frame = new JFrame[1];
        try {
            SwingUtilities.invokeAndWait(() -> {
                strip[0] = tabs(new ArrayList<>());
                strip[0].setSelectedIndex(1);
                frame[0] = new JFrame();
                frame[0].add(before, BorderLayout.NORTH);
                frame[0].add(strip[0], BorderLayout.CENTER);
                frame[0].add(after, BorderLayout.SOUTH);
                frame[0].pack();
                frame[0].setVisible(true);
                before.requestFocus();
            });
            waitFor(before);
            SwingUtilities.invokeAndWait(before::transferFocus);
            waitFor(strip[0]);
            SwingUtilities.invokeAndWait(() -> press(strip[0], "F2"));
            JTextField editor = (JTextField) find(strip[0], "inlineEditor");
            waitFor(editor);
            SwingUtilities.invokeAndWait(editor::postActionEvent);
            waitFor(strip[0]);
            SwingUtilities.invokeAndWait(strip[0]::transferFocus);
            waitFor(after);
            SwingUtilities.invokeAndWait(() -> {
                strip[0].setTabs(List.of());
                before.requestFocus();
            });
            waitFor(before);
            SwingUtilities.invokeAndWait(before::transferFocus);
            waitFor(after); // an empty strip is no stop
        } finally {
            SwingUtilities.invokeAndWait(() -> { if (frame[0] != null) frame[0].dispose(); });
        }
    }

    private static void waitFor(Component wanted) throws Exception {
        Component owner = null;
        for (int i = 0; i < 100 && owner != wanted; i++) {
            Thread.sleep(20);
            owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        }
        assertSame(wanted, owner);
    }

    @Test
    void setTabsRebuildsOnlyWhenChanged() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RecordTabs tabs = tabs(new ArrayList<>());
            tabs.setSelectedIndex(2);
            tabs.setTabs(List.of(new RecordTabs.Tab("A", null, null)));
            assertEquals(-1, tabs.selectedIndex(), "selection past the end is dropped");
            assertEquals(1, tabs.tabs().size());
        });
    }
}
