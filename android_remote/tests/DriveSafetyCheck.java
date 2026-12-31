package cn.makerbot.remote;

import java.util.Objects;

/** Run with javac/java alongside DriveInput, DanceRoutine and CarStatus. */
final class DriveSafetyCheck {
    private static void require(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static void frame(DriveInput input, long now, String expected) {
        String actual = input.next(now);
        require(Objects.equals(expected, actual), now + " ms: expected " + expected + ", got " + actual);
    }

    private static void takeover(boolean heartbeat) {
        DriveInput input = new DriveInput();
        input.setProtectedTurns(heartbeat);
        input.turn('L');
        frame(input, 0, heartbeat ? "@QL\n" : "L");
        input.move(0, -0.05f);
        frame(input, 120, heartbeat ? "@QK\n" : null);
        input.move(0, -1);
        frame(input, 121, "S");
        frame(input, 122, "@JC864\n");
        frame(input, 240, "@JC864\n");
        input.release();
        frame(input, 241, "S");
        frame(input, 500, null);
    }

    private static void watchdog() {
        DriveInput input = new DriveInput();
        input.pulse(0);
        input.move(0, -1);
        frame(input, 0, "@JC864\n");
        input.pulse(100);
        frame(input, 449, "@JC864\n");
        frame(input, 450, "S");
        input.move(0, -1);
        frame(input, 510, null);
        require(input.pulse(520), "lost UI stall");
        frame(input, 521, null);
        input.setProtectedTurns(true);
        input.turn('R');
        frame(input, 522, "@QR\n");
        frame(input, 870, "S");
        frame(input, 990, null);
        input.pulse(1000);
        input.startDance();
        frame(input, 1000, "S");
        require(input.next(1001).startsWith("@J"), "dance did not start");
        require(input.pulse(1350), "UI resumed before writer detected stall");
        frame(input, 1350, "S");
        frame(input, 1400, null);
    }

    private static void obstacle() {
        DriveInput input = new DriveInput();
        input.move(0, -1);
        frame(input, 0, "@JC864\n");
        input.setForwardBlocked(true);
        frame(input, 1, "S");
        require(input.takeRejectedGesture(), "held gesture not rejected");
        input.setForwardBlocked(false);
        frame(input, 100, null);
        input.setHeadingMode(true);
        frame(input, 101, "S");
        input.updateHeading(90, 102, 102);
        input.setForwardBlocked(true);
        input.moveOnScreen(-1, 0, 103);
        frame(input, 103, "@J0064\n");
        input.updateHeading(-90, 104, 104);
        frame(input, 104, "S");
        require(input.takeRejectedGesture(), "heading change bypassed obstacle");
        CarStatus status = new CarStatus();
        status.accept("keys=1111 idle=1111 locked=0", 0);
        status.accept("distance_cm=87", 2300);
        status.accept("front=CLEAR", 2300);
        status.accept("avoidance=ON", 2300);
        require(status.danceBlockReason(4499) == null, "fresh telemetry rejected");
        require(status.danceBlockReason(4500) != null, "old lock status accepted");
        require(status.blocksForward(4800), "stale ranging did not inhibit forward");
        status.accept("avoidance=OFF", 4801);
        require(!status.blocksForward(4801), "disabled avoidance still blocking");
    }

    public static void main(String[] args) {
        takeover(true);
        takeover(false);
        watchdog();
        obstacle();
        System.out.println("UI stall, turn takeover, blocked heading and stale status: PASS");
    }
}
