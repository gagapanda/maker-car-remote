package cn.makerbot.remote;

import cn.makerbot.remote.ActionProgram.Kind;
import cn.makerbot.remote.ActionProgram.Step;

/** Offline schematic only. No link, DriveInput, vehicle state, or output callbacks. */
final class ProgramPreview {
    private final ProgramFlow flow;
    private final ProgramFlow.State state = new ProgramFlow.State();
    private static final int TRACE_MS = 50;
    final float[] xs, ys;
    int points = 1, level = 3, index;
    float x, y, angle;
    String result;
    private int elapsed, total;
    private boolean complete;

    ProgramPreview(ActionProgram plan) {
        flow = plan.flow;
        xs = new float[ActionProgram.MAX_DURATION_MS / TRACE_MS + flow.size() + 1];
        ys = new float[xs.length];
    }

    int sourceIndex() { return flow.sourceIndex(index); }
    int progress() { return complete ? flow.size() : index; }
    String detail() { return state.detail(flow.step(index)); }

    private void remember() {
        xs[points] = x;
        ys[points++] = y;
    }

    private static float axis(float value) {
        return Math.copySign(Math.max(0f, Math.abs(value) - .1f) / .9f, value);
    }

    // Integrate a schematic steering arc in the car frame. No claim of calibrated distance.
    private void driveVector(Step step, int delta) {
        level = step.gear;
        float throttle = axis(-step.axis(step.y));
        float steering = axis(step.axis(step.x));
        float turn = steering * (throttle < 0 ? -1 : 1) * 32 * level * delta / 1000f;
        double heading = Math.toRadians(angle + turn / 2);
        float travel = throttle * level * delta / 1000f;
        x += travel * Math.sin(heading);
        y -= travel * Math.cos(heading);
        angle += turn;
    }

    void advance(int millis, int cm) {
        if (result != null || millis <= 0) return;
        Step step = flow.step(index);
        total += millis;
        if (total >= ActionProgram.MAX_DURATION_MS) {
            result = "预演超时";
            return;
        }
        if (cm <= 10 && !flow.waitsBeforeMotion(index)) {
            result = "模拟遇障 · 已中止";
            return;
        }
        if (elapsed == 0) state.enter(step);
        int duration = step.kind.timed() || step.kind.vector() || step.kind.musical() || step.kind.variable()
                ? state.duration(step) : step.kind.turn() ? 400 + 8 * step.value : 550;
        int delta = Math.min(millis, duration - elapsed);
        if (step.kind == Kind.WAIT_CLEAR) {
            elapsed += millis;
            if (elapsed >= ActionProgram.WAIT_CLEAR_TIMEOUT_MS) {
                result = "等待净空超时";
                return;
            }
            if (cm <= Math.max(10, step.value) || elapsed < 300) return;
        } else {
            elapsed += delta;
            if (step.kind == Kind.SPEED) level = step.value;
            if (step.kind.vector()) {
                driveVector(step, delta);
                if (elapsed < duration && elapsed / TRACE_MS != (elapsed - delta) / TRACE_MS) remember();
            } else if (step.kind.turn()) {
                angle += (step.kind == Kind.LEFT ? -1 : 1) * step.value * (float)delta / duration;
            } else if (step.kind == Kind.FORWARD || step.kind == Kind.BACKWARD) {
                float distance = level * delta / 1000f * (step.kind == Kind.FORWARD ? 1 : -1);
                x += distance * Math.sin(Math.toRadians(angle));
                y -= distance * Math.cos(Math.toRadians(angle));
            }
            if (elapsed < duration) return;
        }
        remember();
        int next = flow.advance(index, cm, state);
        complete = next == flow.size();
        if (complete) result = "预演完成";
        else index = next;
        elapsed = 0;
    }
}
