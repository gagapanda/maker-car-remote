package cn.makerbot.remote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;

/** Passive display of stopped ultrasonic readings. The user controls every turn. */
final class ScanPlot extends View {
    final PolarScan scan = new PolarScan();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable expire = this::invalidate;
    private final float dp;
    private static final int MINT = DriveStyle.ACCENT, LIGHT = DriveStyle.MUTED, AMBER = DriveStyle.WARNING;

    ScanPlot(Context context) {
        super(context);
        dp = getResources().getDisplayMetrics().density;
        paint.setTextAlign(Paint.Align.CENTER);
        setContentDescription("手控超声波扫描图，朝上为初始车头方向，空白区域未知");
    }

    void clear() { scan.clear(); removeCallbacks(expire); invalidate(); }
    void accept(LabSample s) {
        scan.accept(s);
        invalidate();
    }

    private String status() {
        switch (scan.state) {
            case STABLE: return "已采 " + scan.currentCm() + " cm";
            case COLLECTING: return "采集中 " + scan.collected() + "/3";
            case UNSTABLE: return "波动 · 继续停稳";
            case NO_ECHO: return "无回波 · 未知";
            case FAULT: return "测距故障";
            case UNKNOWN: return "等候有效读数";
            case TURNING: return "转动中";
            default: return "等待停稳";
        }
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float font = Math.min(13 * dp, Math.min(w / 13, h / 12));
        float r = Math.min(w * .45f, (h - 4 * font) * .5f);
        if (r < 1) return;
        float x = w / 2, y = h / 2;
        long now = SystemClock.elapsedRealtime();
        boolean fresh = scan.fresh(now);
        paint.setTextSize(font);
        paint.setColor(LIGHT);
        c.drawText("超声波 · 图示 2 m", x, font, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp);
        paint.setColor(DriveStyle.BORDER);
        for (int n = 1; n <= 4; ++n) c.drawCircle(x, y, r * n / 4, paint);
        c.drawLine(x, y-r, x, y+r, paint);
        c.drawLine(x-r, y, x+r, y, paint);
        paint.setStyle(Paint.Style.FILL);
        boolean mapped = scan.canTurn(now);
        int color = !mapped || !scan.stationary ? LIGHT : scan.currentCm() > 0 ? MINT : AMBER;
        if (mapped) {
            c.save();
            c.rotate(scan.bearing10 / 10f, x, y);
            paint.setColor((color & 0xffffff) | 0x35000000);
            c.drawArc(x-r,y-r,x+r,y+r,-95,10,true,paint);
            paint.setColor(color);
            c.drawLine(x,y,x,y-r,paint);
            c.drawCircle(x,y-r,dp*2.5f,paint);
            c.restore();
            for (int i = 0; i < PolarScan.SECTORS; i++) {
                int cm = scan.at(i);
                if (cm <= 0) continue;
                double angle = Math.toRadians(10*i);
                float distance = r * Math.min(cm, 200) / 200;
                paint.setColor(cm <= 15 ? 0xffff8995 : cm > 200 ? LIGHT : AMBER);
                c.drawCircle(x + distance * (float)Math.sin(angle),
                        y - distance * (float)Math.cos(angle), dp * 3.1f, paint);
            }
        }
        paint.setColor(MINT);
        c.drawCircle(x, y, 2*dp, paint);
        String status = !fresh ? "等候车况 · 空白未知" : !mapped ? "静止建立参考方向"
                : scan.count() + "点 · " + status();
        paint.setColor(color);
        float textWidth = paint.measureText(status);
        if (textWidth > w - 2 * dp) paint.setTextSize(font * (w - 2 * dp) / textWidth);
        c.drawText(status, x, h - font*.3f, paint);
        removeCallbacks(expire);
        if (fresh) postDelayed(expire, scan.remainingMs(now));
    }
}
