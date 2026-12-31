package cn.makerbot.remote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;

/** Passive instrument. Only TEL data moves the belts. The dashed guide is input intent. */
final class TiltGauge extends View {
    private static final int MINT = DriveStyle.ACCENT, AMBER = DriveStyle.WARNING, MUTED = DriveStyle.MUTED;
    private static final int WHITE = DriveStyle.TEXT, RED = 0xffff8995, LINE = DriveStyle.BORDER;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final GaugeMotion motion = new GaugeMotion();
    private final float density;
    private final Shader shell = new LinearGradient(-26, -40, 30, 41,
            new int[]{0xffedffd8, 0xffaeda94, 0xff69866c}, null, Shader.TileMode.CLAMP);
    private final Shader belt = new LinearGradient(0, -38, 0, 38,
            new int[]{0xff687c6b, 0xff293b30, 0xff536b59}, null, Shader.TileMode.CLAMP);
    private float leftPhase, rightPhase, guidePhase;
    private long lastFrame;
    private String intent = "输入待机", range = "", motors = "", angles = "";
    private int angleRoll = 1000, anglePitch = 1000, lastPercent = -1;
    private String direction = "";
    private boolean scheduled;
    private final Runnable ticker = () -> {
        scheduled = false;
        invalidate();
    };

    TiltGauge(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        pen.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        pen.setStrokeCap(Paint.Cap.ROUND);
    }

    void setLink(boolean linked, boolean supported) {
        motion.link(linked, supported, SystemClock.elapsedRealtime());
        if (!motion.supported) leftPhase = rightPhase = 0;
        if (!linked) input(false, 0, 0);
        invalidate();
    }

    void setReady(boolean value) {
        if (motion.ready == value) return;
        motion.ready = value;
        input(false, 0, 0);
    }

    void input(boolean pressed, float horizontal, float vertical) {
        boolean moving = motion.moving;
        motion.input(pressed, horizontal, vertical);
        if (moving && !motion.moving && motion.linked) brake();
        String dir = !motion.linked || !motion.ready ? "输入待机" : !motion.held ? "等待输入"
                : !motion.moving ? "输入回中" : motion.travel == 0 ? (motion.steer < 0 ? "左旋" : "右旋")
                : motion.travel > 0 ? (motion.steer < 0 ? "左前" : motion.steer > 0 ? "右前" : "前进")
                : (motion.steer < 0 ? "左后" : motion.steer > 0 ? "右后" : "倒车");
        int pct = motion.moving ? Math.round(100 * Math.min(1f,
                (float)Math.hypot(horizontal, vertical))) : 0;
        if (lastPercent != pct || !direction.equals(dir)) {
            if (!direction.equals(dir)) setContentDescription(motion.moving ? "预测 " + dir : dir);
            direction = dir;
            lastPercent = pct;
            intent = motion.moving ? "预测 " + dir + " " + pct + "%" : dir;
        }
        postInvalidateOnAnimation();
    }

    void brake() {
        motion.brakeUntil = SystemClock.elapsedRealtime() + GaugeMotion.BRAKE_MS;
        invalidate();
    }

    void accept(LabSample s) {
        motion.accept(s);
        if (motion.sample != s || s == null) return;
        range = s.cm >= 0 ? "前方 " + s.cm + " cm" : s.cm == -1 ? "无回波" :
                s.cm == -2 ? "测距异常" : "等待测距";
        motors = "PWM  " + signed(s.left) + " / " + signed(s.right);
        invalidate();
    }

    private static String signed(int n) { return n > 0 ? "+" + n : Integer.toString(n); }

    void level(float rollDegrees, float pitchDegrees, boolean valid) {
        motion.level(rollDegrees, pitchDegrees, valid, SystemClock.elapsedRealtime());
        int r = Math.round(rollDegrees), p = Math.round(pitchDegrees);
        if (valid && (angleRoll != r || anglePitch != p)) {
            angles = "横 " + signed(r) + "°  纵 " + signed(p) + "°";
            angleRoll = r;
            anglePitch = p;
        }
        postInvalidateOnAnimation();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        lastFrame = 0;
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(ticker);
        scheduled = false;
        super.onDetachedFromWindow();
    }

    private void box(Canvas c, float x, float y, float w, float h, float r, int color) {
        pen.setColor(color);
        c.drawRoundRect(x, y, x + w, y + h, r, r, pen);
    }

    private void line(Canvas c, float x, float y, float x2, float y2, float width, int color) {
        pen.setStrokeWidth(width);
        pen.setColor(color);
        c.drawLine(x, y, x2, y2, pen);
    }

    private void dot(Canvas c, float x, float y, float radius, int color) {
        pen.setColor(color);
        c.drawCircle(x, y, radius, pen);
    }

    private void text(Canvas c, String label, float x, float y, float width, float size, int color) {
        if (width < 2 || label.isEmpty()) return;
        pen.setTextSize(size);
        float measured = pen.measureText(label);
        if (measured > width) pen.setTextSize(size * width / measured);
        pen.setTextAlign(Paint.Align.CENTER);
        pen.setColor(color);
        c.drawText(label, x, y - (pen.ascent() + pen.descent()) * .5f, pen);
    }

    private void arc(Canvas c, float radius, float start, float sweep, float stroke, int color) {
        pen.setStyle(Paint.Style.STROKE);
        pen.setColor(color);
        pen.setStrokeWidth(stroke);
        c.drawArc(-radius, -radius, radius, radius, start, sweep, false, pen);
        pen.setStyle(Paint.Style.FILL);
    }

    private void track(Canvas c, float x, float phase, int pwm) {
        box(c, x - 1, -39, 20, 78, 7, 0xff030d16);
        c.save();
        c.clipRect(x, -36, x + 18, 36);
        for (int i = -10; i <= 10; i++) {
            float y = i * 6 + phase;
            pen.setShader(belt);
            pen.setAlpha(255);
            c.drawRoundRect(x + .5f, y, x + 17.5f, y + 4.6f, 1.2f, 1.2f, pen);
            pen.setShader(null);
            box(c, x + 2, y + .6f, 14, 1, .5f, 0xff7091a2);
            if (pwm != 0 && i % 3 == 0)
                box(c, x + 4, y + 1, 10, 2, 1, pwm > 0 ? MINT : AMBER);
        }
        c.restore();
    }

    private void rover(Canvas c, LabSample s, boolean braking) {
        box(c, -44, -35, 88, 81, 12, 0x7001070e);
        track(c, -43, leftPhase, s == null ? 0 : s.left);
        track(c, 25, rightPhase, s == null ? 0 : s.right);
        pen.setShader(shell);
        pen.setAlpha(255);
        c.drawRoundRect(-25, -40, 25, 40, 9, 9, pen);
        pen.setShader(null);
        box(c, -20, -33, 40, 19, 6, 0xff14303f);
        box(c, -17, -10, 34, 35, 5, 0xff224959);
        for (int i = 0; i < 3; i++) line(c, -10, 10 + i * 5, 10, 10 + i * 5, 2, 0xff527783);
        for (int side = -1; side <= 1; side += 2) {
            float sensor = side * 9;
            dot(c, sensor, -23.5f, 7, 0xff06131d);
            dot(c, sensor, -23.5f, 4.8f, s == null ? 0xff54788c : s.cm < 0 ? AMBER : MINT);
            dot(c, sensor, -23.5f, 2.8f, 0xff103141);
            box(c, side * 14 - 5, -40, 10, 3, 1.5f, s == null ? MUTED : WHITE);
            box(c, side * 14 - 6, 30, 12, 6, 2, 0xff193043);
            if (braking) {
                dot(c, side * 14, 34, 12, 0x40ff2749);
                dot(c, side * 14, 34, 8, 0x60ff2749);
            }
            box(c, side * 14 - 5, 31, 10, 4, 2, braking ? RED : 0xff883843);
            line(c, 8 * side, 3, 0, -3, 2.5f, s == null ? MUTED : MINT);
        }
    }

    private void rangeWaves(Canvas c, LabSample s, long now, boolean animate) {
        if (s == null || s.cm < 0) return;
        boolean near = s.cm <= 10 || s.has(LabSample.BLOCKED);
        int color = near ? RED : s.cm <= 25 ? AMBER : MINT;
        // The three bands are qualitative; only the numeric header is a distance scale.
        int band = near ? 0 : s.cm <= 25 ? 1 : 2;
        for (int i = 0; i < 3; i++) {
            arc(c, 51 + i * 13, -113, 46, i == band ? 3.2f : 1.5f,
                    i == band ? color : (color & 0xffffff) | 0x48000000);
        }
        if (animate) {
            float k = (now % 1150L) / 1150f;
            arc(c, 46 + 38 * k, -113, 46, 2,
                    (color & 0xffffff) | (Math.round(135 * (1 - k)) << 24));
        }
    }

    private void guide(Canvas c, int accent) {
        if (!motion.moving) return;
        if (motion.travel == 0) {
            // A horizontal input requests a pivot, not a sideways translation.
            c.save();
            if (motion.steer < 0) c.scale(-1, 1);
            for (int i = 0; i < 2; i++) {
                arc(c, 59, -152, 105, 3, accent);
                c.save();
                c.rotate(-47);
                line(c, 59, 0, 53, -8, 3, accent);
                line(c, 59, 0, 65, -8, 3, accent);
                c.restore();
                c.rotate(180);
            }
            c.restore();
            return;
        }
        float dir = motion.travel > 0 ? -1 : 1;
        float bend = motion.bend() * 34;
        for (int side = -1; side <= 1; side += 2) {
            float x = side * 34;
            path.rewind();
            path.moveTo(x, dir * 28);
            path.quadTo(x, dir * 61, x + bend, dir * 85);
            pen.setStyle(Paint.Style.STROKE);
            pen.setStrokeWidth(6);
            pen.setColor((accent & 0xffffff) | 0x30000000);
            c.drawPath(path, pen);
            pen.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 5; i++) {
                float t = (i + guidePhase) / 5f;
                float y = dir * (28 + 66 * t - 9 * t * t);
                dot(c, x + bend * t * t, y, 2.2f, accent);
            }
        }
    }

    private void meter(Canvas c, float x, float y, float extent, int pwm, boolean live) {
        box(c, x - 2.5f, y - extent, 5, 2 * extent, 2.5f, 0xff1e3647);
        float fill = extent * pwm / 255f;
        if (live && pwm != 0)
            box(c, x - 2.5f, y - Math.max(0, fill), 5, Math.abs(fill), 2, pwm > 0 ? MINT : AMBER);
        line(c, x - 4, y, x + 4, y, 1, live ? WHITE : 0xff4c687b);
    }

    private void levelDial(Canvas c, float x, float y, float r, boolean valid) {
        dot(c, x, y, r, LINE);
        dot(c, x, y, r - 1, 0xff102534);
        line(c, x - r * .8f, y, x + r * .8f, y, .8f, 0xff628397);
        line(c, x, y - r * .8f, x, y + r * .8f, .8f, 0xff628397);
        if (valid) {
            float mag = (float)Math.hypot(motion.roll, motion.pitch);
            float factor = .73f * r / Math.max(35f, mag);
            dot(c, x + factor * motion.roll, y + factor * motion.pitch, r * .23f, mag > 35 ? AMBER : MINT);
        } else line(c, x - r * .68f, y + r * .68f, x + r * .68f, y - r * .68f, 1.4f, MUTED);
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth() / density, h = getHeight() / density;
        if (w < 1 || h < 1) return;
        long now = SystemClock.elapsedRealtime();
        boolean animate = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled();
        float dt = lastFrame == 0 ? 0 : Math.min(50, now - lastFrame) / 1000f;
        lastFrame = now;
        LabSample s = motion.fresh(now) ? motion.sample : null;
        boolean validLevel = motion.hasLevel(now);
        boolean braking = now < motion.brakeUntil || s != null && s.has(LabSample.LOCKED);
        if (animate && s != null) {
            leftPhase = GaugeMotion.advance(leftPhase, s.left, dt);
            rightPhase = GaugeMotion.advance(rightPhase, s.right, dt);
        }
        if (animate && motion.moving) guidePhase = (guidePhase + dt * 3.5f) % 1;
        int accent = !motion.moving ? MUTED : motion.travel < 0 ? AMBER : MINT;

        // Keep the text in screen units. Fit only the car and the trajectory
        // to a common, uniformly scaled coordinate space, even on tall screens.
        float font = Math.min(14, Math.max(10.5f, w / 15f));
        float header = Math.min(.20f * h, font + 11);
        float footer = Math.min(.23f * h, font + 15);
        boolean stacked = w < 208 && h > 155;
        float bottom = h - footer - (stacked ? header - 4 : 0);
        float mid = (header + bottom) / 2;
        float scale = Math.min((w - 24) / 146, (bottom - header - 3) / 181);
        if (scale <= 0) return;

        c.save();
        c.scale(density, density);
        box(c, 0, 0, w, h, 14, DriveStyle.INSET);
        line(c, 8, header, w - 8, header, .8f, LINE);
        line(c, 8, bottom, w - 8, bottom, .8f, LINE);
        if (s == null) {
            String status = !motion.linked ? "未连接 · 无车况" :
                    !motion.supported ? (now < motion.probeUntil ? "检测车端功能" : "旧固件 · 无遥测")
                    : motion.sample == null ? "等待车端回传" : "车况数据已过期";
            text(c, status, w * .5f, header / 2, w - 10, font, motion.sample == null ? MUTED : AMBER);
            if (stacked) text(c, "PWM   — / —", w * .5f, bottom + (header - 4) / 2, w - 10, font, MUTED);
        } else {
            int color = s.has(LabSample.BLOCKED) || s.cm == -2 ? RED : s.cm < 0 ? AMBER : MINT;
            float split = stacked ? w : w * .43f;
            text(c, range, split / 2, header / 2, split - 6, font, color);
            if (stacked) text(c, motors, w * .5f, bottom + (header - 4) / 2, w - 10, font, WHITE);
            else text(c, motors, (split + w) / 2, header / 2, w - split - 6, font, WHITE);
        }

        c.save();
        c.clipRect(0, header + 1, w, bottom - 1);
        float pitch = Math.max(13, scale * 15);
        for (float y = mid; y < bottom; y += pitch) {
            for (float x = w * .5f % pitch; x < w - 14; x += pitch) {
                if (x < 14) continue;
                dot(c, x, y, .8f, LINE);
                if (y > mid) dot(c, x, 2 * mid - y, .8f, LINE);
            }
        }
        float extent = (bottom - header) * .39f;
        meter(c, 8, mid, extent, s == null ? 0 : s.left, s != null);
        meter(c, w - 8, mid, extent, s == null ? 0 : s.right, s != null);
        c.translate(w / 2, mid);
        c.scale(scale, scale);
        arc(c, 58, 160, 40, 1, LINE);
        arc(c, 58, -20, 40, 1, LINE);
        rangeWaves(c, s, now, animate);
        guide(c, accent);
        rover(c, s, braking);
        c.restore();

        float labelY = h - footer / 2, radius = Math.min(12, footer / 2 - 2);
        float levelWidth = w >= 230 ? w * .49f : w >= 155 ? 62 : 2 * radius + 12;
        text(c, intent, (w - levelWidth) / 2, labelY, w - levelWidth - 6, font, accent);
        float levelX = w - levelWidth + radius + 3;
        levelDial(c, levelX, labelY, radius, validLevel);
        if (w >= 155) {
            float left = levelX + radius + 3;
            String label = !validLevel ? "水平 —" : w >= 230 ? angles : "水平";
            text(c, label, (left + w) * .5f, labelY, w - left - 5, font - 1, MUTED);
        }
        c.restore();
        // Bound background animation to 30 Hz and keep at most one pending timer.
        // User input invalidates independently and does not wait for this timer.
        boolean streaming = animate && (motion.moving ||
                s != null && (s.left != 0 || s.right != 0 || s.cm >= 0));
        if (!scheduled && isShown() && (streaming || s != null || validLevel || now < motion.brakeUntil ||
                motion.linked && now < motion.probeUntil)) {
            scheduled = postDelayed(ticker, streaming ? 33 : 100);
        }
    }
}
