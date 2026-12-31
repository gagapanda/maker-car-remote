package cn.makerbot.remote;

final class Dashboard130Check {
    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }

    private static LabSample at(long time, int angle, int cm, int left, int right, int flags) {
        return LabSample.parse("TEL=" + time + "," + angle + ",0,0," + cm + "," + left + "," +
                right + "," + flags, time, 20);
    }

    public static void main(String[] args) {
        AlertGate gate = new AlertGate();
        check(gate.update(true, true, 0), "first alert");
        check(!gate.update(true, true, 5000), "repeated alert");
        gate.update(false, true, 5200);
        check(!gate.update(true, true, 5600), "brief clear retriggered");
        gate.update(false, true, 5800);
        check(gate.update(true, true, 6800), "new episode missed");
        gate.update(false, true, 6900);
        check(!gate.update(true, true, 7900), "cooldown");
        gate.update(false, true, 8000);
        check(!gate.update(true, false, 12000) && !gate.update(true, true, 12500), "mute");
        CarStatus car = new CarStatus();
        car.accept(at(100, 0, 8, 0, 0, 9));
        check(car.obstacle(101) && !car.blocksForward(101), "warning independent of avoidance");
        check(!car.obstacle(2600) && car.validDistanceCm(2600) < 0, "stale obstacle");

        PolarScan scan = new PolarScan();
        scan.accept(at(100, 3570, 80, 0, 0, 10));
        check(scan.count() == 0 && !scan.canTurn(100), "settling");
        scan.accept(at(300, 3570, 80, 0, 0, 10));
        check(scan.count() == 0 && scan.canTurn(301), "reference before first reliable point");
        scan.accept(at(500, 3570, 79, 0, 0, 10));
        scan.accept(at(700, 3570, 81, 0, 0, 10));
        check(scan.at(0) == 80, "initial direction");
        scan.accept(at(900, 3870, 42, -90, 91, 10));
        check(scan.count() == 1 && !scan.stationary, "moving sample plotted");
        scan.accept(at(1100, 3870, 43, 0, 0, 10));
        scan.accept(at(1300, 3870, 44, 0, 0, 10));
        scan.accept(at(1500, 3870, 45, 0, 0, 10));
        scan.accept(at(1700, 3870, 43, 0, 0, 10));
        check(scan.at(33) == 44 && scan.count() == 2, "left turn convention");
        scan.accept(at(1900, 3870, -1, 0, 0, 10));
        check(scan.at(33) == 0 && !scan.canTurn(2800), "no echo or link loss");
        scan.accept(at(2900, 3870, 45, 0, 0, 10));
        check(scan.count() == 0, "gap kept reference");
        scan.accept(at(3100, 3870, 45, 0, 0, 10));
        scan.accept(at(3300, 3870, 50, 45, 45, 10));
        check(scan.count() == 0, "translation invalidates origin");
        DriveInput drive = new DriveInput();
        drive.turn('L', 45);
        check("S".equals(drive.next(0)), "unsupported angle fell back to 90");
        drive.setProtectedTurns(true);
        drive.turn('R', 135);
        check("@QR135\n".equals(drive.next(5)), "angle frame");
        check("@QK\n".equals(drive.next(125)), "angle heartbeat");
        drive.finishTurn();
        check(drive.next(250) == null, "heartbeat persisted");
        drive.turn('L', 14);
        check("S".equals(drive.next(251)), "bad angle");
        System.out.println("Alert gating, age checks, sparse polar scanning and custom turns: PASS");
    }
}
