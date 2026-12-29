package dev.nquangit.corestra.ui.component;

import dev.nquangit.corestra.actions.HotkeyAction;

import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JTabbedPane;
import javax.swing.KeyStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.util.Map;

/**
 * The one look of a strip of open records (flow tabs, {@link RecordTabs}): cards on a sunken tray. The open card has the
 * colour of the page below it and the orange line on top, so the strip is never mistaken for the plain underlined tabs above it.
 */
public final class RecordStrip {
    /** Client property of a tabbed pane with this look: {@link UiPolish} leaves its tab height and separators alone. */
    public static final String STYLED = "corestra.recordStrip";
    /** Space above the cards. */
    static final int TOP = 4;
    /** Space above and below the text of a card. */
    public static final int PAD = 6;

    private RecordStrip() {
    }

    /** What the keys of a strip do with its open record. */
    public interface Keys {
        /** Home, End. */
        void openEnd(boolean last);
        /** F2. */
        void rename();
        /** Delete: asks as the menu does. */
        void delete();
        /** Alt+Left, Alt+Right and the list keys "Move up" and "Move down": one place to the left (-1) or right (1). */
        void move(int by);
        /** Shift+F10 and the menu key. */
        void menu();
    }

    /** The keys every strip answers to while it has the focus; Left and Right are the strip's own. */
    public static void bindKeys(JComponent strip, Keys keys) {
        key(strip, "HOME", () -> keys.openEnd(false));
        key(strip, "END", () -> keys.openEnd(true));
        key(strip, "F2", keys::rename);
        key(strip, "DELETE", keys::delete);
        key(strip, "alt LEFT", () -> keys.move(-1));
        key(strip, "alt RIGHT", () -> keys.move(1));
        key(strip, "shift F10", keys::menu);
        key(strip, "CONTEXT_MENU", keys::menu);
        HotkeyBinder.bind(strip, JComponent.WHEN_FOCUSED, HotkeyAction.MOVE_UP, "corestra.strip.alt LEFT");
        HotkeyBinder.bind(strip, JComponent.WHEN_FOCUSED, HotkeyAction.MOVE_DOWN, "corestra.strip.alt RIGHT");
    }

    static void key(JComponent strip, String stroke, Runnable action) {
        strip.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(stroke), "corestra.strip." + stroke);
        strip.getActionMap().put("corestra.strip." + stroke, new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent event) { action.run(); }
        });
    }

    /** What the cards lie on: the panel colour, a step darker (light theme) or lighter (dark theme). */
    public static Color tray() {
        return UiPalette.shade(UiPalette.panel(), UiTheme.isDark() ? 0.13f : 0.075f);
    }

    /** Text of a card. */
    public static Color text(boolean open) {
        return open ? UiPalette.text() : UiPalette.shade(UiPalette.muted(), 0.35f); // muted text is too faint on the tray
    }

    /** Gives {@code tabs} the tray and hands the painting of each card to its tab component; again after a theme change. */
    public static void style(JTabbedPane tabs) {
        tabs.putClientProperty(STYLED, Boolean.TRUE);
        tabs.setOpaque(true);
        tabs.putClientProperty("FlatLaf.style", Map.ofEntries(
                Map.entry("tabType", "underlined"), Map.entry("tabSelectionHeight", 0), Map.entry("contentSeparatorHeight", 0),
                Map.entry("tabInsets", new Insets(0, 0, 0, 0)), Map.entry("tabAreaInsets", new Insets(TOP, 8, 0, 8)),
                Map.entry("tabHeight", 28), Map.entry("showTabSeparators", false),
                Map.entry("hoverColor", UiPalette.shade(tray(), 0.06f)), Map.entry("selectedBackground", tray()), Map.entry("focusColor", tray())));
    }

    /** Paints the card behind one tab's name; {@code group} = colour of the group the record is in, or null. */
    public static void paintCard(Graphics2D graphics, int w, int h, boolean open, boolean focused, Color group) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.clipRect(0, 0, w, h);
        if (open) {
            g.setColor(UiPalette.panel());
            g.fillRoundRect(0, 0, w - 1, h + 12, 10, 10);
            g.setColor(UiPalette.line());
            g.drawRoundRect(0, 0, w - 1, h + 12, 10, 10);
            g.setColor(UiPalette.accent());
            g.fillRoundRect(0, 0, w, 3, 3, 3);
        } else {
            g.setColor(UiPalette.line());
            g.drawLine(w - 1, 7, w - 1, h - 8);
        }
        if (group != null) {
            g.setColor(group);
            g.fillRect(open ? 1 : 0, h - 2, w - (open ? 2 : 0), 2);
        }
        if (focused) FocusRing.paint(g, 2, 4, w - 5, h - 6, 6);
        g.dispose();
    }
}
