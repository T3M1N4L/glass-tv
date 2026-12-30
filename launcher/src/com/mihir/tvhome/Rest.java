package com.mihir.tvhome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** What the TV shows when left alone, after the iPhone's Lock Screen: a tall glass clock and the player. */
final class Rest {
    private static final int TALL = 150, TOP = 80;   // the numerals

    private final Host home;
    final FrameLayout view;
    private final TextView date, title, artist, elapsed, left;
    private final Digits clock;
    private final LinearLayout line;   // what's playing
    private final View shade;
    private final ControlCenter.Cover cover;
    private final ControlCenter.Progress progress;
    private NowPlaying.Track track;

    Rest(Host home) {
        this.home = home;
        view = new FrameLayout(home.context());
        view.setAlpha(0f);
        date = home.body("");
        Type.set(date, 35, Type.MEDIUM);
        date.setTextColor(0x73FFFFFF);
        date.setGravity(Gravity.CENTER);
        view.addView(date, box(0, home.dp(46), home.screenW(), home.dp(26)));
        clock = new Digits(home);
        view.addView(clock, box(0, home.dp(TOP), home.screenW(), home.dp(TALL)));

        // One quiet line along the bottom, straight on the wallpaper: cover, names, and the bar taking the rest.
        view.setClipChildren(false);
        shade = new View(home.context());   // so white reads on any wallpaper; wider than the screen, as all of this drifts
        GradientDrawable dark = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0, 0x59000000, 0xB3000000});
        dark.setDither(true);
        shade.setBackground(dark);
        int spill = home.dp(20), high = home.dp(150);
        view.addView(shade, box(-spill, home.screenH() - high, home.screenW() + 2 * spill, high + spill));
        line = new LinearLayout(home.context());
        line.setGravity(Gravity.CENTER_VERTICAL);
        int side = home.dp(48), tall = home.dp(44);
        view.addView(line, box(side, home.screenH() - tall - home.dp(34), home.screenW() - 2 * side, tall));
        cover = new ControlCenter.Cover(home.context(), home.dp(8));
        line.addView(cover, new LinearLayout.LayoutParams(tall, tall));
        LinearLayout names = new LinearLayout(home.context());
        names.setOrientation(LinearLayout.VERTICAL);
        title = home.body("");
        artist = home.footnote();
        for (TextView t : new TextView[]{title, artist}) { t.setMaxWidth(home.dp(250)); names.addView(t); }
        line.addView(names, gap(-2, -2, 12, 0));
        elapsed = home.footnote();
        left = home.footnote();
        progress = new ControlCenter.Progress(home.context());
        line.addView(elapsed, gap(-2, -2, 26, 0));
        line.addView(progress, gap(0, home.dp(3), 10, 1));
        line.addView(left, gap(-2, -2, 10, 0));
        setTrack(null);
    }

    void setTrack(NowPlaying.Track t) {
        track = t;
        line.setVisibility(t == null ? View.GONE : View.VISIBLE);
        shade.setVisibility(line.getVisibility());
        if (t == null) return;
        title.setText(t.title);
        artist.setText(t.artist != null ? t.artist : home.labelOf(t.pkg));
        cover.setArt(t.art, home.tileOf(t.pkg));
        tick();
    }

    void tick() {
        if (track == null) return;
        boolean known = track.duration > 0;
        long p = track.positionNow();
        for (View v : new View[]{progress, elapsed, left}) v.setVisibility(known ? View.VISIBLE : View.GONE);
        if (!known) return;
        progress.set(p / (float) track.duration);
        elapsed.setText(ControlCenter.time(p));
        left.setText("−" + ControlCenter.time(track.duration - p));
    }

    void showTime() {
        String t = android.text.format.DateFormat.getTimeFormat(home.context()).format(new Date());
        int cut = t.indexOf(' ');   // the digits alone, like the Lock Screen
        clock.set(cut > 0 ? t.substring(0, cut) : t, home.scene(), Math.round(view.getTranslationX()), Math.round(view.getTranslationY()));
        date.setText(new SimpleDateFormat("EEE MMM d", Locale.getDefault()).format(new Date()));
    }

    /** Nudges everything a little, so no pixel holds the same edge for hours. */
    void drift() {
        view.setTranslationX((float) (Math.random() - 0.5) * home.dp(28));
        view.setTranslationY((float) (Math.random() - 0.5) * home.dp(16));
        showTime();
    }

    void show(boolean on) {
        if (on) drift();
        view.animate().alpha(on ? 1f : 0f).setStartDelay(on ? 900 : 0).setDuration(on ? 1500 : 200)
                .withEndAction(on ? null : this::clear).start();
    }

    /** Lets go of the wallpaper, which would otherwise be kept long after it has changed. */
    void clear() { clock.clear(); }

    private LinearLayout.LayoutParams gap(int w, int h, int before, int share) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, share);
        p.leftMargin = home.dp(before);
        return p;
    }

    private static FrameLayout.LayoutParams box(int x, int y, int w, int h) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h);
        p.leftMargin = x;
        p.topMargin = y;
        return p;
    }

    // ---------------------------------------------------------------- glass digits

    /**
     * Tall numerals of liquid glass, in San Francisco at a narrow width so nothing is stretched. The
     * wallpaper bends through them as it does through the dock.
     */
    static final class Digits extends View {
        private final Host home;
        private final Paint paint = new Paint();
        private String text = "";
        private static final float STROKE = 0.107f;   // how thick the numerals' lines are, by their height
        private Scene scene;
        private Bitmap made;
        private int jobs, atX, atY, left, top;

        Digits(Host home) { super(home.context()); this.home = home; }

        void clear() { jobs++; text = ""; scene = null; made = null; invalidate(); }

        /** @param dx,dy how far the clock has drifted, so the glass bends what is really behind it */
        void set(String t, Scene s, int dx, int dy) {
            if (s == null || t.equals(text) && s == scene && dx == atX && dy == atY) return;
            text = t; scene = s; atX = dx; atY = dy;
            int job = ++jobs;
            home.background(() -> {
                Path shape = shape(t);
                RectF size = new RectF();
                shape.computeBounds(size, true);
                int x = (int) size.left - 2, y = (int) size.top - 2, w = (int) size.width() + 5, h = (int) size.height() + 5;
                shape.offset(-x, -y);
                Bitmap drawn = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                new Canvas(drawn).drawPath(shape, new Paint(Paint.ANTI_ALIAS_FLAG));
                Optics digits = Optics.shape(drawn, STROKE * home.dp(TALL), home.dp(1));
                drawn.recycle();
                Bitmap b = s.smoked(digits, x + dx, y + home.dp(TOP) + dy);
                digits.free();
                home.onMain(() -> { if (job == jobs) { made = b; left = x; top = y; invalidate(); } });
            });
        }

        @Override protected void onDraw(Canvas c) { if (made != null) c.drawBitmap(made, left, top, paint); }

        private Path shape(String t) {
            Paint pen = new Paint();
            pen.setTypeface(Type.face(home.context(), 96, 400, 42));
            pen.setTextSize(1000);
            pen.setLetterSpacing(0.02f);
            Path all = new Path();
            RectF size = new RectF();
            pen.getTextPath("0", 0, 1, 0, 0, all);   // round, so it reaches highest and lowest
            all.computeBounds(size, true);
            float k = (home.dp(TALL) - 4) / size.height(), down = 2 - size.top * k;
            pen.getTextPath(t, 0, t.length(), 0, 0, all);
            all.computeBounds(size, true);
            Matrix fit = new Matrix();
            fit.setScale(k, k);
            fit.postTranslate((home.screenW() - size.width() * k) / 2 - size.left * k, down);
            all.transform(fit);
            return all;
        }
    }
}
