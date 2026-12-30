package com.mihir.tvhome;

import android.graphics.Bitmap;

/**
 * The pixel work, in Rust: see launcher/native. It is several times faster than the Java and keeps
 * its working memory out of the Java heap. Where it isn't built for the TV's processor, {@link Lens}
 * and {@link Picture} do the same in Java.
 */
final class Glass {
    static final boolean ON = load();

    private Glass() { }

    private static boolean load() {
        try { System.loadLibrary("glass"); return true; } catch (UnsatisfiedLinkError e) { return false; }
    }

    /** Handles must be freed. Bitmaps are all ARGB_8888 in ordinary memory; wrong ones throw. */
    static native long lens(boolean panel, int w, int h, float radius, float pt);

    static native long shapeLens(Bitmap mask, float stroke, float pt);

    static native void tileShadows(long lens, int left, int top, int tileW, int tileH, int pitch, int count, float radius, float drop, float blur);

    static native void freeLens(long lens);

    static native long picture(Bitmap screen, int softRadius);

    static native long pictureFrom(Bitmap half, int softRadius);

    static native void dimmed(long picture, Bitmap out, float light);

    static native void bake(long lens, long picture, int left, int top, float dim, int mode, float travel, Bitmap out);

    static native void freePicture(long picture);
}
