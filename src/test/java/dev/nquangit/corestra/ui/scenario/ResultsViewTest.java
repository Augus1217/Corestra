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
        @Override public void newTest(List<ScenarioResult> rows) { said.add("new " + rows.stream().map(ScenarioResult::number).toList()); }
        @Override public void saveCsv(String csv, int rows) { said.add(rows + " rows\n" + csv); }
        boolean reads = true;
        @Override public boolean reads(String list) { return reads; }
        @Override public void keep(String list, List<String> values) { said.add("keep " + list + values); }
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

    private static ScenarioResult.Sent sent(int status, String answer) { return new ScenarioResult.Sent("1 Pay", "me", status, "GET / HTTP/1.1\r\n\r\n", "", "", false, "https://a.test", answer, 1, 1, "", "pay"); }
    /** One case per value; every third one is refused. */
    private static ScenarioResult tried(int number, String value) {
        boolean refused = number % 3 == 0;
        return new ScenarioResult(number, "id = " + value, "", OBSERVED, List.of(refused ? "Refused (403)" : "Accepted (200)"), List.of(), List.of(sent(refused ? 403 : 200, refused ? "refused: 403" : "accepted: 200")), 0, List.of(), "", Map.of("id", value));
    }
    private static ResultsView many(Host host, int rows) {
        ResultsView view = new ResultsView(null, host);
        view.begin("Ids", "", Map.of());
        view.add(List.of(new ScenarioResult(1, "Normal run", "", OK, List.of("The unchanged flow works"), List.of(), List.of(sent(200, "accepted: 200")), 0)));
        view.add(java.util.stream.IntStream.rangeClosed(2, rows).mapToObj(i -> tried(i, String.valueOf(1000 - i))).toList());
        view.finish(new ScenarioRunner.Summary(ScenarioRunner.End.DONE, rows, rows, ""), 0);
        return view;
    }
    private static List<String> columns(ResultsView view) { return java.util.stream.IntStream.range(0, view.table.getColumnCount()).mapToObj(view.table::getColumnName).toList(); }
    private static String segments(ResultsView view) {
        SegmentedControl<?> filter = ScenariosPanelTest.find(view, SegmentedControl.class, any -> true);
        return java.util.Arrays.stream(filter.getComponents()).map(each -> ((AbstractButton) each).getText()).collect(java.util.stream.Collectors.joining(" | "));
    }

    @Test void eachListHasAColumnAndTheAnswersFilter() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Host host = new Host(); ResultsView view = many(host, 20);
            assertEquals(List.of("#", "id", "Answer", "Result", "What happened"), columns(view));
            assertEquals("All 20 | Findings 0 | Changed | Allowed", segments(view), "observed is no finding");
            assertEquals(List.of(1, "", "200"), java.util.stream.IntStream.range(0, 3).mapToObj(i -> view.table.getValueAt(0, i)).toList());
            assertEquals("Normal run. The unchanged flow works", view.table.getValueAt(0, 4), "it has no value: its name is said here");
            assertEquals(List.of(2, "998", "200"), java.util.stream.IntStream.range(0, 3).mapToObj(i -> view.table.getValueAt(1, i)).toList());
            assertEquals(List.of("200", "403"), java.util.Arrays.stream(view.answerChips.getComponents()).map(each -> ((AbstractButton) each).getText().split(" · ")[0]).toList());
            ((AbstractButton) view.answerChips.getComponent(1)).doClick();
            assertEquals(List.of(3, 6, 9, 12, 15, 18), numbers(view));
            assertEquals("6 of 20", view.find.countText());
            view.find.setText("99");
            assertEquals(List.of(3, 6, 9), numbers(view), "997, 994, 991");
            view.find.setText("nothing like it");
            assertEquals(0, view.table.getRowCount());
            AbstractButton all = ScenariosPanelTest.find(view, AbstractButton.class, each -> "Show all".equals(each.getText()));
            assertTrue(all.getParent().isVisible()); all.doClick();
            assertEquals(20, view.table.getRowCount()); assertEquals("", view.find.getText()); assertEquals(List.of(), view.answerChips.getValues());
            view.find.setText("refused");
            assertEquals(6, view.table.getRowCount(), "how the answer was read, and the reasons");
            view.selectResult(2);
            assertEquals(20, view.table.getRowCount(), "a case that is opened is never hidden");
            ResultsView few = many(host, 5);
            assertFalse(few.find.isVisible()); assertFalse(few.answerChips.getParent().isVisible());
        });
    }

    @Test void aHeaderSortsBothWaysAndThenAsUsual() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ResultsView view = many(new Host(), 5);
            view.add(List.of(tried(6, "a"), tried(7, "10")));
            choose(view, 3);
            List<Object> usual = numbers(view);
            view.table.getRowSorter().toggleSortOrder(1);
            assertEquals(List.of(7, 5, 4, 3, 2, 6, 1), numbers(view), "10 before 995, then texts, no value last");
            assertEquals(3, view.table.getValueAt(view.table.getSelectedRow(), 0));
            assertEquals(javax.swing.SortOrder.ASCENDING, view.table.getRowSorter().getSortKeys().getFirst().getSortOrder());
            view.table.getRowSorter().toggleSortOrder(1);
            assertEquals(List.of(6, 2, 3, 4, 5, 7, 1), numbers(view));
            view.add(List.of(tried(8, "996")));
            assertEquals(List.of(6, 2, 3, 4, 8, 5, 7, 1), numbers(view), "a new row takes its place");
            view.table.getRowSorter().toggleSortOrder(1);
            usual.add(8);
            assertEquals(usual, numbers(view)); assertTrue(view.table.getRowSorter().getSortKeys().isEmpty());
        });
    }

    @Test void chosenValuesBecomeATestAndTheRowsATable() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Host host = new Host(); ResultsView view = many(host, 5);
            view.add(List.of(new ScenarioResult(6, "id = \"a, b\", Skip 1", "", CHECK, List.of("Said \"no\"", "two"), List.of(), List.of(), 0, List.of(), "", Map.of("id", "a, b"))));
            assertEquals(List.of("#", "id", "Case", "Answer", "Result", "What happened"), columns(view), "a change of the flow beside the value has a column");
            choose(view, 1);
            assertFalse(menu(view).stream().anyMatch(item -> item.startsWith("New test") || item.startsWith("Copy value")), menu(view).toString());
            choose(view, 1, 4, 3);
            assertTrue(menu(view).containsAll(List.of("Run 3 selected cases again", "New test with these 2 values…", "Copy values", "Save as CSV…")), menu(view).toString());
            click(view, "New test with these 2 values…"); click(view, "Save as CSV…");
            assertEquals("new [3, 4]", host.said.get(0));
            assertTrue(host.said.get(1).startsWith("6 rows\n#,id,Case,Answer,Result,What happened\r\n6,\"\"\"a, b\"\"\",Skip 1,,Check,\"Said \"\"no\"\"; two\"\r\n1,,Normal run,200,OK,The unchanged flow works\r\n"), host.said.get(1));
        });
    }

    @Test void aListReadFromAFunctionIsNamedWithWhatChanged() throws Exception {
        String text = "each(list_orders.ids as other)";
        long at = java.time.ZonedDateTime.of(2025, 12, 30, 9, 0, 0, 0, java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        var before = new dev.nquangit.corestra.scenario.ScenarioRun.Lists(at, Map.of(text, List.of("1", "2")));
        assertEquals("list_orders.ids as other: 3 values · 2 new · 1 gone since 30 Dec", ResultsView.listLine(text, List.of("2", "3", "4"), before));
        assertEquals("list_orders.ids as other: 2 values · nothing new or gone since 30 Dec", ResultsView.listLine(text, List.of("2", "1"), before));
        assertEquals("list_orders.ids: the first 1 value", ResultsView.listLine("each(list_orders.ids up to 1)", List.of("2"), before));
        SwingUtilities.invokeAndWait(() -> {
            Host host = new Host(); ResultsView view = many(host, 3);
            assertFalse(view.lists.isVisible());
            view.showLists(Map.of(text, List.of("998", "3")), before);
            assertTrue(view.lists.isVisible());
            ScenariosPanelTest.find(view.lists, AbstractButton.class, each -> "Keep these values".equals(each.getText())).doClick();
            assertEquals(List.of("keep " + text + "[998, 3]"), host.said);
            host.reads = false; view.refreshLists();
            assertNull(ScenariosPanelTest.find(view.lists, AbstractButton.class, each -> "Keep these values".equals(each.getText())), "the test does not read it any more");
        });
    }

    @Test void tenThousandRowsDoNotHoldTheWindowUp() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ResultsView view = new ResultsView(null, new Host());
            view.setSize(1200, 700); layout(view);
            view.begin("Ids", "", Map.of());
            view.add(List.of(tried(1, "value 1"))); // the classes are loaded
            long start = System.nanoTime(), worst = 0;
            for (int block = 0; block < 100; block++) {
                int from = block * 100;
                long one = System.nanoTime();
                view.add(java.util.stream.IntStream.rangeClosed(from + 1, from + 100).mapToObj(i -> tried(i, "value " + i)).toList());
                view.judged();
                worst = Math.max(worst, System.nanoTime() - one);
            }
            long added = System.nanoTime() - start;
            view.finish(new ScenarioRunner.Summary(ScenarioRunner.End.DONE, 10_000, 10_000, ""), 0);
            start = System.nanoTime(); view.find.setText("value 99"); long filtered = System.nanoTime() - start;
            assertEquals(111, view.table.getRowCount());
            view.find.setText("");
            start = System.nanoTime(); view.table.getRowSorter().toggleSortOrder(1); long sorted = System.nanoTime() - start;
            view.table.selectAll();
            start = System.nanoTime(); view.judgeAgain(); long all = System.nanoTime() - start;
            assertEquals(10_000, view.table.getSelectedRowCount());
            String times = "added " + added / 1_000_000 + " ms, slowest block " + worst / 1_000_000 + ", filtered " + filtered / 1_000_000 + ", sorted " + sorted / 1_000_000 + ", refreshed with all chosen " + all / 1_000_000;
            System.out.println("10,000 rows: " + times);
            assertTrue(added < 10_000_000_000L && filtered < 2_000_000_000L && sorted < 2_000_000_000L && all < 2_000_000_000L, times); // far above what it takes, for a busy build machine
        });
    }
    private static void layout(java.awt.Container parent) { parent.doLayout(); for (Component each : parent.getComponents()) if (each instanceof java.awt.Container child) layout(child); }

    @Test void rowsThatArriveAboveDoNotMoveWhatIsRead() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ResultsView view = many(new Host(), 200);
            view.setSize(1200, 700); layout(view);
            javax.swing.JViewport port = (javax.swing.JViewport) view.table.getParent();
            port.setViewPosition(new java.awt.Point(0, view.table.getRowHeight() * 50 + 3));
            Object first = view.table.getValueAt(50, 0);
            view.add(List.of(row(201, "Skip A", PROVEN), row(202, "Skip B", CHECK)));
            assertEquals(view.table.getRowHeight() * 52 + 3, port.getViewPosition().y);
            assertEquals(first, view.table.getValueAt(view.table.rowAtPoint(port.getViewPosition()), 0));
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
