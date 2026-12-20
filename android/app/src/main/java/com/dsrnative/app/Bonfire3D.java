package com.dsrnative.app;

import android.graphics.Bitmap;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;

import java.io.File;
import java.util.Locale;
import java.util.Random;

/**
 * The second screen's bonfire: the game's own model (BonfireModel, read from the player's game files) drawn once per
 * state into a picture, with flames, glow, an ignition flash and embers drawn over it each frame. The flames are a
 * GPU shader on Android 13 and later (sharp at any size) and a small CPU field, scaled up, before that.
 *
 * Coordinates: the caller gives a square box (in its canvas coordinates) that the picture fills; the flames and the
 * rest are placed with the same camera as the picture (BonfireModel.project).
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
    private static synchronized boolean pictures(int size) {
        if (sUnlit != null && sSize == size) return true;
        final BonfireModel m = sModel;
        if (m == null || sRendering) return sUnlit != null;  // keep showing the old size meanwhile
        sRendering = true;
        new Thread(() -> {
            long t0 = System.nanoTime();
            try {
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

    // ---- per frame ----------------------------------------------------------------------------------------------

    private static final Paint sPic = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private static final Paint sAdd = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint sFlamePaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    static {
        sAdd.setBlendMode(BlendMode.PLUS);
        sFlamePaint.setBlendMode(BlendMode.PLUS);
    }

    /**
     * Draws the bonfire into `box` (square, canvas coordinates; `pixels` = its size on the screen). k: 0 unlit, 1 lit,
     * in between while it lights. t: seconds (flames move with it). Returns false if nothing could be drawn yet.
     */
    static boolean draw(Canvas c, RectF box, int pixels, double t, float k) {
        if (sState == FAILED) return false;
        int size = Math.max(64, Math.min(1600, pixels));
        if (!pictures(size)) return false;
        Bitmap u = sUnlit, l = sLit;
        if (u == null || l == null) return false;
        if (k < 1f) {
            sPic.setAlpha(255);
            c.drawBitmap(u, null, box, sPic);
        }
        if (k > 0f) {
            sPic.setAlpha(Math.round(Math.min(1f, k) * 255));
            c.drawBitmap(l, null, box, sPic);
            sPic.setAlpha(255);
            fire(c, box, pixels, t, k);
        }
        return true;
    }

    // Flames: the same field on the GPU and the CPU. Tongues: x offset, height, width, speed (metres; fixed set).
    private static final float[][] TONGUES = new float[9][];

    static {
        Random r = new Random(3);
        for (int i = 0; i < TONGUES.length; i++)
            TONGUES[i] = new float[] {-0.09f + 0.18f * r.nextFloat(), 0.24f + 0.26f * r.nextFloat(),
                    0.035f + 0.035f * r.nextFloat(), 0.8f + 0.6f * r.nextFloat()};
    }

    // Embers: start phase, speed, x offset.
    private static final float[][] EMBERS = new float[52][];

    static {
        Random r = new Random(11);
        for (int i = 0; i < EMBERS.length; i++)
            EMBERS[i] = new float[] {r.nextFloat(), 0.15f + 0.15f * r.nextFloat(), -0.2f + 0.4f * r.nextFloat()};
    }

    // The flame field's extent around its base, metres: left, right, below, above.
    private static final float FL = -0.35f, FR = 0.45f, FB = -0.05f, FT = 0.65f;

    private static boolean sGpuBroken;

    private static void fire(Canvas c, RectF box, int pixels, double t, float k) {
        double[] p = BonfireModel.project(BonfireModel.FLAME_BASE, 1000);
        float s = box.width() / 1000f;
        float bx = box.left + (float) p[0] * s, by = box.top + (float) p[1] * s, sc = (float) p[2] * s;  // px per metre
        float flash = (float) Math.exp(-Math.pow((k - 0.18) / 0.09, 2));
        if (k >= 1f) flash = 0f;

        // Warm glow (flickers), and the ignition flash: tight and bright, with a soft halo.
        float glow = (0.20f + 0.02f * (float) Math.sin(t * 11)) * k;
        blob(c, bx, by - 0.12f * sc, 0.42f * sc, 0.38f * sc, glow, 1f, 0.42f, 0.12f);
        if (flash > 0.01f) {
            blob(c, bx, by - 0.04f * sc, 0.17f * sc, 0.13f * sc, flash * 1.1f, 1f, 0.42f, 0.12f);
            blob(c, bx, by - 0.10f * sc, 0.50f * sc, 0.40f * sc, flash * 0.25f, 1f, 0.42f, 0.12f);
        }

        // Flames.
        float grow = (float) Math.pow(Math.min(1f, Math.max(0f, (k - 0.12f) / 0.88f)), 0.7) + 1e-3f;
        if (grow > 0.01f) {
            RectF r = new RectF(bx + FL * sc, by - FT * sc, bx + FR * sc, by - FB * sc);
            boolean done = false;
            if (Build.VERSION.SDK_INT >= 33 && c.isHardwareAccelerated() && !sGpuBroken) {
                try {
                    Gpu.flames(c, r, bx, by, sc, (float) t, grow);
                    done = true;
                } catch (Throwable e) {
                    sGpuBroken = true;
                    android.util.Log.w(TAG, "second screen: flame shader not usable (CPU flames used): " + e);
                }
            }
            if (!done) Cpu.flames(c, r, bx, by, sc, (float) t, grow, Math.max(1f, pixels / box.width()));
        }

        // Embers: a steady stream once lit, a burst with the flash.
        int count = k >= 1f ? 22 : Math.min(EMBERS.length, Math.round(22 * k) + Math.round(30 * flash));
        float er = Math.max(1.2f, sc * 0.006f);
        for (int i = 0; i < count; i++) {
            float[] e = EMBERS[i];
            float ph = (float) ((e[0] + t * e[1]) % 1.0);
            float ex = bx + sc * (e[2] + 0.06f * (float) Math.sin(ph * 9 + i)), ey = by - sc * (0.1f + ph);
            float a = (1 - ph) * 0.9f;
            sAdd.setShader(null);
            sAdd.setColor(argb(a * 0.35f, 1f, 0.6f, 0.2f));
            c.drawCircle(ex, ey, er * 2.2f, sAdd);
            sAdd.setColor(argb(a, 1f, 0.6f, 0.2f));
            c.drawCircle(ex, ey, er, sAdd);
        }
    }

    /** An added gaussian-like blob, radii rx / ry (its 1/e size), strength a, colour r g b. */
    private static void blob(Canvas c, float x, float y, float rx, float ry, float a, float r, float g, float b) {
        if (a <= 0.003f || rx <= 0 || ry <= 0) return;
        int[] cols = new int[5];
        float[] g5 = {1f, 0.78f, 0.37f, 0.105f, 0f};  // exp(-d^2) at d = 0, 0.5, 1, 1.5, 2
        for (int i = 0; i < 5; i++) cols[i] = rgb(a * g5[i] * r, a * g5[i] * g, a * g5[i] * b);
        c.save();
        c.translate(x, y);
        c.scale(1f, ry / rx);
        sAdd.setShader(new RadialGradient(0, 0, 2 * rx, cols, new float[] {0f, 0.25f, 0.5f, 0.75f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(0, 0, 2 * rx, sAdd);
        sAdd.setShader(null);
        c.restore();
    }

    private static int rgb(float r, float g, float b) {
        return 0xFF000000 | c8(r) << 16 | c8(g) << 8 | c8(b);
    }

    /** Colour scaled by a (added colour: alpha stays full). */
    private static int argb(float a, float r, float g, float b) {
        return rgb(a * r, a * g, a * b);
    }

    private static int c8(float v) {
        return Math.max(0, Math.min(255, Math.round(v * 255)));
    }

    // ---- flames on the GPU (Android 13+) ------------------------------------------------------------------------

    private static final class Gpu {
        private static android.graphics.RuntimeShader sShader;
        private static final Paint sPaint = new Paint();

        static void flames(Canvas c, RectF r, float bx, float by, float sc, float t, float grow) {
            if (sShader == null) {
                sShader = new android.graphics.RuntimeShader(source());
                sPaint.setShader(sShader);
                sPaint.setBlendMode(BlendMode.PLUS);
            }
            sShader.setFloatUniform("base", bx, by);
            sShader.setFloatUniform("sc", sc);
            sShader.setFloatUniform("t", t % 600f);  // keeps the sines precise on the GPU
            sShader.setFloatUniform("grow", grow);
            c.drawRect(r, sPaint);
        }

        private static String source() {
            StringBuilder s = new StringBuilder();
            s.append("uniform float2 base; uniform float sc; uniform float t; uniform float grow;\n");
            s.append("float nz(float x, float y, float tt, float seed) {\n"
                    + "  float v = 0.0; float a = 1.0;\n"
                    + "  for (int o = 0; o < 4; o++) { float fo = float(o); float f = exp2(fo);\n"
                    + "    v += a * sin(x * (1.7 + fo * 1.3) * f + seed * 3.1 + tt * (2.3 + fo))"
                    + " * sin(y * (1.3 + fo * 0.9) * f - tt * (3.7 + fo * 1.7) + seed);\n"
                    + "    a *= 0.5; }\n"
                    + "  return v; }\n");
            s.append("float tongue(float u, float v, float ox, float hgt, float wid, float sp, float kk) {\n"
                    + "  hgt *= grow; wid *= 0.5 + 0.5 * grow;\n"
                    + "  float vv = v / hgt;\n"
                    + "  if (vv <= 0.0 || vv >= 1.0) return 0.0;\n"
                    + "  float sway = 0.05 * nz(vv * 2.0, kk, t * sp, kk) * vv;\n"
                    + "  float du = (u - ox * (1.0 - vv * 0.6) - sway - 0.10 * vv * hgt) / (wid * pow(1.0 - vv, 0.8) + 0.0001);\n"
                    + "  float shape = clamp(1.0 - du * du, 0.0, 1.0) * clamp(vv * 6.0, 0.0, 1.0) * (1.0 - vv);\n"
                    + "  if (shape <= 0.0) return 0.0;\n"
                    + "  float turb = 0.55 + 0.3 * nz(u * 14.0, v * 11.0 - t * 5.0 * sp, t, kk + 10.0)"
                    + " + 0.15 * nz(u * 31.0, v * 26.0 - t * 9.0 * sp, t, kk + 20.0);\n"
                    + "  return pow(shape, 1.6) * turb * 0.85; }\n");
            s.append("float3 ramp(float h) {\n"
                    + "  if (h < 0.2) return mix(float3(0.0), float3(0.35, 0.05, 0.01), h / 0.2);\n"
                    + "  if (h < 0.38) return mix(float3(0.35, 0.05, 0.01), float3(0.85, 0.25, 0.03), (h - 0.2) / 0.18);\n"
                    + "  if (h < 0.58) return mix(float3(0.85, 0.25, 0.03), float3(1.0, 0.55, 0.12), (h - 0.38) / 0.2);\n"
                    + "  if (h < 0.85) return mix(float3(1.0, 0.55, 0.12), float3(1.0, 0.85, 0.35), (h - 0.58) / 0.27);\n"
                    + "  return mix(float3(1.0, 0.85, 0.35), float3(1.0, 0.97, 0.75), clamp((h - 0.85) / 0.35, 0.0, 1.0)); }\n");
            s.append("half4 main(float2 p) {\n"
                    + "  float u = (p.x - base.x) / sc; float v = (base.y - p.y) / sc;\n"
                    + "  float heat = 0.0;\n");
            for (int i = 0; i < TONGUES.length; i++) {
                float[] g = TONGUES[i];
                s.append(String.format(Locale.ROOT, "  heat += tongue(u, v, %.5f, %.5f, %.5f, %.5f, %d.0);\n", g[0], g[1], g[2], g[3], i));
            }
            s.append("  heat = clamp(heat, 0.0, 1.6);\n"
                    + "  float3 c = pow(ramp(heat), float3(1.0 / 1.1));\n"
                    + "  return half4(half3(c), 1.0); }\n");
            return s.toString();
        }
    }

    // ---- flames on the CPU (before Android 13, or a software canvas) --------------------------------------------

    private static final class Cpu {
        private static Bitmap sField;
        private static int[] sPx;

        static void flames(Canvas c, RectF r, float bx, float by, float sc, float t, float grow, float pxPerUnit) {
            // One cell per 3 screen pixels, filtered when scaled up.
            int w = Math.max(16, Math.min(220, Math.round(r.width() * pxPerUnit / 3f)));
            int h = Math.max(16, Math.min(220, Math.round(r.height() * pxPerUnit / 3f)));
            if (sField == null || sField.getWidth() != w || sField.getHeight() != h) {
                sField = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                sPx = new int[w * h];
            }
            for (int y = 0; y < h; y++) {
                float v = FT - (FT - FB) * (y + 0.5f) / h;
                for (int x = 0; x < w; x++) {
                    float u = FL + (FR - FL) * (x + 0.5f) / w;
                    float heat = 0;
                    for (int i = 0; i < TONGUES.length; i++) heat += tongue(u, v, TONGUES[i], i, t, grow);
                    sPx[y * w + x] = ramp(Math.min(heat, 1.6f));
                }
            }
            sField.setPixels(sPx, 0, w, 0, 0, w, h);
            c.drawBitmap(sField, null, r, sFlamePaint);
        }

        private static float nz(float x, float y, float tt, float seed) {
            float v = 0, a = 1;
            for (int o = 0; o < 4; o++) {
                float f = 1 << o;
                v += a * (float) Math.sin(x * (1.7f + o * 1.3f) * f + seed * 3.1f + tt * (2.3f + o))
                        * (float) Math.sin(y * (1.3f + o * 0.9f) * f - tt * (3.7f + o * 1.7f) + seed);
                a *= 0.5f;
            }
            return v;
        }

        private static float tongue(float u, float v, float[] g, int kk, float t, float grow) {
            float hgt = g[1] * grow, wid = g[2] * (0.5f + 0.5f * grow), sp = g[3];
            float vv = v / hgt;
            if (vv <= 0 || vv >= 1) return 0;
            float sway = 0.05f * nz(vv * 2, kk, t * sp, kk) * vv;
            float du = (u - g[0] * (1 - vv * 0.6f) - sway - 0.10f * vv * hgt) / (wid * (float) Math.pow(1 - vv, 0.8) + 1e-4f);
            float shape = Math.max(0, 1 - du * du) * Math.min(1, vv * 6) * (1 - vv);
            if (shape <= 0) return 0;
            float turb = 0.55f + 0.3f * nz(u * 14, v * 11 - t * 5 * sp, t, kk + 10) + 0.15f * nz(u * 31, v * 26 - t * 9 * sp, t, kk + 20);
            return (float) Math.pow(shape, 1.6) * turb * 0.85f;
        }

        private static final float[] RX = {0, 0.2f, 0.38f, 0.58f, 0.85f, 1.2f};
        private static final float[][] RC = {{0, 0, 0}, {0.35f, 0.05f, 0.01f}, {0.85f, 0.25f, 0.03f}, {1, 0.55f, 0.12f},
                {1, 0.85f, 0.35f}, {1, 0.97f, 0.75f}};

        private static int ramp(float h) {
            int i = 0;
            while (i < RX.length - 2 && h >= RX[i + 1]) i++;
            float f = Math.max(0, Math.min(1, (h - RX[i]) / (RX[i + 1] - RX[i])));
            float r = RC[i][0] + (RC[i + 1][0] - RC[i][0]) * f, g = RC[i][1] + (RC[i + 1][1] - RC[i][1]) * f,
                    b = RC[i][2] + (RC[i + 1][2] - RC[i][2]) * f;
            return 0xFF000000 | g8(r) << 16 | g8(g) << 8 | g8(b);
        }

        private static int g8(float v) {
            return Math.max(0, Math.min(255, Math.round((float) Math.pow(v, 1 / 1.1) * 255)));
        }
    }
}
