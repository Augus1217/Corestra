package dev.nquangit.corestra.ui.scenario;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.nquangit.corestra.scenario.ScenarioPlanner;

import javax.swing.JTextArea;
import javax.swing.JTextField;
import java.awt.datatransfer.StringSelection;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * A one-line field for an input that may be a list. Lines pasted into a list become its values, each exactly as pasted; anywhere else
 * a line break stays one and shows as ⏎. A plain text field would turn it into a space.
 */
final class ValuesField extends JTextField {
    private static final char BREAK = '⏎'; // shortcut: a value that holds this very character gets a line break; use a text area should that ever matter
    private static final ObjectMapper JSON = new ObjectMapper();
    /** One XML or HTML element over several lines. */
    private static final Pattern ELEMENT = Pattern.compile("(?s)\\s*(?:<\\?xml[^>]*>\\s*)?(?:<!DOCTYPE\\s[^\\[>]*(?:\\[[^\\]]*]\\s*)?>\\s*)?<([\\w:.-]+)(?:\\s[^>]*)?>.*</\\1\\s*>\\s*");
    /** What was last copied out of such a field: put into a list again it is that list, not lines. */
    private static String copied = "";
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{[^{}\\n]*}}");
    private final boolean list;

    ValuesField(String text, int columns, boolean list) { super(columns); this.list = list; setText(text); }

    /** Typing and pasting go through here, {@link #setText} does not. */
    @Override public void replaceSelection(String text) { super.replaceSelection(text == null ? null : shown(!list ? text.replaceAll("[\\r\\n]+\\z", "") : text.replace("\r\n", "\n").equals(copied) ? text : list(text))); }

    @Override public void setText(String text) { super.setText(text == null ? null : shown(list ? ScenarioPlanner.onOneLine(text) : text)); }

    @Override public String getText() { return super.getText().replace(BREAK, '\n'); }

    /** With line breaks, not with the character that stands for them. */
    @Override public void copy() {
        String text = getSelectedText(); if (text == null) return;
        copied = copyOf(text);
        getToolkit().getSystemClipboard().setContents(new StringSelection(copied), null);
    }

    @Override public void cut() { if (getSelectedText() != null) { copy(); super.replaceSelection(""); } }

    static String copyOf(String text) { return text.replace(BREAK, '\n'); }

    private static String shown(String text) { return text.replaceAll("\r?\n", String.valueOf(BREAK)); }

    /** "3 values", or what is wrong with the list; blank for one value. */
    String says() {
        String hint = getText().isBlank() ? "" : ScenarioPlanner.valuesHint(getText());
        return hint.equals("1 value") ? "" : hint;
    }

    /** Several lines as a list with commas: each line one value, and so is JSON or an XML element over several lines. One line stays as it is. */
    static String list(String pasted) { return list(pasted, ", "); }

    private static String list(String pasted, String between) {
        if (pasted == null || !pasted.contains("\n")) return pasted;
        List<String> values = values(pasted.replace("\r\n", "\n"));
        return values.size() == 1 && !values.getFirst().contains("\n") ? values.getFirst() : values.stream().map(ScenarioPlanner::asItem).collect(Collectors.joining(between));
    }

    /** The list of a scenario itself: several lines, and lines pasted into it are read the same way, each one value. */
    static final class Area extends JTextArea {
        Area(String text) { super(text, 3, 20); }

        @Override public void replaceSelection(String text) {
            String lines = text == null ? "" : text.replace("\r\n", "\n");
            super.replaceSelection(lines.isBlank() || !lines.contains("\n") || lines.equals(copied) ? text : ValuesField.list(lines, "\n") + (lines.endsWith("\n") ? "\n" : ""));
        }

        @Override public void copy() { if (getSelectedText() != null) copied = getSelectedText(); super.copy(); }

        @Override public void cut() { if (getSelectedText() != null) copied = getSelectedText(); super.cut(); }
    }

    private static List<String> values(String text) {
        var element = ELEMENT.matcher(text);
        if (element.matches() && isOne(text, element.group(1))) return List.of(text.strip());
        String filled = PLACEHOLDER.matcher(text).replaceAll(found -> "1".repeat(found.group().length())); // {"id": {{id}}} is JSON once it is filled in
        List<String> values = new ArrayList<>();
        for (int at = 0; at < text.length(); ) {
            int end = endOfLine(text, at), json = jsonEnd(filled, at, end);
            if (json > end && text.substring(json, endOfLine(text, json)).strip().matches(",?")) {
                values.add(text.substring(at, json).strip());
                at = endOfLine(text, json) + 1;
                continue;
            }
            if (!text.substring(at, end).isBlank()) values.add(text.substring(at, end));
            at = end + 1;
        }
        return values;
    }

    /** Whether the first element of that name is closed by the last tag of the text, so that it is not several elements in a row. */
    private static boolean isOne(String text, String name) {
        var tags = Pattern.compile("<(/?)" + Pattern.quote(name) + "[\\s>]").matcher(text); int depth = 0;
        while (tags.find()) if ((depth += tags.group(1).isEmpty() ? 1 : -1) == 0) return text.substring(tags.end()).isBlank();
        return false;
    }

    private static int endOfLine(String text, int from) { int end = text.indexOf('\n', from); return end < 0 ? text.length() : end; }

    /** Where the JSON object or array that starts on this line ends, or -1. */
    private static int jsonEnd(String text, int from, int end) {
        String line = text.substring(from, end).stripLeading();
        if (!line.startsWith("{") && !line.startsWith("[")) return -1;
        try (var rest = new java.io.StringReader(text)) {
            rest.skip(from); // no copy of the rest for each line
            JsonParser parser = JSON.createParser(rest);
            parser.nextToken();
            parser.skipChildren();
            return parser.currentToken() == null ? -1 : from + (int) parser.currentLocation().getCharOffset();
        } catch (java.io.IOException noJson) { return -1; }
    }
}
