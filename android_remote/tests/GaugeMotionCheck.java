package cn.makerbot.remote;

final class GaugeMotionCheck {
    private static void check(boolean correct, String message) {
        if (!correct) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        GaugeMotion gauge = new GaugeMotion();
        LabSample running = LabSample.parse("TEL=1200,1,2,3,56,-100,160,8", 100, 61);
        LabSample stopped = LabSample.parse("TEL=1400,1,2,3,0,0,0,12", 300, 62);
        gauge.ready = true;
        gauge.input(true, 1, 0);
        check(!gauge.moving, "disconnected input was treated as live");
        gauge.link(true, false, 0);
        gauge.accept(running);
        gauge.input(true, .7f, -.7f);
        check(gauge.sample == null && gauge.moving, "legacy car must show input only");
        check(gauge.travel > 0 && gauge.bend() > 0, "forward right");
        gauge.input(true, -.7f, .7f);
        check(gauge.travel < 0 && gauge.bend() < 0, "tail should move left");
        gauge.input(true, 1, 0);
        check(gauge.travel == 0 && gauge.steer == 1, "pivot");
        gauge.input(true, .16f, 0);
        check(gauge.moving, "motion hysteresis");
        gauge.input(true, .13f, 0);
        gauge.input(true, .19f, 0);
        check(!gauge.moving, "dead zone");
        gauge.input(true, Float.NaN, 1);
        check(!gauge.moving, "invalid input");
        gauge.link(true, true, 80);
        gauge.accept(running);
        check(gauge.fresh(1599) && !gauge.fresh(1600), "expired telemetry");
        check(GaugeMotion.advance(0, running.left, .1f) < 0 &&
                GaugeMotion.advance(0, running.right, .1f) > 0, "opposite belts");
        check(GaugeMotion.advance(4, 0, .1f) == 4, "stationary belt drift");
        gauge.accept(stopped);
        gauge.accept(running);
        check(gauge.sample == stopped && gauge.brakeUntil > 300, "stale frame undid brake");
        gauge.level(6, -8, true, 100);
        check(gauge.hasLevel(150) && !gauge.hasLevel(400), "expired gravity");
        gauge.level(Float.NaN, 0, true, 100);
        check(!gauge.hasLevel(120), "invalid gravity");
        gauge.link(false, true, 600);
        check(!gauge.fresh(600) && gauge.sample == null && gauge.brakeUntil == 0, "disconnect");
        System.out.println("Gauge input, signed belts, brakes, sensor freshness and disconnect: PASS");
    }
}
