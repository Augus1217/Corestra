package dev.nquangit.corestra.ui.access;

import dev.nquangit.corestra.ui.component.SegmentedControl;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.GridBagLayout;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Root workspace for authentication providers, actor profiles and the data each actor owns, shared by Flowise,
 * Manual Testing, Session Handler and Access Testing.
 */
public final class AuthenticationPanel extends JPanel {
    static final String LOCKED = "Authentication editing is locked while an Access Testing plan is running."
            + " Open editors cannot be saved until it ends.";
    private final AccessUiController controller;
    private final AuthProvidersPanel providersPanel;
    private final AuthProfilesPanel profilesPanel;
    private final DataProfilesPanel dataPanel;
    private final JLabel statusLabel;
    /** Segments, not tabs: a second underlined strip right below the root tabs looked like a part of them. */
    private final SegmentedControl<String> pages = new SegmentedControl<>();
    private final Map<String, Component> pageOf = new LinkedHashMap<>();
    private final CardLayout cards = new CardLayout();
    private final JPanel content = new JPanel(cards);
    private final JPanel actions = new JPanel(new GridBagLayout()); // centres them in the height of the bar
    private final Timer lockTimer;

    /** Creates the shared authentication workspace. */
    public AuthenticationPanel(AccessUiController controller) {
        super(new BorderLayout());
        this.controller = Objects.requireNonNull(controller, "controller");
        providersPanel = new AuthProvidersPanel(controller);
        profilesPanel = new AuthProfilesPanel(controller);
        dataPanel = new DataProfilesPanel(controller);

        addPage("Auth Providers", "Configure shared login, refresh, validation, injection, and retry behavior.", providersPanel);
        addPage("Auth Profiles", "Manage shared actors, roles, credentials, and cached authentication state.", profilesPanel);
        addPage("Data Profiles", "The object ids each actor owns ({{data.*}}), for flows, Manual actors and Access Testing.", dataPanel);
        pages.addChangeListener(this::showPage);

        statusLabel = new JLabel(LOCKED) { // tone colours resolved at paint time (theme changes)
            @Override public Color getBackground() { return dev.nquangit.corestra.ui.component.UiPalette.Tone.WARN.background(); }
            @Override public Color getForeground() { return dev.nquangit.corestra.ui.component.UiPalette.Tone.WARN.foreground(); }
        };
        statusLabel.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        statusLabel.setOpaque(true);
        actions.setOpaque(false);
        JPanel bar = new JPanel(new BorderLayout(8, 0));
        bar.setBorder(BorderFactory.createEmptyBorder(5, 12, 5, 6));
        bar.add(pages, BorderLayout.WEST);
        bar.add(actions, BorderLayout.EAST);
        JPanel top = new JPanel(new BorderLayout());
        top.add(bar, BorderLayout.CENTER);
        top.add(statusLabel, BorderLayout.SOUTH);
        add(top, BorderLayout.NORTH);
        add(content, BorderLayout.CENTER);
        showActions();

        lockTimer = new Timer(500, event -> updateLockState());
        lockTimer.start();
        // Stopped in removeNotify: a running Swing timer keeps an unloaded extension (and its credentials) in memory.
        updateLockState();
    }

    /** Refreshes provider/profile data and the active-plan editing lock. */
    public void refreshUi() {
        providersPanel.refreshUi();
        profilesPanel.refreshUi();
        dataPanel.refreshUi();
        updateLockState();
    }

    /** Auth state may have changed outside the editors (a live login, an expire): Auth Profiles reloads; any thread. */
    public void authStateChanged() {
        profilesPanel.authStateChanged();
    }

    /** Adds the Session Handler as the last page (it is not an Authentication record list: no lock, no "+"). */
    public void addSessionHandler(java.awt.Component sessionHandler) {
        addPage("Session Handler", "Apply scoped authentication and session state to Burp traffic.", sessionHandler);
    }

    private void addPage(String title, String tooltip, Component page) {
        pageOf.put(title, page);
        content.add(page, title);
        pages.addSegment(title, title, tooltip);
    }

    /** The page titles, in order. */
    java.util.List<String> pageTitles() { return pages.values(); }

    /** Remembers the Auth Profiles layout and folded groups in user preferences (bootstrap: Burp preferences). */
    public void usePreferences(java.util.function.Function<String, String> reader,
                               java.util.function.BiConsumer<String, String> writer) {
        profilesPanel.usePreferences(reader, writer);
        providersPanel.usePreferences(reader, writer);
    }

    /** Enables "Use for live traffic…" on Auth Profiles (menu and drawer): {@code action} gets an anchor and the id. */
    public void setLiveTrafficAction(java.util.function.BiConsumer<java.awt.Component, String> action) {
        profilesPanel.setLiveTrafficAction(action);
    }

    /** Enables "Open session profile" on Auth Profiles: {@code opener} gets the Auth Profile id. */
    public void setSessionOpener(java.util.function.Consumer<String> opener) {
        profilesPanel.setSessionOpener(opener);
    }

    /** Shows Auth Profiles with the profile {@code id} selected (its group unfolded). */
    public void showAuthProfile(String id) {
        showSubTab("Auth Profiles");
        profilesPanel.show(id);
    }

    /** Shows Data Profiles with the profile {@code id} selected. */
    public void showDataProfile(String id) {
        showSubTab("Data Profiles");
        dataPanel.show(id);
    }

    /** Selects the page titled {@code title}; returns its component, or null when there is none. */
    public Component showSubTab(String title) {
        pages.setSelected(title); // ignores an unknown title
        return pageOf.get(title);
    }

    private Component page() { return pageOf.get(pages.getSelected()); }

    private void showPage(String title) {
        cards.show(content, title);
        if (page() instanceof AccessTabPanel panel) panel.refreshUi();
        showActions();
        updateLockState();
    }

    /** "+" / "⋯" of the selected list, at the right of the bar. */
    private void showActions() {
        actions.removeAll();
        if (page() instanceof AccessTabPanel panel && panel.tabActions() != null) actions.add(panel.tabActions());
        actions.revalidate();
        actions.repaint();
    }

    private void updateLockState() {
        boolean locked = controller.isPlanRunning();
        providersPanel.setEditingEnabled(!locked);
        profilesPanel.setEditingEnabled(!locked);
        dataPanel.setEditingEnabled(!locked);
        // Only shown while it matters; ignored right-click actions show a toast.
        statusLabel.setVisible(locked && page() instanceof AccessTabPanel);
    }

    @Override
    public void addNotify() {
        super.addNotify();
        if (!lockTimer.isRunning()) lockTimer.start();
    }

    @Override
    public void removeNotify() {
        lockTimer.stop();
        super.removeNotify();
    }
}
