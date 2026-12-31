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
                "{\"a\": \"(\"}", " x ", "1,000", "007", "1e3", "null", "7*7", "{{7*7}}", "'\"><img src=x onerror=alert(\"1\")>",
                "1) OR (1=1", "1)) OR ((1=1", "admin", "' OR ''='", "\" OR \"\"=\"", "'||''||'", "\"it's\"", "\"\"\"'", "'''\"", "]{", "{{a}} (", "it's \"\"\"x\"\"\"");
        assertEquals(lines, sent(ValuesField.list(String.join("\n", lines))));
        assertEquals(List.of("\"\"\"", "--\"\"\"", "7"), sent(ValuesField.list("\"\"\"\n--\"\"\"\n7")));
        String large = "{\"a\": 1}\n[x\n{{a}}\n".repeat(50_000);
        org.junit.jupiter.api.Assertions.assertTimeout(java.time.Duration.ofSeconds(3), () -> ValuesField.list(large));
        List<String> many = java.util.stream.IntStream.range(0, 1000).mapToObj(i -> "{" + i + "\"'").toList();
        assertEquals(many, sent(ValuesField.list(String.join("\n", many))));
    }

    @Test
    void jsonOrXmlOverSeveralLinesIsOneValue() {
        String json = "{\n  \"amount\": 5,\n  \"to\": \"A\"\n}", xml = "<pay to=\"it's\">\n  <amount>5, 6</amount>\n</pay>";
        assertEquals(List.of(json), sent(ValuesField.list(json)));
        assertEquals(List.of(json, "[1,\n2]", "7"), sent(ValuesField.list(json + ",\r\n[1,\r\n2]\r\n7\r\n")));
        assertEquals(List.of(xml), sent(ValuesField.list(xml)));
        String xxe = "<?xml version=\"1.0\"?>\n<!DOCTYPE a [\n<!ENTITY x SYSTEM \"file:///etc/passwd\">\n]>\n<a>\n<a>&x;</a>\n</a>", open = "{\"id\": {{id}},\n\"n\": \"{{n}}\"}";
        assertEquals(List.of(xxe), sent(ValuesField.list(xxe)));
        assertEquals(1, dev.nquangit.corestra.scenario.ScenarioPlannerValues.of(ValuesField.list(open), java.util.Map.of("id", "5", "n", "x")).size(), "filled in it is JSON");
        List<String> tags = List.of("<script>alert(1)</script>", "<img src=x>", "<ScRiPt>alert(1)</script>");
        assertEquals(tags, sent(ValuesField.list(String.join("\n", tags))));
        assertEquals(List.of("<b>1</b>", "<b>2</b>"), sent(ValuesField.list("<b>1</b>\n<b>2</b>")));
        assertEquals(List.of("{", "[x"), sent(ValuesField.list("{\n[x")));
    }

    /** A list written before three quotes meant anything is read as it was then. */
    @Test
    void oldListsMeanWhatTheyMeant() {
        for (String line : List.of("' OR ''='", "\" OR \"\"=\"", "'||''||'", "'''", "''''''''", "''' OR 1=1", "\"\"\"a\"\"\" b")) assertEquals(List.of(line), sent(line));
        assertEquals(List.of("say \"hi\", it's", "7"), sent("\"\"\"say \"hi\", it's\"\"\", 7"));
        assertEquals(List.of("it's \"x\""), sent("\"\"\"it's \"x\"\"\"\""));
    }

    /** The field says how many values there are at every key press. */
    @Test
    void aLargeValueIsReadAtOnce() {
        String json = "[" + "{\"name\": \"a, b\"}, ".repeat(50_000) + "1]";
        org.junit.jupiter.api.Assertions.assertTimeout(java.time.Duration.ofSeconds(2), () -> assertEquals("1 value", dev.nquangit.corestra.scenario.ScenarioPlanner.valuesHint(json)));
    }

    @Test
    void linesPastedIntoTheListOfAScenarioAreOneValueEach() {
        ValuesField.Area area = new ValuesField.Area("1, 2");
        area.selectAll();
        area.replaceSelection("' OR ''='\r\na, b\r\n{\"x\": [1, 2]}\r\n");
        assertEquals(List.of("' OR ''='", "a, b", "{\"x\": [1, 2]}"), sent(area.getText()));
        for (String next : List.of("7", "\n", "8, 9")) { area.setCaretPosition(area.getText().length()); area.replaceSelection(next); }
        assertEquals(List.of("' OR ''='", "a, b", "{\"x\": [1, 2]}", "7", "8", "9"), sent(area.getText()), "Enter and one pasted line stay as they are");
    }

    /** Copied out of the field a line break is one again, and what was copied can be put back. */
    @Test
    void copyingGivesLineBreaks() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            ValuesField field = new ValuesField("\"a\nb\", c", 10, true);
            field.selectAll(); field.copy();
            try { assertEquals("\"a\nb\", c", field.getToolkit().getSystemClipboard().getData(java.awt.datatransfer.DataFlavor.stringFlavor)); }
            catch (Exception failed) { throw new AssertionError(failed); }
            field.paste();
            assertEquals("\"a\nb\", c", field.getText());
            field.selectAll(); field.cut();
            assertEquals("", field.getText());
        });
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
