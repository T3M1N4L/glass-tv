package com.mihir.tvhome;

/**
 * A panel of clear liquid glass, matched to the one Apple's systems draw.
 *
 * How it bends comes from measuring macOS 27's own NSGlassEffectView (clear style, dark appearance)
 * over test patterns: inwards along a circular bevel 20pt wide, by up to 60pt at the very edge. How
 * dark it is and how its edges are lit come from Apple's tvOS 27 Home Screen pictures: black shows
 * as 9% grey, and a thin light runs along the top, strongest from the upper left. Blue bends a
 * little further than red, which gives iOS's coloured fringes. Corners are the "continuous"
 * kind, which ease into the straight edges instead of starting abruptly.
 *
 * The bevel and the rounder corner it bends towards work as in the open source shaders of
 * Kyant0/AndroidLiquidGlass (Apache License 2.0, Copyright 2025 Kyant; see launcher/licenses).
 *
 * The optics are worked out once per panel size, then {@link #bake} applies them to a picture. This
 * runs ahead of time on the CPU because a Chromecast's GPU can't do it on every frame. No Android
 * classes in here, so it can be run and compared with the real thing on a computer.
 */
final class Lens {
    /** Strength of the edge light by distance from the edge, in pixels at 2x. */
    private static final float[] EDGE = {2.0f, 1.14f, 0.407f, 0.29f, 0.233f, 0.175f, 0.136f, 0.116f, 0.085f,
            0.075f, 0.058f, 0.04f, 0.03f, 0.02f, 0.012f, 0.005f, 0f};

    final int w, h;
    private final float[] fromX, fromY;      // where each pixel's light comes from, relative to the panel
    private final float[] light;             // edge light
    private final boolean panel;
    private final float reach;               // the furthest light is bent
    private final boolean smoked;            // the nearly black glass of the Lock Screen's clock
    private final byte[] alpha, shade;       // coverage; shadows cast on the glass

    /** Glass that floats over the wallpaper: the dock and the capsules at the top. */
    Lens(int w, int h, float radius, float pt) { this(w, h, radius, pt, false); }

    /** Apple's "regular" glass, for panels with text on them: brighter behind dark, darker behind bright. */
    static Lens panel(int w, int h, float radius, float pt) { return new Lens(w, h, radius, pt, true); }

    /** @param radius corner radius and @param pt pixels per point */
    private Lens(int w, int h, float radius, float pt, boolean panel) {
        this.w = w; this.h = h; this.panel = panel; smoked = false;
        int n = w * h;
        fromX = new float[n]; fromY = new float[n]; light = new float[n];
        alpha = new byte[n]; shade = new byte[n];
        float small = Math.min(w, h), bevel = Math.min(20 * pt, 0.36f * small), bend = Math.min(60 * pt, 0.65f * small);
        reach = bend;
        Shape shape = new Shape(w, h, radius);
        float[] d = new float[3];
        float turn = Math.min(1.5f * radius, small / 2f);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int i = y * w + x;
            shade[i] = (byte) 255;
            fromX[i] = x; fromY[i] = y;
            shape.at(x + 0.5f, y + 0.5f, d);
            float depth = d[0];
            alpha[i] = (byte) (int) (255 * Math.max(0f, Math.min(1f, depth + 0.5f)));
            if (depth >= bevel || depth < -1) continue;
            float t = 1f - Math.max(0f, depth) / bevel;
            float shift = bend * (1f - (float) Math.sqrt(Math.max(0f, 1f - t * t)));
            // Which way it bends follows a rounder corner than the outline has.
            float cx = x + 0.5f - w / 2f, cy = y + 0.5f - h / 2f;
            float gx = Math.max(0f, Math.abs(cx) - (w / 2f - turn)), gy = Math.max(0f, Math.abs(cy) - (h / 2f - turn));
            float len = (float) Math.sqrt(gx * gx + gy * gy);
            if (len > 0f) { gx *= Math.signum(cx) / len; gy *= Math.signum(cy) / len; } else { gx = d[1]; gy = d[2]; }
            fromX[i] = x - gx * shift;
            fromY[i] = y - gy * shift;
            light[i] = edge(Math.max(0f, depth) * 2f / pt - 0.5f) * (panel ? 0.6f * upright(gy) : facing(gx, gy));
        }
    }

    /**
     * Glass in any shape, such as numerals, from a picture of it: 255 inside, 0 outside.
     *
     * @param stroke about how thick its lines are; they bend light right to their middle, like a rod
     */
    Lens(int w, int h, byte[] coverage, float stroke, float pt) {
        this.w = w; this.h = h; panel = false; smoked = true;
        int n = w * h;
        fromX = new float[n]; fromY = new float[n]; light = new float[n];
        alpha = coverage; shade = new byte[n];
        float bevel = 0.5f * stroke, bend = 0.8f * stroke;
        reach = bend;
        float[] side = sides(coverage, w, h), depth = depths(coverage, w, h), smooth = depth.clone();
        for (int i = 0; i < 24; i++) soften(smooth, w, h);   // whole-pixel distances would make the light jitter
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int i = y * w + x;
            shade[i] = (byte) 255;
            fromX[i] = x; fromY[i] = y;
            if (coverage[i] == 0) continue;
            float gx = smooth[y * w + Math.max(0, x - 1)] - smooth[y * w + Math.min(w - 1, x + 1)];
            float gy = smooth[Math.max(0, y - 1) * w + x] - smooth[Math.min(h - 1, y + 1) * w + x];
            float len = (float) Math.sqrt(gx * gx + gy * gy);
            if (len < 1e-3f) continue;
            gx /= len; gy /= len;
            float t = Math.max(0f, 1f - depth[i] / bevel);
            float shift = bend * (1f - (float) Math.sqrt(1f - t * t)) * Math.min(1f, len * len / 2.5f);   // len, 2 on a plain slope, fades where two sides meet
            fromX[i] = x - gx * shift;
            fromY[i] = y - gy * shift;
            light[i] = along(RIM, side[i] * Math.abs(gx) * 2f / pt - 0.5f) * gx * gx;   // on upright edges only
        }
    }

    /** How far each pixel is from the shape's edge straight left or right, to a fraction of a pixel. */
    private static float[] sides(byte[] coverage, int w, int h) {
        float[] d = new float[w * h];
        for (int y = 0; y < h; y++) {
            float sum = 0;
            for (int x = 0; x < w; x++) { int i = y * w + x, c = coverage[i] & 255; sum = c == 0 ? 0 : sum + c / 255f; d[i] = sum; }
            sum = 0;
            for (int x = w - 1; x >= 0; x--) { int i = y * w + x, c = coverage[i] & 255; sum = c == 0 ? 0 : sum + c / 255f; d[i] = Math.max(0f, Math.min(d[i], sum) - 0.5f); }
        }
        return d;
    }

    /** How far each pixel is inside the shape (Felzenszwalb and Huttenlocher's distance transform). */
    private static float[] depths(byte[] coverage, int w, int h) {
        float[] d = new float[w * h];
        for (int i = 0; i < d.length; i++) d[i] = (coverage[i] & 255) >= 128 ? 1e9f : 0f;
        int most = Math.max(w, h);
        float[] line = new float[most], cut = new float[most + 1];
        int[] at = new int[most];
        for (int x = 0; x < w; x++) nearest(d, x, w, h, line, cut, at);
        for (int y = 0; y < h; y++) nearest(d, y * w, 1, w, line, cut, at);
        for (int i = 0; i < d.length; i++) d[i] = Math.max(0f, (float) Math.sqrt(d[i]) - 0.5f);
        return d;
    }

    private static void nearest(float[] d, int from, int step, int n, float[] line, float[] cut, int[] at) {
        for (int i = 0; i < n; i++) line[i] = d[from + i * step];
        int k = 0;
        at[0] = 0; cut[0] = Float.NEGATIVE_INFINITY; cut[1] = Float.POSITIVE_INFINITY;
        for (int q = 1; q < n; q++) {
            float s;
            while (true) {
                int p = at[k];
                s = (line[q] - line[p] + (float) q * q - (float) p * p) / (2f * (q - p));
                if (s > cut[k] || k == 0) break;
                k--;
            }
            if (s <= cut[k]) { at[k] = q; cut[k + 1] = Float.POSITIVE_INFINITY; continue; }
            k++;
            at[k] = q; cut[k] = s; cut[k + 1] = Float.POSITIVE_INFINITY;
        }
        k = 0;
        for (int q = 0; q < n; q++) {
            while (cut[k + 1] < q) k++;
            d[from + q * step] = (float) (q - at[k]) * (q - at[k]) + line[at[k]];
        }
    }

    /** Averages each pixel with its neighbours, along both ways. */
    private static void soften(float[] d, int w, int h) {
        for (int y = 0; y < h; y++) {
            float before = d[y * w];
            for (int x = 1; x < w - 1; x++) { int i = y * w + x; float me = d[i]; d[i] = (before + 2 * me + d[i + 1]) / 4; before = me; }
        }
        for (int x = 0; x < w; x++) {
            float before = d[x];
            for (int y = 1; y < h - 1; y++) { int i = y * w + x; float me = d[i]; d[i] = (before + 2 * me + d[i + w]) / 4; before = me; }
        }
    }

    private static float edge(float p) { return along(EDGE, p); }

    private static float along(float[] steps, float p) {
        if (p <= 0) return steps[0];
        int i = (int) p;
        return i >= steps.length - 1 ? 0f : steps[i] + (steps[i + 1] - steps[i]) * (p - i);
    }

    /** Light from above and a little to the left, with a weak echo from the opposite side. */
    private static float facing(float nx, float ny) {
        float d = -0.35f * nx - 0.937f * ny;
        return 0.5f * (d > 0 ? (float) Math.pow(d, 1.5) : 0.26f * (float) Math.pow(-d, 1.5));
    }

    /** On panels the light comes straight from above and below, and dies away towards the sides. */
    private static float upright(float ny) {
        float t = 1f - (float) Math.acos(Math.min(1f, Math.abs(ny))) / 1.5708f;
        return t * t;
    }

    /** Soft shadows for a row of tiles resting on the panel, so the tiles needn't draw their own. */
    Lens withTileShadows(int left, int top, int tileW, int tileH, int pitch, int count, float radius, float drop, float blur) {
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int col = Math.max(0, Math.min(count - 1, (x - left + (pitch - tileW) / 2) / pitch));
            float qx = Math.abs(x + 0.5f - (left + col * pitch + tileW / 2f)) - (tileW / 2f - radius);
            float qy = Math.abs(y + 0.5f - (top + tileH / 2f + drop)) - (tileH / 2f - radius);
            float ox = Math.max(qx, 0), oy = Math.max(qy, 0);
            float out = Math.max(0f, (float) Math.sqrt(ox * ox + oy * oy) - radius);
            shade[y * w + x] = (byte) (int) (255 * (1f - 0.28f * Math.exp(-out * out / (2 * blur * blur))));
        }
        return this;
    }

    /**
     * The panel over a picture. The picture is half size, as it is in Apple's version.
     *
     * @param left,top where the panel is on screen
     * @param dim      how bright the picture is showing, 0..1
     */
    int[] bake(int[] half, int hw, int hh, int left, int top, float dim) { return bake(half, null, hw, hh, left, top, dim); }

    /** How much further blue is bent than green, and red less: the colour fringes along a glass edge. */
    private static final float SPLIT = 0.13f;

    /**
     * The iPhone Lock Screen's clock, read off a screenshot of it over black: the light added at each
     * pixel in from an upright edge, and the glass's own grey at the top and bottom.
     */
    private static final float[] RIM = {163, 57, 32, 24, 18, 13, 11, 8, 6, 5, 3, 2, 0};
    private static final float SMOKE_TOP = 14f, SMOKE_BOTTOM = 9f, SMOKE_CLEAR = 0.16f;   // how much of the picture gets through

    /**
     * @param soft the same picture blurred, shown through the flat middle; the edges stay sharp
     */
    int[] bake(int[] half, int[] soft, int hw, int hh, int left, int top, float dim) {
        int[] px = new int[w * h];
        for (int i = 0; i < px.length; i++) {
            int a = alpha[i] & 255;
            if (a == 0) continue;
            int x = i % w, y = i / w;
            float dx = fromX[i] - x, dy = fromY[i] - y, bent = dx * dx + dy * dy;
            float cr, cg, cb;
            if (bent < 0.01f) {
                int c = sample(soft != null ? soft : half, hw, hh, left + x, top + y);
                cr = c >> 16 & 255; cg = c >> 8 & 255; cb = c & 255;
            } else {
                cr = sample(half, hw, hh, left + x + dx * (1 - SPLIT), top + y + dy * (1 - SPLIT)) >> 16 & 255;
                cg = sample(half, hw, hh, left + x + dx, top + y + dy) >> 8 & 255;
                cb = sample(half, hw, hh, left + x + dx * (1 + SPLIT), top + y + dy * (1 + SPLIT)) & 255;
                if (soft != null) {   // ease from the soft middle into the sharp edge
                    float far = (float) Math.sqrt(bent), k = Math.min(1f, far / 14f) * Math.max(0.25f, Math.min(1f, (reach - far) / (0.45f * reach)));
                    int c = sample(soft, hw, hh, left + x + dx, top + y + dy);
                    cr = (c >> 16 & 255) + (cr - (c >> 16 & 255)) * k;
                    cg = (c >> 8 & 255) + (cg - (c >> 8 & 255)) * k;
                    cb = (c & 255) + (cb - (c & 255)) * k;
                }
            }
            cr *= dim; cg *= dim; cb *= dim;
            float grey = 0.2126f * cr + 0.7152f * cg + 0.0722f * cb, sh = (shade[i] & 255) / 255f, l = light[i];
            if (panel) {
                float base = curve(grey);
                px[i] = a << 24 | lit(base + (cr - grey) * 0.85f, l) << 16 | lit(base + (cg - grey) * 0.85f, l) << 8
                        | lit(base + (cb - grey) * 0.85f, l);
                continue;
            }
            if (smoked) {
                float own = SMOKE_TOP + (SMOKE_BOTTOM - SMOKE_TOP) * y / h + l;
                px[i] = a << 24 | lit(own + cr * SMOKE_CLEAR, 0) << 16 | lit(own + cg * SMOKE_CLEAR, 0) << 8 | lit(own + cb * SMOKE_CLEAR, 0);
                continue;
            }
            px[i] = a << 24 | tone(cr, grey, sh, l) << 16 | tone(cg, grey, sh, l) << 8 | tone(cb, grey, sh, l);
        }
        return px;
    }

    private static int sample(int[] half, int hw, int hh, float x, float y) {
        float sx = Math.max(0f, Math.min(hw - 1.001f, (x + 0.5f) / 2f - 0.5f)), sy = Math.max(0f, Math.min(hh - 1.001f, (y + 0.5f) / 2f - 0.5f));
        int x0 = (int) sx, y0 = (int) sy, k = y0 * hw + x0, rgb = 0;
        float u = sx - x0, v = sy - y0, p = (1 - u) * (1 - v), q = u * (1 - v), r = (1 - u) * v, s = u * v;
        int c0 = half[k], c1 = half[k + 1], c2 = half[k + hw], c3 = half[k + hw + 1];
        for (int n = 16; n >= 0; n -= 8) {
            rgb |= (int) (p * (c0 >> n & 255) + q * (c1 >> n & 255) + r * (c2 >> n & 255) + s * (c3 >> n & 255) + 0.5f) << n;
        }
        return rgb;
    }

    private static int tone(float c, float grey, float shade, float light) {
        return lit((((c - grey) * 1.06f + grey) * 0.955f + 22.5f) * shade, light);
    }

    private static int lit(float v, float light) {
        if (light > 0f) v += light * Math.min(43f + 0.267f * v, 263f - v);
        return v <= 0 ? 0 : v >= 255 ? 255 : (int) (v + 0.5f);
    }

    /**
     * How bright panel glass shows a grey behind it. The shape was measured from macOS's regular glass;
     * the depth is the iPhone Lock Screen player's, whose glass is nearly black over black.
     */
    private static final int[] IN = {0, 24, 48, 72, 96, 128, 160, 200, 256}, OUT = {21, 36, 51, 65, 77, 92, 104, 116, 122};

    private static float curve(float g) {
        int i = 0;
        while (i < IN.length - 2 && g > IN[i + 1]) i++;
        return OUT[i] + (OUT[i + 1] - OUT[i]) * Math.max(0f, g - IN[i]) / (IN[i + 1] - IN[i]);
    }

    /** Distance to the edge of a rectangle with continuous corners, as drawn by Apple's systems. */
    static final class Shape {
        /** One corner as Bézier curves, in radii from the corner: along one edge, then the other. */
        static final float[] CORNER = {1.52866483f, 0,
                1.08849296f, 0, 0.86840694f, 0, 0.63149379f, 0.07491139f,
                0.37282383f, 0.16905956f, 0.16905956f, 0.37282383f, 0.07491139f, 0.63149379f,
                0, 0.86840694f, 0, 1.08849296f, 0, 1.52866483f};
        private static final int STEPS = 14;
        private final float w, h, radius, reach;
        private final float[] cx, cy;   // the corner as short lines, or null when it's a plain circle

        Shape(float w, float h, float radius) {
            this.w = w; this.h = h; this.radius = radius;
            boolean round = radius * CORNER[0] > Math.min(w, h) / 2f;   // no room to ease in: a capsule
            reach = round ? radius : radius * CORNER[0];
            if (round) { cx = cy = null; return; }
            cx = new float[3 * STEPS + 1]; cy = new float[3 * STEPS + 1];
            for (int c = 0; c < 3; c++) for (int s = 0; s <= STEPS; s++) {
                float t = s / (float) STEPS, m = 1 - t;
                float a = m * m * m, b = 3 * m * m * t, e = 3 * m * t * t, f = t * t * t;
                int k = c * 6;
                cx[c * STEPS + s] = radius * (a * CORNER[k] + b * CORNER[k + 2] + e * CORNER[k + 4] + f * CORNER[k + 6]);
                cy[c * STEPS + s] = radius * (a * CORNER[k + 1] + b * CORNER[k + 3] + e * CORNER[k + 5] + f * CORNER[k + 7]);
            }
        }

        /** out: distance inwards from the edge (negative outside), then the outward direction. */
        void at(float x, float y, float[] out) {
            float u = Math.min(x, w - x), v = Math.min(y, h - y), nu, nv, depth;
            if (u >= reach || v >= reach) {
                depth = Math.min(u, v);
                nu = u < v ? 1 : 0; nv = 1 - nu;
            } else if (cx == null) {
                float dx = radius - u, dy = radius - v, len = Math.max(1e-4f, (float) Math.sqrt(dx * dx + dy * dy));
                depth = radius - len; nu = dx / len; nv = dy / len;
            } else {
                float best = Float.MAX_VALUE, bx = 0, by = 0, side = 1;
                for (int i = 0; i + 1 < cx.length; i++) {
                    float ex = cx[i + 1] - cx[i], ey = cy[i + 1] - cy[i], px = u - cx[i], py = v - cy[i];
                    float t = Math.max(0f, Math.min(1f, (px * ex + py * ey) / (ex * ex + ey * ey)));
                    float qx = px - t * ex, qy = py - t * ey, dd = qx * qx + qy * qy;
                    if (dd < best) { best = dd; bx = qx; by = qy; side = ey * px - ex * py; }
                }
                float len = (float) Math.sqrt(best);
                depth = side > 0 ? len : -len;
                nu = Math.abs(bx) / Math.max(1e-4f, len);
                nv = Math.abs(by) / Math.max(1e-4f, len);
            }
            out[0] = depth;
            out[1] = x < w - x ? -nu : nu;
            out[2] = y < h - y ? -nv : nv;
        }
    }
}
