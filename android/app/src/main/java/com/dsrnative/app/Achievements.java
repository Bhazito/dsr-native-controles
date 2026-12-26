package com.dsrnative.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/**
 * Achievements (trophies). The game still has the PC version's achievement code and asks for each one when it is
 * earned (native code hooks that request and calls {@link GameActivity#onAchievement}). Here the unlocked list is
 * kept (achievements.txt in the app folder, shared by every save, like a platform account's), the notification is
 * shown at the top left, and the settings menu's Trophies tab reads the list.
 *
 * Icons: the app ships the 82 achievement images as assets (achievement_icons/). Images the player puts in the
 * app folder's achievement_icons folder (names like enkindle.jpg and enkindle_locked.jpg) take precedence.
 * Without either, a drawn cup stands in.
 */
final class Achievements {
    private Achievements() {}

    static final int COUNT = 41;
    /** Index 0: unlocked by the app once every other one is. */
    static final int ALL_DONE = 0;

    /** By the game's request index. */
    static final String[] NAMES = {
        "The Dark Soul", "To Link the Fire", "Dark Lord", "Knight's Honor", "Wisdom of a Sage",
        "Bond of a Pyromancer", "Prayer of a Maiden", "Covenant: Way of White", "Covenant: Princess's Guard",
        "Covenant: Blade of the Darkmoon", "Covenant: Warrior of Sunlight", "Covenant: Forest Hunter",
        "Covenant: Darkwraith", "Covenant: Path of the Dragon", "Covenant: Gravelord Servant",
        "Covenant: Chaos Servant", "Strongest Weapon", "Crystal Weapon", "Lightning Weapon", "Raw Weapon",
        "Magic Weapon", "Enchanted Weapon", "Divine Weapon", "Occult Weapon", "Fire Weapon", "Chaos Weapon",
        "Enkindle", "Estus Flask", "Reach Lordran", "Ring the Bell (Undead Church)",
        "Ring the Bell (Quelaag's Domain)", "Rite of Kindling", "Art of Abysswalking", "Reach Anor Londo",
        "Lordvessel", "Defeat Gravelord Nito", "Defeat Bed of Chaos", "Defeat the Four Kings",
        "Defeat Seath the Scaleless", "Defeat the Dark Sun Gwyndolin", "Defeat Crossbreed Priscilla",
    };

    static final String[] DESCRIPTIONS = {
        "All achievements completed. Congratulations!",
        "Reach \"To Link the Fire\" ending.",
        "Reach \"The Dark Lord\" ending.",
        "Acquire all rare weapons.",
        "Acquire all sorceries.",
        "Acquire all pyromancies.",
        "Acquire all miracles.",
        "Discover Way of White covenant.",
        "Discover Princess's Guard covenant.",
        "Discover Blade of the Darkmoon covenant.",
        "Discover Warrior of Sunlight covenant.",
        "Discover Forest Hunter covenant.",
        "Discover Darkwraith covenant.",
        "Discover Path of the Dragon covenant.",
        "Discover Gravelord Servant covenant.",
        "Discover Chaos Servant covenant.",
        "Acquire best weapon through standard reinforcement.",
        "Acquire best weapon through crystal reinforcement.",
        "Acquire best weapon through lightning reinforcement.",
        "Acquire best weapon through raw reinforcement.",
        "Acquire best weapon through magic reinforcement.",
        "Acquire best weapon through enchanted reinforcement.",
        "Acquire best weapon through divine reinforcement.",
        "Acquire best weapon through occult reinforcement.",
        "Acquire best weapon through fire reinforcement.",
        "Acquire best weapon through chaos reinforcement.",
        "Light bonfire flame.",
        "Acquire Estus Flask.",
        "Arrive in Lordran.",
        "Ring Bell of Awakening at Undead Church.",
        "Ring Bell of Awakening in Quelaag's domain.",
        "Acquire the Rite of Kindling.",
        "Acquire the Art of Abysswalking.",
        "Arrive in Anor Londo.",
        "Acquire the Lordvessel.",
        "Defeat the Soul Lord Gravelord Nito.",
        "Defeat the Soul Lord Bed of Chaos.",
        "Defeat the Four Kings, inheritors of souls.",
        "Defeat Seath the Scaleless, inheritors of souls.",
        "Defeat Dark Sun Gwyndolin, the Darkmoon God.",
        "Defeat Crossbreed Priscilla, the Lifehunter.",
    };

    /** An achievement's name in the menu language (issue #158; English for logs is NAMES). */
    static String name(int i) {
        int l = Strings.language();
        String[] row = l >= 0 && l < AchievementText.NAMES.length ? AchievementText.NAMES[l] : null;
        return row != null && i < row.length ? row[i] : NAMES[i];
    }

    /** An achievement's description in the menu language. */
    static String description(int i) {
        int l = Strings.language();
        String[] row = l >= 0 && l < AchievementText.DESCRIPTIONS.length ? AchievementText.DESCRIPTIONS[l] : null;
        return row != null && i < row.length ? row[i] : DESCRIPTIONS[i];
    }

    /** Icon file names (without _locked and the extension). */
    static final String[] ICONS = {
        "the_dark_soul", "to_link_the_fire", "dark_lord", "knights_honor", "wisdom_of_a_sage",
        "bond_of_a_pyromancer", "prayer_of_a_maiden", "covenant_way_of_white", "covenant_princesss_guard",
        "covenant_blade_of_the_darkmoon", "covenant_warrior_of_sunlight", "covenant_forest_hunter",
        "covenant_darkwraith", "covenant_path_of_the_dragon", "covenant_gravelord_servant",
        "covenant_chaos_servant", "strongest_weapon", "crystal_weapon", "lightning_weapon", "raw_weapon",
        "magic_weapon", "enchanted_weapon", "divine_weapon", "occult_weapon", "fire_weapon", "chaos_weapon",
        "enkindle", "estus_flask", "reach_lordran", "ring_the_bell_undead_church",
        "ring_the_bell_quelaags_domain", "rite_of_kindling", "art_of_abysswalking", "reach_anor_londo",
        "lordvessel", "defeat_gravelord_nito", "defeat_bed_of_chaos", "defeat_the_four_kings",
        "defeat_seath_the_scaleless", "defeat_the_dark_sun_gwyndolin", "defeat_crossbreed_priscilla",
    };

    /** The order of the Trophies tab: roughly the order they come in a playthrough, the completion one last. */
    static final int[] DISPLAY_ORDER = {
        26, 27, 28, 29, 7, 30, 33, 34, 31, 15, 32, 38, 35, 37, 36, 8, 11, 40, 39, 1, 14, 13, 16, 9, 10, 2, 12, 18,
        19, 22, 21, 17, 25, 4, 23, 24, 5, 20, 6, 3, 0,
    };

    private static final String TAG = "DSRNative";
    private static File sDir;                       // the app folder
    private static android.content.res.AssetManager sAssets;
    private static final String ICON_ASSET_DIR = "achievement_icons";
    private static java.util.Set<String> sAssetNames;
    private static final long[] sUnlockedAt = new long[COUNT];  // seconds since 1970; 0: locked
    private static boolean sLoaded;

    /** Called at start with the app folder (where settings.txt is) and the app's assets (the built-in icons). */
    static synchronized void setDir(File appDir, android.content.res.AssetManager assets) {
        if (assets != sAssets) {
            sAssets = assets;
            sAssetNames = null;
            sIcons.clear();
        }
        if (appDir == null || appDir.equals(sDir)) return;
        sDir = appDir;
        sLoaded = false;
        load();
    }

    static File iconsDir() {
        return sDir == null ? null : new File(sDir, "achievement_icons");
    }

    private static File listFile() {
        return sDir == null ? null : new File(sDir, "achievements.txt");
    }

    private static synchronized void load() {
        if (sLoaded) return;
        sLoaded = true;
        java.util.Arrays.fill(sUnlockedAt, 0);
        File f = listFile();
        if (f == null || !f.isFile()) return;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] p = line.split("\\s+");
                try {
                    int i = Integer.parseInt(p[0]);
                    long t = p.length > 1 ? Long.parseLong(p[1]) : 1;
                    if (i >= 0 && i < COUNT) sUnlockedAt[i] = Math.max(t, 1);
                } catch (NumberFormatException ignored) {
                }
            }
        } catch (Exception e) {
            android.util.Log.w(TAG, "achievements: cannot read " + f, e);
        }
    }

    private static synchronized void save() {
        File f = listFile();
        if (f == null) return;
        StringBuilder b = new StringBuilder("# DSR Native achievements: index, unlocked at (seconds since 1970)\n");
        for (int i = 0; i < COUNT; i++)
            if (sUnlockedAt[i] != 0) b.append(i).append(' ').append(sUnlockedAt[i]).append("   # ").append(NAMES[i])
                    .append('\n');
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(b.toString().getBytes(StandardCharsets.UTF_8));
            o.getFD().sync();
        } catch (Exception e) {
            android.util.Log.w(TAG, "achievements: cannot write " + tmp, e);
            return;
        }
        if (!tmp.renameTo(f)) android.util.Log.w(TAG, "achievements: cannot replace " + f);
    }

    static synchronized boolean unlocked(int i) {
        load();
        return i >= 0 && i < COUNT && sUnlockedAt[i] != 0;
    }

    static synchronized long unlockedAt(int i) {
        load();
        return i >= 0 && i < COUNT ? sUnlockedAt[i] : 0;
    }

    static synchronized int unlockedCount() {
        load();
        int n = 0;
        for (long t : sUnlockedAt) if (t != 0) n++;
        return n;
    }

    /**
     * The game asked for achievement `index`. Returns 1 when it is unlocked now (its notification is shown), 0 when
     * it already was, -1 for an index outside 0..40.
     */
    /** The Trophies tab's Enable Trophies switch (on by default). Off: nothing unlocks, no notifications. */
    static boolean enabled() {
        return !"0".equals(SettingsMenu.readSettings().get("trophies_on"));
    }

    static int request(Activity activity, int index) {
        if (index < 0 || index >= COUNT) return -1;
        if (!enabled()) return -2;
        boolean fresh;
        synchronized (Achievements.class) {
            load();
            fresh = sUnlockedAt[index] == 0;
            if (fresh) {
                sUnlockedAt[index] = System.currentTimeMillis() / 1000;
                save();
            }
        }
        if (fresh) {
            android.util.Log.i(TAG, "achievement unlocked: " + NAMES[index]);
            show(activity, index, null);
        }
        checkCompletion(activity);
        return fresh ? 1 : 0;
    }

    /** Testing: every achievement unlocked now (no notifications). */
    static void unlockAll() {
        synchronized (Achievements.class) {
            load();
            long now = System.currentTimeMillis() / 1000;
            for (int i = 0; i < COUNT; i++) if (sUnlockedAt[i] == 0) sUnlockedAt[i] = now;
            save();
        }
        android.util.Log.i(TAG, "achievements: all unlocked (testing)");
    }

    /** Testing: every achievement locked again. */
    static void resetAll() {
        synchronized (Achievements.class) {
            load();
            java.util.Arrays.fill(sUnlockedAt, 0);
            save();
        }
        android.util.Log.i(TAG, "achievements: all reset (testing)");
    }

    /**
     * The completion one (The Dark Soul): unlocked, with its notification, once every other one is. Checked after
     * each request (also one for an achievement already unlocked) and at start, so a list that has all the others
     * without it (an older list, a write cut short) gets it too.
     */
    static void checkCompletion(Activity activity) {
        if (!enabled()) return;
        synchronized (Achievements.class) {
            load();
            if (sUnlockedAt[ALL_DONE] != 0) return;
            for (int i = 0; i < COUNT; i++)
                if (i != ALL_DONE && sUnlockedAt[i] == 0) return;
            sUnlockedAt[ALL_DONE] = System.currentTimeMillis() / 1000;
            save();
        }
        android.util.Log.i(TAG, "achievement unlocked: " + NAMES[ALL_DONE] + " (all the others are)");
        if (activity != null) show(activity, ALL_DONE, null);
    }

    // ---- icons ------------------------------------------------------------------------------------------------------

    private static final Map<String, Bitmap> sIcons = new HashMap<>();
    private static final String[] IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".webp"};

    /** The icon from achievement_icons (custom first, then the built-in asset), or null when neither has it. */
    static synchronized Bitmap icon(int i, boolean locked) {
        if (i < 0 || i >= COUNT) return null;
        String base = ICONS[i] + (locked ? "_locked" : "");
        if (sIcons.containsKey(base)) return sIcons.get(base);
        Bitmap b = null;
        File dir = iconsDir();
        if (dir != null) {
            for (String ext : IMAGE_EXTS) {
                File f = new File(dir, base + ext);
                if (f.isFile()) {
                    b = BitmapFactory.decodeFile(f.getPath());
                    if (b != null) break;
                }
            }
        }
        if (b == null) {
            java.util.Set<String> assets = assetIconNames();
            for (String ext : IMAGE_EXTS) {
                if (!assets.contains(base + ext)) continue;
                String path = ICON_ASSET_DIR + "/" + base + ext;
                try (java.io.InputStream in = sAssets.open(path)) {
                    b = BitmapFactory.decodeStream(in);
                } catch (java.io.IOException e) {
                    android.util.Log.w(TAG, "achievements: cannot read " + path, e);
                }
                if (b != null) break;
            }
        }
        sIcons.put(base, b);
        return b;
    }

    private static java.util.Set<String> assetIconNames() {
        if (sAssets == null) return java.util.Collections.emptySet();
        if (sAssetNames == null) {
            java.util.Set<String> names = new java.util.HashSet<>();
            try {
                String[] list = sAssets.list(ICON_ASSET_DIR);
                if (list != null) for (String n : list) names.add(n);
            } catch (java.io.IOException e) {
                android.util.Log.w(TAG, "achievements: cannot list " + ICON_ASSET_DIR, e);
            }
            sAssetNames = names;
        }
        return sAssetNames;
    }

    static synchronized void forgetIcons() {
        sIcons.clear();
    }

    /** An ImageView with the achievement's icon, or the drawn cup when its file is missing. */
    static View iconView(Activity a, int i, boolean locked, int sizePx) {
        ImageView v = new ImageView(a);
        // Slightly rounded corners.
        final float radius = Math.max(2f, sizePx * 0.08f);
        v.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        v.setClipToOutline(true);
        Bitmap b = icon(i, locked);
        if (b != null) {
            v.setImageBitmap(b);
            v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        } else {
            v.setImageDrawable(new CupTile(tier(i), locked));
        }
        v.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        return v;
    }

    /** Trophy tiers. */
    static final int BRONZE = 0, SILVER = 1, GOLD = 2, PLATINUM = 3;

    /**
     * Platinum: the completion one; gold: the endings; silver: the bosses, the Lordvessel and the "acquire all" ones
     * (rare weapons, sorceries, pyromancies, miracles); bronze: the rest.
     */
    static int tier(int i) {
        if (i == ALL_DONE) return PLATINUM;
        if (i == 1 || i == 2) return GOLD;
        if ((i >= 35 && i <= 40) || i == 34 || (i >= 3 && i <= 6)) return SILVER;
        return BRONZE;
    }

    /** DISPLAY_ORDER grouped by tier: bronze first, then silver, gold, platinum. */
    static int[] byTier() {
        int[] out = new int[COUNT];
        int n = 0;
        for (int t = BRONZE; t <= PLATINUM; t++)
            for (int i : DISPLAY_ORDER)
                if (tier(i) == t) out[n++] = i;
        return out;
    }

    /** How many achievements a tier has, and how many of them are unlocked: {unlocked, all}. */
    static int[] tierCount(int t) {
        int got = 0, all = 0;
        for (int i = 0; i < COUNT; i++)
            if (tier(i) == t) {
                all++;
                if (unlocked(i)) got++;
            }
        return new int[] {got, all};
    }

    /** Light (top) and dark (bottom) colour of each tier's cup; platinum's are the gem's. */
    private static final int[][] TIER_COLORS = {
        {0xFFE8A97F, 0xFF96562F},  // bronze
        {0xFFF0F3F6, 0xFF8A939C},  // silver
        {0xFFF6DA8E, 0xFFB5862A},  // gold
        {0xFFD8F2FF, 0xFF2A86CC},  // platinum (the gem)
    };
    private static final int[] PLATINUM_STAND = {0xFFF0F3F6, 0xFF7E8790};
    private static final int[] LOCKED_COLORS = {0xFF8A8A8A, 0xFF4E4E4E};

    /** A tier's trophy (drawn): a cup, or for platinum a cut gem on the cup's stand. `locked`: grey. */
    static final class Cup extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final int mTier;
        private final boolean mLocked;

        Cup(int tier, boolean locked) {
            mTier = tier;
            mLocked = locked;
            mPaint.setStyle(Paint.Style.FILL);
        }

        private void shade(int[] c, float top, float bottom) {
            mPaint.setShader(new android.graphics.LinearGradient(0, top, 0, bottom, c[0], c[1],
                    android.graphics.Shader.TileMode.CLAMP));
        }

        @Override
        public void draw(Canvas c) {
            float w = getBounds().width(), h = getBounds().height();
            float s = Math.min(w, h), ox = getBounds().left + (w - s) / 2, oy = getBounds().top + (h - s) / 2;
            int[] cup = mLocked ? LOCKED_COLORS : TIER_COLORS[mTier == PLATINUM ? SILVER : mTier];
            if (mTier == PLATINUM) {
                drawPlatinum(c, ox, oy, s);
                return;
            }
            // The stand: stem and foot.
            mPath.reset();
            mPath.moveTo(ox + s * 0.44f, oy + s * 0.56f);
            mPath.lineTo(ox + s * 0.56f, oy + s * 0.56f);
            mPath.lineTo(ox + s * 0.56f, oy + s * 0.74f);
            mPath.lineTo(ox + s * 0.70f, oy + s * 0.80f);
            mPath.lineTo(ox + s * 0.70f, oy + s * 0.92f);
            mPath.lineTo(ox + s * 0.30f, oy + s * 0.92f);
            mPath.lineTo(ox + s * 0.30f, oy + s * 0.80f);
            mPath.lineTo(ox + s * 0.44f, oy + s * 0.74f);
            mPath.close();
            shade(cup, oy + s * 0.56f, oy + s * 0.92f);
            c.drawPath(mPath, mPaint);
            // Bowl: a wide top narrowing to the stem.
            mPath.reset();
            mPath.moveTo(ox + s * 0.22f, oy + s * 0.08f);
            mPath.lineTo(ox + s * 0.78f, oy + s * 0.08f);
            mPath.quadTo(ox + s * 0.78f, oy + s * 0.52f, ox + s * 0.56f, oy + s * 0.60f);
            mPath.lineTo(ox + s * 0.44f, oy + s * 0.60f);
            mPath.quadTo(ox + s * 0.22f, oy + s * 0.52f, ox + s * 0.22f, oy + s * 0.08f);
            mPath.close();
            shade(cup, oy + s * 0.08f, oy + s * 0.60f);
            c.drawPath(mPath, mPaint);
            // Handles.
            Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(s * 0.07f);
            ring.setColor(cup[0]);
            c.drawArc(new RectF(ox + s * 0.06f, oy + s * 0.14f, ox + s * 0.30f, oy + s * 0.40f), 90, 180, false, ring);
            c.drawArc(new RectF(ox + s * 0.70f, oy + s * 0.14f, ox + s * 0.94f, oy + s * 0.40f), 270, 180, false, ring);
        }

        private void poly(Canvas c, float ox, float oy, float s, float... xy) {
            mPath.reset();
            mPath.moveTo(ox + s * xy[0], oy + s * xy[1]);
            for (int k = 2; k < xy.length; k += 2) mPath.lineTo(ox + s * xy[k], oy + s * xy[k + 1]);
            mPath.close();
            c.drawPath(mPath, mPaint);
        }

        private void flat(int argb) {
            mPaint.setShader(null);
            mPaint.setColor(argb);
        }

        /** Platinum: a brilliant-cut gem, its point in a setting, on a stem and two steps. */
        private void drawPlatinum(Canvas c, float ox, float oy, float s) {
            // Drawn 18% larger about its middle: as tall as the cups (top to foot), which reach further out.
            c.save();
            c.scale(1.18f, 1.18f, ox + s * 0.5f, oy + s * 0.51f);
            drawPlatinumShape(c, ox, oy, s);
            c.restore();
        }

        private void drawPlatinumShape(Canvas c, float ox, float oy, float s) {
            int[] metal = mLocked ? LOCKED_COLORS : PLATINUM_STAND;
            int[] gem = mLocked ? LOCKED_COLORS : TIER_COLORS[PLATINUM];
            shade(metal, oy + s * 0.56f, oy + s * 0.72f);
            poly(c, ox, oy, s, 0.455f, 0.56f, 0.545f, 0.56f, 0.535f, 0.72f, 0.465f, 0.72f);
            shade(metal, oy + s * 0.72f, oy + s * 0.78f);
            poly(c, ox, oy, s, 0.38f, 0.72f, 0.62f, 0.72f, 0.65f, 0.78f, 0.35f, 0.78f);
            shade(metal, oy + s * 0.79f, oy + s * 0.86f);
            poly(c, ox, oy, s, 0.29f, 0.79f, 0.71f, 0.79f, 0.74f, 0.86f, 0.26f, 0.86f);
            shade(metal, oy + s * 0.50f, oy + s * 0.58f);
            poly(c, ox, oy, s, 0.40f, 0.50f, 0.60f, 0.50f, 0.55f, 0.58f, 0.45f, 0.58f);
            // The gem: crown on top, pavilion down to its point.
            shade(gem, oy + s * 0.16f, oy + s * 0.56f);
            poly(c, ox, oy, s, 0.40f, 0.16f, 0.60f, 0.16f, 0.75f, 0.30f, 0.50f, 0.56f, 0.25f, 0.30f);
            // Facets, shading over the gem.
            flat(0xD7E8F9FF);  // the table
            poly(c, ox, oy, s, 0.40f, 0.16f, 0.60f, 0.16f, 0.56f, 0.24f, 0.44f, 0.24f);
            flat(0x46FFFFFF);
            poly(c, ox, oy, s, 0.40f, 0.16f, 0.44f, 0.24f, 0.34f, 0.30f, 0.25f, 0.30f);
            flat(0x28002850);
            poly(c, ox, oy, s, 0.60f, 0.16f, 0.75f, 0.30f, 0.66f, 0.30f, 0.56f, 0.24f);
            flat(0x6EFFFFFF);
            poly(c, ox, oy, s, 0.44f, 0.24f, 0.56f, 0.24f, 0.50f, 0.30f);
            flat(0x3CFFFFFF);
            poly(c, ox, oy, s, 0.25f, 0.30f, 0.42f, 0.30f, 0.50f, 0.56f);
            flat(0x19FFFFFF);
            poly(c, ox, oy, s, 0.42f, 0.30f, 0.50f, 0.30f, 0.50f, 0.56f);
            flat(0x46001E46);
            poly(c, ox, oy, s, 0.58f, 0.30f, 0.75f, 0.30f, 0.50f, 0.56f);
            flat(0x23001E46);
            poly(c, ox, oy, s, 0.50f, 0.30f, 0.58f, 0.30f, 0.50f, 0.56f);
            // The girdle line.
            Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(Math.max(1f, s * 0.012f));
            line.setColor(0x8CFFFFFF);
            c.drawLine(ox + s * 0.25f, oy + s * 0.30f, ox + s * 0.75f, oy + s * 0.30f, line);
        }

        @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mPaint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** The stand-in icon: the tier's trophy on a dark tile. */
    static final class CupTile extends Drawable {
        private final Paint mBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Cup mCup;

        CupTile(int tier, boolean locked) {
            mBg.setColor(0xFF2A2A2A);
            mCup = new Cup(tier, locked);
        }

        @Override
        public void draw(Canvas c) {
            android.graphics.Rect r = getBounds();
            c.drawRect(r, mBg);
            int inset = Math.round(r.width() * 0.2f);
            mCup.setBounds(r.left + inset, r.top + inset, r.right - inset, r.bottom - inset);
            mCup.draw(c);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    /** A small tier trophy as a view (the notification's title row, the Trophies tab). */
    static View tierView(Activity a, int i, boolean locked, int sizePx) {
        View v = new View(a);
        v.setBackground(new Cup(tier(i), locked));
        v.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        return v;
    }

    // ---- the notification -------------------------------------------------------------------------------------------

    private static final Handler sHandler = new Handler(Looper.getMainLooper());
    // {Activity, index, window token} for an achievement; {Activity, -1, token, title, text} for a notice (Updates).
    private static final ArrayDeque<Object[]> sQueue = new ArrayDeque<>();
    private static View sShowing, sShowingCard;
    private static WindowManager sShowingWm;
    private static Runnable sHide;
    private static final long SHOW_MS = 5000, SLIDE_MS = 350;

    /**
     * Shows achievement `index`'s notification at the top right (one at a time; later ones wait their turn).
     * `token`: the window to show it over (the settings menu's for its test button), or null for the game's.
     */
    static void show(final Activity activity, final int index, final IBinder token) {
        sHandler.post(() -> {
            sQueue.add(new Object[] {activity, index, token});
            if (sShowing == null) next();
        });
    }

    /** A notice in the trophy notification's style, with the GitHub logo (Settings > Updates: "Update available"). */
    static void showNotice(final Activity activity, final String title, final String text) {
        sHandler.post(() -> {
            sQueue.add(new Object[] {activity, -1, null, title, text});
            if (sShowing == null) next();
        });
    }

    /** The test button: the one on screen (and any waiting) goes at once, this one comes in. */
    static void showNow(final Activity activity, final int index, final IBinder token) {
        sHandler.post(() -> {
            sQueue.clear();
            dismissNow();
            sQueue.add(new Object[] {activity, index, token});
            next();
        });
    }

    private static void dismissNow() {
        if (sHide != null) sHandler.removeCallbacks(sHide);
        sHide = null;
        if (sShowingCard != null) sShowingCard.animate().cancel();
        if (sShowing != null && sShowingWm != null) {
            try {
                sShowingWm.removeViewImmediate(sShowing);
            } catch (Exception ignored) {  // its window went away first
            }
        }
        sShowing = null;
        sShowingCard = null;
        sShowingWm = null;
    }

    private static void next() {
        final Object[] item = sQueue.poll();
        if (item == null) return;
        final Activity a = (Activity) item[0];
        final int index = (Integer) item[1];
        IBinder token = (IBinder) item[2];
        if (a == null || a.isFinishing()) {
            next();
            return;
        }
        if (token == null) token = a.getWindow().getDecorView().getWindowToken();
        if (token == null) {  // the game's window is not attached (in the background): try again shortly
            sQueue.addFirst(item);
            sHandler.postDelayed(Achievements::next, 1000);
            return;
        }
        final float dp = a.getResources().getDisplayMetrics().density;
        final int margin = Math.round(16 * dp);
        final View card = index < 0 ? buildNoticeCard(a, (String) item[3], (String) item[4], dp) : buildCard(a, index, dp);
        // The window reaches the screen's right edge; the card sits `margin` in from it and slides in from beyond it.
        android.widget.FrameLayout holder = new android.widget.FrameLayout(a);
        android.widget.FrameLayout.LayoutParams flp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT);
        flp.rightMargin = margin;
        flp.bottomMargin = Math.round(8 * dp);  // room for the shadow
        holder.addView(card, flp);
        holder.setClipChildren(false);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.token = token;
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.x = 0;
        lp.y = margin;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        final WindowManager wm = a.getWindowManager();
        card.setTranslationX(a.getResources().getDisplayMetrics().widthPixels);  // off screen until measured
        try {
            wm.addView(holder, lp);
        } catch (Exception e) {
            android.util.Log.w(TAG, "achievements: could not show the notification", e);
            next();
            return;
        }
        sShowing = holder;
        sShowingCard = card;
        sShowingWm = wm;
        card.post(() -> {
            if (sShowingCard != card) return;
            final float away = card.getWidth() + margin;
            card.setTranslationX(away);
            card.animate().translationX(0).setDuration(SLIDE_MS)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
            sHide = () -> {
                if (sShowingCard != card) return;
                card.animate().translationX(away).setDuration(SLIDE_MS)
                        .setInterpolator(new android.view.animation.AccelerateInterpolator(1.6f))
                        .withEndAction(() -> {
                            if (sShowingCard != card) return;
                            dismissNow();
                            next();
                        }).start();
            };
            sHandler.postDelayed(sHide, SHOW_MS);
        });
    }

    /** Icon on the left; the tier's trophy and the name, then the description. Wide enough for both lines. */
    private static View buildCard(Activity a, int index, float dp) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Math.round(8 * dp);
        card.setPadding(pad, pad, Math.round(16 * dp), pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF01E1E1E);
        bg.setCornerRadius(6 * dp);
        bg.setStroke(Math.max(1, Math.round(dp)), 0x33FFFFFF);
        card.setBackground(bg);
        card.setElevation(6 * dp);

        card.addView(iconView(a, index, false, Math.round(48 * dp)));

        TextView title = new TextView(a);
        final String shownName = name(index), shownDesc = description(index);
        title.setText(shownName);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.WHITE);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        TextView desc = new TextView(a);
        desc.setText(shownDesc);
        desc.setTextSize(13);
        desc.setTextColor(0xFFD0D0D0);
        desc.setMaxLines(2);
        desc.setEllipsize(TextUtils.TruncateAt.END);

        // The text column's width: the wider of the title row and the description, up to a limit.
        int cs = Math.round(16 * dp), gap = Math.round(6 * dp);
        int maxW = Math.min(Math.round(420 * dp), Math.round(a.getResources().getDisplayMetrics().widthPixels * 0.45f));
        int titleW = cs + gap + (int) Math.ceil(title.getPaint().measureText(shownName)) + Math.round(2 * dp);
        int descW = (int) Math.ceil(desc.getPaint().measureText(shownDesc)) + Math.round(2 * dp);
        int colW = Math.min(maxW, Math.max(titleW, descW));

        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(colW, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = Math.round(10 * dp);
        card.addView(texts, tlp);

        LinearLayout titleRow = new LinearLayout(a);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        View cup = tierView(a, index, false, cs);
        ((LinearLayout.LayoutParams) cup.getLayoutParams()).rightMargin = gap;
        titleRow.addView(cup);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        texts.addView(titleRow, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = Math.round(2 * dp);
        texts.addView(desc, dlp);
        return card;
    }

    /** The notice's card: the GitHub logo on the left, the title and a line of text, as an achievement's card. */
    private static View buildNoticeCard(Activity a, String titleText, String text, float dp) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Math.round(8 * dp);
        card.setPadding(pad, pad, Math.round(16 * dp), pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF01E1E1E);
        bg.setCornerRadius(6 * dp);
        bg.setStroke(Math.max(1, Math.round(dp)), 0x33FFFFFF);
        card.setBackground(bg);
        card.setElevation(6 * dp);

        int icon = Math.round(48 * dp);
        android.widget.ImageView logo = new android.widget.ImageView(a);
        logo.setImageResource(R.drawable.ic_github);
        int ip = Math.round(6 * dp);
        logo.setPadding(ip, ip, ip, ip);
        card.addView(logo, new LinearLayout.LayoutParams(icon, icon));

        TextView title = new TextView(a);
        title.setText(titleText);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.WHITE);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        TextView desc = new TextView(a);
        desc.setText(text);
        desc.setTextSize(13);
        desc.setTextColor(0xFFD0D0D0);
        desc.setMaxLines(2);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        int maxW = Math.min(Math.round(420 * dp), Math.round(a.getResources().getDisplayMetrics().widthPixels * 0.45f));
        int colW = Math.min(maxW, Math.max((int) Math.ceil(title.getPaint().measureText(titleText)),
                (int) Math.ceil(desc.getPaint().measureText(text))) + Math.round(2 * dp));
        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(colW, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = Math.round(10 * dp);
        card.addView(texts, tlp);
        texts.addView(title);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = Math.round(2 * dp);
        texts.addView(desc, dlp);
        return card;
    }

    /** A grey version of a bitmap's colours (for a locked icon when only the coloured one is there). */
    static ColorFilter greyFilter() {
        ColorMatrix m = new ColorMatrix();
        m.setSaturation(0);
        return new ColorMatrixColorFilter(m);
    }
}
