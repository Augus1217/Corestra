package dev.nquangit.corestra.ui.manual;

import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.http.WireText;
import dev.nquangit.corestra.manual.ManualRequestCodec;
import dev.nquangit.corestra.manual.ManualVersionStore;
import dev.nquangit.corestra.manual.ManualVersionStore.Version;
import dev.nquangit.corestra.ui.component.ChooserPopup;
import dev.nquangit.corestra.ui.component.MenuGroup;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UndoSlot;
import dev.nquangit.corestra.ui.flowise.FlowWorkspaceController;

import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPopupMenu;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/** "v2 · edited ▾" over the request: which version the request counts from, and the menu that saves and restores versions. */
final class ManualVersionButton {
    /** Versions listed directly; older ones go into a submenu so the menu fits a small screen. */
    private static final int LISTED = 12;
    private static final DateTimeFormatter TODAY = DateTimeFormatter.ofPattern("HH:mm:ss"), OLDER = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH);

    final StyledButton button = StyledButton.neutral("▾");
    /** What can be taken back per flow, newest first: looking at v1 and then v2 must not cost the text there was before. */
    private final Map<String, Deque<Undo>> undos = new HashMap<>();
    private static final int UNDOS = 20;
    /** {@code back} answers false when the user kept things as they are. */
    private record Undo(String done, BooleanSupplier back) { }
    private final UndoSlot toast = new UndoSlot();
    /** Asks for a name; null = cancelled. Replaced in headless tests. */
    UnaryOperator<String> askName;
    private final ManualTestingPanel panel;
    private final FlowWorkspaceController controller;
    private final ManualVersionStore store;

    ManualVersionButton(ManualTestingPanel panel, FlowWorkspaceController controller, ManualVersionStore store) {
        this.panel = panel;
        this.controller = controller;
        this.store = store;
        askName = now -> (String) MessageDialogs.showInputDialog(panel, "Name (empty = no name)", "Rename version", JOptionPane.PLAIN_MESSAGE, null, null, now);
        button.setName("manualVersions");
        button.setVisible(false);
        button.addActionListener(e -> menu().show(button, 0, button.getHeight()));
    }

    /** Shows where the saved requests stand; nothing while the flow was never edited. */
    void refresh() {
        FlowDefinition flow = controller.activeFlow();
        FlowStep step = controller.selectedStep();
        var history = flow == null ? null : store.history(flow.id());
        Set<String> edited = new HashSet<>();
        if (history != null) for (FlowStep s : flow.steps()) if (differs(history.base(s.id()).orElse(null), s, s.requestTemplate())) edited.add(s.id());
        panel.setEditedSteps(edited);
        button.setVisible(step != null && !history.versions().isEmpty() && panel.templateShown());
        if (!button.isVisible()) return;
        var base = history.base(step.id());
        button.setText(base.map(v -> "v" + v.number()).orElse("new") + (edited.contains(step.id()) ? " · edited" : "") + " ▾");
        String tip = Tooltips.text(base.map(v -> edited.contains(step.id()) ? "This request was edited since " + v.label() : "This request is as in " + v.label())
                .orElse("This request is newer than every version") + ". Save, restore and compare versions of this flow's requests");
        if (button.isEnabled()) button.setToolTipText(tip); else button.putClientProperty("manualTip", tip);
    }

    /** False without a version or when the version does not hold the step; {@code now} null = text that cannot be saved. */
    private static boolean differs(Version version, FlowStep step, StoredRequestTemplate now) {
        StoredRequestTemplate then = version == null ? null : version.requests().get(step.id());
        return then != null && (now == null || !ManualRequestCodec.same(then, now));
    }

    JPopupMenu menu() {
        JPopupMenu menu = new JPopupMenu();
        FlowDefinition flow = controller.activeFlow();
        FlowStep step = controller.selectedStep();
        if (flow == null || step == null) return menu;
        var history = store.history(flow.id());
        if (undoLabel() != null) { menu.add(panel.menuItem(undoLabel(), () -> undo(flow.id()))); menu.addSeparator(); }
        StoredRequestTemplate typed = panel.shown(step); // once: it reads and parses the whole editor
        Function<FlowStep, StoredRequestTemplate> now = s -> s.id().equals(step.id()) ? typed : s.requestTemplate();
        Version newest = history.versions().getLast();
        JMenuItem save = panel.menuItem("Save as v" + (history.last() + 1), this::save);
        save.setName("saveVersion");
        save.setToolTipText("Keeps the text and target of every request of this flow. Rules, order, on/off and variables are not part of a version");
        if (changed(flow, newest, now) == 0) disable(save, "nothing changed since v" + newest.number());
        menu.add(save);
        menu.addSeparator();
        JMenu older = new JMenu("Older versions");
        int base = history.base(step.id()).map(Version::number).orElse(0), shown = 0;
        for (Version version : history.versions().reversed()) {
            JMenu item = versionMenu(flow, step, now, version, version.number() == base, version == history.versions().getFirst());
            if (shown++ < LISTED) menu.add(item); else older.add(item);
        }
        if (older.getItemCount() > 0) menu.add(older);
        return menu;
    }

    private JMenu versionMenu(FlowDefinition flow, FlowStep step, Function<FlowStep, StoredRequestTemplate> now, Version version, boolean base, boolean first) {
        int number = version.number();
        JMenu menu = new JMenu((base ? "✓ " : "    ") + "v" + number + " · " + (!version.name().isEmpty() ? ChooserPopup.clip(version.name(), 50) + " · " : first ? "before the first edit · " : "") + time(version.savedAtMillis()));
        menu.setName("version" + number);
        boolean holds = version.requests().containsKey(step.id()), other = differs(version, step, now.apply(step)); // once: the text can be megabytes
        JMenuItem one = panel.menuItem("Restore this request", () -> restore(number, false));
        if (!holds) disable(one, "not in v" + number); else if (!other) disable(one, "same as now");
        menu.add(one);
        long differ = flow.steps().stream().filter(s -> !version.later().contains(s.id()) && (s.id().equals(step.id()) ? other : differs(version, s, s.requestTemplate()))).count();
        JMenuItem all = panel.menuItem("Restore all requests · " + differ + (differ == 1 ? " differs" : " differ"), () -> restore(number, true));
        if (differ == 0) { all.setText("Restore all requests"); disable(all, "same as now"); }
        menu.add(all);
        menu.addSeparator();
        JMenuItem compare = panel.menuItem("Compare this request in Comparer", () -> compare(number));
        if (!holds) disable(compare, "not in v" + number); else if (!other) disable(compare, "same as now");
        menu.add(compare);
        menu.add(panel.menuItem("Rename…", () -> rename(number)));
        if (!first) {
            menu.addSeparator();
            menu.add(MenuGroup.DELETE.style(panel.menuItem("Delete v" + number, () -> delete(number))));
        }
        return menu;
    }

    private static void disable(JMenuItem item, String why) {
        item.setText(item.getText() + " (" + why + ")");
        item.setEnabled(false);
    }

    /** Requests that are not as in the version, those it does not hold included. */
    private long changed(FlowDefinition flow, Version version, Function<FlowStep, StoredRequestTemplate> now) {
        return flow.steps().stream().filter(s -> !version.requests().containsKey(s.id()) || differs(version, s, now.apply(s))).count();
    }

    private static String time(long millis) {
        var at = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault());
        return at.format(at.toLocalDate().equals(LocalDate.now()) ? TODAY : OLDER);
    }

    void save() {
        if (!panel.commitDisplayed(true)) return; // it said why
        FlowDefinition flow = controller.activeFlow();
        Version before = store.history(flow.id()).versions().getLast();
        long changed = changed(flow, before, FlowStep::requestTemplate);
        Version saved = store.save(flow);
        refresh();
        int count = flow.steps().size();
        done(flow, "Saved v" + saved.number() + ": " + count + (count == 1 ? " request, " : " requests, ") + changed + " changed since v" + before.number());
    }

    /** Puts the selected request, or every request the version holds, back; rules, order, on/off and variables stay. */
    void restore(int number, boolean all) {
        String flowId = controller.activeFlow().id(), selected = controller.selectedStep().id();
        Version version = store.history(flowId).version(number).orElseThrow();
        Predicate<String> meant = id -> version.requests().containsKey(id) && (all ? !version.later().contains(id) : id.equals(selected));
        boolean typedLost = !panel.commitDisplayed(false) && meant.test(selected);
        if (typedLost && !panel.confirm.test("The text in the request editor cannot be saved, so Undo cannot bring it back.\n\n" + panel.statusText(), "Restore v" + number)) return;
        FlowDefinition flow = controller.activeFlow(); // with the typed text just saved
        var history = store.history(flowId);
        Map<String, StoredRequestTemplate> before = new LinkedHashMap<>();
        Map<String, Integer> basesBefore = new LinkedHashMap<>(), bases = new LinkedHashMap<>();
        for (FlowStep step : flow.steps()) {
            if (!meant.test(step.id())) continue;
            history.base(step.id()).ifPresent(v -> basesBefore.put(step.id(), v.number()));
            bases.put(step.id(), number);
            if (differs(version, step, step.requestTemplate())) before.put(step.id(), step.requestTemplate());
        }
        put(flow, version.requests(), before.keySet());
        store.setBases(flowId, bases);
        if (typedLost) panel.dropTyped();
        refresh();
        int restored = before.size() + (typedLost && !before.containsKey(selected) ? 1 : 0);
        long missing = all ? flow.steps().stream().filter(s -> !meant.test(s.id())).count() : 0;
        String done = "Restored " + (all ? restored + (restored == 1 ? " request" : " requests") : "\"" + ChooserPopup.clip(controller.selectedStep().name(), 40) + "\"") + " to v" + number
                + (missing == 0 ? "" : " · " + missing + " added later " + (missing == 1 ? "stays" : "stay"));
        done(flow, done);
        if (!before.isEmpty()) offer(flowId, done, () -> undoRestore(flowId, version, before, basesBefore)); // else only unreadable text was dropped
    }

    private void offer(String flowId, String done, BooleanSupplier back) {
        Deque<Undo> all = undos.computeIfAbsent(flowId, id -> new ArrayDeque<>());
        all.push(new Undo(done, back));
        if (all.size() > UNDOS) all.removeLast();
        toast.offer(panel, done, () -> { try { undo(flowId); } catch (RuntimeException refused) { panel.error(refused); } });
    }

    /** "Undo: …" of the open flow; null when nothing can be taken back. */
    String undoLabel() {
        Deque<Undo> all = undos.get(controller.activeFlow().id());
        return all == null || all.isEmpty() ? null : "Undo: " + all.peek().done();
    }

    /** Takes back the newest restore or deletion of a flow; it stays available when refused. */
    void undo(String flowId) {
        panel.assertIdle();
        Deque<Undo> all = undos.get(flowId);
        if (all == null || all.isEmpty() || !all.peek().back().getAsBoolean()) return;
        panel.status("Undone: " + all.pop().done());
        toast.clear();
        refresh();
    }

    /** The user deleted the flow. */
    void forget(String flowId) { undos.remove(flowId); store.remove(flowId); }

    void clear() { undos.clear(); store.clear(); }

    private boolean undoRestore(String flowId, Version version, Map<String, StoredRequestTemplate> before, Map<String, Integer> bases) {
        if (!panel.commitDisplayed(false)) throw new IllegalStateException(panel.statusText());
        FlowDefinition flow = controller.flows().stream().filter(f -> f.id().equals(flowId)).findFirst().orElse(null);
        if (flow == null) { Toast.warn(panel, "Nothing was put back: the flow no longer exists"); return true; }
        List<FlowStep> there = flow.steps().stream().filter(s -> before.containsKey(s.id())).toList();
        String newer = there.stream().filter(s -> store.history(flowId).versions().stream() // text a version holds is not lost
                .allMatch(v -> !v.requests().containsKey(s.id()) || differs(v, s, s.requestTemplate()))).map(s -> "\n• " + s.name()).collect(Collectors.joining());
        if (!newer.isEmpty() && !panel.confirm.test("Edited since that restore; Undo replaces this newer text and it cannot be brought back:\n" + newer, "Replace")) return false;
        put(flow, before, before.keySet());
        Map<String, Integer> stand = store.history(flowId).bases(); // saved as another version meanwhile: it counts from that one
        bases.keySet().removeIf(id -> !before.containsKey(id) && !Integer.valueOf(version.number()).equals(stand.get(id)));
        store.setBases(flowId, bases);
        if (there.size() < before.size()) Toast.warn(panel, before.size() - there.size() + " deleted since the restore and not put back");
        return true;
    }

    private void put(FlowDefinition flow, Map<String, StoredRequestTemplate> requests, Set<String> stepIds) {
        if (stepIds.isEmpty()) return;
        controller.updateFlow(new FlowDefinition(flow.id(), flow.name(), flow.description(), flow.enabled(), flow.steps().stream()
                .map(s -> stepIds.contains(s.id()) ? s.withRequestTemplate(requests.get(s.id())) : s).toList(), flow.rules(), flow.aggregation(), flow.triggerConfig()));
    }

    private void compare(int number) {
        FlowStep step = controller.selectedStep();
        StoredRequestTemplate now = panel.shown(step), then = store.history(controller.activeFlow().id()).version(number).orElseThrow().requests().get(step.id());
        if (now == null) { panel.commitDisplayed(true); return; } // says why the typed text is no request
        panel.comparer.accept(List.of(bytes(then), bytes(now)));
        panel.status("Sent v" + number + " and the present text of this request to Comparer.");
    }

    private static byte[] bytes(StoredRequestTemplate request) {
        return WireText.bytes(WireText.keepBytes(ManualRequestCodec.format(request)));
    }

    private void rename(int number) {
        String flowId = controller.activeFlow().id();
        String name = askName.apply(store.history(flowId).version(number).orElseThrow().name());
        if (name == null) return;
        store.rename(flowId, number, name);
        refresh();
    }

    private void delete(int number) {
        FlowDefinition flow = controller.activeFlow();
        String done = "Deleted " + store.history(flow.id()).version(number).orElseThrow().label();
        Runnable back = store.delete(flow.id(), number);
        refresh();
        done(flow, done);
        offer(flow.id(), done, () -> { back.run(); return true; });
    }

    private void done(FlowDefinition flow, String what) {
        panel.status(what);
        CorestraLog.info(CorestraLog.Area.MANUAL_TESTING, flow.name(), what, "");
    }
}
