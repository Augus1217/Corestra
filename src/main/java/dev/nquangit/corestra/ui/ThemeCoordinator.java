package dev.nquangit.corestra.ui;

import burp.api.montoya.MontoyaApi;

import dev.nquangit.corestra.ui.component.RecordStrip;
import javax.swing.AbstractAction;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListCellRenderer;
import javax.swing.UIDefaults;
import javax.swing.UIManager;
import javax.swing.plaf.UIResource;
import javax.swing.plaf.basic.BasicArrowButton;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.event.ActionEvent;
import java.awt.event.ContainerAdapter;
import java.awt.event.ContainerEvent;
import java.beans.PropertyChangeEvent;
import java.util.Collections;
import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

/**
 * Provides helper methods for applying the active Burp theme to Swing components.
 *
 * <p>Call {@link #applyTheme(Component, MontoyaApi)} on root panels and key child panels
 * to keep the extension UI visually aligned with Burp Suite's current look and feel.
 * Do not hardcode colors or fonts; instead obtain them from
 * {@link #currentFont(MontoyaApi)} or from {@code UIManager} defaults.</p>
 */
public final class ThemeCoordinator {

    private ThemeCoordinator() {
        // Utility class — not instantiable.
    }

    /**
     * Applies the active Burp theme to the supplied component and all of its descendants.
     *
     * <p>This delegates to {@code api.userInterface().applyThemeToComponent(component)},
     * which recursively applies Burp's current look-and-feel colours and fonts.</p>
     *
     * @param component the root Swing component to theme
     * @param api       the Montoya API instance for the running extension
     * @throws NullPointerException if either argument is {@code null}
     */
    public static void applyTheme(Component component, MontoyaApi api) {
        Objects.requireNonNull(component, "component");
        Objects.requireNonNull(api, "api");
        keepCorestraUi(component);
        api.userInterface().applyThemeToComponent(component);
    }

    /**
     * Loads every UI class of the current look and feel with that look and feel's own class loader. Swing loads the UI of a
     * Corestra subclass (such as the form dialogs' option pane) with the extension's class loader, which cannot see Burp's look
     * and feel: unless Burp had already shown such a component, it stayed without a UI and the dialog opened empty.
     * Swing keeps loaded classes for the whole session, theme changes included. Call before the first component is built.
     */
    public static void loadUiClasses() {
        UIDefaults defaults = UIManager.getDefaults();
        ClassLoader loader = UIManager.getLookAndFeel().getClass().getClassLoader();
        for (Object key : Collections.list(UIManager.getLookAndFeelDefaults().keys())) {
            if (key instanceof String id && id.endsWith("UI") && defaults.get(id) instanceof String) defaults.getUIClass(id, loader);
        }
    }

    private static final String GUARDED = "corestra.themeGuard";
    private static final String GUARDED_CHILDREN = "corestra.themeGuardChildren";

    /**
     * Burp's theming (Burp 2025, {@code burp.zzzzZun_Customizer}) walks the tree now and on every theme change and,
     * besides colours, overwrites things Corestra relies on: list/combo renderers ({@code new burp.Zvh1()}), JList, record strip, button, check box and
     * JComboBox focusability (false: Tab, arrows, Enter, Delete, Ctrl+C stop working), JTextArea fonts (monospace lost) and JTable
     * row heights. Each component below {@code root}, and any added later, gets a guard that undoes such a change when
     * Burp's own code made it and the old value was Corestra's. Everything else Burp themes is kept.
     * Text set to a colour of {@link dev.nquangit.corestra.ui.component.UiPalette.Tone} follows a change of theme, and a font of its own a change of Burp's font size.
     */
    static void keepCorestraUi(Component root) {
        if (root instanceof JComponent component && component.getClientProperty(GUARDED) == null) {
            component.putClientProperty(GUARDED, Boolean.TRUE);
            followFontSize(component);
            if (component instanceof javax.swing.JLabel || component instanceof javax.swing.text.JTextComponent || component instanceof AbstractButton) {
                component.addPropertyChangeListener("UI", event -> {
                    java.awt.Color now = dev.nquangit.corestra.ui.component.UiPalette.Tone.inThisTheme(component.getForeground());
                    if (now != null) component.setForeground(now);
                });
            }
            if (component instanceof JList<?> list) {
                @SuppressWarnings("unchecked") JList<Object> l = (JList<Object>) list;
                undoBurp(l, "cellRenderer", (old, now) -> !(old instanceof UIResource),
                        old -> l.setCellRenderer((ListCellRenderer<Object>) old));
                undoBurp(l, "focusable", (old, now) -> Boolean.TRUE.equals(old), old -> l.setFocusable(true));
            } else if (component instanceof JComboBox<?> combo) {
                @SuppressWarnings("unchecked") JComboBox<Object> c = (JComboBox<Object>) combo;
                undoBurp(c, "renderer", (old, now) -> !(old instanceof UIResource),
                        old -> c.setRenderer((ListCellRenderer<Object>) old));
                undoBurp(c, "focusable", (old, now) -> Boolean.TRUE.equals(old), old -> c.setFocusable(true));
            } else if (component instanceof javax.swing.JTabbedPane tabs) {
                // Only the record strips: they mark the focused tab themselves, around any other Burp's look draws a line round the whole page.
                undoBurp(tabs, "focusable", (old, now) -> Boolean.TRUE.equals(old) && tabs.getClientProperty(RecordStrip.STYLED) != null, old -> tabs.setFocusable(true));
            } else if (component instanceof AbstractButton button && !(button instanceof BasicArrowButton) && !insideBurpPart(button)) {
                // Tab reaches buttons, switches and check boxes. A click leaves the focus where the user types, except in a segmented control (arrows follow).
                undoBurp(button, "focusable", (old, now) -> Boolean.TRUE.equals(old), old -> button.setFocusable(true));
                if (!(button.getParent() instanceof dev.nquangit.corestra.ui.component.SegmentedControl)) button.setRequestFocusEnabled(false);
            } else if (component instanceof JTable table) {
                dev.nquangit.corestra.ui.component.SwitchCells.install(table);
                tabLeaves(table, "selectNextColumnCell", JTable::transferFocus);
                tabLeaves(table, "selectPreviousColumnCell", JTable::transferFocusBackward);
                undoBurp(table, "rowHeight", (old, now) -> old instanceof Integer o && now instanceof Integer n && o > n,
                        old -> table.setRowHeight((Integer) old));
            } else if (component instanceof JTextArea area) {
                undoBurp(area, "font", (old, now) -> old instanceof Font && !(old instanceof UIResource),
                        old -> area.setFont((Font) old));
            }
        }
        if (root instanceof Container container) {
            if (root instanceof JComponent component && component.getClientProperty(GUARDED_CHILDREN) == null) {
                component.putClientProperty(GUARDED_CHILDREN, Boolean.TRUE);
                container.addContainerListener(new ContainerAdapter() {
                    @Override
                    public void componentAdded(ContainerEvent event) {
                        keepCorestraUi(event.getChild());
                    }
                });
            }
            for (Component child : container.getComponents()) keepCorestraUi(child);
            if (root instanceof JTable table && table.getTableHeader() != null) keepCorestraUi(table.getTableHeader());
        }
    }

    private static final String FONT_SIZE = "corestra.fontSize";

    /**
     * The look and feel replaces only its own fonts: one that was derived (bold, a point smaller, monospaced) and a size worked out
     * from the text would stay as they were. A change of font size alone reaches Corestra only as a new font of the panels:
     * the first one to get it brings everything below it up to date.
     */
    private static void followFontSize(JComponent component) {
        component.putClientProperty(FONT_SIZE, fontSize());
        component.addPropertyChangeListener("font", event -> {
            if (restoring || component.getComponentCount() == 0 || component.getClientProperty(FONT_SIZE).equals(fontSize()) || insideBurpPart(component)) return;
            restoring = true; // Burp is on the stack, but these fonts are Corestra's
            try {
                resize(component, fontSize());
            } finally {
                restoring = false;
            }
        });
    }

    private static void resize(Component component, float now) {
        if (component.getClass().getName().startsWith("burp.")) return;
        if (component instanceof JComponent c && c.getClientProperty(FONT_SIZE) instanceof Float before && before != now) {
            c.putClientProperty(FONT_SIZE, now);
            Font font = c.getFont();
            if (c.isFontSet() && !(font instanceof UIResource)) c.setFont(font.deriveFont(font.getSize2D() + now - before));
            float ratio = Math.max(now / before, (now - 1) / (before - 1)); // secondary text is a point smaller: rather a pixel too wide than cut
            boolean part = !(c instanceof JPanel || c instanceof JScrollPane || c instanceof JSplitPane || c instanceof JLayeredPane); // their sizes are the layout's
            if (part && c.isPreferredSizeSet()) c.setPreferredSize(scaled(c.getPreferredSize(), ratio));
            if (part && c.isMinimumSizeSet()) c.setMinimumSize(scaled(c.getMinimumSize(), ratio));
            if (c.isMaximumSizeSet() && (part || c.getMaximumSize().width >= Short.MAX_VALUE)) c.setMaximumSize(scaled(c.getMaximumSize(), ratio));
        }
        if (component instanceof Container container) for (Component child : container.getComponents()) resize(child, now);
        if (component instanceof JTable table && table.getTableHeader() != null) resize(table.getTableHeader(), now); // in the tree only while on screen
    }

    private static Dimension scaled(Dimension size, float ratio) {
        return new Dimension(size.width >= Short.MAX_VALUE ? size.width : (int) Math.ceil(size.width * ratio),
                size.height >= Short.MAX_VALUE ? size.height : (int) Math.ceil(size.height * ratio));
    }

    private static float fontSize() {
        Font font = UIManager.getFont("Label.font");
        return font == null ? 12 : font.getSize2D();
    }

    /** A table is one Tab stop, the arrows move inside; Swing's Tab goes round the cells and never leaves. While a cell is edited it still goes to the next one. */
    private static void tabLeaves(JTable table, String action, Consumer<JTable> leave) {
        table.getActionMap().put(action, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                if (table.isEditing()) table.getActionMap().getParent().get(action).actionPerformed(event);
                else leave.accept(table);
            }
        });
    }

    /** Burp's own message editors stay as Burp wants them. Above Corestra's own components everything is Burp's: the search ends there. */
    private static boolean insideBurpPart(Component component) {
        for (Component c = component; c != null; c = c.getParent()) {
            if (c.getClass().getName().startsWith("burp.")) return true;
            if (c.getClass().getName().startsWith("dev.nquangit.corestra.")) return false;
        }
        return false;
    }

    private static void undoBurp(JComponent component, String property, BiPredicate<Object, Object> wasCorestras,
            Consumer<Object> restore) {
        component.addPropertyChangeListener(property, (PropertyChangeEvent event) -> {
            Object old = event.getOldValue();
            if (restoring || old == null || !wasCorestras.test(old, event.getNewValue()) || !calledByBurp()) return;
            restoring = true; // the restore fires this listener again with Burp still on the stack
            try {
                restore.accept(old);
            } finally {
                restoring = false;
            }
        });
    }

    /** Swing work runs on one thread (the EDT); a plain flag is enough. */
    private static boolean restoring;

    /** True when the code that called the Swing setter is Burp's (package {@code burp}), not Corestra's or the JDK's. */
    static boolean calledByBurp() {
        return StackWalker.getInstance().walk(frames -> frames
                .map(StackWalker.StackFrame::getClassName)
                .filter(name -> !name.startsWith(ThemeCoordinator.class.getName()) && !name.startsWith("java.")
                        && !name.startsWith("javax.") && !name.startsWith("sun.") && !name.startsWith("jdk."))
                .findFirst()
                .map(name -> name.startsWith("burp."))
                .orElse(false));
    }

    /**
     * Returns the font currently in use by the Burp Suite user interface.
     *
     * <p>Use this font when constructing labels or text components that must match
     * the Burp display font rather than the platform default.</p>
     *
     * @param api the Montoya API instance for the running extension
     * @return the current Burp display font
     * @throws NullPointerException if {@code api} is {@code null}
     */
    public static Font currentFont(MontoyaApi api) {
        Objects.requireNonNull(api, "api");
        return api.userInterface().currentDisplayFont();
    }
}
