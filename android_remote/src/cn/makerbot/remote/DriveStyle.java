package cn.makerbot.remote;

import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;

/** Shared colors and surfaces for the driving, instrumentation and editing screens. */
final class DriveStyle {
    static final int BACKGROUND = 0xff0e1512;
    static final int INSET = 0xff111b16;
    static final int PANEL = 0xff1b2820;
    static final int BORDER = 0xff364d3e;
    static final int TEXT = 0xfff1f6ef;
    static final int MUTED = 0xffb1c5b6;
    static final int ACCENT = 0xffc9f78c;
    static final int SELECTED = 0xff2a412b;
    static final int WARNING = 0xffffcf90;
    static final int DANGER = 0xffb72434;
    static final int ALARM = 0xff40242a;
    static final int ALARM_BORDER = 0xffb95562;

    private DriveStyle() {}

    static GradientDrawable surface(int fill, int line, int radiusPx, int strokePx) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(radiusPx);
        if (line != 0) shape.setStroke(strokePx, line);
        return shape;
    }

    static RippleDrawable button(int fill, int line, int radiusPx, int strokePx) {
        int ripple = fill == ACCENT || fill == WARNING ? 0x330e1512 : 0x38c9f78c;
        return new RippleDrawable(ColorStateList.valueOf(ripple),
                surface(fill, line, radiusPx, strokePx),
                surface(0xffffffff, 0, radiusPx, strokePx));
    }
}
