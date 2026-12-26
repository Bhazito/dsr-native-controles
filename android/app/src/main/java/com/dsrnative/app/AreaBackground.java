package com.dsrnative.app;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Scenery only. All compositing finishes before the original frame and game HUD are drawn. */
final class AreaBackground {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int FADE_MS = 1500;
    private final Rect dest = new Rect();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint shade = new Paint();
    private Bitmap current, previous;
    private int requested, generation;
    private long started;

    void select(View page, int id) {
        if (id == requested) return;
        if (id <= 0 || id > 36) {
            clear();
            page.invalidate();
            return;
        }
        requested = id;
        int ticket = ++generation;
        AssetManager assets = page.getResources().getAssets();
        WORKER.execute(() -> {
            Bitmap scene = load(assets, id);
            MAIN.post(() -> {
                if (ticket != generation || !page.isAttachedToWindow()) return;
                previous = current;
                current = scene;
                started = SystemClock.uptimeMillis();
                page.invalidate();
            });
        });
    }

    void clear() {
        ++generation;
        requested = 0;
        previous = current = null;
    }

    void draw(Canvas canvas, View page, long now) {
        if (current == null) {
            previous = null;
            return;
        }
        int w = page.getWidth(), h = page.getHeight();
        if (w <= 0 || h <= 0) return;
        if (dest.isEmpty() || width != w || height != h) {
            width = w;
            height = h;
            float scale = Math.max((float) w / current.getWidth(), (float) h / current.getHeight());
            int dx = Math.round((current.getWidth() * scale - w) / 2);
            int dy = Math.round((current.getHeight() * scale - h) / 2);
            dest.set(-dx, -dy, w + dx, h + dy);
            float radius = (float) Math.hypot(w, h) / 2;
            shade.setShader(new RadialGradient(w / 2f, h / 2f, radius,
                    new int[]{0, 0, 0x60000000, 0xd4000000}, new float[]{0, .18f, .55f, 1}, Shader.TileMode.CLAMP));
        }
        long elapsed = Math.max(0, now - started);
        if (elapsed >= FADE_MS) previous = null;
        paint.setAlpha(255);
        if (previous != null) canvas.drawBitmap(previous, null, dest, paint);
        if (elapsed < FADE_MS) {
            paint.setAlpha((int) (255 * elapsed / FADE_MS));
            page.postInvalidateDelayed(33);
        }
        canvas.drawBitmap(current, null, dest, paint);
        canvas.drawColor(0x87000000); // 135/255 = 53% black, over scenery only
        canvas.drawRect(0, 0, w, h, shade);
    }

    private int width, height;

    private static Bitmap load(AssetManager assets, int id) {
        try (InputStream stream = assets.open("areas/" + id + ".webp")) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 2;
            options.inMutable = true;
            Bitmap b = BitmapFactory.decodeStream(stream, null, options);
            if (b == null) throw new IOException("invalid PNG");
            // Three small box passes at half source size approximate the preview's 6 px blur at 1240.
            int w = b.getWidth(), h = b.getHeight();
            int[] pixels = new int[w * h], tmp = new int[w * h];
            b.getPixels(pixels, 0, w, 0, 0, w, h);
            for (int pass = 0; pass < 3; ++pass) {
                blur(pixels, tmp, w, h);
                blur(tmp, pixels, h, w);
            }
            b.setPixels(pixels, 0, w, 0, 0, w, h);
            return b;
        } catch (IOException | RuntimeException e) {
            Log.w("Companion", "Area background unavailable: " + id, e);
            return null;
        }
    }

    // Average a row and transpose it, so the next pass runs vertically. Source art is opaque.
    private static void blur(int[] src, int[] dst, int w, int h) {
        for (int y = 0; y < h; ++y) {
            for (int x = 0; x < w; ++x) {
                int i = y * w + x;
                int a = src[x == 0 ? i : i - 1], b = src[i], c = src[x == w - 1 ? i : i + 1];
                int r = ((a >> 16 & 255) + (b >> 16 & 255) + (c >> 16 & 255) + 1) / 3;
                int g = ((a >> 8 & 255) + (b >> 8 & 255) + (c >> 8 & 255) + 1) / 3;
                int blue = ((a & 255) + (b & 255) + (c & 255) + 1) / 3;
                dst[x * h + y] = 0xff000000 | r << 16 | g << 8 | blue;
            }
        }
    }
}
