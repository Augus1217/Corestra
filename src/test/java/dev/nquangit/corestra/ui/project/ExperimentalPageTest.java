package dev.nquangit.corestra.ui.project;

import dev.nquangit.corestra.actions.HotkeyAction;
import dev.nquangit.corestra.actions.Hotkeys;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ResourceLock("Hotkeys")
class ExperimentalPageTest {
    @AfterEach
    void resetRegistry() {
        Hotkeys.reset();
    }

    @Test
    void offUntilTheUserAgreesAndTurningOffAsksNothing() throws Exception {
        List<Boolean> stored = new ArrayList<>();
        boolean[] agrees = {false};
        int[] asked = {0};
        SwingUtilities.invokeAndWait(() -> {
            ExperimentalPage page = new ExperimentalPage(on -> { stored.add(on); Hotkeys.setBesideBurp(on); }, () -> { }, () -> {
                asked[0]++;
                return agrees[0];
            });
            assertFalse(page.besideBurp.isSelected());
            assertFalse(page.shortcut.isEnabled());

            page.besideBurp.doClick();
            assertFalse(page.besideBurp.isSelected(), "refused: stays off");
            assertEquals(List.of(), stored);
            assertEquals("", Hotkeys.combo(HotkeyAction.SESSIONS_BESIDE));

            agrees[0] = true;
            page.besideBurp.doClick();
            assertTrue(page.shortcut.isEnabled());
            assertEquals("Sessions shortcut: Ctrl+Alt+U…", page.shortcut.getText());

            page.besideBurp.doClick();
            assertEquals(List.of(true, false), stored);
            assertEquals(2, asked[0]);
            assertFalse(page.shortcut.isEnabled());
        });
    }

    @Test
    void theShortcutCanBeSetOnlyWhileTheExperimentIsOn() throws Exception {
        List<Map<HotkeyAction, String>> saved = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> {
            HotkeySettingsPanel panel = new HotkeySettingsPanel(Hotkeys.defaults(), saved::add);
            int row = HotkeyAction.SESSIONS_BESIDE.ordinal();
            assertFalse(panel.table.isCellEditable(row, HotkeySettingsPanel.SHORTCUT));
            panel.set(row, "Ctrl+Alt+Y");
            assertEquals(List.of(), saved);
            panel.set(HotkeyAction.VIEW_LOG.ordinal(), "Ctrl+Alt+Y");
            assertEquals("Ctrl+Alt+U", saved.getLast().get(HotkeyAction.SESSIONS_BESIDE));

            Hotkeys.setBesideBurp(true);
            panel.select(HotkeyAction.SESSIONS_BESIDE);
            assertEquals(row, panel.table.getSelectedRow());
            assertTrue(panel.table.isCellEditable(row, HotkeySettingsPanel.SHORTCUT));
            panel.set(row, "Ctrl+Alt+Y");
            assertEquals("Ctrl+Alt+Y", saved.getLast().get(HotkeyAction.SESSIONS_BESIDE));
            assertEquals("Ctrl+Alt+U", saved.getLast().get(HotkeyAction.VIEW_SESSIONS), "the key inside Corestra's tab is its own");

            Hotkeys.setBesideBurp(false);
            allDefaults(panel).doClick();
            assertEquals("Ctrl+Alt+N", saved.getLast().get(HotkeyAction.VIEW_LOG));
            assertEquals("Ctrl+Alt+Y", saved.getLast().get(HotkeyAction.SESSIONS_BESIDE), "locked: kept for when it is on again");
        });
    }

    private static javax.swing.AbstractButton allDefaults(java.awt.Container in) {
        for (java.awt.Component c : in.getComponents()) {
            if (c instanceof javax.swing.AbstractButton b && "All defaults".equals(b.getText())) return b;
            if (c instanceof java.awt.Container k && allDefaults(k) != null) return allDefaults(k);
        }
        return null;
    }
}
