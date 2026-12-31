package cn.makerbot.remote;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/** A self-contained simulation dialog: it only receives a frozen program. */
final class BlockPreview extends Dialog {
    private static final int BG = DriveStyle.BACKGROUND, MINT = DriveStyle.ACCENT, WHITE = DriveStyle.TEXT,
            MUTED = DriveStyle.MUTED, PANEL = DriveStyle.PANEL, AMBER = DriveStyle.WARNING;
    private final ActionProgram program;
    private final Track track;
    private final ScrollView scroll;
    private final LinearLayout list;
    private final TextView state, play;
    private final SeekBar range;
    private final ProgressBar bar;
    private ProgramPreview car;
    private long last;
    private int active = -1;
    private boolean running;

    BlockPreview(Activity context, ActionProgram plan) {
        super(context, context.getApplicationInfo().theme);
        program = plan;
        car = new ProgramPreview(plan);
        int width = context.getResources().getConfiguration().screenWidthDp;
        boolean wide = width >= 520 && width > context.getResources().getConfiguration().screenHeightDp;
        LinearLayout root = box(false);
        root.setBackgroundColor(BG);
        int margin = dp(Math.max(12, (width - (wide ? 960 : 540)) / 2));
        root.setPadding(margin, dp(8), margin, dp(8));
        root.addView(label("离线预演", 22, WHITE));
        root.addView(label("轨迹示意，不控制实车", 13, MUTED));
        state = label("调整模拟距离，再开始预演", 16, MINT);
        state.setMinHeight(dp(32));
        root.addView(state);
        LinearLayout body = box(wide);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        track = new Track(context);
        track.setBackground(background(DriveStyle.INSET));
        body.addView(track, wide ? new LinearLayout.LayoutParams(0, -1, 5) :
                new LinearLayout.LayoutParams(-1, 0, 5));
        list = box(false);
        scroll = new ScrollView(context);
        scroll.addView(list);
        LinearLayout.LayoutParams pane = wide ? new LinearLayout.LayoutParams(0, -1, 4)
                : new LinearLayout.LayoutParams(-1, 0, 4);
        if (wide) pane.leftMargin = dp(8); else pane.topMargin = dp(6);
        body.addView(scroll, pane);
        for (int i = 0; i < plan.steps.size(); i++) {
            TextView item = label((i + 1) + "   " + plan.steps.get(i).label(), 14, MUTED);
            item.setPadding(dp(10 + plan.flow.depth(i) * 12), dp(7), dp(3), dp(7));
            list.addView(item);
        }
        bar = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(plan.flow.size());
        bar.setProgressTintList(ColorStateList.valueOf(MINT));
        bar.setContentDescription("预演进度");
        root.addView(bar, new LinearLayout.LayoutParams(-1, dp(12)));
        LinearLayout controls = box(true);
        range = new SeekBar(context);
        range.setMax(199);
        range.setProgress(49);
        range.setContentDescription("模拟前方距离，1 到 200 厘米");
        TextView distance = label("前方 50 cm", 14, WHITE);
        distance.setMinWidth(dp(96));
        range.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar slider, int n, boolean user) {
                distance.setText("前方 " + (n + 1) + " cm");
                distance.setTextColor(n < 10 ? AMBER : WHITE);
            }
            @Override public void onStartTrackingTouch(SeekBar slider) {}
            @Override public void onStopTrackingTouch(SeekBar slider) {}
        });
        controls.addView(distance);
        controls.addView(range, new LinearLayout.LayoutParams(0, dp(48), 1));
        root.addView(controls);
        LinearLayout actions = box(true);
        TextView back = label("返回编辑", 15, WHITE);
        back.setOnClickListener(v -> dismiss());
        back.setBackground(DriveStyle.button(PANEL, DriveStyle.BORDER, dp(10), dp(1)));
        back.setFocusable(true);
        back.setGravity(Gravity.CENTER);
        play = label("开始预演", 15, BG);
        play.setGravity(Gravity.CENTER);
        play.setBackground(DriveStyle.button(MINT, 0, dp(10), dp(1)));
        play.setFocusable(true);
        play.setOnClickListener(v -> toggle());
        actions.addView(back, new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams start = new LinearLayout.LayoutParams(0, dp(48), 1);
        start.leftMargin = dp(8);
        actions.addView(play, start);
        root.addView(actions);
        setContentView(root);
        setOnDismissListener(d -> stopAnimation());
    }

    private void toggle() {
        if (running) {
            stopAnimation();
            state.setText("预演已取消");
            return;
        }
        car = new ProgramPreview(program);
        play.setText("取消预演");
        running = true;
        last = SystemClock.elapsedRealtime();
        tick.run();
    }

    private void stopAnimation() {
        running = false;
        track.removeCallbacks(tick);
        play.setText("重新预演");
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running || !isShowing()) return;
            long now = SystemClock.elapsedRealtime();
            car.advance((int)Math.min(80, now - last), range.getProgress() + 1);
            last = now;
            track.invalidate();
            bar.setProgress(car.progress());
            int source = car.sourceIndex();
            if (active != source) {
                if (active >= 0) {
                    TextView old = (TextView)list.getChildAt(active);
                    old.setTextColor(MUTED);
                    old.setBackground(null);
                }
                active = source;
                TextView item = (TextView)list.getChildAt(active);
                item.setBackground(background(DriveStyle.SELECTED));
                item.setTextColor(MINT);
                scroll.scrollTo(0, Math.max(0, item.getTop() - scroll.getHeight() / 3));
            }
            String message = car.result != null ? car.result
                    : "第 " + (source + 1) + " 块 · " + program.steps.get(source).label();
            String detail = car.detail();
            if (!detail.isEmpty()) message += "   " + detail;
            if (!message.contentEquals(state.getText())) state.setText(message);
            if (car.result != null) stopAnimation();
            else track.postDelayed(this, 32);
        }
    };

    private final class Track extends View {
        private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        Track(Activity context) { super(context); setContentDescription("虚拟小车路径"); }
        @Override protected void onDraw(Canvas canvas) {
            float minX = car.x, maxX = car.x, minY = car.y, maxY = car.y;
            for (int i = 0; i < car.points; i++) {
                minX = Math.min(minX, car.xs[i]); maxX = Math.max(maxX, car.xs[i]);
                minY = Math.min(minY, car.ys[i]); maxY = Math.max(maxY, car.ys[i]);
            }
            float scale = Math.max(1f, Math.min((getWidth() - dp(56)) / Math.max(6f, maxX - minX),
                    (getHeight() - dp(56)) / Math.max(6f, maxY - minY)));
            float ox = (getWidth() - (maxX + minX) * scale) / 2;
            float oy = (getHeight() - (maxY + minY) * scale) / 2;
            pen.setColor(DriveStyle.BORDER);
            for (float y = dp(9); y < getHeight(); y += dp(16)) {
                for (float x = dp(9); x < getWidth(); x += dp(16))
                    canvas.drawCircle(x, y, dp(1), pen);
            }
            canvas.save();
            canvas.translate(ox, oy);
            pen.setColor(AMBER);
            canvas.drawCircle(0, 0, dp(5), pen);
            pen.setColor(MINT);
            pen.setStrokeWidth(dp(3));
            for (int i = 1; i <= car.points; i++) {
                float x = i == car.points ? car.x : car.xs[i];
                float y = i == car.points ? car.y : car.ys[i];
                canvas.drawLine(car.xs[i-1] * scale, car.ys[i-1] * scale, x * scale, y * scale, pen);
            }
            canvas.translate(car.x * scale, car.y * scale);
            canvas.rotate(car.angle);
            canvas.scale(dp(10) / 10f, dp(10) / 10f);
            pen.setColor(DriveStyle.MUTED);
            canvas.drawRoundRect(-14, -15, -8, 15, 3, 3, pen);
            canvas.drawRoundRect(8, -15, 14, 15, 3, 3, pen);
            pen.setColor(MINT);
            canvas.drawRoundRect(-8, -13, 8, 13, 3, 3, pen);
            pen.setColor(BG);
            pen.setStrokeWidth(2.5f);
            canvas.drawLine(-5, -3, 0, -9, pen);
            canvas.drawLine(0, -9, 5, -3, pen);
            canvas.restore();
        }
    }

    private int dp(int value) { return Math.round(value * getContext().getResources().getDisplayMetrics().density); }
    private GradientDrawable background(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(14));
        return shape;
    }
    private TextView label(String text, int size, int color) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }
    private LinearLayout box(boolean horizontal) {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }
}
