package com.mihir.tvhome;

import android.content.Context;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.widget.TextView;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Text in Apple's sizes. Uses San Francisco if tools/apple-look.swift put it in the build, spaced as
 * macOS spaces it; otherwise Inter Display, sized and spaced to match.
 */
final class Type {
    static final int MEDIUM = 510, BOLD = 700;   // San Francisco's own numbers for these
    private static final String REAL = "fonts/SF.ttf";
    /** Size, then the letter spacing Apple's font asks for there, in ems. */
    private static final float[][] SPACING = {{20, -0.0223f}, {21, -0.0168f}, {22, -0.0112f}, {23, -0.0047f}, {24, 0.0028f}, {25, 0.0051f},
            {26, 0.0089f}, {28, 0.014f}, {29, 0.0135f}, {31, 0.013f}, {33, 0.012f}, {38, 0.0101f}, {41, 0.0091f}, {48, 0.0076f}, {57, 0.0052f},
            {70, 0.0023f}, {96, 0.0003f}};
    private static final Map<String, Typeface> made = new HashMap<>();
    private static Boolean real;

    private Type() {}

    /** @param pt size on Apple's 1920 x 1080 grid */
    static void set(TextView t, float pt, int weight) {
        boolean sf = real(t.getContext());
        t.setTypeface(face(t.getContext(), pt, weight, 100));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, pt / 2 * (sf ? 1f : 0.968f));
        t.setLetterSpacing(sf ? spacing(pt) : pt >= 40 ? 0.0123f : pt >= 24 ? 0.017f : 0f);
    }

    static synchronized boolean real(Context c) {
        if (real == null) {
            try { c.getAssets().open(REAL).close(); real = true; } catch (IOException e) { real = false; }
        }
        return real;
    }

    /** @param width 100 is normal, 30 the narrowest; Inter has only the one */
    static synchronized Typeface face(Context c, float pt, int weight, int width) {
        boolean sf = real(c);
        String key = sf ? "'opsz' " + Math.max(17, Math.min(96, pt)) + ", 'wght' " + weight + ", 'wdth' " + width : "inter" + (weight >= BOLD);
        Typeface f = made.get(key);
        if (f == null) {
            f = sf ? new Typeface.Builder(c.getAssets(), REAL).setFontVariationSettings(key).build()
                    : Typeface.createFromAsset(c.getAssets(), weight >= BOLD ? "fonts/inter_display_bold.ttf" : "fonts/inter_display_medium.ttf");
            made.put(key, f);
        }
        return f;
    }

    private static float spacing(float pt) {
        float[] a = SPACING[0];
        for (float[] b : SPACING) {
            if (pt <= b[0]) return b[0] == a[0] ? b[1] : a[1] + (b[1] - a[1]) * (pt - a[0]) / (b[0] - a[0]);
            a = b;
        }
        return a[1];
    }
}
