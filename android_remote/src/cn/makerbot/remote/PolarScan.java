package cn.makerbot.remote;

import java.util.Arrays;

/** Sparse observations relative to the first stationary heading. Display only. */
final class PolarScan {
    static final int SECTORS = 36;
    static final long MAX_GAP_MS = 900;
    private static final long SETTLE_MS = 180;
    // TEL carries device uptime, not the individual sonar trigger timestamp.
    // Allow more than one 70 ms sonar cycle between independent observations.
    private static final long MIN_SPACING_MS = 120, MAX_SPACING_MS = 500;
    private static final int WINDOW = 5, QUORUM = 3;
    enum State { SETTLING, TURNING, COLLECTING, STABLE, UNSTABLE, NO_ECHO, FAULT, UNKNOWN }
    State state = State.SETTLING;
    private final int[] cm = new int[SECTORS];
    private final int[] readings = new int[WINDOW], sorted = new int[WINDOW];
    private long previousTime = -1, stillAt = -1, lastDeviceTime = -1;
    private long stillDeviceAt, collectedAt, collectedDeviceAt;
    private int origin, stillYaw, sector, size;
    private boolean initialized;
    int bearing10;
    boolean stationary;

    void clear() {
        Arrays.fill(cm, 0);
        initialized = stationary = false;
        stillAt = previousTime = lastDeviceTime = -1;
        bearing10 = 0;
        size = 0;
        state = State.SETTLING;
    }

    boolean fresh(long now) {
        return previousTime >= 0 && now >= previousTime && now - previousTime < MAX_GAP_MS;
    }

    long remainingMs(long now) { return fresh(now) ? MAX_GAP_MS - (now - previousTime) : 0; }

    int count() {
        int n = 0;
        for (int value : cm) if (value > 0) n++;
        return n;
    }

    int at(int i) { return cm[i]; }
    int collected() { return size; }
    int currentCm() { return stationary ? cm[sector] : 0; }

    boolean canTurn(long now) { return initialized && fresh(now); }

    // A moved origin, lost reference or missing packets invalidate the old map.
    void accept(LabSample s) {
        if (s == null || !s.has(LabSample.IMU) || s.has(LabSample.AUTO) || s.has(LabSample.LOCKED)
                || s.has(LabSample.TURNING) || s.left * s.right > 0 || s.roundTripMs >= MAX_GAP_MS) {
            clear();
            return;
        }
        if (s.millis == lastDeviceTime) {
            // Replayed packets must never keep the turn permission alive.
            if (!fresh(s.receivedAt)) clear();
            return;
        }
        if (!fresh(s.receivedAt) || s.millis < lastDeviceTime ||
                s.millis - lastDeviceTime >= MAX_GAP_MS) clear();
        previousTime = s.receivedAt;
        lastDeviceTime = s.millis;
        if (initialized) bearing10 = (int)(((long)origin - s.yaw10) % 3600 + 3600) % 3600;
        if (s.left != 0 || s.right != 0 || Math.abs((long)s.rate10) > 40) {
            stillAt = -1;
            stationary = false;
            size = 0;
            state = State.TURNING;
            return;
        }
        if (stillAt < 0 || Math.abs((long)s.yaw10 - stillYaw) > 15) {
            stationary = false;
            size = 0;
            state = State.SETTLING;
            stillAt = s.receivedAt;
            stillDeviceAt = s.millis;
            stillYaw = s.yaw10;
            return;
        }
        if (s.receivedAt - stillAt < SETTLE_MS || s.millis - stillDeviceAt < SETTLE_MS) return;
        if (!initialized) {
            initialized = true;
            origin = s.yaw10;
        }
        if (!stationary) {
            // Anchor the bin for this stop so jitter across a 5-degree boundary
            // cannot combine samples from two stops or paint two adjacent dots.
            stationary = true;
            sector = ((bearing10 + 50) / 100) % SECTORS;
            cm[sector] = 0;
        }
        if (s.cm <= 0) {
            size = cm[sector] = 0;
            state = s.cm == -1 ? State.NO_ECHO : s.cm == -2 ? State.FAULT : State.UNKNOWN;
            return;
        }
        if (size > 0) {
            long hostGap = s.receivedAt - collectedAt, deviceGap = s.millis - collectedDeviceAt;
            if (hostGap > MAX_SPACING_MS || deviceGap > MAX_SPACING_MS) size = 0;
            else if (hostGap < MIN_SPACING_MS || deviceGap < MIN_SPACING_MS) return;
        }
        collectedAt = s.receivedAt;
        collectedDeviceAt = s.millis;
        if (size == WINDOW) {
            System.arraycopy(readings, 1, readings, 0, WINDOW - 1);
            size--;
        }
        readings[size++] = s.cm;
        cm[sector] = 0;
        if (size < QUORUM) {
            state = State.COLLECTING;
            return;
        }
        System.arraycopy(readings, 0, sorted, 0, size);
        Arrays.sort(sorted, 0, size);
        int center = median(0, size);
        int tolerance = Math.max(3, center / 20);
        int begin = 0, end = size;
        while (begin < end && sorted[begin] < center - tolerance) begin++;
        while (end > begin && sorted[end - 1] > center + tolerance) end--;
        // A lone spike may be ignored, but two consecutive changes mean that
        // a previously stable cluster may no longer describe the scene.
        if (end - begin < QUORUM || (Math.abs(s.cm - center) > tolerance &&
                Math.abs(readings[size - 2] - center) > tolerance)) {
            state = State.UNSTABLE;
            return;
        }
        cm[sector] = median(begin, end);
        state = State.STABLE;
    }

    private int median(int begin, int end) {
        return (sorted[(begin + end - 1) / 2] + sorted[(begin + end) / 2] + 1) / 2;
    }
}
