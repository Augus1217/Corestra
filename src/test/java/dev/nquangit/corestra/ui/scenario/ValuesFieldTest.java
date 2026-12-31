package dev.nquangit.corestra.ui.scenario;

import org.junit.jupiter.api.Test;

import java.awt.datatransfer.StringSelection;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ValuesFieldTest {
    @Test
    void everyPastedLineIsOneValue() {
        assertEquals("500, 1000, 5000", ValuesField.list("500\r\n1000\r\n5000\r\n"));
        assertEquals("\"1,000\", \"1..5\", \" x\", 7", ValuesField.list("1,000\n1..5\n x\n\n7"));
        assertEquals("'say \"hi\", you', it's, null, {\"a\": 1, \"b\": 2}", ValuesField.list("say \"hi\", you\nit's\nnull\n{\"a\": 1, \"b\": 2}"));
        assertEquals("{{a}}, \"{{a}}, {{b}}\"", ValuesField.list("{{a}}\n{{a}}, {{b}}"));
        assertEquals("1,000", ValuesField.list("1,000\n"), "one line is no list");
        assertEquals("1,000", ValuesField.list("1,000"));
    }

    @Test
    void theFieldPastesAListAndCountsIt() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            ValuesField field = new ValuesField("7", 10);
            assertEquals("", field.says());
            field.selectAll();
            field.getTransferHandler().importData(new javax.swing.TransferHandler.TransferSupport(field, new StringSelection("500\n1000\n5000")));
            assertEquals("500, 1000, 5000", field.getText());
            assertEquals("3 values", field.says());
            field.setText("1..3\n5");
            assertEquals("1..3, 5", field.getText(), "stored lines keep what they mean");
            assertEquals("4 values", field.says());
        });
    }
}
