package com.mihir.tvhome;

import java.util.Random;

/** The pixel loops of Scene.java as they were before libglass, word for word but for the Bitmaps around them. */
final class Before {
    static final float GRID_LIGHT = 0.6f;

    static void blacken(int[] px) {
        int[] count = new int[24];
        for (int c : px) {
            int m = Math.max(c >> 16 & 255, Math.max(c >> 8 & 255, c & 255));
            if (m < count.length) count[m]++;
        }
        int floor = 0;
        for (int i = 1; i < count.length; i++) if (count[i] > count[floor]) floor = i;
        if (count[floor] < px.length / 50) return;
        floor += 2;
        int[] level = new int[256];
        for (int i = floor; i < 256; i++) level[i] = Math.round((i - floor) * 255f / (255 - floor));
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            px[i] = 0xFF000000 | level[c >> 16 & 255] << 16 | level[c >> 8 & 255] << 8 | level[c & 255];
        }
    }

    /** Scene.shaded() had Android's canvas draw this RadialGradient; here it is worked out, without the dither. */
    static void shade(int[] px, int w, int h) {
        float[] at = {0f, 0.4f, 0.75f, 1f}, dark = {0x94, 0x70, 0x2B, 0};
        for (int i = 0; i < px.length; i++) {
            double u = (i % w + 0.5 - w * 0.12f) / (w * 0.36f), v = (i / w + 0.5 - h * 0.085f) / (h * 0.24f), r = Math.sqrt(u * u + v * v);
            if (r >= 1) continue;
            int k = r < at[1] ? 0 : r < at[2] ? 1 : 2, c = px[i], o = 0xFF000000;
            double a = 1 - (dark[k] + (dark[k + 1] - dark[k]) * (r - at[k]) / (at[k + 1] - at[k])) / 255;
            for (int n = 16; n >= 0; n -= 8) o |= (int) ((c >> n & 255) * a + 0.5) << n;
            px[i] = o;
        }
    }

    /** Bitmap.createScaledBitmap() to exactly half with filtering: each pixel is the average of four. */
    static int[] half(int[] px, int w, int h) {
        int[] out = new int[w / 2 * (h / 2)];
        for (int i = 0; i < out.length; i++) {
            int at = i / (w / 2) * 2 * w + i % (w / 2) * 2, o = 0xFF000000;
            for (int n = 16; n >= 0; n -= 8) o |= (px[at] >> n & 255) + (px[at + 1] >> n & 255) + (px[at + w] >> n & 255) + (px[at + w + 1] >> n & 255) + 2 >> 2 << n;
            out[i] = o;
        }
        return out;
    }

    static int[] mix(int[] half, int[] softHalf, float t) {
        int[] mix = new int[half.length];
        for (int i = 0; i < mix.length; i++) {
            int a = half[i], b = softHalf[i], c = 0;
            for (int k = 16; k >= 0; k -= 8) c |= (int) ((a >> k & 255) * (1 - t) + (b >> k & 255) * GRID_LIGHT * t) << k;
            mix[i] = c;
        }
        return mix;
    }

    static int[] blur(int[] src, int w, int h, int r) {
        int[] a = src.clone(), b = new int[a.length];
        for (int pass = 0; pass < 3; pass++) {
            box(a, b, w, h, r);
            box(b, a, h, w, r);
        }
        return a;
    }

    private static void box(int[] in, int[] out, int w, int h, int r) {
        int n = 2 * r + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w, cr = 0, cg = 0, cb = 0;
            for (int i = -r; i <= r; i++) {
                int c = in[row + Math.max(0, Math.min(w - 1, i))];
                cr += c >> 16 & 255; cg += c >> 8 & 255; cb += c & 255;
            }
            for (int x = 0; x < w; x++) {
                out[x * h + y] = 0xFF000000 | (cr + r) / n << 16 | (cg + r) / n << 8 | (cb + r) / n;
                int p = in[row + Math.min(w - 1, x + r + 1)], q = in[row + Math.max(0, x - r)];
                cr += (p >> 16 & 255) - (q >> 16 & 255);
                cg += (p >> 8 & 255) - (q >> 8 & 255);
                cb += (p & 255) - (q & 255);
            }
        }
    }

    static int[] dimmed(int[] src) {
        int[] px = new int[src.length];
        Random r = new Random(5);
        for (int i = 0; i < px.length; i++) {
            float n = r.nextFloat() + r.nextFloat() - 0.5f;
            int c = src[i];
            if ((c & 0xFCFCFC) == 0) { px[i] = 0xFF000000; continue; }
            px[i] = 0xFF000000 | level((c >> 16 & 255) * GRID_LIGHT + n) << 16
                    | level((c >> 8 & 255) * GRID_LIGHT + n) << 8 | level((c & 255) * GRID_LIGHT + n);
        }
        return px;
    }

    private static int level(float v) { return Math.max(0, Math.min(255, (int) v)); }

    /** What Bitmap.createBitmap(int[]) did with bake()'s see-through edges. */
    static int[] premultiplied(int[] px) {
        for (int i = 0; i < px.length; i++) {
            int c = px[i], a = c >>> 24, o = a << 24;
            for (int n = 16; n >= 0; n -= 8) { int v = (c >> n & 255) * a + 128; o |= (v + (v >> 8) >> 8) << n; }
            px[i] = o;
        }
        return px;
    }
}
