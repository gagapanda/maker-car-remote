package cn.makerbot.remote;

import java.util.ArrayList;
import java.util.List;
import cn.makerbot.remote.ActionProgram.Kind;
import cn.makerbot.remote.ActionProgram.Step;

final class BlockProgramCheck {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void reject(String encoded) {
        try {
            ActionProgram.decode(encoded);
            throw new AssertionError("Accepted invalid plan " + encoded);
        } catch (IllegalArgumentException expected) {}
    }

    public static void main(String[] args) {
        List<Step> draft = new ArrayList<>();
        for (Kind kind : Kind.values()) {
            if (!kind.marker() && !kind.opens()) draft.add(new Step(kind, kind.initial));
            check(!new Step(kind, kind.max).label().isEmpty(), "empty label");
            reject("1;" + kind.name() + ":" + (kind.max + 1));
            reject("1;" + kind.name() + ":" + (kind.min - 1));
        }
        ActionProgram snapshot = new ActionProgram(draft, 2);
        int originalSize = draft.size();
        String saved = snapshot.encode();
        draft.clear();
        check(snapshot.steps.size() == originalSize && originalSize >= 19, "snapshot tracks editor changes");
        try {
            snapshot.steps.clear();
            throw new AssertionError("mutable execution plan");
        } catch (UnsupportedOperationException expected) {}
        ActionProgram restored = ActionProgram.decode(saved);
        check(restored.encode().equals(saved) && restored.repeats == 2, "persistence round trip");
        check(restored.steps.get(1).label().contains("1.0"), "duration display");
        check(ActionProgram.decode("5;WAIT_CLEAR:25;LEFT:0;STOP:0").repeats == 5, "five rounds");
        check(ActionProgram.decode("1;SPEED:2;WAIT_CLEAR:30;FORWARD:800;LEFT:0;STOP:0;HORN:0")
                .steps.get(1).value == 30, "sample clear threshold");
        StringBuilder maximum = new StringBuilder("1");
        for (int i = 0; i < 24; i++) maximum.append(";WAIT:100");
        check(ActionProgram.decode(maximum.toString()).steps.size() == 24, "24 steps");
        reject(maximum + ";STOP:0");
        reject("5;WAIT_CLEAR:50;WAIT_CLEAR:20;WAIT:5000");
        reject("0;STOP:0");
        reject("6;STOP:0");
        reject("1;HORN:1");
        reject("1;NOT_AN_ACTION:1");
        reject("1;SPEED:0");
        reject("1;FORWARD:9999999999999");
        reject("1;STOP");
        reject("1;STOP:0;");
        reject("1");
        reject(null);
        System.out.println("Action blocks, bounds, duration, immutable snapshot and round trip: PASS");
    }
}
