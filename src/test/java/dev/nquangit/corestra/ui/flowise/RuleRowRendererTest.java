package dev.nquangit.corestra.ui.flowise;

import dev.nquangit.corestra.ui.component.SwitchBox;
import org.junit.jupiter.api.Test;

import javax.swing.JTable;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;

import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleRowRendererTest {
    @Test
    void theSwitchIsWholeAndClickableAtEveryFontSize() {
        for (int size = 11; size <= 24; size++) {
            JTable table = new JTable(1, 1);
            table.setFont(new Font(Font.DIALOG, Font.PLAIN, size));
            RuleRowRenderer renderer = new RuleRowRenderer();
            Component row = renderer.getTableCellRendererComponent(table,
                    new RuleRowRenderer.Row("rule", "JSON username = {{credentials.username}}", true, false, false, null, null), false, false, 0, 0);
            row.setSize(200, renderer.rowHeight(table));
            layout(row);

            Component box = find(row);
            assertTrue(box.getWidth() >= box.getPreferredSize().width, "font " + size + ": " + box.getWidth() + " of " + box.getPreferredSize().width);
            assertTrue(RuleRowRenderer.checkWidth(table) >= box.getParent().getX() + box.getX() + box.getWidth(), "font " + size + ": the right end takes a click");
        }
    }

    private static void layout(Component component) {
        component.doLayout();
        if (component instanceof Container container) for (Component child : container.getComponents()) layout(child);
    }

    private static Component find(Component component) {
        if (component instanceof SwitchBox) return component;
        if (component instanceof Container container) for (Component child : container.getComponents()) {
            Component found = find(child);
            if (found != null) return found;
        }
        return null;
    }
}
