package com.dsrnative.app;

/** Per-display clock. Reversals start at the current brightness, including a quick reload. */
// Lighting takes 1.68 s; going out takes OUT_MS, with its smoke (Bonfire3D) scaled to match.
final class BonfireCycle {
    static final float OUT_MS = 2000f;
    static final long ACTIVE_AFTER_OUT_MS = 3540;  // the last smoke has faded
    private boolean burning;
    private long changed;
    private float initial;

    private static float smooth(float x) {
        x = Math.min(1, Math.max(0, x));
        return x*x*(3 - 2*x);
    }

    void transition(long now, boolean light, boolean fromGame) {
        initial = fromGame ? 1 : heat(now);
        changed = now;
        burning = light;
    }

    float heat(long now) {
        if (burning) return initial + (1 - initial)*smooth((now - changed)/1680f);
        return initial*(1 - smooth((now - changed)/OUT_MS));
    }

    boolean active(long now) {
        return burning || (initial > 0 && now - changed < ACTIVE_AFTER_OUT_MS);
    }

    float sinceOut(long now) {
        return burning ? -1 : (now - changed)/1000f;
    }

    float sinceIgnition(long now) {
        return burning && initial < .1f ? (now - changed)/1000f : -1;
    }

    float flash(long now) {
        float x = (sinceIgnition(now) - .5f)/.19f;
        return x < -2.6f || x > 3 ? 0 : (float)Math.exp(-x*x);
    }

    float smokeStrength() { return initial; }

    float sparkLevel(long now, float age) {
        long birth = now - (long)(age*1000);
        return birth < changed ? initial : heat(birth);
    }
}
