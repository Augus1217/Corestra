package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.FunctionSlots;
import dev.nquangit.corestra.ui.component.Tooltips;

import javax.swing.JTextField;

/** The value of one parameter of a call. Empty = not given, so the flow sends what it was captured with; {@code ""} = an empty text. */
final class ArgumentField extends JTextField {
    static final String EMPTY = "\"\"", HOW = "An empty field is sent as captured. Write \"\" to send an empty value.";

    /** @param left what goes out when it stays empty; null = it needs a value */
    ArgumentField(String param, String text, FunctionSlots.NotGiven left, int columns) {
        super(text, columns);
        putClientProperty("JTextField.placeholderText", left == null ? "needs a value" : left.says());
        getAccessibleContext().setAccessibleName(param);
        setToolTipText(Tooltips.text(left == null ? "The flow has no value of its own for " + param + ". Write \"\" to send an empty one" : "Left empty: " + left.says() + "\nWrite \"\" to send an empty value"));
    }

    /** The value as it is typed here. */
    static String typed(String value) { return value.isEmpty() ? EMPTY : value; }

    /** The value to give, or null when none is given. */
    String argument() { String text = getText(); return text.isEmpty() ? null : text.equals(EMPTY) ? "" : text; }
}
