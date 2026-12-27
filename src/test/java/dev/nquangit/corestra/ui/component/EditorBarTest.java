package dev.nquangit.corestra.ui.component;

import org.junit.jupiter.api.Test;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import java.awt.BorderLayout;
import java.awt.Font;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EditorBarTest {
    @Test
    void bothBarsHoldTheHigherContentAtEveryFontSize() {
        for (int size = 11; size <= 28; size++) {
            JComboBox<String> view = new JComboBox<>(new String[]{"Template"});
            view.setFont(new Font(Font.DIALOG, Font.PLAIN, size));
            EditorBar request = new EditorBar(new BorderLayout()), response = new EditorBar(new BorderLayout());
            request.add(view);
            response.add(new JLabel("Response"));
            EditorBar.pair(request, response);

            assertTrue(request.getPreferredSize().height >= view.getPreferredSize().height, "font " + size);
            assertEquals(request.getPreferredSize().height, response.getPreferredSize().height, "font " + size);
        }
    }
}
