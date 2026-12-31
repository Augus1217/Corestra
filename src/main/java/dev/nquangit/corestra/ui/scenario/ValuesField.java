package dev.nquangit.corestra.ui.scenario;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.nquangit.corestra.scenario.ScenarioPlanner;

import javax.swing.JTextField;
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
    private static final Pattern ELEMENT = Pattern.compile("(?s)\\s*(?:<\\?xml[^>]*>\\s*)?<([\\w:.-]+)(?:\\s[^>]*)?>.*</\\1\\s*>\\s*");
    private final boolean list;

    ValuesField(String text, int columns, boolean list) { super(columns); this.list = list; setText(text); }

    /** Typing and pasting go through here, {@link #setText} does not. */
    @Override public void replaceSelection(String text) { super.replaceSelection(text == null ? null : shown(list ? list(text) : text.replaceAll("\\R+\\z", ""))); }

    @Override public void setText(String text) { super.setText(text == null ? null : shown(list ? ScenarioPlanner.onOneLine(text) : text)); }

    @Override public String getText() { return super.getText().replace(BREAK, '\n'); }

    private static String shown(String text) { return text.replaceAll("\\R", String.valueOf(BREAK)); }

    /** "3 values", or what is wrong with the list; blank for one value. */
    String says() {
        String hint = getText().isBlank() ? "" : ScenarioPlanner.valuesHint(getText());
        return hint.equals("1 value") ? "" : hint;
    }

    /** Several lines as a list with commas: each line one value, and so is JSON or an XML element over several lines. One line stays as it is. */
    static String list(String pasted) {
        if (pasted == null || !pasted.contains("\n")) return pasted;
        List<String> values = values(pasted.replace("\r\n", "\n"));
        return values.size() == 1 && !values.getFirst().contains("\n") ? values.getFirst() : values.stream().map(ScenarioPlanner::asItem).collect(Collectors.joining(", "));
    }

    private static List<String> values(String text) {
        var element = ELEMENT.matcher(text);
        if (element.matches() && Pattern.compile("<" + Pattern.quote(element.group(1)) + "[\\s>]").matcher(text).results().count() == 1) return List.of(text.strip());
        List<String> values = new ArrayList<>();
        for (int at = 0; at < text.length(); ) {
            int end = endOfLine(text, at), json = jsonEnd(text, at, end);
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

    private static int endOfLine(String text, int from) { int end = text.indexOf('\n', from); return end < 0 ? text.length() : end; }

    /** Where the JSON object or array that starts on this line ends, or -1. */
    private static int jsonEnd(String text, int from, int end) {
        String line = text.substring(from, end).stripLeading();
        if (!line.startsWith("{") && !line.startsWith("[")) return -1;
        try (JsonParser parser = JSON.createParser(text.substring(from))) {
            parser.nextToken();
            parser.skipChildren();
            return parser.currentToken() == null ? -1 : from + (int) parser.currentLocation().getCharOffset();
        } catch (java.io.IOException noJson) { return -1; }
    }
}
