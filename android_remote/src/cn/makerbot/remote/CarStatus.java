package cn.makerbot.remote;

final class CarStatus {
    static final long RANGE_POLL_MS = 800;
    static final long LOCK_POLL_MS = 1500;
    static final long RANGE_MAX_AGE_MS = 2500;

    private static final String DISTANCE_PREFIX = "distance_cm=";
    private long rangeAt = -1;
    private long lockAt = -1, frontAt = -1, avoidanceAt = -1;
    private String range = "等待测距";
    private int distanceCm = -1;
    private boolean rangeFault;
    private boolean frontBlocked;
    private boolean avoidanceOn;
    private boolean locked;
    private boolean rangeReady;

    void reset() {
        rangeAt = -1;
        lockAt = frontAt = avoidanceAt = -1;
        range = "等待测距";
        distanceCm = -1;
        rangeFault = false;
        frontBlocked = false;
        avoidanceOn = false;
        locked = false;
        rangeReady = false;
    }

    // Commit the entire sensor snapshot before evaluating any control interlocks.
    void accept(LabSample s) {
        rangeAt = lockAt = frontAt = avoidanceAt = s.receivedAt;
        distanceCm = s.cm;
        range = s.cm >= 0 ? s.cm + " cm" : s.cm == -1 ? "无回波" : s.cm == -2 ? "测距异常" : "等待测距";
        rangeFault = s.cm == -2;
        rangeReady = s.cm >= -1;
        frontBlocked = s.has(LabSample.BLOCKED);
        locked = s.has(LabSample.LOCKED);
        avoidanceOn = s.has(LabSample.AVOIDANCE);
    }

    /** Returns true for messages used by the persistent status display. */
    boolean accept(String message, long receivedAt) {
        if (message.startsWith(DISTANCE_PREFIX)) {
            try {
                int cm = Integer.parseInt(message.substring(DISTANCE_PREFIX.length()).trim());
                if (cm < 0 || cm > 1000) return false;
                range = cm + " cm";
                distanceCm = cm;
            } catch (NumberFormatException ignored) {
                return false;
            }
        } else if (message.equals("distance=NO_ECHO")) {
            range = "无回波";
        } else if (message.equals("distance=NO_SAMPLE")) {
            range = "等待测距";
        } else if (message.equals("distance=FAULT") || message.startsWith("RANGE FAULT")) {
            range = "测距异常";
        } else {
            if (message.equals("front=CLEAR")) {
                frontAt = receivedAt;
                frontBlocked = false;
            } else if (message.equals("front=BLOCKED") || message.startsWith("BLOCKED") ||
                    message.startsWith("OBSTACLE:")) {
                frontAt = receivedAt;
                frontBlocked = true;
            }
            else if (message.equals("avoidance=ON") || message.equals("avoidance=OFF")) {
                avoidanceAt = receivedAt;
                avoidanceOn = message.endsWith("ON");
            }
            else if (message.equals("STOP LATCHED") ||
                    (message.startsWith("keys=") && message.endsWith(" locked=1"))) {
                locked = true;
                lockAt = receivedAt;
            }
            else if (message.equals("STOP UNLOCKED") ||
                    (message.startsWith("keys=") && message.endsWith(" locked=0"))) {
                locked = false;
                lockAt = receivedAt;
            }
            else return false;
            return true;
        }
        if (!message.startsWith(DISTANCE_PREFIX)) distanceCm = -1;
        rangeAt = receivedAt;
        rangeFault = message.equals("distance=FAULT") || message.startsWith("RANGE FAULT");
        rangeReady = !rangeFault && !message.equals("distance=NO_SAMPLE");
        return true;
    }

    String danceBlockReason(long now) {
        return motionBlockReason(now, false);
    }

    boolean clearBeyond(int cm, long since, long now) {
        return sampledAfter(since) && distanceCm > cm &&
                motionBlockReason(now, false) == null;
    }

    boolean sampledAfter(long since) { return rangeAt > since && frontAt >= rangeAt; }

    String motionBlockReason(long now, boolean waitingClear) {
        if (locked) return "机身停车键已锁定。请松开 K1，再长按 K1 两秒解锁。";
        if (lockAt < 0) return "正在等小车回传机身锁定状态，请稍后再试。";
        if (rangeAt < 0 || frontAt < 0) return "正在等小车回传前方测距，请稍后再试。";
        if (stale(now) || now - frontAt >= RANGE_MAX_AGE_MS)
            return "前方测距数据已过期，请检查蓝牙连接。";
        if (now - lockAt >= 3 * LOCK_POLL_MS) return "机身锁定状态已过期，请检查蓝牙连接。";
        if (rangeFault) return "前方测距异常，请检查超声波探头。";
        if (!rangeReady) return "超声波还在等待首次测距，请稍后再试。";
        if (!avoidanceOn) return "防撞已关闭。请在遥控页开启防撞。";
        if (now - avoidanceAt >= RANGE_MAX_AGE_MS) return "防撞状态已过期，请检查蓝牙连接。";
        if (frontBlocked && !waitingClear) return "前方受阻。请移开车头前的物体，等距离状态刷新后再试。";
        return null;
    }

    boolean stale(long now) {
        return rangeAt >= 0 && now - rangeAt >= RANGE_MAX_AGE_MS;
    }

    boolean locked() { return locked; }

    int validDistanceCm(long now) {
        return rangeReady && !stale(now) ? distanceCm : -1;
    }

    boolean obstacle(long now) {
        return frontBlocked && frontAt >= 0 && now - frontAt < RANGE_MAX_AGE_MS;
    }

    boolean blocksForward(long now) {
        return avoidanceOn && (frontBlocked || rangeFault || stale(now));
    }

    String distance(long now) {
        return stale(now) ? "暂无更新" : range;
    }

    String warning(long now) {
        if (locked) return "机身已锁定 · 长按 K1 两秒解锁";
        if (stale(now)) return avoidanceOn ? "测距未更新 · 已暂停前进" : null;
        if (rangeFault) return "测距异常 · 请检查探头";
        if (frontBlocked && avoidanceOn) return "前进受阻 · 可重新推杆倒车";
        return null;
    }

    String summary(long now, boolean imuReady) {
        String value = distance(now);
        String text = value.endsWith(" cm") ? "前方 " + value :
                (stale(now) || value.equals("等待测距") ? "前方距离 · " : "前方 · ") + value;
        if (locked) return text + "  |  机身已锁定";
        if (!imuReady) return text + "  |  IMU 未就绪";
        if (!stale(now) && frontBlocked && avoidanceOn) {
            return text + (rangeFault ? "  |  防撞已拦截" : "  |  前进受阻");
        }
        return text;
    }

    boolean needsAttention(long now) {
        boolean rangeCurrent = rangeAt >= 0 && now - rangeAt < RANGE_MAX_AGE_MS;
        return locked || (rangeCurrent && (rangeFault || (frontBlocked && avoidanceOn)));
    }
}
