package com.mihir.tvhome;

import android.graphics.Bitmap;

/** The launcher's native methods, as its own Glass class declares them. */
final class Glass {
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
