package cn.makerbot.remote;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Validated, immutable snapshot. No editor state is shared with a running program. */
final class ActionProgram {
    static final int MAX_STEPS = 24;
    static final int MAX_REPEATS = 5;
    static final int MAX_DURATION_MS = 120_000;
    static final int TURN_TIMEOUT_MS = 4600;
    static final int WAIT_CLEAR_TIMEOUT_MS = 10_000;

    enum Kind {
        SPEED("速度", 1, 9, 3), FORWARD("前进", 100, 5000, 1000),
        BACKWARD("后退", 100, 5000, 500), LEFT("左转", 15, 180, 90), RIGHT("右转", 15, 180, 90),
        HORN("鸣笛"), WAIT("等待", 100, 5000, 500),
        WAIT_CLEAR("等待净空", 5, 100, 25), STOP("停车"),
        LOOP("局部循环", 2, 5, 2), IF_NEAR("距离条件", 5, 200, 30),
        SET_VAR("设变量", -99, 99, 0), ADD_VAR("加减计数", -99, 99, 1),
        IF_VAR("数值条件", -99, 99, 3),
        VECTOR("摇杆动作", 100, 5000, 500),
        TEMPO("设节拍", 60, 180, 120), BEATS("等待拍数", 1, 8, 1), BEAT_MOVE("按拍移动", 1, 8, 1),
        LIGHT("切换灯光"), MUSIC_PLAY("重播音乐"), MUSIC_STOP("停止音乐"), OLED_RESTORE("恢复仪表"),
        ELSE("否则"), END_IF("条件结束"), END_LOOP("循环结束");

        final String title;
        final int min, max, initial;

        Kind(String title) { this(title, 0, 0, 0); }
        Kind(String title, int min, int max, int initial) {
            this.title = title;
            this.min = min;
            this.max = max;
            this.initial = initial;
        }

        boolean timed() { return this == FORWARD || this == BACKWARD || this == WAIT; }
        boolean turn() { return this == LEFT || this == RIGHT; }
        boolean vector() { return this == VECTOR || this == BEAT_MOVE; }
        boolean variable() { return this == SET_VAR || this == ADD_VAR || this == IF_VAR; }
        boolean musical() { return this == TEMPO || this == BEATS || this == BEAT_MOVE; }
        boolean branch() { return this == IF_NEAR || this == IF_VAR; }
        boolean opens() { return this == LOOP || branch(); }
        boolean marker() { return this == END_LOOP || this == ELSE || this == END_IF; }
    }

    static final class Step {
        final Kind kind;
        final int value, slot, x, y, gear;

        Step(Kind kind, int value) {
            this(kind, value, 0, 0, -65, 2);
        }

        static Step vector(int x, int y, int millis, int gear) {
            return new Step(Kind.VECTOR, millis, 0, x, y, gear);
        }

        Step(Kind kind, int value, int slot, int x, int y, int gear) {
            // v1.28/v1.29 stored a zero for the fixed 90-degree turn.
            if (kind != null && kind.turn() && value == 0) value = 90;
            if (kind == null || value < kind.min || value > kind.max)
                throw new IllegalArgumentException("动作参数超出范围");
            if (slot < 0 || slot > 1) throw new IllegalArgumentException("变量只能选 A 或 B");
            if (kind.vector()) {
                if (x < -100 || x > 100 || y < -100 || y > 100 || gear < 1 || gear > 9)
                    throw new IllegalArgumentException("摇杆或档位超出范围");
                if (x * x + y * y < 400) throw new IllegalArgumentException("摇杆推程至少 20%，静止请用等待");
            }
            this.kind = kind;
            this.value = value;
            this.slot = slot;
            this.x = x;
            this.y = y;
            this.gear = gear;
        }

        float axis(int component) {
            // Rounding 12/100 and 16/100 to floats can fall just below the 20% engagement boundary.
            if (x * x + y * y == 400) return component / 99.99f;
            return (float)(component / Math.max(100, Math.hypot(x, y)));
        }

        String label() {
            if (kind.timed()) return kind.title + " " + String.format(Locale.ROOT, "%.1f", value / 1000f) + " 秒";
            if (kind == Kind.SPEED) return "速度 " + value + " 档";
            if (kind == Kind.WAIT_CLEAR) return "等净空 > " + value + " cm";
            if (kind.turn()) return kind.title + " " + value + "°";
            if (kind == Kind.LOOP) return "循环 " + value + " 次";
            if (kind == Kind.IF_NEAR) return "若距离 ≤ " + value + " cm";
            String variable = slot == 0 ? "A" : "B";
            if (kind == Kind.SET_VAR) return "设 " + variable + " = " + value;
            if (kind == Kind.ADD_VAR) return variable + (value < 0 ? " − " : " + ") + Math.abs(value);
            if (kind == Kind.IF_VAR) return "若 " + variable + " ≥ " + value;
            if (kind == Kind.TEMPO) return "节拍 " + value + " BPM";
            if (kind == Kind.BEATS) return "等待 " + value + " 拍";
            if (kind.vector()) {
                String[] arrows = {"→", "↘", "↓", "↙", "←", "↖", "↑", "↗"};
                int direction = (8 + (int)Math.round(Math.atan2(y, x) * 4 / Math.PI)) % 8;
                String duration = kind == Kind.VECTOR ? value + " ms" : value + " 拍";
                return arrows[direction] + " " + gear + " 档 · " + duration;
            }
            return kind.title;
        }

        int budgetMs() {
            if (kind.timed() || kind == Kind.VECTOR) return value;
            // Bound the slowest allowed tempo even when a branch changes BPM.
            if (kind == Kind.BEATS || kind == Kind.BEAT_MOVE) return value * 1000;
            if (kind == Kind.WAIT_CLEAR) return WAIT_CLEAR_TIMEOUT_MS;
            if (kind == Kind.IF_NEAR) return ProgramFlow.SAMPLE_TIMEOUT_MS;
            if (kind == Kind.LEFT || kind == Kind.RIGHT) return TURN_TIMEOUT_MS;
            return 300;
        }
    }

    final List<Step> steps;
    final int repeats;
    final ProgramFlow flow;

    ActionProgram(List<Step> steps, int repeats) {
        if (steps.isEmpty()) throw new IllegalArgumentException("请先添加动作");
        if (steps.size() > MAX_STEPS) throw new IllegalArgumentException("每个方案最多 24 步");
        if (repeats < 1 || repeats > MAX_REPEATS) throw new IllegalArgumentException("可执行 1 至 5 轮");
        this.steps = Collections.unmodifiableList(new ArrayList<>(steps));
        this.repeats = repeats;
        flow = new ProgramFlow(this);
    }

    String summary() {
        if (flow.hasControl) return steps.size() + " 块 × " + repeats + " 轮，最多执行 " + flow.longestPath + " 步";
        return steps.size() + " 步 × " + repeats + " 轮，共 " + steps.size() * repeats + " 步";
    }

    String encode() {
        StringBuilder text = new StringBuilder(Integer.toString(repeats));
        for (Step step : steps) {
            text.append(';').append(step.kind.name()).append(':')
                    .append(step.kind.turn() && step.value == 90 ? 0 : step.value);
            if (step.kind.variable()) text.append(',').append(step.slot);
            if (step.kind.vector()) text.append(',').append(step.x).append(',').append(step.y)
                    .append(',').append(step.gear);
        }
        return text.toString();
    }

    static ActionProgram decode(String text) {
        if (text == null || text.length() > 1024) throw new IllegalArgumentException("方案格式错误");
        String[] parts = text.split(";", -1);
        if (parts.length > MAX_STEPS + 1) throw new IllegalArgumentException("方案超过 24 个积木");
        List<Step> steps = new ArrayList<>();
        for (int i = 1; i < parts.length; i++) {
            int colon = parts[i].indexOf(':');
            if (colon <= 0) throw new IllegalArgumentException("方案格式错误");
            Kind kind = Kind.valueOf(parts[i].substring(0, colon));
            String[] args = parts[i].substring(colon + 1).split(",", -1);
            if (args.length != (kind.vector() ? 4 : kind.variable() ? 2 : 1))
                throw new IllegalArgumentException("积木参数数量错误");
            int value = Integer.parseInt(args[0]);
            if (kind.vector()) {
                steps.add(new Step(kind, value, 0, Integer.parseInt(args[1]),
                        Integer.parseInt(args[2]), Integer.parseInt(args[3])));
            } else if (kind.variable()) {
                steps.add(new Step(kind, value, Integer.parseInt(args[1]), 0, 0, 0));
            } else steps.add(new Step(kind, value));
        }
        return new ActionProgram(steps, Integer.parseInt(parts[0]));
    }
}
