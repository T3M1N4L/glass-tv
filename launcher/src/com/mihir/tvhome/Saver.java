package com.mihir.tvhome;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.service.dreams.DreamService;
import android.util.DisplayMetrics;
import android.util.Log;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The resting screen as the TV's screen saver, so it appears over any app that's been left alone. */
public final class Saver extends DreamService implements Host {
    private static final long CHANGE_MS = 45_000;   // how often the clock shifts and the wallpaper is checked

    private final Handler handler = new Handler(Looper.getMainLooper());
    private ExecutorService worker;
    private Backdrop backdrop;
    private Rest rest;
    private NowPlaying.Watcher playing;
    private String[] walls;
    private String shown;
    private int w, h;
    private boolean on;

    private final Runnable change = this::changeWallpaper, second = new Runnable() {
        @Override public void run() { rest.tick(); rest.showTime(); handler.postDelayed(this, 1000); }
    };

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        setInteractive(false);
        setFullscreen(true);
        DisplayMetrics m = getResources().getDisplayMetrics();
        w = m.widthPixels; h = m.heightPixels;
        worker = Executors.newSingleThreadExecutor();
        walls = Walls.list(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        backdrop = new Backdrop(this);
        root.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
        rest = new Rest(this);
        root.addView(rest.view, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        playing = new NowPlaying.Watcher(this, rest::setTrack);
    }

    @Override
    public void onDreamingStarted() {
        super.onDreamingStarted();
        on = true;
        playing.start();
        rest.show(true);
        changeWallpaper();
        handler.post(second);
    }

    @Override
    public void onDreamingStopped() {
        on = false;
        playing.stop();
        handler.removeCallbacks(change);
        handler.removeCallbacks(second);
        super.onDreamingStopped();
    }

    @Override
    public void onDetachedFromWindow() {
        on = false;
        handler.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        rest.clear();   // the system may keep this object a while after the dream
        backdrop.swap(null);
        super.onDetachedFromWindow();
    }

    private void changeWallpaper() {
        handler.postDelayed(change, CHANGE_MS);
        if (walls.length == 0) return;
        String name = Walls.now(this, walls);
        if (name.equals(shown)) { rest.drift(); return; }
        shown = name;
        background(() -> {
            try {
                Scene s = new Scene(Walls.open(this, name), w, h);
                onMain(() -> { backdrop.show(s); rest.drift(); });
            } catch (IOException e) {
                Log.w("tvhome", "Wallpaper not shown", e);
            }
        });
    }

    // ---------------------------------------------------------------- Host

    @Override public Context context() { return this; }
    @Override public Backdrop backdrop() { return backdrop; }
    @Override public Scene scene() { return backdrop.scene(); }
    @Override public int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    @Override public int screenW() { return w; }
    @Override public int screenH() { return h; }
    @Override public Bitmap tileOf(String pkg) { return null; }
    @Override public void background(Runnable r) { if (!worker.isShutdown()) worker.execute(r); }
    @Override public void onMain(Runnable r) { handler.post(() -> { if (on) r.run(); }); }

    @Override
    public String labelOf(String pkg) {
        try { return String.valueOf(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0))); }
        catch (PackageManager.NameNotFoundException e) { return ""; }
    }

    @Override
    public Backdrop.Glass.Picture pane(int pw, int ph, float r, int x, int y) {
        Optics lens = Optics.panel(pw, ph, r, getResources().getDisplayMetrics().density);
        Map<Scene, Bitmap> made = new WeakHashMap<>();
        return s -> {
            Bitmap b = made.get(s);
            if (b == null) made.put(s, b = s.panel(lens, x, y));
            return b;
        };
    }

    @Override public TextView body(String s) { return text(29, Color.WHITE, s); }

    @Override
    public TextView footnote() {
        TextView t = text(23, 0x99FFFFFF, "");
        t.setFontFeatureSettings("tnum");
        return t;
    }

    private TextView text(float pt, int color, String s) {
        TextView t = Panel.oneLine(new TextView(this));
        Type.set(t, pt, Type.MEDIUM);
        t.setTextColor(color);
        t.setText(s);
        return t;
    }
}
