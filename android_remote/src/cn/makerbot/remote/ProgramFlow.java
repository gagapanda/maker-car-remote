package cn.makerbot.remote;

import java.util.ArrayList;
import java.util.List;
import cn.makerbot.remote.ActionProgram.Kind;
import cn.makerbot.remote.ActionProgram.Step;

/** Compile the structured source into a bounded, forward-only sequence shared by preview and car. */
final class ProgramFlow {
    static final int SAMPLE_TIMEOUT_MS = 2500;
    static final int MAX_EXPANDED = 120;
    private final List<Step> source;
    private final List<Op> ops = new ArrayList<>();
    private final int[] ends, alternatives, depth;
    final boolean hasControl;
    final int longestPath;

    /** Each run starts with fresh counters and tempo; loops retain their values. */
    static final class State {
        private final int[] counters = new int[2];
        int bpm = 120;

        int counter(int slot) { return counters[slot]; }

        void enter(Step step) {
            switch (step.kind) {
                case SET_VAR: counters[step.slot] = step.value; break;
                case ADD_VAR:
                    counters[step.slot] = Math.max(-999, Math.min(999, counters[step.slot] + step.value));
                    break;
                case TEMPO: bpm = step.value; break;
                default: break;
            }
        }

        int duration(Step step) {
            if (step.kind == Kind.BEAT_MOVE || step.kind == Kind.BEATS)
                return Math.round(60_000f * step.value / bpm);
            if (step.kind.timed() || step.kind == Kind.VECTOR) return step.value;
            return 300;
        }

        String detail(Step step) {
            if (step.kind.variable()) return "A=" + counters[0] + "  B=" + counters[1];
            if (step.kind.musical()) return bpm + " BPM";
            return "";
        }
    }

    private static final class Op {
        final int source;
        int next, otherwise;
        Op(int index, int next) {
            source = index;
            this.next = otherwise = next;
        }
    }

    ProgramFlow(ActionProgram plan) {
        source = plan.steps;
        ends = new int[source.size()];
        alternatives = new int[source.size()];
        depth = new int[source.size()];
        hasControl = pairMarkers();
        for (int round = 0; round < plan.repeats; round++) compile(0, source.size());
        // Every edge points forward. Budget the costlier branch without charging for both.
        int[] time = new int[size() + 1], length = new int[size() + 1];
        for (int i = size() - 1; i >= 0; i--) {
            Op op = ops.get(i);
            time[i] = step(i).budgetMs() + 300 + Math.max(time[op.next], time[op.otherwise]);
            length[i] = 1 + Math.max(length[op.next], length[op.otherwise]);
        }
        if (time[0] > ActionProgram.MAX_DURATION_MS)
            throw new IllegalArgumentException("预计超过 120 秒，请减少步骤、时长或轮数");
        longestPath = length[0];
    }

    private boolean pairMarkers() {
        boolean hasGroup = false;
        int[] stack = new int[3];
        int level = 0;
        for (int i = 0; i < source.size(); i++) {
            Kind kind = source.get(i).kind;
            depth[i] = level;
            if (kind.opens()) {
                if (level == stack.length) throw new IllegalArgumentException("循环和条件最多嵌套 3 层");
                hasGroup = true;
                stack[level++] = i;
            } else if (kind.marker()) {
                if (level == 0) throw malformed();
                depth[i] = level - 1;
                int first = stack[level - 1];
                boolean loop = source.get(first).kind == Kind.LOOP;
                if (loop != (kind == Kind.END_LOOP)) throw malformed();
                if (i == first + 1 || (alternatives[first] != 0 && i == alternatives[first] + 1))
                    throw new IllegalArgumentException("循环和每个条件分支至少保留一个动作");
                if (kind == Kind.ELSE) {
                    if (alternatives[first] != 0) throw malformed();
                    alternatives[first] = i;
                } else {
                    if (!loop && alternatives[first] == 0) throw malformed();
                    level--;
                    ends[first] = i;
                }
            }
        }
        if (level != 0) throw malformed();
        return hasGroup;
    }

    private IllegalArgumentException malformed() {
        return new IllegalArgumentException("请保持循环和条件的开头、分支及结束块配对");
    }

    private void compile(int from, int until) {
        for (int i = from; i < until; i++) {
            Step s = source.get(i);
            if (s.kind == Kind.LOOP) {
                for (int n = 0; n < s.value; n++) compile(i + 1, ends[i]);
                i = ends[i];
                continue;
            }
            if (size() == MAX_EXPANDED) throw new IllegalArgumentException("循环展开后不能超过 120 步");
            Op op = new Op(i, size() + 1);
            ops.add(op);
            if (s.kind.branch()) {
                compile(i + 1, alternatives[i]);
                op.otherwise = size();
                compile(alternatives[i] + 1, ends[i]);
                // Also redirect nested branches which end at the same boundary.
                for (int j = op.next; j < op.otherwise; j++) {
                    Op inner = ops.get(j);
                    if (inner.next == op.otherwise) inner.next = size();
                    if (inner.otherwise == op.otherwise) inner.otherwise = size();
                }
                i = ends[i];
            }
        }
    }

    int size() { return ops.size(); }
    int sourceIndex(int index) { return ops.get(index).source; }
    int groupEnd(int index) { return ends[index]; }
    int depth(int index) { return depth[index]; }
    Step step(int index) { return source.get(sourceIndex(index)); }
    boolean waitsBeforeMotion(int index) {
        for (int i = index; i < size(); i = ops.get(i).next) {
            switch (step(i).kind) {
                case WAIT_CLEAR: return true;
                case IF_NEAR: case IF_VAR: case VECTOR: case BEAT_MOVE:
                case FORWARD: case BACKWARD: case LEFT: case RIGHT: return false;
                default: break;
            }
        }
        return false;
    }

    int advance(int index, int distanceCm, State state) {
        Op op = ops.get(index);
        Step s = step(index);
        if (s.kind == Kind.IF_VAR) return state.counter(s.slot) >= s.value ? op.next : op.otherwise;
        if (s.kind != Kind.IF_NEAR) return op.next;
        if (distanceCm < 0) throw new IllegalArgumentException("条件判断需要有效测距");
        return distanceCm <= s.value ? op.next : op.otherwise;
    }
}
