package com.mihir.tvhome;

import android.graphics.Bitmap;

import java.lang.ref.Reference;

/** How one piece of glass bends light: worked out once per size, by {@link Glass} or else by {@link Lens}. */
final class Optics {
    final int w, h;
    final Lens java;   // null when Rust has it
    private long id;

    private Optics(int w, int h, long id, Lens java) { this.w = w; this.h = h; this.id = id; this.java = java; }

    /** Glass that floats over the wallpaper: the dock and the capsules at the top. */
    static Optics clear(int w, int h, float radius, float pt) {
        return Glass.ON ? new Optics(w, h, Glass.lens(false, w, h, radius, pt), null) : new Optics(w, h, 0, new Lens(w, h, radius, pt));
    }

    /** Glass with text on it. */
    static Optics panel(int w, int h, float radius, float pt) {
        return Glass.ON ? new Optics(w, h, Glass.lens(true, w, h, radius, pt), null) : new Optics(w, h, 0, Lens.panel(w, h, radius, pt));
    }

    /** Glass in the shape of whatever is drawn on a clear bitmap. */
    static Optics shape(Bitmap mask, float stroke, float pt) {
        int w = mask.getWidth(), h = mask.getHeight();
        if (Glass.ON) return new Optics(w, h, Glass.shapeLens(mask, stroke, pt), null);
        int[] px = new int[w * h];
        mask.getPixels(px, 0, w, 0, 0, w, h);
        byte[] coverage = new byte[px.length];
        for (int i = 0; i < px.length; i++) coverage[i] = (byte) (px[i] >>> 24);
        return new Optics(w, h, 0, new Lens(w, h, coverage, stroke, pt));
    }

    Optics withTileShadows(int left, int top, int tileW, int tileH, int pitch, int count, float radius, float drop, float blur) {
        if (java != null) java.withTileShadows(left, top, tileW, tileH, pitch, count, radius, drop, blur);
        else Glass.tileShadows(id, left, top, tileW, tileH, pitch, count, radius, drop, blur);
        Reference.reachabilityFence(this);
        return this;
    }

    long id() {
        if (id == 0) throw new IllegalStateException("freed");
        return id;
    }

    void free() {
        if (id != 0) Glass.freeLens(id);
        id = 0;
    }

    /** For those that live as long as a view does. */
    @Override protected void finalize() { free(); }
}
