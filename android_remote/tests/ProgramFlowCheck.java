package cn.makerbot.remote;

import java.util.ArrayList;
import java.util.List;

final class ProgramFlowCheck implements ProgramRunner.Output {
    private final DriveInput input = new DriveInput();
    private final CarStatus status = new CarStatus();
    private int horns, level;
    private final List<String> effects = new ArrayList<>();
    private boolean rejectEffects;
    public void speed(int n) { level = n; }
    public boolean horn() { horns++; return true; }
    public boolean effect(String ascii) { effects.add(ascii); return !rejectEffects; }

    private static void check(boolean ok, String note) {
        if (!ok) throw new AssertionError(note);
    }

    private static void reject(String raw) {
        try {
            ActionProgram.decode(raw);
            throw new AssertionError(raw);
        } catch (IllegalArgumentException expected) {}
    }

    private void sample(long now, int cm) {
        status.accept(cm < 0 ? "distance=NO_ECHO" : "distance_cm=" + cm, now);
        status.accept(cm > 0 && cm <= 10 ? "front=BLOCKED" : "front=CLEAR", now);
        status.accept("avoidance=ON", now);
        status.accept("keys=1111 idle=1111 locked=0", now);
        input.pulse(now);
    }

    private ProgramRunner begin(String encoded, long now) {
        sample(now, 100);
        input.setProtectedTurns(true);
        return new ProgramRunner(ActionProgram.decode(encoded), input, this, 4, now);
    }

    private void run() {
        reject("1;LOOP:2;HORN:0");
        reject("1;END_LOOP:0");
        reject("1;LOOP:2;END_LOOP:0");
        reject("1;IF_NEAR:30;HORN:0;END_IF:0");
        reject("1;IF_NEAR:30;ELSE:0;HORN:0;END_IF:0");
        reject("1;IF_NEAR:30;HORN:0;ELSE:0;END_IF:0");
        reject("1;IF_NEAR:30;HORN:0;ELSE:0;HORN:0;ELSE:0;HORN:0;END_IF:0");
        reject("1;LOOP:3;IF_NEAR:20;HORN:0;END_LOOP:0;ELSE:0;HORN:0;END_IF:0");
        reject("1;LOOP:5;LOOP:5;LOOP:5;HORN:0;END_LOOP:0;END_LOOP:0;END_LOOP:0");
        reject("1;LOOP:2;LOOP:2;LOOP:2;LOOP:2;HORN:0;END_LOOP:0;END_LOOP:0;END_LOOP:0;END_LOOP:0");
        reject("5;LOOP:5;FORWARD:5000;END_LOOP:0");
        reject("1;RIGHT:14");
        reject("1;LEFT:181");
        String legacy = "2;SPEED:2;LEFT:0;RIGHT:0;STOP:0";
        check(ActionProgram.decode(legacy).encode().equals(legacy), "legacy turns changed");
        check(!ProgramRunner.needsCustomTurn(ActionProgram.decode("1;LEFT:0;RIGHT:90")), "legacy flag");
        check(ProgramRunner.needsCustomTurn(ActionProgram.decode("1;RIGHT:180")), "missing custom flag");
        String nested = "2;LOOP:2;IF_NEAR:50;IF_NEAR:20;HORN:0;ELSE:0;LIGHT:0;END_IF:0;" +
                "ELSE:0;MUSIC_STOP:0;END_IF:0;END_LOOP:0;OLED_RESTORE:0";
        ActionProgram plan = ActionProgram.decode(nested);
        check(plan.encode().equals(nested) && plan.flow.longestPath == 14, "budget or storage");
        ProgramRunner p = begin(nested, 0);
        int[] distances = {20, 20, 50, 36, 75, 75};
        int n = 0;
        String result = null;
        for (long t = 0; t < 18000 && result == null; t += 50) {
            int before = p.sourceIndex();
            sample(t, n < distances.length ? distances[n] : 75);
            result = p.tick(t, status);
            input.next(t);
            if (p.sourceIndex() != before && (before == 1 || before == 2)) n++;
        }
        check(result != null && result.contains("完成") && horns == 1 && level == 4, "nested branch count");
        check(effects.equals(java.util.Arrays.asList("X", "@PD\n", "@M0\n", "@M0\n", "@PD\n")), "wrong branch " + effects);
        String conditional = "1;IF_NEAR:50;HORN:0;ELSE:0;FORWARD:300;END_IF:0";
        p = begin(conditional, 20000);
        p.tick(20000, status);
        p.tick(20100, status);
        check(p.sourceIndex() == 0 && !input.isMoving(), "used stale precondition");
        sample(20200, -1);
        check(p.tick(20200, status) != null && !input.isMoving(), "no echo treated as clear");
        p = begin(conditional, 21100);
        p.tick(21100, status);
        sample(21200, 8);
        check(p.tick(21200, status) != null && !input.isMoving(), "obstacle kept running");
        p = begin("1;LEFT:45;FORWARD:600", 22000);
        p.tick(22000, status);
        check("S".equals(input.next(22000)) && "@QL45\n".equals(input.next(22010)), "custom packet");
        p.reply("TURN LEFT 90", 22020);
        check(p.tick(22025, status) != null && !input.isMoving(), "wrong ack accepted");
        p = begin("1;RIGHT:180;STOP:0", 22300);
        p.tick(22300, status);
        input.next(22300);
        check("@QR180\n".equals(input.next(22310)), "custom right");
        p.reply("TURN RIGHT 180", 22320);
        p.reply("TURN DONE", 22400);
        check(p.tick(22410, status) == null && p.sourceIndex() == 1, "custom turn completion");
        p.cancel("stop");
        p = begin("1;MUSIC_PLAY:0", 22450);
        p.tick(22450, status);
        check(effects.get(effects.size() - 1).equals("@M1\n"), "replay command");
        p.cancel("stop");
        rejectEffects = true;
        p = begin("1;LIGHT:0;FORWARD:500", 22500);
        check(p.tick(22500, status) != null && !input.isMoving(), "ignored effect failure");

        ProgramPreview car = new ProgramPreview(ActionProgram.decode("1;LOOP:4;FORWARD:1000;RIGHT:0;END_LOOP:0"));
        for (int i = 0; i < 300 && car.result == null; i++) car.advance(50, 60);
        check(car.result != null && car.result.contains("完成") && Math.hypot(car.x, car.y) < .02,
                "offline square did not close");
        car = new ProgramPreview(ActionProgram.decode(conditional));
        car.advance(550, 60);
        check(car.sourceIndex() == 3, "preview branch mismatch");
        car.advance(50, 5);
        check(car.result != null && car.y == 0, "preview ignored obstruction");
        System.out.println("Protected nested control flow, feedback, effects and offline preview: PASS");
    }

    public static void main(String[] args) { new ProgramFlowCheck().run(); }
}
