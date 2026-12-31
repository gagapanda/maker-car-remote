package cn.makerbot.remote;

final class DriveInput {
    static final long REPEAT_MS = 90;
    static final long UI_PULSE_MS = 100;
    static final long UI_TIMEOUT_MS = 350;
    private static final long CHANGE_MS = 30;
    private static final long TURN_HEARTBEAT_MS = 120;
    private static final long TURN_HEARTBEAT_LIMIT_MS = 4200;
    private static final long DANCE_FRAME_MS = 45;
    private static final long DANCE_MAX_FRAME_GAP_MS = 350;
    static final long HEADING_MAX_AGE_MS = 500;
    static final int ALARM_MIN_CM = 5;
    static final int ALARM_MAX_CM = 100;
    static final int ALARM_DEFAULT_CM = 10;
    private static final float ENGAGE = 0.20f;
    private static final float RELEASE = 0.14f;
    private static final float AXIS_DEAD_ZONE = 0.10f;
    private static final String HEX = "0123456789ABCDEF";

    private boolean moving;
    private int throttle, steering;
    private char pendingTurn;
    private int turnDegrees = 90;
    private boolean protectedTurns;
    private long turnHeartbeatAt, turnUntil;
    private long uiAt = -1;
    private boolean uiStalled;
    private boolean forwardBlocked;
    private boolean gestureRejected;
    private boolean stopPending;
    private long repeatAt, changeAt;
    private long moveUntil;
    private int sentThrottle, sentSteering;
    private boolean alarmOn;
    private boolean alarmPending;
    private int alarmDistanceCm = ALARM_DEFAULT_CM;
    private boolean alarmDistancePending;
    private int alarmDistanceAwaiting = -1;
    private boolean alarmHit;
    private int alarmHitDistanceCm = -1;
    private boolean headingMode;
    private long headingAt = -1;
    private double headingRadians;
    private float screenX, screenY;
    enum DanceState { IDLE, RUNNING, COMPLETE, INTERRUPTED }
    private DanceState dance = DanceState.IDLE;
    private long danceStartedAt = -1, danceFrameAt;

    // The writer must not keep a car moving if the UI cannot process a release.
    private void checkUi(long now) {
        if (uiAt < 0 || now - uiAt < UI_TIMEOUT_MS) return;
        if (moving || pendingTurn != 0 || turnUntil != 0 || isDancing()) {
            stop();
            uiStalled = true;
        }
    }

    synchronized boolean pulse(long now) {
        checkUi(now);
        uiAt = now;
        boolean interrupted = uiStalled;
        uiStalled = false;
        return interrupted;
    }

    synchronized void setForwardBlocked(boolean blocked) {
        forwardBlocked = blocked;
        rejectBlockedGesture();
    }

    // Test throttle after the heading transform, so reversing is still possible.
    private void rejectBlockedGesture() {
        if (forwardBlocked && moving && throttle > 0) {
            release();
            gestureRejected = true;
        }
    }

    synchronized boolean takeRejectedGesture() {
        boolean rejected = gestureRejected;
        gestureRejected = false;
        return rejected;
    }

    synchronized void setHeadingMode(boolean enabled) {
        stop();
        headingMode = enabled;
        headingAt = -1;
    }

    synchronized void invalidateHeading() {
        headingAt = -1;
        if (headingMode && moving) release();
    }

    synchronized void updateHeading(double clockwiseDegrees, long sampleAt, long now) {
        if (!headingMode) return;
        if (moving && !headingFresh(now)) release();
        headingRadians = Math.toRadians(clockwiseDegrees);
        headingAt = sampleAt;
        if (moving) moveOnScreen(screenX, screenY, now);
    }

    synchronized void moveOnScreen(float x, float y, long now) {
        if (!headingMode) {
            move(x, y);
            return;
        }
        if (!headingFresh(now)) {
            release();
            return;
        }
        screenX = x;
        screenY = y;
        double cosine = Math.cos(headingRadians);
        double sine = Math.sin(headingRadians);
        move((float) (x * cosine + y * sine), (float) (-x * sine + y * cosine));
    }

    private boolean headingFresh(long now) {
        return headingAt >= 0 && now - headingAt < HEADING_MAX_AGE_MS;
    }

    synchronized void move(float x, float y) {
        if (isDancing() || uiStalled || gestureRejected) return;
        double travel = Math.hypot(x, y);
        if (travel <= RELEASE) {
            release();
            return;
        }
        if (!moving && travel < ENGAGE) return;
        if (!moving) repeatAt = 0;
        // The firmware ignores joystick packets during a turn. Explicitly
        // cancel it before the first manual frame, including on legacy cars.
        if (turnUntil != 0) {
            finishTurn();
            stopPending = true;
        }
        moving = true;
        pendingTurn = 0;
        setAxes(x, y);
        rejectBlockedGesture();
    }

    private void setAxes(float x, float y) {
        throttle = axis(-y);
        steering = axis(x);
        // In both modes, a diagonal reverse command steers the tail toward
        // the stick. The wire protocol describes the nose's turn direction.
        if (throttle < 0) steering = -steering;
    }

    private static int axis(float value) {
        float scaled = (Math.min(1f, Math.abs(value)) - AXIS_DEAD_ZONE) / (1f - AXIS_DEAD_ZONE);
        return Math.round(Math.copySign(Math.max(0f, scaled), value) * 100);
    }

    synchronized void release() {
        moveUntil = 0;
        if (moving) stopPending = true;
        moving = false;
        throttle = steering = 0;
    }

    synchronized void stop() {
        release();
        gestureRejected = false;
        pendingTurn = 0;
        finishTurn();
        dance = DanceState.IDLE;
        stopPending = true;
    }

    synchronized void turn(char direction) {
        turn(direction, 90);
    }

    synchronized void turn(char direction, int degrees) {
        if ((direction != 'L' && direction != 'R') || degrees < 15 || degrees > 180 ||
                (degrees != 90 && !protectedTurns)) {
            stop();
            return;
        }
        if (isDancing() || uiStalled) return;
        release();
        turnDegrees = degrees;
        pendingTurn = direction;
    }

    synchronized void setProtectedTurns(boolean enabled) {
        protectedTurns = enabled;
        if (!enabled) finishTurn();
    }

    synchronized void finishTurn() {
        turnUntil = 0;
    }

    // The proximity alarm is a local mode on the car: it does not depend on
    // the stick, heading alignment or link heartbeat, so no periodic resend.
    synchronized void setAlarm(boolean on) {
        alarmOn = on;
        alarmPending = true;
        if (!on) clearAlarmHit();
    }

    // Sync the button with the state reported by firmware without discarding
    // a toggle that has not been written to the socket yet.
    synchronized void markAlarm(boolean on) {
        if (!alarmPending) alarmOn = on;
        if (!on) clearAlarmHit();
    }

    synchronized boolean isAlarmOn() { return alarmOn; }

    // The car reports ALARM_HIT=1 when the measured distance is at or below the
    // alarm threshold, ALARM_HIT=0 when it leaves, and ALARM_DIST=<cm> with
    // every repeated beep so the phone can show the live distance.
    synchronized void markAlarmHit(boolean hit) {
        alarmHit = hit;
        if (!hit) alarmHitDistanceCm = -1;
    }

    synchronized void markAlarmHitDistance(int cm) {
        if (cm < 0 || !alarmOn) return;
        alarmHit = true;
        alarmHitDistanceCm = cm;
    }

    synchronized boolean isAlarmHit() { return alarmHit; }

    synchronized int alarmHitDistanceCm() { return alarmHitDistanceCm; }

    private void clearAlarmHit() {
        alarmHit = false;
        alarmHitDistanceCm = -1;
    }

    synchronized void setAlarmDistance(int cm) {
        alarmDistanceCm = Math.max(ALARM_MIN_CM, Math.min(ALARM_MAX_CM, cm));
        alarmDistancePending = true;
        alarmDistanceAwaiting = -1;
    }

    // Returns false when the echo is stale: either a new distance is waiting to
    // be sent or the firmware reported a value that is not the one in flight.
    synchronized boolean markAlarmDistance(int cm) {
        cm = Math.max(ALARM_MIN_CM, Math.min(ALARM_MAX_CM, cm));
        if (alarmDistanceAwaiting >= 0 && cm != alarmDistanceAwaiting) return false;
        alarmDistanceAwaiting = -1;
        if (alarmDistancePending) return false;
        alarmDistanceCm = cm;
        return true;
    }

    synchronized int alarmDistance() { return alarmDistanceCm; }

    synchronized void resetAlarmDistanceSync() {
        alarmDistancePending = false;
        alarmDistanceAwaiting = -1;
    }

    synchronized boolean isMoving() { return moving; }

    synchronized boolean timedMove(boolean forward, long until) {
        return timedMove(0, forward ? -1 : 1, until);
    }

    synchronized boolean timedMove(float x, float y, long until) {
        move(x, y);
        if (!moving) return false;
        moveUntil = until;
        return true;
    }

    synchronized void startDance() {
        if (uiStalled) return;
        stop();
        dance = DanceState.RUNNING;
        danceStartedAt = -1;
    }

    synchronized boolean isDancing() { return dance == DanceState.RUNNING; }

    synchronized DanceState danceState() { return dance; }

    synchronized long danceElapsed(long now) {
        return danceStartedAt < 0 ? 0 : now - danceStartedAt;
    }

    private String danceFrame(long now) {
        if (danceStartedAt < 0) {
            danceStartedAt = now;
        } else {
            if (now - danceStartedAt >= DanceRoutine.DURATION_MS) {
                dance = DanceState.COMPLETE;
                return "S";
            }
            if (now - danceFrameAt >= DANCE_MAX_FRAME_GAP_MS) {
                dance = DanceState.INTERRUPTED;
                return "S";
            }
            if (now - danceFrameAt < DANCE_FRAME_MS) return null;
        }
        danceFrameAt = now;
        double angle = Math.toRadians(DanceRoutine.angleAt(now - danceStartedAt));
        setAxes(DanceRoutine.TRAVEL * (float) Math.sin(angle),
                -DanceRoutine.TRAVEL * (float) Math.cos(angle));
        return joystickFrame();
    }

    synchronized String next(long now) {
        checkUi(now);
        if (moveUntil != 0 && now >= moveUntil) release();
        if (headingMode && moving && !headingFresh(now)) release();
        if (stopPending) {
            stopPending = false;
            return "S";
        }
        if (isDancing()) return danceFrame(now);
        if (pendingTurn != 0) {
            char direction = pendingTurn;
            pendingTurn = 0;
            turnUntil = now + TURN_HEARTBEAT_LIMIT_MS;
            if (!protectedTurns) return turnDegrees == 90 ? String.valueOf(direction) : "S";
            turnHeartbeatAt = now + TURN_HEARTBEAT_MS;
            return "@Q" + direction + (turnDegrees == 90 ? "" : Integer.toString(turnDegrees)) + "\n";
        }
        if (turnUntil != 0) {
            if (now >= turnUntil) {
                finishTurn();
            } else if (protectedTurns && now >= turnHeartbeatAt) {
                turnHeartbeatAt = now + TURN_HEARTBEAT_MS;
                return "@QK\n";
            }
        }
        if (alarmPending) {
            alarmPending = false;
            return alarmOn ? "@B1\n" : "@B0\n";
        }
        if (alarmDistancePending) {
            alarmDistancePending = false;
            alarmDistanceAwaiting = alarmDistanceCm;
            return "@B=" + alarmDistanceCm + "\n";
        }
        // Coalesce touch events. A new direction need not wait for the keepalive.
        boolean changed = throttle != sentThrottle || steering != sentSteering;
        if (moving && (now >= repeatAt || (changed && now >= changeAt))) {
            sentThrottle = throttle;
            sentSteering = steering;
            changeAt = now + CHANGE_MS;
            repeatAt = now + REPEAT_MS;
            return joystickFrame();
        }
        return null;
    }

    private String joystickFrame() {
        return new String(new char[] { '@', 'J', high(throttle), low(throttle),
                high(steering), low(steering), '\n' });
    }

    private static char high(int axis) { return HEX.charAt((axis + 100) >> 4); }
    private static char low(int axis) { return HEX.charAt((axis + 100) & 15); }
}
