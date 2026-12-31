package cn.makerbot.remote;

/** Screen-relative gravity, calibrated on each new hold. No Android dependencies. */
final class TiltInput {
    static final long MAX_AGE_MS = 250;
    private long sampleAt = -1;
    private float roll, pitch, centerRoll, centerPitch;
    private boolean held;
    private float x, y;

    void reset() {
        release();
        sampleAt = -1;
    }

    void release() {
        held = false;
        x = y = 0;
    }

    boolean fresh(long now) {
        return sampleAt >= 0 && now >= sampleAt && now - sampleAt < MAX_AGE_MS;
    }

    boolean begin(long now) {
        release();
        if (!fresh(now) || Math.hypot(roll, pitch) > 35) return false;
        centerRoll = roll;
        centerPitch = pitch;
        held = true;
        return true;
    }

    // Surface rotation is expressed in quarter turns. Lower the far edge to advance.
    void sample(float gx, float gy, float gz, int rotation, long at, long now) {
        double gravity = Math.sqrt(gx * gx + gy * gy + gz * gz);
        if (!(gravity >= 6 && gravity <= 14 && gz > gravity * 0.42) ||
                now - at >= MAX_AGE_MS || at > now + 2 || (held && !fresh(at))) {
            reset();
            return;
        }
        float sx = gx, sy = gy;
        switch (rotation) {
            case 1: sx = -gy; sy = gx; break;
            case 2: sx = -gx; sy = -gy; break;
            case 3: sx = gy; sy = -gx; break;
        }
        float r = (float)Math.toDegrees(Math.atan2(-sx, gz));
        float p = (float)Math.toDegrees(Math.atan2(sy, gz));
        float blend = fresh(at) ? (float)(1 - Math.exp(-(at - sampleAt) / 55.0)) : 1;
        roll += (r - roll) * blend;
        pitch += (p - pitch) * blend;
        sampleAt = Math.min(now, at);
        if (!held) return;
        float dx = roll - centerRoll, dy = pitch - centerPitch;
        double distance = Math.hypot(dx, dy);
        // Match DriveInput's engage threshold (0.20) immediately outside the dead zone.
        double gain = distance < 6 ? 0 : Math.min(1, 0.21 + (distance - 6) * 0.04) / distance;
        x = (float)(dx * gain);
        y = (float)(dy * gain);
    }

    boolean active(long now) { return held && fresh(now); }
    float rollDegrees() { return roll; }
    float pitchDegrees() { return pitch; }
    float x() { return x; }
    float y() { return y; }
}
