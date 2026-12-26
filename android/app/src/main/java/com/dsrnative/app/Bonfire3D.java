package com.dsrnative.app;

import android.graphics.Bitmap;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.content.res.AssetManager;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import java.io.InputStream;

import java.io.File;
import java.util.Locale;
import java.util.Random;

/**
 * The second screen's bonfire: the game's own model (BonfireModel, read from the player's game files) drawn once per
 * state into a picture. The additive hearth sheet contains only fire and ribbons.
 */
final class Bonfire3D {
    private Bonfire3D() {}

    private static final String TAG = "DSRNative";
    static final int LOADING = 0, READY = 1, FAILED = 2;
    private static volatile int sState = LOADING;
    private static volatile BonfireModel sModel;
    private static boolean sStarted;
    private static volatile Bitmap sUnlit, sLit;
    private static volatile int sSize;        // pixel size of the pictures
    private static boolean sRendering;
    private static Runnable sChanged;

    /** Reads the model once, on a background thread. `changed` runs (on that thread) when something new can be drawn. */
    static synchronized void load(final String gameDir, Runnable changed) {
        sChanged = changed;
        if (sStarted) return;
        if (gameDir == null || gameDir.isEmpty()) return;  // not known yet: tried again at the next configure
        sStarted = true;
        new Thread(() -> {
            long t0 = System.nanoTime();
            try {
                File dir = new File(gameDir);
                sModel = BonfireModel.load(new File(dir, "dvdbnd0.bhd5"), new File(dir, "dvdbnd0.bdt"), 0);
                android.util.Log.i(TAG, String.format(Locale.ROOT, "second screen: bonfire model loaded from the game files in %.0f ms",
                        (System.nanoTime() - t0) / 1e6));
            } catch (Throwable e) {
                sState = FAILED;
                android.util.Log.w(TAG, "second screen: bonfire model not loaded (own drawing used): " + e);
            }
            notifyChanged();
        }, "dsr-bonfire").start();
    }

    /** Whether loading was started (the game folder was known). */
    static synchronized boolean started() {
        return sStarted;
    }

    /** FAILED: draw the page's own bonfire instead. LOADING: draw nothing yet. */
    static int state() {
        return sState;
    }

    private static void notifyChanged() {
        Runnable r = sChanged;
        if (r != null) r.run();
    }

    /** The pictures for this pixel size, drawn on a background thread when missing; null until there. */
    private static synchronized boolean pictures(AssetManager assets, int size) {
        if (sUnlit != null && sSize == size) return true;
        final BonfireModel m = sModel;
        if (m == null || sRendering) return sUnlit != null;  // keep showing the old size meanwhile
        sRendering = true;
        new Thread(() -> {
            long t0 = System.nanoTime();
            try {
                // Only allocate the sheet when the secondary display actually draws a bonfire.
                if (sSheet == null) {
                    try (InputStream stream = assets.open("hearth.png")) {
                        sSheet = BitmapFactory.decodeStream(stream);
                        if (sSheet == null) throw new java.io.IOException("invalid hearth sheet");
                    }
                }
                Bitmap u = Bitmap.createBitmap(m.render(size, false), size, size, Bitmap.Config.ARGB_8888);
                Bitmap l = Bitmap.createBitmap(m.render(size, true), size, size, Bitmap.Config.ARGB_8888);
                synchronized (Bonfire3D.class) {
                    sUnlit = u;
                    sLit = l;
                    sSize = size;
                    sState = READY;
                }
                android.util.Log.i(TAG, String.format(Locale.ROOT, "second screen: bonfire drawn at %d px in %.0f ms", size,
                        (System.nanoTime() - t0) / 1e6));
            } catch (Throwable e) {
                sState = FAILED;
                android.util.Log.w(TAG, "second screen: bonfire not drawn (own drawing used): " + e);
            }
            synchronized (Bonfire3D.class) {
                sRendering = false;
            }
            notifyChanged();
        }, "dsr-bonfire-draw").start();
        return sUnlit != null;
    }

    // The 10 x 6 sheet is authored at half the 1240 x 1080 design resolution.
    // The fire origin is (620,675), 135 below the centre of the model picture.
    private static volatile Bitmap sSheet;
    private static final Rect SRC = new Rect();
    private static final RectF DST = new RectF();
    private static final Paint PIC = new Paint(Paint.FILTER_BITMAP_FLAG);
    private static final Paint ADD = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private static final Paint HAZE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RadialGradient LIGHT = new RadialGradient(0, 0, 1,
            new int[]{0xffff5410, 0x67ff3208, 0x00ff2400}, new float[]{0,.35f,1}, Shader.TileMode.CLAMP);
    private static final RadialGradient SMOKE = new RadialGradient(0, 0, 1,
            0xffbbb3aa, 0x00aaa099, Shader.TileMode.CLAMP);
    private static final float[][] SPARKS = new float[78][5];
    static {
        ADD.setBlendMode(BlendMode.PLUS);
        Random r = new Random(7);
        for (float[] s : SPARKS) {
            s[0] = .8f + 1.85f * r.nextFloat();
            s[1] = r.nextFloat();
            s[2] = (float)r.nextGaussian() * 35;
            s[3] = (float)r.nextGaussian() * 83;
            s[4] = 110 + 165 * r.nextFloat();
        }
    }

    private static void puff(Canvas c, float x, float y, float w, float h, float alpha, boolean smoke) {
        if (alpha <= 0) return;
        Paint p = smoke ? HAZE : ADD;
        p.setShader(smoke ? SMOKE : LIGHT);
        p.setAlpha(Math.min(255, Math.round(255 * alpha)));
        c.save();
        c.translate(x, y);
        c.scale(w, h);
        c.drawCircle(0, 0, 1, p);
        c.restore();
        p.setShader(null);
    }

    static void draw(AssetManager assets, Canvas c, RectF box, int pixels, long now, BonfireCycle cycle) {
        if (sState == FAILED || !pictures(assets, Math.max(64, Math.min(1600, pixels)))) return;
        Bitmap u = sUnlit, l = sLit;
        if (u == null || l == null) return;
        float k = cycle.heat(now);
        float flash = cycle.flash(now);
        float light = Math.min(1, k + .6f * flash);
        if (light < 1) {
            PIC.setAlpha(255);
            c.drawBitmap(u, null, box, PIC);
        }
        if (light > 0) {
            PIC.setAlpha(Math.round(light * 255));
            c.drawBitmap(l, null, box, PIC);
        }
        if (!cycle.active(now)) return;
        c.save();
        c.translate(box.centerX(), box.centerY());
        c.scale(box.width() / 760f, box.height() / 760f);
        c.translate(0, 135);
        float t = (now % 3600000) / 1000f;
        float h = (float)Math.pow(k, .62);
        if (k > 0) {
            float flicker = 1 + .09f * (float)Math.sin(t * 14) + .07f * (float)Math.sin(t * 23);
            puff(c, -8, -111*h, 307, 436, .55f*k*flicker, false);
            puff(c, 0, 0, 190, 119, .69f*k*flicker + flash, false);
            puff(c, 0, 0, 124, 74, flash, false);
            int frame = (int)((now % 2000) * 30 / 1000);
            int x = frame % 10 * 192, y = frame / 10 * 336;
            SRC.set(x, y, x + 192, y + 336);
            float width = 192 * (.32f + .68f*h);
            DST.set(-width, -552*(.08f + .92f*h), width, 120*(.32f + .68f*h));
            ADD.setAlpha(Math.round(255 * Math.min(1, 4*k)));
            c.drawBitmap(sSheet, SRC, DST, ADD);
        }
        float since = cycle.sinceIgnition(now);
        for (int i = 0; i < SPARKS.length; i++) {
            float[] s = SPARKS[i];
            boolean burst = i < 53;
            float age = burst ? (since - .18f - .52f*s[1])/s[0] : t/s[0] + s[1];
            if (!burst) age -= (float)Math.floor(age);
            if (age <= 0 || age >= 1) continue;
            float a = (float)Math.sin(Math.PI*age) * (burst ? 1 : cycle.sparkLevel(now, age*s[0]));
            if (a <= 0) continue;
            float x = s[2] + age*s[3] + 14*(float)Math.sin(t*3 + i);
            float y = -age*s[0]*s[4];
            puff(c, x, y, 5, 7, .35f*a, false);
            ADD.setColor(0xffffaa43);
            ADD.setAlpha(Math.round(255*a));
            c.drawOval(x-1, y-1.6f, x+1, y+1.6f, ADD);
        }
        float out = cycle.sinceOut(now);
        if (out > 0) {
            for (int i = 0; i < 16; i++) {
                float age = (out - .65f - i*.074f)/1.72f;  // 0.727 x the first timings, as BonfireCycle.OUT_MS
                if (age <= 0 || age >= 1) continue;
                float x = 33*age + (float)Math.sin(9*age + i*.6)*24;
                puff(c, x, -424*age, 20+68*age, 49+90*age,
                        .078f*(float)Math.sin(Math.PI*age)*cycle.smokeStrength(), true);
            }
        }
        c.restore();
    }
}
