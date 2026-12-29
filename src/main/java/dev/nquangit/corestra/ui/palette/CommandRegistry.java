package dev.nquangit.corestra.ui.palette;

import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.ui.component.ChooserPopup;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * Commands of the command palette, read from providers each time the palette opens (so names and lists are current).
 * Bootstrap registers one provider per area; a provider that throws is skipped and logged.
 */
public final class CommandRegistry {
    /** Records, tabs and settings pages. First: Enter on a bare name opens it and never sends. */
    public static final String GO_TO = "Go to";
    /** Rail views and what only changes the screen. */
    public static final String VIEWS = "Open view";
    /** What sends requests to the target; the heading says so. */
    public static final String RUN = "Run (sends requests)";
    /** Logins and the other session actions. */
    public static final String LOG_IN = "Log in";
    /** Wiki pages. */
    public static final String HELP = "Help";
    private static final List<String> ORDER = List.of(GO_TO, VIEWS, RUN, LOG_IN, HELP);

    /**
     * One palette row.
     *
     * @param group    section header ({@link #GO_TO}, {@link #RUN}, …)
     * @param label    main text
     * @param detail   muted text (also searched); for an unavailable command, why
     * @param run      runs on the EDT when picked; null = shown muted, not pickable
     * @param children non-empty = a drill-down level instead of {@code run}
     */
    public record Command(String group, String label, String detail, Runnable run, List<Command> children) {
        public Command {
            Objects.requireNonNull(group, "group");
            Objects.requireNonNull(label, "label");
            detail = detail == null ? "" : detail;
            children = children == null ? List.of() : List.copyOf(children);
        }

        public Command(String group, String label, String detail, Runnable run) {
            this(group, label, detail, run, List.of());
        }
    }

    private final List<Supplier<List<Command>>> providers = new CopyOnWriteArrayList<>();

    /** Adds a provider; its commands keep their order inside each group. */
    public void register(Supplier<List<Command>> provider) {
        providers.add(Objects.requireNonNull(provider, "provider"));
    }

    /** Every command: what opens something before what sends something; registration order within a group. */
    public List<Command> commands() {
        List<Command> all = new ArrayList<>();
        for (Supplier<List<Command>> provider : providers) {
            try {
                List<Command> provided = provider.get();
                if (provided != null) all.addAll(provided);
            } catch (RuntimeException exception) {
                CorestraLog.warn(CorestraLog.Area.EXTENSION, "Command palette", "Skipped commands that could not be listed",
                        CorestraLog.describe(exception));
            }
        }
        all.sort(Comparator.comparingInt(command -> rank(command.group())));
        return all;
    }

    /** {@link #commands()} as chooser rows, each under its group header. */
    public List<ChooserPopup.Option> options() {
        return commands().stream().map(CommandRegistry::option).toList();
    }

    private static ChooserPopup.Option option(Command command) {
        ChooserPopup.Option option = command.children().isEmpty()
                ? new ChooserPopup.Option(command.label(), command.detail(), false, false, command.run())
                : ChooserPopup.Option.folder(command.label(), command.detail(),
                        command.children().stream().map(CommandRegistry::option).toList());
        return option.inGroup(command.group());
    }

    private static int rank(String group) {
        int rank = ORDER.indexOf(group);
        return rank < 0 ? ORDER.size() : rank;
    }
}
