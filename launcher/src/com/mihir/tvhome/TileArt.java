package com.mihir.tvhome;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

/**
 * Turns whatever icon an app ships into one finished 5:3 Apple TV style tile.
 *
 * Android icons are square and come in several shapes, so simply boxing them looks like a grid of
 * mismatched stickers. Instead the icon's own background is extended to fill the wide tile:
 * adaptive icons have a real background layer; older icons drawn on a coloured plate get the
 * plate's colour continued sideways; loose logos go on a tile tinted to suit them.
 * The TV banner is used when there is no icon, or the icon is a picture that can't be extended.
 *
 * Runs off the main thread. Everything is baked into one bitmap, so drawing a tile is one blit.
 */
final class TileArt {
    private static final int S = 192;        // size icons are analysed at
    private static final int SOLID = 200;    // alpha that counts as part of the icon
    private static final int GRAPHITE = 0xFF1C1C1E;

    private TileArt() { }

    static Bitmap render(Context c, ResolveInfo ri, int w, int h, float radius) {
        PackageManager pm = c.getPackageManager();
        Bitmap art = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(art);
        cv.drawColor(GRAPHITE);

        Drawable banner = null;
        boolean done = drawOfficial(c, cv, ri.activityInfo.packageName, w, h);
        if (!done) try {
            Drawable icon = ri.getIconResource() != 0 ? loadIcon(pm, ri) : null;
            banner = ri.activityInfo.loadBanner(pm);
            if (icon instanceof AdaptiveIconDrawable) {
                done = drawAdaptive(cv, (AdaptiveIconDrawable) icon, w, h, banner != null);
            } else if (icon != null) {
                done = drawFlat(cv, rasterize(icon, S), w, h, banner != null);
            }
        } catch (RuntimeException ignored) { }   // broken third-party drawable: use the fallback
        if (!done) {
            cv.drawColor(GRAPHITE);
            try {
                if (banner != null) drawCover(cv, banner, w, h);
                else drawFlat(cv, rasterize(ri.loadIcon(pm), S), w, h, false);
            } catch (RuntimeException ignored) { }
        }
        blacken(art);
        return finish(art, radius);
    }

    /** The app's own Apple TV icon (5:3), or its iPhone icon (square), if one is bundled for it. */
    private static boolean drawOfficial(Context c, Canvas cv, String pkg, int w, int h) {
        Bitmap b;
        try (InputStream in = c.getAssets().open("icons/" + pkg + ".png")) { b = BitmapFactory.decodeStream(in); }
        catch (IOException e) { return false; }
        if (b == null) return false;
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        int bw = b.getWidth(), bh = b.getHeight();
        if (bw > bh * 1.3f) {
            float k = Math.max(w / (float) bw, h / (float) bh);
            cv.drawBitmap(b, null, new RectF((w - bw * k) / 2, (h - bh * k) / 2, (w + bw * k) / 2, (h + bh * k) / 2), p);
            return true;
        }
        // Leave out the square icon's own rounded edge and carry its background on sideways.
        int in = Math.round(bw * 0.085f);
        cv.drawColor(b.getPixel(bw / 2, in));
        float half = h * 0.42f;
        cv.drawBitmap(b, new Rect(in, in, bw - in, bh - in), new RectF(w / 2f - half, h / 2f - half, w / 2f + half, h / 2f + half), p);
        return true;
    }

    /** The gentle top-to-bottom shading Apple's icon backgrounds have. */
    private static void shadeBackground(Canvas cv, int color, int w, int h) {
        if (nearlyBlack(color)) return;   // those are drawn fully black
        boolean white = luma(color) > 215;
        Paint p = new Paint(Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h, new int[]{0x2BFFFFFF, 0x00FFFFFF, 0x00000000, white ? 0x10000000 : 0x24000000},
                new float[]{0f, 0.45f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, w, h, p);
    }

    /** Turns a nearly black background fully black, leaving the logo on it alone. */
    private static void blacken(Bitmap art) {
        int w = art.getWidth(), h = art.getHeight(), dark = 0, total = 0;
        int[] px = new int[w * h];
        art.getPixels(px, 0, w, 0, 0, w, h);
        for (int i = 0; i < 24; i++) {
            int x = 5 + i * (w - 11) / 23, y = 5 + i * (h - 11) / 23;
            for (int p : new int[]{px[5 * w + x], px[(h - 6) * w + x], px[y * w + 5], px[y * w + w - 6]}) {
                total++;
                if (nearlyBlack(p)) dark++;
            }
        }
        if (dark < total * 0.7f) return;
        for (int i = 0; i < px.length; i++) {
            int p = px[i], hi = max(p), chroma = hi - min(p);
            if (hi >= 140 || chroma >= 70) continue;
            float grey = Math.max(0f, Math.min(1f, (hi - 70) / 70f)), colour = Math.max(0f, Math.min(1f, (chroma - 26) / 44f));
            grey = grey * grey * (3 - 2 * grey);
            px[i] = blend(0xFF000000, p, Math.max(grey, colour));
        }
        art.setPixels(px, 0, w, 0, 0, w, h);
    }

    private static boolean nearlyBlack(int c) { return max(c) < 72 && max(c) - min(c) < 26; }

    private static int max(int c) { return Math.max(Color.red(c), Math.max(Color.green(c), Color.blue(c))); }

    private static int min(int c) { return Math.min(Color.red(c), Math.min(Color.green(c), Color.blue(c))); }

    /**
     * Draws a logo as a layer of its own, the way Apple's icons are built: a soft shadow under it,
     * a little shading from top to bottom, and a fine light along its upper edges.
     */
    private static void drawLayer(Canvas cv, Bitmap logo) {
        int w = logo.getWidth(), h = logo.getHeight();
        Paint blur = new Paint();
        blur.setMaskFilter(new BlurMaskFilter(h * 0.022f, BlurMaskFilter.Blur.NORMAL));
        int[] off = new int[2];
        Bitmap shadow = logo.extractAlpha(blur, off);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setColor(0x47000000);
        cv.drawBitmap(shadow, off[0], off[1] + h * 0.018f, p);

        Bitmap edge = logo.extractAlpha();
        Bitmap lit = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas l = new Canvas(lit);
        Paint white = new Paint(Paint.FILTER_BITMAP_FLAG);
        white.setColor(0x59FFFFFF);
        l.drawBitmap(edge, 0, 0, white);
        Paint cut = new Paint(Paint.FILTER_BITMAP_FLAG);
        cut.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
        l.drawBitmap(edge, 0, 1.5f, cut);

        Paint shade = new Paint(Paint.DITHER_FLAG);
        shade.setShader(new LinearGradient(0, h * 0.2f, 0, h * 0.8f, 0x0AFFFFFF, 0x14000000, Shader.TileMode.CLAMP));
        shade.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP));
        new Canvas(logo).drawRect(0, 0, w, h, shade);
        cv.drawBitmap(logo, 0, 0, null);
        cv.drawBitmap(lit, 0, 0, null);
    }

    /** The icon at a higher density than the TV's own, since tiles are larger than launcher icons. */
    private static Drawable loadIcon(PackageManager pm, ResolveInfo ri) {
        ActivityInfo ai = ri.activityInfo;
        try {
            Resources r = pm.getResourcesForApplication(ai.applicationInfo);
            Resources.Theme theme = r.newTheme();
            theme.applyStyle(ai.getThemeResource(), true);
            Drawable d = r.getDrawableForDensity(ri.getIconResource(), DisplayMetrics.DENSITY_XXHIGH, theme);
            if (d != null) return d;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) { }
        return ri.loadIcon(pm);
    }

    // ---------------------------------------------------------------- adaptive icons

    private static boolean drawAdaptive(Canvas cv, AdaptiveIconDrawable icon, int w, int h, boolean hasBanner) {
        Drawable bg = icon.getBackground(), fg = icon.getForeground();
        Bitmap f = fg == null ? null : rasterize(fg, S);
        if (bg == null || opaqueShare(rasterize(bg, 24)) < 0.5f) {
            // No real background: treat the visible middle (72 of 108dp) as a loose logo.
            if (f == null) return false;
            int crop = S / 6;
            return drawFlat(cv, Bitmap.createBitmap(f, crop, crop, S - 2 * crop, S - 2 * crop), w, h, hasBanner);
        }
        drawSquare(cv, bg, w, w, h);
        shadeBackground(cv, rasterize(bg, 24).getPixel(12, 12), w, h);
        if (fg == null) return true;

        // Artwork that runs to the layer's sides would show a hard edge, so it covers the tile too.
        if (sideShare(f) > 0.3f) {
            drawSquare(cv, fg, w, w, h);
            return true;
        }
        // Otherwise size the logo by its visible bounds so every tile has the same optical weight.
        Rect box = bounds(f);
        if (box == null) return true;
        float side = Math.min(0.58f * h * S / box.height(), 0.64f * w * S / box.width());
        side = Math.max(1.2f * h, Math.min(1.9f * h, side));
        drawLogo(cv, fg, box, Math.round(side), w, h);
        return true;
    }

    /**
     * Draws a logo layer, fading out whatever faint glow it has beyond the logo itself. That glow is
     * meant to reach the edge of a small round icon; on a wide tile it would end in a visible box.
     */
    private static void drawLogo(Canvas cv, Drawable d, Rect box, int side, int w, int h) {
        Bitmap b = rasterize(d, side);
        float k = side / (float) S, soft = 0.10f * side, l = box.left * k, r = box.right * k;
        Paint p = new Paint();
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        float a = Math.max(0f, l - soft) / side, z = Math.min(side, r + soft) / side;
        p.setShader(new LinearGradient(0, 0, side, 0, new int[]{0, 0, Color.BLACK, Color.BLACK, 0, 0},
                new float[]{0f, a, l / side, r / side, z, 1f}, Shader.TileMode.CLAMP));
        new Canvas(b).drawRect(0, 0, side, side, p);
        Bitmap layer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        new Canvas(layer).drawBitmap(b, (w - side) / 2f, (h - side) / 2f, null);
        drawLayer(cv, layer);
    }

    /** Draws d as a side x side square centred in the tile; whatever overhangs is cropped. */
    private static void drawSquare(Canvas cv, Drawable d, int side, int w, int h) {
        int l = (w - side) / 2, t = (h - side) / 2;
        d.setBounds(l, t, l + side, t + side);
        d.draw(cv);
    }

    // ---------------------------------------------------------------- older, flat icons

    /** Returns false when the banner would look better than anything this icon allows. */
    private static boolean drawFlat(Canvas cv, Bitmap s, int w, int h, boolean hasBanner) {
        Rect box = bounds(s);
        if (box == null) return false;
        int n = s.getWidth();
        int[] px = new int[n * s.getHeight()];
        s.getPixels(px, 0, n, 0, 0, n, s.getHeight());

        int solid = 0;
        for (int p : px) if (Color.alpha(p) > SOLID) solid++;
        float coverage = solid / (float) (box.width() * box.height());

        Edge left = edge(px, n, box, 0), right = edge(px, n, box, 1);
        Edge top = edge(px, n, box, 2), bottom = edge(px, n, box, 3);
        // A wide logo can touch the sides of its plate, so a matching top and bottom are enough.
        boolean capsMatch = top.even && bottom.even && diff(top.color, bottom.color) < 34;
        // Matching sides may be a vertical gradient, but not a two-tone picture.
        boolean sidesMatch = left.even && right.even && diff(left.color, right.color) < 34
                && diff(mix(left.color, right.color), mix(top.color, bottom.color)) < 30;
        // Artwork that stands on the bottom edge: the other three sides still show the plate.
        boolean standing = left.even && right.even && top.even && diff(left.color, right.color) < 34
                && diff(mix(left.color, right.color), top.color) < 34;
        boolean plate = coverage > 0.7f && (standing || top.even && bottom.even && (capsMatch || sidesMatch));
        int mid = sidesMatch || standing ? mix(left.color, right.color) : mix(top.color, bottom.color);
        int low = capsMatch || sidesMatch ? bottom.color : mid;

        Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        if (plate && contrast(px, mid) > 0.02f) {
            // A logo on a coloured plate: continue the plate across the tile. The plate itself, its
            // soft rim and any baked-in shadow are keyed out so only the logo is drawn on top.
            Paint fill = new Paint(Paint.DITHER_FLAG);
            fill.setShader(new LinearGradient(0, 0, 0, h, new int[]{top.color, mid, low}, null, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, h, fill);
            // A square plate may be lit from one side: carry on the gradient between its corners.
            int[] corner = corners(px, n, box, mid);
            if (corner != null) {
                int[] wide = new int[w * h];
                for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) wide[y * w + x] = between(corner, x / (w - 1f), y / (h - 1f));
                cv.drawBitmap(Bitmap.createBitmap(wide, w, h, Bitmap.Config.ARGB_8888), 0, 0, null);
            }
            shadeBackground(cv, mid, w, h);
            for (int i = 0; i < px.length; i++) {
                float t = 2f * (i / n - box.top) / box.height();
                int here = t < 1 ? blend(top.color, mid, t) : blend(mid, low, t - 1);
                if (corner != null) here = between(corner, (i % n - box.left) / (float) box.width(), t / 2);
                // Stricter towards the sides, where a glow on the plate would end in a visible line.
                float side = Math.min(i % n - box.left, box.right - 1 - i % n) / (0.18f * box.width());
                float from = standing ? 10 : 10 + 45 * (1 - Math.max(0f, Math.min(1f, side)));
                float key = Color.alpha(px[i]) < 245 ? 0f : (diff(px[i], here) - from) / 24f;
                px[i] = (int) (255 * Math.max(0f, Math.min(1f, key))) << 24 | (px[i] & 0xFFFFFF);
            }
            Bitmap clean = Bitmap.createBitmap(px, n, s.getHeight(), Bitmap.Config.ARGB_8888);
            Bitmap layer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            drawBox(new Canvas(layer), clean, box, h * 1.02f / box.height(), w, h, smooth);
            drawLayer(cv, layer);
            return true;
        }

        boolean picture = coverage > 0.9f;
        if (picture && hasBanner) return false;
        if (picture) {
            // Picture icon and nothing better: float it over a soft wash of its own colours.
            Bitmap tiny = Bitmap.createScaledBitmap(Bitmap.createBitmap(s, box.left, box.top, box.width(), box.height()), 4, 3, true);
            cv.drawBitmap(tiny, null, new RectF(-w * 0.2f, -h * 0.2f, w * 1.2f, h * 1.2f), smooth);
            cv.drawColor(0x40000000);
            drawBox(cv, s, box, h * 0.78f / box.height(), w, h, smooth);
            return true;
        }

        // A loose logo: light tile for dark logos, otherwise a deep tile tinted with its colour.
        float[] hsv = new float[3];
        double r = 0, g = 0, b = 0, weight = 0, lum = 0, hueX = 0, hueY = 0, hues = 0;
        for (int p : px) {
            if (Color.alpha(p) <= SOLID) continue;
            Color.colorToHSV(p, hsv);
            double k = 0.05 + hsv[1] * hsv[2];
            r += Color.red(p) * k; g += Color.green(p) * k; b += Color.blue(p) * k; weight += k;
            lum += luma(p);
            double a = Math.toRadians(hsv[0]), s1 = hsv[1] * hsv[2];
            hueX += s1 * Math.cos(a); hueY += s1 * Math.sin(a); hues += s1;
        }
        Color.colorToHSV(Color.rgb((int) (r / weight), (int) (g / weight), (int) (b / weight)), hsv);
        int hi, lo;
        // Many colours average out to mud, so those logos go on white too.
        boolean rainbow = hues > solid * 0.35 && Math.hypot(hueX, hueY) < hues * 0.5;
        if (rainbow || lum / solid < 70) {
            hi = 0xFFFAFAFC; lo = 0xFFD8D8DE;
        } else {
            float sat = hsv[1] * 0.55f;
            hi = Color.HSVToColor(new float[]{hsv[0], sat, 0.30f});
            lo = Color.HSVToColor(new float[]{hsv[0], sat, 0.15f});
        }
        Paint fill = new Paint(Paint.DITHER_FLAG);
        fill.setShader(new LinearGradient(0, 0, 0, h, hi, lo, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, w, h, fill);
        float target = coverage > 0.7f ? 0.76f : 0.62f;   // solid shapes such as round badges read better larger
        Bitmap layer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        drawBox(new Canvas(layer), s, box, Math.min(target * h / box.height(), 0.68f * w / box.width()), w, h, smooth);
        drawLayer(cv, layer);
        return true;
    }

    /** Colours just inside the four corners, or null if the plate is rounded or they aren't plate. */
    private static int[] corners(int[] px, int n, Rect box, int plate) {
        int l = box.left + 4, r = box.right - 5, t = box.top + 4, b = box.bottom - 5;
        int[] c = {px[t * n + l], px[t * n + r], px[b * n + l], px[b * n + r]};
        for (int v : c) if (Color.alpha(v) < 250 || diff(v, plate) > 60) return null;
        return c;
    }

    private static int between(int[] c, float x, float y) { return blend(blend(c[0], c[1], x), blend(c[2], c[3], x), y); }

    private static void drawBox(Canvas cv, Bitmap s, Rect box, float scale, int w, int h, Paint p) {
        float bw = box.width() * scale / 2f, bh = box.height() * scale / 2f;
        cv.drawBitmap(s, box, new RectF(w / 2f - bw, h / 2f - bh, w / 2f + bw, h / 2f + bh), p);
    }

    static final class Edge { int color; boolean even; }

    /** Colour just inside one side of the icon (0 left, 1 right, 2 top, 3 bottom), and whether it's uniform. */
    private static Edge edge(int[] px, int n, Rect box, int side) {
        boolean horizontal = side < 2;
        int along = horizontal ? box.height() : box.width();
        int across = horizontal ? box.width() : box.height();
        int count = 0, total = 0;
        int[] found = new int[along];
        for (int i = along * 3 / 10; i < along * 7 / 10; i++) {
            total++;
            for (int d = 0; d < across / 5; d++) {
                int q = d + 4; // past the anti-aliased rim
                int x = side == 0 ? box.left + d : side == 1 ? box.right - 1 - d : box.left + i;
                int y = side == 2 ? box.top + d : side == 3 ? box.bottom - 1 - d : box.top + i;
                if (Color.alpha(px[y * n + x]) <= SOLID) continue;
                x = side == 0 ? box.left + q : side == 1 ? box.right - 1 - q : x;
                y = side == 2 ? box.top + q : side == 3 ? box.bottom - 1 - q : y;
                if (x >= box.left && x < box.right && y >= box.top && y < box.bottom) found[count++] = px[y * n + x];
                break;
            }
        }
        Edge e = new Edge();
        if (count == 0) return e;
        long r = 0, g = 0, b = 0;
        for (int i = 0; i < count; i++) { r += Color.red(found[i]); g += Color.green(found[i]); b += Color.blue(found[i]); }
        e.color = Color.rgb((int) (r / count), (int) (g / count), (int) (b / count));
        int[] off = new int[count];
        for (int i = 0; i < count; i++) off[i] = diff(found[i], e.color);
        Arrays.sort(off);
        // On a near-black plate a glow this strong is still barely visible.
        e.even = count > total * 0.8f && off[(int) ((count - 1) * 0.9f)] < (luma(e.color) < 60 ? 44 : 26);
        return e;
    }

    // ---------------------------------------------------------------- shared

    private static void drawCover(Canvas cv, Drawable d, int w, int h) {
        int iw = Math.max(1, d.getIntrinsicWidth()), ih = Math.max(1, d.getIntrinsicHeight());
        float k = Math.max(w / (float) iw, h / (float) ih);
        int dw = Math.round(iw * k), dh = Math.round(ih * k);
        d.setBounds((w - dw) / 2, (h - dh) / 2, (w - dw) / 2 + dw, (h - dh) / 2 + dh);
        d.setFilterBitmap(true);
        d.draw(cv);
    }

    /** Rounded corners and the faint edge a resting icon has on tvOS. */
    private static Bitmap finish(Bitmap art, float radius) {
        int w = art.getWidth(), h = art.getHeight();
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        cv.drawPath(outline(w, h, radius, 0), p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setShader(new LinearGradient(0, 0, 0, h, new int[]{0x33FFFFFF, 0x0FFFFFFF, 0x0FFFFFFF}, new float[]{0f, 0.12f, 1f}, Shader.TileMode.CLAMP));
        cv.drawPath(outline(w, h, radius, 1f), p);
        art.recycle();
        return out;
    }

    /** A rectangle with Apple's continuous corners, drawn inset from the edges. */
    static Path outline(float w, float h, float radius, float inset) {
        float[] k = Lens.Shape.CORNER;
        float r = radius - inset, l = inset, t = inset, e = w - inset, b = h - inset;
        Path p = new Path();
        p.moveTo(l + k[0] * r, t);
        p.lineTo(e - k[0] * r, t);
        for (int i = 2; i < k.length; i += 6) p.cubicTo(e - k[i] * r, t + k[i + 1] * r, e - k[i + 2] * r, t + k[i + 3] * r, e - k[i + 4] * r, t + k[i + 5] * r);
        p.lineTo(e, b - k[0] * r);
        for (int i = k.length - 4; i > 0; i -= 6) p.cubicTo(e - k[i] * r, b - k[i + 1] * r, e - k[i - 2] * r, b - k[i - 1] * r, e - k[i - 4] * r, b - k[i - 3] * r);
        p.lineTo(l + k[0] * r, b);
        for (int i = 2; i < k.length; i += 6) p.cubicTo(l + k[i] * r, b - k[i + 1] * r, l + k[i + 2] * r, b - k[i + 3] * r, l + k[i + 4] * r, b - k[i + 5] * r);
        p.lineTo(l, t + k[0] * r);
        for (int i = k.length - 4; i > 0; i -= 6) p.cubicTo(l + k[i] * r, t + k[i + 1] * r, l + k[i - 2] * r, t + k[i - 1] * r, l + k[i - 4] * r, t + k[i - 3] * r);
        p.close();
        return p;
    }

    private static Bitmap rasterize(Drawable d, int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, size, size);
        d.setFilterBitmap(true);
        d.draw(new Canvas(b));
        return b;
    }

    /** Bounds of the solid part of the icon, or null if there isn't one. */
    private static Rect bounds(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight(), l = w, t = h, r = -1, bt = -1;
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            if (Color.alpha(px[y * w + x]) <= SOLID) continue;
            l = Math.min(l, x); r = Math.max(r, x); t = Math.min(t, y); bt = Math.max(bt, y);
        }
        return r - l < 8 || bt - t < 8 ? null : new Rect(l, t, r + 1, bt + 1);
    }

    /** How much of the left and right sides (over the height that stays visible) is painted. */
    private static float sideShare(Bitmap b) {
        int hit = 0, total = 0, n = b.getWidth();
        for (int y = n / 5; y < n * 4 / 5; y++) {
            if (Color.alpha(b.getPixel(2, y)) > 100) hit++;
            if (Color.alpha(b.getPixel(n - 3, y)) > 100) hit++;
            total += 2;
        }
        return hit / (float) total;
    }

    private static float opaqueShare(Bitmap b) {
        int hit = 0, n = b.getWidth() * b.getHeight();
        int[] px = new int[n];
        b.getPixels(px, 0, b.getWidth(), 0, 0, b.getWidth(), b.getHeight());
        for (int p : px) if (Color.alpha(p) > SOLID) hit++;
        return hit / (float) n;
    }

    /** Share of the icon that clearly differs from its plate colour, i.e. is there a logo on it at all. */
    private static float contrast(int[] px, int plate) {
        int hit = 0, solid = 0;
        for (int p : px) if (Color.alpha(p) > SOLID) { solid++; if (diff(p, plate) > 40) hit++; }
        return solid == 0 ? 0 : hit / (float) solid;
    }

    private static int diff(int a, int b) {
        return Math.max(Math.abs(Color.red(a) - Color.red(b)),
                Math.max(Math.abs(Color.green(a) - Color.green(b)), Math.abs(Color.blue(a) - Color.blue(b))));
    }

    private static int mix(int a, int b) { return blend(a, b, 0.5f); }

    private static int blend(int a, int b, float t) {
        t = Math.max(0f, Math.min(1f, t));
        return Color.rgb((int) (Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    private static float luma(int c) {
        return 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c);
    }
}
