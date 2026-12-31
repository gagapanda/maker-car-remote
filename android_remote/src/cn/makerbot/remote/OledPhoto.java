package cn.makerbot.remote;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;

import java.io.IOException;
import java.io.InputStream;

final class OledPhoto {
    static final int WIDTH = 128, HEIGHT = 64;
    final byte[] pixels;
    final Bitmap preview;

    private OledPhoto(byte[] pixels, Bitmap preview) {
        this.pixels = pixels;
        this.preview = preview;
    }

    // Rebuilds the editable photo and its black/white preview from the 1024-byte
    // frame kept in private storage, so saved photos can be sent without picking
    // the original image again.
    static OledPhoto fromPixels(byte[] pixels) {
        if (pixels == null || pixels.length != WIDTH * HEIGHT / 8) return null;
        Bitmap preview = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        int[] colors = new int[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                boolean lit = (pixels[(y / 8) * WIDTH + x] & (1 << (y % 8))) != 0;
                colors[y * WIDTH + x] = lit ? Color.WHITE : Color.BLACK;
            }
        }
        preview.setPixels(colors, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
        return new OledPhoto(pixels.clone(), preview);
    }

    static OledPhoto load(ContentResolver resolver, Uri uri) throws IOException {
        Bitmap image = decode(resolver, uri);
        if (image == null) throw new IOException("Cannot decode photo");
        Bitmap canvas = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        Canvas draw = new Canvas(canvas);
        draw.drawColor(Color.BLACK);
        float scale = Math.min((float) WIDTH / image.getWidth(), (float) HEIGHT / image.getHeight());
        float halfWidth = image.getWidth() * scale / 2f, halfHeight = image.getHeight() * scale / 2f;
        draw.drawBitmap(image, null, new RectF(WIDTH / 2f - halfWidth, HEIGHT / 2f - halfHeight,
                WIDTH / 2f + halfWidth, HEIGHT / 2f + halfHeight), new Paint(Paint.FILTER_BITMAP_FLAG));
        image.recycle();
        int[] colors = new int[WIDTH * HEIGHT];
        canvas.getPixels(colors, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
        byte[] pixels = new byte[WIDTH * HEIGHT / 8];
        int[][] dither = {{0, 8, 2, 10}, {12, 4, 14, 6}, {3, 11, 1, 9}, {15, 7, 13, 5}};
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int index = y * WIDTH + x;
                int color = colors[index];
                int gray = (77 * Color.red(color) + 150 * Color.green(color) + 29 * Color.blue(color)) >> 8;
                boolean lit = gray > 8 + 16 * dither[y & 3][x & 3];
                if (lit) pixels[(y / 8) * WIDTH + x] |= 1 << (y % 8);
                colors[index] = lit ? Color.WHITE : Color.BLACK;
            }
        }
        canvas.setPixels(colors, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
        return new OledPhoto(pixels, canvas);
    }

    private static Bitmap decode(ContentResolver resolver, Uri uri) throws IOException {
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri), (decoder, info, src) -> {
                int longest = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                decoder.setTargetSampleSize(Math.max(1, longest / 256));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream in = resolver.openInputStream(uri)) { BitmapFactory.decodeStream(in, null, options); }
        options.inSampleSize = 1;
        int longest = Math.max(options.outWidth, options.outHeight);
        while (longest / options.inSampleSize > 512) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        try (InputStream in = resolver.openInputStream(uri)) { return BitmapFactory.decodeStream(in, null, options); }
    }
}
