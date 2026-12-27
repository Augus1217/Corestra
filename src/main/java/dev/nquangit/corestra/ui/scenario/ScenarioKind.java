package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.ui.component.ActorAvatar;
import dev.nquangit.corestra.ui.component.UiPalette;

import javax.swing.Icon;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.util.List;

/** What a scenario mainly does, read from its blocks: one sentence and one picture for the list. */
enum ScenarioKind {
    ORDERS("Tries its actions in every order", 2),
    FLOW("Changes the steps of a flow", 0),
    PEOPLE("Sends one person's requests as another person", 1),
    TOGETHER("Sends the same request many times at once", 4),
    VALUES("Tries many values", 3),
    REPEAT("Repeats its actions", 5),
    CALLS("Calls functions one after the other", 0),
    EMPTY("Has no steps yet", -1),
    BROKEN("Cannot be used", -1);

    final String words;
    private final int colour;

    ScenarioKind(String words, int colour) { this.words = words; this.colour = colour; }

    /** The most telling block anywhere in the scenario decides: a loop inside "try values" is still about values. */
    static ScenarioKind of(Scenario scenario) {
        if (scenario == null) return BROKEN;
        ScenarioKind found = EMPTY;
        for (Scenario.Block block : scenario.run()) found = first(found, of(block));
        return found;
    }

    private static ScenarioKind of(Scenario.Block block) {
        ScenarioKind found = block.kind() == null ? EMPTY : switch (block.kind()) {
            case ORDERS -> ORDERS;
            case MUTATE -> block.changes().equals(List.of(Scenario.Change.OTHER_PERSON)) ? PEOPLE : FLOW;
            case REPEAT -> block.together() ? TOGETHER : REPEAT;
            case VARY -> VALUES;
            case CALL -> CALLS;
        };
        for (Scenario.Block inner : block.blocks()) found = first(found, of(inner));
        return found;
    }

    private static ScenarioKind first(ScenarioKind a, ScenarioKind b) { return a.compareTo(b) <= 0 ? a : b; }

    /** A soft coloured tile with the picture; colours are read while painting, so a theme change needs nothing. */
    Icon icon(int size) {
        return new Icon() {
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
            @Override public void paintIcon(Component component, Graphics graphics, int x, int y) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                    UiPalette.Tone tone = ScenarioKind.this == BROKEN ? UiPalette.Tone.WARN : UiPalette.Tone.MUTED;
                    Color fill = colour < 0 ? tone.background() : ActorAvatar.fill(colour);
                    Color ink = colour < 0 ? tone.foreground() : ActorAvatar.ink(colour);
                    g.setColor(fill);
                    g.fillRoundRect(x, y, size, size, size / 3, size / 3);
                    g.translate(x, y);
                    g.scale(size / 24.0, size / 24.0); // every picture is drawn on a 24 x 24 grid
                    g.setColor(ink);
                    g.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    picture(g);
                } finally { g.dispose(); }
            }
        };
    }

    private void picture(Graphics2D g) {
        switch (this) {
            case ORDERS -> { line(g, 5, 8, 8, 8, 16, 16, 19, 16); line(g, 5, 16, 8, 16, 16, 8, 19, 8); line(g, 16.5, 5.5, 19, 8, 16.5, 10.5); line(g, 16.5, 13.5, 19, 16, 16.5, 18.5); }
            case FLOW -> { dot(g, 5, 17); g.drawOval(10, 15, 4, 4); dot(g, 19, 17); line(g, 5, 12, 8, 7, 16, 7, 19, 12); line(g, 15.4, 11.4, 19, 12, 19.6, 8.4); }
            case PEOPLE -> { person(g, 8, 8); person(g, 16, 8); }
            case TOGETHER -> { for (int y : new int[]{7, 12, 17}) { line(g, 5, y, 14, y); line(g, 12, y - 2, 14, y, 12, y + 2); } line(g, 18, 5, 18, 19); }
            case VALUES -> { for (int y : new int[]{7, 12, 17}) line(g, 5, y, 19, y); dot(g, 15, 7); dot(g, 8, 12); dot(g, 13, 17); }
            case REPEAT -> { g.drawArc(6, 6, 12, 12, 40, 290); line(g, 16.6, 4.6, 16.9, 8.4, 13.2, 8.2); }
            case CALLS -> { line(g, 5, 7, 7, 7); line(g, 10, 7, 19, 7); line(g, 5, 12, 7, 12); line(g, 10, 12, 19, 12); line(g, 5, 17, 7, 17); line(g, 10, 17, 19, 17); }
            case EMPTY -> { dot(g, 6, 12); dot(g, 12, 12); dot(g, 18, 12); } // not a plus: this is a file, not the button that makes one
            case BROKEN -> { line(g, 12, 6, 12, 13); dot(g, 12, 17); }
        }
    }

    private static void person(Graphics2D g, int x, int y) {
        g.drawOval(x - 2, y - 2, 4, 4);
        g.drawArc(x - 3, y + 5, 6, 9, 0, 180);
    }

    private static void dot(Graphics2D g, int x, int y) { g.fillOval(x - 2, y - 2, 4, 4); }

    private static void line(Graphics2D g, double... points) {
        Path2D path = new Path2D.Double();
        path.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
        g.draw(path);
    }
}
