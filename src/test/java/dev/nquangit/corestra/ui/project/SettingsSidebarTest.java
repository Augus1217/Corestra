package dev.nquangit.corestra.ui.project;

import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SettingsSidebarTest {
    @Test
    void searchMatchesPageLabelsAndKeepsAVisiblePageSelected() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            SettingsSidebar sidebar = new SettingsSidebar();
            sidebar.addPage("This project", "Details", "", panel(new JLabel("Owner:")), true);
            sidebar.addPage("This project", "Danger Zone", "", panel(new JButton("Clean Burp Project Data")), false);
            sidebar.addPage("Extension", "Hotkeys", "", panel(new JLabel("Copy rules")), true);
            assertEquals("Details", sidebar.selectedPage());
            assertEquals(List.of("Details", "Danger Zone", "Hotkeys"), sidebar.visiblePages());

            sidebar.filter("burp clean");
            assertEquals(List.of("Danger Zone"), sidebar.visiblePages());
            assertEquals("Danger Zone", sidebar.selectedPage());

            sidebar.filter("COPY");
            assertEquals(List.of("Hotkeys"), sidebar.visiblePages());
            sidebar.filter("nothing matches");
            assertEquals(List.of(), sidebar.visiblePages());
            assertEquals("Hotkeys", sidebar.selectedPage());
            sidebar.filter("");
            assertEquals(3, sidebar.visiblePages().size());
        });
    }

    @Test
    void theArrowKeysCrossTheGroupHeadings() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            SettingsSidebar sidebar = new SettingsSidebar();
            sidebar.addPage("This project", "Danger Zone", "", panel(new JLabel("a")), true);
            sidebar.addPage("Extension", "General", "", panel(new JLabel("b")), true);
            javax.swing.JList<?> list = list(sidebar);
            press(list, "selectNextRow");
            assertEquals("General", sidebar.selectedPage());
            press(list, "selectPreviousRow");
            assertEquals("Danger Zone", sidebar.selectedPage());
            press(list, "selectPreviousRow"); // only a heading above
            assertEquals("Danger Zone", sidebar.selectedPage());
            assertEquals(1, list.getSelectedIndex());
        });
    }

    private static void press(javax.swing.JList<?> list, String action) {
        list.getActionMap().get(action).actionPerformed(new java.awt.event.ActionEvent(list, 0, ""));
    }

    private static javax.swing.JList<?> list(java.awt.Container root) {
        for (java.awt.Component child : root.getComponents()) {
            javax.swing.JList<?> found = child instanceof javax.swing.JList<?> list ? list : child instanceof java.awt.Container c ? list(c) : null;
            if (found != null) return found;
        }
        return null;
    }

    @Test
    void sectionTitlesAndDescriptionsAreSearchable() {
        String text = SettingsSidebar.searchableText(dev.nquangit.corestra.ui.component.Section.stack(
                dev.nquangit.corestra.ui.component.Section.of("HTTP send mode", "How requests are sent.", new JPanel())));
        assertEquals(true, text.contains("HTTP send mode"), text);
        assertEquals(true, text.contains("How requests are sent."), text);
    }

    private static JPanel panel(java.awt.Component child) {
        JPanel panel = new JPanel();
        panel.add(child);
        return panel;
    }
}
