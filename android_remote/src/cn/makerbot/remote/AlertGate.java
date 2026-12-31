package cn.makerbot.remote;

/** One notification per episode, including overlapping range and alarm reports. */
final class AlertGate {
    private long clearedAt = -1, lastPulse = -1;
    private boolean latched;

    boolean update(boolean active, boolean canPulse, long now) {
        if (clearedAt >= 0 && now - clearedAt >= 800) latched = false;
        if (!active) {
            if (clearedAt == -1) clearedAt = now;
            return false;
        }
        clearedAt = -1;
        if (latched) return false;
        latched = true;
        if (!canPulse || (lastPulse >= 0 && now - lastPulse < 2500)) return false;
        lastPulse = now;
        return true;
    }
}
