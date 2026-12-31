package cn.makerbot.remote;

import java.util.ArrayList;
import java.util.List;

/** No Android references: only the stopped recording survives Activity recreation. */
final class LabSeries {
    static final int MAX_SAMPLES = 3000;
    static final long WINDOW_MS = 15000;
    private static final int LIVE_LIMIT = 128;
    final List<LabSample> live = new ArrayList<>();
    final List<LabSample> saved = new ArrayList<>();
    boolean recording;
    boolean replay;
    int cursor;

    enum Metric {
        YAW("偏航角", "°"), RATE("角速度", "°/s"), ERROR("航向误差", "°"),
        RANGE("前方距离", "cm"), PWM("左右 PWM", ""), RTT("往返耗时", "ms");

        final String title, unit;
        Metric(String title, String unit) { this.title = title; this.unit = unit; }

        double value(LabSample s) {
            switch (this) {
                case YAW: return s.has(LabSample.IMU) ? s.yaw10 / 10.0 : Double.NaN;
                case RATE: return s.has(LabSample.IMU) ? s.rate10 / 10.0 : Double.NaN;
                case ERROR: return s.has(LabSample.IMU | LabSample.HEADING) ? s.error10 / 10.0 : Double.NaN;
                case RANGE: return s.cm < 0 ? Double.NaN : s.cm;
                case PWM: return s.left;
                case RTT: return s.roundTripMs < 0 ? Double.NaN : s.roundTripMs;
                default: throw new AssertionError();
            }
        }

        String reading(LabSample s) {
            if (s == null) return "—";
            if (this == PWM) return s.left + " / " + s.right;
            if (this == RANGE && s.cm < 0)
                return s.cm == -1 ? "无回波" : s.cm == -2 ? "异常" : "等待中";
            if (this == ERROR && !s.has(LabSample.HEADING)) return "未锁定";
            double v = value(s);
            return Double.isNaN(v) ? "—" : number(v) + unit;
        }
    }

    static String number(double value) {
        return value == (long)value ? Long.toString((long)value) : Double.toString(value);
    }

    void start() {
        saved.clear();
        cursor = 0;
        replay = false;
        recording = true;
    }

    void stop() {
        recording = false;
        replay = !saved.isEmpty();
        cursor = Math.max(0, saved.size() - 1);
    }

    void add(LabSample sample) {
        if (sample == null || (!live.isEmpty() && sample.receivedAt < live.get(live.size() - 1).receivedAt)) return;
        live.add(sample);
        while (live.size() > LIVE_LIMIT || sample.receivedAt - live.get(0).receivedAt > WINDOW_MS)
            live.remove(0);
        if (recording) {
            saved.add(sample);
            if (saved.size() == MAX_SAMPLES) stop();
        }
    }

    List<LabSample> shown() { return recording || replay ? saved : live; }
    int end() { return replay ? cursor : shown().size() - 1; }
    long duration() {
        return saved.isEmpty() ? 0 : saved.get(saved.size() - 1).receivedAt - saved.get(0).receivedAt;
    }

    // Report the complete recording, even when the plot cursor is near its start.
    String summary(Metric metric) {
        if (saved.isEmpty()) return "";
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY, sum = 0;
        int count = 0;
        for (LabSample s : saved) {
            double value = metric.value(s);
            if (Double.isNaN(value)) continue;
            min = Math.min(min, value);
            max = Math.max(max, value);
            sum += value;
            count++;
            if (metric == Metric.PWM) {
                min = Math.min(min, s.right);
                max = Math.max(max, s.right);
            }
        }
        if (count == 0) return "本次记录没有有效的" + metric.title + "数据";
        if (metric == Metric.PWM) return "两侧输出范围  " + number(min) + " 至 " + number(max);
        return "有效 " + count + " 点   均值 " + number(Math.round(10 * sum / count) / 10.0) +
                metric.unit + "\n最小 " + number(min) + metric.unit + "   最大 " + number(max) + metric.unit;
    }

    // Use phone elapsed time for the x axis. The unsigned device millisecond timer
    // can wrap or restart mid-session; preserve it as a separate column.
    String csv() {
        StringBuilder out = new StringBuilder("elapsed_ms,device_ms,yaw_deg,rate_deg_s,heading_error_deg," +
                "distance_cm,range_status,left_pwm,right_pwm,rtt_ms,front_blocked,avoidance,locked," +
                "imu_ready,heading_locked,turning,auto_mode\r\n");
        for (LabSample s : saved) {
            out.append(s.receivedAt - saved.get(0).receivedAt).append(',').append(s.millis);
            appendValue(out, Metric.YAW.value(s));
            appendValue(out, Metric.RATE.value(s));
            appendValue(out, Metric.ERROR.value(s));
            appendValue(out, Metric.RANGE.value(s));
            out.append(',').append(s.cm == -1 ? "NO_ECHO" : s.cm == -2 ? "FAULT" : s.cm == -3 ? "NO_SAMPLE" : "OK");
            out.append(',').append(s.left).append(',').append(s.right);
            appendValue(out, Metric.RTT.value(s));
            for (int bit = 1; bit <= LabSample.AUTO; bit <<= 1) out.append(s.has(bit) ? ",1" : ",0");
            out.append("\r\n");
        }
        return out.toString();
    }

    private static void appendValue(StringBuilder out, double value) {
        out.append(',');
        if (!Double.isNaN(value)) out.append(number(value));
    }
}
