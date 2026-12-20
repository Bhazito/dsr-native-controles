package com.dsrnative.app;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * The game's own bonfire (object o0200: coiled sword, ash mound, bones) for the second screen, read at run time from
 * the player's copy of the game and drawn in software. Nothing of the game's art is in the app. No Android classes
 * here, so it can be tested on a desktop JVM against real game files.
 *
 * Where it is (Switch Dark Souls Remastered): /obj/o0200.objbnd.dcx in dvdbnd0 (index dvdbnd0.bhd5, data dvdbnd0.bdt;
 * hash h = h * 37 + c over the lower-case path). DCX "DFLT" (zlib) around a BND3 archive (entries 0x1C bytes from
 * 0x20: flags, size, offset u64, id, name offset, unpacked size) holding o0200.flver and o0200.tpf.
 *
 * FLVER2 version 0x2000C as stored on the Switch: the header as on PC (0x80 bytes), then records with 64-bit offsets:
 * dummies 0x40, materials 0x30 (name u64, mtd u64, texture count, first texture), bones 0x90 (translation, name u64
 * at 0x10, rotation at 0x18, parent at 0x24, scale at 0x28), meshes 0x50 (dynamic, material; default bone, bone count
 * at 0x10; bone indices u64 at 0x20; face set count 0x28, indices u64 0x30; vertex buffer count 0x38, indices u64
 * 0x40), face sets 0x30 (flags, strip, cull; index count at 8; offset u64 at 0x10, from the data start), vertex
 * buffers 0x30 (buffer index, layout, vertex size, count; offset u64 at 0x20, from the data start), layouts 0x20
 * (member count; members u64 at 0x10; a member is 0x14: unknown, offset in the vertex, type, semantic, index),
 * textures 0x30 (path u64, type u64, scale). Mesh vertices are in their bone's space: bone transform =
 * scale * rotX * rotZ * rotY * translation (row vectors), parents after.
 *
 * Textures: TPF of NVN textures (0x200-byte header; BC1 = NVN 66, BC3 = 68) in Tegra block-linear order.
 */
final class BonfireModel {
    // ---- the result ---------------------------------------------------------------------------------------------

    static final class Mesh {
        float[] pos, nrm, uv, alpha;  // per vertex (3, 3, 2, 1)
        int[] tris;
        Tex tex;
        boolean blend;   // alpha-blended material (_Alp): drawn after the solid ones
        boolean sword;   // the coiled sword: glows when lit
    }

    static final class Tex {
        final int w, h;
        final int[] px;  // ARGB

        Tex(int w, int h, int[] px) {
            this.w = w;
            this.h = h;
            this.px = px;
        }
    }

    final List<Mesh> meshes = new ArrayList<>();

    // ---- loading ------------------------------------------------------------------------------------------------

    static final String PATH = "/obj/o0200.objbnd.dcx";

    /** bdtBase: where the given .bdt file starts in the real dvdbnd0.bdt (0 for the real file; tests use a slice). */
    static BonfireModel load(File bhd5, File bdt, long bdtBase) throws IOException {
        long[] where = findInIndex(bhd5, hash(PATH));
        if (where == null) throw new IOException(PATH + " not in dvdbnd0");
        byte[] raw = new byte[(int) where[1]];
        try (RandomAccessFile r = new RandomAccessFile(bdt, "r")) {
            r.seek(where[0] - bdtBase);
            r.readFully(raw);
        }
        byte[] bnd = dcx(raw);
        byte[] flver = null, tpf = null;
        for (Object[] f : bnd3(bnd)) {
            String n = ((String) f[0]).toLowerCase(java.util.Locale.ROOT);
            if (n.endsWith(".flver")) flver = (byte[]) f[1];
            else if (n.endsWith(".tpf")) tpf = (byte[]) f[1];
        }
        if (flver == null || tpf == null) throw new IOException("o0200: no model or textures");
        BonfireModel m = new BonfireModel();
        m.parse(flver, textures(tpf));
        return m;
    }

    static int hash(String path) {
        int h = 0;
        String p = path.toLowerCase(java.util.Locale.ROOT).replace('\\', '/');
        for (int i = 0; i < p.length(); i++) h = h * 37 + p.charAt(i);
        return h;
    }

    static int u32(byte[] b, int o) {
        return (b[o] & 255) | (b[o + 1] & 255) << 8 | (b[o + 2] & 255) << 16 | (b[o + 3] & 255) << 24;
    }

    static int u16(byte[] b, int o) {
        return (b[o] & 255) | (b[o + 1] & 255) << 8;
    }

    static int s16(byte[] b, int o) {
        return (short) u16(b, o);
    }

    static long u64(byte[] b, int o) {
        return (u32(b, o) & 0xFFFFFFFFL) | ((long) u32(b, o + 4) << 32);
    }

    static float f32(byte[] b, int o) {
        return Float.intBitsToFloat(u32(b, o));
    }

    static int be32(byte[] b, int o) {
        return (b[o] & 255) << 24 | (b[o + 1] & 255) << 16 | (b[o + 2] & 255) << 8 | (b[o + 3] & 255);
    }

    /** BHD5 lookup: {offset, size} of the entry with this hash, or null. */
    static long[] findInIndex(File f, int hash) throws IOException {
        byte[] d = new byte[(int) f.length()];
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            r.readFully(d);
        }
        if (d.length < 32 || d[0] != 'B' || d[1] != 'H' || d[2] != 'D' || d[3] != '5') throw new IOException("not a BHD5 index");
        int buckets = u32(d, 16), at = u32(d, 24);
        for (int b = 0; b < buckets; b++) {
            int count = u32(d, at + b * 16), off = u32(d, at + b * 16 + 8);
            for (int i = 0; i < count; i++) {
                int e = off + i * 16;
                if (u32(d, e) == hash) return new long[] {u64(d, e + 8), u32(d, e + 4) & 0xFFFFFFFFL};
            }
        }
        return null;
    }

    /** A whole DCX "DFLT" file, inflated. */
    static byte[] dcx(byte[] d) throws IOException {
        if (d.length < 0x4C || d[0] != 'D' || d[1] != 'C' || d[2] != 'X') throw new IOException("not DCX");
        if (d[0x28] != 'D' || d[0x29] != 'F' || d[0x2A] != 'L' || d[0x2B] != 'T') throw new IOException("DCX not zlib");
        int size = be32(d, 0x1C), start = 0x44 + be32(d, 0x48);
        byte[] out = new byte[size];
        Inflater inf = new Inflater();
        try (InputStream z = new InflaterInputStream(new java.io.ByteArrayInputStream(d, start, d.length - start), inf)) {
            int got = 0;
            while (got < size) {
                int r = z.read(out, got, size - got);
                if (r < 0) throw new IOException("DCX cut short");
                got += r;
            }
        } finally {
            inf.end();
        }
        return out;
    }

    /** BND3 entries: {name, bytes}. */
    static List<Object[]> bnd3(byte[] d) throws IOException {
        if (d.length < 0x20 || d[0] != 'B' || d[1] != 'N' || d[2] != 'D' || d[3] != '3') throw new IOException("not BND3");
        int count = u32(d, 0x10);
        List<Object[]> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int e = 0x20 + i * 0x1C;
            int size = u32(d, e + 4), off = (int) u64(d, e + 8), no = u32(d, e + 0x14);
            int ne = no;
            while (ne < d.length && d[ne] != 0) ne++;
            String name = new String(d, no, ne - no, StandardCharsets.ISO_8859_1);
            byte[] f = new byte[size];
            System.arraycopy(d, off, f, 0, size);
            out.add(new Object[] {name, f});
        }
        return out;
    }

    static String str(byte[] d, int o, boolean utf16) {
        if (o <= 0 || o >= d.length) return "";
        int e = o;
        if (utf16) {
            while (e + 1 < d.length && (d[e] != 0 || d[e + 1] != 0)) e += 2;
            return new String(d, o, e - o, StandardCharsets.UTF_16LE);
        }
        while (e < d.length && d[e] != 0) e++;
        return new String(d, o, e - o, StandardCharsets.ISO_8859_1);
    }

    /** All textures of a TPF, decoded (first level), by name. */
    static Map<String, Tex> textures(byte[] d) throws IOException {
        if (d.length < 0x10 || d[0] != 'T' || d[1] != 'P' || d[2] != 'F') throw new IOException("not TPF");
        int count = u32(d, 8);
        boolean utf16 = d[14] == 1;
        Map<String, Tex> out = new HashMap<>();
        for (int i = 0; i < count; i++) {
            int e = 0x10 + i * 0x14, off = u32(d, e), size = u32(d, e + 4), no = u32(d, e + 12);
            String name = str(d, no, utf16);
            try {
                out.put(name, decode(d, off, size));
            } catch (IOException ignored) {
                // A format we do not need (normal or specular maps).
            }
        }
        return out;
    }

    /** NVN texture at d[o .. o + size): first level, BC1 or BC3, block-linear (layout as src/hle/nvn/layout.cpp). */
    static Tex decode(byte[] d, int o, int size) throws IOException {
        if (size < 0x200 || d[o] != 'D' || d[o + 1] != 'F' || d[o + 2] != 'v' || d[o + 3] != 'N') throw new IOException("not NVN");
        int w = u32(d, o + 0x40), h = u32(d, o + 0x44), fmt = u32(d, o + 0x50);
        int bpb = fmt == 66 ? 8 : fmt == 68 ? 16 : 0;
        if (bpb == 0) throw new IOException("format " + fmt);
        int bw = (w + 3) / 4, bh = (h + 3) / 4;
        int rowBytes = bw * bpb, bhl = 4;
        while (bhl > 0 && bh <= (8 << (bhl - 1))) bhl--;
        int blockSize = ((rowBytes + 63) / 64) << (9 + bhl);
        int[] px = new int[bw * 4 * bh * 4];
        int[] blk = new int[16];
        int pw = bw * 4;
        for (int by = 0; by < bh; by++)
            for (int bx = 0; bx < bw; bx++) {
                int x = bx * bpb, gobY = by / 8;
                int off = (gobY >> bhl) * blockSize + ((gobY & ((1 << bhl) - 1)) << 9) + ((x / 64) << (9 + bhl));
                off += ((x % 64) / 32) * 256 + ((by % 8) / 2) * 64 + ((x % 32) / 16) * 32 + (by % 2) * 16 + (x % 16);
                int at = o + 0x200 + off;
                if (at + bpb > o + size) continue;
                if (bpb == 8) bc1(d, at, blk, true);
                else bc3(d, at, blk);
                for (int j = 0; j < 4; j++) System.arraycopy(blk, j * 4, px, (by * 4 + j) * pw + bx * 4, 4);
            }
        if (pw != w) {  // crop the block padding
            int[] c = new int[w * h];
            for (int y = 0; y < h; y++) System.arraycopy(px, y * pw, c, y * w, w);
            px = c;
        }
        return new Tex(w, h, px);
    }

    static void bc1(byte[] b, int o, int[] out, boolean punch) {
        int c0 = u16(b, o), c1 = u16(b, o + 2);
        int[] r = new int[4], g = new int[4], bl = new int[4], a = {255, 255, 255, 255};
        r[0] = (c0 >> 11 & 31) * 255 / 31; g[0] = (c0 >> 5 & 63) * 255 / 63; bl[0] = (c0 & 31) * 255 / 31;
        r[1] = (c1 >> 11 & 31) * 255 / 31; g[1] = (c1 >> 5 & 63) * 255 / 63; bl[1] = (c1 & 31) * 255 / 31;
        if (c0 > c1 || !punch) {
            r[2] = (2 * r[0] + r[1]) / 3; g[2] = (2 * g[0] + g[1]) / 3; bl[2] = (2 * bl[0] + bl[1]) / 3;
            r[3] = (r[0] + 2 * r[1]) / 3; g[3] = (g[0] + 2 * g[1]) / 3; bl[3] = (bl[0] + 2 * bl[1]) / 3;
        } else {
            r[2] = (r[0] + r[1]) / 2; g[2] = (g[0] + g[1]) / 2; bl[2] = (bl[0] + bl[1]) / 2;
            r[3] = g[3] = bl[3] = 0;
            a[3] = 0;
        }
        int bits = u32(b, o + 4);
        for (int i = 0; i < 16; i++) {
            int c = bits >> (2 * i) & 3;
            out[i] = a[c] << 24 | r[c] << 16 | g[c] << 8 | bl[c];
        }
    }

    static void bc3(byte[] b, int o, int[] out) {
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
        bc1(b, o + 8, out, false);
        for (int i = 0; i < 16; i++) out[i] = (out[i] & 0xFFFFFF) | a[(int) (abits >> (3 * i) & 7)] << 24;
    }

    // ---- the model ----------------------------------------------------------------------------------------------

    private void parse(byte[] d, Map<String, Tex> texs) throws IOException {
        if (d.length < 0x80 || d[0] != 'F' || d[1] != 'L' || d[2] != 'V' || d[3] != 'E' || d[4] != 'R')
            throw new IOException("not FLVER");
        int ver = u32(d, 8), doff = u32(d, 0x0C);
        int ndum = u32(d, 0x14), nmat = u32(d, 0x18), nbone = u32(d, 0x1C), nmesh = u32(d, 0x20), nvb = u32(d, 0x24);
        boolean utf16 = d[0x49] != 0, idx32 = d[0x48] == 32;
        int nfs = u32(d, 0x50), nlay = u32(d, 0x54), ntex = u32(d, 0x58);
        if (ver != 0x2000C) throw new IOException("FLVER version " + Integer.toHexString(ver));
        int o = 0x80 + ndum * 0x40;
        int matO = o;
        o += nmat * 0x30;
        int boneO = o;
        o += nbone * 0x90;
        int meshO = o;
        o += nmesh * 0x50;
        int fsO = o;
        o += nfs * 0x30;
        int vbO = o;
        o += nvb * 0x30;
        int layO = o;
        o += nlay * 0x20;
        int texO = o;
        if (texO + ntex * 0x30 > d.length) throw new IOException("FLVER cut short");

        // Bone world matrices (row vectors, 4x3 kept as 4x4).
        double[][] world = new double[nbone][];
        for (int i = 0; i < nbone; i++) {
            double[] m = null;
            int bi = i, guard = 0;
            while (bi >= 0 && bi < nbone && guard++ < 64) {
                int b = boneO + bi * 0x90;
                double[] l = local(f32(d, b), f32(d, b + 4), f32(d, b + 8), f32(d, b + 0x18), f32(d, b + 0x1C),
                        f32(d, b + 0x20), f32(d, b + 0x28), f32(d, b + 0x2C), f32(d, b + 0x30));
                m = m == null ? l : mul(m, l);
                bi = s16(d, b + 0x24);
            }
            world[i] = m;
        }

        for (int mi = 0; mi < nmesh; mi++) {
            int mo = meshO + mi * 0x50;
            int mat = u32(d, mo + 4), defBone = u32(d, mo + 0x10), boneCount = u32(d, mo + 0x14);
            int boneIdx = (int) u64(d, mo + 0x20);
            int fsCount = u32(d, mo + 0x28), fsIdx = (int) u64(d, mo + 0x30);
            int vbCount = u32(d, mo + 0x38), vbIdx = (int) u64(d, mo + 0x40);

            int mat0 = matO + mat * 0x30;
            String mtd = str(d, (int) u64(d, mat0 + 8), utf16);
            int tc = u32(d, mat0 + 0x10), ti = u32(d, mat0 + 0x14);
            String diffuse = null;
            for (int k = 0; k < tc; k++) {
                int t = texO + (ti + k) * 0x30;
                String type = str(d, (int) u64(d, t + 8), utf16), path = str(d, (int) u64(d, t), utf16);
                if (type.equals("g_Diffuse")) {
                    String n = path.substring(Math.max(path.lastIndexOf('\\'), path.lastIndexOf('/')) + 1);
                    int dot = n.lastIndexOf('.');
                    diffuse = dot > 0 ? n.substring(0, dot) : n;
                }
            }
            Mesh m = new Mesh();
            m.tex = diffuse == null ? null : texs.get(diffuse);
            if (m.tex == null) continue;
            m.blend = mtd.contains("_Alp");
            m.sword = diffuse.equals("o0200");

            // Vertices.
            int n = -1;
            for (int k = 0; k < vbCount; k++) {
                int vb = vbO + u32(d, vbIdx + k * 4) * 0x30;
                int layout = u32(d, vb + 4), vsize = u32(d, vb + 8), count = u32(d, vb + 12);
                int boff = doff + (int) u64(d, vb + 0x20);
                if (n < 0) {
                    n = count;
                    m.pos = new float[n * 3];
                    m.nrm = new float[n * 3];
                    m.uv = new float[n * 2];
                    m.alpha = new float[n];
                    java.util.Arrays.fill(m.alpha, 1f);
                }
                int lo = layO + layout * 0x20, mc = u32(d, lo), mem = (int) u64(d, lo + 0x10);
                boolean haveUv = false;
                int[] boneOf = new int[count];
                for (int j = 0; j < mc; j++) {
                    int me = mem + j * 0x14, so = u32(d, me + 4), type = u32(d, me + 8), sem = u32(d, me + 12);
                    for (int v = 0; v < count; v++) {
                        int p = boff + v * vsize + so;
                        if (sem == 0 && type == 0x02) {
                            m.pos[v * 3] = f32(d, p);
                            m.pos[v * 3 + 1] = f32(d, p + 4);
                            m.pos[v * 3 + 2] = f32(d, p + 8);
                        } else if (sem == 3 && type != 0x03) {
                            for (int c = 0; c < 3; c++) m.nrm[v * 3 + c] = ((d[p + c] & 255) - 127) / 127f;
                        } else if (sem == 5 && type == 0x15 && !haveUv) {
                            m.uv[v * 2] = s16(d, p) / 1024f;
                            m.uv[v * 2 + 1] = s16(d, p + 2) / 1024f;
                        } else if (sem == 5 && type == 0x16 && !haveUv) {
                            m.uv[v * 2] = s16(d, p) / 1024f;
                            m.uv[v * 2 + 1] = s16(d, p + 2) / 1024f;
                        } else if (sem == 2 && (type == 0x11 || type == 0x2F || type == 0x13)) {
                            boneOf[v] = d[p] & 255;
                        } else if (sem == 0xA && type != 0x03) {
                            m.alpha[v] = (d[p + 3] & 255) / 255f;
                        }
                    }
                    if (sem == 5 && (type == 0x15 || type == 0x16)) haveUv = true;
                }
                // Into model space through the vertex's bone (static meshes: one bone per mesh).
                for (int v = 0; v < count; v++) {
                    int b = boneCount > 0 ? u32(d, boneIdx + Math.min(boneOf[v], boneCount - 1) * 4) : defBone;
                    double[] w = b >= 0 && b < nbone ? world[b] : null;
                    if (w == null) continue;
                    float x = m.pos[v * 3], y = m.pos[v * 3 + 1], z = m.pos[v * 3 + 2];
                    m.pos[v * 3] = (float) (x * w[0] + y * w[4] + z * w[8] + w[12]);
                    m.pos[v * 3 + 1] = (float) (x * w[1] + y * w[5] + z * w[9] + w[13]);
                    m.pos[v * 3 + 2] = (float) (x * w[2] + y * w[6] + z * w[10] + w[14]);
                    x = m.nrm[v * 3];
                    y = m.nrm[v * 3 + 1];
                    z = m.nrm[v * 3 + 2];
                    double nx = x * w[0] + y * w[4] + z * w[8], ny = x * w[1] + y * w[5] + z * w[9],
                            nz = x * w[2] + y * w[6] + z * w[10];
                    double len = Math.sqrt(nx * nx + ny * ny + nz * nz) + 1e-9;
                    m.nrm[v * 3] = (float) (nx / len);
                    m.nrm[v * 3 + 1] = (float) (ny / len);
                    m.nrm[v * 3 + 2] = (float) (nz / len);
                }
                break;  // one vertex buffer per mesh here
            }
            if (n <= 0) continue;

            // Faces: the full-detail face set (flags 0), triangle strips with 0xFFFF restarts.
            int use = -1;
            for (int k = 0; k < fsCount; k++) {
                int f = fsO + u32(d, fsIdx + k * 4) * 0x30;
                if (u32(d, f) == 0) {
                    use = f;
                    break;
                }
                if (use < 0) use = f;
            }
            if (use < 0) continue;
            boolean strip = d[use + 4] != 0;
            int ic = u32(d, use + 8), io = doff + (int) u64(d, use + 0x10);
            int[] idx = new int[ic];
            for (int k = 0; k < ic; k++) idx[k] = idx32 ? u32(d, io + k * 4) : u16(d, io + k * 2);
            int[] tris = new int[strip ? Math.max(0, ic - 2) * 3 : ic];
            int t = 0;
            if (strip) {
                boolean flip = false;
                int restart = idx32 ? -1 : 0xFFFF;
                for (int k = 0; k + 2 < ic; k++) {
                    int a = idx[k], b = idx[k + 1], c = idx[k + 2];
                    if (a == restart || b == restart || c == restart) {
                        flip = false;
                        continue;
                    }
                    if (a != b && b != c && a != c && a < n && b < n && c < n) {
                        tris[t++] = a;
                        tris[t++] = flip ? c : b;
                        tris[t++] = flip ? b : c;
                    }
                    flip = !flip;
                }
            } else {
                for (int k = 0; k + 2 < ic; k += 3)
                    if (idx[k] < n && idx[k + 1] < n && idx[k + 2] < n) {
                        tris[t++] = idx[k];
                        tris[t++] = idx[k + 1];
                        tris[t++] = idx[k + 2];
                    }
            }
            m.tris = java.util.Arrays.copyOf(tris, t);
            meshes.add(m);
        }
        if (meshes.isEmpty()) throw new IOException("o0200: no meshes");
        // Solid meshes first, blended ones after.
        meshes.sort((a, b) -> Boolean.compare(a.blend, b.blend));
    }

    private static double[] local(double tx, double ty, double tz, double rx, double ry, double rz, double sx, double sy,
            double sz) {
        double cx = Math.cos(rx), snx = Math.sin(rx), cy = Math.cos(ry), sny = Math.sin(ry), cz = Math.cos(rz), snz = Math.sin(rz);
        double[] S = {sx, 0, 0, 0, 0, sy, 0, 0, 0, 0, sz, 0, 0, 0, 0, 1};
        double[] RX = {1, 0, 0, 0, 0, cx, snx, 0, 0, -snx, cx, 0, 0, 0, 0, 1};
        double[] RY = {cy, 0, -sny, 0, 0, 1, 0, 0, sny, 0, cy, 0, 0, 0, 0, 1};
        double[] RZ = {cz, snz, 0, 0, -snz, cz, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
        double[] T = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, tx, ty, tz, 1};
        return mul(mul(mul(mul(S, RX), RZ), RY), T);
    }

    private static double[] mul(double[] a, double[] b) {
        double[] r = new double[16];
        for (int i = 0; i < 4; i++)
            for (int j = 0; j < 4; j++) {
                double s = 0;
                for (int k = 0; k < 4; k++) s += a[i * 4 + k] * b[k * 4 + j];
                r[i * 4 + j] = s;
            }
        return r;
    }

    // ---- the camera (shared with the flames) --------------------------------------------------------------------

    static final double[] EYE = {0, 1.05, 2.75}, TARGET = {0, 0.5, 0};
    static final double FOV = Math.toRadians(30);
    static final double[] FIRE = {0.0, 0.5, 0.12};       // the fire's light
    static final double[] FLAME_BASE = {0.0, 0.24, 0.02}; // where the flames start, on the mound

    /** Camera axes: right, up, back. */
    static double[][] axes() {
        double[] fz = norm(sub(EYE, TARGET));
        double[] fx = norm(cross(new double[] {0, 1, 0}, fz));
        return new double[][] {fx, cross(fz, fx), fz};
    }

    /** A model point on a size x size image: {x, y, pixels per metre at that depth}. */
    static double[] project(double[] p, int size) {
        double[][] a = axes();
        double fl = 0.5 * size / Math.tan(FOV / 2);
        double[] rel = sub(p, EYE);
        double cz = -dot(rel, a[2]);
        return new double[] {size / 2.0 + dot(rel, a[0]) / cz * fl, size / 2.0 - dot(rel, a[1]) / cz * fl, fl / cz};
    }

    static double[] sub(double[] a, double[] b) {
        return new double[] {a[0] - b[0], a[1] - b[1], a[2] - b[2]};
    }

    static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    static double[] cross(double[] a, double[] b) {
        return new double[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    static double[] norm(double[] a) {
        double l = Math.sqrt(dot(a, a));
        return new double[] {a[0] / l, a[1] / l, a[2] / l};
    }

    // ---- drawing ------------------------------------------------------------------------------------------------

    /**
     * The bonfire on black, size x size ARGB pixels (opaque). lit: warm light from the fire and the sword's glow;
     * otherwise cold light from above. Drawn at twice the size and averaged down (smooth edges).
     */
    int[] render(int size, boolean lit) {
        final int ss = 2, S = size * ss;
        float[] img = new float[S * S * 3];
        float[] zb = new float[S * S];
        java.util.Arrays.fill(zb, Float.MAX_VALUE);
        double[][] ax = axes();
        double fl = 0.5 * S / Math.tan(FOV / 2);
        double[] lu = norm(new double[] {-0.35, 0.8, 0.5});

        for (Mesh m : meshes) {
            int n = m.pos.length / 3;
            float[] sx = new float[n], sy = new float[n], iz = new float[n], lr = new float[n], lg = new float[n], lb = new float[n];
            for (int v = 0; v < n; v++) {
                double px = m.pos[v * 3], py = m.pos[v * 3 + 1], pz = m.pos[v * 3 + 2];
                double rx = px - EYE[0], ry = py - EYE[1], rz = pz - EYE[2];
                double cz = -(rx * ax[2][0] + ry * ax[2][1] + rz * ax[2][2]);
                sx[v] = (float) (S / 2.0 + (rx * ax[0][0] + ry * ax[0][1] + rz * ax[0][2]) / cz * fl);
                sy[v] = (float) (S / 2.0 - (rx * ax[1][0] + ry * ax[1][1] + rz * ax[1][2]) / cz * fl);
                iz[v] = (float) (1 / cz);
                double nx = m.nrm[v * 3], ny = m.nrm[v * 3 + 1], nz = m.nrm[v * 3 + 2];
                double r, g, b;
                if (lit) {
                    double dx = FIRE[0] - px, dy = FIRE[1] - py, dz = FIRE[2] - pz;
                    double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    double diff = Math.max(0, (nx * dx + ny * dy + nz * dz) / dist) * 0.55 + 0.45;
                    double att = 1.05 / (1 + 4.0 * dist * dist);
                    r = diff * att + 0.05;
                    g = diff * att * 0.55 + 0.045;
                    b = diff * att * 0.22 + 0.05;
                } else {
                    double k = 0.08 + 0.38 * Math.max(0, nx * lu[0] + ny * lu[1] + nz * lu[2]);
                    r = k * 0.78;
                    g = k * 0.8;
                    b = k * 0.86;
                }
                double rad = Math.hypot(px, pz), fade = Math.pow(Math.min(1, Math.max(0, (0.78 - rad) / 0.4)), 1.5);
                lr[v] = (float) (r * fade);
                lg[v] = (float) (g * fade);
                lb[v] = (float) (b * fade);
            }
            Tex T = m.tex;
            int[] tri = m.tris;
            for (int t = 0; t + 2 < tri.length; t += 3) {
                int a = tri[t], b = tri[t + 1], c = tri[t + 2];
                float x0 = sx[a], y0 = sy[a], x1 = sx[b], y1 = sy[b], x2 = sx[c], y2 = sy[c];
                float den = (y1 - y2) * (x0 - x2) + (x2 - x1) * (y0 - y2);
                if (Math.abs(den) < 1e-9f) continue;
                int minX = Math.max(0, (int) Math.floor(Math.min(x0, Math.min(x1, x2))));
                int maxX = Math.min(S - 1, (int) Math.ceil(Math.max(x0, Math.max(x1, x2))));
                int minY = Math.max(0, (int) Math.floor(Math.min(y0, Math.min(y1, y2))));
                int maxY = Math.min(S - 1, (int) Math.ceil(Math.max(y0, Math.max(y1, y2))));
                for (int y = minY; y <= maxY; y++) {
                    float gy = y + 0.5f;
                    for (int x = minX; x <= maxX; x++) {
                        float gx = x + 0.5f;
                        float w0 = ((y1 - y2) * (gx - x2) + (x2 - x1) * (gy - y2)) / den;
                        float w1 = ((y2 - y0) * (gx - x2) + (x0 - x2) * (gy - y2)) / den;
                        float w2 = 1 - w0 - w1;
                        if (w0 < 0 || w1 < 0 || w2 < 0) continue;
                        float zi = w0 * iz[a] + w1 * iz[b] + w2 * iz[c], z = 1 / zi;
                        int pi = y * S + x;
                        if (z >= zb[pi]) continue;
                        float q0 = w0 * iz[a] * z, q1 = w1 * iz[b] * z, q2 = w2 * iz[c] * z;  // perspective-correct
                        float u = q0 * m.uv[a * 2] + q1 * m.uv[b * 2] + q2 * m.uv[c * 2];
                        float vv = q0 * m.uv[a * 2 + 1] + q1 * m.uv[b * 2 + 1] + q2 * m.uv[c * 2 + 1];
                        int s = sample(T, u, vv);
                        float sa = (s >>> 24) / 255f, tr = (s >> 16 & 255) / 255f, tg = (s >> 8 & 255) / 255f, tb = (s & 255) / 255f;
                        float al = m.blend ? sa * (q0 * m.alpha[a] + q1 * m.alpha[b] + q2 * m.alpha[c]) : 1f;
                        if (m.blend ? al <= 0.02f : (!m.sword && sa < 0.3f)) continue;
                        float r = tr * (q0 * lr[a] + q1 * lr[b] + q2 * lr[c]);
                        float g = tg * (q0 * lg[a] + q1 * lg[b] + q2 * lg[c]);
                        float bb = tb * (q0 * lb[a] + q1 * lb[b] + q2 * lb[c]);
                        if (m.sword && lit) {  // the ember glow in the sword's own texture
                            r += tr * tr * 1.08f;
                            g += tg * tg * 0.45f;
                            bb += tb * tb * 0.135f;
                        }
                        int o = pi * 3;
                        if (m.blend) {
                            img[o] = img[o] * (1 - al) + r * al;
                            img[o + 1] = img[o + 1] * (1 - al) + g * al;
                            img[o + 2] = img[o + 2] * (1 - al) + bb * al;
                        } else {
                            img[o] = r;
                            img[o + 1] = g;
                            img[o + 2] = bb;
                            zb[pi] = z;
                        }
                    }
                }
            }
        }
        // Average 2x2, gamma, pack.
        int[] out = new int[size * size];
        for (int y = 0; y < size; y++)
            for (int x = 0; x < size; x++) {
                float r = 0, g = 0, b = 0;
                for (int j = 0; j < ss; j++)
                    for (int i = 0; i < ss; i++) {
                        int o = ((y * ss + j) * S + x * ss + i) * 3;
                        r += img[o];
                        g += img[o + 1];
                        b += img[o + 2];
                    }
                float k = 1f / (ss * ss);
                out[y * size + x] = 0xFF000000 | ch(r * k) << 16 | ch(g * k) << 8 | ch(b * k);
            }
        return out;
    }

    private static int ch(float v) {
        if (!(v > 0)) return 0;
        return Math.min(255, Math.round((float) Math.pow(Math.min(v, 1f), 1 / 1.1) * 255));
    }

    /** Bilinear, wrapping. */
    private static int sample(Tex t, float u, float v) {
        float fx = u * t.w - 0.5f, fy = v * t.h - 0.5f;
        int x0 = (int) Math.floor(fx), y0 = (int) Math.floor(fy);
        float ax = fx - x0, ay = fy - y0;
        int xa = Math.floorMod(x0, t.w), xb = Math.floorMod(x0 + 1, t.w);
        int ya = Math.floorMod(y0, t.h), yb = Math.floorMod(y0 + 1, t.h);
        int p00 = t.px[ya * t.w + xa], p10 = t.px[ya * t.w + xb], p01 = t.px[yb * t.w + xa], p11 = t.px[yb * t.w + xb];
        int out = 0;
        for (int sh = 0; sh <= 24; sh += 8) {
            float c = ((p00 >>> sh & 255) * (1 - ax) + (p10 >>> sh & 255) * ax) * (1 - ay)
                    + ((p01 >>> sh & 255) * (1 - ax) + (p11 >>> sh & 255) * ax) * ay;
            out |= Math.round(c) << sh;
        }
        return out;
    }
}
