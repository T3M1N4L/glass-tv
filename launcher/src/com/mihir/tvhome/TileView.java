package com.mihir.tvhome;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/**
 * One app tile. Focus lifts it: larger, a soft shadow, a glow near the top left and a thin lit rim,
 * with sizes and strengths measured from Apple's pictures of the tvOS 27 Home Screen. At
 * rest it is a single picture; the shadow and the sheen are shared pictures that fade in.
 */
final class TileView extends View {
    static final float FOCUS_SCALE = 1.22f;
    private static final float PRESS_SCALE = 1.14f;
    private static final Interpolator POP = new PathInterpolator(0.2f, 0.9f, 0.25f, 1.08f);
    private static final Interpolator SETTLE = new PathInterpolator(0.25f, 0.8f, 0.25f, 1f);

    private final Bitmap art, shadow, sheen;
    private final float density;
    private final int margin;
    private final RectF rect = new RectF(), shadowRect = new RectF();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);   // smooth edges while it wiggles
    private float lift;   // 0 resting, 1 focused
    private ValueAnimator anim, slide;
    private float baseY, offX, offY;   // where the grid puts it, and how far it still has to travel there

    TileView(Context c, Bitmap art, Bitmap shadow, Bitmap sheen, int shadowMargin) {
        super(c);
        this.art = art;
        this.shadow = shadow;
        this.sheen = sheen;
        margin = shadowMargin;
        density = getResources().getDisplayMetrics().density;
        setFocusable(true);
        setFocusableInTouchMode(true);   // a stray mouse or adb tap must not lose the highlight
        setClickable(true);
        setDefaultFocusHighlightEnabled(false);
        setOutlineProvider(null);   // elevation is only used for draw order; the shadow is our own
    }

    /** A blurred black tile shape, shared by every tile. Half size: it's a blur, nobody can tell. */
    static Bitmap makeShadow(int w, int h, float radius, int margin) {
        Bitmap b = Bitmap.createBitmap((w + 2 * margin) / 2, (h + 2 * margin) / 2, Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setMaskFilter(new BlurMaskFilter(margin / 4.5f, BlurMaskFilter.Blur.NORMAL));
        float m = margin / 2f;
        new Canvas(b).drawRoundRect(m, m, m + w / 2f, m + h / 2f, radius / 2, radius / 2, p);
        return Scene.hardware(b);
    }

    /** Light on a focused tile: a soft oval glow in the upper left, and a rim lit from there. */
    static Bitmap makeSheen(int w, int h, float radius) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Path shape = TileArt.outline(w, h, radius, 0), rim = TileArt.outline(w, h, radius, 1f);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0.3f * w, 0.1f * h, w, h, 0x00000000, 0x12000000, Shader.TileMode.CLAMP));
        c.drawPath(shape, p);
        p.setShader(oval(0.28f * w, 0.08f * h, 0.54f * w, 0.47f * h, new int[]{0x1FFFFFFF, 0x1BFFFFFF, 0x12FFFFFF, 0x07FFFFFF, 0x00FFFFFF}));
        c.drawPath(shape, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2f);
        p.setShader(new LinearGradient(0, 0, 0, h, new int[]{0x12FFFFFF, 0x12FFFFFF, 0x2BFFFFFF}, new float[]{0f, 0.8f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(rim, p);
        p.setShader(oval(0.3f * w, 0, 0.62f * w, 0.9f * h, new int[]{0x57FFFFFF, 0x4DFFFFFF, 0x33FFFFFF, 0x14FFFFFF, 0x00FFFFFF}));
        c.drawPath(rim, p);
        return Scene.hardware(b);
    }

    private static Shader oval(float x, float y, float rx, float ry, int[] colors) {
        Shader s = new RadialGradient(0, 0, 1, colors, null, Shader.TileMode.CLAMP);
        Matrix m = new Matrix();
        m.setScale(rx, ry);
        m.postTranslate(x, y);
        s.setLocalMatrix(m);
        return s;
    }

    /** Set by the grid as its rows spread apart. */
    void setBaseY(float y) { baseY = y; setTranslationY(baseY + offY); }

    float baseY() { return baseY; }

    /** After being given a new place: glides there from dx, dy away. */
    void slideFrom(float dx, float dy) {
        float x0 = offX + dx, y0 = offY + dy;
        if (slide != null) slide.cancel();
        slide = ValueAnimator.ofFloat(1f, 0f).setDuration(280);
        slide.setInterpolator(SETTLE);
        slide.addUpdateListener(a -> {
            float k = (float) a.getAnimatedValue();
            offX = x0 * k; offY = y0 * k;
            setTranslationX(offX);
            setTranslationY(baseY + offY);
        });
        offX = x0; offY = y0;
        setTranslationX(offX);
        setTranslationY(baseY + offY);
        slide.start();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) { rect.set(0, 0, w, h); }

    @Override
    public boolean hasOverlappingRendering() { return false; }   // lets the row fade without an extra layer

    @Override
    protected void onDraw(Canvas c) {
        float k = Math.max(0f, Math.min(1f, lift));
        if (k > 0f) {
            float drop = 9 * density * k;
            shadowRect.set(-margin, -margin + drop, rect.right + margin, rect.bottom + margin + drop);
            paint.setAlpha((int) (165 * k));
            c.drawBitmap(shadow, null, shadowRect, paint);
        }
        paint.setAlpha(255);
        c.drawBitmap(art, null, rect, paint);
        if (k > 0f) {
            paint.setAlpha((int) (255 * k));
            c.drawBitmap(sheen, null, rect, paint);
        }
    }

    @Override
    protected void onFocusChanged(boolean has, int direction, android.graphics.Rect prev) {
        super.onFocusChanged(has, direction, prev);
        setTranslationZ(has ? density : 0);   // over its neighbours
        animateTo(has ? FOCUS_SCALE : 1f, has ? 1f : 0f, has ? 260 : 200, has ? POP : SETTLE);
    }

    @Override
    public void setPressed(boolean pressed) {
        if (pressed == isPressed()) return;
        super.setPressed(pressed);
        if (isFocused()) animateTo(pressed ? PRESS_SCALE : FOCUS_SCALE, 1f, 120, SETTLE);
    }

    private void animateTo(float scale, float toLift, long ms, Interpolator curve) {
        if (anim != null) anim.cancel();
        float s0 = getScaleX(), l0 = lift;
        anim = ValueAnimator.ofFloat(0f, 1f).setDuration(ms);
        anim.setInterpolator(curve);
        anim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            setScaleX(s0 + (scale - s0) * t);
            setScaleY(s0 + (scale - s0) * t);
            float l = l0 + (toLift - l0) * t;
            if (l != lift) { lift = l; invalidate(); }
        });
        anim.start();
    }
}
