package cn.makerbot.remote;

/** Per-link manual setpoint. Device buttons change PWM by 20, not by one phone gear. */
final class SpeedSync {
    private int manual, pending = -1, expected = -1;
    private boolean probing, exact;
    private long lastSend = -1, lastQuery = -1;

    SpeedSync(int initialGear) { manual = pwm(initialGear); }

    static int pwm(int gear) { return gear * 255 / 9; }
    static int gear(int pwm) { return pwm == 0 ? 0 : Math.max(1, (pwm * 9 + 127) / 255); }

    static int parse(String line) {
        if (!line.startsWith("speed=") && !line.startsWith("manual_speed=")
                && !line.startsWith("SPEED_PWM=")) return -1;
        String v = line.substring(line.indexOf('=') + 1);
        if (v.isEmpty() || v.length() > 3) return -1;
        int n = 0;
        for (int i = 0; i < v.length(); ++i) {
            int digit = v.charAt(i) - '0';
            if (digit < 0 || digit > 9) return -1;
            n = n * 10 + digit;
        }
        return n > 255 ? -1 : n;
    }

    synchronized void probe() { probing = true; }
    synchronized boolean ready() { return !probing; }
    synchronized int manualPwm() { return manual; }
    synchronized boolean legacyFallback() {
        if (!probing) return false;
        probing = false;
        pending = manual;
        return true;
    }

    synchronized void select(int level) {
        manual = pwm(level);
        pending = manual;
    }

    synchronized void temporary(int level) { pending = pwm(level); }
    synchronized void restore() { pending = manual; }
    synchronized void restoreManual(int pwm) { pending = manual = pwm; }

    // A new manual event supersedes any queued automatic speed. A normal acknowledgement
    // must never push a delayed old value back into the slider or create another write.
    synchronized boolean accept(String line, int value, long now) {
        boolean button = line.startsWith("manual_speed=");
        boolean query = line.startsWith("SPEED_PWM=");
        if (query) exact = true;
        if (!button && pending >= 0) return false;
        if (!button && expected >= 0 && value != expected &&
                (!query || now - lastSend < 1000)) return false;
        if (!button && !query && value != expected) return false;
        probing = false;
        expected = pending = -1;
        if (!button && !query) return false;
        manual = value;
        return true;
    }

    synchronized String next(long now, boolean allowQuery) {
        if (pending >= 0) {
            int level = gear(pending);
            expected = pending;
            pending = -1;
            lastSend = now;
            if (exact && pwm(level) != expected) return "@V=" + expected + "\n";
            expected = pwm(level);
            return Integer.toString(level);
        }
        if (allowQuery && exact && now - lastSend >= 1200 && now - lastQuery >= 3000) {
            lastQuery = now;
            return "@V?\n";
        }
        return null;
    }
}
