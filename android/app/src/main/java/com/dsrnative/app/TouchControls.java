package com.dsrnative.app;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LightingColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * On-screen controls drawn in a transparent panel window over the game. A fixed stick at the bottom left
 * moves, a smaller stick appears wherever the right side of the screen is touched (not on a button) and turns
 * the camera, and the Switch buttons sit around the edges.
 * They hide when a game controller is connected or used, and come back with a double tap on the screen.
 * State goes to native code (nativeState), which merges it with the controller.
 * The player can move and resize the controls (editLayout, from the settings menu): each group (face buttons, d-pad,
 * stick, each shoulder button, ...) keeps an offset from its default spot in layout units (a tenth of the screen's
 * short side) and a size factor, saved in settings.txt as `touch_layout = group:dx,dy[,size];...` (size 1 = default,
 * left out; layouts from before sizes existed read as size 1).
 * The editor can also duplicate a button (a copy is its own group `<button>+<n>`) and split the face buttons
 * (classic style) or the D-pad into separate buttons (entries `split` and `dsplit`).
 * settings.txt touch_haptic = 1: a short vibration on each press (touch_haptic_ms, touch_haptic_mode);
 * touch_stick_dynamic = 1: the left stick starts under the finger.
 */
public final class TouchControls extends View implements InputManager.InputDeviceListener {
    // nn::hid button bits (src/hle/input.h).
    static final int A = 1, B = 1 << 1, X = 1 << 2, Y = 1 << 3, L3 = 1 << 4, R3 = 1 << 5, L = 1 << 6, R = 1 << 7,
            ZL = 1 << 8, ZR = 1 << 9, PLUS = 1 << 10, MINUS = 1 << 11, LEFT = 1 << 12, UP = 1 << 13, RIGHT = 1 << 14,
            DOWN = 1 << 15;
    /** Not a Switch button: the on-screen button that opens the Port's settings menu. */
    static final int SETTINGS = 1 << 30;
    /**
     * Not a Switch button: the on-screen MENU button. It presses + (the game's menu) and swaps the controls for the
     * menu mode: the movement stick stays, and the right thumb gets the menu's buttons.
     */
    static final int MENUMODE = 1 << 29;
    /**
     * Mobile style: the heavy attack waits this long for a swipe up (two hands) before it is pressed and held; a
     * tap released sooner is pressed when the finger lifts.
     */
    static final long HEAVY_COMMIT_MS = 200;
    /** Mobile style: a guard/parry touch held this long is a block (shorter: a parry). */
    static final long GUARD_HOLD_MS = 180;

    static native void nativeState(int buttons, float lx, float ly, float rx, float ry);
    static native void nativeVisible(boolean visible);
    // Declared only because the native side registers them (RegisterNatives fails if one is missing); these controls
    // are drawn by Android and do not call them.
    static native void nativeLog(String text);
    static native void nativeAtlas(java.nio.ByteBuffer rgba, int w, int h);
    static native void nativeQuads(float[] quads, int count, int viewW, int viewH);
    static native int nativeGpuState();

    private static TouchControls sView;
    /** settings.txt touch_camera_recenter: a thumb resting on the camera stick brings it back to the centre. */
    static volatile boolean sRecenter = true;
    /** Offsets of the groups from their default spots, in layout units (settings.txt touch_layout). */
    private static volatile Map<String, float[]> sLayout = new HashMap<>();
    /** Groups that can be moved, in settings.txt. */
    static final String[] GROUPS = {"face", "a", "b", "x", "y", "dpad", "up", "down", "left", "right", "stick", "zl", "l",
            "zr", "r", "minus", "plus", "l3", "lock", "roll", "item", "act", "more", "cfg", "menu"};
    /** Layout entry that, when present, makes A, B, X and Y separate groups (see the class comment). */
    static final String SPLIT = "split";
    /** The same for the D-pad's four directions (groups up, down, left, right). */
    static final String DSPLIT = "dsplit";
    /** Buttons that can be duplicated: their key in a group name (`a+1`) and their input bit. */
    private static final String[] DUP_KEYS = {"a", "b", "x", "y", "l", "r", "zl", "zr", "minus", "plus", "l3", "lock",
            "up", "down", "left", "right"};
    private static final int[] DUP_BITS = {A, B, X, Y, L, R, ZL, ZR, MINUS, PLUS, L3, R3, UP, DOWN, LEFT, RIGHT};
    private static final java.util.regex.Pattern DUP_GROUP = java.util.regex.Pattern
            .compile("^(a|b|x|y|l|r|zl|zr|minus|plus|l3|lock|up|down|left|right)\\+[0-9]{1,2}$");
    static final int MAX_DUPS = 16;
    /** Combo-only keys: the left stick pushed up / down / left / right (they never reach the game as buttons). */
    static final int S_UP = 1 << 24, S_DOWN = 1 << 25, S_LEFT = 1 << 26, S_RIGHT = 1 << 27,
            STICK_BITS = S_UP | S_DOWN | S_LEFT | S_RIGHT;
    private static final String[] COMBO_KEYS = new String[DUP_KEYS.length + 4];
    private static final int[] COMBO_BITS = new int[DUP_BITS.length + 4];
    static {
        System.arraycopy(DUP_KEYS, 0, COMBO_KEYS, 0, DUP_KEYS.length);
        System.arraycopy(DUP_BITS, 0, COMBO_BITS, 0, DUP_BITS.length);
        final String[] sk = {"su", "sd", "sl", "sr"};
        final int[] sb = {S_UP, S_DOWN, S_LEFT, S_RIGHT};
        for (int i = 0; i < 4; i++) {
            COMBO_KEYS[DUP_KEYS.length + i] = sk[i];
            COMBO_BITS[DUP_BITS.length + i] = sb[i];
        }
    }

    static boolean isDupGroup(String g) {
        return g != null && (DUP_GROUP.matcher(g).matches() || comboMask(g) != 0);
    }

    /**
     * Combo buttons: one touch presses several buttons at once. A combo is a group of its own whose name says what it
     * presses: `cb+a.r+1` = A and R together (keys in DUP_KEYS order, then the copy number). Being in the group name,
     * it is saved in touch_layout and travels with layout presets. 0 when the name is not a valid combo (2+ keys).
     */
    static int comboMask(String g) {
        if (g == null || !g.startsWith("cb+")) return 0;
        final int end = g.lastIndexOf('+');
        if (end <= 3 || g.length() - end - 1 < 1 || g.length() - end - 1 > 2) return 0;
        for (int i = end + 1; i < g.length(); i++)
            if (g.charAt(i) < '0' || g.charAt(i) > '9') return 0;
        int mask = 0;
        for (String k : g.substring(3, end).split("\\.")) {
            int bit = 0;
            for (int i = 0; i < COMBO_KEYS.length; i++)
                if (COMBO_KEYS[i].equals(k)) bit = COMBO_BITS[i];
            if (bit == 0) return 0;
            mask |= bit;
        }
        return Integer.bitCount(mask) >= 2 ? mask : 0;
    }

    /** At most this many combo buttons in a layout. */
    static final int MAX_COMBOS = 3;

    private int comboCount() {
        int n = 0;
        for (String g : mEditLayout.keySet())
            if (comboMask(g) != 0) n++;
        return n;
    }

    /** The name of a new combo group for these buttons (a bit mask of DUP_BITS), without the copy number. */
    private static String comboBase(int mask) {
        StringBuilder k = new StringBuilder("cb+");
        for (int i = 0; i < COMBO_KEYS.length; i++)
            if ((mask & COMBO_BITS[i]) != 0) k.append(k.length() > 3 ? "." : "").append(COMBO_KEYS[i]);
        return k.toString();
    }

    private static String bitKey(int bit) {
        for (int i = 0; i < DUP_BITS.length; i++)
            if (DUP_BITS[i] == bit) return DUP_KEYS[i];
        return "";
    }

    private static int dupBit(String group) {
        final int cm = comboMask(group);
        if (cm != 0) return cm;
        String k = group.substring(0, group.indexOf('+'));
        for (int i = 0; i < DUP_KEYS.length; i++)
            if (DUP_KEYS[i].equals(k)) return DUP_BITS[i];
        return 0;
    }

    /** A button's size at size factor 1, in layout units: {width, height}. */
    private static float[] baseUnits(int bit) {
        final boolean m = sMobile;
        if (Integer.bitCount(bit) > 1) return new float[] {1.3f, 1.3f};  // a combo
        switch (bit) {
            case A: return m ? new float[] {1.7f, 1.7f} : new float[] {1.3f, 1.3f};
            case B: return m ? new float[] {1.4f, 1.4f} : new float[] {1.3f, 1.3f};
            case X: return m ? new float[] {1.1f, 1.1f} : new float[] {1.3f, 1.3f};
            case Y: return m ? new float[] {1.5f, 1.5f} : new float[] {1.3f, 1.3f};
            case R3: return m ? new float[] {1.1f, 1.1f} : new float[] {1.3f, 1.3f};
            case L: return m ? new float[] {1.7f, 1.7f} : new float[] {2.4f, 1.1f};
            case R: return m ? new float[] {2.4f, 2.4f} : new float[] {2.4f, 1.1f};
            case ZR: return m ? new float[] {1.5f, 1.5f} : new float[] {2.4f, 1.1f};
            case ZL: return m ? new float[] {1.9f, 1.0f} : new float[] {2.4f, 1.1f};
            case MINUS: case PLUS: case L3: return new float[] {1.0f, 1.0f};
            default: return m ? new float[] {0.95f, 0.95f} : new float[] {0.9f, 0.9f};  // the D-pad's four
        }
    }

    /** settings.txt touch_style: "mobile" (default: big attack button, arc of actions, drawer) or "classic". */
    static volatile boolean sMobile = true;
    static void setStyle(String s) {
        sMobile = !"classic".equals(s);
        final TouchControls v = sView;
        if (v != null) v.post(() -> {
            v.releaseAll();
            v.mMore = false;
            v.relayout();
        });
    }

    /** Size factors a group can have (layout editor: pinch, or - / +). */
    static final float SIZE_MIN = 0.5f, SIZE_MAX = 2.0f, SIZE_STEP = 0.1f;

    /** settings.txt touch_layout -> {dx, dy, size} per group (unknown groups and bad numbers are skipped). */
    static Map<String, float[]> parseLayout(String s) {
        Map<String, float[]> m = new HashMap<>();
        if (s == null) return m;
        for (String part : s.split(";")) {
            int c = part.indexOf(':');
            if (c <= 0) continue;
            String g = part.substring(0, c).trim().toLowerCase(Locale.ROOT);
            boolean known = false;
            for (String x : GROUPS) known |= x.equals(g);
            known |= SPLIT.equals(g) || DSPLIT.equals(g) || isDupGroup(g);
            if (!known) continue;
            String[] n = part.substring(c + 1).split(",");
            if (n.length < 2) continue;
            try {
                float dx = Float.parseFloat(n[0].trim());
                float dy = Float.parseFloat(n[1].trim());
                float size = n.length > 2 ? Float.parseFloat(n[2].trim()) : 1f;
                if (Float.isFinite(dx) && Float.isFinite(dy) && Math.abs(dx) < 50 && Math.abs(dy) < 50
                        && Float.isFinite(size))
                    m.put(g, new float[] {dx, dy, Math.max(SIZE_MIN, Math.min(SIZE_MAX, size))});
            } catch (NumberFormatException ignored) {
            }
        }
        return m;
    }

    static String formatLayout(Map<String, float[]> m) {
        StringBuilder b = new StringBuilder();
        for (String g : GROUPS) {
            float[] o = m.get(g);
            if (o == null) continue;
            float size = o.length > 2 ? o[2] : 1f;
            boolean moved = Math.abs(o[0]) >= 0.005f || Math.abs(o[1]) >= 0.005f, sized = Math.abs(size - 1f) >= 0.005f;
            if (!moved && !sized) continue;
            if (b.length() > 0) b.append(';');
            b.append(String.format(Locale.ROOT, "%s:%.2f,%.2f", g, o[0], o[1]));
            if (sized) b.append(String.format(Locale.ROOT, ",%.2f", size));
        }
        for (String flag : new String[] {SPLIT, DSPLIT}) {
            if (!m.containsKey(flag)) continue;
            if (b.length() > 0) b.append(';');
            b.append(flag).append(":0.00,0.00");
        }
        List<String> dups = new ArrayList<>();  // copies are always written, even at their default spot and size
        for (String g : m.keySet())
            if (isDupGroup(g)) dups.add(g);
        Collections.sort(dups);
        for (String g : dups) {
            float[] o = m.get(g);
            float size = o.length > 2 ? o[2] : 1f;
            if (b.length() > 0) b.append(';');
            b.append(String.format(Locale.ROOT, "%s:%.2f,%.2f", g, o[0], o[1]));
            if (Math.abs(size - 1f) >= 0.005f) b.append(String.format(Locale.ROOT, ",%.2f", size));
        }
        return b.toString();
    }

    /** The saved layout (settings.txt touch_layout): applied to the controls at once. */
    static void setLayout(String s) {
        sLayout = parseLayout(s);
        final TouchControls v = sView;
        if (v != null) v.post(v::relayout);
    }

    /** True while the player moves the controls. */
    static volatile boolean sEditing;

    /** settings.txt touch_stick_dynamic: the left stick starts under the finger (left half of the screen). */
    static volatile boolean sDynStick = false;  // these controls: a fixed stick unless turned on

    /** settings.txt touch_haptic: a short vibration each time a button is pressed. */
    static volatile boolean sHaptic = false;
    /** settings.txt touch_haptic_ms: length of the vibration (a phone's small motor needs 30+ ms to be felt). */
    static volatile int sHapticMs = 45;
    /** settings.txt touch_haptic_mode: 0 both, 1 the vibration motor only, 2 Android's own touch feedback only. */
    static volatile int sHapticMode = 0;
    private static android.os.Vibrator sVibrator;
    private static int sHapticLogs;

    static void setHapticMs(String v) {
        int ms = 45;
        try {
            ms = Integer.parseInt(v == null ? "45" : v.trim());
        } catch (NumberFormatException ignored) {
        }
        sHapticMs = Math.max(10, Math.min(150, ms));
    }

    /** One log line with what this build read from settings.txt (proves which version is running). */
    static void logSettings() {
        touchLog("touch controls: haptic " + sHaptic + " (mode " + sHapticMode + ", " + sHapticMs
                + " ms), dynamic stick " + sDynStick + ", layout entries " + sLayout.size());
    }

    static void setHapticMode(String v) {
        sHapticMode = "vib".equals(v) ? 1 : "sys".equals(v) ? 2 : 0;
    }

    /**
     * One short vibration (also used by the settings menu so the player feels it when changing it). Two ways, as a
     * phone may let only one through: Android's touch feedback for the overlay view (first), then the vibration
     * motor itself (a longer, full-strength pulse that takes over when both are allowed).
     */
    @SuppressWarnings("deprecation")
    static void haptic(Context context) {
        final int mode = sHapticMode;
        final boolean log = sHapticLogs < 6;
        if (log) sHapticLogs++;
        String how = "";
        if (mode != 1) {
            final TouchControls tv = sView;
            if (tv != null) {
                try {
                    boolean ok = tv.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY,
                            android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
                                    | android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
                    how += "system " + (ok ? "ok" : "refused") + "; ";
                } catch (Throwable t) {
                    how += "system failed (" + t + "); ";
                }
            } else {
                how += "system: no view; ";
            }
        }
        if (mode != 2) {
            try {
                android.os.Vibrator v = sVibrator;
                if (v == null) {
                    final Context app = context.getApplicationContext();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        android.os.VibratorManager vm =
                                (android.os.VibratorManager) app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                        v = vm == null ? null : vm.getDefaultVibrator();
                    }
                    if (v == null) v = (android.os.Vibrator) app.getSystemService(Context.VIBRATOR_SERVICE);
                    sVibrator = v;
                }
                if (v != null && v.hasVibrator()) {
                    final int amp = v.hasAmplitudeControl() ? 255 : android.os.VibrationEffect.DEFAULT_AMPLITUDE;
                    v.vibrate(android.os.VibrationEffect.createOneShot(sHapticMs, amp));
                    how += "motor " + sHapticMs + " ms, amplitude " + amp + " (control " + v.hasAmplitudeControl() + ")";
                } else {
                    how += "motor: " + (v == null ? "no vibrator service" : "hasVibrator false");
                }
            } catch (Throwable t) {
                how += "motor failed (" + t + ")";
            }
        }
        if (log) touchLog("touch haptic #" + sHapticLogs + " (mode " + mode + ", Android " + Build.VERSION.SDK_INT + "): " + how);
    }

    private static void touchLog(String text) {
        try {
            nativeLog(text);
        } catch (UnsatisfiedLinkError err) {
            android.util.Log.i("DSRNative", "touch: " + text);
        }
    }

    // ---- skins (settings.txt touch_skin) ---------------------------------------------------------------------------
    // A skin is a set of PNG images drawn in place of the plain shapes: built in (assets/skins/<id>/) or the
    // player's own (Download/DSRNative/skins/<folder>/). Names: a b x y l r zl zr minus plus l3 lock dpad_up dpad_down
    // dpad_left dpad_right stick_base stick_nub ring (the camera stick); <name>_lit is used while pressed (without
    // it, the image is drawn brighter). Each image is fitted into its button, keeping its proportions; a missing
    // image falls back to the plain shape. The Dark Souls skin (by v39192503-ux, issue #33) is the default.
    static final String SKIN_DEFAULT = "dark_souls", SKIN_CLASSIC = "classic";
    /** Built in: the "Flame Stone" pack (assets/skins/piedra_llama): its own icons for every button of the mobile layout. */
    static final String SKIN_STONE = "piedra_llama";
    /** Built in: the Monster Hunter pack (assets/skins/mhgu), with an image for the combo buttons (combo.png). */
    static final String SKIN_MHGU = "mhgu";
    /** Built in: the vector Souls icons for the mobile layout (SoulsIcons); the dark_souls pack for the rest. The default. */
    static final String SKIN_VECTOR = "souls_vector";
    private static volatile boolean sVector = false;
    static final String[] SKIN_IMAGES = {"a", "b", "x", "y", "l", "r", "zl", "zr", "minus", "plus", "l3", "lock",
            "dpad_up", "dpad_down", "dpad_left", "dpad_right", "stick_base", "stick_nub", "ring", "cfg", "menu", "combo"};
    /** The images of the skin in use (name -> bitmap); empty: the plain shapes. */
    private static volatile Map<String, Bitmap> sSkin = new HashMap<>();
    private static String sSkinName = "";

    /** The player's skins folder (next to settings.txt). */
    static File skinsDir(String settingsPath) {
        File parent = new File(settingsPath == null ? "" : settingsPath).getParentFile();
        return new File(parent == null ? new File(".") : parent, "skins");
    }

    /** The player's own skins: folders of the skins folder with at least one known image. */
    static List<String> folderSkins(String settingsPath) {
        List<String> out = new ArrayList<>();
        File[] dirs = skinsDir(settingsPath).listFiles();
        if (dirs == null) return out;
        for (File d : dirs) {
            if (!d.isDirectory() || d.getName().equals(SKIN_DEFAULT) || d.getName().equals(SKIN_STONE)
                    || d.getName().equals(SKIN_MHGU)
                    || d.getName().equals(SKIN_CLASSIC)) continue;
            for (String n : SKIN_IMAGES)
                if (new File(d, n + ".png").isFile()) {
                    out.add(d.getName());
                    break;
                }
        }
        java.util.Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    /** Creates the skins folder with a short README the first time (where to put a skin, and its file names). */
    static void prepareSkinsDir(String settingsPath) {
        try {
            File dir = skinsDir(settingsPath);
            File readme = new File(dir, "README.txt");
            if (readme.exists() || (!dir.isDirectory() && !dir.mkdirs())) return;
            StringBuilder b = new StringBuilder();
            b.append("Touch control skins. Make a folder here for each skin (its name is shown in the settings menu,\n")
                    .append("Controls tab, Skin) and put PNG images in it, named:\n\n");
            for (String n : SKIN_IMAGES) b.append("  ").append(n).append(".png\n");
            b.append("\nring.png is the camera stick, which appears where the right side of the screen is touched.\n")
                    .append("<name>_lit.png (for example a_lit.png) is shown while the button is pressed; without it the\n")
                    .append("image is drawn brighter. Images are fitted into their button keeping their proportions,\n")
                    .append("and any image left out is drawn as the plain button. Square images of 160 to 384 pixels\n")
                    .append("work well (larger ones are reduced).\n");
            try (FileOutputStream o = new FileOutputStream(readme)) {
                o.write(b.toString().getBytes("UTF-8"));
            }
        } catch (Exception ignored) {
        }
    }

    /** Loads a skin (on a worker thread) and redraws the controls with it. */
    static void setSkin(final Context context, final String name, final String settingsPath) {
        final String n = name == null || name.isEmpty() ? SKIN_VECTOR : name;
        if (n.equals(sSkinName)) return;
        sSkinName = n;
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            Map<String, Bitmap> m = new HashMap<>();
            if (!n.equals(SKIN_CLASSIC)) {
                final String pack = n.equals(SKIN_VECTOR) ? SKIN_DEFAULT : n;  // the vector icons take the pack's other buttons
                File dir = pack.equals(SKIN_DEFAULT) || pack.equals(SKIN_STONE) || pack.equals(SKIN_MHGU) ? null
                        : new File(skinsDir(settingsPath), pack);
                for (String base : SKIN_IMAGES)
                    for (String img : new String[] {base, base + "_lit"}) {
                        Bitmap bm = loadSkinImage(app, pack, dir, img);
                        if (bm != null) m.put(img, bm);
                    }
            }
            android.util.Log.i("DSRNative", "touch controls: skin " + n + " (" + m.size() + " images)");
            synchronized (TouchControls.class) {
                if (!n.equals(sSkinName)) return;  // another skin was picked meanwhile
                sSkin = m;
                sVector = n.equals(SKIN_VECTOR);
            }
            final TouchControls v = sView;
            if (v != null) v.postInvalidate();
        }, "dsr-skin").start();
    }

    /** One image of a skin, or null: built in (dir null) from the APK's assets, else from the folder. */
    private static Bitmap loadSkinImage(Context app, String skin, File dir, String img) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            if (dir == null) {
                try (InputStream in = app.getAssets().open("skins/" + skin + "/" + img + ".png")) {
                    return BitmapFactory.decodeStream(in);
                }
            }
            File f = new File(dir, img + ".png");
            if (!f.isFile()) return null;
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            o.inJustDecodeBounds = false;
            o.inSampleSize = 1;
            while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 512) o.inSampleSize *= 2;  // memory bound
            return BitmapFactory.decodeFile(f.getPath(), o);
        } catch (Exception | OutOfMemoryError e) {
            return null;  // missing or unreadable: the plain shape
        }
    }

    /** The skin image name of a button. */
    private static String skinName(int bit) {
        switch (bit) {
            case A: return "a";
            case B: return "b";
            case X: return "x";
            case Y: return "y";
            case L: return "l";
            case R: return "r";
            case ZL: return "zl";
            case ZR: return "zr";
            case MINUS: return "minus";
            case PLUS: return "plus";
            case L3: return "l3";
            case R3: return "lock";
            case SETTINGS: return "cfg";
            case MENUMODE: return "menu";
            case UP: return "dpad_up";
            case DOWN: return "dpad_down";
            case LEFT: return "dpad_left";
            case RIGHT: return "dpad_right";
            default: return Integer.bitCount(bit) > 1 ? "combo" : "";  // a combo has an image of its own
        }
    }

    /** Hides or shows the on-screen controls while the HUD editor (HudEditor) is up over them. UI thread. */
    static void coverForEditor(boolean cover) {
        final TouchControls v = sView;
        if (v != null) v.setVisibility(cover ? View.INVISIBLE : View.VISIBLE);
    }

    /**
     * Lets the player move the controls (shown for it even when they are off or hidden). Save writes the layout to
     * settings.txt; `done` runs on the UI thread when the editor closes (saved or not).
     */
    static void editLayout(final Activity activity, final Runnable done) {
        activity.runOnUiThread(() -> {
            TouchControls v = sView;
            boolean temp = v == null;
            if (temp) v = new TouchControls(activity, 1f, 1f);
            sEditing = true;
            v.startEdit(temp, done);
            if (temp) v.addTo(activity, 0);
        });
    }

    /**
     * The activity is going away while the game keeps running (Android can recreate it, e.g. after time on the home
     * screen): the overlay goes with it, so the next activity's attach() adds a new one. UI thread.
     */
    static void activityDestroyed(Activity activity) {
        final TouchControls v = sView;
        if (v == null || v.getContext() != activity) return;
        sView = null;
        v.releaseAll();
        v.mHandler.removeCallbacksAndMessages(null);
        nativeVisible(false);
        clearGpuQuads();
        InputManager im = (InputManager) activity.getSystemService(Context.INPUT_SERVICE);
        if (im != null) im.unregisterInputDeviceListener(v);
        try {
            activity.getWindowManager().removeViewImmediate(v);
        } catch (Exception ignored) {
            // the window is already gone
        }
    }

    /** Called by native code once the game starts. */
    public static void attach(final Activity activity, final float opacity, final float cameraSpeed,
            final boolean enabled) {
        activity.runOnUiThread(() -> {
            if (sView != null || !enabled || sEditing) return;
            final TouchControls v = new TouchControls(activity, opacity, cameraSpeed);
            v.addTo(activity, 0);
        });
    }

    /**
     * Settings menu: turns the controls on or off and changes their opacity and camera stick speed, at once.
     */
    public static void applySettings(final Activity activity, final boolean enabled, final float opacity,
            final float cameraSpeed) {
        activity.runOnUiThread(() -> {
            if (!enabled) {
                if (sView != null) {
                    TouchControls v = sView;
                    sView = null;
                    v.releaseAll();
                    nativeVisible(false);
                    InputManager im = (InputManager) activity.getSystemService(Context.INPUT_SERVICE);
                    if (im != null) im.unregisterInputDeviceListener(v);
                    try {
                        activity.getWindowManager().removeView(v);
                    } catch (Exception e) {
                        android.util.Log.w("DSRNative", "touch controls: could not remove the overlay", e);
                    }
                }
                return;
            }
            if (sView == null) {
                if (sEditing) return;
                final TouchControls v = new TouchControls(activity, opacity, cameraSpeed);
                v.mShown = true;  // turned on by the player: shown even with a controller connected
                v.addTo(activity, 0);
                return;
            }
            sView.setAlpha(Math.max(0.05f, Math.min(1.0f, opacity)));
            sView.mCameraSpeed = Math.max(0.1f, Math.min(10f, cameraSpeed));
            sView.invalidate();
        });
    }

    /** The settings menu opened: everything held is let go (its releases go to the menu). */
    public static void releaseForMenu() {
        if (sView != null) {
            sView.releaseAll();
            sView.invalidate();
        }
    }

    /** Called by native code when a controller is used while the controls show. */
    public static void controllerUsed(final Activity activity) {
        activity.runOnUiThread(() -> {
            if (sView != null && !sView.mEditing) sView.setShown(false);
        });
    }

    private final Activity mActivity;
    private final float mDensity;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private boolean mShown = true;

    private static final int K_BUTTON = 0, K_STICK = 1, K_RSTICK = 2, K_NONE = 3, K_ITEM = 4, K_GUARD = 5, K_HEAVY = 6;
    private boolean mMore;  // mobile style: the drawer with the secondary buttons is open
    /** Menu mode (the MENU button): the controls made for the game's menus (equipment, inventory, title). */
    private boolean mMenuMode;
    private final float[] mStartX = new float[16], mStartY = new float[16];
    private final boolean[] mSwiped = new boolean[16];
    // Holds: per finger, a timer that fires after a press (guard/parry -> block, heavy attack -> pressed and held).
    private final Runnable[] mHoldRun = new Runnable[16];
    /** Heavy attack: the finger's ZR is pressed (held) already. */
    private final boolean[] mHeavyOn = new boolean[16];
    private final boolean[] mGuarding = new boolean[16];
    private final Paint mIcon = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Path mPath = new android.graphics.Path();

    private static final class Button {
        final String label;
        final int bit;
        boolean round;
        String group;  // moved together in the layout editor
        final boolean dup;  // a copy made in the layout editor
        float cx, cy, w, h;  // centre and size (px)
        int pressCount;
        Button(String label, int bit, boolean round, String group) {
            this(label, bit, round, group, false);
        }
        Button(String label, int bit, boolean round, String group, boolean dup) {
            this.dup = dup;
            this.label = label;
            this.bit = bit;
            this.round = round;
            this.group = group;
        }
        boolean hit(float x, float y, float slop) {
            if (round) {
                float r = w / 2 + slop, dx = x - cx, dy = y - cy;
                return dx * dx + dy * dy <= r * r;
            }
            return Math.abs(x - cx) <= w / 2 + slop && Math.abs(y - cy) <= h / 2 + slop;
        }
    }

    private final List<Button> mButtons = new ArrayList<>();

    // Per finger (pointer id 0..15): what it does.
    private final int[] mKind = new int[16];
    private final Button[] mOn = new Button[16];
    private final float[] mLastX = new float[16], mLastY = new float[16];

    // Stick: fixed in place; a finger that comes down on it (or near it) drives it.
    private int mStickPointer = -1;
    // Dynamic stick: the left stick fades out after STICK_IDLE_MS untouched (STICK_FADE_MS long) and shows again
    // under the finger. With the stick fixed in place it always stays.
    private static final long STICK_IDLE_MS = 4000, STICK_FADE_MS = 500;
    private long mStickIdleSince = android.os.SystemClock.uptimeMillis();
    private final Runnable mStickFadeTick = new Runnable() {
        @Override
        public void run() {
            final float a = stickAlpha();
            invalidate();
            if (a > 0f) postDelayed(this, a < 1f ? 16 : STICK_IDLE_MS - stickIdleMs() + 1);
        }
    };

    private long stickIdleMs() {
        return android.os.SystemClock.uptimeMillis() - mStickIdleSince;
    }

    /** How visible the left stick is (1 = as set; 0 = faded out). */
    private float stickAlpha() {
        if (!sDynStick || mEditing || mStickPointer >= 0) return 1f;
        final long idle = stickIdleMs();
        if (idle < STICK_IDLE_MS) return 1f;
        return Math.max(0f, 1f - (idle - STICK_IDLE_MS) / (float) STICK_FADE_MS);
    }

    /** Settings menu: the dynamic stick was turned on or off (shown again; fades later if on). */
    static void dynStickChanged() {
        final TouchControls v = sView;
        if (v == null) return;
        v.post(() -> {
            v.stickIdleFromNow();
            v.invalidate();
        });
    }

    /** The stick was let go (or shown again): it stays for STICK_IDLE_MS, then fades. */
    private void stickIdleFromNow() {
        mStickIdleSince = android.os.SystemClock.uptimeMillis();
        removeCallbacks(mStickFadeTick);
        if (sDynStick) postDelayed(mStickFadeTick, STICK_IDLE_MS);
    }
    private float mStickBaseX, mStickBaseY, mStickX, mStickY, mStickRadius;
    private float mStickHomeX, mStickHomeY;  // where the layout puts the stick (its base moves while it is dynamic)
    private boolean mStickDyn;  // the base is where the finger came down
    // Camera stick: shown faintly only while touched; it appears under a finger that touches the right side and
    // its base follows a finger that goes past its edge. Smaller than the left stick; `camera speed` = deflection
    // per distance.
    private int mRStickPointer = -1;
    private float mRBaseX, mRBaseY, mRX, mRY, mRRadius;
    // A thumb resting on it: the base slides under the thumb, so the camera eases to a stop instead of turning
    // on and on. The slide fades in over the first moments of stillness (no jolt when it starts) and runs every
    // display frame (Choreographer), with a short time constant.
    private long mRLastMove;
    private long mRLastFrameNs;
    private static final float REST_START_S = 0.012f, REST_RAMP_S = 0.045f;  // stillness before / to full slide
    private static final float RECENTER_TIME_S = 0.06f;  // time constant of the slide at full strength
    private final android.view.Choreographer.FrameCallback mRecenter = new android.view.Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameNs) {
            if (mRStickPointer < 0) return;
            float dt = mRLastFrameNs == 0 ? 0.016f : Math.min(0.05f, (frameNs - mRLastFrameNs) / 1e9f);
            mRLastFrameNs = frameNs;
            float still = (android.os.SystemClock.uptimeMillis() - mRLastMove) / 1000f;
            float ramp = sRecenter ? Math.max(0f, Math.min(1f, (still - REST_START_S) / REST_RAMP_S)) : 0f;
            ramp = ramp * ramp * (3f - 2f * ramp);  // smoothstep
            if (ramp > 0f && (mRX != mRBaseX || mRY != mRBaseY)) {
                float k = 1f - (float) Math.exp(-dt * ramp / RECENTER_TIME_S);
                mRBaseX += (mRX - mRBaseX) * k;
                mRBaseY += (mRY - mRBaseY) * k;
                float dx = mRX - mRBaseX, dy = mRY - mRBaseY;
                if (dx * dx + dy * dy < 0.25f) {
                    mRBaseX = mRX;
                    mRBaseY = mRY;
                }
                sendState();
                invalidate();
            }
            android.view.Choreographer.getInstance().postFrameCallback(this);
        }
    };
    private float mCameraSpeed;

    // Double tap (to show the controls again).
    private long mLastTapTime;
    private float mLastTapX, mLastTapY;

    private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mRect = new RectF();

    private TouchControls(Activity activity, float opacity, float cameraSpeed) {
        super(activity);
        mActivity = activity;
        mCameraSpeed = Math.max(0.1f, Math.min(10f, cameraSpeed));
        mDensity = activity.getResources().getDisplayMetrics().density;
        setAlpha(Math.max(0.05f, Math.min(1.0f, opacity)));
        stickIdleFromNow();
        mStroke.setStyle(Paint.Style.STROKE);
        mStroke.setColor(0xFFFFFFFF);
        mText.setColor(0xFFFFFFFF);
        mText.setTextAlign(Paint.Align.CENTER);
        mText.setFakeBoldText(true);
        mButtons.add(new Button("A", A, true, "face"));
        mButtons.add(new Button("B", B, true, "face"));
        mButtons.add(new Button("X", X, true, "face"));
        mButtons.add(new Button("Y", Y, true, "face"));
        mButtons.add(new Button("L", L, false, "l"));
        mButtons.add(new Button("ZL", ZL, false, "zl"));
        mButtons.add(new Button("R", R, false, "r"));
        mButtons.add(new Button("ZR", ZR, false, "zr"));
        mButtons.add(new Button("−", MINUS, true, "minus"));
        mButtons.add(new Button("+", PLUS, true, "plus"));
        mButtons.add(new Button("▲", UP, false, "dpad"));
        mButtons.add(new Button("▼", DOWN, false, "dpad"));
        mButtons.add(new Button("◀", LEFT, false, "dpad"));
        mButtons.add(new Button("▶", RIGHT, false, "dpad"));
        mButtons.add(new Button("L3", L3, true, "l3"));
        mButtons.add(new Button("LOCK", R3, true, "lock"));
        mButtons.add(new Button("\u2022\u2022\u2022", 0, true, "more"));
        mButtons.add(new Button("CFG", SETTINGS, true, "cfg"));
        mButtons.add(new Button("MENU", MENUMODE, true, "menu"));
        mIcon.setStyle(Paint.Style.STROKE);
        mIcon.setStrokeCap(Paint.Cap.ROUND);
        mIcon.setStrokeJoin(Paint.Join.ROUND);
        for (int i = 0; i < 16; i++) mKind[i] = K_NONE;
        // A controller already connected (or built in, as on handhelds): start hidden.
        if (controllerConnected()) mShown = false;
        InputManager im = (InputManager) activity.getSystemService(Context.INPUT_SERVICE);
        if (im != null) im.registerInputDeviceListener(this, mHandler);
    }

    private void addTo(final Activity activity, final int attempt) {
        final View decor = activity.getWindow().getDecorView();
        if (decor.getWindowToken() == null) {  // the game's window is not attached yet
            if (attempt < 50) mHandler.postDelayed(() -> addTo(activity, attempt + 1), 100);
            return;
        }
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.token = decor.getWindowToken();
        lp.flags |= WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        try {
            activity.getWindowManager().addView(this, lp);
            if (mEditTemp) return;  // only for the layout editor
            sView = this;
            nativeVisible(mShown);
        } catch (Exception e) {
            android.util.Log.w("DSRNative", "touch controls: could not add the overlay", e);
        }
    }

    private boolean controllerConnected() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.isVirtual()) continue;
            int s = d.getSources();
            if ((s & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                    || (s & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK)
                return true;
        }
        return false;
    }

    @Override
    public void onInputDeviceAdded(int deviceId) {
        InputDevice d = InputDevice.getDevice(deviceId);
        if (d == null) return;
        int s = d.getSources();
        if ((s & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (s & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK)
            setShown(false);
    }

    @Override
    public void onInputDeviceRemoved(int deviceId) {}

    @Override
    public void onInputDeviceChanged(int deviceId) {}

    void setShown(boolean shown) {
        if (mEditing) {  // shown while the player moves the controls; restored to `shown` after
            mSavedShown = shown;
            return;
        }
        if (mShown == shown) return;
        mShown = shown;
        releaseAll();
        nativeVisible(shown);
        invalidate();
    }

    private void cancelHold(int id) {
        if (mHoldRun[id] != null) mHandler.removeCallbacks(mHoldRun[id]);
        mHoldRun[id] = null;
    }

    private void releaseAll() {
        releaseButtons();
        for (int i = 0; i < 16; i++) mKind[i] = K_NONE;
        mStickPointer = -1;
        endDynStick();
        mRStickPointer = -1;
        sendState();
    }

    /** Lets go of every button; fingers on the movement and camera sticks keep them. */
    private void releaseButtons() {
        for (int i = 0; i < 16; i++) {
            cancelHold(i);
            mGuarding[i] = false;
            mHeavyOn[i] = false;
            if (mKind[i] != K_STICK && mKind[i] != K_RSTICK) mKind[i] = K_NONE;
            mOn[i] = null;
        }
        for (Button b : mButtons) b.pressCount = 0;
        sendState();
    }

    // ---- layout ---------------------------------------------------------------------------------------------

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        layout(w, h);
    }

    private Button find(int bit) {
        for (Button b : mButtons)
            if (b.bit == bit) return b;
        return null;
    }

    private void place(int bit, float cx, float cy, float w, float h) {
        Button b = find(bit);
        b.cx = cx;
        b.cy = cy;
        b.w = w;
        b.h = h;
    }

    private void relayout() {
        if (getWidth() > 0 && getHeight() > 0) layout(getWidth(), getHeight());
        invalidate();
    }

    private float mU, mW, mH;
    private final Map<String, float[]> mDefault = new HashMap<>();  // default spot of each group (px)
    private final Map<String, float[]> mPlaced = new HashMap<>();   // where it is (px)

    /** A group's size factor (1 = default). */
    private float sz(String group) {
        float[] o = (mEditing ? mEditLayout : sLayout).get(group);
        return o != null && o.length > 2 ? o[2] : 1f;
    }

    /** A group's spot: its default plus the player's offset, kept on screen. */
    private float[] at(String group, float x, float y) {
        mDefault.put(group, new float[] {x, y});
        float[] o = (mEditing ? mEditLayout : sLayout).get(group);
        float px = x, py = y;
        if (o != null) {
            px += o[0] * mU;
            py += o[1] * mU;
        }
        float m = 0.6f * mU;
        px = Math.max(m, Math.min(mW - m, px));
        py = Math.max(m, Math.min(mH - m, py));
        float[] p = {px, py};
        mPlaced.put(group, p);
        return p;
    }

    private void setG(int bit, String g) {
        find(bit).group = g;
    }

    /** Classic: the Switch groups and shapes; mobile: every action has its own group, the shoulders are round. */
    private void setClassicShapes(boolean classic) {
        setG(A, classic ? "face" : "roll");
        setG(B, classic ? "face" : "act");
        setG(Y, classic ? "face" : "item");  // Y is the game's "use item" (X is two hands)
        setG(X, "face");
        find(L).round = find(R).round = find(ZR).round = !classic;
        for (int bit : new int[] {UP, DOWN, LEFT, RIGHT}) find(bit).round = !classic;
    }

    private void circ(int bit, String g, float x, float y, float size) {
        float[] p = at(g, x, y);
        float s = size * sz(g);
        place(bit, p[0], p[1], s, s);
    }

    /**
     * Mobile style (after Pascal's Wager): a big attack button under the right thumb with the other actions in an
     * arc around it (heavy attack, block, roll, item with swipes for the d-pad, interact), lock-on above, and a
     * d-pad above the movement stick, and a ••• button at the top right that opens a drawer with the rarely used
     * ones (run toggle, menu, map).
     */
    private void layoutMobile(int w, int h, float u) {
        // Right thumb: ATK in the middle of an arc. Going round it from the top: HVY, ITEM, GUARD (tap parry, hold
        // block), DODGE (tap roll, hold run), USE (interact). LOCK above them; CFG and ••• in the top corner.
        circ(R, "r", w - 2.4f * u, h - 2.8f * u, 2.4f * u);        // attack
        circ(ZR, "zr", w - 2.4f * u, h - 5.8f * u, 1.5f * u);      // heavy attack (swipe up: two hands)
        circ(Y, "item", w - 4.4f * u, h - 5.0f * u, 1.5f * u);     // item: tap uses it; swipes are the d-pad (up spell, down item, right/left hand)
        circ(L, "l", w - 5.5f * u, h - 3.3f * u, 1.7f * u);        // guard: tap parry, hold block
        circ(A, "roll", w - 4.8f * u, h - 1.2f * u, 1.7f * u);     // dodge / run (hold)
        circ(B, "act", w - 7.2f * u, h - 1.6f * u, 1.4f * u);      // interact / pick up
        circ(R3, "lock", w - 1.0f * u, h - 7.5f * u, 1.1f * u);    // lock on
        circ(0, "more", w - 1.0f * u, 1.0f * u, 0.9f * u);
        circ(SETTINGS, "cfg", w - 2.4f * u, 1.0f * u, 0.9f * u);   // the Port's settings menu
        circ(MENUMODE, "menu", w - 3.8f * u, 1.0f * u, 0.9f * u);  // the game's menus: the menu mode
        circ(X, "face", w - 2.4f * u, 3.0f * u, 1.1f * u);          // two hands (not shown: swipe up on HVY)
        float[] p = at("zl", w - 4.3f * u, 1.0f * u);
        place(ZL, p[0], p[1], 1.9f * u * sz("zl"), 1.0f * u * sz("zl"));  // parry (not shown: the guard button taps it)
        circ(L3, "l3", w - 6.0f * u, 1.0f * u, 1.0f * u);
        circ(MINUS, "minus", w / 2f - 1.3f * u, 0.9f * u, 1.0f * u);
        circ(PLUS, "plus", w / 2f + 1.3f * u, 0.9f * u, 1.0f * u);
        // D-pad: above the movement stick, out of the middle of the view and clear of the HUD's bars.
        p = at("dpad", 2.8f * u, h - 6.15f * u);
        final boolean dsplit = (mEditing ? mEditLayout : sLayout).containsKey(DSPLIT);
        final float ds = 0.95f * u * sz("dpad"), db = 0.95f * u * sz("dpad");
        placeDpad(UP, "up", dsplit, p[0], p[1] - ds, db);
        placeDpad(DOWN, "down", dsplit, p[0], p[1] + ds, db);
        placeDpad(LEFT, "left", dsplit, p[0] - ds, p[1], db);
        placeDpad(RIGHT, "right", dsplit, p[0] + ds, p[1], db);
    }

    /**
     * Menu mode: for changing equipment while the fight goes on. The left thumb keeps the movement stick exactly
     * where it is in play; the right thumb does the whole menu: d-pad, B (accept), A (back), X, Y and L / R for
     * the tabs. Dragging elsewhere on the right still turns the camera. The middle of the screen stays free.
     */
    private void layoutMenu(int w, int h, float u) {
        final float dx = w - 5.2f * u, dy = h - 2.6f * u, d = 1.15f * u;
        place(UP, dx, dy - d, d, d);
        place(DOWN, dx, dy + d, d, d);
        place(LEFT, dx - d, dy, d, d);
        place(RIGHT, dx + d, dy, d, d);
        // The game's menus accept with B and go back with A: accept is the big bottom button, back above it.
        place(B, w - 1.6f * u, h - 2.0f * u, 1.6f * u, 1.6f * u);
        place(A, w - 1.6f * u, h - 4.0f * u, 1.35f * u, 1.35f * u);
        place(X, w - 1.6f * u, h - 5.7f * u, 1.05f * u, 1.05f * u);
        place(Y, w - 3.1f * u, h - 5.0f * u, 1.05f * u, 1.05f * u);
        place(L, w - 6.4f * u, h - 5.2f * u, 1.45f * u, 0.85f * u);
        place(R, w - 4.8f * u, h - 5.2f * u, 1.45f * u, 0.85f * u);
        find(L).round = find(R).round = false;
        // Closing: the same spot as the MENU button that opened the mode.
        circ(MENUMODE, "menu", w - 3.8f * u, 1.0f * u, 0.9f * u);
    }

    /** Mobile style hides the drawer's buttons until it is open (the editor shows everything). */
    private boolean vis(Button b) {
        if (mMenuMode && !mEditing) {
            if (b.dup) return false;
            switch (b.bit) {
                case A: case B: case X: case Y: case L: case R:
                case UP: case DOWN: case LEFT: case RIGHT: case MENUMODE:
                    return true;
                default:
                    return false;
            }
        }
        if (b.dup) return true;  // a copy the player made: always on screen
        if (b.bit == 0) return sMobile;
        if (b.bit == SETTINGS) return true;
        if (sMobile && (b.bit == X || b.bit == ZL)) return false;  // two hands / parry: gestures of other buttons
        if (!sMobile || mEditing) return true;
        switch (b.bit) {
            case L3: case PLUS: case MINUS:
                return mMore;
            default:
                return true;
        }
    }

    private String labelOf(Button b) {
        if (b.dup && Integer.bitCount(b.bit) > 1) return comboLabel(b.group);  // a combo: its buttons' names
        if (b.bit == MENUMODE) return mMenuMode ? "\u2715" : "MENU";
        if (!sMobile || mMenuMode) return b.label;
        switch (b.bit) {
            case R: return "ATK";
            case ZR: return "HVY";
            case L: return "GUARD";
            case A: return "DODGE";
            case Y: return "ITEM";
            case B: return "USE";
            case X: return "2H";
            case ZL: return "L-ATK";
            default: return b.label;
        }
    }

    private void pulse(final Button b) {
        pulse(b, 100);
    }

    private void pulse(final Button b, final long ms) {
        if (b == null) return;
        b.pressCount++;
        sendState();
        invalidate();
        mHandler.postDelayed(() -> {
            if (b.pressCount > 0) b.pressCount--;
            sendState();
            invalidate();
        }, ms);
    }

    private void layout(int w, int h) {
        final float u = Math.min(w, h) / 10f;  // layout unit: a tenth of the short side
        mU = u;
        mW = w;
        mH = h;
        float[] p;
        setClassicShapes(!sMobile);
        syncDups();
        if (mMenuMode && !mEditing) layoutMenu(w, h, u);
        else if (sMobile) layoutMobile(w, h, u);
        else {
        // Face buttons, Switch layout (X top, A right, B bottom, Y left).
        float[] f = at("face", w - 3.0f * u, h - 3.0f * u);
        final float fs = sz("face"), fcx = f[0], fcy = f[1], d = 1.45f * u * fs, fb = 1.3f * u * fs;
        final boolean split = (mEditing ? mEditLayout : sLayout).containsKey(SPLIT);
        placeFace(A, "a", split, fcx + d, fcy, fb);
        placeFace(B, "b", split, fcx, fcy + d, fb);
        placeFace(X, "x", split, fcx, fcy - d, fb);
        placeFace(Y, "y", split, fcx - d, fcy, fb);
        p = at("lock", w - 5.6f * u, h - 1.2f * u);
        place(R3, p[0], p[1], 1.3f * u * sz("lock"), 1.3f * u * sz("lock"));
        // Shoulders: ZL / ZR in the top corners, L / R below them.
        final float sw = 2.4f * u, sh = 1.1f * u;
        p = at("zl", 1.7f * u, 1.0f * u);
        place(ZL, p[0], p[1], sw * sz("zl"), sh * sz("zl"));
        p = at("l", 1.7f * u, 2.5f * u);
        place(L, p[0], p[1], sw * sz("l"), sh * sz("l"));
        p = at("zr", w - 1.7f * u, 1.0f * u);
        place(ZR, p[0], p[1], sw * sz("zr"), sh * sz("zr"));
        p = at("r", w - 1.7f * u, 2.5f * u);
        place(R, p[0], p[1], sw * sz("r"), sh * sz("r"));
        // Minus / plus at the top centre.
        p = at("minus", w / 2f - 1.3f * u, 0.9f * u);
        place(MINUS, p[0], p[1], 1.0f * u * sz("minus"), 1.0f * u * sz("minus"));
        p = at("plus", w / 2f + 1.3f * u, 0.9f * u);
        place(PLUS, p[0], p[1], 1.0f * u * sz("plus"), 1.0f * u * sz("plus"));
        // D-pad, bottom, right of the stick.
        p = at("dpad", 6.9f * u, h - 2.0f * u);
        final float dps = sz("dpad"), dcx = p[0], dcy = p[1], ds = 0.95f * u * dps, db = 0.9f * u * dps;
        final boolean dsplit = (mEditing ? mEditLayout : sLayout).containsKey(DSPLIT);
        placeDpad(UP, "up", dsplit, dcx, dcy - ds, db);
        placeDpad(DOWN, "down", dsplit, dcx, dcy + ds, db);
        placeDpad(LEFT, "left", dsplit, dcx - ds, dcy, db);
        placeDpad(RIGHT, "right", dsplit, dcx + ds, dcy, db);
        p = at("l3", 4.7f * u, h - 0.9f * u);
        place(L3, p[0], p[1], 1.0f * u * sz("l3"), 1.0f * u * sz("l3"));
        p = at("cfg", w / 2f, 2.4f * u);
        place(SETTINGS, p[0], p[1], 1.0f * u * sz("cfg"), 1.0f * u * sz("cfg"));
        p = at("menu", w / 2f + 1.6f * u, 2.4f * u);
        place(MENUMODE, p[0], p[1], 1.0f * u * sz("menu"), 1.0f * u * sz("menu"));
        }
        // Copies of buttons: their spot is counted from the screen's centre.
        if (!mMenuMode || mEditing)
            for (Button b : mButtons) {
                if (!b.dup) continue;
                float[] cp = at(b.group, w / 2f, h / 2f), bs = baseUnits(b.bit);
                float cs = sz(b.group);
                b.round = find(b.bit).round;
                b.cx = cp[0];
                b.cy = cp[1];
                b.w = bs[0] * u * cs;
                b.h = bs[1] * u * cs;
            }
        // Stick: resting spot, and the area where a finger grabs it.
        mStickRadius = 1.6f * u * sz("stick");
        mRRadius = 1.05f * u;
        p = at("stick", 2.8f * u, h - 3.0f * u);
        mStickHomeX = p[0];
        mStickHomeY = p[1];
        if (!mStickDyn) {  // a dynamic stick keeps its base under the finger until it is let go
            mStickBaseX = p[0];
            mStickBaseY = p[1];
        }
        mText.setTextSize(0.45f * u);
        mStroke.setStrokeWidth(Math.max(2f, 0.05f * u));
        // Layout editor: Save / Reset / Cancel in the middle of the screen, the size row (- size +) below them.
        final float bw = 3.0f * u, bh = 1.0f * u, gap = 0.4f * u, ty = h * 0.5f;
        for (int i = 0; i < 3; i++) {
            float cx = w / 2f + (i - 1) * (bw + gap);
            mTool[i].set(cx - bw / 2, ty - bh / 2, cx + bw / 2, ty + bh / 2);
        }
        final float sb = 1.0f * u, sy = ty + bh / 2 + 0.35f * u + sb / 2, sx = 2.6f * u;
        mSizeBtn[0].set(w / 2f - sx - sb / 2, sy - sb / 2, w / 2f - sx + sb / 2, sy + sb / 2);
        mSizeBtn[1].set(w / 2f + sx - sb / 2, sy - sb / 2, w / 2f + sx + sb / 2, sy + sb / 2);
        // Second row (above the help line): duplicate / delete the copy / split or join A B X Y / the D-pad.
        final float bw2 = 3.1f * u, gap2 = 0.25f * u, y2 = mTool[0].top - 2.0f * u;
        for (int i = 0; i < 5; i++) {
            float cx = w / 2f + (i - 2.0f) * (bw2 + gap2);
            mTool2[i].set(cx - bw2 / 2, y2 - bh / 2, cx + bw2 / 2, y2 + bh / 2);
        }
        // Combo picker: a grid of 4 x 4 chips (one per button) in the middle of the screen, Create / Cancel under it.
        final float cw = 3.0f * u, ch = 0.9f * u, cg = 0.22f * u;
        final float cl = w / 2f - (4 * cw + 3 * cg) / 2f, ct = h / 2f - (5 * ch + 4 * cg + 1.9f * u) / 2f + 1.0f * u;
        for (int i = 0; i < 20; i++) {
            final float x0 = cl + (i % 4) * (cw + cg), y0 = ct + (i / 4) * (ch + cg);
            if (mChip[i] == null) mChip[i] = new RectF();
            mChip[i].set(x0, y0, x0 + cw, y0 + ch);
        }
        final float by = ct + 5 * (ch + cg) + 0.1f * u;
        mComboOk.set(w / 2f - cw - cg / 2, by, w / 2f - cg / 2, by + ch);
        mComboNo.set(w / 2f + cg / 2, by, w / 2f + cw + cg / 2, by + ch);
    }

    private void placeDpad(int bit, String g, boolean split, float x, float y, float size) {
        Button b = find(bit);
        if (!split) {
            b.group = "dpad";
            place(bit, x, y, size, size);
            return;
        }
        b.group = g;
        float[] p = at(g, x, y);
        float s = size * sz(g);
        place(bit, p[0], p[1], s, s);
    }

    private void placeFace(int bit, String g, boolean split, float x, float y, float size) {
        Button b = find(bit);
        if (!split) {
            b.group = "face";
            place(bit, x, y, size, size);
            return;
        }
        b.group = g;
        float[] p = at(g, x, y);
        float s = size * sz(g);
        place(bit, p[0], p[1], s, s);
    }

    /** Makes the copies of buttons in mButtons match the layout in use (the editor's while editing). */
    private void syncDups() {
        final Map<String, float[]> m = mEditing ? mEditLayout : sLayout;
        List<String> want = new ArrayList<>(), have = new ArrayList<>();
        for (String g : m.keySet())
            if (isDupGroup(g)) want.add(g);
        Collections.sort(want);
        for (Button b : mButtons)
            if (b.dup) have.add(b.group);
        if (want.equals(have)) return;
        for (int i = 0; i < 16; i++)  // fingers on buttons that are about to change
            if (mKind[i] == K_BUTTON) {
                mKind[i] = K_NONE;
                mOn[i] = null;
            }
        for (int i = mButtons.size() - 1; i >= 0; i--)
            if (mButtons.get(i).dup) mButtons.remove(i);
        for (String g : want) {
            final int cm = comboMask(g);
            if (cm != 0) {
                mButtons.add(new Button(comboLabel(g), cm, true, g, true));
                continue;
            }
            Button o = find(dupBit(g));
            if (o != null) mButtons.add(new Button(o.label, o.bit, o.round, g, true));
        }
    }


    /** The action a mobile-style button does, as the name written under it (null: no name). */
    private String actionName(Button b) {
        if (!sMobile || mMenuMode || (b.dup && Integer.bitCount(b.bit) > 1)) return null;
        switch (b.bit) {
            case R: return Strings.t("act_attack");
            case ZR: return Strings.t("act_heavy");
            case L: return Strings.t("act_guard");
            case A: return Strings.t("act_dodge");
            case Y: return Strings.t("act_item");
            case B: return Strings.t("act_use");
            case R3: return Strings.t("act_lock");
            default: return null;
        }
    }

    /** The action's name just under its button, in light type with a dark edge so any skin shows it. */
    private void actionCaption(Canvas c, Button b) {
        final String name = actionName(b);
        if (name == null) return;
        final float old = mText.getTextSize();
        final int oc = mText.getColor();
        final float want = Math.max(9f, mU * 0.30f), avail = Math.max(b.w, 2.2f * mU);
        mText.setTextSize(want);
        final float tw = mText.measureText(name);
        if (tw > avail) mText.setTextSize(want * avail / tw);
        final float ty = b.cy + b.h / 2f + mText.getTextSize() * 0.95f;
        mText.setStyle(Paint.Style.STROKE);
        mText.setStrokeWidth(Math.max(2f, mText.getTextSize() * 0.22f));
        mText.setColor(0xFF000000);
        c.drawText(name, b.cx, ty, mText);
        mText.setStyle(Paint.Style.FILL);
        mText.setColor(0xFFF2E3B3);
        c.drawText(name, b.cx, ty, mText);
        mText.setTextSize(old);
        mText.setColor(oc);
    }

    /** A combo's caption: its buttons by the names the layout shows (ATK, DODGE...), joined with +. */
    private String comboLabel(String group) {
        final String[] keys = group.substring(3, group.lastIndexOf('+')).split("\\.");
        StringBuilder b = new StringBuilder();
        for (String k : keys) {
            String name = k.toUpperCase(Locale.ROOT);
            if (k.equals("su")) name = "MOVE\u2191";
            else if (k.equals("sd")) name = "MOVE\u2193";
            else if (k.equals("sl")) name = "MOVE\u2190";
            else if (k.equals("sr")) name = "MOVE\u2192";
            for (int i = 0; i < DUP_KEYS.length; i++)
                if (DUP_KEYS[i].equals(k)) {
                    Button o = find(DUP_BITS[i]);
                    if (o != null) name = labelOf(o);
                }
            if (b.length() > 0) b.append('+');
            b.append(name);
        }
        return b.toString();
    }

    // ---- layout editor --------------------------------------------------------------------------------------

    private boolean mEditing, mEditTemp, mSavedShown;
    private float mSavedAlpha;
    private Runnable mEditDone;
    private Map<String, float[]> mEditLayout = new HashMap<>();
    private int mDragPointer = -1;
    private String mDragGroup;
    private float mDragX, mDragY;
    private final RectF[] mTool = {new RectF(), new RectF(), new RectF()};  // Save, Reset, Cancel
    private final RectF[] mSizeBtn = {new RectF(), new RectF()};  // smaller, bigger (the selected group)
    private final RectF[] mTool2 = {new RectF(), new RectF(), new RectF(), new RectF(), new RectF()};  // Duplicate, Delete, splits, Combo
    private boolean mComboPick;  // the combo picker is open
    private int mComboMask;      // the buttons ticked in it (DUP_BITS)
    private final RectF[] mChip = new RectF[20];
    private final RectF mComboOk = new RectF(), mComboNo = new RectF();
    private Button mSelButton;  // the button last touched (what Duplicate copies); null for the stick
    private String mSelGroup;  // the group last touched: what - / + resize
    private int mPinchPointer = -1;  // a second finger while a group is held: pinch to resize it
    private float mPinchDist, mPinchSize;

    /** Sets a group's offset in the editor, keeping its size. */
    private void putOffset(String g, float dx, float dy) {
        float[] o = mEditLayout.get(g);
        mEditLayout.put(g, new float[] {dx, dy, o != null && o.length > 2 ? o[2] : 1f});
    }

    /** Sets a group's size in the editor, keeping its offset. */
    private void putSize(String g, float size) {
        float[] o = mEditLayout.get(g);
        size = Math.max(SIZE_MIN, Math.min(SIZE_MAX, Math.round(size * 100f) / 100f));
        mEditLayout.put(g, new float[] {o != null ? o[0] : 0f, o != null ? o[1] : 0f, size});
        relayout();
    }

    private static float distance(MotionEvent e, int a, int b) {
        float dx = e.getX(a) - e.getX(b), dy = e.getY(a) - e.getY(b);
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private void startEdit(boolean temp, Runnable done) {
        mEditTemp = temp;
        mEditDone = done;
        mMenuMode = false;
        releaseAll();
        mEditing = true;
        mComboPick = false;
        mComboMask = 0;
        mSavedShown = mShown;
        mShown = true;
        mSavedAlpha = getAlpha();
        setAlpha(Math.max(0.85f, mSavedAlpha));
        mEditLayout = new HashMap<>();
        for (Map.Entry<String, float[]> e : sLayout.entrySet())
            mEditLayout.put(e.getKey(), e.getValue().clone());
        mDragPointer = -1;
        mDragGroup = null;
        mSelGroup = null;
        mSelButton = null;
        mPinchPointer = -1;
        relayout();
    }

    /** Copies the button last touched (a copy of its own, size and input; dropped next to it). */
    private void duplicateSelected() {
        final Button src = mSelButton;
        if (src == null || mU <= 0) return;
        int count = 0;
        for (String g : mEditLayout.keySet())
            if (isDupGroup(g)) count++;
        if (count >= MAX_DUPS) return;
        final String key = bitKey(src.bit);
        if (key.isEmpty()) return;  // the Port's own buttons (drawer, CFG, MENU) are not copied
        String name = null;
        for (int i = 1; i <= 99 && name == null; i++)
            if (!mEditLayout.containsKey(key + "+" + i)) name = key + "+" + i;
        if (name == null) return;
        final float[] bs = baseUnits(src.bit);
        final float size = Math.max(SIZE_MIN, Math.min(SIZE_MAX, Math.round(src.w / (bs[0] * mU) * 100f) / 100f));
        final float dx = (src.cx - mW / 2f) / mU + (src.cx < mW / 2f ? 1.2f : -1.2f);
        final float dy = (src.cy - mH / 2f) / mU + (src.cy < mH / 2f ? 1.2f : -1.2f);
        mEditLayout.put(name, new float[] {dx, dy, size});
        relayout();
        mSelGroup = name;
        mSelButton = null;
        for (Button b : mButtons)
            if (name.equals(b.group)) mSelButton = b;
    }

    /** Makes a combo of the ticked buttons: dropped to the right of the middle, to be moved where it is wanted. */
    private void createCombo() {
        final int mask = mComboMask;
        mComboPick = false;
        mComboMask = 0;
        if (Integer.bitCount(mask) < 2 || mU <= 0) return;
        if (comboCount() >= MAX_COMBOS) return;
        int count = 0;
        for (String g : mEditLayout.keySet())
            if (isDupGroup(g)) count++;
        if (count >= MAX_DUPS) return;
        final String base = comboBase(mask);
        String name = null;
        for (int i = 1; i <= 99 && name == null; i++)
            if (!mEditLayout.containsKey(base + "+" + i)) name = base + "+" + i;
        if (name == null) return;
        mEditLayout.put(name, new float[] {4.0f, -1.5f, 1f});
        relayout();
        mSelGroup = name;
        mSelButton = null;
        for (Button b : mButtons)
            if (name.equals(b.group)) mSelButton = b;
    }

    /** A touch while the combo picker is open: tick a button, Create or Cancel. */
    private void comboPickTouch(float x, float y) {
        if (mComboOk.contains(x, y)) {
            createCombo();
            return;
        }
        if (mComboNo.contains(x, y)) {
            mComboPick = false;
            mComboMask = 0;
            return;
        }
        for (int i = 0; i < 20; i++)
            if (mChip[i] != null && mChip[i].contains(x, y)) mComboMask ^= COMBO_BITS[i];
    }

    /** The picker, over the editor: the buttons by the names the layout shows, the ticked ones lit. */
    private void drawComboPicker(Canvas c) {
        final float u = mU;
        mFill.setColor(0xD8000000);
        c.drawRect(0, 0, mW, mH, mFill);
        mText.setTextSize(0.4f * u);
        mText.setColor(0xFFFFFFFF);
        final String head = Strings.t("combo_pick");
        c.drawText(head, mW / 2f, mChip[0].top - 0.6f * u - (mText.descent() + mText.ascent()) / 2, mText);
        for (int i = 0; i < 20; i++) {
            final RectF r = mChip[i];
            final boolean on = (mComboMask & COMBO_BITS[i]) != 0;
            mFill.setColor(on ? 0xFFC9A55C : 0xF0242424);
            c.drawRoundRect(r, 0.25f * u, 0.25f * u, mFill);
            c.drawRoundRect(r, 0.25f * u, 0.25f * u, mStroke);
            final Button o = i < DUP_BITS.length ? find(DUP_BITS[i]) : null;
            final String lab = i >= DUP_BITS.length ? Strings.t("combo_move") + " " + new String[] {"\u2191", "\u2193", "\u2190", "\u2192"}[i - DUP_BITS.length]
                    : o != null ? labelOf(o) : DUP_KEYS[i].toUpperCase(Locale.ROOT);
            mText.setColor(on ? 0xFF151515 : 0xFFFFFFFF);
            final float ts = 0.38f * u, avail = r.width() - 0.3f * u;
            mText.setTextSize(ts);
            final float tw = mText.measureText(lab);
            if (tw > avail) mText.setTextSize(ts * avail / tw);
            c.drawText(lab, r.centerX(), r.centerY() - (mText.descent() + mText.ascent()) / 2, mText);
        }
        final boolean ok = Integer.bitCount(mComboMask) >= 2;
        final RectF[] rr = {mComboOk, mComboNo};
        final String[] ll = {Strings.t("combo_make"), Strings.t("cancel")};
        for (int i = 0; i < 2; i++) {
            mFill.setColor(i == 0 ? (ok ? 0xFFC9A55C : 0x90C9A55C) : 0xF0242424);
            c.drawRoundRect(rr[i], 0.25f * u, 0.25f * u, mFill);
            c.drawRoundRect(rr[i], 0.25f * u, 0.25f * u, mStroke);
            mText.setColor(i == 0 ? 0xFF151515 : 0xFFFFFFFF);
            mText.setTextSize(0.4f * u);
            c.drawText(ll[i], rr[i].centerX(), rr[i].centerY() - (mText.descent() + mText.ascent()) / 2, mText);
        }
        mText.setTextSize(0.4f * u);
    }

    private void deleteSelected() {
        if (!isDupGroup(mSelGroup)) return;
        mEditLayout.remove(mSelGroup);
        mSelGroup = null;
        mSelButton = null;
        relayout();
    }

    private void toggleSplit(String flag) {
        if (mEditLayout.containsKey(flag)) mEditLayout.remove(flag);
        else mEditLayout.put(flag, new float[] {0f, 0f, 1f});
        mSelGroup = null;
        mSelButton = null;
        relayout();
    }

    private void endEdit(boolean save) {
        if (!mEditing) return;
        mComboPick = false;
        mComboMask = 0;
        if (save) {
            sLayout = mEditLayout;
            if (!SettingsMenu.writeSetting("touch_layout", formatLayout(mEditLayout)))
                android.util.Log.w("DSRNative", "touch controls: could not save the layout");
        }
        mEditing = false;
        sEditing = false;
        mDragPointer = -1;
        mDragGroup = null;
        setAlpha(mSavedAlpha);
        mShown = mSavedShown;
        if (mEditTemp) {
            InputManager im = (InputManager) mActivity.getSystemService(Context.INPUT_SERVICE);
            if (im != null) im.unregisterInputDeviceListener(this);
            try {
                mActivity.getWindowManager().removeView(this);
            } catch (Exception e) {
                android.util.Log.w("DSRNative", "touch controls: could not remove the editor", e);
            }
        } else {
            relayout();
        }
        Runnable done = mEditDone;
        mEditDone = null;
        if (done != null) done.run();
    }

    private String groupAt(float x, float y) {
        Button b = hit(x, y);
        if (b != null) return b.group;
        float dx = x - mStickBaseX, dy = y - mStickBaseY, r = mStickRadius * 1.1f;
        return dx * dx + dy * dy <= r * r ? "stick" : null;
    }

    private void editTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int i = e.getActionIndex();
                float x = e.getX(i), y = e.getY(i);
                if (mComboPick) {  // the combo picker takes every touch
                    comboPickTouch(x, y);
                    break;
                }
                if (mDragPointer >= 0) {  // a second finger while a group is held: pinch resizes that group
                    int d = e.findPointerIndex(mDragPointer);
                    if (mPinchPointer < 0 && d >= 0 && mDragGroup != null) {
                        mPinchPointer = e.getPointerId(i);
                        mPinchDist = Math.max(1f, distance(e, d, i));
                        mPinchSize = sz(mDragGroup);
                    }
                    break;
                }
                if (mSelGroup != null && mSizeBtn[0].contains(x, y)) {
                    putSize(mSelGroup, sz(mSelGroup) - SIZE_STEP);
                    break;
                }
                if (mSelGroup != null && mSizeBtn[1].contains(x, y)) {
                    putSize(mSelGroup, sz(mSelGroup) + SIZE_STEP);
                    break;
                }
                if (mTool[0].contains(x, y)) {
                    endEdit(true);
                    return;
                }
                if (mTool[1].contains(x, y)) {
                    mEditLayout = new HashMap<>();
                    mSelGroup = null;
                    mSelButton = null;
                    relayout();
                    break;
                }
                if (mTool[2].contains(x, y)) {
                    endEdit(false);
                    return;
                }
                if (mTool2[0].contains(x, y)) {
                    duplicateSelected();
                    break;
                }
                if (mTool2[1].contains(x, y)) {
                    deleteSelected();
                    break;
                }
                if (mTool2[2].contains(x, y)) {
                    if (!sMobile) toggleSplit(SPLIT);
                    break;
                }
                if (mTool2[3].contains(x, y)) {
                    toggleSplit(DSPLIT);
                    break;
                }
                if (mTool2[4].contains(x, y)) {  // new combo: open the picker (3 at most)
                    if (comboCount() < MAX_COMBOS) {
                        mComboPick = true;
                        mComboMask = 0;
                    }
                    break;
                }
                String g = groupAt(x, y);
                if (g != null) {
                    mSelButton = hit(x, y);  // null when it is the stick
                    mDragPointer = e.getPointerId(i);
                    mDragGroup = g;
                    mSelGroup = g;
                    mDragX = x;
                    mDragY = y;
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (mDragPointer < 0) break;
                int i = e.findPointerIndex(mDragPointer);
                if (i < 0) break;
                float x = e.getX(i), y = e.getY(i);
                if (mPinchPointer >= 0) {  // pinching: resize, no move
                    int j = e.findPointerIndex(mPinchPointer);
                    if (j >= 0) putSize(mDragGroup, mPinchSize * distance(e, i, j) / mPinchDist);
                    mDragX = x;
                    mDragY = y;
                    break;
                }
                float[] def = mDefault.get(mDragGroup), cur = mPlaced.get(mDragGroup);
                if (def == null || cur == null || mU <= 0) break;
                // New spot = where it is + the finger's move; kept on screen by layout().
                float nx = cur[0] + (x - mDragX), ny = cur[1] + (y - mDragY);
                putOffset(mDragGroup, (nx - def[0]) / mU, (ny - def[1]) / mU);
                mDragX = x;
                mDragY = y;
                relayout();
                float[] placed = mPlaced.get(mDragGroup);  // clamped: keep the offset where it stopped
                if (placed != null)
                    putOffset(mDragGroup, (placed[0] - def[0]) / mU, (placed[1] - def[1]) / mU);
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int id = e.getPointerId(e.getActionIndex());
                if (id == mPinchPointer) {
                    mPinchPointer = -1;
                    int i = e.findPointerIndex(mDragPointer);  // moving again from where the held finger is
                    if (i >= 0) {
                        mDragX = e.getX(i);
                        mDragY = e.getY(i);
                    }
                }
                if (id == mDragPointer) {
                    mDragPointer = -1;
                    mDragGroup = null;
                    mPinchPointer = -1;
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                mDragPointer = -1;
                mDragGroup = null;
                mPinchPointer = -1;
                break;
            default:
                break;
        }
        invalidate();
    }

    private void drawEditor(Canvas c) {
        final float u = mU;
        String[] labels = {Strings.t("save"), Strings.t("reset"), Strings.t("cancel")};
        float size = mText.getTextSize();
        mText.setTextSize(0.4f * u);
        for (int i = 0; i < 3; i++) {
            RectF r = mTool[i];
            mFill.setColor(i == 0 ? 0xFFC9A55C : 0xF0242424);
            c.drawRoundRect(r, 0.25f * u, 0.25f * u, mFill);
            c.drawRoundRect(r, 0.25f * u, 0.25f * u, mStroke);
            mText.setColor(i == 0 ? 0xFF151515 : 0xFFFFFFFF);
            c.drawText(labels[i], r.centerX(), r.centerY() - (mText.descent() + mText.ascent()) / 2, mText);
        }
        // Second row: duplicate the touched button, delete a copy, split / join A B X Y.
        final boolean split = mEditLayout.containsKey(SPLIT), dsplit = mEditLayout.containsKey(DSPLIT);
        final String[] labels2 = {Strings.t("dup"), Strings.t("dup_del"), Strings.t(split ? "face_join" : "face_split"),
                Strings.t(dsplit ? "dpad_join" : "dpad_split"), Strings.t("combo_new") + " " + comboCount() + "/" + MAX_COMBOS};
        final boolean[] on2 = {mSelButton != null && !bitKey(mSelButton.bit).isEmpty(), isDupGroup(mSelGroup), !sMobile, true, comboCount() < MAX_COMBOS};
        for (int i = 0; i < 5; i++) {
            RectF r = mTool2[i];
            mFill.setColor(on2[i] ? 0xF0242424 : 0x90242424);
            c.drawRoundRect(r, 0.25f * u, 0.25f * u, mFill);
            c.drawRoundRect(r, 0.25f * u, 0.25f * u, mStroke);
            mText.setColor(on2[i] ? 0xFFFFFFFF : 0x80FFFFFF);
            float ts = 0.4f * u, avail = r.width() - 0.4f * u;
            mText.setTextSize(ts);
            float tw0 = mText.measureText(labels2[i]);
            if (tw0 > avail) mText.setTextSize(ts * avail / tw0);
            c.drawText(labels2[i], r.centerX(), r.centerY() - (mText.descent() + mText.ascent()) / 2, mText);
        }
        mText.setTextSize(0.4f * u);
        // Size row: - / + for the selected group, its size between them.
        for (int i = 0; i < 2; i++) {
            RectF r = mSizeBtn[i];
            mFill.setColor(mSelGroup != null ? 0xF0242424 : 0x90242424);
            c.drawRoundRect(r, 0.25f * u, 0.25f * u, mFill);
            c.drawRoundRect(r, 0.25f * u, 0.25f * u, mStroke);
            mText.setColor(mSelGroup != null ? 0xFFFFFFFF : 0x80FFFFFF);
            mText.setTextSize(0.6f * u);
            c.drawText(i == 0 ? "\u2212" : "+", r.centerX(), r.centerY() - (mText.descent() + mText.ascent()) / 2, mText);
        }
        mText.setTextSize(0.38f * u);
        String sizeText = mSelGroup == null ? Strings.t("size_pick")
                : Strings.t("size_of", Math.round(sz(mSelGroup) * 100f));
        float sw2 = mText.measureText(sizeText), scy = mSizeBtn[0].centerY();
        mRect.set(mW / 2f - sw2 / 2 - 0.3f * u, scy - 0.4f * u, mW / 2f + sw2 / 2 + 0.3f * u, scy + 0.4f * u);
        mFill.setColor(0xD0000000);
        c.drawRoundRect(mRect, 0.2f * u, 0.2f * u, mFill);
        mText.setColor(0xFFFFFFFF);
        c.drawText(sizeText, mW / 2f, scy - (mText.descent() + mText.ascent()) / 2, mText);
        String help = Strings.t("edit_help");
        float tw = mText.measureText(help);
        float ty = mTool[0].top - 0.75f * u;
        mRect.set(mW / 2f - tw / 2 - 0.4f * u, ty - 0.45f * u, mW / 2f + tw / 2 + 0.4f * u, ty + 0.45f * u);
        mFill.setColor(0xD0000000);
        c.drawRoundRect(mRect, 0.2f * u, 0.2f * u, mFill);
        mText.setColor(0xFFFFFFFF);
        c.drawText(help, mW / 2f, ty - (mText.descent() + mText.ascent()) / 2, mText);
        if (mComboPick) drawComboPicker(c);
        mText.setTextSize(size);
    }

    // ---- touch ----------------------------------------------------------------------------------------------

    // Second fingers placed while others are down (ACTION_POINTER_DOWN) arrived at wrong places on an OPPO Pad Air
    // (Android 13): their position in that one event was the panel's own, not turned with the screen (finger on
    // the A button at 91%, 70% reported at 18%, 152%), while every later event had it right, so the second button
    // never registered. A new finger's first move is compared with where it came down: when it is far off and one
    // of the three turns of the screen puts the down where the move is, the finger is placed again where it really
    // is, and from then on that turn is applied to every such down at once (sPointerTurn: 1 = 90, 2 = 180, 3 = 270).
    private static int sPointerTurn = 0;
    private final boolean[] mFresh = new boolean[16];
    private final float[] mFreshX = new float[16], mFreshY = new float[16];
    private final long[] mFreshAt = new long[16];

    private float[] turned(int turn, float x, float y) {
        final float w = getWidth(), h = getHeight();
        switch (turn) {
            case 1: return new float[] {y, h - x};
            case 2: return new float[] {w - x, h - y};
            case 3: return new float[] {w - y, x};
            default: return new float[] {x, y};
        }
    }

    // A finger's first move (see sPointerTurn). True when it was placed again.
    private boolean checkFreshPointer(int id, float x, float y) {
        if (id < 0 || id >= 16 || !mFresh[id]) return false;
        mFresh[id] = false;
        if (android.os.SystemClock.uptimeMillis() - mFreshAt[id] > 250) return false;
        final float diag = (float) Math.hypot(getWidth(), getHeight());
        float[] placed = turned(sPointerTurn, mFreshX[id], mFreshY[id]);
        if (Math.hypot(placed[0] - x, placed[1] - y) < 0.12f * diag) return false;
        for (int turn = 1; turn <= 3; turn++) {
            float[] t = turned(turn, mFreshX[id], mFreshY[id]);
            if (Math.hypot(t[0] - x, t[1] - y) < 0.06f * diag) {
                if (turn != sPointerTurn)
                    touchLog("finger " + id + " came down at the wrong place (" + Math.round(100f * mFreshX[id] / getWidth())
                            + "%, " + Math.round(100f * mFreshY[id] / getHeight()) + "%; Android's position turned "
                            + (90 * turn) + " degrees): placed where it is, and such positions are turned from now on");
                sPointerTurn = turn;
                up(id);
                down(id, x, y);
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (mEditing) {
            editTouch(e);
            return true;
        }
        final int action = e.getActionMasked();
        if (edgeSwipe(e)) return true;
        if (!mShown) {
            if (action == MotionEvent.ACTION_DOWN) checkDoubleTap(e.getX(), e.getY());
            return true;
        }
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int i = e.getActionIndex(), id = e.getPointerId(i);
                float x = e.getX(i), y = e.getY(i);
                if (action == MotionEvent.ACTION_POINTER_DOWN && id >= 0 && id < 16) {
                    mFresh[id] = true;
                    mFreshX[id] = x;
                    mFreshY[id] = y;
                    mFreshAt[id] = SystemClock.uptimeMillis();
                    float[] t = turned(sPointerTurn, x, y);
                    x = t[0];
                    y = t[1];
                }
                down(id, x, y);
                break;
            }
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < e.getPointerCount(); i++) {
                    int id = e.getPointerId(i);
                    if (checkFreshPointer(id, e.getX(i), e.getY(i))) continue;
                    move(id, e.getX(i), e.getY(i));
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int i = e.getActionIndex();
                if (e.getPointerId(i) >= 0 && e.getPointerId(i) < 16) mFresh[e.getPointerId(i)] = false;
                up(e.getPointerId(i));
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                break;
            default:
                break;
        }
        sendState();
        invalidate();
        return true;
    }

    // ---- swipe in from the left edge: opens the settings menu ------------------------------------------------------
    // A finger that comes down within EDGE_DP of the left edge and moves right by a sixth of the screen's width
    // (mostly sideways) opens the menu, whatever it was pressing (let go first). Without the touch controls, the
    // same gesture is caught by native code (android_main.cpp, OnInput).
    static final float EDGE_DP = 24f;
    private final boolean[] mEdge = new boolean[16];
    private final float[] mEdgeX = new float[16], mEdgeY = new float[16];

    private boolean edgeSwipe(MotionEvent e) {
        final int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            int i = e.getActionIndex(), id = e.getPointerId(i);
            if (id >= 0 && id < 16) {
                mEdge[id] = e.getX(i) <= EDGE_DP * mDensity;
                mEdgeX[id] = e.getX(i);
                mEdgeY[id] = e.getY(i);
            }
        } else if (action == MotionEvent.ACTION_MOVE) {
            for (int i = 0; i < e.getPointerCount(); i++) {
                int id = e.getPointerId(i);
                if (id < 0 || id >= 16 || !mEdge[id]) continue;
                float dx = e.getX(i) - mEdgeX[id], dy = Math.abs(e.getY(i) - mEdgeY[id]);
                if (dy > 0.5f * Math.max(dx, 1f) && dy > 24 * mDensity) {
                    mEdge[id] = false;  // mostly up or down: not the gesture
                } else if (dx >= getWidth() / 6f) {
                    mEdge[id] = false;
                    android.util.Log.i("DSRNative", "swipe from the left edge: opening the settings menu");
                    releaseAll();
                    sendState();
                    invalidate();
                    SettingsMenu.show(mActivity);
                    return true;
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            int id = e.getPointerId(e.getActionIndex());
            if (id >= 0 && id < 16) mEdge[id] = false;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            java.util.Arrays.fill(mEdge, false);
        }
        return false;
    }

    private void checkDoubleTap(float x, float y) {
        long now = android.os.SystemClock.uptimeMillis();
        float slop = 60 * mDensity;
        if (now - mLastTapTime < 350 && Math.abs(x - mLastTapX) < slop && Math.abs(y - mLastTapY) < slop) {
            mLastTapTime = 0;
            setShown(true);
        } else {
            mLastTapTime = now;
            mLastTapX = x;
            mLastTapY = y;
        }
    }

    private Button hit(float x, float y) {
        float slop = 0.15f * Math.min(getWidth(), getHeight()) / 10f;
        Button best = null;
        float bestDist = Float.MAX_VALUE;
        for (Button b : mButtons)
            if (vis(b) && b.hit(x, y, slop)) {
                float dx = x - b.cx, dy = y - b.cy, dist = dx * dx + dy * dy;
                if (dist < bestDist) {
                    bestDist = dist;
                    best = b;
                }
            }
        return best;
    }

    private void down(int id, float x, float y) {
        if (id < 0 || id >= 16) return;
        mLastX[id] = x;
        mLastY[id] = y;
        Button b = hit(x, y);
        if (b != null && sHaptic) haptic(mActivity);
        if (b != null && b.bit == 0) {  // ••• : opens or closes the drawer
            mKind[id] = K_NONE;
            releaseButtons();
            mMore = !mMore;
        } else if (b != null && b.bit == SETTINGS) {  // the Port's settings menu
            mKind[id] = K_NONE;
            releaseAll();
            SettingsMenu.show(mActivity);
        } else if (b != null && b.bit == MENUMODE) {  // the game's menus: swap the controls, and open the menu
            mKind[id] = K_NONE;
            releaseButtons();  // the character keeps walking
            mMenuMode = !mMenuMode;
            mMenuDepth = 0;
            mMenuBacks = 0;
            mMore = false;
            relayout();
            if (mMenuMode) pulse(find(PLUS));  // + opens the game's menu (leaving the mode sends nothing)
        } else if (b != null && sMobile && !mMenuMode && b.bit == L) {  // guard: a tap is the parry, holding blocks
            mKind[id] = K_GUARD;
            mOn[id] = b;
            mGuarding[id] = false;
            final Runnable r = () -> {
                mHoldRun[id] = null;
                if (mKind[id] == K_GUARD && mOn[id] == b && !mGuarding[id]) {
                    mGuarding[id] = true;
                    b.pressCount++;
                    sendState();
                    invalidate();
                }
            };
            mHoldRun[id] = r;
            mHandler.postDelayed(r, GUARD_HOLD_MS);
        } else if (b != null && sMobile && !mMenuMode && b.bit == Y) {  // item: tap uses it, a swipe changes the slot
            mKind[id] = K_ITEM;
            mOn[id] = b;
            mStartX[id] = x;
            mStartY[id] = y;
            mSwiped[id] = false;
        } else if (b != null && sMobile && !mMenuMode && b.bit == ZR) {
            // heavy attack: a swipe up grabs the weapon with two hands; otherwise it is the heavy attack (a tap is
            // pressed when the finger lifts, a finger that stays is pressed and held after HEAVY_COMMIT_MS)
            mKind[id] = K_HEAVY;
            mOn[id] = b;
            mStartX[id] = x;
            mStartY[id] = y;
            mSwiped[id] = false;
            mHeavyOn[id] = false;
            final Runnable r = () -> {
                mHoldRun[id] = null;
                if (mKind[id] == K_HEAVY && mOn[id] == b && !mSwiped[id] && !mHeavyOn[id]) {
                    mHeavyOn[id] = true;
                    b.pressCount++;
                    sendState();
                    invalidate();
                }
            };
            mHoldRun[id] = r;
            mHandler.postDelayed(r, HEAVY_COMMIT_MS);
        } else if (b != null) {
            mKind[id] = K_BUTTON;
            mOn[id] = b;
            b.pressCount++;
            if (mMenuMode && !mEditing) menuStep(b.bit);
        } else if (mStickPointer < 0 && sDynStick && x < getWidth() * 0.5f) {  // dynamic: the stick starts here
            final float m = mStickRadius;
            mStickBaseX = Math.max(m, Math.min(getWidth() - m, x));
            mStickBaseY = Math.max(m, Math.min(getHeight() - m, y));
            mStickDyn = true;
            mKind[id] = K_STICK;
            mStickPointer = id;
            mStickX = x;
            mStickY = y;
        } else if (mStickPointer < 0 && onStick(x, y)) {
            mKind[id] = K_STICK;
            mStickPointer = id;
            mStickX = x;
            mStickY = y;
        } else if (mRStickPointer < 0 && x > getWidth() * 0.5f) {
            mKind[id] = K_RSTICK;
            mRStickPointer = id;
            mRBaseX = mRX = x;
            mRBaseY = mRY = y;
            mRLastMove = android.os.SystemClock.uptimeMillis();
            mRLastFrameNs = 0;
            android.view.Choreographer.getInstance().removeFrameCallback(mRecenter);
            android.view.Choreographer.getInstance().postFrameCallback(mRecenter);
        } else {
            mKind[id] = K_NONE;
        }
    }

    // ---- menu mode: leaves by itself when the game's menu is left --------------------------------------------------
    // The game gives no "menu open" signal, so the steps are counted: B goes one level in (equipment list, item
    // list), A goes one back, and A at the first level (or + again) closes the game's menu, so the controls return
    // to how they were. Three A in a row always close it (the menus are three levels deep at most).
    private static final int MENU_MAX_DEPTH = 3;
    private int mMenuDepth, mMenuBacks;

    private void menuStep(int bit) {
        if (bit == B) {
            mMenuDepth = Math.min(MENU_MAX_DEPTH, mMenuDepth + 1);
            mMenuBacks = 0;
        } else if (bit == A) {
            mMenuBacks++;
            if (mMenuDepth > 0 && mMenuBacks < MENU_MAX_DEPTH) {
                mMenuDepth--;
                return;
            }
            leaveMenuSoon();
        } else if (bit == PLUS) {
            leaveMenuSoon();
        } else {
            mMenuBacks = 0;
        }
    }

    /** The press that closes the game's menu is sent first; the normal controls come back a moment later. */
    private void leaveMenuSoon() {
        mHandler.postDelayed(() -> {
            if (!mMenuMode) return;
            releaseButtons();
            mMenuMode = false;
            mMore = false;
            relayout();
            invalidate();
        }, 180);
    }

    private boolean onStick(float x, float y) {
        float dx = x - mStickBaseX, dy = y - mStickBaseY, r = mStickRadius * 1.5f;
        return dx * dx + dy * dy <= r * r;
    }

    private void move(int id, float x, float y) {
        if (id < 0 || id >= 16) return;
        switch (mKind[id]) {
            case K_BUTTON: {  // slide between buttons (e.g. across the face buttons)
                Button b = hit(x, y);
                if (b != mOn[id]) {
                    cancelHold(id);
                    if (mOn[id] != null) mOn[id].pressCount--;
                    mOn[id] = b;
                    if (b != null) b.pressCount++;
                    if (b != null && b.pressCount == 1 && sHaptic) haptic(mActivity);
                }
                break;
            }
            case K_HEAVY: {
                float dx = x - mStartX[id], dy = y - mStartY[id];
                // swipe up before the heavy attack was pressed: two hands (X), and no heavy attack
                if (!mSwiped[id] && !mHeavyOn[id] && dy < -0.4f * mU && -dy > Math.abs(dx)) {
                    mSwiped[id] = true;
                    cancelHold(id);
                    touchLog("two hands: swipe up on the heavy attack");
                    pulse(find(X), 160);
                }
                break;
            }
            case K_ITEM: {
                float dx = x - mStartX[id], dy = y - mStartY[id];
                if (!mSwiped[id] && Math.max(Math.abs(dx), Math.abs(dy)) > 0.7f * mU) {
                    mSwiped[id] = true;
                    pulse(find(Math.abs(dx) > Math.abs(dy) ? (dx > 0 ? RIGHT : LEFT) : (dy > 0 ? DOWN : UP)));
                }
                break;
            }
            case K_STICK:
                mStickX = x;
                mStickY = y;
                break;
            case K_RSTICK: {
                if (x != mRX || y != mRY) mRLastMove = android.os.SystemClock.uptimeMillis();
                mRX = x;
                mRY = y;
                float dx = x - mRBaseX, dy = y - mRBaseY, len = (float) Math.sqrt(dx * dx + dy * dy);
                if (len > mRRadius) {  // the base follows the finger
                    mRBaseX = x - dx / len * mRRadius;
                    mRBaseY = y - dy / len * mRRadius;
                }
                break;
            }
            default:
                break;
        }
        mLastX[id] = x;
        mLastY[id] = y;
    }

    /** A dynamic stick that is let go goes back to where the layout puts it. */
    private void endDynStick() {
        if (!mStickDyn) return;
        mStickDyn = false;
        mStickBaseX = mStickHomeX;
        mStickBaseY = mStickHomeY;
    }

    private void up(int id) {
        if (id < 0 || id >= 16) return;
        cancelHold(id);
        if (mKind[id] == K_BUTTON && mOn[id] != null) mOn[id].pressCount--;
        if (mKind[id] == K_GUARD) {
            if (mGuarding[id] && mOn[id] != null) mOn[id].pressCount--;  // was blocking: lower the guard
            else pulse(find(ZL));  // a tap: the parry
            mGuarding[id] = false;
        }
        if (mKind[id] == K_ITEM && !mSwiped[id]) pulse(find(Y));
        if (mKind[id] == K_HEAVY) {
            if (mHeavyOn[id] && mOn[id] != null) mOn[id].pressCount--;  // was held: let go
            else if (!mSwiped[id] && mOn[id] != null) {
                // a quick swipe up that ended before a move event was seen is still two hands
                if (mLastY[id] - mStartY[id] < -0.4f * mU && mStartY[id] - mLastY[id] > Math.abs(mLastX[id] - mStartX[id])) {
                    touchLog("two hands: swipe up on the heavy attack (at lift)");
                    pulse(find(X), 160);
                } else {
                    pulse(mOn[id]);   // a quick tap: the heavy attack
                }
            }
            mHeavyOn[id] = false;
        }
        if (mKind[id] == K_STICK) {
            mStickPointer = -1;
            endDynStick();
            stickIdleFromNow();
        }
        if (mKind[id] == K_RSTICK) mRStickPointer = -1;
        mKind[id] = K_NONE;
        mOn[id] = null;
    }

    private void sendState() {
        int bits = 0;
        for (Button b : mButtons)
            if (b.pressCount > 0) bits |= b.bit;
        final int pushed = bits & STICK_BITS;  // a combo's stick directions: not buttons
        bits &= ~STICK_BITS;
        float lx = 0, ly = 0;
        if (mStickPointer >= 0) {
            float dx = mStickX - mStickBaseX, dy = mStickY - mStickBaseY;
            float len = (float) Math.sqrt(dx * dx + dy * dy);
            if (len > mStickRadius) {  // past the edge: full tilt in that direction
                dx = dx / len * mStickRadius;
                dy = dy / len * mStickRadius;
            }
            lx = dx / mStickRadius;
            ly = -dy / mStickRadius;
            if (Math.abs(lx) < 0.08f && Math.abs(ly) < 0.08f) lx = ly = 0;
        }
        if ((pushed & S_UP) != 0) ly = 1f;
        else if ((pushed & S_DOWN) != 0) ly = -1f;
        if ((pushed & S_LEFT) != 0) lx = -1f;
        else if ((pushed & S_RIGHT) != 0) lx = 1f;
        float rx = 0, ry = 0;
        if (mRStickPointer >= 0) {
            // Full tilt at 1 / speed of the ring's radius (speed 1: at the edge).
            float reach = mRRadius / mCameraSpeed;
            rx = Math.max(-1f, Math.min(1f, (mRX - mRBaseX) / reach));
            ry = Math.max(-1f, Math.min(1f, -(mRY - mRBaseY) / reach));
            if (Math.abs(rx) < 0.06f && Math.abs(ry) < 0.06f) rx = ry = 0;
        }
        nativeState(bits, lx, ly, rx, ry);
    }

    // ---- skin: vector icons for the mobile style's buttons ---------------------------------------------------

    private static boolean hasSkin(Button b) {
        switch (b.bit) {
            case R: case ZR: case L: case A: case B: case Y: case R3: case SETTINGS: case MENUMODE:
            case UP: case DOWN: case LEFT: case RIGHT:
                return true;
            default:
                return false;
        }
    }

    private void line(Canvas c, float x1, float y1, float x2, float y2) {
        c.drawLine(x1, y1, x2, y2, mIcon);
    }

    /** A small arrow head at (x, y) pointing along (dx, dy), for the swipe hints. */
    private void chevron(Canvas c, float x, float y, float dx, float dy, float r) {
        final float tx = x + dx * r, ty = y + dy * r, bx = x - dx * r, by = y - dy * r, px = -dy * r, py = dx * r;
        line(c, bx + px, by + py, tx, ty);
        line(c, bx - px, by - py, tx, ty);
    }

    private void caption(Canvas c, String t, float x, float y, float size, boolean on) {
        final float old = mText.getTextSize();
        final int oc = mText.getColor();
        mText.setTextSize(size);
        mText.setColor(on ? 0xFF000000 : 0xFFF2E3B3);
        c.drawText(t, x, y, mText);
        mText.setTextSize(old);
        mText.setColor(oc);
    }

    private final Paint mSoul = new Paint(Paint.ANTI_ALIAS_FLAG);

    /**
     * A mobile-style button: its Dark Souls icon (SoulsIcons), a caption under it where the button has gestures, and
     * the swipe hints (the chevrons) the item and heavy-attack buttons have.
     */
    private void drawSkin(Canvas c, Button b, boolean on) {
        final float x = b.cx, y = b.cy, cap = Math.max(8f, b.w * 0.115f);
        if (mMenuMode && menuIconName(b.bit) != null) {
            SoulsIcons.draw(c, menuIconName(b.bit), x, y, Math.min(b.w, b.h) * 0.78f, on, mSoul);
            return;
        }
        mIcon.setColor(on ? 0xFF000000 : 0xFFF2E3B3);  // chevrons and captions
        mIcon.setStyle(Paint.Style.STROKE);
        mIcon.setStrokeWidth(Math.max(2f, b.w * 0.06f));
        final boolean captioned = false;  // the action names are drawn under the buttons (actionCaption)
        final float size = b.w * (captioned ? 0.60f : 0.70f), iy = captioned ? y - b.w * 0.07f : y;
        switch (b.bit) {
            case R:  // attack
                SoulsIcons.draw(c, "attack", x, y, size * 1.12f, on, mSoul);
                break;
            case ZR:  // heavy attack; swipe up = two hands
                SoulsIcons.draw(c, "heavy", x, iy, size * 1.08f, on, mSoul);
                mIcon.setAlpha(150);
                mIcon.setStrokeWidth(Math.max(2f, b.w * 0.04f));
                chevron(c, x, y - b.w * 0.38f, 0f, -1f, b.w * 0.055f);
                break;
            case L:  // guard; tap = parry, hold = block
                SoulsIcons.draw(c, "guard", x, iy, size, on, mSoul);
                break;
            case A:  // dodge; tap = roll, hold = run
                SoulsIcons.draw(c, "dodge", x, iy, size * 1.05f, on, mSoul);
                break;
            case B:  // use / interact
                SoulsIcons.draw(c, "use", x, y, size, on, mSoul);
                break;
            case Y: {  // item: tap = use, swipes = d-pad (up spell, down item, right weapon, left shield)
                SoulsIcons.draw(c, "item", x, y, size * 0.92f, on, mSoul);
                mIcon.setAlpha(150);
                mIcon.setStrokeWidth(Math.max(2f, b.w * 0.04f));
                final float g = b.w * 0.40f, r = b.w * 0.055f;
                chevron(c, x - g, y, -1f, 0f, r);
                chevron(c, x + g, y, 1f, 0f, r);
                chevron(c, x, y - g, 0f, -1f, r);
                chevron(c, x, y + g, 0f, 1f, r);
                break;
            }
            case R3:  // lock on
                SoulsIcons.draw(c, "lock", x, y, size * 0.95f, on, mSoul);
                break;
            case SETTINGS:  // the Port's settings
                SoulsIcons.draw(c, "cfg", x, y, size * 0.95f, on, mSoul);
                break;
            case MENUMODE:  // the game's menus
                SoulsIcons.draw(c, "menu", x, y, size * 1.0f, on, mSoul);
                break;
            case UP: case DOWN: case LEFT: case RIGHT:  // the d-pad (spell, item, right and left hand)
                SoulsIcons.draw(c, menuIconName(b.bit), x, y, b.w * 0.80f, on, mSoul);
                break;
            default:
                break;
        }
    }

    // ---- drawing --------------------------------------------------------------------------------------------

    private final Paint mBitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final LightingColorFilter mPressedFilter = new LightingColorFilter(0xFFFFFFFF, 0x00383838);
    private final RectF mDst = new RectF();

    /**
     * Draws a skin image fitted into a w x h box at (cx, cy), keeping its proportions; brighter when pressed and the
     * skin has no _lit image. False if the skin has no such image (the plain shape is drawn instead).
     */
    private boolean drawSkin(Canvas c, Map<String, Bitmap> skin, String name, boolean on, float cx, float cy, float w,
            float h, int alpha) {
        Bitmap bm = on ? skin.get(name + "_lit") : null;
        boolean brighten = false;
        if (bm == null) {
            bm = skin.get(name);
            brighten = on;
        }
        if (bm == null) return false;
        float s = Math.min(w / bm.getWidth(), h / bm.getHeight());
        float dw = bm.getWidth() * s, dh = bm.getHeight() * s;
        mDst.set(cx - dw / 2, cy - dh / 2, cx + dw / 2, cy + dh / 2);
        mBitmapPaint.setAlpha(alpha);
        mBitmapPaint.setColorFilter(brighten ? mPressedFilter : null);
        c.drawBitmap(bm, null, mDst, mBitmapPaint);
        return true;
    }

    /** The vector icon of a button in the menu mode, null for those that keep the pack's picture. */
    private static String menuIconName(int bit) {
        switch (bit) {
            case UP: return "m_up";
            case DOWN: return "m_down";
            case LEFT: return "m_left";
            case RIGHT: return "m_right";
            case A: return "m_back";
            case B: return "m_ok";
            case X: return "m_x";
            case Y: return "m_y";
            case L: return "m_l";
            case R: return "m_r";
            default: return null;
        }
    }

    /** Menu mode: what A and B do in the game's menus, under their pictures (the pack's A and B show combat icons). */
    /** The names of a combo's buttons in small type over the bottom of its picture (all combos share one picture). */
    private void comboCaption(Canvas c, Button b) {
        final String lab = labelOf(b);
        final float size = mText.getTextSize();
        mText.setTextSize(size * Math.max(0.3f, Math.min(0.55f, 3.6f / lab.length())));
        final float ty = b.cy + b.w * 0.27f - (mText.descent() + mText.ascent()) / 2;
        mText.setColor(0xFF000000);
        c.drawText(lab, b.cx + 1.5f, ty + 1.5f, mText);
        mText.setColor(0xFFFFFFFF);
        c.drawText(lab, b.cx, ty, mText);
        mText.setTextSize(size);
    }

    private void menuCaption(Canvas c, Button b) {
        final String key = b.bit == B ? "menu_ok" : b.bit == A ? "menu_back" : b.bit == X ? "menu_x" : b.bit == Y ? "menu_y" : null;
        if (key == null) return;
        final float size = mText.getTextSize();
        mText.setTextSize(size * 0.62f);
        mText.setColor(0xFFF2E3B3);
        c.drawText(Strings.t(key), b.cx, b.cy + b.h / 2 + size * 0.75f, mText);
        mText.setTextSize(size);
    }

    @Override
    protected void onDraw(Canvas c) {
        if (!mShown) return;
        if (mEditing) c.drawColor(0x50000000);
        final Map<String, Bitmap> skin = sSkin;
        // Stick (the knob stays inside the ring), also in the menu mode: the character can be moved meanwhile.
        final float bx = mStickBaseX, by = mStickBaseY;
        final boolean stickSel = mEditing && ("stick".equals(mDragGroup) || "stick".equals(mSelGroup));
        final float stickA = stickAlpha();
        final int sl = stickA < 0.999f ? c.saveLayerAlpha(0, 0, getWidth(), getHeight(), Math.round(255 * stickA)) : -1;
        if (stickSel || !drawSkin(c, skin, "stick_base", mStickPointer >= 0, bx, by, 2 * mStickRadius,
                2 * mStickRadius, 255)) {
            mFill.setColor(stickSel ? 0xA0C9A55C : 0x40000000);
            c.drawCircle(bx, by, mStickRadius, mFill);
            c.drawCircle(bx, by, mStickRadius, mStroke);
        }
        float kx = bx, ky = by;
        if (mStickPointer >= 0) {
            float dx = mStickX - bx, dy = mStickY - by, len = (float) Math.sqrt(dx * dx + dy * dy);
            if (len > mStickRadius) {
                dx = dx / len * mStickRadius;
                dy = dy / len * mStickRadius;
            }
            kx = bx + dx;
            ky = by + dy;
        }
        if (!drawSkin(c, skin, "stick_nub", mStickPointer >= 0, kx, ky, mStickRadius, mStickRadius, 255)) {
            mFill.setColor(mStickPointer >= 0 ? 0xA0FFFFFF : 0x60FFFFFF);
            c.drawCircle(kx, ky, mStickRadius * 0.45f, mFill);
        }
        if (sl >= 0) c.restoreToCount(sl);
        // Camera stick, only while touched, faint: 10% opaque on screen (whatever touch_opacity is).
        if (mRStickPointer >= 0) {
            final int a = Math.max(1, Math.min(255, Math.round(255 * 0.10f / Math.max(0.1f, getAlpha()))));
            // A skin's camera ring is an image of its own: shown at 40% (the plain one, a faint outline, at 10%).
            final int sa = Math.max(1, Math.min(255, Math.round(255 * 0.40f / Math.max(0.1f, getAlpha()))));
            if (!drawSkin(c, skin, "ring", false, mRBaseX, mRBaseY, 2 * mRRadius, 2 * mRRadius, sa)) {
                mFill.setColor(a << 24);
                c.drawCircle(mRBaseX, mRBaseY, mRRadius, mFill);
                mStroke.setAlpha(a);
                c.drawCircle(mRBaseX, mRBaseY, mRRadius, mStroke);
                mStroke.setAlpha(0xFF);
            }
            float dx = mRX - mRBaseX, dy = mRY - mRBaseY, len = (float) Math.sqrt(dx * dx + dy * dy);
            if (len > mRRadius) {
                dx = dx / len * mRRadius;
                dy = dy / len * mRRadius;
            }
            if (!drawSkin(c, skin, "stick_nub", true, mRBaseX + dx, mRBaseY + dy, mRRadius, mRRadius, sa)) {
                mFill.setColor((a << 24) | 0xFFFFFF);
                c.drawCircle(mRBaseX + dx, mRBaseY + dy, mRRadius * 0.45f, mFill);
            }
        }
        // Buttons.
        for (Button b : mButtons) {
            if (!vis(b)) continue;
            actionCaption(c, b);
            boolean on = b.pressCount > 0 || (b.bit == 0 && mMore);
            boolean sel = mEditing && (b.group.equals(mDragGroup) || b.group.equals(mSelGroup));
            // The vector Souls icons (SoulsIcons) draw the mobile layout's actions; every other button (the menu mode's
            // d-pad, A / B / X / Y, shoulders, - / +, the classic layout) takes its picture from the skin pack.
            final boolean menuVec = mMenuMode && !mEditing && sVector && menuIconName(b.bit) != null;
            // The Port's own buttons (cfg, menu) use the pack's pictures when it has them (Flame Stone); the menu
            // button shows the text X while the menu mode is on.
            final String sn = b.bit == MENUMODE && mMenuMode ? "" : skinName(b.bit);
            final boolean packOwn = (b.bit == SETTINGS || b.bit == MENUMODE) && skin.containsKey(sn);
            final boolean vec = menuVec || (sMobile && hasSkin(b) && (sVector ? !mMenuMode
                    : ((b.bit == SETTINGS || (b.bit == MENUMODE && !mMenuMode)) && !packOwn)));
            if (!sel && !vec && drawSkin(c, skin, sn, on, b.cx, b.cy, b.w, b.round ? b.w : b.h, 255)) {
                if (mMenuMode) menuCaption(c, b);
                else if (b.dup && Integer.bitCount(b.bit) > 1) comboCaption(c, b);
                continue;
            }
            mFill.setColor(sel ? 0xC0C9A55C : on ? 0x90FFFFFF : 0x50000000);
            if (vec) mStroke.setColor(0xFFC9A55C);  // skin: gold ring, icon inside
            if (b.round) {
                c.drawCircle(b.cx, b.cy, b.w / 2, mFill);
                c.drawCircle(b.cx, b.cy, b.w / 2, mStroke);
            } else {
                mRect.set(b.cx - b.w / 2, b.cy - b.h / 2, b.cx + b.w / 2, b.cy + b.h / 2);
                float r = Math.min(b.w, b.h) * 0.3f;
                c.drawRoundRect(mRect, r, r, mFill);
                c.drawRoundRect(mRect, r, r, mStroke);
            }
            if (vec) mStroke.setColor(0xFFFFFFFF);
            if (vec) {
                drawSkin(c, b, on);
            } else {
                mText.setColor(on ? 0xFF000000 : 0xFFFFFFFF);
                float size = mText.getTextSize();
                final String lab = labelOf(b);
                if (b.dup && Integer.bitCount(b.bit) > 1) mText.setTextSize(size * Math.max(0.3f, Math.min(0.62f, 4.2f / lab.length())));
                else if (lab.length() > 2) mText.setTextSize(size * (lab.length() > 3 ? 0.62f : 0.7f));
                c.drawText(lab, b.cx, b.cy - (mText.descent() + mText.ascent()) / 2, mText);
                mText.setTextSize(size);
            }
        }
        if (mEditing) drawEditor(c);
    }

    private static void clearGpuQuads() {
        try {
            nativeQuads(null, 0, 1, 1);
        } catch (Throwable ignored) {
        }
    }
}
