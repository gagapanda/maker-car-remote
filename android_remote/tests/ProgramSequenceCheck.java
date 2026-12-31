package cn.makerbot.remote;

import cn.makerbot.remote.ActionProgram.Kind;
import cn.makerbot.remote.ActionProgram.Step;
import java.util.ArrayList;
import java.util.List;

/** Exercising shared execution semantics without opening a serial connection. */
final class ProgramSequenceCheck implements ProgramRunner.Output {
    private final DriveInput drive = new DriveInput();
    private final CarStatus status = new CarStatus();
    private final List<String> effects = new ArrayList<>();
    private int gear = 4;

    public void speed(int n) { gear = n; }
    public boolean horn() { effects.add("H"); return true; }
    public boolean effect(String ascii) { effects.add(ascii); return true; }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void reject(String text) {
        try {
            ActionProgram.decode(text);
            throw new AssertionError("Invalid plan accepted: " + text);
        } catch (IllegalArgumentException expected) {}
    }

    private void sample(long now, boolean blocked) {
        status.accept(blocked ? "distance_cm=7" : "distance_cm=54", now);
        status.accept(blocked ? "front=BLOCKED" : "front=CLEAR", now);
        status.accept("avoidance=ON", now);
        status.accept("keys=1111 idle=1111 locked=0", now);
        drive.setForwardBlocked(blocked);
        drive.pulse(now);
    }

    private void compare(String text, String expected) {
        ActionProgram plan = ActionProgram.decode(text);
        check(plan.encode().equals(text), "round trip");
        effects.clear();
        ProgramRunner runner = new ProgramRunner(plan, drive, this, gear, 0);
        ProgramPreview preview = new ProgramPreview(plan);
        List<Integer> liveSteps = new ArrayList<>(), previewSteps = new ArrayList<>();
        String end = null;
        int previous = -1;
        for (int t = 0; end == null && t < 120000; t += 25) {
            sample(t, false);
            if (runner.position() != previous) liveSteps.add(runner.sourceIndex());
            previous = runner.position();
            end = runner.tick(t, status);
            drive.next(t);
        }
        previous = -1;
        for (int t = 0; preview.result == null && t < 120000; t += 25) {
            if (preview.index != previous) previewSteps.add(preview.sourceIndex());
            previous = preview.index;
            preview.advance(25, 54);
        }
        check(end != null && end.contains("完成") && "预演完成".equals(preview.result), "incomplete");
        check(liveSteps.equals(previewSteps), "preview branch order disagrees with execution");
        check(effects.toString().equals(expected), "wrong effects " + effects);
        check(gear == 4 && !drive.isMoving(), "gear and stop restoration");
    }

    private void run() {
        reject("1;SET_VAR:3,2");
        reject("1;ADD_VAR:100,0");
        reject("1;IF_VAR:0,0;HORN:0;END_IF:0");
        reject("1;SET_VAR:1");
        reject("1;VECTOR:500,0,0,2");
        reject("1;VECTOR:500,-101,20,2");
        reject("1;VECTOR:500,80,60,0");
        reject("1;VECTOR:99,80,60,1");
        reject("1;VECTOR:500,0,-50,4,1");
        reject("1;TEMPO:59");
        reject("1;BEATS:9");
        reject("1;BEAT_MOVE:1,0,19,3");
        reject("5;LOOP:3;BEAT_MOVE:8,65,0,3;END_LOOP:0");
        compare("1;SET_VAR:0,0;LOOP:3;ADD_VAR:1,0;IF_VAR:3,0;HORN:0;ELSE:0;LIGHT:0;END_IF:0;END_LOOP:0",
                "[X, X, H]");
        compare("3;ADD_VAR:-1,1;IF_VAR:-2,1;IF_VAR:0,0;HORN:0;ELSE:0;LIGHT:0;END_IF:0;ELSE:0;OLED_RESTORE:0;END_IF:0",
                "[H, H, @PD\n]");
        compare("1;TEMPO:120;MUSIC_PLAY:0;LOOP:4;BEAT_MOVE:1,-60,0,2;BEAT_MOVE:1,60,0,2;END_LOOP:0;BEATS:1;MUSIC_STOP:0",
                "[@M1\n, @M0\n]");
        ProgramFlow.State state = new ProgramFlow.State();
        for (int i = 0; i < 20; i++) state.enter(new Step(Kind.ADD_VAR, 99));
        check(state.counter(0) == 999 && state.counter(1) == 0, "counter overflow");
        state.enter(new Step(Kind.TEMPO, 150));
        check(state.duration(new Step(Kind.BEATS, 3)) == 1200, "tempo");
        ActionProgram plan = ActionProgram.decode("1;VECTOR:300,60,-80,2;VECTOR:200,-60,-80,2");
        ProgramPreview car = new ProgramPreview(plan);
        for (int i = 0; i < 10; i++) car.advance(25, 54);
        check(car.points > 3 && car.angle > 0 && car.x > 0 && car.y < 0, "missing preview arc");
        sample(30000, false);
        ProgramRunner runner = new ProgramRunner(plan, drive, this, 4, 30000);
        runner.tick(30000, status);
        check(!drive.isMoving() && gear == 2 && "S".equals(drive.next(30000)), "gear change guard");
        runner.tick(30100, status);
        check(drive.isMoving() && drive.next(30100).startsWith("@J"), "vector not emitted");
        sample(30200, true);
        check(runner.tick(30200, status) != null && "S".equals(drive.next(30200)), "obstacle abort");
        sample(30300, false);
        check(runner.tick(30300, status) != null && !drive.isMoving() && gear == 4, "unexpected restart");
        Step edge = Step.vector(12, 16, 100, 4);
        check(drive.timedMove(edge.axis(edge.x), edge.axis(edge.y), 30400), "20% boundary");
        check("S".equals(drive.next(30400)), "expired vector still active");
        System.out.println("A/B counters, sequence parity, beat timing, vectors and obstacle cancellation: PASS");
    }

    public static void main(String[] args) { new ProgramSequenceCheck().run(); }
}
