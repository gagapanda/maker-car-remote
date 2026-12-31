package cn.makerbot.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.List;

import static cn.makerbot.remote.LabSeries.Metric;

/** Main-thread view/controller for live telemetry and a single in-memory run. */
final class LabPanel {
    private static final int INK = DriveStyle.INSET, PANEL = DriveStyle.PANEL, LINE = DriveStyle.BORDER;
    private static final int TEXT = DriveStyle.TEXT, MUTED = DriveStyle.MUTED,
            MINT = DriveStyle.ACCENT, AMBER = DriveStyle.WARNING;
    private static final int FILL = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private static final long STALE_MS = 1500;
    private final Activity context;
    private final Runnable changed;
    private final ScrollView root;
    private final LinearLayout body;
    private final TextView state, record, mode, export, detail, guidance, chartTitle, stats;
    private final TextView[] tiles = new TextView[Metric.values().length];
    private final SeekBar scrub;
    private final Plot plot;
    private final LabSeries series = new LabSeries();
    private final Runnable refresh = this::render;
    private Metric metric = Metric.YAW;
    private boolean linked, supported;
    private AlertDialog confirm;

    LabPanel(Activity context, Runnable exportAction, Runnable onRecordingChanged) {
        this.context = context;
        changed = onRecordingChanged;
        root = new ScrollView(context);
        body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(8), dp(16), dp(14));
        root.addView(body);
        state = text(14, true);
        state.setBackground(DriveStyle.surface(PANEL, LINE, dp(10), dp(1)));
        state.setPadding(dp(12), dp(9), dp(12), dp(9));
        add(state, 0);
        chartTitle = text(16, true);
        add(chartTitle, 14);
        plot = new Plot();
        LinearLayout.LayoutParams chartParams = new LinearLayout.LayoutParams(FILL, dp(160));
        chartParams.topMargin = dp(6);
        body.addView(plot, chartParams);
        scrub = new SeekBar(context);
        scrub.setContentDescription("选择回看采样点");
        scrub.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                if (user && series.replay) {
                    series.cursor = Math.min(value, series.saved.size() - 1);
                    render();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        body.addView(scrub, new LinearLayout.LayoutParams(FILL, dp(48)));
        detail = text(13, false);
        add(detail, 6);
        stats = text(13, false);
        add(stats, 6);
        LinearLayout group = null;
        for (Metric item : Metric.values()) {
            if (item.ordinal() % 3 == 0) group = row();
            TextView tile = button(group, "", () -> {
                metric = item;
                render();
            });
            tiles[item.ordinal()] = tile;
            tile.setMinHeight(dp(56));
        }
        LinearLayout actions = row();
        record = button(actions, "开始记录", this::toggle);
        mode = button(actions, "回看", () -> {
            series.replay = !series.replay;
            render();
        });
        export = button(actions, "导出 CSV", exportAction);
        guidance = text(13, false);
        add(guidance, 8);
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) { render(); }
            @Override public void onViewDetachedFromWindow(View view) {
                root.removeCallbacks(refresh);
                if (confirm != null) confirm.dismiss();
            }
        });
        render();
    }

    View view() { return root; }
    boolean recording() { return series.recording; }
    String csv() { return series.csv(); }

    Object retainData() { return series; }

    void restoreData(Object data) {
        if (!(data instanceof LabSeries) || data == series) return;
        series.saved.clear();
        series.saved.addAll(((LabSeries)data).saved);
        series.stop();
        render();
    }

    void setLink(boolean linked, boolean supported) {
        this.linked = linked;
        this.supported = linked && supported;
        if (!this.supported) {
            series.live.clear();
            if (confirm != null) confirm.dismiss();
            if (recording()) {
                series.stop();
                changed.run();
            } else if (!series.saved.isEmpty()) series.replay = true;
        }
        render();
    }

    void accept(String line, long receivedAt, long roundTripMs) {
        accept(LabSample.parse(line, receivedAt, roundTripMs));
    }

    void accept(LabSample sample) {
        if (!supported || sample == null) return;
        boolean running = recording();
        series.add(sample);
        if (running && !recording()) changed.run();
        if (root.isAttachedToWindow() && (!series.replay || running)) render();
    }

    private void toggle() {
        if (recording()) {
            series.stop();
            render();
            changed.run();
        } else if (series.saved.isEmpty()) start();
        else {
            confirm = new AlertDialog.Builder(context).setTitle("开始新记录？")
                    .setMessage("将替换上次记录的 " + series.saved.size() + " 个采样点。如需保留，请先导出 CSV。")
                    .setPositiveButton("开始记录", (dialog, which) -> start())
                    .setNegativeButton("取消", null).show();
            confirm.setOnDismissListener(dialog -> confirm = null);
        }
    }

    private void start() {
        if (!supported || recording()) return;
        series.start();
        render();
        changed.run();
    }

    private static String seconds(long ms) {
        return LabSeries.number(Math.round(ms / 100.0) / 10.0) + " s";
    }

    private void render() {
        root.removeCallbacks(refresh);
        boolean saved = !series.saved.isEmpty();
        boolean replay = series.replay;
        int end = series.end();
        LabSample sample = end >= 0 ? series.shown().get(end) : null;
        long age = sample == null ? 0 : SystemClock.elapsedRealtime() - sample.receivedAt;
        boolean stale = !replay && sample != null && age >= STALE_MS;
        if (sample != null && !replay && !stale && root.isAttachedToWindow())
            root.postDelayed(refresh, STALE_MS - age);
        String status = recording() ? "记录中" : replay ? "回看" : !linked ? "未连接"
                : !supported ? "未检测到实验功能" : sample == null ? "等待采样" : "实时监测";
        if (stale) status += " · 数据中断";
        if (recording() || replay)
            status += " · " + series.saved.size() + " 点 · " + seconds(series.duration());
        state.setText(status);
        state.setTextColor(stale || !supported && !replay ? AMBER : MINT);
        record.setText(recording() ? "停止记录" : saved ? "重新记录" : "开始记录");
        style(record, supported, INK, recording() ? AMBER : MINT);
        mode.setText(replay ? "实时" : "回看");
        style(mode, saved && !recording() && (!replay || supported), TEXT, PANEL);
        style(export, saved && !recording(), TEXT, PANEL);
        guidance.setText(replay ? (series.saved.size() == LabSeries.MAX_SAMPLES ? "已满，自动停止。" : "")
                + "拖动曲线下方滑杆回看，退出应用前请导出。"
                : !linked ? "请先连接小车，读取车端传感器和电机数据。"
                : !supported ? "需要支持实验采样的车端固件。若刚连接，请稍候。"
                : recording() ? "关闭面板后可驾驶。回到这里停止并导出，最多 3000 点。"
                : "点数值切换曲线。开始记录后可关闭面板驾驶。");
        for (Metric item : Metric.values()) {
            TextView tile = tiles[item.ordinal()];
            tile.setText(item.title + "\n" + item.reading(stale ? null : sample));
            boolean selected = item == metric;
            if (tile.getBackground() == null || tile.isSelected() != selected) {
                tile.setSelected(selected);
                style(tile, true, selected ? MINT : TEXT, selected ? DriveStyle.SELECTED : PANEL);
            }
        }
        chartTitle.setText(metric == Metric.PWM ? "左右 PWM · 左绿 / 右橙"
                : metric.title + "（" + metric.unit + "）  ·  最近 15 秒");
        scrub.setVisibility(replay ? View.VISIBLE : View.GONE);
        if (replay) {
            scrub.setMax(series.saved.size() - 1);
            scrub.setProgress(series.cursor);
        }
        String info = "";
        if (replay) info = "第 " + (end + 1) + " 点 · " +
                seconds(sample.receivedAt - series.saved.get(0).receivedAt) + "   ";
        if (stale) info = "曲线仅显示中断前的数据。";
        else if (sample != null) {
            info += sample.has(LabSample.LOCKED) ? "机身锁定" : !sample.has(LabSample.IMU) ? "IMU 未就绪" :
                    sample.has(LabSample.TURNING) ? "转向中" : sample.has(LabSample.HEADING) ? "航向保持" : "未锁定航向";
            if (sample.has(LabSample.BLOCKED)) info += " · 前方受阻";
        }
        detail.setText(info);
        stats.setVisibility(replay ? View.VISIBLE : View.GONE);
        if (replay) stats.setText("整段统计   " + series.summary(metric));
        plot.invalidate();
    }

    private int dp(int n) { return Math.round(n * context.getResources().getDisplayMetrics().density); }
    private void add(View view, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(FILL, WRAP);
        params.topMargin = dp(top);
        body.addView(view, params);
    }
    private LinearLayout row() {
        LinearLayout row = new LinearLayout(context);
        add(row, 7);
        return row;
    }
    private TextView text(int size, boolean strong) {
        TextView v = new TextView(context);
        v.setTextSize(size);
        v.setTextColor(strong ? TEXT : MUTED);
        if (strong) v.setTypeface(Typeface.DEFAULT_BOLD);
        return v;
    }
    private TextView button(LinearLayout row, String label, Runnable action) {
        TextView v = text(13, true);
        v.setText(label);
        v.setMinHeight(dp(48));
        v.setGravity(Gravity.CENTER);
        v.setFocusable(true);
        v.setOnClickListener(ignored -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WRAP, 1);
        if (row.getChildCount() > 0) lp.leftMargin = dp(6);
        row.addView(v, lp);
        return v;
    }
    private GradientDrawable box(int color) {
        return DriveStyle.surface(color, LINE, dp(12), dp(1));
    }
    private void style(TextView v, boolean enabled, int fg, int bg) {
        v.setEnabled(enabled);
        v.setAlpha(enabled ? 1f : .55f);
        int line = v.isSelected() ? MINT : bg == PANEL ? LINE : 0;
        if (v.getCurrentTextColor() == fg && Integer.valueOf(bg).equals(v.getTag()) &&
                v.getBackground() != null) return;
        v.setTag(bg);
        v.setTextColor(fg);
        v.setBackground(DriveStyle.button(bg, line, dp(10), dp(1)));
    }

    private final class Plot extends View {
        private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        Plot() {
            super(context);
            setBackground(box(INK));
            pen.setTextSize(dp(11));
        }
        @Override protected void onDraw(Canvas c) {
            List<LabSample> data = series.shown();
            int end = series.end();
            if (end < 0) {
                pen.setTextAlign(Paint.Align.CENTER);
                pen.setColor(MUTED);
                c.drawText("等待车端数据", getWidth() / 2f, getHeight() / 2f, pen);
                return;
            }
            long origin = data.get(0).receivedAt;
            long last = data.get(end).receivedAt;
            long start = Math.max(origin, last - LabSeries.WINDOW_MS);
            int first = end;
            while (first > 0 && data.get(first - 1).receivedAt >= start) first--;
            double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
            for (int i = first; i <= end; i++) {
                LabSample s = data.get(i);
                double v = metric.value(s);
                if (!Double.isNaN(v)) {
                    min = Math.min(min, v);
                    max = Math.max(max, v);
                }
            }
            if (min > max) {
                pen.setTextAlign(Paint.Align.CENTER);
                pen.setColor(MUTED);
                c.drawText(metric == Metric.ERROR ? "直行锁定航向后显示误差" : "暂无有效采样",
                        getWidth() / 2f, getHeight() / 2f, pen);
                return;
            }
            if (metric == Metric.PWM) { min = -255; max = 255; }
            else {
                min = Math.floor(min);
                max = Math.ceil(max);
                if (min == max) { min--; max++; }
            }
            String low = LabSeries.number(min), high = LabSeries.number(max);
            float left = Math.max(pen.measureText(low), pen.measureText(high)) + dp(16);
            float right = getWidth() - dp(12), top = dp(15), bottom = getHeight() - dp(27);
            pen.setStrokeWidth(dp(1));
            pen.setColor(LINE);
            for (int i = 0; i <= 4; i++) {
                float y = top + (bottom - top) * i / 4;
                c.drawLine(left, y, right, y, pen);
            }
            pen.setTextAlign(Paint.Align.RIGHT);
            pen.setColor(MUTED);
            c.drawText(high, left - dp(6), top + dp(4), pen);
            c.drawText(low, left - dp(6), bottom + dp(4), pen);
            long span = Math.max(1000, last - start);
            c.drawText(seconds(start + span - origin), right, bottom + dp(18), pen);
            pen.setTextAlign(Paint.Align.LEFT);
            c.drawText(seconds(start - origin), left, bottom + dp(18), pen);
            if (min < 0 && max > 0) {
                float zero = top + (float)(max / (max - min)) * (bottom - top);
                c.drawLine(left, zero, right, zero, pen);
            }
            for (int trace = 0; trace < (metric == Metric.PWM ? 2 : 1); trace++) {
                pen.setStrokeWidth(dp(2));
                pen.setColor(trace == 0 ? MINT : AMBER);
                float prevX = 0, prevY = 0;
                long prev = -1;
                for (int i = first; i <= end; i++) {
                    LabSample s = data.get(i);
                    double value = trace == 0 ? metric.value(s) : s.right;
                    if (Double.isNaN(value)) { prev = -1; continue; }
                    float x = left + (right - left) * (s.receivedAt - start) / span;
                    float y = top + (float)((max - value) / (max - min)) * (bottom - top);
                    if (prev >= 0 && s.receivedAt - prev < STALE_MS) c.drawLine(prevX, prevY, x, y, pen);
                    if (prev < 0 || i == end) c.drawCircle(x, y, dp(3), pen);
                    prevX = x;
                    prevY = y;
                    prev = s.receivedAt;
                }
            }
        }
    }
}
