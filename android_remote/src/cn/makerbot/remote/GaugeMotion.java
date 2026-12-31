package cn.makerbot.remote;

/** Display only. Input, gravity and measured motor outputs have independent lifetimes. */
final class GaugeMotion {
    static final long SAMPLE_AGE_MS = 1500;
    static final long BRAKE_MS = 580;
    static final long LEVEL_AGE_MS = 300;
    boolean linked, supported, ready, held, moving;
    float steer, travel, roll, pitch;
    LabSample sample;
    long brakeUntil, probeUntil;
    private long levelAt = -1;

    void link(boolean connected, boolean telemetry, long now) {
        if (connected && !linked) probeUntil = now + 1800;
        linked = connected;
        supported = connected && telemetry;
        if (!supported) sample = null;
        if (!linked) {
            input(false, 0, 0);
            brakeUntil = 0;
        }
    }

    void input(boolean pressed, float x, float y) {
        held = pressed && ready && linked;
        double magnitude = Math.hypot(x, y);
        moving = held && magnitude <= 1.5 && (moving ? magnitude > .14f : magnitude >= .20f);
        steer = moving && Math.abs(x) > .10f ? clamp(x) : 0;
        travel = moving && Math.abs(y) > .10f ? -clamp(y) : 0;
    }

    private static float clamp(float x) {
        return Math.max(-1, Math.min(1, x));
    }

    boolean fresh(long now) {
        return supported && sample != null && now >= sample.receivedAt &&
                now - sample.receivedAt < SAMPLE_AGE_MS;
    }

    void accept(LabSample next) {
        if (!supported || next == null || (sample != null && next.receivedAt < sample.receivedAt)) return;
        if (fresh(next.receivedAt) && (sample.left != 0 || sample.right != 0) &&
                next.left == 0 && next.right == 0) brakeUntil = next.receivedAt + BRAKE_MS;
        sample = next;
    }

    void level(float roll, float pitch, boolean valid, long now) {
        levelAt = valid && Math.abs(roll) <= 90 && Math.abs(pitch) <= 90 ? now : -1;
        this.roll = roll;
        this.pitch = pitch;
    }

    boolean hasLevel(long now) {
        return levelAt >= 0 && now >= levelAt && now - levelAt < LEVEL_AGE_MS;
    }

    // A quadratic guide in body coordinates. The tail follows the stick in reverse.
    float bend() {
        return clamp(steer / Math.max(.55f, Math.abs(travel)));
    }

    static float advance(float phase, int pwm, float dt) {
        // Every third shoe is highlighted, with six display units per shoe.
        return (phase + pwm * (66f / 255f) * dt) % 18;
    }
}
