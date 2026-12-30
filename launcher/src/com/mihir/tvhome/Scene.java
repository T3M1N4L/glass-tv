package com.mihir.tvhome;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.IOException;
import java.io.InputStream;

/**
 * One wallpaper and the glass panels that sit on it. Everything is painted once, off the main
 * thread, so a frame on the TV's small GPU is only a few picture blits.
 */
final class Scene {
    static boolean inMemory;   // for drawing without a GPU, in tests

    final Bitmap image, soft;                // the wallpaper, and blurred and dimmed for the app grid
    Bitmap chip;
    /** The dock from its resting place to the top of the app grid, a few steps apart. */
    final Bitmap[] dock = new Bitmap[6];
    private final Picture behind;

    Scene(InputStream picture, int screenW, int screenH) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inMutable = true;   // it's finished in place
        Bitmap b;
        try (InputStream in = picture) { b = BitmapFactory.decodeStream(in, null, o); }
        if (b == null) throw new IOException("Not a picture");
        if (b.getWidth() != screenW || b.getHeight() != screenH) b = cover(b, screenW, screenH);
        if (!b.isMutable() || b.getConfig() != Bitmap.Config.ARGB_8888) b = b.copy(Bitmap.Config.ARGB_8888, true);
        behind = Picture.wallpaper(b, 24);
        b.setHasAlpha(false);
        image = hardware(b);
        soft = behind.dimmed();
    }

    Bitmap glass(Optics o, int left, int top) { return behind.bake(o, left, top, 1f, Picture.SHARP, 0f, 1); }

    /** Panel glass over the wallpaper: blurred and darkened in the middle so text reads, sharp at the edges. */
    Bitmap panel(Optics o, int left, int top) { return behind.bake(o, left, top, 0.72f, Picture.SOFT, 0f, 1); }

    /** Smoked glass, for the clock: the wallpaper softened a little in the middle of each line. */
    Bitmap smoked(Optics o, int left, int top) { return behind.bake(o, left, top, 1f, Picture.FROSTED, 0f, 1); }

    /**
     * Glass that travels from one height to another while the wallpaper blurs and dims behind it.
     * Painting it at a few points along the way lets the light keep bending as it moves. Those in
     * between are only seen moving, so half size will do.
     */
    void glassAlong(Bitmap[] out, Optics o, int left, int fromTop, int toTop) {
        for (int n = 0; n < out.length; n++) {
            float t = n / (out.length - 1f);
            boolean end = n == 0 || n == out.length - 1;
            out[n] = behind.bake(o, left, Math.round(fromTop + (toTop - fromTop) * t), 1f, Picture.SHARP, t, end ? 1 : 2);
        }
    }

    static Bitmap cover(Bitmap b, int w, int h) {
        float k = Math.max(w / (float) b.getWidth(), h / (float) b.getHeight());
        int sw = Math.max(w, Math.round(b.getWidth() * k)), sh = Math.max(h, Math.round(b.getHeight() * k));
        return Bitmap.createBitmap(Bitmap.createScaledBitmap(b, sw, sh, true), (sw - w) / 2, (sh - h) / 2, w, h);
    }

    /**
     * Moves a picture to the GPU and lets go of the original. Uploading here, on the worker, saves the
     * render thread from stalling on it mid-animation.
     */
    static Bitmap hardware(Bitmap b) {
        if (inMemory) return b;
        Bitmap hw = b.copy(Bitmap.Config.HARDWARE, false);
        if (hw == null) return b;
        b.recycle();
        return hw;
    }
}
