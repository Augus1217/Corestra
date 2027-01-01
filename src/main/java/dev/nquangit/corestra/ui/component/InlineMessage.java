package dev.nquangit.corestra.ui.component;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** A lasting message inside a panel: tone, sign, wrapped text and its actions. */
public final class InlineMessage extends JPanel {
    private final UiPalette.Tone tone;
    private final WrappedText body;
    private final StyledButton[] buttons;
    private JPanel actions;
    private boolean below;

    public InlineMessage(UiPalette.Tone tone, String text, String actionLabel, Runnable action) {
        this(tone, text, action == null ? new StyledButton[0] : new StyledButton[]{StyledButton.neutral(actionLabel)});
        if (action != null) buttons[0].addActionListener(event -> action.run());
    }

    public InlineMessage(UiPalette.Tone tone, String text, StyledButton... buttons) {
        super(new BorderLayout(8, 0));
        this.tone = tone;
        this.buttons = buttons;
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(4, 12, 4, 6));
        JLabel sign = new JLabel(switch (tone) { case OK -> "✓"; case BAD -> "✕"; case WARN -> "!"; default -> "i"; }) {
            @Override public Color getForeground() { return tone.foreground(); }

            @Override public Font getFont() { return super.getFont() == null ? null : super.getFont().deriveFont(Font.BOLD); }
        };
        add(sign, BorderLayout.WEST);
        body = new WrappedText(text);
        body.setBorder(BorderFactory.createEmptyBorder(4, 0, 4, 0));
        add(body, BorderLayout.CENTER);
        if (buttons.length > 0) {
            JPanel east = new JPanel(new FlowLayout(FlowLayout.RIGHT, buttons.length > 1 ? 6 : 0, 0));
            east.setOpaque(false);
            for (StyledButton button : buttons) east.add(button);
            add(actions = east, BorderLayout.EAST);
        }
    }

    /** Several buttons beside the text leave it a narrow column when there is little room: then they go below. */
    @Override public void setBounds(int x, int y, int width, int height) {
        super.setBounds(x, y, width, height);
        if (buttons.length < 2 || width == 0) return;
        boolean below = width < actions.getPreferredSize().width * 5 / 2;
        if (below == this.below) return;
        this.below = below;
        add(actions, below ? BorderLayout.SOUTH : BorderLayout.EAST);
        javax.swing.SwingUtilities.invokeLater(this::revalidate);
    }

    public void setMessage(String text) {
        if (!text.equals(body.getText())) body.setText(text);
    }

    /** Text of its first button. */
    public void setAction(String label) {
        buttons[0].setText(label);
    }

    public String message() {
        return body.getText();
    }

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(tone.background());
        g.fillRoundRect(0, 0, getWidth(), getHeight(), 16, 16);
        g.dispose();
    }
}
