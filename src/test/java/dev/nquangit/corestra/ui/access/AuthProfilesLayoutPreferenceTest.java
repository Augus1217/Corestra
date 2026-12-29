package dev.nquangit.corestra.ui.access;

import dev.nquangit.corestra.access.repository.InMemoryAccessRepository;
import dev.nquangit.corestra.access.template.AccessRequestTemplateRenderer;
import dev.nquangit.corestra.access.template.AccessScopedVariableStoreFactory;
import dev.nquangit.corestra.variable.TemplateRenderer;
import dev.nquangit.corestra.variable.VariableResolver;
import dev.nquangit.corestra.ui.component.FilterField;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthProfilesLayoutPreferenceTest {
    @Test
    void cardsByDefaultThenTheLastUsedLayoutWins() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Map<String, String> prefs = new HashMap<>();
            AuthProfilesPanel first = panel();
            first.usePreferences(prefs::get, prefs::put);
            assertTrue(first.cardLayout());

            layoutButton(first).doClick();
            assertEquals("rows", prefs.get(AuthProfilesPanel.LAYOUT_PREF));
            assertFalse(first.cardLayout());

            AuthProfilesPanel next = panel();
            next.usePreferences(prefs::get, prefs::put);
            assertFalse(next.cardLayout()); // last used, not the default
            layoutButton(next).doClick();
            assertEquals("cards", prefs.get(AuthProfilesPanel.LAYOUT_PREF));
        });
    }

    @Test
    void theFilterFindsProfilesInFoldedGroupsAndGoesAwayForAJump() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            InMemoryAccessRepository repository = new InMemoryAccessRepository();
            for (int i = 1; i <= 16; i++) {
                repository.saveAuthProfile(new dev.nquangit.corestra.auth.AuthProfile("p" + i, "User " + i, i == 7 ? "auditor" : "member",
                        "manual", Map.of(), dev.nquangit.corestra.auth.AuthState.empty(), true));
            }
            AuthProfilesPanel panel = new AuthProfilesPanel(new AccessUiController(repository));
            Map<String, String> prefs = new HashMap<>(Map.of(AuthProfilesPanel.LAYOUT_PREF, "rows",
                    AuthProfilesPanel.COLLAPSED_PREF, ProfileRows.MANUAL_KEY));
            panel.usePreferences(prefs::get, prefs::put);
            assertEquals(java.util.List.of(), listed(panel), "the group is folded");

            FilterField filter = (FilterField) panel.tabActions().getComponent(0);
            assertTrue(filter.isVisible());
            filter.setText("AUDIT");
            assertEquals(java.util.List.of("User 7"), listed(panel));
            assertEquals("1 of 16", filter.countText());

            panel.show("p9");
            assertEquals("", filter.getText());
            assertTrue(listed(panel).contains("User 9"));
        });
    }

    @Test
    void foldingAGroupByKeyKeepsItsProfileSelectedForWhenItOpensAgain() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            InMemoryAccessRepository repository = new InMemoryAccessRepository();
            for (String name : java.util.List.of("ann", "bob")) repository.saveAuthProfile(new dev.nquangit.corestra.auth.AuthProfile(name, name, "member",
                    "manual", Map.of(), dev.nquangit.corestra.auth.AuthState.empty(), true));
            AuthProfilesPanel panel = new AuthProfilesPanel(new AccessUiController(repository));
            Map<String, String> prefs = new HashMap<>(Map.of(AuthProfilesPanel.LAYOUT_PREF, "rows"));
            panel.usePreferences(prefs::get, prefs::put);
            panel.show("bob");
            javax.swing.JList<?> list = list(panel);
            press(list, "LEFT");
            assertEquals(java.util.List.of(), listed(panel));
            assertTrue(list.getSelectedValue() instanceof ProfileRows.Header, "the heading stands in");
            press(list, "RIGHT");
            assertEquals("bob", ((dev.nquangit.corestra.auth.AuthProfile) list.getSelectedValue()).id());

            press(list, "LEFT");
            AuthProfilesPanel next = new AuthProfilesPanel(new AccessUiController(repository)); // after a restart
            next.usePreferences(prefs::get, prefs::put);
            javax.swing.JList<?> again = list(next);
            again.getActionMap().get("selectNextRow").actionPerformed(new java.awt.event.ActionEvent(again, 0, ""));
            press(again, "SPACE");
            assertEquals(java.util.List.of("ann", "bob"), listed(next));
            assertEquals("ann", ((dev.nquangit.corestra.auth.AuthProfile) again.getSelectedValue()).id());
        });
    }

    private static void press(javax.swing.JComponent on, String key) {
        Object name = on.getInputMap().get(javax.swing.KeyStroke.getKeyStroke(key));
        on.getActionMap().get(name).actionPerformed(new java.awt.event.ActionEvent(on, 0, ""));
    }

    private static java.util.List<String> listed(AuthProfilesPanel panel) {
        java.util.List<String> names = new java.util.ArrayList<>();
        javax.swing.ListModel<?> model = list(panel).getModel();
        for (int i = 0; i < model.getSize(); i++) {
            if (model.getElementAt(i) instanceof dev.nquangit.corestra.auth.AuthProfile profile) names.add(profile.name());
        }
        return names;
    }

    private static javax.swing.JList<?> list(java.awt.Container root) {
        for (java.awt.Component child : root.getComponents()) {
            if (child instanceof javax.swing.JList<?> list) return list;
            javax.swing.JList<?> found = child instanceof java.awt.Container container ? list(container) : null;
            if (found != null) return found;
        }
        return null;
    }

    private static AbstractButton layoutButton(AuthProfilesPanel panel) {
        return java.util.Arrays.stream(panel.tabActions().getComponents()).filter(AbstractButton.class::isInstance)
                .map(AbstractButton.class::cast).findFirst().orElseThrow();
    }

    private static AuthProfilesPanel panel() {
        AtomicInteger ids = new AtomicInteger();
        return new AuthProfilesPanel(new AccessUiController(new InMemoryAccessRepository(),
                prefix -> prefix + "-" + ids.incrementAndGet(),
                new AccessRequestTemplateRenderer(new TemplateRenderer(new VariableResolver(key -> Optional.empty()))),
                new AccessScopedVariableStoreFactory()));
    }
}
