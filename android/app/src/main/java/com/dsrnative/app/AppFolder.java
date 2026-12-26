package com.dsrnative.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Environment;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The app folder (issue #164): where saves, settings, the cache, logs, mods, cheats, drivers and (by default) the
 * game files are kept. It used to be Download/DSRNative only, a folder cleaners and file managers like to empty.
 * The player chooses it: on the first start of this version (Download/DSRNative found: select a folder, the
 * system folder, or keep Downloads; not found: select a folder or the system folder), and later with Settings >
 * "Choose another app folder". When it changes, the files are MOVED there (never left behind or deleted before
 * they are safely in the new folder). The choice lives in the app's preferences (settings.txt is inside the
 * folder). Native code waits for appDir() before it starts the game.
 */
final class AppFolder {
    private AppFolder() {}

    static final int REQ_APP_FOLDER = 4108;
    private static final String PREFS = "app_folder", KEY_DIR = "dir", KEY_PENDING = "pending";
    private static final String TAG = "DSRNative";

    // The folder in use; null while the player chooses it or its files are being moved (read by native code).
    private static volatile String sDir;
    private static String sPending;          // set from the menu: moved there at the next start
    private static String sMissing;          // the folder chosen before, when it cannot be reached
    private static boolean sAsked, sPickFromMenu;
    private static volatile boolean sBusy;   // files being moved (a new activity must not ask again meanwhile)
    private static AlertDialog sDialog;

    static String appDir() {
        return sDir;
    }

    static String downloadsDir() {
        return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "DSRNative")
                .getPath();
    }

    /** Android/data/com.dsrnative.app/files: removed with the app when it is uninstalled. */
    static String systemDir(Context c) {
        File f = c.getExternalFilesDir(null);
        if (f == null) f = new File(Environment.getExternalStorageDirectory(), "Android/data/" + c.getPackageName() + "/files");
        return f.getPath();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Before the native activity starts its thread: the folder, if it is known and nothing is to be moved. */
    static void init(Context c) {
        if (sBusy) return;
        SharedPreferences p = prefs(c);
        String dir = p.getString(KEY_DIR, null);
        sPending = p.getString(KEY_PENDING, null);
        sMissing = null;
        sAsked = false;
        if (dir != null && sPending == null) {
            File f = new File(dir);
            if (f.isDirectory() || dir.equals(systemDir(c))) {
                sDir = dir;
                Log("app folder: " + dir);
                return;
            }
            sMissing = dir;  // an SD card not inserted? asked again
        }
        sDir = null;
    }

    /** The folder whose files are moved when another is chosen: in use, else wherever the app kept them. */
    private static String currentDir(Context c) {
        String dir = prefs(c).getString(KEY_DIR, null);
        if (dir != null && new File(dir).isDirectory()) return dir;
        if (new File(downloadsDir()).isDirectory()) return downloadsDir();
        String sys = systemDir(c);
        if (new File(sys, "settings.txt").isFile() || new File(sys, "save").isDirectory()) return sys;
        return null;
    }

    /** After the storage access question was answered (storage 1 granted, 2 refused). */
    static void afterStorage(Activity a, int storage) {
        if (sDir != null || sAsked) return;
        sAsked = true;
        if (sPending != null) {  // chosen in the menu: moved now, before the game opens any of its files
            String to = sPending, from = currentDir(a);
            prefs(a).edit().remove(KEY_PENDING).apply();
            sPending = null;
            moveTo(a, from, to, false);
            return;
        }
        if (storage != 1) {  // without "All files access" only the system folder: asked once access is given
            new File(systemDir(a)).mkdirs();
            sDir = systemDir(a);
            Log("app folder: " + sDir + " (no storage access: asked once it is given)");
            return;
        }
        ask(a);
    }

    private static void ask(final Activity a) {
        final int lang = lang(a);
        final boolean existing = new File(downloadsDir()).isDirectory();
        String msg = Strings.tl(lang, existing ? "af_existing" : "af_new", systemDir(a));
        if (sMissing != null) msg = Strings.tl(lang, "af_missing", sMissing) + "\n\n" + msg;
        AlertDialog.Builder b = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(Strings.tl(lang, "af_title"))
                .setMessage(msg)
                .setCancelable(false)
                .setPositiveButton(Strings.tl(lang, "af_pick"), (d, w) -> pick(a, false))
                .setNegativeButton(Strings.tl(lang, "af_system"), (d, w) -> moveTo(a, currentDir(a), systemDir(a), true));
        if (existing)
            b.setNeutralButton(Strings.tl(lang, "af_downloads"), (d, w) -> use(a, downloadsDir()));
        sDialog = b.create();
        GameActivity.showImmersive(sDialog);
    }

    /**
     * Settings > Choose another app folder: the same three choices as on the first start (Select folder / Use
     * system folder / Continue using Downloads). A folder other than the one in use is confirmed, then the files are
     * moved at the next start (fromMenu).
     */
    static void askFromMenu(final Activity a) {
        final int lang = lang(a);
        String cur = sDir != null ? sDir : currentDir(a);
        AlertDialog d = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(Strings.tl(lang, "af_title"))
                .setMessage(Strings.tl(lang, "af_menu_msg", cur == null ? systemDir(a) : cur, systemDir(a)))
                .setCancelable(true)
                .setPositiveButton(Strings.tl(lang, "af_pick"), (dd, w) -> pick(a, true))
                .setNegativeButton(Strings.tl(lang, "af_system"), (dd, w) -> fromMenu(a, systemDir(a)))
                .setNeutralButton(Strings.tl(lang, cur != null && same(cur, downloadsDir()) ? "af_downloads"
                        : "af_downloads_move"), (dd, w) -> fromMenu(a, downloadsDir()))
                .create();
        GameActivity.showImmersive(d);
    }

    /** The system folder picker; the result comes to onPicked. */
    static void pick(Activity a, boolean fromMenu) {
        sPickFromMenu = fromMenu;
        try {
            a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_APP_FOLDER);
        } catch (Exception e) {
            int lang = lang(a);
            AlertDialog d = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(Strings.tl(lang, "no_fm_t"))
                    .setMessage(Strings.tl(lang, "no_fm"))
                    .setPositiveButton(android.R.string.ok, (dd, w) -> {
                        if (!fromMenu) ask(a);
                    })
                    .setCancelable(false)
                    .create();
            GameActivity.showImmersive(d);
        }
    }

    /** ACTION_OPEN_DOCUMENT_TREE answered (null: nothing chosen). */
    static void onPicked(Activity a, android.net.Uri uri) {
        final boolean fromMenu = sPickFromMenu;
        sPickFromMenu = false;
        String path = uri == null ? null : SettingsMenu.treeToPath(uri);
        if (path == null) {
            if (!fromMenu) ask(a);
            return;
        }
        // A folder of its own inside the one chosen (an SD card's root, Documents, ...), unless it is one already.
        File f = new File(path);
        if (!f.getName().equals("DSRNative") && !new File(f, "settings.txt").isFile()) f = new File(f, "DSRNative");
        String to = f.getPath();
        if (fromMenu) {
            fromMenu(a, to);
            return;
        }
        moveTo(a, currentDir(a), to, true);
    }

    /** Settings > Choose another app folder: confirmed, then moved at the next start (no file is open then). */
    private static void fromMenu(final Activity a, final String to) {
        final int lang = lang(a);
        String cur = sDir == null ? currentDir(a) : sDir;
        if (cur != null && same(cur, to)) return;  // the folder in use: nothing to do
        String why = checkTarget(a, cur, to);
        if (why != null) {
            popup(a, Strings.tl(lang, "af_failed_t"), Strings.tl(lang, "af_failed", to, why, cur), null);
            return;
        }
        AlertDialog d = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(Strings.tl(lang, "af_restart_t"))
                .setMessage(Strings.tl(lang, "af_restart", to))
                .setPositiveButton(Strings.tl(lang, "af_close_move"), (dd, w) -> {
                    prefs(a).edit().putString(KEY_PENDING, to).commit();
                    Log("app folder: moved to " + to + " at the next start");
                    SettingsMenu.exitApp(a);
                })
                .setNegativeButton(Strings.tl(lang, "cancel"), null)
                .create();
        GameActivity.showImmersive(d);
    }

    private static void use(Activity a, String dir) {
        new File(dir).mkdirs();
        prefs(a).edit().putString(KEY_DIR, dir).commit();
        Log("app folder chosen: " + dir);
        sDir = dir;
    }

    private static boolean same(String x, String y) {
        try {
            return new File(x).getCanonicalPath().equals(new File(y).getCanonicalPath());
        } catch (IOException e) {
            return x.equals(y);
        }
    }

    private static boolean inside(String child, String parent) {
        try {
            String c = new File(child).getCanonicalPath() + "/", p = new File(parent).getCanonicalPath() + "/";
            return c.startsWith(p);
        } catch (IOException e) {
            return false;
        }
    }

    /** Why the files cannot go to `to` (localised), or null. */
    private static String checkTarget(Activity a, String from, String to) {
        int lang = lang(a);
        if (from != null && !same(from, to) && (inside(to, from) || inside(from, to))) return Strings.tl(lang, "af_inside");
        File t = new File(to);
        t.mkdirs();
        File probe = new File(t, ".write_test");
        try {
            new FileOutputStream(probe).close();
            probe.delete();
        } catch (IOException e) {
            return Strings.tl(lang, "af_unwritable");
        }
        return null;
    }

    // ---- moving ------------------------------------------------------------------------------------------------

    /**
     * Moves everything in `from` into `to`, then uses `to`. Each top-level item is renamed when it can be (same
     * storage: instant); otherwise copied, and the originals are deleted only once every copy is complete. A
     * failure (no space, a write error) puts everything back as it was and keeps the old folder.
     */
    private static void moveTo(final Activity a, final String from, final String to, final boolean askAgain) {
        final int lang = lang(a);
        if (from == null || same(from, to) || !new File(from).isDirectory()) {
            String why = checkTarget(a, null, to);
            if (why != null) {
                fail(a, from, to, why, askAgain);
                return;
            }
            use(a, to);
            return;
        }
        String why = checkTarget(a, from, to);
        if (why != null) {
            fail(a, from, to, why, askAgain);
            return;
        }
        final TextView text = new TextView(a);
        text.setText(Strings.tl(lang, "af_moving_start"));
        text.setTextSize(15);
        final ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(24 * a.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(text);
        box.addView(bar);
        box.setGravity(Gravity.CENTER_VERTICAL);
        final AlertDialog progress = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(Strings.tl(lang, "af_moving_t"))
                .setView(box)
                .setCancelable(false)
                .create();
        GameActivity.showImmersive(progress);
        sBusy = true;
        new Thread(() -> {
            final String error = move(new File(from), new File(to), lang, (done, total) -> a.runOnUiThread(() -> {
                text.setText(Strings.tl(lang, "af_moving", size(done), size(total)));
                bar.setProgress(total > 0 ? (int) (done * 1000 / total) : 0);
            }));
            a.runOnUiThread(() -> {
                sBusy = false;
                try {
                    progress.dismiss();
                } catch (Exception ignored) {
                }
                if (error != null) {
                    fail(a, from, to, error, askAgain);
                } else {
                    Log("app files moved from " + from + " to " + to);
                    use(a, to);
                    android.widget.Toast.makeText(a, Strings.tl(lang, "af_done", to), android.widget.Toast.LENGTH_LONG).show();
                }
            });
        }, "dsr-move").start();
    }

    /**
     * Not moved: said so. A choice on the first start is asked again; a move chosen in the menu keeps the folder
     * the files are still in.
     */
    private static void fail(final Activity a, final String from, final String to, String why, boolean askAgain) {
        int lang = lang(a);
        Log("app files not moved to " + to + ": " + why);
        String msg = from == null ? Strings.tl(lang, "af_failed_new", to, why) : Strings.tl(lang, "af_failed", to, why, from);
        popup(a, Strings.tl(lang, "af_failed_t"), msg, () -> {
            if (askAgain || from == null) ask(a);
            else use(a, from);
        });
    }

    interface Progress {
        void update(long done, long total);
    }

    /** The move itself (worker thread): null on success, else why (localised), with nothing changed. */
    static String move(File from, File to, int lang, Progress progress) {
        File[] items = from.listFiles();
        if (items == null) items = new File[0];
        to.mkdirs();
        List<File[]> renamed = new ArrayList<>();
        List<File> toCopy = new ArrayList<>();
        for (File src : items) {
            File dst = new File(to, src.getName());
            if (!dst.exists() && src.renameTo(dst)) renamed.add(new File[] {src, dst});
            else toCopy.add(src);
        }
        long total = 0;
        for (File src : toCopy) total += sizeOf(src);
        long free = to.getUsableSpace();
        if (total > 0 && free < total + (64L << 20)) {
            undoRenames(renamed);
            return Strings.tl(lang, "af_space", size(total), size(free));
        }
        List<File> created = new ArrayList<>();
        long[] done = {0};
        progress.update(0, total);
        try {
            for (File src : toCopy) copy(src, new File(to, src.getName()), created, done, total, progress);
        } catch (IOException e) {
            for (int i = created.size() - 1; i >= 0; i--) created.get(i).delete();
            undoRenames(renamed);
            String m = e.getMessage();
            return m == null ? e.getClass().getSimpleName() : m;
        }
        // Every copy is complete: the originals go, then the old folder if nothing else is left in it.
        for (File src : toCopy) delete(src);
        String[] left = from.list();
        if (left == null || left.length == 0) from.delete();
        repointSettings(new File(to, "settings.txt"), from.getPath(), to.getPath());
        return null;
    }

    /** Settings that named a folder inside the old app folder (game_dir) name the same folder in the new one. */
    private static void repointSettings(File settings, String from, String to) {
        if (!settings.isFile()) return;
        try {
            List<String> lines = new ArrayList<>();
            boolean changed = false;
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(settings))) {
                for (String line; (line = r.readLine()) != null;) {
                    int eq = line.indexOf('=');
                    if (eq > 0) {
                        String v = line.substring(eq + 1).trim();
                        if (v.equals(from) || v.startsWith(from + "/")) {
                            line = line.substring(0, eq).trim() + " = " + to + v.substring(from.length());
                            changed = true;
                        }
                    }
                    lines.add(line);
                }
            }
            if (!changed) return;
            try (java.io.Writer w = new java.io.FileWriter(settings)) {
                for (String l : lines) w.write(l + "\n");
            }
        } catch (IOException e) {
            android.util.Log.w(TAG, "could not update the folders named in " + settings, e);
        }
    }

    private static void undoRenames(List<File[]> renamed) {
        for (File[] r : renamed)
            if (!r[1].renameTo(r[0])) android.util.Log.e(TAG, "could not move back " + r[1] + " to " + r[0]);
    }

    private static void copy(File src, File dst, List<File> created, long[] done, long total, Progress progress)
            throws IOException {
        if (src.isDirectory()) {
            if (!dst.isDirectory()) {
                if (!dst.mkdirs()) throw new IOException("cannot create " + dst);
                created.add(dst);
            }
            File[] kids = src.listFiles();
            if (kids != null)
                for (File k : kids) copy(k, new File(dst, k.getName()), created, done, total, progress);
            return;
        }
        // A file of the same name already there (a folder used before) is kept beside it as .old.
        if (dst.exists()) {
            File old = new File(dst.getPath() + ".old");
            old.delete();
            if (!dst.renameTo(old)) throw new IOException("cannot replace " + dst);
        }
        created.add(dst);
        byte[] buf = new byte[1 << 20];
        long last = 0;
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done[0] += n;
                if (done[0] - last >= (16L << 20)) {
                    last = done[0];
                    progress.update(done[0], total);
                }
            }
            out.flush();
            if (out instanceof FileOutputStream) ((FileOutputStream) out).getFD().sync();
        }
        if (dst.length() != src.length()) throw new IOException("incomplete copy of " + src.getName());
        dst.setLastModified(src.lastModified());
        progress.update(done[0], total);
    }

    private static long sizeOf(File f) {
        if (!f.isDirectory()) return f.length();
        long s = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) s += sizeOf(k);
        return s;
    }

    private static void delete(File f) {
        File[] kids = f.isDirectory() ? f.listFiles() : null;
        if (kids != null) for (File k : kids) delete(k);
        if (!f.delete()) android.util.Log.w(TAG, "could not delete " + f + " after moving it");
    }

    static String size(long bytes) {
        if (bytes >= (1L << 30)) return String.format(Locale.ROOT, "%.1f GB", bytes / (double) (1L << 30));
        return String.format(Locale.ROOT, "%.0f MB", bytes / (double) (1L << 20));
    }

    /** The menu's language once the game runs (settings.txt), the device's before. */
    private static int lang(Context c) {
        return SettingsMenu.configured() ? Strings.currentLanguage() : Strings.deviceLanguage();
    }

    private static void popup(Activity a, String title, String msg, Runnable then) {
        AlertDialog d = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setMessage(msg)
                .setCancelable(false)
                .setPositiveButton(android.R.string.ok, (dd, w) -> {
                    if (then != null) then.run();
                })
                .create();
        GameActivity.showImmersive(d);
    }

    private static void Log(String s) {
        android.util.Log.i(TAG, s);
    }
}
