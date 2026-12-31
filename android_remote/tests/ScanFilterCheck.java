package cn.makerbot.remote;

final class ScanFilterCheck {
    private static LabSample reading(long host, long device, int yaw, int rate, int cm, int flags) {
        return LabSample.parse("TEL=" + device + "," + yaw + "," + rate + ",0," + cm + ",0,0," + flags,
                host, 60);
    }

    private static void feed(PolarScan scan, long start, int yaw, int... values) {
        for (int cm : values) {
            scan.accept(reading(start, start, yaw, 0, cm, 10));
            start += 200;
        }
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    public static void main(String[] args) {
        PolarScan scan = new PolarScan();
        feed(scan, 0, 0, 230, 60, 3, 59);
        check(scan.state == PolarScan.State.UNSTABLE && scan.count() == 0, "weak consensus accepted");
        feed(scan, 800, 0, 61, 250);
        check(scan.at(0) == 60, "isolated high and low spikes");
        feed(scan, 1200, 0, 250);
        check(scan.at(0) == 0, "held superseded cluster");
        feed(scan, 1400, 0, 252);
        check(scan.at(0) == 250, "new cluster");
        for (int missing : new int[]{-1, -2, -3, 0}) {
            scan.clear();
            feed(scan, 0, 0, 44, 44, 44, 44, missing, 44, 44);
            check(scan.count() == 0 && scan.collected() == 2, "reused samples across gap " + missing);
        }
        scan.clear();
        feed(scan, 0, 0, 50, 50);
        scan.accept(reading(400, 200, 0, 0, 50, 10));
        scan.accept(reading(600, 201, 0, 0, 50, 10));
        check(scan.collected() == 1, "duplicate or too close");
        scan.accept(reading(800, 401, 0, 0, 50, 10));
        check(scan.collected() == 1 && scan.count() == 0, "old samples survived long pause");
        scan.accept(reading(1600, 401, 0, 0, 50, 10));
        check(!scan.canTurn(1700), "duplicate extended permission");
        scan.clear();
        feed(scan, 0, 0, 30, 30, 30);
        scan.accept(reading(600, 600, 0, 41, 30, 10));
        feed(scan, 800, 0, 30, 30, 30);
        check(!scan.stationary || scan.count() == 0, "mixed samples across motion");
        feed(scan, 1400, 0, 30);
        check(scan.at(0) == 30, "first heading after stop");
        feed(scan, 1600, -3590, 11, 11, 11, 11);
        check(scan.at(0) == 11 && scan.count() == 1, "north wrap");
        feed(scan, 2400, -90, 33, 32, 34, 33);
        check(scan.at(1) == 33 && scan.count() == 2, "next heading");
        scan.accept(reading(3200, 10, -90, 0, 30, 10));
        check(scan.count() == 0 && !scan.canTurn(3200), "device restarted");
        for (int flags : new int[]{2, 14, 42, 74}) {
            scan.clear();
            feed(scan, 0, 0, 12, 12, 12, 12);
            scan.accept(reading(800, 800, 0, 0, 12, flags));
            check(scan.count() == 0 && !scan.canTurn(800), "unsafe flags " + flags);
        }
        scan.clear();
        feed(scan, 0, 0, 12, 12, 12, 12);
        scan.accept(LabSample.parse("TEL=800,0,0,0,12,0,0,10", 800, 900));
        check(!scan.canTurn(800) && scan.count() == 0, "late reply");
        System.out.println("Scan median, jitter, invalid echo, frame age, motion and origin reset: PASS");
    }
}
