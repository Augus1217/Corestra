package dev.nquangit.corestra.ui;

import burp.FakeBurpTheme;
import org.junit.jupiter.api.Test;

import javax.swing.DefaultListCellRenderer;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListCellRenderer;
import javax.swing.UIDefaults;
import javax.swing.UIManager;
import java.awt.Font;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThemeCoordinatorTest {

    @Test
    void corestraSubclassesGetTheirUiThoughTheExtensionCannotLoadBurpsLookAndFeel() {
        UIDefaults defaults = UIManager.getDefaults();
        ClassLoader extension = new ClassLoader(null) { // like Burp's extension loader: no look and feel classes in it
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                throw new ClassNotFoundException(name);
            }

            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return findClass(name);
            }
        };
        String uiClass = defaults.getString("OptionPaneUI");
        defaults.put(uiClass, null); // as before the first option pane of the session
        assertNull(defaults.getUIClass("OptionPaneUI", extension));

        ThemeCoordinator.loadUiClasses();

        assertNotNull(defaults.getUIClass("OptionPaneUI", extension));
        assertNotNull(defaults.getUIClass("ToolTipUI", extension));
    }

    @Test
    void mutedAndStatusTextFollowsAChangeOfTheme() {
        Object before = UIManager.get("Panel.background");
        try {
            UIManager.put("Panel.background", new java.awt.Color(0x26282B));
            javax.swing.JLabel hint = new javax.swing.JLabel("hint"), own = new javax.swing.JLabel("own");
            hint.setForeground(dev.nquangit.corestra.ui.component.UiPalette.muted());
            own.setForeground(java.awt.Color.MAGENTA);
            JPanel root = new JPanel();
            root.add(hint);
            root.add(own);
            ThemeCoordinator.keepCorestraUi(root);

            UIManager.put("Panel.background", java.awt.Color.WHITE);
            for (javax.swing.JLabel label : new javax.swing.JLabel[]{hint, own}) label.setUI(new javax.swing.plaf.basic.BasicLabelUI()); // FlatLaf hands out new ones on a change of theme

            assertEquals(new java.awt.Color(0x5F5F5F), hint.getForeground());
            assertEquals(java.awt.Color.MAGENTA, own.getForeground());
        } finally {
            UIManager.put("Panel.background", before);
        }
    }

    @Test
    void everyFontFollowsAChangeOfBurpsFontSize() {
        Object before = UIManager.get("Label.font");
        try {
            UIManager.put("Label.font", new javax.swing.plaf.FontUIResource(Font.DIALOG, Font.PLAIN, 13));
            javax.swing.JLabel small = new javax.swing.JLabel("small"), title = new dev.nquangit.corestra.ui.component.BoldLabel("title"), burps = new javax.swing.JLabel("burp");
            small.setFont(small.getFont().deriveFont(12f));
            burps.setFont(burps.getFont().deriveFont(12f));
            var pill = new dev.nquangit.corestra.ui.component.StatusPill("expired", dev.nquangit.corestra.ui.component.UiPalette.Tone.BAD);
            JTextArea code = new JTextArea();
            code.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
            FakeBurpTheme.Part editor = new FakeBurpTheme.Part();
            editor.add(burps);
            javax.swing.JButton run = new javax.swing.JButton("Run flow");
            run.setPreferredSize(new java.awt.Dimension(80, 26));
            JTable table = new JTable(); // hidden: its header is not in the tree
            table.getTableHeader().setFont(new Font(Font.DIALOG, Font.PLAIN, 13));
            JPanel line = new JPanel(), column = new JPanel();
            line.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, 26));
            column.setMinimumSize(new java.awt.Dimension(340, 80));
            JPanel root = new JPanel() { }; // a class of Corestra's
            for (java.awt.Component c : new java.awt.Component[]{small, title, pill, code, editor, run, line, column, table}) root.add(c);
            inBurp(root);
            ThemeCoordinator.keepCorestraUi(root);
            root.setFont(UIManager.getFont("Label.font"));
            int narrow = pill.getPreferredSize().width;

            for (int size : new int[]{20, 13, 20}) {
                var font = new javax.swing.plaf.FontUIResource(Font.DIALOG, Font.PLAIN, size);
                UIManager.put("Label.font", font);
                FakeBurpTheme.font(root, font); // all that happens: the look and feel and its delegates stay
                FakeBurpTheme.apply(root);

                assertEquals(List.of(size - 1, size, size), List.of(small.getFont().getSize(), title.getFont().getSize(), code.getFont().getSize()));
                assertEquals(Font.MONOSPACED, code.getFont().getFamily());
                assertEquals(size == 13, run.getPreferredSize().width < 90, "room worked out from the text");
                assertEquals(size == 13, line.getMaximumSize().height < 30);
                assertEquals(size, table.getTableHeader().getFont().getSize());
                assertEquals(new java.awt.Dimension(340, 80), column.getMinimumSize(), "the layout's own");
                assertEquals(12, burps.getFont().getSize(), "parts of Burp's own editors are Burp's to size");
                assertEquals(size == 13, pill.getPreferredSize().width == narrow);
            }
        } finally {
            UIManager.put("Label.font", before);
        }
    }

    @Test
    void burpThemingKeepsWhatCorestraSet() {
        JList<String> custom = new JList<>();
        ListCellRenderer<Object> own = new DefaultListCellRenderer();
        custom.setCellRenderer(own);
        JList<String> plain = new JList<>();
        JComboBox<String> combo = new JComboBox<>();
        DefaultListCellRenderer ownCombo = new DefaultListCellRenderer();
        combo.setRenderer(ownCombo);
        JTable table = new JTable();
        table.setRowHeight(28);
        JTextArea log = new JTextArea();
        Font mono = new Font(Font.MONOSPACED, Font.PLAIN, 13);
        log.setFont(mono);
        JTextArea defaultArea = new JTextArea();
        JPanel root = new JPanel();
        root.add(new JScrollPane(custom));
        root.add(plain);
        root.add(combo);
        root.add(table);
        root.add(log);
        root.add(defaultArea);
        javax.swing.JTabbedPane tabs = new javax.swing.JTabbedPane();
        tabs.putClientProperty(dev.nquangit.corestra.ui.component.RecordStrip.STYLED, Boolean.TRUE);
        root.add(tabs);
        var segments = new dev.nquangit.corestra.ui.component.SegmentedControl<String>().addSegment("a", "A", null).addSegment("b", "B", null);
        root.add(segments);

        ThemeCoordinator.keepCorestraUi(root);
        ThemeCoordinator.keepCorestraUi(root); // guards install once
        FakeBurpTheme.apply(root);

        assertSame(own, custom.getCellRenderer());
        assertTrue(custom.isFocusable(), "keyboard row actions need a focusable list");
        assertTrue(plain.isFocusable());
        assertInstanceOf(FakeBurpTheme.Renderer.class, plain.getCellRenderer()); // default renderer: Burp's look wins
        assertSame(ownCombo, combo.getRenderer());
        assertTrue(combo.isFocusable(), "Tab and the arrow keys need a focusable combo");
        assertTrue(tabs.isFocusable(), "and a focusable record strip");
        for (java.awt.Component segment : segments.getComponents()) assertTrue(segment.isFocusable(), "and focusable segments");
        assertEquals(28, table.getRowHeight());
        assertSame(mono, log.getFont());
        assertEquals(Font.DIALOG, defaultArea.getFont().getFamily());
    }

    @Test
    void tabReachesButtonsAndSwitchesButAClickLeavesTheFocusWhereTheUserTypes() {
        JPanel root = new JPanel();
        List<javax.swing.AbstractButton> own = List.of(new javax.swing.JButton("Run"), new javax.swing.JToggleButton("GET"), new javax.swing.JCheckBox("Keep"),
                new javax.swing.JRadioButton("One"), new dev.nquangit.corestra.ui.component.SwitchBox("Enabled"));
        own.forEach(root::add);
        javax.swing.JButton close = new javax.swing.JButton("x");
        close.setFocusable(false);
        root.add(close);
        FakeBurpTheme.Part editor = new FakeBurpTheme.Part();
        javax.swing.JButton burps = new javax.swing.JButton("Burp's own");
        editor.add(burps);
        root.add(editor);
        ThemeCoordinator.keepCorestraUi(root);

        FakeBurpTheme.apply(root);
        FakeBurpTheme.apply(root); // every change of theme

        for (var button : own) {
            assertTrue(button.isFocusable(), button.getText());
            assertFalse(button.isRequestFocusEnabled(), button.getText() + " must not take the caret on a click");
        }
        assertFalse(close.isFocusable(), "unfocusable by Corestra's choice stays so");
        assertFalse(burps.isFocusable(), "Burp's own editor buttons stay as Burp wants them");
        assertTrue(burps.isRequestFocusEnabled());
    }

    /** As on screen: everything around Corestra's tab is Burp's. */
    private static void inBurp(JPanel root) {
        new FakeBurpTheme.Part().add(root);
    }

    @Test
    void tabReachesAButtonAddedWhileCorestraIsOnScreen() {
        JPanel root = new JPanel() { };
        inBurp(root);
        ThemeCoordinator.keepCorestraUi(root);
        javax.swing.JButton late = new javax.swing.JButton("Late");
        root.add(late);

        FakeBurpTheme.apply(root);

        assertTrue(late.isFocusable());
    }

    @Test
    void tabLeavesATableUnlessACellIsBeingEdited() {
        int[] left = new int[2];
        JTable table = new JTable(2, 2) {
            @Override public void transferFocus() { left[0]++; }
            @Override public void transferFocusBackward() { left[1]++; }
        };
        ThemeCoordinator.keepCorestraUi(table);
        table.changeSelection(0, 0, false, false);
        press(table, "TAB");
        press(table, "shift TAB");
        assertEquals(List.of(1, 1, 0), List.of(left[0], left[1], table.getSelectedColumn()));

        table.editCellAt(0, 0);
        press(table, "TAB");
        assertEquals(List.of(1, 1), List.of(left[0], table.getSelectedColumn()), "editing: on to the next cell");
    }

    private static void press(JTable table, String key) {
        Object name = table.getInputMap(JTable.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(javax.swing.KeyStroke.getKeyStroke(key));
        table.getActionMap().get(name).actionPerformed(new java.awt.event.ActionEvent(table, 0, String.valueOf(name)));
    }

    @Test
    void corestraMayStillChangeItsOwnComponents() {
        JList<String> list = new JList<>();
        JComboBox<String> combo = new JComboBox<>();
        JTable table = new JTable();
        table.setRowHeight(28);
        JPanel root = new JPanel();
        root.add(list);
        root.add(combo);
        root.add(table);
        ThemeCoordinator.keepCorestraUi(root);

        ListCellRenderer<Object> replaced = new DefaultListCellRenderer();
        list.setCellRenderer(replaced);
        list.setFocusable(false);
        combo.setFocusable(false);
        table.setRowHeight(18);

        assertSame(replaced, list.getCellRenderer());
        assertFalse(list.isFocusable());
        assertFalse(combo.isFocusable());

        FakeBurpTheme.apply(root);

        assertFalse(combo.isFocusable(), "unfocusable by Corestra's choice stays so after theming");
        assertEquals(18, table.getRowHeight());
    }

    @Test
    void componentsAddedAfterThemingAreGuardedForTheNextThemeChange() {
        JPanel root = new JPanel();
        ThemeCoordinator.keepCorestraUi(root);
        JPanel later = new JPanel();
        JList<String> list = new JList<>();
        ListCellRenderer<Object> own = new DefaultListCellRenderer();
        list.setCellRenderer(own);
        later.add(list);
        root.add(later);

        FakeBurpTheme.apply(root);

        assertSame(own, list.getCellRenderer());
        assertTrue(list.isFocusable());
    }
}
