package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFolder;
import dev.nquangit.corestra.ui.component.UiPalette;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScenarioLibraryTest {
    @Test
    void everyBundledTemplateGetsThePictureOfWhatItDoes() {
        Map<String, ScenarioKind> kinds = new ScenarioFolder(Path.of("no-such-folder")).list().stream()
                .collect(Collectors.toMap(entry -> entry.scenario().name(), entry -> ScenarioKind.of(entry.scenario())));
        assertEquals(Map.of("Break the flow", ScenarioKind.FLOW, "Swap people", ScenarioKind.PEOPLE, "Odd amounts", ScenarioKind.VALUES,
                "Currency rounding", ScenarioKind.VALUES, "Same request at once", ScenarioKind.TOGETHER, "Find a loop that pays", ScenarioKind.ORDERS), kinds);
        assertEquals(ScenarioKind.BROKEN, ScenarioKind.of(null));
        assertEquals(ScenarioKind.EMPTY, ScenarioKind.of(Scenario.create("s", "New")));
    }

    @Test
    void missingFunctionsHideAnOldResultAndRunningHidesBoth() {
        ScenarioLibrary library = new ScenarioLibrary(entry -> { });
        ScenarioFolder.Entry entry = new ScenarioFolder.Entry(Path.of("s.yaml"), "", Scenario.create("s", "Mine"), "", 0);
        assertNull(library.shown(entry));
        library.outcome("s", new ScenarioLibrary.Outcome("2 proven", UiPalette.Tone.BAD));
        library.state(Map.of("s", List.of()), null);
        assertEquals("2 proven", library.shown(entry).text());
        library.state(Map.of("s", List.of("transfer", "balance")), null);
        assertEquals("Not set up", library.shown(entry).text());
        assertTrue(library.hint(entry).contains("transfer, balance"), library.hint(entry));
        library.state(Map.of("s", List.of("transfer")), "s");
        assertEquals("Running…", library.shown(entry).text());
    }

    @Test
    void aRowKeepsItsHeightWhenAResultAppears() {
        ScenarioLibrary library = new ScenarioLibrary(entry -> { });
        ScenarioFolder.Entry entry = new ScenarioFolder.Entry(Path.of("s.yaml"), "", Scenario.create("s", "Mine"), "", 0);
        library.show(List.of(entry), null);
        int before = height(library, entry);
        library.outcome("s", new ScenarioLibrary.Outcome("OK", UiPalette.Tone.OK));
        assertEquals(before, height(library, entry));
    }

    private static ScenarioFolder.Entry entry(String id, String group) {
        return new ScenarioFolder.Entry(Path.of(group, id + ".yaml"), group, Scenario.create(id, id), "", 0);
    }

    private static List<String> rows(ScenarioLibrary library) {
        return java.util.stream.IntStream.range(0, library.list.getModel().getSize()).mapToObj(i -> library.list.getCellRenderer()
                .getListCellRendererComponent(library.list, library.list.getModel().getElementAt(i), i, false, false).getAccessibleContext().getAccessibleName()).toList();
    }

    private static void press(ScenarioLibrary library, String key) {
        library.list.getActionMap().get(library.list.getInputMap().get(javax.swing.KeyStroke.getKeyStroke(key))).actionPerformed(null);
    }

    @Test
    void aGroupFoldsByKeyAndByMouseWithoutOpeningAnything() {
        List<String> opened = new java.util.ArrayList<>(), saved = new java.util.ArrayList<>();
        ScenarioLibrary library = new ScenarioLibrary(entry -> opened.add(entry.scenario().id()));
        library.rememberFolds("group:Orders", saved::add);
        ScenarioFolder.Entry a = entry("a", ""), b = entry("b", ""), o = entry("o", "Orders");
        library.show(List.of(a, b, o), a);
        assertEquals(List.of("My scenarios, 2 scenarios, open", "a", "b", "Orders, 1 scenario, folded"), rows(library), "folded as it was left");

        press(library, "LEFT"); // from the scenario to its heading
        assertTrue(library.headingSelected());
        press(library, "LEFT");
        assertEquals(List.of("My scenarios, 2 scenarios, folded", "Orders, 1 scenario, folded"), rows(library));
        library.show(List.of(a, b, o), a); // an autosave
        assertEquals(2, rows(library).size(), "stays folded although the open scenario is inside");
        assertNull(library.selected());
        press(library, "SPACE");
        assertEquals("group:Orders", saved.getLast());

        library.list.setSize(library.list.getPreferredSize());
        library.list.doLayout();
        java.awt.Rectangle orders = library.list.getCellBounds(3, 3);
        library.list.dispatchEvent(new java.awt.event.MouseEvent(library.list, java.awt.event.MouseEvent.MOUSE_PRESSED, 0, java.awt.event.InputEvent.BUTTON1_DOWN_MASK,
                orders.x + 20, orders.y + 5, 1, false, java.awt.event.MouseEvent.BUTTON1));
        assertEquals("o", rows(library).getLast());
        // The rest of a clumsy click: a drag onto a scenario, the release and the click.
        java.awt.Rectangle b0 = library.list.getCellBounds(2, 2);
        for (int id : new int[]{java.awt.event.MouseEvent.MOUSE_DRAGGED, java.awt.event.MouseEvent.MOUSE_RELEASED, java.awt.event.MouseEvent.MOUSE_CLICKED}) {
            library.list.dispatchEvent(new java.awt.event.MouseEvent(library.list, id, 0, java.awt.event.InputEvent.BUTTON1_DOWN_MASK,
                    b0.x + 20, b0.y + 5, 2, false, java.awt.event.MouseEvent.BUTTON1));
        }
        assertEquals(a, library.selected(), "the open scenario stays selected");
        assertEquals(List.of(), opened, "folding opens no scenario");

        library.foldAll(true);
        library.outcome("o", new ScenarioLibrary.Outcome("1 broken", UiPalette.Tone.BAD));
        assertEquals("Orders, 1 scenario, folded, 1 with a broken rule", rows(library).getLast(), "a fold does not hide a finding");
        library.show(List.of(a, b, o), o); // opened from elsewhere
        assertEquals(o, library.selected());
        assertEquals("o, 1 broken", rows(library).getLast());
    }

    @Test
    void aLongListIsFilteredAndItsFoldsStayAsTheyWere() {
        ScenarioLibrary library = new ScenarioLibrary(entry -> { });
        List<String> saved = new java.util.ArrayList<>();
        library.rememberFolds("group:Orders", saved::add);
        List<ScenarioFolder.Entry> many = new java.util.ArrayList<>(java.util.stream.IntStream.range(0, 14).mapToObj(i -> entry("s" + i, "")).toList());
        library.show(many, many.getFirst());
        assertFalse(library.filter.isVisible(), "short lists need none");
        ScenarioFolder.Entry order = entry("refund", "Orders");
        many.add(order);
        library.show(many, many.getFirst());
        assertTrue(library.filter.isVisible());
        List<String> unfiltered = rows(library);

        library.filter.setText("REF");
        assertEquals(List.of("Orders, 1 scenario, open", "refund"), rows(library), "a match in a folded group shows");
        assertEquals("1 of 15", library.filter.countText());
        library.filter.setText("s1");
        assertNull(library.list.getSelectedValue(), "the open scenario is hidden: nothing else stands for it");
        library.filter.setText("REF");
        library.list.setSelectedIndex(0);
        press(library, "SPACE");
        assertEquals(2, rows(library).size(), "folding waits until the filter is gone");
        library.filter.setText("orders");
        assertEquals(2, rows(library).size(), "the group counts as well");
        library.filter.setText("zzz");
        javax.swing.JLabel hidden = ScenariosPanelTest.find(library.view, javax.swing.JLabel.class, label -> "15 hidden by the filter".equals(label.getText()));
        assertTrue(hidden.getParent().isVisible());
        ScenariosPanelTest.find(library.view, javax.swing.JButton.class, button -> "Show all".equals(button.getText())).doClick();
        assertEquals(unfiltered, rows(library));
        assertEquals(List.of(), saved);
        assertEquals(many.getFirst(), library.selected(), "the open scenario is selected again");

        library.filter.setText("s1");
        library.begun();
        ScenarioFolder.Entry fresh = entry("fresh", "");
        many.add(fresh);
        library.show(many, fresh);
        assertEquals(fresh, library.selected(), "what was just opened is never hidden");
        library.filter.setText("s1");
        library.show(many.subList(0, 3), many.getFirst());
        assertFalse(library.filter.isVisible());
        assertEquals(4, rows(library).size(), "no filter without its field");
    }

    @Test
    void renamingTheOpenScenarioDoesNotHideItBehindTheFilter() {
        ScenarioLibrary library = new ScenarioLibrary(entry -> { });
        List<ScenarioFolder.Entry> many = new java.util.ArrayList<>(java.util.stream.IntStream.range(0, 15).mapToObj(i -> entry("refund" + i, "")).toList());
        library.show(many, many.get(3));
        library.filter.setText("refund");
        ScenarioFolder.Entry renamed = new ScenarioFolder.Entry(many.get(3).path(), "", Scenario.create("refund3", "Voucher"), "", 1);
        many.set(3, renamed);
        library.show(many, renamed);
        assertEquals(renamed, library.selected());
        library.filter.setText("refund");
        library.show(many, renamed); // an autosave, while the user looks for another one
        assertEquals("refund", library.filter.getText(), "a filter typed since then stays");

        library.filter.setText("refund7");
        library.show(many, many.get(7));
        library.show(many, null); // it was deleted; the folder is read again
        many.remove(7);
        library.show(many, many.getFirst());
        assertEquals(many.getFirst(), library.selected(), "what is opened instead is not hidden either");
    }

    @Test
    void aFileIsFoundByItsPathAndNotByItsId() {
        ScenarioLibrary library = new ScenarioLibrary(entry -> { });
        ScenarioFolder.Entry first = new ScenarioFolder.Entry(Path.of("a.yaml"), "", Scenario.create("x", "First"), "", 0),
                second = new ScenarioFolder.Entry(Path.of("Shop", "b.yaml"), "Shop", Scenario.create("x", "Second"), "Duplicate scenario id x", 0);
        library.rememberFolds("group:Shop", value -> { });
        library.show(List.of(first, second), first);
        library.show(List.of(first, second), second);
        assertEquals(second, library.selected(), "another file was opened, so its group opens");
        ScenarioFolder.Entry saved = new ScenarioFolder.Entry(second.path(), "Shop", Scenario.create("x", "Second, longer"), "", 9);
        library.show(List.of(first, second), saved);
        assertEquals(second, library.selected(), "listed a moment before it was saved, still the same file");
    }

    @Test
    void aLongGroupNameStopsBeforeItsCount() {
        ScenarioLibrary library = new ScenarioLibrary(entry -> { });
        String group = "Everything about refunds, vouchers and gift cards of the shop";
        ScenarioFolder.Entry entry = entry("a", group);
        library.show(List.of(entry), entry);
        library.list.setSize(240, 400);
        java.awt.Container row = (java.awt.Container) library.list.getCellRenderer().getListCellRendererComponent(library.list, library.list.getModel().getElementAt(0), 0, false, false);
        row.setSize(240, row.getPreferredSize().height);
        layout(row);
        javax.swing.JLabel name = ScenariosPanelTest.find(row, javax.swing.JLabel.class, label -> group.equals(label.getText()));
        javax.swing.JLabel count = ScenariosPanelTest.find(row, javax.swing.JLabel.class, label -> "1".equals(label.getText()));
        assertTrue(name.getX() + name.getWidth() <= count.getParent().getX(), name.getBounds() + " and " + count.getParent().getBounds());
        assertTrue(((javax.swing.JComponent) row).getToolTipText().contains("gift cards"), "the whole name on hover");
    }

    private static void layout(java.awt.Container root) {
        root.doLayout();
        for (java.awt.Component child : root.getComponents()) if (child instanceof java.awt.Container container) layout(container);
    }

    @Test
    void aListFilledBeforeItIsShownStartsAtItsTop() {
        ScenarioLibrary library = new ScenarioLibrary(entry -> { });
        javax.swing.JScrollPane scroll = new javax.swing.JScrollPane(library.list);
        List<ScenarioFolder.Entry> many = java.util.stream.IntStream.range(0, 40).mapToObj(i -> entry("s" + i, "")).toList();
        library.show(many, many.get(1)); // read while another tab is on screen
        scroll.setSize(300, 400);
        scroll.doLayout();
        scroll.getViewport().doLayout();
        assertEquals(0, scroll.getViewport().getViewPosition().y, "the heading and the first rows stay in sight");
        library.show(many, many.get(39));
        assertTrue(scroll.getViewport().getViewPosition().y > 0, "a row further down is brought into view");
    }

    @Test
    void aNewScenarioShowsAlthoughItsGroupIsFolded() {
        ScenarioLibrary library = new ScenarioLibrary(entry -> { });
        library.rememberFolds("group:", value -> { });
        ScenarioFolder.Entry a = entry("a", ""), fresh = entry("fresh", "");
        library.show(List.of(a), a);
        library.begun();
        library.show(List.of(a), null); // open, no file yet
        assertEquals(1, rows(library).size());
        library.show(List.of(a, fresh), fresh); // the autosave
        assertEquals(fresh, library.selected());
    }

    @Test
    void aScenarioJustBegunIsFirstInItsGroup() {
        ScenarioFolder.Entry done = new ScenarioFolder.Entry(Path.of("a.yaml"), "", Scenario.create("a", "A").withRun(List.of(Scenario.Block.repeat("2", List.of()))), "", 0);
        ScenarioFolder.Entry begun = new ScenarioFolder.Entry(Path.of("z.yaml"), "", Scenario.create("z", "Z"), "", 0);
        assertEquals(List.of(begun, done), java.util.stream.Stream.of(done, begun).sorted(ScenarioFolder.ORDER).toList());
    }

    private static int height(ScenarioLibrary library, ScenarioFolder.Entry entry) {
        return library.list.getCellRenderer().getListCellRendererComponent(library.list, entry, 0, false, false).getPreferredSize().height;
    }
}
