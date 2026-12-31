package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.ScenarioPlanner;

import javax.swing.JTextField;
import java.util.List;
import java.util.stream.Collectors;

/**
 * A one-line field for a value that may be a list. Lines pasted into it become that list; a plain text field would join them with
 * spaces, which reads as one value.
 */
final class ValuesField extends JTextField {
    ValuesField(String text, int columns) { super(columns); setText(text); }

    /** Typing and pasting go through here, {@link #setText} does not. */
    @Override public void replaceSelection(String text) { super.replaceSelection(list(text)); }

    /** A stored value is a list already, so its lines only change their separator. */
    @Override public void setText(String text) { super.setText(text == null ? null : text.strip().contains("\n") ? text.strip().replaceAll("\\s*\\R\\s*", ", ") : text); }

    /** "3 values", or what is wrong with the list; blank for one value. */
    String says() {
        String hint = getText().isBlank() ? "" : ScenarioPlanner.valuesHint(getText());
        return hint.equals("1 value") ? "" : hint;
    }

    /** Several lines as a list with commas, each line one value: what would be read as something else is put in quotes. One line stays as it is. */
    static String list(String pasted) {
        if (pasted == null || !pasted.contains("\n")) return pasted;
        List<String> lines = pasted.lines().filter(line -> !line.isBlank()).toList();
        return lines.size() < 2 ? String.join("", lines) : lines.stream().map(ValuesField::value).collect(Collectors.joining(", "));
    }

    private static String value(String line) {
        String hint = ScenarioPlanner.valuesHint(line);
        boolean one = hint.equals("1 value") || hint.isEmpty() && !line.contains(","); // blank = it holds a {{name}}
        if (one && !line.contains("..") && line.equals(line.strip())) return line;
        return line.contains("\"") ? "'" + line + "'" : '"' + line + '"';
    }
}
