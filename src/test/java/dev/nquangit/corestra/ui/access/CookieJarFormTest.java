package dev.nquangit.corestra.ui.access;

import dev.nquangit.corestra.auth.*;
import org.junit.jupiter.api.Test;

import javax.swing.JTable;
import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** "All cookies" in the Auth Provider form, and the cookies of a session in the Auth Profile form. */
class CookieJarFormTest {
    @Test
    void anAllCookiesRowHasNoOtherFieldAndIsThereOnce() {
        AuthProvider provider = new AuthProvider("p", "P", "", true, "", "", "", List.of(
                new AuthInjectionRule("all", "x", true, AuthInjectionLocation.COOKIE_JAR, "left", "over", AuthInjectionMode.APPEND),
                new AuthInjectionRule("h", "Injection X", true, AuthInjectionLocation.HEADER, "X", "{{auth.x}}", AuthInjectionMode.OVERRIDE)),
                List.of(), List.of(), null, null);
        var form = new AuthProvidersPanel.AuthProviderFormPanel(AuthProviderFormModel.from(provider), List.of());
        JTable rules = form.pages().stream().map(CookieJarFormTest::rules).filter(java.util.Objects::nonNull).findFirst().orElseThrow();
        for (int column = 2; column < 5; column++) {
            assertFalse(rules.isCellEditable(0, column));
            assertTrue(rules.isCellEditable(1, column));
        }
        AuthInjectionRule all = form.toModel().toAuthProvider("p").injectionRules().getFirst();
        assertEquals(new AuthInjectionRule("all", "All cookies", true, AuthInjectionLocation.COOKIE_JAR, "", "{{auth.cookieJar}}", AuthInjectionMode.OVERRIDE), all);

        rules.setValueAt(AuthInjectionLocation.COOKIE_JAR, 1, 1);
        assertEquals(AuthInjectionLocation.HEADER, rules.getValueAt(1, 1), "a second one is refused");
        rules.setValueAt(AuthInjectionLocation.HEADER, 0, 1);
        rules.setValueAt(AuthInjectionLocation.COOKIE_JAR, 1, 1);
        assertEquals(AuthInjectionLocation.COOKIE_JAR, rules.getValueAt(1, 1));
    }

    @Test
    void theProfileFormCarriesTheCookiesThroughWithoutShowingTheirText() {
        String jar = "sid=1; Domain=app.test; HostOnly; Path=/\nlang=vi; Path=/";
        AuthProfileFormModel model = new AuthProfileFormModel("Bob", "", "p", true, Map.of(), Map.of("cookieJar", jar, "t", "1"), Map.of(), Map.of(),
                0L, 1L, TotpReuse.PROJECT_DEFAULT);
        var form = new AuthProfilesPanel.AuthProfileFormPanel(List.of(), model);
        assertEquals(Map.of("cookieJar", jar, "t", "1"), form.toModel().variables());
        var badges = form.sections().stream().filter(s -> s.name().equals("Auth variables") || s.name().equals("Cookies")).map(s -> s.badge().get()).toList();
        assertEquals(List.of("1", "2"), badges);
    }

    private static JTable rules(Component root) {
        if (root instanceof JTable table && table.getColumnCount() > 4 && table.getColumnName(3).equals("Value Template")) return table;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                JTable found = rules(child);
                if (found != null) return found;
            }
        }
        return null;
    }
}
