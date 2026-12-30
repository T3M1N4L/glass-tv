package com.mihir.tvhome;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.List;

/** Full-screen background. Shows a {@link Scene} and dissolves to the next; the glass follows along. */
final class Backdrop extends View {
    private Scene scene, previous, pending;
    private float fade = 1f, open;   // dissolve progress; 0 = dock, 1 = app grid
    private boolean fading;
    private ValueAnimator anim;
    private final List<View> glass = new ArrayList<>();
    private final Paint image = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF full = new RectF();

    Backdrop(Context c) { super(c); }

    Scene scene() { return scene; }

    void show(Scene next) {
        if (fading) { pending = next == scene ? null : next; return; }   // finish this one first
        if (next == scene) return;
        previous = scene;
        scene = next;
        fade = 0f;
        fading = true;
        ValueAnimator a = anim = ValueAnimator.ofFloat(0f, 1f).setDuration(700);
        a.setInterpolator(new PathInterpolator(0.35f, 0f, 0.35f, 1f));
        a.addUpdateListener(v -> { fade = (float) v.getAnimatedValue(); refresh(); });
        a.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator x) {
                fading = false;
                fade = 1f;
                previous = null;
                refresh();
                Scene p = pending;
                pending = null;
                if (p != null) show(p);
            }
        });
        a.start();
    }

    /** Changes at once, for while nobody can see it. */
    void swap(Scene next) {
        pending = null;
        if (anim != null) anim.end();
        scene = next;
        refresh();
    }

    void setOpen(float v) {
        if (v == open) return;
        open = v;
        refresh();
    }

    private void refresh() {
        invalidate();
        for (int i = 0; i < glass.size(); i++) glass.get(i).invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) { full.set(0, 0, w, h); }

    @Override
    protected void onDraw(Canvas c) {
        if (scene == null || (previous == null && fade < 1f)) c.drawColor(Color.BLACK);
        if (scene == null) return;
        if (previous != null) draw(c, previous, 1f);
        draw(c, scene, fade);
    }

    private void draw(Canvas c, Scene s, float k) {
        if (open < 1f) { image.setAlpha(Math.round(255 * k)); c.drawBitmap(s.image, null, full, image); }
        if (open > 0f) { image.setAlpha(Math.round(255 * k * open)); c.drawBitmap(s.soft, null, full, image); }
    }

    /** A glass panel. The glass itself is already painted; this only places it. */
    static final class Glass extends FrameLayout {
        interface Picture { Bitmap of(Scene s); }

        /** The same glass at even steps from the dock's place to the app grid's. */
        interface Steps { Bitmap[] of(Scene s); }

        private final Backdrop backdrop;
        private Picture resting;
        private final Steps steps;
        private final float radius;
        private boolean lit;   // solid white, used for focus
        private final RectF rect = new RectF();
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG), white = new Paint(Paint.ANTI_ALIAS_FLAG);

        /** @param steps if the panel moves as the app grid opens; otherwise null, and resting is used */
        Glass(Context c, Backdrop backdrop, float radius, Picture resting, Steps steps) {
            super(c);
            this.backdrop = backdrop;
            this.radius = radius;
            this.resting = resting;
            this.steps = steps;
            white.setColor(0xF5FFFFFF);
            setWillNotDraw(false);
            setClipChildren(false);
            setClipToPadding(false);
            setDefaultFocusHighlightEnabled(false);
        }

        void setPicture(Picture p) { resting = p; invalidate(); }

        void setLit(boolean v) { lit = v; invalidate(); }

        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); backdrop.glass.add(this); }

        @Override protected void onDetachedFromWindow() { backdrop.glass.remove(this); super.onDetachedFromWindow(); }

        @Override
        protected void onDraw(Canvas c) {
            rect.set(0, 0, getWidth(), getHeight());
            if (lit) { c.drawRoundRect(rect, radius, radius, white); return; }
            if (backdrop.previous != null) draw(c, backdrop.previous, 1f);
            if (backdrop.scene != null) draw(c, backdrop.scene, backdrop.fade);
        }

        private void draw(Canvas c, Scene s, float k) {
            if (steps == null) { blit(c, resting.of(s), k); return; }
            Bitmap[] all = steps.of(s);
            float at = backdrop.open * (all.length - 1);
            int i = Math.min(all.length - 1, (int) at);
            blit(c, all[i], k);
            if (at > i) blit(c, all[i + 1], k * (at - i));
        }

        private void blit(Canvas c, Bitmap b, float k) {
            if (b == null) return;
            paint.setAlpha(Math.round(255 * k));
            c.drawBitmap(b, null, rect, paint);
        }
    }
}
