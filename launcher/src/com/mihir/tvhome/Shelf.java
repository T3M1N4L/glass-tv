package com.mihir.tvhome;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Environment;
import android.os.StatFs;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Up from the dock: a row of glass widgets, and above it whatever was left half-watched. It fades in
 * when focus reaches it and away again when focus leaves, so the home screen itself stays clear.
 */
final class Shelf {
    private static final PathInterpolator EASE = new PathInterpolator(0.25f, 0.8f, 0.2f, 1f);
    private static final int COLUMNS = Choices.MOST;

    private final MainActivity home;
    final Choices choices;
    final FrameLayout view;
    private final int w, h, gap, left, top, watchH, watchTop;
    private final List<Widget> widgets = new ArrayList<>();
    private final List<View> watch = new ArrayList<>();
    private List<WatchNext> watching = new ArrayList<>();
    private final List<Runnable> bare = new ArrayList<>();   // asks again for pictures that didn't come
    private final Set<String> sources = new LinkedHashSet<>();   // apps with something half-watched, shown or not
    private final Map<Choices.Kind, Feeds.Card> known = new EnumMap<>(Choices.Kind.class);   // last seen, for when the row is rearranged
    private boolean shown, focusable;

    Shelf(MainActivity home, int left, int bottom, int width) {
        this.home = home;
        this.left = left;
        choices = new Choices(home.getPreferences(Context.MODE_PRIVATE));
        gap = home.dp(12);
        w = (width - (COLUMNS - 1) * gap) / COLUMNS;
        h = home.dp(120);
        top = bottom - h;
        watchH = Math.round(w * 9 / 16f);
        watchTop = top - gap - watchH;
        view = new FrameLayout(home);
        view.setClipChildren(false);
        view.setAlpha(0f);
        build();
    }

    private void build() {
        for (Choices.Kind k : choices.widgets()) widgets.add(new Widget(widgets.size(), k));
        allowFocus(focusable);
    }

    /** After the choices change: puts the row together again. */
    void rebuild() {
        List<Choices.Kind> now = new ArrayList<>();
        Choices.Kind on = null;
        for (Widget x : widgets) { now.add(x.kind); if (x.glass.isFocused()) on = x.kind; }
        if (!now.equals(choices.widgets())) {
            for (Widget x : widgets) view.removeView(x.glass);
            widgets.clear();
            build();
            home.rewire();
            if (on != null) focus(on);
        }
        refresh();
    }

    /** Puts focus on this widget, or on the first if it's gone. */
    void focus(Choices.Kind k) {
        for (Widget x : widgets) if (x.kind == k) { x.glass.requestFocus(); return; }
        widgets.get(0).glass.requestFocus();
    }

    // ---------------------------------------------------------------- focus

    /** What Up from dock column k of n lands on. */
    View from(int k, int n) { return widgets.get(Math.min(widgets.size() - 1, (int) ((k + 0.5f) * COLUMNS / n))).glass; }

    void allowFocus() { allowFocus(true); }

    private void allowFocus(boolean on) {
        focusable = on;
        for (Widget x : widgets) { x.glass.setFocusable(on); x.glass.setFocusableInTouchMode(on); }
    }

    /** @param up where Up from the top line goes, @param down what is below column k of 5 */
    void wire(int up, int[] down) {
        for (int i = 0; i < widgets.size(); i++) {
            View v = widgets.get(i).glass;
            v.setNextFocusLeftId(widgets.get(Math.max(0, i - 1)).glass.getId());
            v.setNextFocusRightId(widgets.get(Math.min(widgets.size() - 1, i + 1)).glass.getId());
            v.setNextFocusDownId(down[i]);
            v.setNextFocusUpId(watch.isEmpty() ? up : watch.get(Math.min(watch.size() - 1, i)).getId());
        }
        for (int i = 0; i < watch.size(); i++) {
            View v = watch.get(i);
            v.setNextFocusLeftId(watch.get(Math.max(0, i - 1)).getId());
            v.setNextFocusRightId(watch.get(Math.min(watch.size() - 1, i + 1)).getId());
            v.setNextFocusUpId(up);
            v.setNextFocusDownId(widgets.get(Math.min(widgets.size() - 1, i)).glass.getId());
        }
    }

    boolean hasFocus() { return view.hasFocus(); }

    void show(boolean on) {
        if (on == shown) return;
        shown = on;
        if (on) refresh();
        view.setTranslationY(on ? home.dp(16) : 0);
        view.animate().alpha(on ? 1f : 0f).translationY(on ? 0 : home.dp(10)).setInterpolator(EASE).setDuration(on ? 260 : 160).start();
    }

    private void focused(View v, boolean has, float grow) {
        float s = has ? grow : 1f;
        v.setTranslationZ(has ? 1 : 0);
        v.animate().scaleX(s).scaleY(s).setInterpolator(EASE).setDuration(200).start();
        if (has) show(true);
    }

    // ---------------------------------------------------------------- content

    void refresh() {
        for (Widget x : widgets) switch (x.kind) {
            case WEATHER: Feeds.weather(home, choices.units(), x::set); break;
            case NEWS: Feeds.news(home, x::set); break;
            case SPORTS: Feeds.sports(home, choices.leagues(), x::set); break;
            case FILMS: Feeds.films(home, x::set); break;
            case CALENDAR: x.set(today()); break;
            case MEMORY:
                ActivityManager.MemoryInfo m = memory(home);
                x.set(used(m.totalMem - m.availMem, m.totalMem));
                break;
            case STORAGE:
                StatFs s = new StatFs(Environment.getDataDirectory().getPath());
                x.set(used(s.getTotalBytes() - s.getAvailableBytes(), s.getTotalBytes()));
                break;
        }
        loadWatching();
    }

    private static Feeds.Card used(long part, long all) {
        Feeds.Card c = new Feeds.Card();
        c.big = (all <= 0 ? 0 : 100 * part / all) + "%";
        c.small = String.format(Locale.getDefault(), "%.1f of %.1f GB used", part / 1e9, all / 1e9);
        return c;
    }

    private static Feeds.Card today() {
        Feeds.Card c = new Feeds.Card();
        Locale l = Locale.getDefault();
        Date now = new Date();
        c.big = new SimpleDateFormat(DateFormat.getBestDateTimePattern(l, "MMMd"), l).format(now);
        c.small = new SimpleDateFormat("EEEE", l).format(now);
        return c;
    }

    static ActivityManager.MemoryInfo memory(Context c) {
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        ((ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(m);
        return m;
    }

    static int percent(ActivityManager.MemoryInfo m) {
        return m.totalMem <= 0 ? 0 : (int) (100 * (m.totalMem - m.availMem) / m.totalMem);
    }

    private void loadWatching() {
        Set<String> mine = home.openlyShown();
        home.background(() -> {
            List<WatchNext> all = WatchNext.load(home, mine, 60);
            home.onMain(() -> {
                sources.clear();
                for (WatchNext x : all) sources.add(x.pkg);
                Set<String> not = choices.unwatched();
                List<WatchNext> now = new ArrayList<>();
                if (choices.watching()) for (WatchNext x : all) if (!not.contains(x.pkg) && now.size() < COLUMNS) now.add(x);
                showWatching(now);
            });
        });
    }

    /** Apps that have something to continue, whether or not it's shown. */
    Set<String> sources() { return new LinkedHashSet<>(sources); }

    void showWatching(List<WatchNext> now) {
        Set<String> a = new HashSet<>(), b = new HashSet<>();
        for (WatchNext x : watching) a.add(x.pkg + x.title + x.progress);
        for (WatchNext x : now) b.add(x.pkg + x.title + x.progress);
        if (a.equals(b)) {   // the same films: only try again for missing pictures
            List<Runnable> again = new ArrayList<>(bare);
            bare.clear();
            for (Runnable r : again) r.run();
            return;
        }
        boolean had = false;
        for (View v : watch) { had |= v.isFocused(); view.removeView(v); }
        watch.clear();
        bare.clear();
        watching = now;
        for (int i = 0; i < now.size(); i++) addWatch(i, now.get(i));
        home.rewire();
        if (had) widgets.get(0).glass.requestFocus();
    }

    /** A still from the film with its name along the bottom, and how far in you were. */
    private void addWatch(int i, WatchNext n) {
        FrameLayout f = new FrameLayout(home);
        f.setId(View.generateViewId());
        f.setClipChildren(false);
        f.setFocusable(true);
        f.setFocusableInTouchMode(true);
        f.setDefaultFocusHighlightEnabled(false);
        f.setContentDescription("Continue " + n.title);
        ControlCenter.Cover still = new ControlCenter.Cover(home, home.dp(16));
        // Until there's a picture: the app's icon, small, on black.
        android.graphics.drawable.GradientDrawable bed = new android.graphics.drawable.GradientDrawable();
        bed.setCornerRadius(home.dp(16));
        bed.setColor(0xF0101012);
        f.setBackground(bed);
        ControlCenter.Cover icon = new ControlCenter.Cover(home, 0);
        icon.setArt(null, home.tileOf(n.pkg));
        f.addView(icon, new FrameLayout.LayoutParams(w * 45 / 100, w * 27 / 100, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        ((FrameLayout.LayoutParams) icon.getLayoutParams()).topMargin = home.dp(10);
        f.addView(still, new FrameLayout.LayoutParams(-1, -1));
        still.setVisibility(View.INVISIBLE);
        findPicture(f, n, b -> { still.setArt(b, null); still.setVisibility(View.VISIBLE); icon.setVisibility(View.GONE); });
        View shade = new View(home);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0, 0xD9000000});
        float r = home.dp(16);
        g.setCornerRadii(new float[]{0, 0, 0, 0, r, r, r, r});
        shade.setBackground(g);
        f.addView(shade, new FrameLayout.LayoutParams(-1, watchH / 2, Gravity.BOTTOM));
        TextView t = home.caption(n.detail == null ? n.title : n.title + "  ·  " + n.detail);
        t.setTextColor(Color.WHITE);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        tp.setMargins(home.dp(12), 0, home.dp(12), home.dp(n.progress >= 0 ? 16 : 10));
        f.addView(t, tp);
        if (n.progress >= 0) {
            ControlCenter.Progress p = new ControlCenter.Progress(home);
            p.set(n.progress);
            FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(-1, home.dp(3), Gravity.BOTTOM);
            pp.setMargins(home.dp(12), 0, home.dp(12), home.dp(9));
            f.addView(p, pp);
        }
        f.setOnFocusChangeListener((v, has) -> focused(v, has, 1.1f));
        f.setOnClickListener(v -> home.unlocked(n.pkg, () -> { Intent go = n.open(); if (go == null || !home.tryStart(go, v)) home.openPackage(n.pkg); }));
        f.setOnLongClickListener(v -> { home.showWatchOptions(n.pkg, () -> f.performClick()); return true; });
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, watchH);
        p.leftMargin = left + i * (w + gap);
        p.topMargin = watchTop;
        view.addView(f, p);
        watch.add(f);
    }

    /** The app's own picture; failing that, if it's allowed, one found by the film's name. */
    private void findPicture(View f, WatchNext n, Net.Picture show) {
        Net.picture(home, n.poster, w, b -> {
            if (b != null) { show.got(b); return; }
            Runnable later = () -> findPicture(f, n, show);
            if (!choices.findArt()) { if (watch.contains(f)) bare.add(later); return; }
            Feeds.still(home, n.title, n.year, url -> Net.picture(home, url, w, x -> {
                if (x != null) show.got(x); else if (watch.contains(f)) bare.add(later);
            }));
        });
    }

    // ---------------------------------------------------------------- widgets

    private final class Widget {
        final Backdrop.Glass glass;
        final Choices.Kind kind;
        private final TextView head, big, small;
        private final Glyph icon;
        private Feeds.Card card;

        Widget(int i, Choices.Kind kind) {
            this.kind = kind;
            String name = kind.title;
            int x = left + i * (w + gap);
            glass = new Backdrop.Glass(home, home.backdrop(), home.dp(24), home.pane(w, h, home.dp(24), x, top), null);
            glass.setId(View.generateViewId());
            glass.setContentDescription(name);
            glass.setFocusable(false);   // until the apps are up
            LinearLayout in = new LinearLayout(home);
            in.setOrientation(LinearLayout.VERTICAL);
            in.setPadding(home.dp(14), home.dp(12), home.dp(12), home.dp(10));
            LinearLayout line = new LinearLayout(home);
            line.setGravity(Gravity.CENTER_VERTICAL);
            icon = new Glyph(home, kind.icon);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(home.dp(16), home.dp(16));
            ip.rightMargin = home.dp(7);
            line.addView(icon, ip);
            head = home.caption(name);
            line.addView(head);
            in.addView(line);
            big = home.headline();
            small = home.caption("");
            small.setSingleLine(false);
            small.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
            bp.topMargin = home.dp(8);
            in.addView(big, bp);
            in.addView(small, new LinearLayout.LayoutParams(-1, -2));
            glass.addView(in, new FrameLayout.LayoutParams(-1, -1));
            paint(false);
            glass.setOnFocusChangeListener((v, has) -> { glass.setLit(has); paint(has); focused(v, has, 1.07f); });
            glass.setOnClickListener(v -> {
                if (kind == Choices.Kind.STORAGE) home.storageSettings();
                else if (card != null && !card.lines.isEmpty()) home.showList(name, card.lines);
                else refresh();
            });
            glass.setOnLongClickListener(v -> { home.showWidgetOptions(kind); return true; });
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h);
            p.leftMargin = x;
            p.topMargin = top;
            view.addView(glass, p);
            set(known.get(kind));
        }

        private void paint(boolean lit) {
            head.setTextColor(lit ? 0x991C1C1E : 0x99FFFFFF);
            icon.setColor(lit ? 0x991C1C1E : 0x99FFFFFF);
            big.setTextColor(lit ? 0xFF1C1C1E : Color.WHITE);
            small.setTextColor(lit ? 0xCC1C1C1E : 0xD9FFFFFF);
        }

        void set(Feeds.Card c) {
            if (c == null && card != null) return;   // keep what's there if a refresh fails
            card = c;
            if (c != null) known.put(kind, c);
            String b = c == null ? null : c.big;
            big.setVisibility(b == null ? View.GONE : View.VISIBLE);
            big.setText(b);
            Type.set(big, b != null && b.length() > 8 ? 33 : 41, Type.BOLD);   // scores are longer than temperatures
            small.setMaxLines(b == null ? 4 : 2);
            small.setPadding(0, b == null ? home.dp(5) : 0, 0, 0);
            small.setText(c == null ? "Nothing yet" : c.small);
        }
    }
}
