package dev.nquangit.corestra.ui.component;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.event.HierarchyEvent;
import java.beans.PropertyChangeListener;

/**
 * Re-styles components that bake theme colours or font sizes when they are built (step rows, cards, borders): after each
 * look-and-feel change (Burp's light/dark switch) and each new font size {@code action} runs later on the EDT, once Burp has finished
 * re-theming. The listener is registered only while the component is displayable, so closed panels are not kept.
 */
public final class ThemeChanges {
    private ThemeChanges() {
    }

    /** Sets {@code component}'s foreground from {@code color} now and again after each theme change. */
    public static void foreground(JComponent component, java.util.function.Supplier<java.awt.Color> color) {
        component.setForeground(color.get());
        onChange(component, () -> component.setForeground(color.get()));
    }

    /** What a component is built for: equal until the theme or the font size changes. */
    public static Object look() {
        return java.util.Arrays.asList(UIManager.getLookAndFeel(), UIManager.getFont("Label.font"));
    }

    public static void onChange(JComponent component, Runnable restyle) {
        Object[] seen = {look()};
        Runnable action = () -> {
            seen[0] = look();
            restyle.run();
        };
        // A new font size comes without a new look and feel.
        component.addPropertyChangeListener("font", event -> SwingUtilities.invokeLater(() -> {
            if (!look().equals(seen[0])) action.run();
        }));
        PropertyChangeListener listener = event -> {
            if ("lookAndFeel".equals(event.getPropertyName())) SwingUtilities.invokeLater(action);
        };
        component.addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.DISPLAYABILITY_CHANGED) == 0) return;
            UIManager.removePropertyChangeListener(listener);
            if (component.isDisplayable()) UIManager.addPropertyChangeListener(listener);
        });
        if (component.isDisplayable()) UIManager.addPropertyChangeListener(listener);
    }
}
