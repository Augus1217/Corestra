package dev.nquangit.corestra.actions;

import burp.api.montoya.http.message.HttpRequestResponse;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.requests.MalformedRequestException;
import burp.api.montoya.internal.MontoyaObjectFactory;
import burp.api.montoya.internal.ObjectFactoryLocator;
import burp.api.montoya.ui.UserInterface;
import burp.api.montoya.ui.contextmenu.MessageEditorHttpRequestResponse;
import burp.api.montoya.ui.hotkey.HotKeyEvent;
import burp.api.montoya.ui.hotkey.HotKeyHandler;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static dev.nquangit.corestra.integration.ManualTestMessages.proxy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A new Repeater tab: Burp hands out a request whose path cannot be read ("URL is invalid."). */
class BlankRequestHotkeyTest {
    private final HttpRequest blank = proxy(HttpRequest.class, (p, m, a) -> {
        if (m.getName().equals("path") || m.getName().equals("url")) throw new MalformedRequestException("URL is invalid.");
        return null;
    });
    private final HttpRequestResponse pair = proxy(HttpRequestResponse.class, (p, m, a) -> m.getName().equals("request") ? blank : null);
    private final MessageEditorHttpRequestResponse editor = proxy(MessageEditorHttpRequestResponse.class,
            (p, m, a) -> m.getName().equals("requestResponse") ? pair : null);

    @Test void itCountsAsNoRequest() {
        assertEquals(List.of(), FlowSender.collect(Optional.of(editor), List.of()));
        assertFalse(FlowSender.readable(blank));
    }

    @Test void variablesCanStillBeInserted() {
        assertNull(InsertVariableAction.offer(List.of(), blank, profile -> Map.of(), 0).matched());
    }

    /** Burp shows nothing for an exception of a hotkey: without the log entry the key would seem dead. */
    @Test void aKeyThatFailsSaysSo() throws Exception {
        var previous = ObjectFactoryLocator.FACTORY;
        ObjectFactoryLocator.FACTORY = proxy(MontoyaObjectFactory.class, (p, m, a) -> null);
        CorestraLog log = new CorestraLog();
        CorestraLog.install(log);
        List<HotKeyHandler> handlers = new ArrayList<>();
        UserInterface burp = proxy(UserInterface.class, (p, m, a) -> {
            if (m.getName().equals("registerHotKeyHandler")) handlers.add((HotKeyHandler) a[a.length - 1]);
            return null;
        });
        HotKeyEvent event = proxy(HotKeyEvent.class, (p, m, a) -> switch (m.getName()) {
            case "messageEditorRequestResponse" -> Optional.of(editor);
            case "isFrom" -> false;
            default -> null;
        });
        try (var registrar = new CorestraHotkeyRegistrar(burp, new FlowSender(new FlowSenderGroupTest().controller(), null, null, null, List::of, g -> { }, List::of),
                List::of, () -> { throw new IllegalStateException("broken"); }, List::of, profile -> Map.of(), text -> { })) {
            registrar.apply(new CorestraHotkeys("", "", "", "", "", "Ctrl+Alt+V", ""));
            handlers.getFirst().handle(event);
            SwingUtilities.invokeAndWait(() -> { });
            assertEquals(1, log.snapshot().size());
            assertTrue(log.snapshot().getFirst().toString().contains("broken"), log.snapshot().toString());
        } finally {
            CorestraLog.install(null);
            ObjectFactoryLocator.FACTORY = previous;
        }
    }
}
