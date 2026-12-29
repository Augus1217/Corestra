package dev.nquangit.corestra.ui.palette;

import dev.nquangit.corestra.ui.component.ChooserPopup;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.nquangit.corestra.ui.palette.CommandRegistry.GO_TO;
import static dev.nquangit.corestra.ui.palette.CommandRegistry.HELP;
import static dev.nquangit.corestra.ui.palette.CommandRegistry.LOG_IN;
import static dev.nquangit.corestra.ui.palette.CommandRegistry.RUN;
import static dev.nquangit.corestra.ui.palette.CommandRegistry.VIEWS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandRegistryTest {
    private static CommandRegistry.Command command(String group, String label) {
        return new CommandRegistry.Command(group, label, "", () -> { });
    }

    @Test
    void goingComesBeforeSendingKeepingProviderOrderAndSkippingBrokenProviders() {
        CommandRegistry registry = new CommandRegistry();
        registry.register(() -> List.of(command(HELP, "Help: Flows"), command("Other", "Misc"), command(LOG_IN, "Run Auth Now · Login")));
        registry.register(() -> { throw new IllegalStateException("broken"); });
        registry.register(() -> List.of(command(RUN, "Run flow · Login"), command(VIEWS, "Open Log"), command(GO_TO, "Flowise › Login")));
        registry.register(() -> null);

        assertEquals(List.of("Flowise › Login", "Open Log", "Run flow · Login", "Run Auth Now · Login", "Help: Flows", "Misc"),
                registry.commands().stream().map(CommandRegistry.Command::label).toList());
        assertEquals("Flowise › Login", first(registry, "login"), "Enter on a bare name opens it");
        assertEquals("Run flow · Login", first(registry, "run login"));
    }

    /** What Enter picks after typing {@code query}. */
    private static String first(CommandRegistry registry, String query) {
        return ChooserPopup.rows(registry.options(), query).stream().filter(row -> row.header() == null).findFirst().orElseThrow().option().label();
    }

    @Test
    void providersAreReadEveryTimeSoListsStayCurrent() {
        AtomicInteger calls = new AtomicInteger();
        CommandRegistry registry = new CommandRegistry();
        registry.register(() -> List.of(command(GO_TO, "Flow " + calls.incrementAndGet())));
        assertEquals("Flow 1", registry.commands().getFirst().label());
        assertEquals("Flow 2", registry.commands().getFirst().label());
    }

    @Test
    void everyQueryWordMustMatchGroupLabelOrDetailAndFoldersAreSearched() {
        CommandRegistry registry = new CommandRegistry();
        registry.register(() -> List.of(
                new CommandRegistry.Command(GO_TO, "Session Handler › alice", "Session profile", () -> { }),
                new CommandRegistry.Command(RUN, "Run flow · Login", "Flowise · sends requests", () -> { }),
                new CommandRegistry.Command(LOG_IN, "Run Auth Now · alice", "Session Handler", null, List.of(
                        new CommandRegistry.Command(LOG_IN, "Login", "", () -> { }),
                        new CommandRegistry.Command(LOG_IN, "Refresh", "no refresh flow", null)))));
        List<ChooserPopup.Option> options = registry.options();

        List<ChooserPopup.Row> top = ChooserPopup.rows(options, "");
        assertEquals(GO_TO, top.getFirst().header());
        assertTrue(options.get(2).folder());

        List<String> found = ChooserPopup.rows(options, "run alice").stream()
                .filter(row -> row.header() == null).map(row -> row.option().label()).toList();
        assertEquals(List.of("Login", "Refresh"), found, "children of the matching folder, grouped under it");

        List<String> goTo = ChooserPopup.rows(options, "alice profile").stream()
                .filter(row -> row.header() == null).map(row -> row.option().label()).toList();
        assertEquals(List.of("Session Handler › alice"), goTo);

        ChooserPopup.Option refresh = ChooserPopup.level(options, List.of("Run Auth Now · alice")).get(1);
        assertNull(refresh.onPick(), "an unavailable action is shown but not pickable");
        assertEquals("no refresh flow", refresh.detail());
    }
}
