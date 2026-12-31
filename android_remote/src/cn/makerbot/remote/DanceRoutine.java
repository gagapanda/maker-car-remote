package cn.makerbot.remote;

final class DanceRoutine {
    static final int BEAT_MS = 500;
    static final int DURATION_MS = 48 * BEAT_MS;
    static final int SPEED_LEVEL = 6;
    static final float TRAVEL = 0.82f;

    // Clockwise from the front of the car. Repeat a direction to hold it.
    private static final int[] BEATS = {0, 2, 6, 8, 10, 12, 16, 18, 22, 24, 26, 28, 32, 34, 38, 40, 42, 46, 48};
    private static final int[] ANGLES = {-45, 0, 45, 45, 90, 90, 135, 180, 225, 225, 270, 270, 315, 360, 405, 405, 360, 315, 315};

    static double angleAt(long elapsed) {
        double beat = Math.max(0, Math.min(DURATION_MS, elapsed)) / (double) BEAT_MS;
        for (int i = 1; i < BEATS.length; i++) {
            if (beat <= BEATS[i]) {
                double fraction = (beat - BEATS[i - 1]) / (BEATS[i] - BEATS[i - 1]);
                return ANGLES[i - 1] + (ANGLES[i] - ANGLES[i - 1]) * fraction;
            }
        }
        return ANGLES[ANGLES.length - 1];
    }
}
