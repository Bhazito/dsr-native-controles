package com.dsrnative.app;

import android.graphics.Bitmap;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * The game's own HUD pieces and Estus Flask icon for the second screen (Companion), cut at run time from the
 * player's copy of the game: nothing of the game's art is in the app.
 *
 * Where they are (Switch Dark Souls Remastered, dvdbnd1): the archive index dvdbnd1.bhd5 maps a path's hash
 * (h = h * 37 + c over the lower-case path) to an offset and size in dvdbnd1.bdt; the files are DCX ("DFLT":
 * zlib) TPF texture packs. A TPF entry (0x14 bytes from 0x10: offset, size, format, type, mips, flags, name offset,
 * unknown) holds an NVN texture: a 0x200-byte header (width and height at 0x40 / 0x44, NVN format at 0x50), then the
 * levels in Tegra block-linear order (BC3 here).
 *   /menu/menu_0.tpf.dcx  Icon20: goods icons, 164 x 184 cells; Estus Flask empty (column 4) and filled (column 5)
 *   /menu/menu_1.tpf.dcx  Menu08: HUD gauge fills (red, green, yellow, grey), the gauge frame with its ticks, the
 *                         humanity counter's stone disc and rings, the ailment bar's pieces; Menu12: the counter's
 *                         glowing digits 0-9; Menu04_2: the status page's icons (the four ailments)
 *   /menu/menu_3.tpf.dcx  Icon50: the HUD's buff and status icons (5000+)
 * Only the rectangles used are decoded. If anything is missing or not as expected, ready() stays false and the page
 * draws its own versions.
 */
final class GameArt {
    private GameArt() {}

    static volatile boolean sReady;
    static Bitmap sRed, sGreen, sYellow, sGrey, sFrame, sRingWhite, sRingBlack, sDisc, sEstusFull, sEstusEmpty;
    // The HUD's four equipment slot frames (Menu08, the cross at its top left): left, top, right, bottom.
    static Bitmap sSlotLeft, sSlotTop, sSlotRight, sSlotBottom;
    // The game's menu leather and the bronze rails along its menu panels (Menu01), for the souls box.
    static Bitmap sLeather;  // torn at its edges (tornLeather), drawn 10 units past the box on each side
    // The item icon sheets (menu_0 / menu_3), kept to cut icons from as they are needed (icon()): 164 x 184 cells,
    // 12 to a row. Weapons 0+ (Icon00, Icon01), goods 2000+ (Icon20, Icon21), spells 3000+ (Icon30).
    private static Texture[] sWeaponSheets, sGoodsSheets, sSpellSheets;
    private static final java.util.LinkedHashMap<Integer, Bitmap> sIcons = new java.util.LinkedHashMap<Integer, Bitmap>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, Bitmap> e) {
            return size() > 24;
        }
    };
    // The HUD's ailment bar pieces (Menu08, as "F20_state_abnormal_bar" cuts them): its ticked frame ("bar_memori"),
    // the end piece ("ab_endbar"; the start piece is it mirrored) and the grey well ("bar_1_ab"); its fill is sYellow.
    static Bitmap sAbFrame, sAbCap, sAbWell;
    // The status icons (menu_3 Icon50: the HUD's buff icons 5000+, 6 x 6 cells of 512 / 6) and the four ailment
    // icons (menu_1 Menu04_2: 6000 bleeding, 6001 toxin, 6002 poison, 6003 curse, the status page's column).
    private static Texture sStateSheet;
    private static final Bitmap[] sAilments = new Bitmap[4];
    static final int SOUL_ICON = 2045;  // Soul of a Lost Undead: the white soul
    static final Bitmap[] sDigits = new Bitmap[10];
    private static boolean sStarted;

    /** The gauge frame's inside, as fractions of its height (where the fill goes). */
    static final float FRAME_TOP = 14f / 44f, FRAME_BOTTOM = 33f / 44f;

    static boolean ready() {
        return sReady;
    }

    /** Loads the pieces once, on a background thread; `done` runs on that thread when they are ready. */
    static synchronized void load(final String gameDir, final Runnable done) {
        if (sStarted || gameDir == null || gameDir.isEmpty()) return;
        sStarted = true;
        new Thread(() -> {
            long t0 = System.nanoTime();
            try {
                loadAll(new File(gameDir));
                sReady = true;
                android.util.Log.i("DSRNative", String.format(java.util.Locale.ROOT,
                        "second screen: game HUD art loaded from the game files in %.0f ms", (System.nanoTime() - t0) / 1e6));
                if (done != null) done.run();
            } catch (Throwable e) {
                android.util.Log.w("DSRNative", "second screen: game HUD art not loaded (own drawings used): " + e);
            }
        }, "dsr-gameart").start();
    }

    private static void loadAll(File dir) throws IOException {
        Map<Integer, long[]> index = readIndex(new File(dir, "dvdbnd1.bhd5"));
        File bdt = new File(dir, "dvdbnd1.bdt");
        Map<String, byte[]> menu1 = readTextures(bdt, index, "/menu/menu_1.tpf.dcx", "Menu08", "Menu12");
        Map<String, byte[]> menu0 = readTextures(bdt, index, "/menu/menu_0.tpf.dcx", "Icon20", "Icon00", "Icon01", "Icon30", "Menu01");
        Texture m8 = new Texture(menu1.get("Menu08")), m12 = new Texture(menu1.get("Menu12"));
        Texture icons = new Texture(menu0.get("Icon20"));
        sRed = m8.crop(7, 489, 137, 511);
        sGreen = m8.crop(7, 551, 137, 573);
        sYellow = m8.crop(7, 585, 137, 607);
        sGrey = m8.crop(7, 619, 137, 641);
        sFrame = m8.crop(36, 866, 1280, 910);
        sRingWhite = m8.crop(1122, 8, 1265, 152);
        sRingBlack = m8.crop(1123, 169, 1265, 311);
        sDisc = m8.crop(1127, 327, 1253, 445);
        for (int i = 0; i < 10; i++) {
            int cx = Math.round(1141 + i * 75.3f);
            sDigits[i] = m12.cropTrimmed(cx - 37, 40, cx + 37, 165);
        }
        sEstusEmpty = icons.crop(656, 0, 820, 184);
        sEstusFull = icons.crop(820, 0, 984, 184);
        sSlotLeft = m8.crop(10, 123, 197, 350);
        sSlotTop = m8.crop(199, 12, 385, 239);
        sSlotRight = m8.crop(387, 124, 571, 348);
        sSlotBottom = m8.crop(199, 241, 386, 468);
        sAbFrame = m8.crop(194, 976, 618, 1016);
        sAbCap = m8.crop(1658, 976, 1676, 1016);
        sAbWell = m8.crop(146, 488, 278, 512);
        try {
            Texture m42 = new Texture(readTextures(bdt, index, "/menu/menu_1.tpf.dcx", "Menu04_2").get("Menu04_2"));
            for (int k = 0; k < 4; k++) sAilments[k] = m42.crop(166, 86 * k, 250, 86 * k + 84);
        } catch (IOException e) {
            android.util.Log.w("DSRNative", "second screen: ailment icons not loaded: " + e);
        }
        Map<String, byte[]> menu3 = new HashMap<>();
        try {
            menu3 = readTextures(bdt, index, "/menu/menu_3.tpf.dcx", "Menu03", "Icon21");
        } catch (IOException e) {
            android.util.Log.w("DSRNative", "second screen: menu_3 not read: " + e);
        }
        final Map<String, byte[]> m3 = menu3;
        try {
            Texture m1 = new Texture(menu0.get("Menu01"));
            Bitmap leather = m1.crop(640, 260, 1480, 507);  // from the large leather panel (562-1558 x 4-782)
            // The torn outline of one of Menu03's ragged panels (its alpha), roughened further (tornLeather).
            Bitmap outline = new Texture(m3.get("Menu03")).crop(1226, 1503, 1855, 1702);
            sLeather = tornLeather(leather, outline);
        } catch (IOException e) {
            android.util.Log.w("DSRNative", "second screen: menu leather not loaded: " + e);
        }
        try {
            Map<String, byte[]> sheets0 = menu0;
            Map<String, byte[]> sheets3 = menu3;
            sWeaponSheets = new Texture[] {new Texture(sheets0.get("Icon00")), new Texture(sheets0.get("Icon01"))};
            sGoodsSheets = new Texture[] {icons, new Texture(sheets3.get("Icon21"))};
            sSpellSheets = new Texture[] {new Texture(sheets0.get("Icon30"))};
        } catch (IOException e) {
            android.util.Log.w("DSRNative", "second screen: item icon sheets not loaded: " + e);
        }
        try {
            sStateSheet = new Texture(readTextures(bdt, index, "/menu/menu_3.tpf.dcx", "Icon50").get("Icon50"));
        } catch (IOException e) {
            android.util.Log.w("DSRNative", "second screen: status icons not loaded: " + e);
        }
    }

    /**
     * A buff, status or ailment icon by the HUD's number: 5000+ the state icons, 6000-6003 the ailments, anything
     * else an item icon (icon()). Null if it is not there. Cached with the item icons.
     */
    static synchronized Bitmap effectIcon(int number) {
        if (number >= 6000 && number < 6004) return sAilments[number - 6000];
        if (number < 5000 || number >= 6000) return icon(number);
        int i = number - 5000;
        if (sStateSheet == null || i >= 36) return null;
        Bitmap b = sIcons.get(number);
        if (b != null) return b;
        int x0 = Math.round((i % 6) * sStateSheet.w / 6f), x1 = Math.round((i % 6 + 1) * sStateSheet.w / 6f);
        int y0 = Math.round((i / 6) * sStateSheet.h / 6f), y1 = Math.round((i / 6 + 1) * sStateSheet.h / 6f);
        b = sStateSheet.crop(x0, y0, x1, y1);
        if (empty(b)) b = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        sIcons.put(number, b);
        return b;
    }

    /** An item icon by its number (EquipParam* iconId): a 164 x 184 cell of the sheets, or null. Cached. */
    static synchronized Bitmap icon(int number) {
        if (number < 0) return null;
        Bitmap b = sIcons.get(number);
        if (b != null) return b;
        Texture[] sheets;
        int i;
        if (number >= 3000 && number < 4000) {
            sheets = sSpellSheets;
            i = number - 3000;
        } else if (number >= 2000 && number < 3000) {
            sheets = sGoodsSheets;
            i = number - 2000;
        } else if (number < 1000) {
            sheets = sWeaponSheets;
            i = number;
        } else {
            return null;
        }
        if (sheets == null || i / 132 >= sheets.length) return null;
        Texture t = sheets[i / 132];
        int cell = i % 132, x = (cell % 12) * 164, y = (cell / 12) * 184;
        if (x + 164 > t.w || y + 184 > t.h) return null;
        b = t.crop(x, y, x + 164, y + 184);
        if (empty(b)) b = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);  // an empty cell (bare hands)
        sIcons.put(number, b);
        return b;
    }

    /**
     * The leather scaled to the outline's size, lifted a little (1.45: its ripped edge shows on black), with the
     * outline's alpha torn further: each side cut by layered noise up to 13% of the shorter side deep (rolling
     * unevenness, jagged teeth, a few deep bites), frayed just inside the tear. Fixed (the same every time).
     */
    static Bitmap tornLeather(Bitmap leather, Bitmap outline) {
        final int w = outline.getWidth(), h = outline.getHeight();
        Bitmap scaled = Bitmap.createScaledBitmap(leather, w, h, true);
        int[] px = new int[w * h], al = new int[w * h];
        scaled.getPixels(px, 0, w, 0, 0, w, h);
        outline.getPixels(al, 0, w, 0, 0, w, h);
        final double depth = 0.13 * Math.min(w, h);
        double[] top = new double[w], bot = new double[w], lef = new double[h], rig = new double[h];
        for (int x = 0; x < w; x++) {
            top[x] = tear(x, 3, w, depth);
            bot[x] = tear(x, 10, w, depth);
        }
        for (int y = 0; y < h; y++) {
            lef[y] = tear(y, 16, h, depth);
            rig[y] = tear(y, 24, h, depth);
        }
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                double m = soft(y, top[x]) * soft(h - 1 - y, bot[x]) * soft(x, lef[y]) * soft(w - 1 - x, rig[y]);
                double inner = Math.max(0, Math.min(Math.min(y - top[x], h - 1 - y - bot[x]),
                        Math.min(x - lef[y], w - 1 - x - rig[y])));
                double fray = fbm(x / 7.0 + y * 0.37, 80, 3);
                m *= clamp(1 - clamp(0.55 - fray) * Math.exp(-inner / 6.0) * 1.3);
                int i = y * w + x, p = px[i];
                int a = (int) Math.round((al[i] >>> 24) * m);
                int r = Math.min(255, (int) ((p >> 16 & 255) * 1.45)), g = Math.min(255, (int) ((p >> 8 & 255) * 1.45)),
                        b = Math.min(255, (int) ((p & 255) * 1.45));
                px[i] = a << 24 | r << 16 | g << 8 | b;
            }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }

    private static double tear(double t, int seed, int n, double depth) {
        double base = fbm(t / (0.09 * n), seed, 4);
        double rip = clamp(fbm(t / (0.025 * n), seed + 50, 4) - 0.47) * 1.9;
        double notch = clamp(fbm(t / (0.18 * n), seed + 90, 4) - 0.62) * 3.0;
        return depth * (0.25 + 0.55 * base + 0.45 * rip + 0.9 * notch);
    }

    private static double soft(double dist, double lim) {
        return clamp((dist - lim) / 3.0);
    }

    private static double clamp(double v) {
        return v < 0 ? 0 : v > 1 ? 1 : v;
    }

    private static double fbm(double x, int seed, int octaves) {
        double v = 0, a = 0.5, f = 1;
        for (int o = 0; o < octaves; o++) {
            v += a * vnoise(x * f, seed + o);
            f *= 2.1;
            a *= 0.5;
        }
        return v;
    }

    private static double vnoise(double x, int seed) {
        double i = Math.floor(x), f = x - i;
        f = f * f * (3 - 2 * f);
        return hash(i, seed) * (1 - f) + hash(i + 1, seed) * f;
    }

    private static double hash(double n, int seed) {
        double v = Math.sin((n + seed * 131.7) * 12.9898) * 43758.5453;
        return v - Math.floor(v);
    }

    /** The bitmap cut to its visible pixels (alpha above a faint glow), or itself if nothing shows. */
    static Bitmap trimmed(Bitmap b) {
        if (b == null) return null;
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        int l = w, t = h, r = -1, bt = -1;
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                if ((px[y * w + x] >>> 24) > 20) {
                    l = Math.min(l, x);
                    r = Math.max(r, x);
                    t = Math.min(t, y);
                    bt = Math.max(bt, y);
                }
        if (r < l) return b;
        return Bitmap.createBitmap(b, l, t, r - l + 1, bt - t + 1);
    }

    private static boolean empty(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int p : px)
            if ((p >>> 24) > 24) return false;
        return true;
    }

    // ---- archive ------------------------------------------------------------------------------------------------

    static int hash(String path) {
        int h = 0;
        String p = path.toLowerCase(java.util.Locale.ROOT).replace('\\', '/');
        for (int i = 0; i < p.length(); i++) h = h * 37 + p.charAt(i);
        return h;
    }

    private static int u32(byte[] b, int o) {
        return (b[o] & 255) | (b[o + 1] & 255) << 8 | (b[o + 2] & 255) << 16 | (b[o + 3] & 255) << 24;
    }

    private static int be32(byte[] b, int o) {
        return (b[o] & 255) << 24 | (b[o + 1] & 255) << 16 | (b[o + 2] & 255) << 8 | (b[o + 3] & 255);
    }

    /** BHD5: buckets (count, unknown, offset u64) of entries (hash, size, offset u64). hash -> {offset, size}. */
    private static Map<Integer, long[]> readIndex(File f) throws IOException {
        byte[] d = new byte[(int) f.length()];
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            r.readFully(d);
        }
        if (d.length < 32 || d[0] != 'B' || d[1] != 'H' || d[2] != 'D' || d[3] != '5') throw new IOException("not a BHD5 index");
        int buckets = u32(d, 16), at = u32(d, 24);
        Map<Integer, long[]> m = new HashMap<>();
        for (int b = 0; b < buckets; b++) {
            int count = u32(d, at + b * 16), off = u32(d, at + b * 16 + 8);
            for (int i = 0; i < count; i++) {
                int e = off + i * 16;
                m.put(u32(d, e), new long[] {(u32(d, e + 8) & 0xFFFFFFFFL) | ((long) u32(d, e + 12) << 32),
                        u32(d, e + 4) & 0xFFFFFFFFL});
            }
        }
        return m;
    }

    /** The named textures (whole TPF entries) of one DCX-compressed TPF, inflated as a stream. */
    private static Map<String, byte[]> readTextures(File bdt, Map<Integer, long[]> index, String path, String... names)
            throws IOException {
        long[] where = index.get(hash(path));
        if (where == null) throw new IOException(path + " not in dvdbnd1");
        Map<String, byte[]> out = new HashMap<>();
        try (FileInputStream fin = new FileInputStream(bdt)) {
            long skip = where[0];
            while (skip > 0) {
                long n = fin.skip(skip);
                if (n <= 0) throw new IOException("cannot seek in dvdbnd1.bdt");
                skip -= n;
            }
            InputStream in = new BufferedInputStream(fin, 1 << 16);
            byte[] head = readN(in, 0x4C);
            if (head[0] != 'D' || head[1] != 'C' || head[2] != 'X') throw new IOException(path + ": not DCX");
            // DCX: "DCS\0" at 0x18 (big-endian sizes), "DCP\0" at 0x24 (method at 0x28), "DCA\0" at 0x44 (header size).
            if (head[0x28] != 'D' || head[0x29] != 'F' || head[0x2A] != 'L' || head[0x2B] != 'T')
                throw new IOException(path + ": not zlib");
            int dataStart = 0x44 + be32(head, 0x48);
            readN(in, dataStart - 0x4C);
            Inflater inf = new Inflater();
            try (InputStream z = new InflaterInputStream(in, inf, 1 << 16)) {
                byte[] tpfHead = readN(z, 0x10);
                if (tpfHead[0] != 'T' || tpfHead[1] != 'P' || tpfHead[2] != 'F') throw new IOException(path + ": not TPF");
                int count = u32(tpfHead, 8);
                boolean utf16 = tpfHead[14] == 1;
                byte[] table = readN(z, count * 0x14);
                long pos = 0x10 + count * 0x14;
                // Names sit between the entries and the first texture: read up to the first texture's offset.
                int first = Integer.MAX_VALUE;
                for (int i = 0; i < count; i++) first = Math.min(first, u32(table, i * 0x14));
                byte[] names2 = readN(z, (int) (first - pos));
                pos = first;
                // Wanted entries in file order.
                java.util.TreeMap<Integer, Object[]> wanted = new java.util.TreeMap<>();
                for (int i = 0; i < count; i++) {
                    int e = i * 0x14, off = u32(table, e), size = u32(table, e + 4), no = u32(table, e + 12);
                    String n = readName(names2, no - 0x10 - count * 0x14, utf16);
                    for (String want : names)
                        if (want.equals(n)) wanted.put(off, new Object[] {n, size});
                }
                for (Map.Entry<Integer, Object[]> w : wanted.entrySet()) {
                    long gap = w.getKey() - pos;
                    while (gap > 0) {
                        long n = z.skip(gap);
                        if (n <= 0) throw new IOException(path + ": cut short");
                        gap -= n;
                    }
                    int size = (Integer) w.getValue()[1];
                    out.put((String) w.getValue()[0], readN(z, size));
                    pos = w.getKey() + (long) size;
                }
            } finally {
                inf.end();
            }
        }
        for (String n : names)
            if (!out.containsKey(n)) throw new IOException(path + ": no texture " + n);
        return out;
    }

    private static String readName(byte[] b, int o, boolean utf16) {
        if (o < 0 || o >= b.length) return "";
        int e = o;
        if (utf16) {
            while (e + 1 < b.length && (b[e] != 0 || b[e + 1] != 0)) e += 2;
            return new String(b, o, e - o, java.nio.charset.StandardCharsets.UTF_16LE);
        }
        while (e < b.length && b[e] != 0) e++;
        return new String(b, o, e - o, java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        byte[] b = new byte[Math.max(0, n)];
        int got = 0;
        while (got < b.length) {
            int r = in.read(b, got, b.length - got);
            if (r < 0) throw new IOException("unexpected end of data");
            got += r;
        }
        return b;
    }

    // ---- textures -----------------------------------------------------------------------------------------------

    /** An NVN texture's first level, BC3, in Tegra block-linear order (layout as src/hle/nvn/layout.cpp). */
    private static final class Texture {
        final byte[] d;
        final int w, h, rowBytes, bhLog2, blockSize;

        Texture(byte[] entry) throws IOException {
            if (entry == null || entry.length < 0x200 || entry[0] != 'D' || entry[1] != 'F' || entry[2] != 'v'
                    || entry[3] != 'N') throw new IOException("not an NVN texture");
            d = entry;
            w = u32(entry, 0x40);
            h = u32(entry, 0x44);
            int format = u32(entry, 0x50);
            if (format != 68) throw new IOException("texture format " + format + " (want BC3)");
            rowBytes = (w + 3) / 4 * 16;
            int rows = (h + 3) / 4, bh = 4;
            while (bh > 0 && rows <= (8 << (bh - 1))) bh--;
            bhLog2 = bh;
            blockSize = ((rowBytes + 63) / 64) << (9 + bh);
        }

        private int blockOffset(int bx, int by) {
            int x = bx * 16, y = by, gobY = y / 8;
            int off = (gobY >> bhLog2) * blockSize + ((gobY & ((1 << bhLog2) - 1)) << 9) + ((x / 64) << (9 + bhLog2));
            off += ((x % 64) / 32) * 256 + ((y % 8) / 2) * 64 + ((x % 32) / 16) * 32 + (y % 2) * 16;
            return 0x200 + off;
        }

        /** Like crop, narrowed to the columns that hold the glyph (its glow included): digits centre on their ink. */
        Bitmap cropTrimmed(int x0, int y0, int x1, int y1) {
            Bitmap b = crop(x0, y0, x1, y1);
            int w = b.getWidth(), h = b.getHeight();
            int[] px = new int[w * h];
            b.getPixels(px, 0, w, 0, 0, w, h);
            int left = w, right = -1;
            for (int x = 0; x < w; x++)
                for (int y = 0; y < h; y++)
                    if ((px[y * w + x] >>> 24) > 48) {
                        left = Math.min(left, x);
                        right = Math.max(right, x);
                        break;
                    }
            if (right < left) return b;
            left = Math.max(0, left - 2);
            right = Math.min(w - 1, right + 2);
            return Bitmap.createBitmap(b, left, 0, right - left + 1, h);
        }

        /** Pixels [x0, x1) x [y0, y1) decoded to a bitmap. */
        Bitmap crop(int x0, int y0, int x1, int y1) {
            int bx0 = x0 / 4, by0 = y0 / 4, bx1 = (x1 + 3) / 4, by1 = (y1 + 3) / 4;
            int cw = (bx1 - bx0) * 4, ch = (by1 - by0) * 4;
            int[] px = new int[cw * ch];
            int[] block = new int[16];
            for (int by = by0; by < by1; by++)
                for (int bx = bx0; bx < bx1; bx++) {
                    int o = blockOffset(bx, by);
                    if (o + 16 > d.length) continue;
                    decodeBc3(d, o, block);
                    for (int j = 0; j < 4; j++)
                        System.arraycopy(block, j * 4, px, ((by - by0) * 4 + j) * cw + (bx - bx0) * 4, 4);
                }
            Bitmap full = Bitmap.createBitmap(px, cw, ch, Bitmap.Config.ARGB_8888);
            return Bitmap.createBitmap(full, x0 - bx0 * 4, y0 - by0 * 4, x1 - x0, y1 - y0);
        }
    }

    /** One BC3 block (8 bytes alpha, 8 bytes colour) to 16 ARGB pixels. */
    static void decodeBc3(byte[] b, int o, int[] out) {
        int a0 = b[o] & 255, a1 = b[o + 1] & 255;
        int[] a = new int[8];
        a[0] = a0;
        a[1] = a1;
        if (a0 > a1) {
            for (int i = 1; i < 7; i++) a[i + 1] = ((7 - i) * a0 + i * a1) / 7;
        } else {
            for (int i = 1; i < 5; i++) a[i + 1] = ((5 - i) * a0 + i * a1) / 5;
            a[6] = 0;
            a[7] = 255;
        }
        long abits = 0;
        for (int i = 0; i < 6; i++) abits |= (long) (b[o + 2 + i] & 255) << (8 * i);
        int c0 = (b[o + 8] & 255) | (b[o + 9] & 255) << 8, c1 = (b[o + 10] & 255) | (b[o + 11] & 255) << 8;
        int[] r = new int[4], g = new int[4], bl = new int[4];
        r[0] = (c0 >> 11 & 31) * 255 / 31;
        g[0] = (c0 >> 5 & 63) * 255 / 63;
        bl[0] = (c0 & 31) * 255 / 31;
        r[1] = (c1 >> 11 & 31) * 255 / 31;
        g[1] = (c1 >> 5 & 63) * 255 / 63;
        bl[1] = (c1 & 31) * 255 / 31;
        r[2] = (2 * r[0] + r[1]) / 3;
        g[2] = (2 * g[0] + g[1]) / 3;
        bl[2] = (2 * bl[0] + bl[1]) / 3;
        r[3] = (r[0] + 2 * r[1]) / 3;
        g[3] = (g[0] + 2 * g[1]) / 3;
        bl[3] = (bl[0] + 2 * bl[1]) / 3;
        int cbits = u32(b, o + 12);
        for (int i = 0; i < 16; i++) {
            int ai = (int) (abits >> (3 * i) & 7), ci = cbits >> (2 * i) & 3;
            out[i] = a[ai] << 24 | r[ci] << 16 | g[ci] << 8 | bl[ci];
        }
    }
}
