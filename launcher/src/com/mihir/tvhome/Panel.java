package com.mihir.tvhome;

import android.animation.ObjectAnimator;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * A pop-up made of separate pieces of liquid glass, used for Control Center and an app's options.
 * Each piece bends what is really on screen behind it, icons and all, so the screen is captured as
 * the panel opens and the glass is painted from that.
 */
final class Panel {
    /** Optics by size, the last dozen. Worker thread only. */
    private static final Map<String, Optics> LENSES = new LinkedHashMap<String, Optics>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Optics> e) { return size() > 12; }
    };
    private static final PathInterpolator EASE = new PathInterpolator(0.25f, 0.8f, 0.2f, 1f);
    /** Shoots a little past its end and settles, as glass does on tvOS; and back in without a bounce. */
    private static final PathInterpolator SPRING = new PathInterpolator(0.3f, 1.28f, 0.5f, 1f), AWAY = new PathInterpolator(0.5f, 0f, 0.75f, 0.4f);
    private static final int OPEN_MS = 420, CLOSE_MS = 210;
    private static final List<Panel> LEAVING = new ArrayList<>();   // closed, and still on their way out

    /** One piece of glass. */
    final class Piece {
        final Backdrop.Glass view;
        final int px, py, w, h;
        final float radius;
        private final FrameLayout holder;   // moves as the panel opens and closes; view itself grows under focus
        private Bitmap glass;

        Piece(int px, int py, int w, int h, float radius) {
            this.px = px; this.py = py; this.w = w; this.h = h; this.radius = radius;
            view = new Backdrop.Glass(home, home.backdrop(), radius, s -> glass, null);
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h);
            p.leftMargin = bleed + px;
            p.topMargin = bleed + py;
            holder = new FrameLayout(home) {
                @Override public boolean hasOverlappingRendering() { return false; }   // fades without an extra layer
            };
            holder.setClipChildren(false);
            holder.addView(view, new FrameLayout.LayoutParams(-1, -1));
            root.addView(holder, p);
            pieces.add(this);
            width = Math.max(width, px + w);
            height = Math.max(height, py + h);
        }

        /** Makes the whole piece a button: it turns white and lifts a little under focus. */
        void button(String name, Lit lit, Runnable action) { button(name, lit, true, action); }

        /** @param closes whether pressing it closes the panel first */
        void button(String name, Lit lit, boolean closes, Runnable action) {
            view.setContentDescription(name);
            view.setFocusable(true);
            view.setFocusableInTouchMode(true);
            view.setOnClickListener(v -> { if (closes) close(); action.run(); });
            view.setOnFocusChangeListener((v, has) -> {
                view.setLit(has);
                lit.set(has);
                holder.setTranslationZ(has ? 1 : 0);
                float s = has ? 1.06f : 1f;
                v.animate().scaleX(s).scaleY(s).setInterpolator(EASE).setDuration(200).start();
            });
        }

        /** Paints this piece. Worker thread. */
        private Bitmap paint() {
            String size = w + "x" + h + "r" + radius;
            Optics lens = LENSES.get(size);
            if (lens == null) LENSES.put(size, lens = Optics.panel(w, h, radius, home.getResources().getDisplayMetrics().density));
            return behind.bake(lens, x + bleed + px, y + bleed + py, 1f, Picture.SOFT, 0f, 1);
        }

        /** Puts it part of the way towards where the panel grows from, small and see-through. */
        private void tuckIn(float far, float size) {
            holder.setTranslationX(far * (fromX - x - bleed - px - w / 2f));
            holder.setTranslationY(far * (fromY - y - bleed - py - h / 2f));
            holder.setScaleX(size);
            holder.setScaleY(size);
            holder.setAlpha(0.01f);   // not quite nothing, or its pictures wouldn't be made ready
        }

        private float distance() { return (float) Math.hypot(fromX - x - bleed - px - w / 2f, fromY - y - bleed - py - h / 2f); }
    }

    final MainActivity home;
    int x, y;                            // where the window is on screen
    private final int bleed;             // space around the pieces for them to grow into
    private final FrameLayout root;
    private final List<Piece> pieces = new ArrayList<>();
    private final List<View[]> stops = new ArrayList<>();   // focusable things, line by line
    private int width, height;
    private Picture behind;              // what's on screen as it opens; worker thread only
    private PopupWindow window;
    private Runnable closed, wired;
    private boolean keyboard, cancelled, leaving;   // cancelled: closed before its glass was ready
    private int fromX = -1, fromY;       // the point on screen it grows out of, if any
    private final List<View> labels = new ArrayList<>();
    private LinearLayout list;           // rows, for a plain menu

    Panel(MainActivity home) {
        this.home = home;
        bleed = home.dp(14);
        root = new FrameLayout(home);
        root.setClipChildren(false);
        root.setClipToPadding(false);
    }

    int width() { return width; }

    int height() { return height; }

    Piece piece(int px, int py, int w, int h, float radius) { return new Piece(px, py, w, h, radius); }

    /** Lets the TV's keyboard open for a text field in here, and opens it straight away. */
    void usesKeyboard() { keyboard = true; }

    /** Adjusts where focus goes, after the lines have been joined up. */
    void afterWiring(Runnable r) { wired = r; }

    /** A line of things focus can stop at, below the previous one. */
    void line(View... v) { stops.add(v); }

    /** Words straight on the wallpaper, outside any piece. */
    void label(TextView t, int px, int py, int w, int h) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h);
        p.leftMargin = bleed + px;
        p.topMargin = bleed + py;
        root.addView(t, p);
        labels.add(t);
        height = Math.max(height, py + h);
    }

    /** Has every piece spring out of this point on screen, and go back into it. */
    void growFrom(int x, int y) { fromX = x; fromY = y; }

    /** Fills the panel with a single menu of rows; call {@link #addRow} count times after. */
    void menu(int w, int count) {
        int pad = home.dp(8);
        Piece p = piece(0, 0, w, count * home.dp(42) + 2 * pad, home.dp(22));
        list = new LinearLayout(home);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(pad, pad, pad, pad);
        p.view.addView(list, new FrameLayout.LayoutParams(-1, -1));
    }

    void addRow(Glyph.Kind icon, String label, Runnable action) { addRow(icon, label, null, action); }

    void addRow(Glyph.Kind icon, String label, String value, Runnable action) { row(icon, label, value, () -> { close(); action.run(); }); }

    /** A row that stays open when pressed, and then shows its new value. */
    void addSwitch(Glyph.Kind icon, String label, Supplier<String> value, Runnable action) {
        TextView[] side = {null};
        side[0] = row(icon, label, value.get(), () -> { action.run(); side[0].setText(value.get()); });
    }

    private TextView row(Glyph.Kind icon, String label, String value, Runnable pressed) {
        LinearLayout r = new LinearLayout(home);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(home.dp(12), 0, home.dp(14), 0);
        r.setContentDescription(label);
        Glyph g = new Glyph(home, icon);
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(home.dp(18), home.dp(18));
        gp.rightMargin = home.dp(10);
        r.addView(g, gp);
        if (icon == null) g.setVisibility(View.GONE);
        TextView name = home.body(label), side = home.caption(value);
        name.setMaxWidth(home.dp(560));
        side.setGravity(Gravity.END);
        side.setPadding(home.dp(16), 0, 0, 0);
        r.addView(name);
        r.addView(side, new LinearLayout.LayoutParams(0, -2, 1f));
        focusable(r, home.dp(14), on -> {
            name.setTextColor(on ? 0xFF1C1C1E : Color.WHITE);
            side.setTextColor(on ? 0x991C1C1E : 0x99FFFFFF);
            g.setColor(on ? 0xFF1C1C1E : Color.WHITE);
        });
        r.setOnClickListener(v -> pressed.run());
        list.addView(r, new LinearLayout.LayoutParams(-1, home.dp(42)));
        line(r);
        return side;
    }

    /** Opens with the pieces' top-left at left, top. */
    void open(int left, int top, View first, Runnable onClosed) {
        x = left - bleed; y = top - bleed;
        closed = onClosed;
        wire();
        if (wired != null) wired.run();
        home.captureScreen(shot -> home.background(() -> {
            Bitmap b = shot != null ? shot : Bitmap.createBitmap(home.screenW() / 2, home.screenH() / 2, Bitmap.Config.ARGB_8888);
            behind = Picture.capture(b, 3);
            b.recycle();
            finish(first);
        }));
    }

    /** Worker thread. */
    private void finish(View first) {
        for (Piece p : pieces) p.glass = p.paint();
        behind.free();
        behind = null;
        home.onMain(() -> show(first));
    }

    private void show(View first) {
        if (cancelled || !home.isInFront()) { done(); return; }
        window = new PopupWindow(root, width + 2 * bleed, height + 2 * bleed, true) {
            // Back, a button or the home screen: they all end up here.
            @Override public void dismiss() { if (leaving || !isShowing()) super.dismiss(); else leave(); }
        };
        window.setClippingEnabled(false);
        window.setAnimationStyle(0);
        if (keyboard) {
            window.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        }
        window.setOnDismissListener(this::done);
        window.showAtLocation(home.getWindow().getDecorView(), Gravity.TOP | Gravity.START, x, y);
        arrive();
        View start = first != null ? first : stops.get(0)[0];
        start.requestFocus();
        if (keyboard) start.postDelayed(start::performClick, 260);   // once the window can take typing
    }

    private void arrive() {
        if (fromX < 0) {
            root.setAlpha(0.01f);
            root.setPivotX(x > home.screenW() / 2 ? width + bleed : bleed);
            root.setPivotY(bleed);
            root.setScaleX(0.88f);
            root.setScaleY(0.88f);
            afterFirstFrame(() -> { root.animate().scaleX(1f).scaleY(1f).setInterpolator(SPRING).setDuration(340).start(); fade(root, 1f, 0, 130); });
            return;
        }
        // The nearest pieces lead and the rest follow, so it pours out rather than appearing at once.
        float far = 1f;
        for (Piece p : pieces) far = Math.max(far, p.distance());
        for (Piece p : pieces) p.tuckIn(0.62f, 0.3f);
        for (View v : labels) v.setAlpha(0f);
        float most = far;
        afterFirstFrame(() -> springOut(most));
    }

    private void springOut(float far) {
        for (Piece p : pieces) {
            int wait = Math.round(70 * p.distance() / far);
            p.holder.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).setInterpolator(SPRING).setDuration(OPEN_MS).setStartDelay(wait).start();
            fade(p.holder, 1f, wait, 150);
        }
        for (View v : labels) fade(v, 1f, 200, 160);
    }

    /** A new window's first frame is slow: moving only starts once it's up, so none of the movement is lost. */
    private void afterFirstFrame(Runnable r) { root.postOnAnimation(() -> root.postOnAnimation(() -> { if (!leaving) r.run(); })); }

    /** Hands the remote back to the home screen at once, then plays the way out. */
    private void leave() {
        leaving = true;
        LEAVING.add(this);
        window.setFocusable(false);
        window.setTouchable(false);
        window.update();
        if (fromX < 0) {
            root.animate().scaleX(0.92f).scaleY(0.92f).setInterpolator(AWAY).setStartDelay(0).setDuration(150).start();
            fade(root, 0f, 0, 140);
        } else {
            float far = 1f;
            for (Piece p : pieces) far = Math.max(far, p.distance());
            for (Piece p : pieces) {   // the furthest go first
                int wait = Math.round(40 * (1 - p.distance() / far));
                p.holder.animate().translationX(0.62f * (fromX - x - bleed - p.px - p.w / 2f)).translationY(0.62f * (fromY - y - bleed - p.py - p.h / 2f))
                        .scaleX(0.3f).scaleY(0.3f).setInterpolator(AWAY).setDuration(CLOSE_MS).setStartDelay(wait).start();
                fade(p.holder, 0f, wait + 60, CLOSE_MS - 70);
            }
            for (View v : labels) fade(v, 0f, 0, 60);
        }
        home.main().postDelayed(this::gone, fromX < 0 ? 160 : CLOSE_MS + 50);
        finished();
    }

    private static void fade(View v, float to, int wait, int ms) {
        ObjectAnimator a = ObjectAnimator.ofFloat(v, View.ALPHA, to).setDuration(ms);
        a.setStartDelay(wait);
        a.start();
    }

    private void gone() { if (LEAVING.remove(this) && window != null) window.dismiss(); }

    /** Takes away any panel still on its way out, before the home screen goes. */
    static void endAll() { for (Panel p : new ArrayList<>(LEAVING)) p.gone(); }

    void close() {
        if (leaving) return;
        if (window != null) window.dismiss(); else cancelled = true;
    }

    private void done() {
        window = null;
        for (Piece p : pieces) p.glass = null;
        finished();
    }

    /** Tells whoever opened it, once. */
    private void finished() {
        Runnable r = closed;
        closed = null;
        if (r != null) r.run();
    }

    /** Up and Down go line by line, Left and Right along a line, and nothing escapes the panel. */
    private void wire() {
        for (View[] line : stops) for (View v : line) if (v.getId() == View.NO_ID) v.setId(View.generateViewId());
        for (int i = 0; i < stops.size(); i++) {
            View[] line = stops.get(i);
            for (int k = 0; k < line.length; k++) {
                line[k].setNextFocusLeftId(line[Math.max(0, k - 1)].getId());
                line[k].setNextFocusRightId(line[Math.min(line.length - 1, k + 1)].getId());
                line[k].setNextFocusUpId((i == 0 ? line[k] : across(line.length, k, stops.get(i - 1))).getId());
                line[k].setNextFocusDownId((i == stops.size() - 1 ? line[k] : across(line.length, k, stops.get(i + 1))).getId());
            }
        }
    }

    /** What sits above or below position k of n in another line. */
    private static View across(int n, int k, View[] other) {
        return other[Math.max(0, Math.min(other.length - 1, (int) ((k + 0.5f) * other.length / n)))];
    }

    interface Lit { void set(boolean on); }

    /** Makes a view inside a piece a focus stop that turns white with dark content. */
    void focusable(ViewGroup v, int corner, Lit lit) {
        v.setFocusable(true);
        v.setFocusableInTouchMode(true);
        v.setClickable(true);
        v.setDefaultFocusHighlightEnabled(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(corner);
        bg.setColor(Color.TRANSPARENT);
        v.setBackground(bg);
        v.setOnFocusChangeListener((w, has) -> { bg.setColor(has ? 0xF5FFFFFF : Color.TRANSPARENT); lit.set(has); });
    }

    static TextView oneLine(TextView t) {
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }
}
