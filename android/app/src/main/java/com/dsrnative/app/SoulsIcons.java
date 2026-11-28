package com.dsrnative.app;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

import java.util.HashMap;
import java.util.Map;

/**
 * The touch controls' icons, drawn as vectors (a Dark Souls look: a longsword, a greatsword with an ember slash, an
 * estus flask, a heater shield, a roll, a gauntlet, the lock-on reticle, a cog with an ember heart and the coiled
 * sword of a bonfire). Each icon is a list of layers on a 100 x 100 box; a layer is a path (absolute M, L, Q, C, Z
 * commands), a fill and a stroke from the palette, a stroke width and an opacity. A pressed button (light background)
 * uses the inverted palette.
 */
final class SoulsIcons {
    // Palette: L parchment, G gold, D ink, E ember, F flame, S steel, T steel shadow, R leather, K dark steel.
    private static final int[] NORMAL = {0xFFF2E3B3, 0xFFC9A55C, 0xFF1B1408, 0xFFE2762B, 0xFFFFC46B, 0xFFD5DADD, 0xFFAEB6BB, 0xFF8A5A2B, 0xFF39414A};
    private static final int[] PRESSED = {0xFF2A2110, 0xFF4A3A14, 0xFFF4EBCF, 0xFF9A3F0C, 0xFFB5651C, 0xFF34302A, 0xFF26231D, 0xFF4A2C10, 0xFFCFC8B0};

    private static final class Layer {
        final Path path = new Path();
        final int fill, stroke;
        final float width, alpha;

        Layer(String d, int fill, int stroke, float width, float alpha) {
            this.fill = fill;
            this.stroke = stroke;
            this.width = width;
            this.alpha = alpha;
            parse(d, path);
        }
    }

    private static Layer L(String d, int fill, int stroke, float width, float alpha) {
        return new Layer(d, fill, stroke, width, alpha);
    }

    /** Path data: absolute M, L, Q, C and Z commands, numbers separated by spaces. */
    private static void parse(String d, Path p) {
        final String[] t = d.trim().split("\\s+");
        int i = 0;
        while (i < t.length) {
            final char cmd = t[i++].charAt(0);
            switch (cmd) {
                case 'M':
                    p.moveTo(f(t[i]), f(t[i + 1]));
                    i += 2;
                    break;
                case 'L':
                    p.lineTo(f(t[i]), f(t[i + 1]));
                    i += 2;
                    break;
                case 'Q':
                    p.quadTo(f(t[i]), f(t[i + 1]), f(t[i + 2]), f(t[i + 3]));
                    i += 4;
                    break;
                case 'C':
                    p.cubicTo(f(t[i]), f(t[i + 1]), f(t[i + 2]), f(t[i + 3]), f(t[i + 4]), f(t[i + 5]));
                    i += 6;
                    break;
                case 'Z':
                    p.close();
                    break;
                default:
                    return;
            }
        }
    }

    private static float f(String s) {
        return Float.parseFloat(s);
    }

    private static final Map<String, Layer[]> ICONS = new HashMap<>();

    static {
        ICONS.put("attack", new Layer[] {
            L("M 82.5 17.5 L 80.1 30.6 L 49.6 61 L 39 50.4 L 69.4 19.9 Z", 5, 2, 2.4f, 1f),
            L("M 82.5 17.5 L 80.1 30.6 L 49.6 61 L 44.3 55.7 Z", 6, -1, 0f, 1f),
            L("M 74 26 L 47.9 52.1", -1, 2, 1.6f, 1f),
            L("M 32 41.9 L 58.1 68 Q 60.6 70.5 58.1 73 L 57.4 73.7 Q 54.9 76.2 52.5 73.7 L 26.3 47.5 Q 23.8 45.1 26.3 42.6 L 27 41.9 Q 29.5 39.4 32 41.9 Z", 1, 2, 2.2f, 1f),
            L("M 30.3 45.9 C 28.7 47.5 26 47.5 24.4 45.9 C 22.8 44.3 22.8 41.6 24.4 40 C 26 38.3 28.7 38.3 30.3 40 C 32 41.6 32 44.3 30.3 45.9 Z", 1, 2, 2f, 1f),
            L("M 60 75.6 C 58.4 77.2 55.7 77.2 54.1 75.6 C 52.5 74 52.5 71.3 54.1 69.7 C 55.7 68 58.4 68 60 69.7 C 61.7 71.3 61.7 74 60 75.6 Z", 1, 2, 2f, 1f),
            L("M 38.8 60 L 40 61.2 Q 41.9 63.1 40 64.9 L 31.7 73.3 Q 29.8 75.1 28 73.3 L 26.7 72 Q 24.9 70.2 26.7 68.3 L 35.1 60 Q 36.9 58.1 38.8 60 Z", 7, 2, 2f, 1f),
            L("M 33.4 61.7 L 39.7 65.2", -1, 2, 1.3f, 1f),
            L("M 29.8 65.2 L 36.2 68.7", -1, 2, 1.3f, 1f),
            L("M 26.3 68.7 L 32.7 72.3", -1, 2, 1.3f, 1f),
            L("M 28.1 79 C 26.1 80.9 23 80.9 21 79 C 19.1 77 19.1 73.9 21 71.9 C 23 70 26.1 70 28.1 71.9 C 30 73.9 30 77 28.1 79 Z", 1, 2, 2.2f, 1f)});
        ICONS.put("heavy", new Layer[] {
            L("M 8 74 C 8 40 30 14 74 10 C 48 22 34 44 32 74 Z", 3, -1, 0f, 0.9f),
            L("M 14 78 C 14 48 34 24 70 16 C 46 30 34 52 33 78 Z", 4, -1, 0f, 0.55f),
            L("M 79.9 20.1 L 78.6 32.8 L 51.3 60.2 L 39.8 48.7 L 67.2 21.4 Z", 5, 2, 2.4f, 1f),
            L("M 79.9 20.1 L 78.6 32.8 L 51.3 60.2 L 45.5 54.5 Z", 6, -1, 0f, 1f),
            L("M 72.3 27.7 L 48.7 51.3", -1, 2, 1.6f, 1f),
            L("M 33.1 40.8 L 59.2 66.9 Q 61.5 69.1 59.2 71.3 L 58.6 72 Q 56.4 74.2 54.1 72 L 28 45.9 Q 25.8 43.6 28 41.4 L 28.7 40.8 Q 30.9 38.5 33.1 40.8 Z", 1, 2, 2.2f, 1f),
            L("M 31.7 44.4 C 30.2 45.9 27.8 45.9 26.3 44.4 C 24.8 42.9 24.8 40.5 26.3 39.1 C 27.8 37.6 30.2 37.6 31.7 39.1 C 33.1 40.5 33.1 42.9 31.7 44.4 Z", 1, 2, 2f, 1f),
            L("M 60.9 73.7 C 59.5 75.2 57.1 75.2 55.6 73.7 C 54.1 72.2 54.1 69.8 55.6 68.3 C 57.1 66.9 59.5 66.9 60.9 68.3 C 62.4 69.8 62.4 72.2 60.9 73.7 Z", 1, 2, 2f, 1f),
            L("M 40.5 58.3 L 41.7 59.5 Q 43.3 61.1 41.7 62.8 L 34.8 69.7 Q 33.1 71.3 31.5 69.7 L 30.3 68.5 Q 28.7 66.9 30.3 65.2 L 37.2 58.3 Q 38.9 56.7 40.5 58.3 Z", 7, 2, 2f, 1f),
            L("M 35.7 59.9 L 41.4 63", -1, 2, 1.3f, 1f),
            L("M 32.5 63 L 38.2 66.2", -1, 2, 1.3f, 1f),
            L("M 29.3 66.2 L 35 69.4", -1, 2, 1.3f, 1f),
            L("M 31.5 74.8 C 29.8 76.6 26.9 76.6 25.2 74.8 C 23.4 73.1 23.4 70.2 25.2 68.5 C 26.9 66.7 29.8 66.7 31.5 68.5 C 33.3 70.2 33.3 73.1 31.5 74.8 Z", 1, 2, 2.2f, 1f)});
        ICONS.put("item", new Layer[] {
            L("M 47 4 L 53 4 Q 56 4 56 7 L 56 11 Q 56 14 53 14 L 47 14 Q 44 14 44 11 L 44 7 Q 44 4 47 4 Z", 7, 2, 2.2f, 1f),
            L("M 42 13 L 58 13 Q 61 13 61 16 L 61 17 Q 61 20 58 20 L 42 20 Q 39 20 39 17 L 39 16 Q 39 13 42 13 Z", 1, 2, 2.2f, 1f),
            L("M 43 20 L 57 20 L 57 38 L 43 38 Z", 8, 1, 3f, 1f),
            L("M 77 64 C 77 78.9 64.9 91 50 91 C 35.1 91 23 78.9 23 64 C 23 49.1 35.1 37 50 37 C 64.9 37 77 49.1 77 64 Z", 8, 1, 3.4f, 1f),
            L("M 73.8 67.3 L 73 70.7 L 71.9 73.9 L 70.2 76.9 L 68.2 79.7 L 65.7 82.1 L 63 84.2 L 60 85.8 L 56.8 87 L 53.4 87.8 L 50 88 L 46.6 87.8 L 43.2 87 L 40 85.8 L 37 84.2 L 34.3 82.1 L 31.8 79.7 L 29.8 76.9 L 28.1 73.9 L 27 70.7 L 26.2 67.3 Z", 3, -1, 0f, 1f),
            L("M 72.6 72.2 L 71 75.5 L 69 78.6 L 66.6 81.3 L 63.8 83.7 L 60.6 85.5 L 57.2 86.9 L 53.7 87.7 L 50 88 L 46.3 87.7 L 42.8 86.9 L 39.4 85.5 L 36.2 83.7 L 33.4 81.3 L 31 78.6 L 29 75.5 L 27.4 72.2 L 36.1 72 L 38.1 74.7 L 40.6 76.9 L 43.5 78.6 L 46.7 79.7 L 50 80 L 53.3 79.7 L 56.5 78.6 L 59.4 76.9 L 61.9 74.7 L 63.9 72 Z", 4, -1, 0f, 0.55f),
            L("M 36 60 L 64 60", -1, 4, 2.2f, 1f),
            L("M 30.7 58.8 L 31.4 56.5 L 32.5 54.4 L 33.7 52.4 L 35.3 50.5 L 37 48.8 L 38.9 47.4 L 41 46.2 L 43.2 45.2", -1, 0, 3f, 0.85f),
            L("M 60.4 74 C 60.4 75.3 59.3 76.4 58 76.4 C 56.7 76.4 55.6 75.3 55.6 74 C 55.6 72.7 56.7 71.6 58 71.6 C 59.3 71.6 60.4 72.7 60.4 74 Z", 4, -1, 0f, 1f),
            L("M 45.8 78 C 45.8 79 45 79.8 44 79.8 C 43 79.8 42.2 79 42.2 78 C 42.2 77 43 76.2 44 76.2 C 45 76.2 45.8 77 45.8 78 Z", 4, -1, 0f, 1f)});
        ICONS.put("guard", new Layer[] {
            L("M 20 10 L 80 10 L 80 46 C 80 70 64 84 50 95 C 36 84 20 70 20 46 Z", 8, 1, 3.6f, 1f),
            L("M 25.4 17.6 L 74.6 17.6 L 74.6 47.1 C 74.6 66.8 61.5 78.2 50 87.3 C 38.5 78.2 25.4 66.8 25.4 47.1 Z", -1, 0, 1.6f, 0.7f),
            L("M 44 15 L 56 15 L 56 66 L 50 78 L 44 66 Z", 1, 2, 1.8f, 1f),
            L("M 31 30 L 69 30 Q 71 30 71 32 L 71 37 Q 71 39 69 39 L 31 39 Q 29 39 29 37 L 29 32 Q 29 30 31 30 Z", 1, 2, 1.8f, 1f),
            L("M 55.5 34.5 C 55.5 37.5 53 40 50 40 C 47 40 44.5 37.5 44.5 34.5 C 44.5 31.5 47 29 50 29 C 53 29 55.5 31.5 55.5 34.5 Z", 0, 2, 1.6f, 1f),
            L("M 26 14 L 26 40", -1, 0, 2f, 0.35f)});
        ICONS.put("dodge", new Layer[] {
            L("M 78.6 66.5 L 75 71.5 L 70.6 75.8 L 65.4 79.2 L 59.7 81.5 L 53.7 82.8 L 47.5 82.9 L 41.5 81.9 L 35.7 79.7 L 30.4 76.6 L 25.8 72.4 L 22.1 67.6 L 19.3 62.1 L 17.6 56.1 L 17 50 L 17.6 43.9 L 19.3 37.9 L 22.1 32.4 L 25.8 27.6 L 30.4 23.4 L 35.7 20.3 L 41.5 18.1 L 47.5 17.1 L 53.7 17.2 L 59.7 18.5 L 65.4 20.8 L 70.6 24.2 L 75 28.5 L 78.6 33.5", -1, 1, 7.5f, 1f),
            L("M 86.1 46.5 L 89 27.5 L 68.2 39.5 Z", 1, 2, 2f, 1f),
            L("M 36 58 C 36 40 56 34 66 46 C 60 42 46 44 44 56 C 43 64 52 68 58 62 C 54 76 36 74 36 58 Z", 0, 2, 2f, 1f),
            L("M 66 40 C 66 43.3 63.3 46 60 46 C 56.7 46 54 43.3 54 40 C 54 36.7 56.7 34 60 34 C 63.3 34 66 36.7 66 40 Z", 5, 2, 2f, 1f),
            L("M 5 30 L 16 30", -1, 1, 3f, 0.7f),
            L("M 5 47 L 16 47", -1, 1, 3f, 0.7f),
            L("M 5 64 L 16 64", -1, 1, 3f, 0.7f)});
        ICONS.put("use", new Layer[] {
            L("M 33.5 80 L 66.5 80 Q 70 80 70 83.5 L 70 87.5 Q 70 91 66.5 91 L 33.5 91 Q 30 91 30 87.5 L 30 83.5 Q 30 80 33.5 80 Z", 7, 1, 2.4f, 1f),
            L("M 7.7 54.9 L 7.7 54.9 Q 12 51.5 15.4 55.8 L 25.8 69.2 Q 29.2 73.6 24.9 77 L 24.9 77 Q 20.6 80.3 17.2 76 L 6.7 62.6 Q 3.3 58.3 7.7 54.9 Z", 1, 2, 2.2f, 1f),
            L("M 36.7 26 L 36.8 26 Q 41.5 26 41.5 30.7 L 41.5 65.3 Q 41.5 70 36.8 70 L 36.7 70 Q 32 70 32 65.3 L 32 30.7 Q 32 26 36.7 26 Z", 1, 2, 2f, 1f),
            L("M 33.5 43 L 40 43", -1, 2, 1.4f, 1f),
            L("M 46.7 16 L 46.8 16 Q 51.5 16 51.5 20.7 L 51.5 65.3 Q 51.5 70 46.8 70 L 46.7 70 Q 42 70 42 65.3 L 42 20.7 Q 42 16 46.7 16 Z", 1, 2, 2f, 1f),
            L("M 43.5 33 L 50 33", -1, 2, 1.4f, 1f),
            L("M 56.7 19 L 56.8 19 Q 61.5 19 61.5 23.7 L 61.5 65.3 Q 61.5 70 56.8 70 L 56.7 70 Q 52 70 52 65.3 L 52 23.7 Q 52 19 56.7 19 Z", 1, 2, 2f, 1f),
            L("M 53.5 36 L 60 36", -1, 2, 1.4f, 1f),
            L("M 66.7 29 L 66.8 29 Q 71.5 29 71.5 33.7 L 71.5 65.3 Q 71.5 70 66.8 70 L 66.7 70 Q 62 70 62 65.3 L 62 33.7 Q 62 29 66.7 29 Z", 1, 2, 2f, 1f),
            L("M 63.5 46 L 70 46", -1, 2, 1.4f, 1f),
            L("M 39 46 L 64 46 Q 73 46 73 55 L 73 75 Q 73 84 64 84 L 39 84 Q 30 84 30 75 L 30 55 Q 30 46 39 46 Z", 1, 2, 2.2f, 1f),
            L("M 38 58 L 65 58", -1, 2, 1.6f, 0.8f),
            L("M 54.9 68 C 54.9 69.9 53.4 71.4 51.5 71.4 C 49.6 71.4 48.1 69.9 48.1 68 C 48.1 66.1 49.6 64.6 51.5 64.6 C 53.4 64.6 54.9 66.1 54.9 68 Z", 3, 2, 1.2f, 1f)});
        ICONS.put("lock", new Layer[] {
            L("M 69 50 C 69 60.5 60.5 69 50 69 C 39.5 69 31 60.5 31 50 C 31 39.5 39.5 31 50 31 C 60.5 31 69 39.5 69 50 Z", -1, 1, 4.5f, 1f),
            L("M 56 50 C 56 53.3 53.3 56 50 56 C 46.7 56 44 53.3 44 50 C 44 46.7 46.7 44 50 44 C 53.3 44 56 46.7 56 50 Z", 3, 2, 1.6f, 1f),
            L("M 50 8 L 50 26", -1, 1, 5.5f, 1f),
            L("M 92 50 L 74 50", -1, 1, 5.5f, 1f),
            L("M 50 92 L 50 74", -1, 1, 5.5f, 1f),
            L("M 8 50 L 26 50", -1, 1, 5.5f, 1f),
            L("M 68.4 31.6 L 62.7 37.3", -1, 0, 3f, 0.8f),
            L("M 68.4 68.4 L 62.7 62.7", -1, 0, 3f, 0.8f),
            L("M 31.6 68.4 L 37.3 62.7", -1, 0, 3f, 0.8f),
            L("M 31.6 31.6 L 37.3 37.3", -1, 0, 3f, 0.8f)});
        ICONS.put("cfg", new Layer[] {
            L("M 43.4 8.5 L 56.6 8.5 L 57.8 21 L 65 24 L 74.7 16 L 84 25.3 L 76 35 L 79 42.2 L 91.5 43.4 L 91.5 56.6 L 79 57.8 L 76 65 L 84 74.7 L 74.7 84 L 65 76 L 57.8 79 L 56.6 91.5 L 43.4 91.5 L 42.2 79 L 35 76 L 25.3 84 L 16 74.7 L 24 65 L 21 57.8 L 8.5 56.6 L 8.5 43.4 L 21 42.2 L 24 35 L 16 25.3 L 25.3 16 L 35 24 L 42.2 21 Z", 1, 2, 2.4f, 1f),
            L("M 80 50 C 80 66.6 66.6 80 50 80 C 33.4 80 20 66.6 20 50 C 20 33.4 33.4 20 50 20 C 66.6 20 80 33.4 80 50 Z", 1, 2, 2.4f, 1f),
            L("M 69 50 C 69 60.5 60.5 69 50 69 C 39.5 69 31 60.5 31 50 C 31 39.5 39.5 31 50 31 C 60.5 31 69 39.5 69 50 Z", 8, 2, 2.4f, 1f),
            L("M 50 36 C 43 45 43 52 50 62 C 57 52 57 45 50 36 Z", 3, 2, 1.4f, 1f),
            L("M 50 48 L 50 58", -1, 4, 2.6f, 1f)});
        ICONS.put("menu", new Layer[] {
            L("M 50 52 C 34 66 30 82 38 94 L 62 94 C 70 82 66 66 50 52 Z", 3, -1, 0f, 0.95f),
            L("M 50 64 C 42 74 41 84 46 94 L 54 94 C 59 84 58 74 50 64 Z", 4, -1, 0f, 1f),
            L("M 16 94 L 84 94", -1, 1, 5f, 1f),
            L("M 24 89 L 76 95", -1, 7, 4f, 1f),
            L("M 76 89 L 24 95", -1, 7, 4f, 1f),
            L("M 50 2 L 55 11 L 55 64 L 45 64 L 45 11 Z", 5, 2, 2.2f, 1f),
            L("M 50 2 L 55 11 L 55 64 L 50 64 Z", 6, -1, 0f, 1f),
            L("M 36 62 L 64 62 Q 67 62 67 65 L 67 66 Q 67 69 64 69 L 36 69 Q 33 69 33 66 L 33 65 Q 33 62 36 62 Z", 1, 2, 2f, 1f),
            L("M 49 68 L 51 68 Q 53 68 53 70 L 53 76 Q 53 78 51 78 L 49 78 Q 47 78 47 76 L 47 70 Q 47 68 49 68 Z", 7, 2, 1.8f, 1f),
            L("M 36 23 Q 50 11 64 23", -1, 1, 3.4f, 1f),
            L("M 36 23 Q 50 33 64 23", -1, 7, 2.6f, 0.9f),
            L("M 36 34 Q 50 22 64 34", -1, 1, 3.4f, 1f),
            L("M 36 34 Q 50 44 64 34", -1, 7, 2.6f, 0.9f),
            L("M 36 45 Q 50 33 64 45", -1, 1, 3.4f, 1f),
            L("M 36 45 Q 50 55 64 45", -1, 7, 2.6f, 0.9f),
            L("M 36 56 Q 50 44 64 56", -1, 1, 3.4f, 1f),
            L("M 36 56 Q 50 66 64 56", -1, 7, 2.6f, 0.9f)});
        // ---- menu mode (the game's menus): the d-pad, accept, back, examine, swap, tabs
        ICONS.put("m_up", new Layer[] {
            L("M 20 66 L 50 36 L 80 66", -1, 2, 15f, 1f),
            L("M 20 66 L 50 36 L 80 66", -1, 1, 9f, 1f),
            L("M 50 17.5 L 55.5 23 L 50 28.5 L 44.5 23 Z", 3, 2, 1.6f, 1f)});
        ICONS.put("m_down", new Layer[] {
            L("M 20 34 L 50 64 L 80 34", -1, 2, 15f, 1f),
            L("M 20 34 L 50 64 L 80 34", -1, 1, 9f, 1f),
            L("M 50 71.5 L 55.5 77 L 50 82.5 L 44.5 77 Z", 3, 2, 1.6f, 1f)});
        ICONS.put("m_left", new Layer[] {
            L("M 66 20 L 36 50 L 66 80", -1, 2, 15f, 1f),
            L("M 66 20 L 36 50 L 66 80", -1, 1, 9f, 1f),
            L("M 18 44.5 L 23.5 50 L 18 55.5 L 12.5 50 Z", 3, 2, 1.6f, 1f)});
        ICONS.put("m_right", new Layer[] {
            L("M 34 20 L 64 50 L 34 80", -1, 2, 15f, 1f),
            L("M 34 20 L 64 50 L 34 80", -1, 1, 9f, 1f),
            L("M 77 44.5 L 82.5 50 L 77 55.5 L 71.5 50 Z", 3, 2, 1.6f, 1f)});
        ICONS.put("m_ok", new Layer[] {
            L("M 22 54 L 41 73 L 79 28", -1, 2, 17f, 1f),
            L("M 22 54 L 41 73 L 79 28", -1, 1, 11f, 1f),
            L("M 79 19 L 84 24 L 79 29 L 74 24 Z", 3, 2, 1.6f, 1f)});
        ICONS.put("m_back", new Layer[] {
            L("M 24 68 L 58 68 Q 76 68 76 50 Q 76 32 58 32 L 38 32", -1, 2, 16f, 1f),
            L("M 24 68 L 58 68 Q 76 68 76 50 Q 76 32 58 32 L 38 32", -1, 1, 10f, 1f),
            L("M 44 18 L 20 32 L 44 46 Z", 1, 2, 3f, 1f)});
        ICONS.put("m_x", new Layer[] {
            L("M 44 20 C 28 20 20 33 20 44 C 20 58 31 68 44 68 C 57 68 68 58 68 44 C 68 33 59 20 44 20 Z", 8, 1, 8f, 1f),
            L("M 60 60 L 80 80", -1, 2, 16f, 1f),
            L("M 60 60 L 80 80", -1, 1, 10f, 1f),
            L("M 44 37 L 51 44 L 44 51 L 37 44 Z", 3, 2, 1.6f, 1f)});
        ICONS.put("m_y", new Layer[] {
            L("M 22 36 L 66 36", -1, 1, 9f, 1f),
            L("M 60 24 L 80 36 L 60 48 Z", 1, 2, 3f, 1f),
            L("M 78 64 L 34 64", -1, 1, 9f, 1f),
            L("M 40 52 L 20 64 L 40 76 Z", 1, 2, 3f, 1f)});
        ICONS.put("m_l", new Layer[] {
            L("M 54 28 L 32 50 L 54 72", -1, 2, 14f, 1f),
            L("M 76 28 L 54 50 L 76 72", -1, 2, 14f, 1f),
            L("M 54 28 L 32 50 L 54 72", -1, 1, 8f, 1f),
            L("M 76 28 L 54 50 L 76 72", -1, 1, 8f, 1f)});
        ICONS.put("m_r", new Layer[] {
            L("M 46 28 L 68 50 L 46 72", -1, 2, 14f, 1f),
            L("M 24 28 L 46 50 L 24 72", -1, 2, 14f, 1f),
            L("M 46 28 L 68 50 L 46 72", -1, 1, 8f, 1f),
            L("M 24 28 L 46 50 L 24 72", -1, 1, 8f, 1f)});
    }

    /** Draws the icon centred on (cx, cy), `size` pixels wide; `on` = the button is pressed. */
    static void draw(Canvas c, String name, float cx, float cy, float size, boolean on, Paint paint) {
        final Layer[] layers = ICONS.get(name);
        if (layers == null) return;
        final int[] pal = on ? PRESSED : NORMAL;
        c.save();
        c.translate(cx - size / 2f, cy - size / 2f);
        c.scale(size / 100f, size / 100f);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (Layer l : layers) {
            final int a = Math.round(255 * l.alpha);
            if (l.fill >= 0) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(pal[l.fill]);
                paint.setAlpha(a);
                c.drawPath(l.path, paint);
            }
            if (l.stroke >= 0 && l.width > 0) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(l.width);
                paint.setColor(pal[l.stroke]);
                paint.setAlpha(a);
                c.drawPath(l.path, paint);
            }
        }
        paint.setAlpha(255);
        c.restore();
    }
}
