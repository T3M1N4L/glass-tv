package com.mihir.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.media.session.PlaybackState;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Opens from the clock. The sizes and shapes are Apple's, measured from its picture of Control Center
 * in tvOS 27, but laid out sideways so it stays above the dock: one large button, pills beside it
 * and small circles below, with whatever is playing to their left.
 */
final class ControlCenter {
    private static final int ACROSS = 7;   // circles to a line

    private final MainActivity home;
    private Panel panel;
    private NowPlaying.Track track;
    private TextView title, artist, elapsed, left;
    private Cover cover;
    private Progress progress;
    private Glyph play, bars;
    private int x0;       // left edge of the buttons, past the player
    private View head;    // of the player: its picture and names
    private View[] keys = {}, circles = {};
    private TextView name;   // of the circle that has focus
    private final Runnable second = this::tick;

    ControlCenter(MainActivity home) { this.home = home; }

    boolean isOpen() { return panel != null; }

    void close() { if (panel != null) panel.close(); }

    void open(NowPlaying.Track t) {
        if (panel != null) return;
        track = t;
        x0 = 0;
        keys = circles = new View[0];
        head = null;
        Panel p = panel = new Panel(home);
        View first = t == null ? null : addPlayer(p);
        home.addControls(this);
        name = home.caption("");
        name.setGravity(Gravity.CENTER);
        name.setTextColor(Color.WHITE);
        name.setShadowLayer(home.dp(6), 0, home.dp(1), 0xB3000000);
        p.label(name, x0, p.height() + home.dp(7), wide(), home.dp(20));
        if (t != null) update(t);
        p.growFrom(home.clockX(), home.clockY());
        p.open(home.controlRight() - p.width(), home.controlTop(), first, () -> {
            panel = null;
            home.main().removeCallbacks(second);
        });
        tick();
    }

    // ---------------------------------------------------------------- buttons

    /** Of the player. */
    private int width() { return home.dp(232); }

    /** Of the buttons: three pills across. */
    private int wide() { return 3 * pillW() + 2 * gap(); }

    private int circle() { return (wide() - (ACROSS - 1) * gap()) / ACROSS; }

    private int tilesH() { return 2 * pillH() + gap(); }

    private int gap() { return home.dp(9); }

    private int pillW() { return (width() - gap()) / 2; }

    private int pillH() { return home.dp(50); }

    /** One button: its symbol, name, a second line or null, and what it does. */
    static final class Item {
        final Glyph.Kind icon;
        final String name;
        final Supplier<String> value;
        final boolean stays;
        final Runnable action;

        /** @param stays pressing it changes its value rather than closing Control Center */
        Item(Glyph.Kind icon, String name, Supplier<String> value, boolean stays, Runnable action) {
            this.icon = icon; this.name = name; this.value = value; this.stays = stays; this.action = action;
        }

        Item(Glyph.Kind icon, String name, Runnable action) { this(icon, name, null, false, action); }
    }

    /** The large button, two pills stacked beside it, and two more beside those. */
    void addTiles(Item large, Item upper, Item lower, Item upper2, Item lower2) {
        int side = tilesH(), w = pillW(), x1 = x0 + w + gap(), x2 = x1 + w + gap(), low = pillH() + gap();
        Panel.Piece big = panel.piece(x0, 0, w, side, home.dp(26));
        Glyph g = new Glyph(home, large.icon);
        TextView t = home.caption(large.name);
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        big.view.addView(g, box((w - home.dp(50)) / 2, home.dp(17), home.dp(50), home.dp(50)));
        big.view.addView(t, box(home.dp(6), side - home.dp(29), w - home.dp(12), -2));
        big.button(large.name, has -> { g.setColor(has ? 0xFF1C1C1E : Color.WHITE); t.setTextColor(has ? 0xFF1C1C1E : Color.WHITE); }, large.action);
        View a = pill(upper, x1, 0), b = pill(lower, x1, low), c = pill(upper2, x2, 0), d = pill(lower2, x2, low);
        panel.line(head == null ? new View[]{big.view, a, c} : new View[]{head, big.view, a, c});
        View[] line = Arrays.copyOf(keys, keys.length + 3);
        line[keys.length] = big.view; line[keys.length + 1] = b; line[keys.length + 2] = d;
        panel.line(line);
        panel.afterWiring(() -> {   // tiles of different sizes: say what is above and below what
            big.view.setNextFocusRightId(a.getId());
            big.view.setNextFocusUpId(big.view.getId());
            a.setNextFocusDownId(b.getId()); b.setNextFocusUpId(a.getId());
            c.setNextFocusDownId(d.getId()); d.setNextFocusUpId(c.getId());
            if (head != null) head.setNextFocusDownId(keys[keys.length / 2].getId());
            for (View k : keys) { k.setNextFocusUpId(head.getId()); k.setNextFocusDownId(circles[0].getId()); }
            if (keys.length > 0) circles[0].setNextFocusLeftId(keys[keys.length - 1].getId());
            View[] over = {big.view, b, d};
            for (int i = 0; i < 3; i++) over[i].setNextFocusDownId(circles[Math.min(circles.length - 1, 1 + i * 2)].getId());
            for (int i = 0; i < circles.length && i < ACROSS; i++) circles[i].setNextFocusUpId(over[(int) ((i + 0.5f) * 3 / ACROSS)].getId());
        });
    }

    private View pill(Item i, int x, int top) {
        int w = pillW(), h = pillH();
        Panel.Piece p = panel.piece(x, top, w, h, h / 2f);
        Glyph g = new Glyph(home, i.icon);
        p.view.addView(g, box(home.dp(12), (h - home.dp(24)) / 2, home.dp(24), home.dp(24)));
        LinearLayout words = new LinearLayout(home);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setGravity(Gravity.CENTER_VERTICAL);
        TextView up = home.caption(i.name), low = home.caption(i.value == null ? "" : i.value.get());
        up.setTextColor(Color.WHITE);
        up.setIncludeFontPadding(false);
        low.setIncludeFontPadding(false);
        words.addView(up);
        if (i.value != null) words.addView(low);
        p.view.addView(words, box(home.dp(43), 0, w - home.dp(52), h));
        p.button(i.name, has -> {
            up.setTextColor(has ? 0xFF1C1C1E : Color.WHITE);
            low.setTextColor(has ? 0x991C1C1E : 0x99FFFFFF);
            g.setColor(has ? 0xFF1C1C1E : Color.WHITE);
        }, !i.stays, () -> { i.action.run(); if (i.stays) low.setText(i.value.get()); });
        return p.view;
    }

    /** The name of the circle with focus appears underneath. */
    void addCircles(List<Item> all) {
        int d = circle(), s = home.dp(20);
        circles = new View[all.size()];
        for (int k = 0; k < circles.length; k++) {
            Item i = all.get(k);
            Panel.Piece p = panel.piece(x0 + k % ACROSS * (d + gap()), tilesH() + gap() + k / ACROSS * (d + gap()), d, d, d / 2f);
            Glyph g = new Glyph(home, i.icon);
            p.view.addView(g, box((d - s) / 2, (d - s) / 2, s, s));
            p.button(i.name, has -> {
                g.setColor(has ? 0xFF1C1C1E : Color.WHITE);
                name.setText(has ? i.name : "");
            }, i.action);
            circles[k] = p.view;
        }
        for (int k = 0; k < circles.length; k += ACROSS) panel.line(Arrays.copyOfRange(circles, k, Math.min(circles.length, k + ACROSS)));
    }

    // ---------------------------------------------------------------- player

    /** Keeps the open panel in step with the player. */
    void update(NowPlaying.Track t) {
        if (panel == null) return;
        if (t == null || track == null) {   // started or ended while open: the panel is the wrong shape
            if (t != track) close();
            return;
        }
        track = t;
        title.setText(t.title);
        artist.setText(t.artist != null ? t.artist : home.labelOf(t.pkg));
        cover.setArt(t.art, home.tileOf(t.pkg));
        play.setKind(t.playing ? Glyph.Kind.PAUSE : Glyph.Kind.PLAY);
        bars.setMoving(t.playing);
        showTime();
    }

    private void tick() {
        home.main().removeCallbacks(second);
        if (panel == null || track == null) return;
        showTime();
        home.main().postDelayed(second, 1000);
    }

    private void showTime() {
        long d = track.duration, p = track.positionNow();
        boolean known = d > 0;
        progress.setVisibility(known ? View.VISIBLE : View.INVISIBLE);
        progress.set(known ? p / (float) d : 0);
        elapsed.setText(known ? time(p) : "");
        left.setText(known ? "\u2212" + time(d - p) : "");
    }

    static String time(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    /** Returns the play button, which takes the first focus. */
    private View addPlayer(Panel p) {
        // Laid out as on the Lock Screen: picture and names, times either side of the bar, big plain keys.
        int h = tilesH() + gap() + circle(), side = home.dp(14), time = home.dp(38);   // as tall as the buttons beside it
        FrameLayout in = p.piece(0, 0, width(), h, home.dp(26)).view;
        x0 = width() + gap();

        LinearLayout head = new LinearLayout(home);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(home.dp(6), 0, home.dp(7), 0);
        cover = new Cover(home, home.dp(8));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(home.dp(44), home.dp(44));
        cp.rightMargin = home.dp(10);
        head.addView(cover, cp);
        LinearLayout words = new LinearLayout(home);
        words.setOrientation(LinearLayout.VERTICAL);
        title = home.body("");
        artist = home.caption("");
        artist.setTextColor(0x8CFFFFFF);
        words.addView(title);
        words.addView(artist);
        head.addView(words, new LinearLayout.LayoutParams(0, -2, 1f));
        bars = new Glyph(home, Glyph.Kind.BARS);
        bars.setColor(0x73FFFFFF);
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(home.dp(20), home.dp(20));
        gp.leftMargin = home.dp(8);
        head.addView(bars, gp);
        head.setContentDescription("Open " + home.labelOf(track.pkg));
        p.focusable(head, home.dp(19), on -> {
            title.setTextColor(on ? 0xFF1C1C1E : Color.WHITE);
            artist.setTextColor(on ? 0x991C1C1E : 0x8CFFFFFF);
            bars.setColor(on ? 0xFF1C1C1E : 0x73FFFFFF);
        });
        head.setOnClickListener(v -> { String pkg = track.pkg; p.close(); home.openPackage(pkg); });
        in.addView(head, box(home.dp(7), home.dp(9), width() - 2 * home.dp(7), home.dp(58)));
        this.head = head;

        progress = new Progress(home);
        in.addView(progress, box(side + time, home.dp(86), width() - 2 * (side + time), home.dp(5)));
        elapsed = home.footnote();
        left = home.footnote();
        left.setGravity(Gravity.END);
        in.addView(elapsed, box(side, home.dp(80.5f), time, -2));
        in.addView(left, box(width() - side - time, home.dp(80.5f), time, -2));

        play = new Glyph(home, Glyph.Kind.PAUSE);
        View main = key(p, play, 28, Color.WHITE, "Play or pause", () -> {
            if (track.playing) track.controller.getTransportControls().pause();
            else track.controller.getTransportControls().play();
        });
        View back = key(p, new Glyph(home, Glyph.Kind.PREVIOUS), 27, Color.WHITE, "Previous", () -> track.controller.getTransportControls().skipToPrevious());
        View next = key(p, new Glyph(home, Glyph.Kind.NEXT), 27, Color.WHITE, "Next", () -> track.controller.getTransportControls().skipToNext());
        View open = key(p, new Glyph(home, Glyph.Kind.OPEN), 18, 0x8CFFFFFF, "Open app", () -> { String pkg = track.pkg; p.close(); home.openPackage(pkg); });
        View out = key(p, new Glyph(home, Glyph.Kind.OUTPUT), 18, 0x8CFFFFFF, "Sound output", () -> { p.close(); home.soundSettings(); });
        int k = home.dp(42), top = h - k - home.dp(9), mid = (width() - k) / 2, step = home.dp(46);
        in.addView(main, box(mid, top, k, k));
        in.addView(open, box(home.dp(5), top, k, k));
        in.addView(out, box(width() - k - home.dp(5), top, k, k));
        // Films have nothing to skip to: don't offer what the app says it can't do.
        if (track.can(PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS)) {
            in.addView(back, box(mid - step, top, k, k));
            in.addView(next, box(mid + step, top, k, k));
            keys = new View[]{open, back, main, next, out};
        } else {
            keys = new View[]{open, main, out};
        }
        return main;
    }

    private static FrameLayout.LayoutParams box(int x, int y, int w, int h) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h);
        p.leftMargin = x;
        p.topMargin = y;
        return p;
    }

    private View key(Panel p, Glyph g, int size, int color, String name, Runnable action) {
        FrameLayout k = new FrameLayout(home);
        int s = home.dp(size);
        g.setColor(color);
        k.addView(g, new FrameLayout.LayoutParams(s, s, Gravity.CENTER));
        k.setContentDescription(name);
        p.focusable(k, home.dp(21), on -> g.setColor(on ? 0xFF1C1C1E : color));
        k.setOnClickListener(v -> action.run());
        return k;
    }

    /** Artwork, cropped to fill a square with rounded corners; without any, the app's whole icon. */
    static final class Cover extends View {
        private final float radius;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private Bitmap art;
        private boolean icon;

        Cover(Context c, float radius) { super(c); this.radius = radius; }

        void setArt(Bitmap b, Bitmap appIcon) {
            icon = b == null;
            if (icon) b = appIcon;
            if (b != art) { art = b; fit(); invalidate(); }
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { fit(); }

        private void fit() {
            if (art == null || getWidth() == 0) { paint.setShader(null); paint.setColor(0x33FFFFFF); return; }
            paint.setColor(Color.BLACK);
            BitmapShader s = new BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            float k = Math.max(getWidth() / (float) art.getWidth(), getHeight() / (float) art.getHeight());
            Matrix m = new Matrix();
            m.setScale(k, k);
            m.postTranslate((getWidth() - art.getWidth() * k) / 2, (getHeight() - art.getHeight() * k) / 2);
            s.setLocalMatrix(m);
            paint.setShader(s);
        }

        @Override
        protected void onDraw(Canvas c) {
            if (icon && art != null) {
                float k = Math.min(getWidth() / (float) art.getWidth(), getHeight() / (float) art.getHeight()), w = art.getWidth() * k, h = art.getHeight() * k;
                float x = (getWidth() - w) / 2, y = (getHeight() - h) / 2;
                paint.setShader(null);
                c.drawBitmap(art, null, new android.graphics.RectF(x, y, x + w, y + h), paint);
            } else {
                c.drawRoundRect(0, 0, getWidth(), getHeight(), radius, radius, paint);
            }
        }
    }

    static final class Progress extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float at;

        Progress(Context c) { super(c); }

        void set(float v) { v = Math.max(0f, Math.min(1f, v)); if (v != at) { at = v; invalidate(); } }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            paint.setColor(0x33FFFFFF);
            c.drawRoundRect(0, 0, w, h, h / 2, h / 2, paint);
            paint.setColor(0xB3FFFFFF);
            c.drawRoundRect(0, 0, Math.max(h, w * at), h, h / 2, h / 2, paint);
        }
    }
}
