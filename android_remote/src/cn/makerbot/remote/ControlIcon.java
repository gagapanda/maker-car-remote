package cn.makerbot.remote;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

final class ControlIcon extends Drawable {
    static final int STOP = 0, HORN = 1, LEFT = 2, RIGHT = 3;
    static final int DANCE = 4, PHOTO = 5, MUSIC = 6, BELL = 7, BLUETOOTH = 8, MODE = 9;
    private final int kind;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    ControlIcon(int kind, int color, int size) {
        this.kind = kind;
        paint.setColor(color);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(kind >= DANCE ? 1.8f : 2.2f);
        setBounds(0, 0, size, size);
        if (kind == HORN) {
            path.moveTo(3, 9);
            path.lineTo(8, 9);
            path.lineTo(13, 5);
            path.lineTo(13, 19);
            path.lineTo(8, 15);
            path.lineTo(3, 15);
            path.close();
            path.moveTo(16, 9);
            path.quadTo(19, 12, 16, 15);
            path.moveTo(19, 6);
            path.quadTo(25, 12, 19, 18);
        } else if (kind == LEFT || kind == RIGHT) {
            path.moveTo(19, 20);
            path.lineTo(19, 14);
            path.quadTo(19, 8, 13, 8);
            path.lineTo(4, 8);
            path.moveTo(9, 3);
            path.lineTo(4, 8);
            path.lineTo(9, 13);
        } else if (kind == DANCE) {
            path.addCircle(13, 4, 2, Path.Direction.CW);
            path.moveTo(3, 6); path.lineTo(10, 10); path.lineTo(15, 9); path.lineTo(21, 4);
            path.moveTo(12, 10); path.lineTo(10, 15); path.lineTo(4, 21);
            path.moveTo(10, 15); path.lineTo(17, 15); path.lineTo(19, 21);
        } else if (kind == PHOTO) {
            path.addRoundRect(2, 4, 22, 20, 3, 3, Path.Direction.CW);
            path.addCircle(8, 9, 1.6f, Path.Direction.CW);
            path.moveTo(3, 18); path.lineTo(9, 13); path.lineTo(12, 16);
            path.lineTo(17, 10); path.lineTo(22, 15);
        } else if (kind == MUSIC) {
            path.addOval(2, 15, 9, 21, Path.Direction.CW);
            path.addOval(14, 12, 21, 18, Path.Direction.CW);
            path.moveTo(9, 18); path.lineTo(9, 6); path.lineTo(21, 3); path.lineTo(21, 15);
            path.moveTo(9, 10); path.lineTo(21, 7);
        } else if (kind == BELL) {
            path.moveTo(12, 2); path.lineTo(12, 4);
            path.cubicTo(3, 4, 8, 13, 3, 17); path.lineTo(21, 17);
            path.cubicTo(16, 13, 21, 4, 12, 4);
            path.moveTo(10, 20); path.quadTo(12, 23, 14, 20);
        } else if (kind == BLUETOOTH) {
            path.moveTo(5, 6); path.lineTo(18, 16); path.lineTo(11, 22);
            path.lineTo(11, 2); path.lineTo(18, 8); path.lineTo(5, 18);
        } else if (kind == MODE) {
            path.moveTo(6, 9); path.lineTo(12, 15); path.lineTo(18, 9);
        }
    }

    @Override public void draw(Canvas canvas) {
        canvas.save();
        canvas.translate(getBounds().left, getBounds().top);
        canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f);
        if (kind == STOP) {
            canvas.drawRoundRect(4, 4, 20, 20, 3, 3, paint);
        } else {
            paint.setStyle(Paint.Style.STROKE);
            if (kind == RIGHT) canvas.scale(-1, 1, 12, 12);
            canvas.drawPath(path, paint);
        }
        canvas.restore();
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
