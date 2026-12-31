package cn.makerbot.remote;

import java.util.ArrayList;
import java.util.List;

import cn.makerbot.remote.ActionProgram.Kind;
import cn.makerbot.remote.ActionProgram.Step;

/** Converts drawing-grid coordinates to an offline, bounded timed plan. */
final class RoutePlanner {
    static final int MAX_POINTS = 256;

    static final class Point {
        final double x, y;
        Point(double x, double y) { this.x = x; this.y = y; }
        double distance(Point other) { return Math.hypot(other.x - x, other.y - y); }
    }

    // Simplify one gesture only. Previously tapped waypoints must not move
    // when the user draws another stroke or undoes the addition.
    static List<Point> simplify(List<Point> stroke) {
        if (stroke.size() > MAX_POINTS) throw new IllegalArgumentException("请分段绘制较长路线");
        List<Point> result = new ArrayList<>();
        if (stroke.isEmpty()) return result;
        result.add(stroke.get(0));
        if (stroke.size() > 1) reduce(stroke, 0, stroke.size() - 1, result);
        return result;
    }

    // Ramer–Douglas–Peucker with a tolerance in grid cells, independent of DPI.
    private static void reduce(List<Point> stroke, int first, int last, List<Point> result) {
        Point a = stroke.get(first), b = stroke.get(last);
        double dx = b.x - a.x, dy = b.y - a.y;
        double length2 = dx * dx + dy * dy;
        int split = -1;
        double max = .38;
        for (int i = first + 1; i < last; i++) {
            Point p = stroke.get(i);
            double u = length2 == 0 ? 0 : ((p.x - a.x) * dx + (p.y - a.y) * dy) / length2;
            u = Math.max(0, Math.min(1, u));
            double error = Math.hypot(p.x - a.x - u * dx, p.y - a.y - u * dy);
            if (error > max) {
                split = i;
                max = error;
            }
        }
        if (split >= 0) {
            reduce(stroke, first, split, result);
            reduce(stroke, split, last, result);
        } else if (b.distance(a) >= .2) result.add(b);
    }

    static ActionProgram build(List<Point> path, int gear, int cellMs) {
        if (cellMs < 100 || cellMs > 2000) throw new IllegalArgumentException("每格用时超出范围");
        List<Step> steps = new ArrayList<>();
        steps.add(new Step(Kind.SPEED, gear));
        int heading = 0;
        double forward = 0;
        for (int i = 1; i < path.size(); i++) {
            Point a = path.get(i - 1), b = path.get(i);
            double length = a.distance(b);
            if (length < .2) continue;
            // Canvas y increases down. Bearings increase clockwise from up.
            int goal = (int)Math.round(Math.toDegrees(Math.atan2(b.x - a.x, a.y - b.y)));
            int turn = (goal - heading) % 360;
            if (turn < -180) turn += 360;
            if (turn > 180) turn -= 360;
            // Pick the nearest legal rotation; small changes accumulate against
            // the commanded heading rather than a discarded intermediate heading.
            if (Math.abs(turn) >= 8) {
                appendForward(steps, forward);
                forward = 0;
                int degrees = Math.max(15, Math.abs(turn));
                steps.add(new Step(turn > 0 ? Kind.RIGHT : Kind.LEFT, degrees));
                heading = (heading + (turn > 0 ? degrees : -degrees)) % 360;
            }
            forward += length * cellMs;
        }
        if (forward == 0) throw new IllegalArgumentException("请再画一段路线");
        appendForward(steps, forward);
        steps.add(new Step(Kind.STOP, 0));
        return new ActionProgram(steps, 1);
    }

    private static void appendForward(List<Step> steps, double duration) {
        if (duration == 0) return;
        long ticks = Math.max(1L, Math.round(duration / 100));
        while (ticks > 0) {
            if (steps.size() >= ActionProgram.MAX_STEPS - 1)
                throw new IllegalArgumentException("超过 24 步，请减少拐点或调短每格用时");
            int part = (int)Math.min(50, ticks);
            steps.add(new Step(Kind.FORWARD, part * 100));
            ticks -= part;
        }
    }
}
