package com.dsrnative.app;

import android.app.Activity;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Settings > Updates: when the game starts, the latest release on GitHub (kvse/dsr-native) is compared with the
 * commit this build was made from. A newer release shows a notice like a trophy's (the GitHub logo, "Update
 * available"), and the Updates section offers Open GitHub (the repository in the browser) and Download (the
 * release's APK, then Android's installer). settings.txt: update_check (look at all), update_popup (the notice),
 * update_test = 1 (testing: the latest release is offered as an update whatever this build is, so the notice and
 * Download can be tried; Download then installs that release over this build).
 */
final class UpdateCheck {
    private UpdateCheck() {}

    static final String REPO = "kvse/dsr-native";
    static final String REPO_URL = "https://github.com/" + REPO;
    static final String AUTHORITY = "com.dsrnative.app.update";
    private static final String TAG = "DSRNative";

    // State of the check: not done, running, none newer, newer found, failed.
    static final int IDLE = 0, CHECKING = 1, LATEST = 2, AVAILABLE = 3, FAILED = 4;
    private static volatile int sState = IDLE;
    private static volatile String sTag = "", sApkUrl, sApkName, sDigest, sError = "", sRelation = "";
    private static volatile long sApkSize;
    private static boolean sStarted, sDownloading;
    private static final Handler sMain = new Handler(Looper.getMainLooper());

    static int state() { return sState; }
    static String tag() { return sTag; }
    static String error() { return sError; }
    /** GitHub's comparison of the release with this build: ahead (newer release), behind, identical, diverged. */
    static String relation() { return sRelation; }
    static boolean canDownload() { return sState == AVAILABLE && sApkUrl != null; }
    static boolean downloading() { return sDownloading; }

    /** At game start (once per run): checks if update_check is on; the notice if update_popup is on too. */
    static void startOnce(Activity a, boolean check, boolean popup) {
        if (sStarted || !check) return;
        sStarted = true;
        run(a, popup);
    }

    /** Settings: check now (update_check turned on). */
    static void checkNow(Activity a) {
        if (sState == CHECKING) return;
        sStarted = true;
        run(a, false);
    }

    private static void run(final Activity a, final boolean popup) {
        sState = CHECKING;
        final String build = buildId();
        new Thread(() -> {
            try {
                JSONObject rel = new JSONObject(get("https://api.github.com/repos/" + REPO + "/releases/latest"));
                String tag = rel.optString("tag_name", "");
                String url = null, name = null, digest = null;
                long size = 0;
                JSONArray assets = rel.optJSONArray("assets");
                if (assets != null)
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject as = assets.getJSONObject(i);
                        String n = as.optString("name", "");
                        if (!n.toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
                        url = as.optString("browser_download_url", null);
                        name = n;
                        size = as.optLong("size", 0);
                        digest = as.optString("digest", null);  // "sha256:<hex>"
                        break;
                    }
                // Newer only if the release holds this build's commit and more ("ahead"); a test build from a
                // branch ("diverged") or one newer than the release ("behind") is not offered an older release.
                String relation = "";
                if (build != null && !build.isEmpty() && !build.equals("unknown") && !tag.isEmpty()) {
                    try {
                        JSONObject cmp = new JSONObject(get("https://api.github.com/repos/" + REPO + "/compare/" + build
                                + "..." + Uri.encode(tag)));
                        relation = cmp.optString("status", "");
                    } catch (IOException e) {
                        relation = "unknown";  // this build's commit is not on GitHub
                    }
                }
                sTag = tag;
                sApkUrl = url;
                sApkName = name;
                sApkSize = size;
                sDigest = digest;
                sRelation = relation;
                boolean test = false;
                try {
                    test = "1".equals(SettingsMenu.readSettings().get("update_test"));
                } catch (Exception ignored) {
                }
                sState = "ahead".equals(relation) || (test && !tag.isEmpty()) ? AVAILABLE : LATEST;
                android.util.Log.i(TAG, "update check: latest release " + tag + ", this build " + build + ": " + relation
                        + (test ? " (update_test = 1: offered as an update)" : sState == AVAILABLE ? " (update available)" : ""));
            } catch (Exception e) {
                sError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                sState = FAILED;
                android.util.Log.w(TAG, "update check failed: " + sError);
            }
            sMain.post(() -> {
                if (sState == AVAILABLE && popup && !a.isFinishing())
                    Achievements.showNotice(a, Strings.t("upd_popup_t"), Strings.t("upd_popup_n", sTag));
                SettingsMenu.updateStateChanged();
            });
        }, "dsr-update-check").start();
    }

    private static String buildId() {
        try {
            return SettingsMenu.nativeBuildId();
        } catch (Throwable e) {
            return null;
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", "dsr-native-android");
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setInstanceFollowRedirects(true);
        return c;
    }

    private static String get(String url) throws IOException {
        HttpURLConnection c = open(url);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return out.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    /** Open GitHub: the repository in the browser. */
    static void openGithub(Activity a) {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            android.util.Log.w(TAG, "could not open " + REPO_URL, e);
        }
    }

    interface Progress {
        void update(int percent);
    }

    interface Done {
        void result(String error);  // null: the installer was opened
    }

    /** Download: the release's APK into the cache, checked (size, SHA-256), then Android's installer. */
    static void download(final Activity a, final Progress progress, final Done done) {
        if (!canDownload() || sDownloading) return;
        sDownloading = true;
        final String url = sApkUrl, digest = sDigest;
        final long size = sApkSize;
        final File dir = new File(a.getCacheDir(), "update");
        new Thread(() -> {
            String error = null;
            File apk = new File(dir, "dsr-native-update.apk");
            try {
                dir.mkdirs();
                File[] old = dir.listFiles();
                if (old != null) for (File f : old) f.delete();
                HttpURLConnection c = open(url);
                c.setRequestProperty("Accept", "application/octet-stream");
                MessageDigest sha = MessageDigest.getInstance("SHA-256");
                try {
                    int code = c.getResponseCode();
                    if (code != 200) throw new IOException("HTTP " + code);
                    long total = size > 0 ? size : c.getContentLengthLong(), got = 0;
                    int last = -1;
                    try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(apk)) {
                        byte[] buf = new byte[1 << 16];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            sha.update(buf, 0, n);
                            got += n;
                            int pct = total > 0 ? (int) (got * 100 / total) : 0;
                            if (pct != last) {
                                last = pct;
                                final int p = pct;
                                sMain.post(() -> progress.update(p));
                            }
                        }
                    }
                    if (size > 0 && got != size) throw new IOException("incomplete download");
                } finally {
                    c.disconnect();
                }
                if (digest != null && digest.startsWith("sha256:")) {
                    StringBuilder hex = new StringBuilder();
                    for (byte b : sha.digest()) hex.append(String.format(Locale.ROOT, "%02x", b));
                    if (!hex.toString().equalsIgnoreCase(digest.substring(7)))
                        throw new IOException("the file's checksum does not match the release");
                }
                android.util.Log.i(TAG, "update: " + sApkName + " downloaded (" + apk.length() + " bytes): installer");
            } catch (Exception e) {
                error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                apk.delete();
                android.util.Log.w(TAG, "update download failed: " + error);
            }
            final String err = error;
            sMain.post(() -> {
                sDownloading = false;
                if (err == null) {
                    try {
                        Intent i = new Intent(Intent.ACTION_VIEW)
                                .setDataAndType(Uri.parse("content://" + AUTHORITY + "/" + apk.getName()),
                                        "application/vnd.android.package-archive")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                        a.startActivity(i);
                    } catch (Exception e) {
                        done.result(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                        return;
                    }
                }
                done.result(err);
            });
        }, "dsr-update-download").start();
    }

    /** Serves the downloaded APK in cache/update, read-only, to Android's installer. */
    public static final class Provider extends ContentProvider {
        private File fileFor(Uri uri) throws FileNotFoundException {
            String name = uri.getLastPathSegment();
            if (name == null || name.contains("/") || name.contains("..") || !name.endsWith(".apk"))
                throw new FileNotFoundException(String.valueOf(uri));
            File f = new File(new File(getContext().getCacheDir(), "update"), name);
            if (!f.isFile()) throw new FileNotFoundException(String.valueOf(uri));
            return f;
        }

        @Override public boolean onCreate() { return true; }

        @Override public String getType(Uri uri) { return "application/vnd.android.package-archive"; }

        @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
            if (mode != null && mode.contains("w")) throw new FileNotFoundException("read-only");
            return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY);
        }

        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
            File f;
            try {
                f = fileFor(uri);
            } catch (FileNotFoundException e) {
                return null;
            }
            String[] cols = projection != null ? projection : new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
            MatrixCursor c = new MatrixCursor(cols, 1);
            Object[] row = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = f.getName();
                else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
            }
            c.addRow(row);
            return c;
        }

        @Override public Uri insert(Uri uri, ContentValues values) { return null; }

        @Override public int delete(Uri uri, String selection, String[] args) { return 0; }

        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
    }
}
