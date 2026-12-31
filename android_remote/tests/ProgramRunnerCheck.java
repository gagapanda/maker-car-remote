package cn.makerbot.remote;

final class ProgramRunnerCheck implements ProgramRunner.Output {
    private final DriveInput input = new DriveInput();
    private final CarStatus status = new CarStatus();
    private int level = 5, beeps;

    public void speed(int gear) { level = gear; }
    public boolean horn() { beeps++; return true; }

    private void fresh(long time, int cm) {
        status.accept("distance_cm=" + cm, time);
        status.accept(cm <= 10 ? "front=BLOCKED" : "front=CLEAR", time);
        status.accept("avoidance=ON", time);
        status.accept("keys=1111 idle=1111 locked=0", time);
        input.setForwardBlocked(status.blocksForward(time));
        input.pulse(time);
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private ProgramRunner begin(String steps, long time) {
        fresh(time, 50);
        input.setProtectedTurns(true);
        return new ProgramRunner(ActionProgram.decode(steps), input, this, 5, time);
    }

    private void run() {
        ProgramRunner p = begin("2;SPEED:2;FORWARD:200;BACKWARD:100;HORN:0;STOP:0", 0);
        int forward = 0, reverse = 0;
        String finish = null;
        for (long t = 0; t < 6000 && finish == null; t += 25) {
            fresh(t, 50);
            finish = p.tick(t, status);
            String wire = input.next(t);
            if ("@JC864\n".equals(wire)) forward++;
            if ("@J0064\n".equals(wire)) reverse++;
            if (input.isMoving()) check(level == 2, "wrong driving gear");
        }
        check(finish != null && finish.contains("完成") && beeps == 2 &&
                forward >= 2 && reverse >= 2 && level == 5 && !input.isMoving(), "loop and restore");
        p = begin("1;SPEED:3;WAIT_CLEAR:30;FORWARD:1000", 7000);
        fresh(7000, 8);
        check(p.tick(7000, status) == null, "cannot prepare wait");
        p.tick(7150, status);
        p.tick(7250, status);
        fresh(7300, 30);
        p.tick(7300, status);
        status.accept("distance=NO_ECHO", 7350);
        p.tick(7350, status);
        check(p.position() == 2 && !input.isMoving(), "threshold or missing echo accepted");
        fresh(7400, 42);
        p.tick(7400, status);
        p.tick(7500, status);
        check(input.isMoving(), "fresh clear did not advance");
        fresh(7600, 9);
        check(p.tick(7600, status) != null && !input.isMoving() && level == 5, "obstacle");
        fresh(7800, 60);
        check(p.tick(7800, status) != null && !input.isMoving(), "resumed after abort");

        p = begin("1;LEFT:0;HORN:0", 8000);
        p.tick(8000, status);
        check("S".equals(input.next(8000)) && "@QL\n".equals(input.next(8010)), "turn order");
        p.reply("TURN LEFT 90", 8050);
        p.tick(8100, status);
        check(p.position() == 1, "moved before turn completion");
        p.reply("TURN DONE", 8150);
        p.tick(8150, status);
        check(p.position() == 2 && "S".equals(input.next(8150)), "done");
        p.cancel("manual");
        check("manual".equals(p.tick(8250, status)) && beeps == 2, "cancel pending action");

        p = begin("1;RIGHT:0;FORWARD:500", 9000);
        p.tick(9000, status);
        p.reply("TURN DONE", 9010);
        check(p.tick(9020, status) != null && !input.isMoving(), "unconfirmed turn");
        p = begin("1;LEFT:0;HORN:0", 10000);
        for (long t = 10000; t <= 14600; t += 100) {
            fresh(t, 55);
            finish = p.tick(t, status);
        }
        check(finish != null && finish.contains("回执") && beeps == 2, "missing reply");
        p = begin("1;WAIT_CLEAR:40;HORN:0", 15000);
        for (long t = 15000; t <= 25000; t += 100) {
            fresh(t, 30);
            finish = p.tick(t, status);
        }
        check(finish != null && finish.contains("超时") && beeps == 2, "wait limit");
        p = begin("1;FORWARD:100;HORN:0", 26000);
        p.tick(26000, status);
        input.next(26000);
        input.next(26015);
        check("S".equals(input.next(26100)), "writer deadline");
        check(p.tick(26400, status) != null && beeps == 2, "late UI resumed sequence");
        System.out.println("Action execution, repeats, stops, feedback and timeout: PASS");
    }

    public static void main(String[] args) { new ProgramRunnerCheck().run(); }
}
