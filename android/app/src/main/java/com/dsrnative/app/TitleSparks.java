package com.dsrnative.app;

import android.graphics.Bitmap;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

import java.util.Random;

/** Short-lived cold strikes in the companion's 1240 x 1080 coordinates. No ignition state. */
final class TitleSparks {
    private static final int LIMIT = 720;
    private final Random random = new Random();
    private final Particle[] particles = new Particle[LIMIT];
    private final Paint light = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final Bitmap halo = sprite(new int[]{0xffff9b3a, 0x7aff5304, 0x24ed3100, 0x00ff3100},
            new float[]{0, .15f, .5f, 1});
    private final Bitmap core = sprite(new int[]{0xfffffde3, 0xffffdb85, 0x80ff8206, 0x00ff3a00},
            new float[]{0, .09f, .23f, 1});
    private int count, replace;
    private float hitX, hitY;
    private long lastHit;

    private static final class Particle {
        long born, last;
        float x, y, vx, vy, gravity, drag, life, size, floor, phase;
        boolean dust, bounced;
    }

    TitleSparks() {
        light.setBlendMode(BlendMode.PLUS);
        stroke.setBlendMode(BlendMode.PLUS);
        stroke.setStrokeCap(Paint.Cap.ROUND);
    }

    private static Bitmap sprite(int[] colors, float[] stops) {
        Bitmap b = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
        Paint p = new Paint();
        p.setShader(new RadialGradient(64, 64, 64, colors, stops, Shader.TileMode.CLAMP));
        new Canvas(b).drawCircle(64, 64, 64, p);
        return b;
    }

    private float range(float min, float max) {
        return min + random.nextFloat() * (max - min);
    }

    boolean strike(float x, float y, long now) {
        float axis = 616 + (620 - y) * .19f;
        if (y >= 218 && y <= 633 && Math.abs(x - axis) < 82) {
            hitX = axis + range(-7, 7);
            hitY = Math.max(266, Math.min(617, y));
        } else {
            // Keep the upper edge at 557, extend the lower edge to 823 for taps below the ash.
            float dx = (x - 617) / 210, dy = (y - 690) / 133;
            if (dx * dx + dy * dy > 1) return false;
            hitX = Math.max(495, Math.min(735, x));
            hitY = Math.max(610, Math.min(731, y));
        }
        lastHit = now;
        float lean = range(-.38f, .38f);
        int burst = 25 + random.nextInt(12);
        for (int i = 0; i < burst; ++i) {
            int index = count < LIMIT ? count++ : replace;
            if (count == LIMIT) replace = (index + 1) % LIMIT;
            Particle p = particles[index];
            if (p == null) particles[index] = p = new Particle();
            p.born = p.last = now;
            p.x = hitX + range(-6, 6);
            p.y = hitY + range(-4, 4);
            p.dust = i % 4 == 0;
            p.bounced = false;
            float angle = range(-1.38f, 1.38f) + lean, depth = range(.65f, 1.12f);
            float speed = depth * (p.dust ? range(80, 285) : range(205, 810));
            p.vx = (float) Math.sin(angle) * speed;
            p.vy = -(float) Math.cos(angle) * speed;
            p.gravity = p.dust ? range(80, 220) : range(770, 1260);
            p.drag = p.dust ? 1.4f : range(.7f, 1.45f);
            p.life = p.dust ? range(.65f, 1.52f) : range(.32f, 1.02f);
            p.size = depth * range(.8f, 2.45f);
            p.floor = Math.max(hitY + 12, range(712, 774));
            p.phase = range(0, 6.28f);
        }
        return true;
    }

    private void glow(Canvas c, Bitmap image, float x, float y, float w, float h, float alpha) {
        bounds.set(x - w, y - h, x + w, y + h);
        light.setAlpha(Math.round(alpha * 255));
        c.drawBitmap(image, null, bounds, light);
    }

    boolean draw(Canvas c, long now) {
        float t = (now - lastHit) * .001f;
        if (t < .48f) {
            float power = (float) Math.exp(-10 * t);
            glow(c, halo, hitX, hitY, 158, 126, power * .64f);
            glow(c, halo, 615, 674, 210, 88, power * .35f);
            glow(c, core, hitX, hitY, 38, 38, power);
            glow(c, core, hitX, hitY, 63, 4, power * .75f);
        }
        for (int i = 0; i < count;) {
            Particle p = particles[i];
            if (advance(c, p, now)) ++i;
            else {
                particles[i] = particles[--count];
                particles[count] = p;
            }
        }
        return count > 0 || t < .48f;
    }

    private boolean advance(Canvas c, Particle p, long now) {
        float age = (now - p.born) * .001f;
        if (age >= p.life) return false;
        float dt = Math.min(.05f, (now - p.last) * .001f);
        p.last = now;
        float decay = (float) Math.exp(-p.drag * dt);
        p.vx *= decay;
        p.vy = p.vy * decay + p.gravity * dt;
        p.x += (p.vx + (p.dust ? 40 * (float) Math.sin(p.phase + age * 9) : 0)) * dt;
        p.y += p.vy * dt;
        if (p.y > p.floor && p.vy > 0) {
            if (p.bounced || p.dust) return false;
            p.bounced = true;
            p.y = p.floor;
            p.vy *= -.31f;
            p.vx *= .61f;
            p.life = Math.min(p.life, age + .25f);
        }
        float f = age / p.life;
        float alpha = (1 - f * f) * (.86f + .14f * (float) Math.sin(p.phase + age * 34));
        float w = p.size * (1 - f * .5f), tail = p.dust ? .005f : .018f * (1 - f * .65f);
        glow(c, halo, p.x, p.y, 8 * w, 8 * w, alpha * .83f);
        stroke.setColor(f < .22f ? 0xffffc052 : f < .56f ? 0xffff8116 : 0xfff34108);
        stroke.setAlpha(Math.round(255 * alpha));
        stroke.setStrokeWidth(w * 1.55f);
        c.drawLine(p.x - p.vx * tail, p.y - p.vy * tail, p.x, p.y, stroke);
        stroke.setColor(f < .38f ? 0xfffff4bd : 0xffffae43);
        stroke.setAlpha(Math.round(255 * alpha));
        c.drawCircle(p.x, p.y, w * .8f, stroke);
        return true;
    }
}
