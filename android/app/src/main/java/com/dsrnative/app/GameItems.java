package com.dsrnative.app;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Names and icon numbers of weapons, consumables and spells for the second screen, read at run time from the
 * player's copy of the game (nothing of the game's is in the app). No Android classes, so it runs on a desktop JVM.
 *
 * Where (dvdbnd1, Switch Dark Souls Remastered):
 *   /param/GameParam/GameParam.parambnd.dcx  EquipParamWeapon.param, EquipParamGoods.param, Magic.param. A PARAM:
 *       row count u16 at 0xA, rows of 12 bytes from 0x30 (id, data offset, name offset). Icon number fields (from
 *       the game's own paramdefs): weapon iconId u16 at 0xBA, goods iconId u16 at 0x2C, magic iconId s16 at 0x10.
 *       Weapon rows are per infusion (ids in hundreds); the upgrade level is id % 100 and uses its base row's icon.
 *   /msg/english/item.msgbnd.dcx  Weapon_name_.fmg, Item_name_.fmg, Magic_name_.fmg. An FMG (version 1): group
 *       count at 0xC, string-offset table offset at 0x14, groups of (first string index, first id, last id) from
 *       0x1C, UTF-16 strings. Names include upgrades ("Dagger+5").
 *
 * Icon numbers point into the menu sheets (GameArt.icon): weapons 0+, goods 2000+, spells 3000+.
 */
final class GameItems {
    private GameItems() {}

    private static final Map<Integer, Integer> sWeaponIcon = new HashMap<>(), sGoodsIcon = new HashMap<>(),
            sSpellIcon = new HashMap<>();
    private static final Map<Integer, String> sWeaponName = new HashMap<>(), sGoodsName = new HashMap<>(),
            sSpellName = new HashMap<>();
    private static volatile boolean sReady;
    private static boolean sStarted;

    static boolean ready() {
        return sReady;
    }

    /** Reads the tables once, on a background thread; `done` runs on that thread when they are ready. */
    static synchronized void load(final String gameDir, final Runnable done) {
        if (sStarted || gameDir == null || gameDir.isEmpty()) return;
        sStarted = true;
        new Thread(() -> {
            long t0 = System.nanoTime();
            try {
                File dir = new File(gameDir);
                loadFrom(new File(dir, "dvdbnd1.bhd5"), new File(dir, "dvdbnd1.bdt"), 0);
                sReady = true;
                android.util.Log.i("DSRNative", String.format(java.util.Locale.ROOT,
                        "second screen: item names and icons read from the game files in %.0f ms (%d weapons, %d goods, %d spells)",
                        (System.nanoTime() - t0) / 1e6, sWeaponIcon.size(), sGoodsIcon.size(), sSpellIcon.size()));
                if (done != null) done.run();
            } catch (Throwable e) {
                android.util.Log.w("DSRNative", "second screen: item names and icons not read: " + e);
            }
        }, "dsr-items").start();
    }

    /** bdtBase: where the given .bdt file starts in the real dvdbnd1.bdt (0 for the real file; tests use a slice). */
    static void loadFrom(File bhd5, File bdt, long bdtBase) throws IOException {
        Map<String, byte[]> params = files(bhd5, bdt, bdtBase, "/param/GameParam/GameParam.parambnd.dcx");
        Map<String, byte[]> names = files(bhd5, bdt, bdtBase, "/msg/english/item.msgbnd.dcx");
        icons(params.get("EquipParamWeapon.param"), 0xBA, false, sWeaponIcon);
        icons(params.get("EquipParamGoods.param"), 0x2C, false, sGoodsIcon);
        icons(params.get("Magic.param"), 0x10, true, sSpellIcon);
        fmg(names.get("Weapon_name_.fmg"), sWeaponName);
        fmg(names.get("Item_name_.fmg"), sGoodsName);
        fmg(names.get("Magic_name_.fmg"), sSpellName);
        if (sWeaponIcon.isEmpty() || sGoodsIcon.isEmpty() || sWeaponName.isEmpty()) throw new IOException("empty tables");
    }

    // ---- lookups (-1 / null when unknown) -----------------------------------------------------------------------

    static int weaponIcon(int id) {
        Integer v = sWeaponIcon.get(id);
        if (v == null && id >= 0) v = sWeaponIcon.get(id - id % 100);
        return v == null ? -1 : v;
    }

    static int goodsIcon(int id) {
        Integer v = sGoodsIcon.get(id);
        return v == null ? -1 : v;
    }

    static int spellIcon(int id) {
        Integer v = sSpellIcon.get(id);
        return v == null ? -1 : v;
    }

    static String weaponName(int id) {
        String s = sWeaponName.get(id);
        return s != null ? s : sWeaponName.get(id - id % 100);
    }

    static String goodsName(int id) {
        return sGoodsName.get(id);
    }

    static String spellName(int id) {
        return sSpellName.get(id);
    }

    // ---- reading ------------------------------------------------------------------------------------------------

    /** The files of one DCX-compressed BND3 in dvdbnd1, by base name. */
    private static Map<String, byte[]> files(File bhd5, File bdt, long bdtBase, String path) throws IOException {
        long[] where = BonfireModel.findInIndex(bhd5, BonfireModel.hash(path));
        if (where == null) throw new IOException(path + " not in dvdbnd1");
        byte[] raw = new byte[(int) where[1]];
        try (RandomAccessFile r = new RandomAccessFile(bdt, "r")) {
            r.seek(where[0] - bdtBase);
            r.readFully(raw);
        }
        Map<String, byte[]> out = new HashMap<>();
        List<Object[]> list = BonfireModel.bnd3(BonfireModel.dcx(raw));
        for (Object[] f : list) {
            String n = (String) f[0];
            n = n.substring(Math.max(n.lastIndexOf('\\'), n.lastIndexOf('/')) + 1);
            if (!out.containsKey(n)) out.put(n, (byte[]) f[1]);
        }
        return out;
    }

    private static void icons(byte[] p, int field, boolean signed, Map<Integer, Integer> out) throws IOException {
        if (p == null || p.length < 0x30) throw new IOException("param missing");
        int rows = BonfireModel.u16(p, 0xA);
        for (int i = 0; i < rows; i++) {
            int r = 0x30 + i * 12;
            if (r + 12 > p.length) break;
            int id = BonfireModel.u32(p, r), data = BonfireModel.u32(p, r + 4);
            if (data < 0 || data + field + 2 > p.length) continue;
            int icon = signed ? BonfireModel.s16(p, data + field) : BonfireModel.u16(p, data + field);
            out.put(id, icon);
        }
    }

    private static void fmg(byte[] b, Map<Integer, String> out) throws IOException {
        if (b == null || b.length < 0x1C) throw new IOException("names missing");
        int groups = BonfireModel.u32(b, 0x0C), offsets = BonfireModel.u32(b, 0x14);
        for (int g = 0; g < groups; g++) {
            int at = 0x1C + g * 12;
            if (at + 12 > b.length) break;
            int index = BonfireModel.u32(b, at), first = BonfireModel.u32(b, at + 4), last = BonfireModel.u32(b, at + 8);
            for (int id = first; id <= last && id - first < 100000; id++) {
                int slot = offsets + 4 * (index + id - first);
                if (slot + 4 > b.length) break;
                int o = BonfireModel.u32(b, slot);
                if (o <= 0 || o >= b.length) continue;
                int e = o;
                while (e + 1 < b.length && (b[e] != 0 || b[e + 1] != 0)) e += 2;
                if (e > o) out.put(id, new String(b, o, e - o, StandardCharsets.UTF_16LE));
            }
        }
    }
}
