package cn.makerbot.remote;

/** One reply to @E. Raw tenths and flags are kept intact for the data log. */
final class LabSample {
    static final int BLOCKED = 1, AVOIDANCE = 2, LOCKED = 4, IMU = 8,
            HEADING = 16, TURNING = 32, AUTO = 64;
    final long millis, receivedAt, roundTripMs;
    final int yaw10, rate10, error10, cm, left, right, flags;

    private LabSample(String[] fields, long receivedAt, long roundTripMs) {
        millis = Long.parseLong(fields[0]);
        yaw10 = Integer.parseInt(fields[1]);
        rate10 = Integer.parseInt(fields[2]);
        error10 = Integer.parseInt(fields[3]);
        cm = Integer.parseInt(fields[4]);
        left = Integer.parseInt(fields[5]);
        right = Integer.parseInt(fields[6]);
        flags = Integer.parseInt(fields[7]);
        this.receivedAt = receivedAt;
        this.roundTripMs = roundTripMs;
    }

    static LabSample parse(String line, long receivedAt, long roundTripMs) {
        if (line == null || !line.startsWith("TEL=") || line.length() > 96 || receivedAt < 0) return null;
        String[] fields = line.substring(4).split(",", -1);
        if (fields.length != 8) return null;
        try {
            LabSample s = new LabSample(fields, receivedAt, roundTripMs);
            if (s.millis < 0 || s.millis > 0xffffffffL || s.cm < -3 || s.cm > 1000 ||
                    s.left < -255 || s.left > 255 || s.right < -255 || s.right > 255 ||
                    s.flags < 0 || s.flags > 127) return null;
            return s;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    boolean has(int mask) { return (flags & mask) == mask; }
}
