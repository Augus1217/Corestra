package dev.nquangit.corestra.ui.scenario;

import org.junit.jupiter.api.Test;

import java.awt.datatransfer.StringSelection;
import java.util.List;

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

    /** What a tester pastes is what is sent, whatever quotes, brackets and commas are in it. */
    @Test
    void everyPastedLineIsSentAsItIs() {
        List<String> lines = List.of("\"><script>alert('1')</script>", "'; DROP TABLE x; -- \"", "\"abc\"", "'abc'", "long(5)", "rounding(1, 2, 3)", "1..5", "a, b", "((", "\"", "''", "O'Neil",
                "{\"a\": \"(\"}", " x ", "1,000", "007", "1e3", "null", "7*7", "{{7*7}}", "'\"><img src=x onerror=alert(\"1\")>");
        assertEquals(lines, sent(ValuesField.list(String.join("\n", lines))));
        List<String> many = java.util.stream.IntStream.range(0, 1000).mapToObj(i -> "{" + i + "\"'").toList();
        assertEquals(many, sent(ValuesField.list(String.join("\n", many))));
    }

    @Test
    void jsonOrXmlOverSeveralLinesIsOneValue() {
        String json = "{\n  \"amount\": 5,\n  \"to\": \"A\"\n}", xml = "<pay to=\"it's\">\n  <amount>5, 6</amount>\n</pay>";
        assertEquals(List.of(json), sent(ValuesField.list(json)));
        assertEquals(List.of(json, "[1,\n2]", "7"), sent(ValuesField.list(json + ",\r\n[1,\r\n2]\r\n7\r\n")));
        assertEquals(List.of(xml), sent(ValuesField.list(xml)));
        assertEquals(List.of("<b>1</b>", "<b>2</b>"), sent(ValuesField.list("<b>1</b>\n<b>2</b>")));
        assertEquals(List.of("{", "[x"), sent(ValuesField.list("{\n[x")));
    }

    private static List<String> sent(String list) { return dev.nquangit.corestra.scenario.ScenarioPlannerValues.of(list); }

    /** An input that is no list keeps its line breaks, and so does a value inside a list. */
    @Test
    void aStoredValueComesBackAsItWas() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            for (String text : List.of("{\n  \"amount\": 5\n}", "a\nb, c", "1\n2")) {
                assertEquals(text, new ValuesField(text, 10, false).getText());
                ValuesField field = new ValuesField("", 10, false);
                field.replaceSelection(text + "\r\n");
                assertEquals(text, field.getText());
            }
            assertEquals("\"a\nb\", c", new ValuesField("\"a\nb\", c", 10, true).getText());
            assertEquals("1, {\"a\":\n2}", new ValuesField("1\n{\"a\":\n2}\n", 10, true).getText());
        });
    }

    @Test
    void theFieldPastesAListAndCountsIt() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            ValuesField field = new ValuesField("7", 10, true);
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
