package cn.makerbot.remote;

import java.util.ArrayList;
import java.util.List;

/** A bounded, editable approximation of manual input, not odometry. */
final class MotionRecorder {
    static final long LIMIT_MS = 45000;
    private final List<ActionProgram.Step> steps = new ArrayList<>();
    final long started;
    private long since = -1;
    private int x, y, gear;

    MotionRecorder(long now) { started = now; }

    int count() { return steps.size(); }

    boolean sample(long now, float horizontal, float vertical, int level) {
        if (now - started >= LIMIT_MS || steps.size() >= ActionProgram.MAX_STEPS) return false;
        int dx = Math.round(horizontal * 100);
        int dy = Math.round(vertical * 100);
        if (level == 0 || dx * dx + dy * dy < 400) {
            dx = dy = level = 0;
        }
        if (since < 0 && level == 0) return true; // omit setup time
        if (since >= 0) {
            long duration = now - since;
            if (duration < 100 && gear != 0 && level != 0) return true;
            if (duration < 5000 && gear == level && Math.hypot(dx - x, dy - y) < 18) return true;
            append(now);
        }
        since = now;
        x = dx;
        y = dy;
        gear = level;
        return steps.size() < ActionProgram.MAX_STEPS;
    }

    private void append(long now) {
        long elapsed = now - since;
        if (elapsed < 100 || steps.size() >= ActionProgram.MAX_STEPS) return;
        int duration = (int)Math.min(5000, elapsed / 100 * 100);
        steps.add(gear == 0 ? new ActionProgram.Step(ActionProgram.Kind.WAIT, duration)
                : ActionProgram.Step.vector(x, y, duration, gear));
    }

    ActionProgram finish(long now) {
        if (since >= 0 && gear != 0) append(Math.min(now, started + LIMIT_MS));
        while (!steps.isEmpty() && steps.get(steps.size() - 1).kind == ActionProgram.Kind.WAIT)
            steps.remove(steps.size() - 1);
        return steps.isEmpty() ? null : new ActionProgram(steps, 1);
    }
}
