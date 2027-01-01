package dev.nquangit.corestra.ui.component;

import javax.swing.BorderFactory;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.text.DefaultCaret;
import javax.swing.text.View;
import java.awt.Dimension;
import java.awt.Insets;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/** Read-only plain text guidance that wraps to the available width without interpreting markup. */
public class WrappedText extends JTextArea {
    private final int preferredWidth;

    /** Creates guidance with a moderate preferred width and native newline handling. */
    public WrappedText(String text) { this(text, 560); }

    /** Creates guidance with a bounded preferred width, while allowing narrower parent layouts. */
    public WrappedText(String text, int preferredWidth) {
        super(text);
        if (preferredWidth <= 0) throw new IllegalArgumentException("preferredWidth must be positive");
        this.preferredWidth = preferredWidth;
        setEditable(false);
        setLineWrap(true);
        setWrapStyleWord(true);
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder());
        setMargin(new Insets(0, 0, 0, 0));
        if (UIManager.getFont("Label.font") != null) setFont(UIManager.getFont("Label.font"));
        if (UIManager.getColor("Label.foreground") != null) setForeground(UIManager.getColor("Label.foreground"));
        setMinimumSize(new Dimension(0, 0));
        setFocusable(false); // text to read is no Tab stop; pressed with the mouse it takes the focus, to select and copy
        addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) {
                if (isFocusable()) return;
                setFocusable(true);
                requestFocusInWindow();
                addFocusListener(new FocusAdapter() {
                    @Override public void focusLost(FocusEvent lost) {
                        if (lost.isTemporary()) return;
                        removeFocusListener(this);
                        setFocusable(false);
                    }
                });
            }
        });
    }

    /** A new text must not scroll the form around it: the caret of a text area makes itself visible on every change. */
    @Override public void updateUI() {
        super.updateUI();
        if (getCaret() instanceof DefaultCaret caret) caret.setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
    }

    /** Measures wrapped text at its actual layout width, including explicit newlines. */
    @Override public Dimension getPreferredSize() {
        if (getUI() == null) return super.getPreferredSize();
        int width = getWidth() > 0 ? getWidth() : Math.max(1, preferredWidth);
        Insets insets = getInsets();
        View view = getUI().getRootView(this);
        // One pixel less: Swing counts a line that just fits as one and may draw it as two, which cut off the last line.
        view.setSize(Math.max(1, width - insets.left - insets.right - 1), Integer.MAX_VALUE);
        return new Dimension(Math.max(1, preferredWidth),
                (int) Math.ceil(view.getPreferredSpan(View.Y_AXIS)) + insets.top + insets.bottom);
    }

    /** A new width wraps to another line count: lay out again so the parent gives the new height (no clipped line). */
    @Override public void setBounds(int x, int y, int width, int height) {
        int old = getWidth();
        super.setBounds(x, y, width, height);
        if (width != old && getPreferredSize().height != height) SwingUtilities.invokeLater(this::revalidate);
    }

    /** Keeps BoxLayout help blocks at their content height instead of stretching vertically. */
    @Override public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }
}
