package dev.nquangit.corestra.ui.scenario;

import org.junit.jupiter.api.Test;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CanvasDropTargetsTest {
    @Test
    void choosesTheNearestNestedGap() {
        List<CanvasDropTargets.Gap> gaps = List.of(
                new CanvasDropTargets.Gap(new Rectangle(0, 10, 300, 8), List.of(0), false),
                new CanvasDropTargets.Gap(new Rectangle(30, 70, 270, 8), List.of(0, 0), false),
                new CanvasDropTargets.Gap(new Rectangle(0, 150, 300, 8), List.of(1), false));

        assertEquals(List.of(0, 0), CanvasDropTargets.choose(gaps, new Point(80, 74), null, false));
    }

    @Test
    void refusesAContainerDropInsideItselfAndKeepsRulesSeparate() {
        List<CanvasDropTargets.Gap> gaps = List.of(
                new CanvasDropTargets.Gap(new Rectangle(20, 50, 200, 8), List.of(1, 0), false),
                new CanvasDropTargets.Gap(new Rectangle(0, 90, 220, 8), List.of(2), false),
                new CanvasDropTargets.Gap(new Rectangle(0, 130, 220, 8), List.of(0), true));

        assertEquals(List.of(2), CanvasDropTargets.choose(gaps, new Point(30, 52), List.of(1), false));
        assertEquals(List.of(0), CanvasDropTargets.choose(gaps, new Point(30, 132), null, true));
        assertNull(CanvasDropTargets.choose(gaps.subList(0, 2), new Point(30, 52), null, true));
    }
}
