package dev.nquangit.corestra.ui.session;

import dev.nquangit.corestra.access.repository.InMemoryAccessRepository;
import dev.nquangit.corestra.auth.*;
import dev.nquangit.corestra.auth.runtime.*;
import dev.nquangit.corestra.flow.execution.TestFlowEngineFactory;
import dev.nquangit.corestra.http.cookie.CookieJar;
import dev.nquangit.corestra.http.extract.ExtractionService;
import dev.nquangit.corestra.session.SessionManager;
import dev.nquangit.corestra.session.SessionProfileRepository;
import dev.nquangit.corestra.session.StateEntry;
import dev.nquangit.corestra.ui.component.OverlayHost;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** The State tab of a user with a cookie jar, while answers of the server keep changing the cookies. */
class CookieJarStateTableTest {
    private final InMemoryAccessRepository access = new InMemoryAccessRepository();
    private final AtomicLong now = new AtomicLong(System.currentTimeMillis());
    private SessionManager manager;
    private String bob;
    private SessionHandlerPanel panel;
    private OverlayHost host;
    private JTable table;

    @BeforeEach
    void setUp() throws Exception {
        Clock clock = new Clock() { // every state gets its own time
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return Instant.ofEpochMilli(now.incrementAndGet()); }
        };
        access.saveAuthProvider(new AuthProvider("p", "App", "", true, "login", "", "", List.of(new AuthInjectionRule("jar", "All cookies", true,
                AuthInjectionLocation.COOKIE_JAR, "", "{{auth.cookieJar}}", AuthInjectionMode.OVERRIDE)), List.of(), List.of(),
                AuthFallbackPolicy.LOGIN_ONLY, AuthRetryPolicy.LOGIN_AND_RETRY_ONCE, 3_600L, AuthKeepAliveConfig.disabled()));
        access.saveAuthProfile(new AuthProfile("bob", "Bob", "USER", "p", Map.of(), new AuthState(Map.of(CookieJar.KEY,
                "sid=one; Domain=app.test; HostOnly; Path=/\nlang=vi; Domain=app.test; HostOnly; Path=/"), Map.of(), Map.of(), 0L, 1L), true));
        AuthManager auth = new AuthManager(access, (flow, actor, provider, env, purpose, mode) -> null, new AuthRuleEvaluator(), clock);
        manager = new SessionManager(new SessionProfileRepository(), List::of, TestFlowEngineFactory.withHttpClient(request -> null),
                new ExtractionService(), clock, access, auth, new AuthInjectionRuleRenderer());
        bob = manager.createLinkedProfile("bob", "Bob", true).orElseThrow().id();
        edt(() -> {
            panel = new SessionHandlerPanel(manager, List::of);
            host = new OverlayHost(panel);
            host.setSize(1200, 700);
            panel.selectProfile(bob);
            host.addNotify();
            table = field("stateTable");
        });
    }

    @Test
    void undoTakesBackOnlyWhatTheEditChanged() throws Exception {
        select("lang");
        edt(() -> call("deleteStateEntries"));
        until(() -> panel.statusText().startsWith("State saved"));
        assertEquals("sid=one", cookies());
        answer("sid", "two");
        edt(() -> call("undoStateEdit"));
        until(() -> panel.statusText().equals("Edit undone."));
        assertEquals("sid=two lang=vi", cookies(), "the session the server moved on to stays");
        edt(() -> call("undoStateEdit"));
        assertEquals("sid=two lang=vi", cookies(), "an edit is undone once");
    }

    @Test
    void undoLeavesACookieThatChangedAfterTheEdit() throws Exception {
        edit("sid", "mine");
        assertEquals("sid=mine lang=vi", cookies());
        answer("sid", "three");
        edt(() -> call("undoStateEdit"));
        until(() -> panel.statusText().startsWith("Nothing undone"));
        assertEquals("Nothing undone: sid changed after the edit.", panel.statusText());
        assertEquals("sid=three lang=vi", cookies());

        edit("sid", "mine");
        edt(() -> call("undoStateEdit"));
        until(() -> panel.statusText().equals("Edit undone."));
        assertEquals("sid=three lang=vi", cookies());
    }

    @Test
    void undoOfAnExpiryKeepsTheCookiesAndANewerExpiry() throws Exception {
        long hour = now.get() + 3_600_000;
        edt(() -> expiry(hour));
        until(() -> panel.statusText().startsWith("State saved"));
        answer("sid", "two");
        assertEquals(hour, access.authProfile("bob").orElseThrow().state().expiresAtEpochMillis());
        edt(() -> call("undoStateEdit"));
        until(() -> panel.statusText().equals("Edit undone."));
        assertEquals(0L, access.authProfile("bob").orElseThrow().state().expiresAtEpochMillis());
        assertEquals("sid=two lang=vi", cookies());

        edt(() -> expiry(hour));
        until(() -> panel.statusText().startsWith("State saved"));
        var stored = manager.stateSnapshot(bob).orElseThrow();
        manager.replaceState(bob, stored.entries(), hour + 60_000, stored.updatedAt());
        edt(() -> call("undoStateEdit"));
        until(() -> panel.statusText().equals("Nothing undone: the expiry changed after the edit."));
        assertEquals(hour + 60_000, access.authProfile("bob").orElseThrow().state().expiresAtEpochMillis());
    }

    @Test
    void aCookieThatChangesWhileItsDrawerIsOpenCanBeSaved() throws Exception {
        select("sid");
        edt(() -> call("editStateEntry"));
        answer("sid", "two");
        until(() -> "two".equals(shown("sid")));
        fill("one", "mine");
        save();
        until(() -> panel.statusText().startsWith("State saved"));
        assertEquals("sid=mine lang=vi", cookies());
        assertTrue(panel.statusText().contains("replaced a value that changed meanwhile"), panel.statusText());
        edt(() -> call("undoStateEdit"));
        until(() -> panel.statusText().equals("Edit undone."));
        assertEquals("sid=two lang=vi", cookies(), "back to what the server had set, not to what the drawer showed first");
    }

    @Test
    void theDrawerSetsHostAndPathAndRefusesACookieThatIsThere() throws Exception {
        select("lang");
        edt(() -> call("editStateEntry"));
        fill("app.test", ".app.test");
        fill("/", "/admin");
        save();
        until(() -> panel.statusText().startsWith("State saved"));
        StateEntry moved = manager.stateSnapshot(bob).orElseThrow().entries().getLast();
        assertEquals(".app.test /admin", moved.place());
        assertEquals("lang=vi; Domain=app.test; Path=/admin", moved.line());

        select("lang");
        edt(() -> call("editStateEntry"));
        fill("lang", "sid");
        fill("/admin", "/");
        save();
        assertTrue(texts().stream().anyMatch(text -> text.contains("There is a cookie 'sid' for .app.test already")), texts().toString());
        assertEquals("sid=one lang=vi", cookies());
    }

    @Test
    void answersKeepTheSelectionAndRefreshTheTableAFewTimesASecond() throws Exception {
        select("lang");
        AtomicInteger changes = new AtomicInteger();
        edt(() -> table.getModel().addTableModelListener(event -> {
            if (event.getColumn() == 1) changes.incrementAndGet();
        }));
        for (int i = 0; i < 60; i++) {
            answer("sid", "v" + i);
            Thread.sleep(10);
        }
        until(() -> "v59".equals(shown("sid")));
        assertTrue(changes.get() >= 2 && changes.get() < 12, changes + " refreshes for 60 answers");
        edt(() -> assertEquals("lang", table.getValueAt(table.getSelectedRow(), 0)));
        assertEquals(4, table.getColumnCount(), "no id is shown");
    }

    @Test
    void aHiddenTabCatchesUpWhenItIsShown() throws Exception {
        edt(host::removeNotify);
        answer("sid", "two");
        Thread.sleep(400);
        edt(() -> assertEquals("one", shown("sid")));
        edt(host::addNotify);
        until(() -> "two".equals(shown("sid")));
    }

    @Test
    void theColumnsFitTheirTextInALargeFont() throws Exception {
        edt(() -> {
            table.setFont(table.getFont().deriveFont(Font.PLAIN, 20f));
            panel.selectProfile(dev.nquangit.corestra.session.SessionProfile.GENERAL_ID);
            panel.selectProfile(bob);
            for (int column : new int[]{0, 2, 3}) {
                int text = table.getFontMetrics(table.getFont()).stringWidth(String.valueOf(table.getValueAt(0, column)));
                assertTrue(table.getColumnModel().getColumn(column).getPreferredWidth() > text, "column " + column);
            }
        });
        assertTrue(texts().stream().anyMatch(text -> text.contains("an answer that sets the cookie, overwrites edited values")), texts().toString());
    }

    /** What an answer of the server does: another value for one cookie, stored next to whatever is edited. */
    private void answer(String name, String value) {
        var stored = manager.stateSnapshot(bob).orElseThrow();
        List<StateEntry> entries = stored.entries().stream()
                .map(entry -> entry.key().equals(name) ? entry.cookie(name, value, entry.host(), entry.path(), 0L) : entry).toList();
        assertTrue(manager.replaceState(bob, entries, stored.expiresAt(), stored.updatedAt()).succeeded());
    }

    private String cookies() {
        return String.join(" ", manager.stateSnapshot(bob).orElseThrow().entries().stream().map(entry -> entry.key() + "=" + entry.value()).toList());
    }

    private String shown(String key) {
        for (int row = 0; row < table.getRowCount(); row++) if (key.equals(table.getValueAt(row, 0))) return String.valueOf(table.getValueAt(row, 1));
        return null;
    }

    private void select(String key) throws Exception {
        until(() -> cookies().endsWith(key + "=" + shown(key)) || cookies().contains(key + "=" + shown(key) + " "));
        edt(() -> {
            for (int row = 0; row < table.getRowCount(); row++) if (key.equals(table.getValueAt(row, 0))) table.setRowSelectionInterval(row, row);
        });
    }

    private void edit(String key, String value) throws Exception {
        select(key);
        String[] old = {null};
        edt(() -> {
            old[0] = shown(key);
            call("editStateEntry");
        });
        fill(old[0], value);
        save();
        until(() -> panel.statusText().startsWith("State saved"));
    }

    /** Types over the field of the open drawer that holds {@code old}. */
    private void fill(String old, String text) throws Exception {
        edt(() -> all(host, JTextComponent.class).stream()
                .filter(field -> (field instanceof JTextField || field instanceof JTextArea) && field.isEditable() && field.getText().equals(old)
                        && !SwingUtilities.isDescendingFrom(field, panel)).findFirst().orElseThrow().setText(text));
    }

    private void save() throws Exception {
        edt(() -> all(host, JButton.class).stream().filter(button -> "Save".equals(button.getText()) && !SwingUtilities.isDescendingFrom(button, panel))
                .findFirst().orElseThrow().doClick());
    }

    private List<String> texts() throws Exception {
        List<String> texts = new ArrayList<>();
        edt(() -> all(host, JTextComponent.class).forEach(text -> texts.add(text.getText())));
        return texts;
    }

    private static <T> List<T> all(Container root, Class<T> type) {
        List<T> found = new ArrayList<>();
        for (Component child : root.getComponents()) {
            if (type.isInstance(child)) found.add(type.cast(child));
            if (child instanceof Container container) found.addAll(all(container, type));
        }
        return found;
    }

    private static void until(BooleanSupplier shown) throws Exception {
        boolean[] done = {false};
        for (int i = 0; i < 150 && !done[0]; i++) {
            edt(() -> done[0] = shown.getAsBoolean());
            if (!done[0]) Thread.sleep(20);
        }
        assertTrue(done[0], "not within 3 s");
    }

    private void call(String name) {
        try {
            var method = SessionHandlerPanel.class.getDeclaredMethod(name);
            method.setAccessible(true);
            method.invoke(panel);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private void expiry(long at) {
        try {
            var method = SessionHandlerPanel.class.getDeclaredMethod("setStateExpiry", long.class);
            method.setAccessible(true);
            method.invoke(panel, at);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> T field(String name) {
        try {
            var field = SessionHandlerPanel.class.getDeclaredField(name);
            field.setAccessible(true);
            return (T) field.get(panel);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private static void edt(Runnable work) throws Exception {
        SwingUtilities.invokeAndWait(work);
    }

    /** What an Access, Shadow or Watch answer does: it goes to the user's tokens and cookies without the Session Handler. */
    private void accessAnswer(String value) {
        var request = new dev.nquangit.corestra.http.inject.InjectionService.MutableHttpRequest("GET / HTTP/1.1", List.of("Host: app.test"), "");
        var fit = manager.csrf().fit("bob", access.authProfile("bob").orElseThrow().state().lastUpdatedAtEpochMillis(), "app.test", request, request);
        manager.csrf().received(fit, 200, List.of("Set-Cookie: sid=" + value + "; Path=/"), "");
        assertTrue(cookies().contains("sid=" + value), cookies());
    }

    @Test
    void anAccessAnswerReachesTheOpenStateTab() throws Exception {
        accessAnswer("two");
        until(() -> "two".equals(shown("sid")));
    }

    @Test
    void anAccessAnswerIsThereWhenTheTabIsShownAgain() throws Exception {
        edt(host::removeNotify);
        accessAnswer("two");
        edt(host::addNotify);
        until(() -> "two".equals(shown("sid")));
    }

    @Test
    void undoAfterClearBringsNothingBackSilently() throws Exception {
        long hour = now.get() + 3_600_000;
        edt(() -> expiry(hour));
        until(() -> panel.statusText().startsWith("State saved"));
        select("sid");
        edt(() -> call("deleteStateEntries"));
        until(() -> panel.statusText().startsWith("State saved") && !cookies().contains("sid"));
        manager.run(bob, dev.nquangit.corestra.session.SessionAction.CLEAR);
        edt(() -> call("undoStateEdit"));
        until(() -> !panel.statusText().startsWith("Saving"));
        var state = access.authProfile("bob").orElseThrow().state();
        assertEquals("", cookies(), panel.statusText() + " | expires " + state.expiresAtEpochMillis() + " | would be sent: " + state.variables());
    }

    @Test
    void deletingACookieThatChangedMeanwhileIsSaid() throws Exception {
        edt(host::removeNotify);
        answer("sid", "two");
        select0("sid");
        edt(() -> call("deleteStateEntries"));
        until(() -> panel.statusText().startsWith("State saved"));
        assertTrue(panel.statusText().contains("changed meanwhile"), panel.statusText() + " | " + cookies());
    }

    private void select0(String key) throws Exception {
        edt(() -> {
            for (int row = 0; row < table.getRowCount(); row++) if (key.equals(table.getValueAt(row, 0))) table.setRowSelectionInterval(row, row);
        });
    }

    @Test
    void undoOfADeleteAfterAnotherLoginBringsNoOldCookieBack() throws Exception {
        select("lang");
        edt(() -> call("deleteStateEntries"));
        until(() -> panel.statusText().startsWith("State saved"));
        manager.takeSession("bob", new AuthState(Map.of(CookieJar.KEY, "sid=NEWLOGIN; Domain=app.test; HostOnly; Path=/"), Map.of(), Map.of(), 0L, now.get()), "test");
        edt(() -> call("undoStateEdit"));
        until(() -> !panel.statusText().startsWith("Saving"));
        assertEquals("sid=NEWLOGIN", cookies(), panel.statusText());
    }

    @Test
    void aProviderWithoutTheJarEditsUndoesAndRefreshes() throws Exception {
        AuthProvider jar = access.authProvider("p").orElseThrow();
        access.saveAuthProvider(new AuthProvider("p", "App", "", true, "login", "", "", List.of(new AuthInjectionRule("h", "H", true,
                AuthInjectionLocation.HEADER, "Authorization", "Bearer {{auth.token}}", AuthInjectionMode.OVERRIDE)), List.of(), List.of(),
                jar.fallbackPolicy(), jar.targetRetryPolicy(), 3_600L, AuthKeepAliveConfig.disabled()));
        manager.takeSession("bob", new AuthState(Map.of("token", "t1", "other", "o1"), Map.of("X-A", "1"), Map.of(), now.get() + 900_000, now.get()), "test");
        until(() -> "t1".equals(shown("auth.token")));
        long expiry = access.authProfile("bob").orElseThrow().state().expiresAtEpochMillis();
        AuthState before = access.authProfile("bob").orElseThrow().state();
        select0("auth.token");
        edt(() -> call("editStateEntry"));
        fill("t1", "t2");
        save();
        until(() -> panel.statusText().startsWith("State saved"));
        assertEquals("t2", access.authProfile("bob").orElseThrow().state().variables().get("token"));
        edt(() -> call("undoStateEdit"));
        until(() -> panel.statusText().equals("Edit undone."));
        AuthState after = access.authProfile("bob").orElseThrow().state();
        assertEquals(before.variables(), after.variables());
        assertEquals(before.headers(), after.headers());
        assertEquals(expiry, after.expiresAtEpochMillis());
    }

    @Test
    void severalRowsDeletedAndUndone() throws Exception {
        edt(() -> table.selectAll());
        edt(() -> call("deleteStateEntries"));
        until(() -> panel.statusText().startsWith("State saved"));
        assertEquals("", cookies());
        edt(() -> call("undoStateEdit"));
        until(() -> panel.statusText().equals("Edit undone."));
        assertEquals("sid=one lang=vi", cookies());
    }

    @Test
    void anotherProfileKeepsNoStaleRows() throws Exception {
        edt(() -> panel.selectProfile(dev.nquangit.corestra.session.SessionProfile.GENERAL_ID));
        answer("sid", "two");
        edt(() -> panel.selectProfile(bob));
        edt(() -> assertEquals("two", shown("sid")));
    }
}
