package com.mihir.tvhome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;

import java.lang.ref.Reference;
import java.util.Random;

/**
 * What is behind the glass, at half size, sharp and blurred. Held by {@link Glass}, or else as arrays here.
 * Small panes are painted on the main thread and the rest on a worker, so it is used by one at a time.
 */
final class Picture {
    private final int w, h;
    private long id;
    private final int[] half, soft;

    private Picture(int w, int h, long id, int[] half, int[] soft) { this.w = w; this.h = h; this.id = id; this.half = half; this.soft = soft; }

    /** Finishes a wallpaper in place, with true blacks and shade behind the app's name, and keeps a copy to bend. */
    static Picture wallpaper(Bitmap b, int blur) {
        int w = b.getWidth() / 2, h = b.getHeight() / 2;
        if (Glass.ON) return new Picture(w, h, Glass.picture(b, blur), null, null);
        blacken(b);
        shade(b);
        int[] half = new int[w * h];
        Bitmap.createScaledBitmap(b, w, h, true).getPixels(half, 0, w, 0, 0, w, h);
        return new Picture(w, h, 0, half, blur(half, w, h, blur));
    }

    /** From what's on screen, already at half size. */
    static Picture capture(Bitmap b, int blur) {
        int w = b.getWidth(), h = b.getHeight();
        if (Glass.ON) return new Picture(w, h, Glass.pictureFrom(b, blur), null, null);
        int[] half = new int[w * h];
        b.getPixels(half, 0, w, 0, 0, w, h);
        return new Picture(w, h, 0, half, blur(half, w, h, blur));
    }

    synchronized void free() {
        if (id != 0) Glass.freePicture(id);
        id = 0;
    }

    @Override protected void finalize() { free(); }

    /** The glass bends the sharp picture alone; or its flat middle shows the blurred one; or one blurred just a little. */
    static final int SHARP = 0, SOFT = 1, FROSTED = 2;

    /**
     * Paints glass over this.
     *
     * @param left,top where it is on screen
     * @param dim      how bright the picture shows through
     * @param travel   for SHARP, how far the picture has changed to its blurred and dimmed self, 0..1
     * @param shrink   2 for half size, else 1
     */
    synchronized Bitmap bake(Optics o, int left, int top, float dim, int mode, float travel, int shrink) {
        if ((o.w | o.h) % 2 != 0) shrink = 1;
        Bitmap out;
        if (Glass.ON) {
            if (id == 0) throw new IllegalStateException("freed");
            out = Bitmap.createBitmap(o.w / shrink, o.h / shrink, Bitmap.Config.ARGB_8888);
            Glass.bake(o.id(), id, left, top, dim, mode, travel, out);
            Reference.reachabilityFence(o);
            Reference.reachabilityFence(this);
        } else {
            int[] from = travel > 0 ? mixed(travel) : half, middle = mode == SHARP ? null : mode == SOFT ? soft : blur(half, w, h, 5);
            out = Bitmap.createBitmap(o.java.bake(from, middle, w, h, left, top, dim), o.w, o.h, Bitmap.Config.ARGB_8888);
            if (shrink > 1) out = Bitmap.createScaledBitmap(out, o.w / shrink, o.h / shrink, true);
        }
        return Scene.hardware(out);
    }

    /** Blurred and dimmed, to go behind the app grid. */
    synchronized Bitmap dimmed() {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        if (Glass.ON) { Glass.dimmed(id, b, GRID_LIGHT); Reference.reachabilityFence(this); }
        else dim(soft, b);
        b.setHasAlpha(false);
        return Scene.hardware(b);
    }

    /** How bright the wallpaper stays behind the app grid. */
    private static final float GRID_LIGHT = 0.6f;

    // ---------------------------------------------------------------- the same as launcher/native, in Java

    private int[] mixed(float t) {
        int[] mix = new int[half.length];
        for (int i = 0; i < mix.length; i++) {
            int a = half[i], b = soft[i], c = 0;
            for (int k = 16; k >= 0; k -= 8) c |= (int) ((a >> k & 255) * (1 - t) + (b >> k & 255) * GRID_LIGHT * t) << k;
            mix[i] = c;
        }
        return mix;
    }

    /**
     * Makes a dark wallpaper's background truly black. Pictures that look black often sit a few
     * levels above it, which an OLED shows as grey; everything else is stretched to fill the gap.
     */
    private static void blacken(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h], count = new int[24];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int c : px) {
            int m = Math.max(c >> 16 & 255, Math.max(c >> 8 & 255, c & 255));
            if (m < count.length) count[m]++;
        }
        int floor = 0;
        for (int i = 1; i < count.length; i++) if (count[i] > count[floor]) floor = i;
        if (count[floor] < px.length / 50) return;   // no flat dark background
        floor += 2;                                    // and the JPEG noise around it
        int[] level = new int[256];
        for (int i = floor; i < 256; i++) level[i] = Math.round((i - floor) * 255f / (255 - floor));
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            px[i] = 0xFF000000 | level[c >> 16 & 255] << 16 | level[c >> 8 & 255] << 8 | level[c & 255];
        }
        b.setPixels(px, 0, w, 0, 0, w, h);
    }

    /** Settles the wallpaper a little behind the app's name, so white text always reads. */
    private static void shade(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        Paint p = new Paint(Paint.DITHER_FLAG);
        p.setShader(new RadialGradient(0, 0, 1, new int[]{0x94000000, 0x70000000, 0x2B000000, 0}, new float[]{0f, 0.4f, 0.75f, 1f}, Shader.TileMode.CLAMP));
        Canvas c = new Canvas(b);
        c.translate(w * 0.12f, h * 0.085f);
        c.scale(w * 0.36f, h * 0.24f);
        c.drawRect(-9, -9, 9, 9, p);
    }

    /** Three box blurs, which is close to a Gaussian. */
    private static int[] blur(int[] src, int w, int h, int r) {
        int[] a = src.clone(), b = new int[a.length];
        for (int pass = 0; pass < 3; pass++) {
            box(a, b, w, h, r);     // each turns the picture on its side, so two make it upright again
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

    /** A little noise stops the blurred darks from showing bands on a TV. */
    private static void dim(int[] src, Bitmap out) {
        int[] px = new int[src.length];
        Random r = new Random(5);
        for (int i = 0; i < px.length; i++) {
            float n = r.nextFloat() + r.nextFloat() - 0.5f;
            int c = src[i];
            if ((c & 0xFCFCFC) == 0) { px[i] = 0xFF000000; continue; }   // black stays off on an OLED
            px[i] = 0xFF000000 | level((c >> 16 & 255) * GRID_LIGHT + n) << 16
                    | level((c >> 8 & 255) * GRID_LIGHT + n) << 8 | level((c & 255) * GRID_LIGHT + n);
        }
        out.setPixels(px, 0, out.getWidth(), 0, 0, out.getWidth(), out.getHeight());
    }

    private static int level(float v) { return Math.max(0, Math.min(255, (int) v)); }
}
