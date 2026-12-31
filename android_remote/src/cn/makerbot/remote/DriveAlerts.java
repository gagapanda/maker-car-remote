package cn.makerbot.remote;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.View;

/** The border is independent of the phone's vibrator, alarm setting and touch feedback. */
final class DriveAlerts {
    private final AlertGate gate = new AlertGate();
    private final SharedPreferences settings;
    private final GradientDrawable border = new GradientDrawable();
    private final Vibrator vibrator;
    private boolean enabled, available, active;
    private View root;

    DriveAlerts(Activity host) {
        settings = host.getPreferences(Context.MODE_PRIVATE);
        enabled = settings.getBoolean("warningVibration", true);
        vibrator = (Vibrator)host.getSystemService(Context.VIBRATOR_SERVICE);
        try { available = vibrator != null && vibrator.hasVibrator(); }
        catch (RuntimeException ignored) { available = false; }
        border.setStroke(Math.max(3, Math.round(4 * host.getResources().getDisplayMetrics().density)), 0xffff4256);
    }

    void attach(View view) {
        if (root != null) root.setForeground(null);
        root = view;
        root.setForeground(active ? border : null);
    }

    boolean available() { return available; }
    String label() { return !available ? "无振动器" : enabled ? "警示振动 · 开" : "警示振动 · 关"; }

    void toggle() {
        enabled = !enabled;
        settings.edit().putBoolean("warningVibration", enabled).apply();
        if (!enabled) silence();
    }

    void silence() {
        if (available) {
            try { vibrator.cancel(); }
            catch (RuntimeException ignored) { available = false; }
        }
    }

    void update(boolean danger, boolean foreground, long now) {
        if (active != danger) {
            active = danger;
            if (root != null) root.setForeground(active ? border : null);
        }
        if (!gate.update(active, foreground && enabled && available, now)) return;
        long[] pattern = {0, 80, 75, 120};
        try {
            if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1));
            else vibrator.vibrate(pattern, -1);
        } catch (RuntimeException ignored) {
            available = false;
        }
    }
}
