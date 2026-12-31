package cn.makerbot.remote;

/** Main-thread sequencer. DriveInput owns frame timing and the independent stop deadline. */
final class ProgramRunner {
    interface Output {
        void speed(int level);
        boolean horn();
        default boolean effect(String ascii) { return false; }
    }

    private final ActionProgram program;
    private final ProgramFlow.State state = new ProgramFlow.State();
    private final DriveInput input;
    private final Output output;
    private final int originalSpeed;
    private final long started;
    private long lastTick, stepAt, deadline, resumeAt;
    private boolean entered, acknowledged, done;
    private String result;
    private int index, executed;
    int level;

    ProgramRunner(ActionProgram program, DriveInput input, Output output, int speed, long now) {
        this.program = program;
        this.input = input;
        this.output = output;
        originalSpeed = level = speed;
        lastTick = started = now;
        input.stop();
    }

    static boolean needsTurnFeedback(ActionProgram program) {
        for (ActionProgram.Step step : program.steps)
            if (step.kind.turn()) return true;
        return false;
    }

    static boolean needsCustomTurn(ActionProgram program) {
        for (ActionProgram.Step step : program.steps)
            if (step.kind.turn() && step.value != 90) return true;
        return false;
    }

    static boolean waitsBeforeMotion(ActionProgram plan, int index) {
        return plan.flow.waitsBeforeMotion(index);
    }

    private ActionProgram.Step step() { return program.flow.step(index); }
    int count() { return program.flow.size(); }
    int sourceIndex() { return program.flow.sourceIndex(index); }
    int position() { return index + 1; }
    String label() {
        int round = index / (count() / program.repeats) + 1;
        String detail = state.detail(step());
        if (!detail.isEmpty()) return "第 " + round + " 轮 · " + detail;
        return "第 " + round + " / " + program.repeats + " 轮 · 第 " + (executed + 1) + " 步";
    }

    void cancel(String message) {
        if (result != null) return;
        input.stop();
        output.speed(originalSpeed);
        result = message;
    }

    void reply(String line, long receivedAt) {
        if (result != null || !entered || receivedAt < stepAt) return;
        boolean left = step().kind == ActionProgram.Kind.LEFT;
        if (!left && step().kind != ActionProgram.Kind.RIGHT) return;
        if (line.equals((left ? "TURN LEFT " : "TURN RIGHT ") + step().value)) acknowledged = true;
        else if (line.equals("TURN DONE") && acknowledged && receivedAt < deadline) done = true;
        else if (line.startsWith("TURN ")) cancel("转向未完成 · 程序已停止");
    }

    // Null means the program is still active. Never skip over missed deadlines to catch up.
    String tick(long now, CarStatus status) {
        if (result != null) return result;
        if (now - lastTick >= DriveInput.UI_TIMEOUT_MS || now - started >= ActionProgram.MAX_DURATION_MS) {
            cancel("程序超时 · 已请求停车");
            return result;
        }
        lastTick = now;
        ActionProgram.Step step = step();
        String reason = status.motionBlockReason(now, waitsBeforeMotion(program, index));
        if (reason != null) {
            cancel("程序已停止 · " + reason);
            return result;
        }
        if (!entered) {
            if (now < resumeAt) return null;
            // Give the writer one stopped interval to deliver a different gear before motion.
            if (step.kind.vector() && level != step.gear) {
                output.speed(level = step.gear);
                resumeAt = now + 100;
                return null;
            }
            stepAt = now;
            entered = true;
            acknowledged = done = false;
            state.enter(step);
            switch (step.kind) {
                case SET_VAR: case ADD_VAR: case TEMPO: case BEATS: case IF_VAR:
                    deadline = now + state.duration(step);
                    break;
                case VECTOR: case BEAT_MOVE:
                    deadline = now + state.duration(step);
                    if (!input.timedMove(step.axis(step.x), step.axis(step.y), deadline))
                        cancel("摇杆动作未启动 · 程序已停止");
                    break;
                case SPEED:
                    output.speed(level = step.value);
                    deadline = now + 150;
                    break;
                case FORWARD:
                case BACKWARD:
                    deadline = now + step.value;
                    if (!input.timedMove(step.kind == ActionProgram.Kind.FORWARD, deadline))
                        cancel("无法起步 · 程序已停止");
                    break;
                case LEFT:
                case RIGHT:
                    input.turn(step.kind == ActionProgram.Kind.LEFT ? 'L' : 'R', step.value);
                    deadline = now + ActionProgram.TURN_TIMEOUT_MS;
                    break;
                case HORN:
                    if (!output.horn()) cancel("鸣笛未发送 · 程序已停止");
                    deadline = now + 300;
                    break;
                case LIGHT: case MUSIC_PLAY: case MUSIC_STOP: case OLED_RESTORE:
                    String frame = step.kind == ActionProgram.Kind.LIGHT ? "X" :
                            step.kind == ActionProgram.Kind.MUSIC_PLAY ? "@M1\n" :
                            step.kind == ActionProgram.Kind.MUSIC_STOP ? "@M0\n" : "@PD\n";
                    if (!output.effect(frame)) cancel(step.label() + "未发送 · 程序已停止");
                    deadline = now + 300;
                    break;
                case IF_NEAR: deadline = now + ProgramFlow.SAMPLE_TIMEOUT_MS; break;
                case WAIT_CLEAR: deadline = now + ActionProgram.WAIT_CLEAR_TIMEOUT_MS; break;
                case WAIT: deadline = now + step.value; break;
                case STOP: deadline = now + 200; break;
                default: cancel("无效动作 · 程序已停止");
            }
            return result;
        }

        int distance = -1;
        switch (step.kind) {
            case IF_NEAR:
                if (now >= deadline) {
                    cancel("条件测距超时 · 已停车");
                    return result;
                }
                if (!status.sampledAfter(stepAt)) return null;
                distance = status.validDistanceCm(now);
                if (distance < 0) {
                    cancel("条件测距无效 · 已停车");
                    return result;
                }
                break;
            case LEFT:
            case RIGHT:
                if (!done) {
                    if (now >= deadline) cancel("未收到转向完成回执 · 已停车");
                    return result;
                }
                break;
            case WAIT_CLEAR:
                if (now >= deadline) cancel("等待净空超时 · 已停车");
                if (result != null || !status.clearBeyond(step.value, stepAt, now)) return result;
                break;
            case FORWARD:
            case BACKWARD:
            case VECTOR:
            case BEAT_MOVE:
                if (now < deadline && !input.isMoving()) cancel("行驶中断 · 程序已停止");
                if (now < deadline) return result;
                break;
            default:
                if (now < deadline) return null;
        }
        int next = program.flow.advance(index, distance, state);
        if (next == count()) cancel("程序完成 · 已请求停车");
        else {
            ActionProgram.Step following = program.flow.step(next);
            boolean linkedMoves = step.kind.vector() && following.kind.vector() && step.gear == following.gear;
            if (!linkedMoves) input.stop();
            index = next;
            executed++;
            entered = false;
            // The writer's independent deadline remains armed until the next vector replaces it.
            resumeAt = now + (linkedMoves || step.kind.musical() || step.kind.vector() ? 0 : 100);
            if (linkedMoves) return tick(now, status);
        }
        return result;
    }
}
