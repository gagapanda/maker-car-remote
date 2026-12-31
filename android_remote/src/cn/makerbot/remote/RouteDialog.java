package cn.makerbot.remote;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import cn.makerbot.remote.RoutePlanner.Point;

/** Offline drawing surface. The caller owns draft replacement and execution. */
final class RouteDialog extends Dialog {
    interface Listener { void generated(ActionProgram plan); }
    private static final int BG = DriveStyle.BACKGROUND, PANEL = DriveStyle.PANEL, INK = DriveStyle.INSET;
    private static final int TEXT = DriveStyle.TEXT, MUTED = DriveStyle.MUTED,
            MINT = DriveStyle.ACCENT, AMBER = DriveStyle.WARNING;
    private final List<Point> path = new ArrayList<>();
    private final List<Integer> undo = new ArrayList<>();
    private final Board board;
    private final TextView status, generate, backStep, clear;
    private final SeekBar speed, duration;
    private ActionProgram plan;

    RouteDialog(Activity context, Listener listener) {
        super(context, context.getApplicationInfo().theme);
        int width = context.getResources().getConfiguration().screenWidthDp;
        int height = context.getResources().getConfiguration().screenHeightDp;
        boolean wide = width >= 520 && width > height;
        LinearLayout root = box(false);
        root.setBackgroundColor(BG);
        root.setMotionEventSplittingEnabled(false);
        int margin = dp(Math.max(10, (width - (wide ? 960 : 560)) / 2));
        root.setPadding(margin, dp(10), margin, dp(10));
        LinearLayout header = box(true);
        header.addView(label("绘制路线", 23, TEXT), new LinearLayout.LayoutParams(0, -2, 1));
        backStep = button("撤销", false, () -> {
            if (undo.isEmpty()) return;
            path.subList(undo.remove(undo.size() - 1), path.size()).clear();
            refresh();
        });
        clear = button("清空", false, () -> {
            path.clear();
            undo.clear();
            refresh();
        });
        header.addView(backStep);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2);
        gap.leftMargin = dp(8);
        header.addView(clear, gap);
        root.addView(header);

        LinearLayout content = box(wide);
        content.setPadding(0, dp(10), 0, dp(10));
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        board = new Board();
        board.setBackground(surface(INK));
        board.setContentDescription("路线画布");
        content.addView(board, wide ? new LinearLayout.LayoutParams(0, -1, 3)
                : new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout settings = box(false);
        settings.setPadding(wide ? dp(12) : 0, wide ? 0 : dp(6), 0, 0);
        status = label("", 15, MINT);
        status.setMinHeight(dp(28));
        settings.addView(status);
        settings.addView(label("车头初始朝上。点按连线或拖绘，松手自动简化。每格按时间换算，实际距离会随档位和地面变化。", 13, MUTED));
        speed = slider(settings, "行驶档位", 8, 1);
        duration = slider(settings, "每格用时", 19, 4);
        if (wide) {
            ScrollView scroll = new ScrollView(getContext());
            scroll.addView(settings);
            content.addView(scroll, new LinearLayout.LayoutParams(0, -1, 2));
        } else content.addView(settings);

        LinearLayout footer = box(true);
        footer.addView(button("返回", false, this::dismiss), new LinearLayout.LayoutParams(0, -2, 1));
        generate = button("生成积木", true, () -> {
            if (plan == null) return;
            ActionProgram result = plan;
            dismiss();
            listener.generated(result);
        });
        LinearLayout.LayoutParams action = new LinearLayout.LayoutParams(0, -2, 2);
        action.leftMargin = dp(8);
        footer.addView(generate, action);
        root.addView(footer);
        setContentView(root);
        refresh();
    }

    private SeekBar slider(LinearLayout parent, String title, int max, int initial) {
        LinearLayout row = box(true);
        TextView value = label("", 14, TEXT);
        value.setMinWidth(dp(87));
        row.addView(value);
        SeekBar slider = new SeekBar(getContext());
        slider.setContentDescription(title);
        slider.setProgressTintList(ColorStateList.valueOf(MINT));
        slider.setThumbTintList(ColorStateList.valueOf(MINT));
        slider.setMax(max);
        slider.setProgress(initial);
        SeekBar.OnSeekBarChangeListener change = new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar view, int progress, boolean user) {
                int n = progress + 1;
                value.setText(max == 8 ? "速度  " + n + " 档" : "每格  " + n / 10 + "." + n % 10 + " 秒");
                if (user) refresh();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        };
        change.onProgressChanged(slider, initial, false);
        slider.setOnSeekBarChangeListener(change);
        row.addView(slider, new LinearLayout.LayoutParams(0, dp(48), 1));
        parent.addView(row);
        return slider;
    }

    private void refresh() {
        plan = null;
        status.setTextColor(MINT);
        if (path.isEmpty()) status.setText("轻点起点，车头朝上 ↑");
        else if (path.size() == 1) status.setText("继续添加路线点");
        else {
            try {
                plan = RoutePlanner.build(path, speed.getProgress() + 1, (duration.getProgress() + 1) * 100);
                status.setText(plan.steps.size() + " / 24 步 · 生成后可预演");
            } catch (IllegalArgumentException ex) {
                status.setTextColor(AMBER);
                status.setText(ex.getMessage());
            }
        }
        enable(generate, plan != null);
        enable(backStep, !undo.isEmpty());
        enable(clear, !path.isEmpty());
        board.invalidate();
    }

    private static void enable(View v, boolean enabled) {
        v.setEnabled(enabled);
        v.setAlpha(enabled ? 1 : .48f);
    }

    private int dp(int value) { return Math.round(value * getContext().getResources().getDisplayMetrics().density); }

    private LinearLayout box(boolean row) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(row ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (row) box.setGravity(Gravity.CENTER_VERTICAL);
        return box;
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextColor(color);
        view.setTextSize(size);
        view.setGravity(Gravity.CENTER_VERTICAL);
        if (size >= 15) view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    private GradientDrawable surface(int fill) {
        return DriveStyle.surface(fill, DriveStyle.BORDER, dp(14), dp(1));
    }

    private TextView button(String name, boolean primary, Runnable action) {
        TextView v = label(name, 15, primary ? BG : TEXT);
        v.setGravity(Gravity.CENTER);
        v.setMinHeight(dp(48));
        v.setPadding(dp(13), 0, dp(13), 0);
        v.setBackground(DriveStyle.button(primary ? MINT : PANEL,
                primary ? 0 : DriveStyle.BORDER, dp(10), dp(1)));
        v.setOnClickListener(ignored -> action.run());
        v.setFocusable(true);
        return v;
    }

    private final class Board extends View {
        private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final List<Point> stroke = new ArrayList<>();
        private int columns, rows, pointer = -1;
        private float cell, originX, originY, downX, downY;
        private boolean full, drawing;

        Board() {
            super(RouteDialog.this.getContext());
            pen.setStrokeCap(Paint.Cap.ROUND);
            pen.setTextAlign(Paint.Align.CENTER);
            pen.setTypeface(Typeface.DEFAULT_BOLD);
        }

        @Override protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
            if (w <= dp(32) || h <= dp(32)) return;
            if (columns == 0 || path.isEmpty()) {
                columns = Math.max(2, (w - dp(32)) / dp(38));
                rows = Math.max(2, (h - dp(32)) / dp(38));
            }
            cell = Math.min((w - dp(32)) / (float)columns, (h - dp(32)) / (float)rows);
            originX = (w - cell * columns) / 2;
            originY = (h - cell * rows) / 2;
        }

        private float x(Point p) { return originX + (float)p.x * cell; }
        private float y(Point p) { return originY + (float)p.y * cell; }

        private void addPoint(float x, float y, boolean snap) {
            float gx = Math.max(0, Math.min(columns, (x - originX) / cell));
            float gy = Math.max(0, Math.min(rows, (y - originY) / cell));
            Point next = snap ? new Point(Math.round(gx), Math.round(gy)) : new Point(gx, gy);
            if (!stroke.isEmpty() && next.distance(stroke.get(stroke.size() - 1)) < .22) return;
            if (stroke.size() == RoutePlanner.MAX_POINTS) full = true;
            else stroke.add(next);
        }

        private void drag(float x, float y) {
            // Do not turn finger jitter around an off-centre tap into a tiny
            // out-and-back gesture with an unintended 180-degree turn.
            if (!drawing && Math.hypot(x - downX, y - downY) < cell * .35) return;
            drawing = true;
            addPoint(x, y, false);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (cell <= 0) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                pointer = event.getPointerId(0);
                full = drawing = false;
                downX = event.getX();
                downY = event.getY();
                stroke.clear();
                if (!path.isEmpty()) stroke.add(path.get(path.size() - 1));
                addPoint(downX, downY, true);
            } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
                stroke.clear();
                pointer = -1;
            } else if (pointer >= 0 && event.getPointerId(0) == pointer) {
                if (action == MotionEvent.ACTION_MOVE) {
                    for (int i = 0; i < event.getHistorySize(); i++)
                        drag(event.getHistoricalX(i), event.getHistoricalY(i));
                    drag(event.getX(), event.getY());
                } else if (action == MotionEvent.ACTION_UP) {
                    drag(event.getX(), event.getY());
                    List<Point> points = RoutePlanner.simplify(stroke);
                    if (!path.isEmpty()) points.remove(0);
                    if (full || path.size() + points.size() > RoutePlanner.MAX_POINTS) {
                        Toast.makeText(getContext(), "路线过长，请缩短或分段绘制", Toast.LENGTH_SHORT).show();
                    } else if (!points.isEmpty()) {
                        undo.add(path.size());
                        path.addAll(points);
                    }
                    stroke.clear();
                    pointer = -1;
                    refresh();
                }
            }
            invalidate();
            return true;
        }

        private void trace(Canvas c, List<Point> points, int color) {
            pen.setColor(color);
            pen.setStrokeWidth(dp(3));
            for (int i = 1; i < points.size(); i++) {
                Point a = points.get(i - 1), b = points.get(i);
                c.drawLine(x(a), y(a), x(b), y(b), pen);
                if (points == path && a.distance(b) > 1.4) {
                    c.save();
                    c.translate((x(a) + x(b)) / 2, (y(a) + y(b)) / 2);
                    c.rotate((float)Math.toDegrees(Math.atan2(b.y - a.y, b.x - a.x)));
                    c.drawLine(-dp(4), -dp(4), dp(2), 0, pen);
                    c.drawLine(-dp(4), dp(4), dp(2), 0, pen);
                    c.restore();
                }
            }
        }

        private void pin(Canvas c, Point p, String title, int fill) {
            pen.setColor(fill);
            c.drawCircle(x(p), y(p), dp(12), pen);
            pen.setTextSize(dp(13));
            pen.setColor(BG);
            c.drawText(title, x(p), y(p) - (pen.ascent() + pen.descent()) / 2, pen);
        }

        @Override protected void onDraw(Canvas c) {
            if (cell <= 0) return;
            pen.setStrokeWidth(1);
            for (int i = 0; i <= columns; i++) {
                float x = originX + i * cell;
                pen.setColor(DriveStyle.BORDER);
                c.drawLine(x, originY, x, originY + rows * cell, pen);
            }
            for (int j = 0; j <= rows; j++) {
                float y = originY + j * cell;
                pen.setColor(DriveStyle.BORDER);
                c.drawLine(originX, y, originX + columns * cell, y, pen);
                pen.setColor(0xff65806b);
                for (int i = 0; i <= columns; i++) c.drawCircle(originX + i * cell, y, dp(2), pen);
            }
            trace(c, path, MINT);
            trace(c, stroke, AMBER);
            for (Point p : path) {
                pen.setColor(TEXT);
                c.drawCircle(x(p), y(p), dp(4), pen);
            }
            if (!path.isEmpty()) {
                Point start = path.get(0), end = path.get(path.size() - 1);
                boolean closed = path.size() > 1 && start.distance(end) * cell < dp(24);
                pin(c, start, closed ? "环" : "起", MINT);
                if (path.size() > 1 && !closed) pin(c, end, "终", AMBER);
            }
        }
    }
}
