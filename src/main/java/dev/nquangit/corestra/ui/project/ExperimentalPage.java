package dev.nquangit.corestra.ui.project;

import dev.nquangit.corestra.actions.HotkeyAction;
import dev.nquangit.corestra.actions.Hotkeys;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.Section;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.SwitchBox;
import dev.nquangit.corestra.ui.component.WrapLayout;

import javax.swing.JButton;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Project > Experimental: features that may not work everywhere. Turning one on asks first; off is the default. */
public final class ExperimentalPage extends JPanel {
    public static final String NAME = "Experimental";
    static final String QUESTION = """
            This feature is experimental and may not be fully stable.

            Burp has no official way to do this, so Corestra places its icon rail in Burp's own window. It may cover part \
            of a tab, look wrong, or stop working after a Burp update.

            Your project data is not changed. You can turn it off here at any time.""";

    final SwitchBox besideBurp = new SwitchBox("Show the icon rail in every Burp tab", Hotkeys.available(HotkeyAction.SESSIONS_BESIDE));
    final JButton shortcut = StyledButton.neutral("");

    /**
     * @param onChange     stores and applies the switch
     * @param editShortcut shows the shortcut on the Hotkeys page
     */
    public ExperimentalPage(Consumer<Boolean> onChange, Runnable editShortcut) {
        this(onChange, editShortcut, null);
    }

    /** @param consent answers the question instead of the user, or null */
    ExperimentalPage(Consumer<Boolean> onChange, Runnable editShortcut, BooleanSupplier consent) {
        super(new BorderLayout());
        Objects.requireNonNull(onChange, "onChange");
        Objects.requireNonNull(editShortcut, "editShortcut");
        BooleanSupplier ask = consent != null ? consent : () -> MessageDialogs.ask(this, QUESTION,
                "Turn on an experimental feature?", "Turn on", "Keep off");
        besideBurp.addActionListener(event -> {
            boolean on = besideBurp.isSelected();
            if (on && !ask.getAsBoolean()) besideBurp.setSelected(false);
            else onChange.accept(on);
            showShortcut();
        });
        shortcut.addActionListener(event -> editShortcut.run());
        addHierarchyListener(event -> { if (isShowing()) showShortcut(); }); // changed on the Hotkeys page meanwhile
        showShortcut();
        JPanel row = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 0));
        row.add(besideBurp);
        row.add(shortcut);
        add(Section.stack(Section.of("Corestra's icon rail beside Burp's own tabs",
                "The rail stands at the right edge of Repeater, Proxy and every other Burp tab, with Sessions, Shadow, Global Retry, Watch, "
                        + "Credentials, Functions, Log and the command palette. The Burp tab makes room for it. The shortcut shows and hides "
                        + "Sessions, also in a detached tool, where it opens as a window.", row)));
    }

    private void showShortcut() {
        boolean on = Hotkeys.available(HotkeyAction.SESSIONS_BESIDE);
        String combo = Hotkeys.combo(HotkeyAction.SESSIONS_BESIDE);
        shortcut.setText(combo.isEmpty() ? "Set the Sessions shortcut…" : "Sessions shortcut: " + combo + "…");
        shortcut.setEnabled(on);
        shortcut.setToolTipText(on ? null : "Turn the feature on first");
    }
}
