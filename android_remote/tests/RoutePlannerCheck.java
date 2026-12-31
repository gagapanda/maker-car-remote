package cn.makerbot.remote;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import cn.makerbot.remote.ActionProgram.Kind;
import cn.makerbot.remote.ActionProgram.Step;
import cn.makerbot.remote.RoutePlanner.Point;

final class RoutePlannerCheck {
    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static void expect(ActionProgram p, int index, Kind kind, int value) {
        Step step = p.steps.get(index);
        check(step.kind == kind && step.value == value, index + " of " + p.encode());
    }

    private static void reject(List<Point> points) {
        try {
            RoutePlanner.build(points, 3, 500);
            throw new AssertionError("invalid path emitted a runnable plan");
        } catch (IllegalArgumentException expected) { }
    }

    public static void main(String[] args) {
        Point start = new Point(0, 2), up = new Point(0, 0);
        List<Point> square = Arrays.asList(start, up, new Point(2, 0), new Point(2, 2), start);
        List<Point> retained = RoutePlanner.simplify(square);
        check(retained.equals(square), "lost corners of closed stroke");
        ActionProgram plan = RoutePlanner.build(retained, 2, 500);
        expect(plan, 0, Kind.SPEED, 2);
        for (int i = 1; i <= 7; i += 2) {
            expect(plan, i, Kind.FORWARD, 1000);
            if (i < 7) expect(plan, i + 1, Kind.RIGHT, 90);
        }
        expect(plan, 8, Kind.STOP, 0);
        check(plan.repeats == 1 && ActionProgram.decode(plan.encode()).encode().equals(plan.encode()), "round trip");
        List<Point> jitter = new ArrayList<>();
        for (int i = 0; i <= 50; i++) jitter.add(new Point(0.11 * (i % 2), 5 - i * .1));
        check(RoutePlanner.simplify(jitter).size() == 2, "noisy straight line");
        plan = RoutePlanner.build(Arrays.asList(up, new Point(-1, -1), new Point(-2, -2)), 3, 500);
        expect(plan, 1, Kind.LEFT, 45);
        expect(plan, 2, Kind.FORWARD, 1400);
        plan = RoutePlanner.build(Arrays.asList(up, new Point(0, 6)), 4, 1800);
        expect(plan, 1, Kind.RIGHT, 180);
        expect(plan, 2, Kind.FORWARD, 5000);
        expect(plan, 3, Kind.FORWARD, 5000);
        expect(plan, 4, Kind.FORWARD, 800);
        expect(plan, 5, Kind.STOP, 0);
        plan = RoutePlanner.build(Arrays.asList(up, new Point(-1, 5), new Point(0, 10)), 2, 300);
        expect(plan, 1, Kind.LEFT, 169);
        expect(plan, 3, Kind.LEFT, 22);
        plan = RoutePlanner.build(Arrays.asList(up, new Point(1, -6)), 1, 200);
        expect(plan, 1, Kind.RIGHT, 15);
        reject(Arrays.asList(up, up));
        reject(Arrays.asList(start));
        List<Point> longRoute = new ArrayList<>();
        for (int i = 0; i < 16; i++) longRoute.add(i % 2 == 0 ? start : up);
        reject(longRoute);
        System.out.println("Route drawing: RDP, turns, time splits, step limit and serialization PASS");
    }
}
