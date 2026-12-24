package dev.nquangit.corestra.ui.scenario;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.Comparator;
import java.util.List;

/** Pure selection of the closest legal canvas insertion gap. */
final class CanvasDropTargets {
    private CanvasDropTargets() { }

    record Gap(Rectangle bounds, List<Integer> path, boolean rule) {
        Gap {
            bounds = new Rectangle(bounds);
            path = List.copyOf(path);
        }
    }

    static List<Integer> choose(List<Gap> gaps, Point point, List<Integer> moving, boolean rule) {
        return gaps.stream()
                .filter(gap -> gap.rule() == rule)
                .filter(gap -> moving == null || !inside(gap.path(), moving))
                .min(Comparator.comparingLong(gap -> distance(gap.bounds(), point)))
                .map(Gap::path).orElse(null);
    }

    private static boolean inside(List<Integer> target, List<Integer> moving) {
        return target.size() > moving.size() && target.subList(0, moving.size()).equals(moving);
    }

    private static long distance(Rectangle rectangle, Point point) {
        long dx = point.x < rectangle.x ? rectangle.x - point.x
                : point.x > rectangle.x + rectangle.width ? point.x - rectangle.x - rectangle.width : 0;
        long dy = point.y < rectangle.y ? rectangle.y - point.y
                : point.y > rectangle.y + rectangle.height ? point.y - rectangle.y - rectangle.height : 0;
        return dx * dx + dy * dy;
    }
}
