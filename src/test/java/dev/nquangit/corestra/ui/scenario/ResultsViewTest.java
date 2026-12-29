package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Allowed;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.scenario.ScenarioReport;
import dev.nquangit.corestra.scenario.ScenarioRunner;
import dev.nquangit.corestra.scenario.ScenarioSetup;
import dev.nquangit.corestra.ui.component.SegmentedControl;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static dev.nquangit.corestra.scenario.ScenarioResult.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

/** Reading, choosing and marking the cases of a run. */
class ResultsViewTest {
    static class Host implements ResultsView.Host {
        ScenarioSetup setup = ScenarioSetup.empty();
        final List<String> said = new ArrayList<>();
        @Override public ScenarioSetup setup() { return setup; }
        @Override public void again(List<String> labels) { said.add("again " + labels); }
        @Override public void mustRefuse(List<ScenarioResult> rows, boolean on) { said.add("refuse " + on + " " + rows.stream().map(ScenarioResult::label).toList()); }
        @Override public void allow(List<ScenarioResult> rows) { said.add("allow " + rows.stream().map(ScenarioResult::label).toList()); }
        @Override public void noLongerAllowed(List<ScenarioResult> rows) { said.add("not " + rows.stream().map(ScenarioResult::label).toList()); }
        @Override public void saveReport() { }
        @Override public void openInManual(ScenarioResult row) { said.add("manual " + row.label()); }
    }

    private static ScenarioResult row(int number, String label, ScenarioResult.Verdict verdict, String... findings) {
        return new ScenarioResult(number, label, label.equals("Normal run") ? "" : "SKIP:" + number, verdict, List.of(label + " happened"), List.of(), List.of(), 0, List.of(findings), "");
    }
    private static final List<ScenarioResult> ROWS = List.of(row(1, "Normal run", OK), row(2, "Skip A", CHECK, "a"), row(3, "Skip B", PROVEN, "b"), row(4, "Skip C", OK), row(5, "Skip D", CHECK));

    private static ResultsView view(Host host) {
        ResultsView view = new ResultsView(null, host);
        view.begin("Pay", "", Map.of("Skip A", CHECK));
        view.add(ROWS);
        view.finish(new ScenarioRunner.Summary(ScenarioRunner.End.DONE, 5, 9, ""), 0);
        return view;
    }

    /** Items of the row menu; "-" before the ones that are greyed out. */
    private static List<String> menu(ResultsView view) {
        JPopupMenu menu = view.actions.menu();
        List<String> items = new ArrayList<>();
        for (Component each : menu.getComponents()) if (each instanceof JMenuItem item) items.add((item.isEnabled() ? "" : "-") + item.getText());
        return items;
    }
    private static void click(ResultsView view, String text) {
        for (Component each : view.actions.menu().getComponents()) if (each instanceof JMenuItem item && item.getText().equals(text)) { item.doClick(); return; }
        fail(text + " in " + menu(view));
    }
    /** Chooses rows by case number, the last one last. */
    private static void choose(ResultsView view, int... numbers) {
        view.table.clearSelection();
        for (int number : numbers) for (int i = 0; i < view.table.getRowCount(); i++) if (view.table.getValueAt(i, 0).equals(number)) view.table.addRowSelectionInterval(i, i);
    }
    private static List<Object> numbers(ResultsView view) { List<Object> out = new ArrayList<>(); for (int i = 0; i < view.table.getRowCount(); i++) out.add(view.table.getValueAt(i, 0)); return out; }

    @Test void anAllowedFindingIsMarkedCountedAndFoundAgain() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Host host = new Host(); ResultsView view = view(host);
            JLabel count = ScenariosPanelTest.find(view, JLabel.class, label -> label.getText() != null && label.getText().startsWith("Run "));
            assertFalse(count.getText().contains("allowed"));
            host.setup = host.setup.withAllowed(List.of(Allowed.of(ROWS.get(1), "staff may")));
            view.judgeAgain();
            assertTrue(count.getText().endsWith(" · 1 allowed"), count.getText());
            assertEquals(List.of(3, 5, 1, 2, 4), numbers(view));
            assertEquals("OK · allowed", ScenarioReport.words((ScenarioResult) view.table.getValueAt(3, 2)));
            assertTrue(view.table.getValueAt(3, 3).toString().startsWith("Allowed by you: staff may; Skip A happened"));
            assertEquals(CHECK, view.rows().get(1).verdict(), "what the run gave is kept");

            @SuppressWarnings("unchecked") SegmentedControl<Object> filter = ScenariosPanelTest.find(view, SegmentedControl.class, any -> true);
            filter.setSelected(filter.values().getLast());
            assertEquals(List.of(2), numbers(view));
            choose(view, 2);
            assertTrue(menu(view).contains("No longer allowed"));
            assertFalse(menu(view).stream().anyMatch(item -> item.startsWith("Allowed here") || item.contains("Burp issue")), menu(view).toString());
            click(view, "No longer allowed");
            assertEquals(List.of("not [Skip A]"), host.said);
            host.setup = ScenarioSetup.empty(); view.judgeAgain();
            assertEquals(5, view.table.getRowCount(), "an empty filter would hide everything");
        });
    }

    @Test void undoTakesBackOnlyItsOwnStep() {
        assertEquals(List.of("a", "c"), TestsPage.undone(List.of("a"), List.of("a", "b"), List.of("a", "b", "c")));
        assertEquals(List.of("c", "a"), TestsPage.undone(List.of("a"), List.of(), List.of("c")));
        assertEquals(List.of("a"), TestsPage.undone(List.of("a"), List.of("a", "b"), List.of("a")), "already gone");
    }

    @Test void severalCasesAreActedOnTogether() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Host host = new Host(); ResultsView view = view(host);
            choose(view, 1, 2, 3);
            assertNotNull(ScenariosPanelTest.find(view, JLabel.class, label -> "3 selected".equals(label.getText()) && label.isVisible()));
            assertTrue(menu(view).containsAll(List.of("Run 3 selected cases again", "These 2 must be refused", "Allow 2 findings here…", "-Send to Repeater (one case at a time)", "-Open in Manual Testing… (one case at a time)", "-Create Burp issue… (one case at a time)", "Add to Organizer")), menu(view).toString());
            click(view, "Run 3 selected cases again"); click(view, "These 2 must be refused"); click(view, "Allow 2 findings here…");
            assertEquals(List.of("again [Skip B, Skip A, Normal run]", "refuse true [Skip B, Skip A]", "allow [Skip B, Skip A]"), host.said);
            assertNotNull(ScenariosPanelTest.find(view, JLabel.class, label -> "Skip B".equals(label.getText())), "the case chosen last is shown");

            view.add(List.of(row(6, "Again: Skip C", OK)));
            assertEquals(3, view.table.getSelectedRowCount(), "a new row leaves the choice alone");
            view.table.getActionMap().get("selectAll").actionPerformed(new java.awt.event.ActionEvent(view.table, 0, ""));
            assertEquals(6, view.table.getSelectedRowCount());
        });
    }

    @Test void aFindingThatIsNotKnownCannotBeAllowedAndTheMenuSaysWhy() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ResultsView view = view(new Host());
            choose(view, 5);
            assertTrue(menu(view).contains("-Allowed here… (run this case again first)"), menu(view).toString());
            choose(view, 4);
            assertFalse(menu(view).stream().anyMatch(item -> item.contains("llow")), menu(view).toString());
            choose(view, 1);
            assertFalse(menu(view).contains("This must be refused"));
        });
    }

    @Test void aLongAnswerIsNotCalledTheSameWhenOnlyItsBeginningWasCompared() throws Exception {
        String head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n", fields = java.util.stream.IntStream.range(0, 2500).mapToObj(i -> "\"f" + i + "\":1").collect(java.util.stream.Collectors.joining(","));
        java.util.function.Function<String, ScenarioResult.Sent> sent = role -> new ScenarioResult.Sent("1 Pay", "me", 200, "GET / HTTP/1.1\r\n\r\n", head + "{" + fields + ",\"role\":\"" + role + "\"}", "", false, "https://a.test", "", 1, 1, "", "pay");
        ResultsView[] view = new ResultsView[1];
        SwingUtilities.invokeAndWait(() -> {
            view[0] = new ResultsView(null, new Host());
            view[0].begin("Pay", "", Map.of());
            view[0].add(List.of(new ScenarioResult(1, "Normal run", "", OK, List.of("ok"), List.of(), List.of(sent.apply("user")), 0), new ScenarioResult(2, "Skip A", "SKIP:a", CHECK, List.of("x"), List.of(), List.of(sent.apply("admin")), 0)));
            choose(view[0], 2);
            javax.swing.JTabbedPane tabs = ScenariosPanelTest.find(view[0], javax.swing.JTabbedPane.class, any -> any.indexOfTab("Vs normal run") >= 0);
            tabs.setSelectedIndex(tabs.indexOfTab("Vs normal run"));
        });
        NormalDiffView diff = ScenariosPanelTest.find(view[0], NormalDiffView.class, any -> true);
        ScenariosPanelTest.until(() -> !diff.caption.getText().equals("Comparing…"));
        assertEquals("Case 1, “Normal run”, step 1 Pay: no difference in what was compared. Only the first 2000 fields were compared, not the rest", diff.caption.getText());
    }

    @Test void anAnswerIsComparedWithTheOneOfTheNormalRun() throws Exception {
        java.util.function.BiFunction<String, String, ScenarioResult.Sent> sent = (body, date) -> new ScenarioResult.Sent("1 Pay", "me", 200, "GET / HTTP/1.1\r\n\r\n",
                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n" + body.replace("}", ",\"createdAt\":\"" + date + "\"}"), "", false, "https://a.test", "", 1, 1, "", "pay");
        ResultsView[] view = new ResultsView[1];
        SwingUtilities.invokeAndWait(() -> {
            view[0] = new ResultsView(null, new Host());
            view[0].begin("Pay", "", Map.of());
            view[0].add(List.of(new ScenarioResult(1, "Normal run", "", OK, List.of("ok"), List.of(), List.of(sent.apply("{\"total\":10,\"id\":1}", "a")), 0),
                    new ScenarioResult(2, "Skip A", "SKIP:a", CHECK, List.of("x"), List.of(), List.of(sent.apply("{\"total\":0,\"id\":1}", "b")), 0)));
            choose(view[0], 2);
            javax.swing.JTabbedPane tabs = ScenariosPanelTest.find(view[0], javax.swing.JTabbedPane.class, any -> any.indexOfTab("Vs normal run") >= 0);
            tabs.setSelectedIndex(tabs.indexOfTab("Vs normal run"));
        });
        NormalDiffView diff = ScenariosPanelTest.find(view[0], NormalDiffView.class, any -> true);
        ScenariosPanelTest.until(() -> !diff.caption.getText().equals("Comparing…"));
        assertEquals("Case 1, “Normal run”, step 1 Pay: 1 difference. 1 more ignored, by the ignore rules of Manual Testing › Compare and Project › Ignored fields", diff.caption.getText());
        SwingUtilities.invokeAndWait(() -> {
            javax.swing.JTable table = ScenariosPanelTest.find(diff, javax.swing.JTable.class, any -> true);
            assertEquals("Normal run", table.getColumnName(2));
            assertEquals("10", table.getValueAt(0, 2)); assertEquals("0", table.getValueAt(0, 3));
            choose(view[0], 1);
            assertTrue(diff.caption.getText().startsWith("This is the normal run itself"));
            assertFalse(table.isShowing() || ScenariosPanelTest.find(diff, dev.nquangit.corestra.ui.component.ResponseDiffTable.class, any -> true).isVisible());
        });
    }
}
