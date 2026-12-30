package com.mihir.tvhome;

import android.animation.ValueAnimator;
import com.mihir.tvhome.ControlCenter.Item;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ChangedPackages;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.media.AudioManager;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import io.nayuki.qrcodegen.QrCode;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Apple TV style home screen: a wallpaper, the focused app's name, a clock and profile chip top-right,
 * and a liquid glass dock of app tiles near the bottom with the next row peeking in underneath.
 * Moving down slides the dock to the top and opens every other app as a grid.
 *
 * The clock opens {@link ControlCenter}. Whatever another app is playing shows beside it, by way of
 * {@link NowPlaying}. Holding OK on an app offers to move it.
 *
 * Plain framework views only (no AndroidX). {@link Scene} holds
 * a wallpaper and its glass, {@link Lens} works out the glass, {@link Backdrop} shows them; tiles
 * are {@link TileView} and icon treatment is {@link TileArt}. The type is Inter Display, sized and
 * spaced to match San Francisco at the text sizes tvOS uses.
 */
public class MainActivity extends Activity implements Host {

    private static final int CLOCK = 0xB0FFFFFF;
    private static final PathInterpolator EASE = new PathInterpolator(0.25f, 0.8f, 0.2f, 1f);

    static final class App {
        String pkg, label, category;
        ComponentName component;
        ResolveInfo info;
        Bitmap tile;
    }

    // From res/values/config.xml.
    private String[] order;
    private final Set<String> hidden = new HashSet<>();
    private String liveTvPkg, inputPickerPkg;
    private int cols;

    // Geometry in pixels, worked out from the screen size in measureLayout().
    private int screenW, screenH, margin, tileW, tileH, gapX, pitchY, firstRowY, openShift, spread, padX, padY, edge, chipW, chipH, chipY;
    private float radius, dockRadius;

    private Backdrop backdrop;
    private FrameLayout content;       // dock and rows; slides up as one piece
    private Backdrop.Glass dock, chip;
    private TextView title, tileLabel, clock;
    private String titleText = "";
    private Bitmap tileShadow, tileSheen;
    private final List<TileView> tiles = new ArrayList<>();
    private String focusedPkg;         // null while the chip has focus or before the first focus
    private int dockColumn;            // where Down from the chip returns to
    private float shift;               // how far content has slid up
    private ValueAnimator shiftAnim;
    private ControlCenter controls;
    private Panel options;             // an app's own menu
    private NowPlaying.Watcher playing;
    private Backdrop.Glass pill;       // Now Playing, beside the clock
    private ControlCenter.Cover pillArt;
    private Glyph pillBars;
    private TextView pillText, subtitle;
    private boolean moving, putDown;   // rearranging apps; OK is held to finish
    private ValueAnimator jiggle;
    private Shelf shelf;               // widgets, up from the dock
    private Rest ambient;              // what shows when left alone
    private Web web;                   // the phone remote
    private boolean resting, waking;   // nothing but wallpaper on screen; the key that ended that is down

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, Bitmap> art = new HashMap<>();   // tiles by app; worker thread only
    private int appsRequest, packageSeq;
    private volatile int wallpaperJob;
    private boolean entered, stopped, inFront;
    private static MainActivity current;   // main thread only
    private String[] wallpapers = {};
    private String shownWallpaper = "";

    private final BroadcastReceiver tick = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { updateClock(); }
    };
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            // Behind another app there's no hurry: onResume looks for changes. An update first removes the old version.
            boolean halfway = Intent.ACTION_PACKAGE_REMOVED.equals(i.getAction()) && i.getBooleanExtra(Intent.EXTRA_REPLACING, false);
            if (inFront && !halfway) loadApps();
        }
    };

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        order = getResources().getStringArray(R.array.dock_apps);
        hidden.addAll(Arrays.asList(getResources().getStringArray(R.array.hidden_apps)));
        hidden.add(getPackageName());
        liveTvPkg = getString(R.string.live_tv_package);
        inputPickerPkg = getString(R.string.input_picker_package);
        cols = Math.max(1, getResources().getInteger(R.integer.columns));

        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        web = new Web(this);
        listWallpapers();
        controls = new ControlCenter(this);
        playing = new NowPlaying.Watcher(this, this::showTrack);
        measureLayout();
        setContentView(buildUi());
        getWindow().setBackgroundDrawable(null);   // the backdrop covers it; don't paint it twice
        loadApps();
        paintWallpaper();
        // Opened by anything but the Home button, Android makes a second copy of this screen. Keep the newest.
        if (current != null) { current.web.stop(false); current.finishAndRemoveTask(); }
        current = this;
        if (Web.wanted(this)) web.start();

        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addDataScheme("package");
        registerReceiver(packages, pf);
    }

    @Override
    protected void onResume() {
        super.onResume();
        stopped = false;
        inFront = true;
        playing.start();
        restLater();
        IntentFilter tf = new IntentFilter(Intent.ACTION_TIME_TICK);
        tf.addAction(Intent.ACTION_TIME_CHANGED);
        tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(tick, tf);
        updateClock();
        if (getCurrentFocus() == null) focusTile(indexOf(focusedPkg));
        // Catch installs/removals that happened while another app was in front.
        if (getPackageManager().getChangedPackages(packageSeq) != null) loadApps();
    }

    @Override
    protected void onPause() {
        super.onPause();
        unregisterReceiver(tick);
        inFront = false;
        handler.removeCallbacks(rest);
        wake();
        closePanels();
        Panel.endAll();
        if (moving) stopMoving();
    }

    @Override
    protected void onStop() {
        super.onStop();
        stopped = true;
        playing.stop();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(packages);
        web.stop(false);
        handler.removeCallbacks(turn);
        if (current == this) current = null;
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // Home pressed while already home goes to the first app. Coming back from an app, stay on it.
        closePanels();
        if (moving) stopMoving();
        if (resting) { wake(); return; }
        if (!stopped) focusTile(0);
    }

    @Override
    public void onBackPressed() {
        // Home has nowhere to go back to; Back from the grid or the chip returns to the dock.
        if (chip.isFocused() || pill.isFocused() || shelf.hasFocus() || indexOf(focusedPkg) >= cols) focusTile(dockColumn);
    }

    // ---------------------------------------------------------------- layout

    private void measureLayout() {
        screenW = getResources().getDisplayMetrics().widthPixels;
        screenH = getResources().getDisplayMetrics().heightPixels;
        margin = dp(44);
        gapX = dp(24);
        tileW = (screenW - 2 * margin - (cols - 1) * gapX) / cols;
        tileH = Math.round(tileW * 0.6f);
        radius = tileW * 0.105f;
        // Measured from Apple's pictures of the tvOS 27 Home Screen: the dock, with the next row's top
        // 13dp showing below it, and the clock in line with the dock's right end.
        pitchY = tileH + dp(39.5f);
        firstRowY = screenH - dp(13) - pitchY;
        openShift = firstRowY - dp(49.5f);
        spread = dp(15.5f);   // how much further apart the rows sit once the grid is open
        padX = dp(24.5f);
        padY = dp(20);
        dockRadius = dp(28);
        edge = dp(26);
        chipH = dp(30);
        chipY = dp(25);
    }

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);

        backdrop = new Backdrop(this);
        root.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));

        content = new FrameLayout(this);
        content.setClipChildren(false);
        content.forceHasOverlappingRendering(false);
        root.addView(content, new FrameLayout.LayoutParams(-1, screenH));

        // tvOS Title 2: 57pt Medium, set a little tight as Apple sets its own headlines.
        title = text(57, Type.MEDIUM, Color.WHITE);
        title.setLetterSpacing(-0.012f);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setIncludeFontPadding(false);
        title.setShadowLayer(dp(10), 0, dp(1), 0x73000000);   // names can cross a bright part of the wallpaper
        content.addView(title, at(margin - dp(1), dp(33), screenW / 2, -2));

        // What the focused app is playing, under its name.
        subtitle = Panel.oneLine(text(29, Type.MEDIUM, 0xB0FFFFFF));
        subtitle.setShadowLayer(dp(8), 0, dp(1), 0x73000000);
        content.addView(subtitle, at(margin, dp(68), screenW / 2, -2));

        dock = new Backdrop.Glass(this, backdrop, dockRadius, null, s -> s.dock);
        dock.setVisibility(View.INVISIBLE);
        content.addView(dock, at(margin - padX, firstRowY - padY, dockW(), tileH + 2 * padY));

        // Callout: 31pt Medium.
        tileLabel = text(31, Type.MEDIUM, Color.WHITE);
        tileLabel.setSingleLine(true);
        tileLabel.setEllipsize(TextUtils.TruncateAt.END);
        tileLabel.setGravity(Gravity.CENTER);
        tileLabel.setAlpha(0f);
        tileLabel.setTranslationZ(dp(2));   // above the focused tile's shadow
        content.addView(tileLabel, at(0, 0, tileW + gapX * 2, -2));

        shelf = new Shelf(this, margin, firstRowY - padY - dp(14), screenW - 2 * margin);
        root.addView(shelf.view, new FrameLayout.LayoutParams(-1, -1));

        buildChip();
        root.addView(chip, at(screenW - edge - chipW, chipY, chipW, chipH));
        ambient = new Rest(this);
        root.addView(ambient.view, new FrameLayout.LayoutParams(-1, -1));
        buildPill();
        root.addView(pill, at(0, chipY, chipH, chipH));
        return root;
    }

    private int dockW() { return screenW - 2 * (margin - padX); }

    /** Clock and profile picture in a glass capsule. OK opens the quick menu. */
    private void buildChip() {
        chip = new Backdrop.Glass(this, backdrop, chipH / 2f, s -> s.chip, null);
        chip.setId(View.generateViewId());
        // Not until the apps are up, or it would take the first focus and leave the screen dark.
        chip.setFocusable(false);
        chip.setClickable(true);
        chip.setContentDescription("Control Center");

        // Caption 1: 25pt Medium, slightly dimmed.
        clock = text(25, Type.MEDIUM, CLOCK);
        clock.setFontFeatureSettings("tnum");   // digits all as wide as each other
        clock.setGravity(Gravity.CENTER);
        // The glass is painted for one exact size, so allow for the widest time.
        float widest = 0;
        for (int hour : new int[]{10, 22}) {   // AM is wider than PM
            widest = Math.max(widest, clock.getPaint().measureText(android.text.format.DateFormat.getTimeFormat(this).format(new Date(100, 0, 1, hour, 58))));
        }
        int clockW = (int) Math.ceil(widest) + 1;
        clock.setSingleLine(true);
        int avatar = dp(25), pad = dp(11), gap = dp(6.5f), end = dp(2);
        chipW = pad + clockW + gap + avatar + end;
        chip.addView(clock, at(pad, 0, clockW, chipH));
        Avatar face = new Avatar(this);
        chip.addView(face, at(pad + clockW + gap, (chipH - avatar) / 2, avatar, avatar));

        chip.setOnClickListener(v -> showControls());
        chip.setOnFocusChangeListener((v, has) -> {
            clock.setTextColor(has ? 0xFF1C1C1E : CLOCK);
            face.setDark(has);
            chip.setLit(has);
            float s = has ? 1.07f : 1f;
            v.animate().scaleX(s).scaleY(s).setInterpolator(EASE).setDuration(220).start();
            if (has) { slideTo(0); shelf.show(false); }
        });
    }

    // ---------------------------------------------------------------- now playing

    /** The song that's on, in a glass capsule beside the clock. OK opens its controls. */
    private void buildPill() {
        pill = new Backdrop.Glass(this, backdrop, chipH / 2f, new Pane(), null);
        pill.setId(View.generateViewId());
        pill.setClickable(true);
        pill.setFocusable(false);   // until the apps are up, like the clock
        pill.setVisibility(View.GONE);
        int cover = dp(25), end = dp(2.5f);
        pillArt = new ControlCenter.Cover(this, cover / 2f);
        pill.addView(pillArt, at(end, end, cover, cover));
        pillText = Panel.oneLine(text(25, Type.MEDIUM, CLOCK));
        pillText.setGravity(Gravity.CENTER_VERTICAL);
        pill.addView(pillText, at(cover + dp(9), 0, 0, chipH));
        pillBars = new Glyph(this, Glyph.Kind.BARS);
        pill.addView(pillBars, at(0, (chipH - dp(16)) / 2, dp(16), dp(16)));
        pill.setOnClickListener(v -> showControls());
        pill.setOnFocusChangeListener((v, has) -> {
            pillText.setTextColor(has ? 0xFF1C1C1E : CLOCK);
            pillBars.setColor(has ? 0xFF1C1C1E : CLOCK);
            pill.setLit(has);
            float s = has ? 1.07f : 1f;
            v.animate().scaleX(s).scaleY(s).setInterpolator(EASE).setDuration(220).start();
            if (has) { slideTo(0); shelf.show(false); }
        });
    }

    private void showTrack(NowPlaying.Track t) {
        controls.update(t);
        ambient.setTrack(t);
        showSubtitle();
        moveBars();
        if (t == null) {
            if (pill.getVisibility() == View.GONE) return;
            if (pill.isFocused()) chip.requestFocus();
            pill.setVisibility(View.GONE);
            wireFocus();
            return;
        }
        pillArt.setArt(t.art, tileOf(t.pkg));
        if (!t.title.contentEquals(pillText.getText()) || pill.getVisibility() == View.GONE) {
            pillText.setText(t.title);
            pill.setContentDescription("Now Playing: " + t.title);
            int textW = Math.min(dp(150), (int) Math.ceil(pillText.getPaint().measureText(t.title)) + 2);
            int barsX = dp(25) + dp(9) + textW + dp(9), w = barsX + dp(16) + dp(11);
            pillText.getLayoutParams().width = textW;
            ((FrameLayout.LayoutParams) pillBars.getLayoutParams()).leftMargin = barsX;
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) pill.getLayoutParams();
            p.width = w;
            p.leftMargin = screenW - edge - chipW - dp(12) - w;
            pill.setPicture(new Pane(w, chipH, chipH / 2f, p.leftMargin, chipY));
            pill.requestLayout();
        }
        if (pill.getVisibility() == View.GONE) {
            pill.setVisibility(View.VISIBLE);
            pill.setAlpha(0f);
            pill.animate().alpha(resting ? 0f : chip.getAlpha()).setDuration(300).start();
            wireFocus();
        }
    }

    /** Only while they can be seen: each frame of them costs power. */
    private void moveBars() {
        NowPlaying.Track t = playing.track();
        pillBars.setMoving(t != null && t.playing && !resting && shift < 0.4f * openShift);
    }

    private void showSubtitle() {
        NowPlaying.Track t = playing.track();
        boolean here = t != null && t.pkg.equals(focusedPkg);
        String s = !here ? "" : t.artist == null ? t.title : t.title + "  \u00b7  " + t.artist;
        if (!s.contentEquals(subtitle.getText())) subtitle.setText(s);
        subtitle.setAlpha(titleAlpha());
    }

    void rewire() { if (!moving) wireFocus(); }

    /** Glass for text to sit on, at a fixed place over the wallpaper. */
    @Override public Backdrop.Glass.Picture pane(int w, int h, float r, int x, int y) {
        Optics lens = Optics.panel(w, h, r, getResources().getDisplayMetrics().density);
        Map<Scene, Bitmap> made = new WeakHashMap<>();
        return s -> {
            Bitmap b = made.get(s);
            if (b == null) made.put(s, b = s.panel(lens, x, y));
            return b;
        };
    }

    /** Small glass painted on demand for wherever it sits, once per wallpaper. */
    private final class Pane implements Backdrop.Glass.Picture {
        private final Optics lens;
        private final int x, y;
        private final Map<Scene, Bitmap> made = new WeakHashMap<>();

        Pane() { lens = null; x = y = 0; }

        Pane(int w, int h, float r, int x, int y) {
            lens = Optics.clear(w, h, r, getResources().getDisplayMetrics().density);
            this.x = x; this.y = y;
        }

        @Override
        public Bitmap of(Scene s) {
            if (lens == null) return null;
            Bitmap b = made.get(s);
            if (b == null) made.put(s, b = s.glass(lens, x, y));
            return b;
        }
    }

    // ---------------------------------------------------------------- wallpaper

    private void listWallpapers() { wallpapers = Walls.list(this); }

    /** Any thread. False when there are already plenty. */
    boolean addWallpaper(Bitmap b) throws IOException {
        File dir = Walls.own(this);
        dir.mkdirs();
        String[] own = dir.list();
        if (own != null && own.length >= 40) return false;
        String name = "phone-" + System.currentTimeMillis() + ".jpg";
        try (FileOutputStream out = new FileOutputStream(new File(dir, name))) { b.compress(Bitmap.CompressFormat.JPEG, 94, out); }
        onMain(() -> { listWallpapers(); showWallpaper("own/" + name); });
        return true;
    }

    /** Goes straight to one wallpaper. */
    private void showWallpaper(String name) {
        int i = Arrays.asList(wallpapers).indexOf(name);
        if (i < 0) return;
        Walls.choose(this, i);
        paintWallpaper();
    }

    /** Moves on to the next wallpaper without waiting for its turn. */
    private void changeWallpaper() {
        if (wallpapers.length == 0) return;
        Walls.next(this, wallpapers);
        paintWallpaper();
    }

    private final Runnable turn = this::paintWallpaper;

    /**
     * Shows the wallpaper whose turn it is, painting it and its glass off the main thread, and comes
     * back when the next one is due. Only one is kept in memory.
     */
    private void paintWallpaper() {
        handler.removeCallbacks(turn);
        if (wallpapers.length == 0) return;
        String name = Walls.now(this, wallpapers);
        if (wallpapers.length > 1) handler.postDelayed(turn, Walls.left(this));
        if (name.equals(shownWallpaper)) return;
        int job = ++wallpaperJob;
        boolean hidden = stopped;
        worker.execute(() -> {
            if (job != wallpaperJob) return;
            // Another app is opening: don't slow it down.
            Process.setThreadPriority(hidden ? Process.THREAD_PRIORITY_BACKGROUND : Process.THREAD_PRIORITY_DEFAULT);
            try {
                Scene s = new Scene(Walls.open(this, name), screenW, screenH);
                int dockX = margin - padX, dockY = firstRowY - padY, chipX = screenW - edge - chipW;
                float pt = getResources().getDisplayMetrics().density;
                Optics dockLens = Optics.clear(dockW(), tileH + 2 * padY, dockRadius, pt)
                        .withTileShadows(padX, padY, tileW, tileH, tileW + gapX, cols, radius, dp(3), dp(6));
                s.glassAlong(s.dock, dockLens, dockX, dockY, dockY - openShift);
                dockLens.free();
                Optics chipLens = Optics.clear(chipW, chipH, chipH / 2f, pt);
                s.chip = s.glass(chipLens, chipX, chipY);
                chipLens.free();
                handler.post(() -> {
                    if (isDestroyed() || job != wallpaperJob) return;
                    if (stopped) backdrop.swap(s); else backdrop.show(s);
                    if (resting) ambient.drift();   // the clock's glass bends the new one
                    shownWallpaper = name;
                    // The old one's pictures are in graphics memory, which Java doesn't feel the weight of.
                    handler.postDelayed(() -> background(System::gc), 1500);
                });
            } catch (IOException e) {
                Log.w("tvhome", "Wallpaper not shown", e);
            } finally {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT);
            }
        });
    }

    // ---------------------------------------------------------------- apps

    /** Finds every launchable app and prepares its tile off the main thread. */
    private void loadApps() {
        PackageManager pm = getPackageManager();
        ChangedPackages changed = pm.getChangedPackages(packageSeq);
        if (changed != null) packageSeq = changed.getSequenceNumber();
        int request = ++appsRequest;
        worker.execute(() -> {
            List<App> apps = queryApps(pm);
            Set<String> used = new HashSet<>();
            for (App a : apps) {
                // An app's file moves on every update, so this also notices new icons.
                String key = a.component.flattenToString() + a.info.activityInfo.applicationInfo.sourceDir;
                used.add(key);
                a.tile = art.get(key);
                if (a.tile == null) {
                    // Rendered at the size it has while focused, so the enlarged tile is still sharp.
                    float k = TileView.FOCUS_SCALE;
                    a.tile = Scene.hardware(TileArt.render(this, a.info, Math.round(tileW * k), Math.round(tileH * k), radius * k));
                    art.put(key, a.tile);
                }
            }
            art.keySet().retainAll(used);
            handler.post(() -> { if (request == appsRequest && !isDestroyed()) showApps(apps); });
        });
    }

    private List<App> queryApps(PackageManager pm) {
        Map<String, App> found = new LinkedHashMap<>();
        Set<String> away = saved("hiddenApps");
        SharedPreferences names = names();
        // TV entries first; phone-style ones (sideloaded apps) only for packages without a TV entry.
        for (String category : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            for (ResolveInfo ri : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                ActivityInfo ai = ri.activityInfo;
                if (hidden.contains(ai.packageName) || away.contains(ai.packageName) || found.containsKey(ai.packageName)) continue;
                App a = new App();
                a.pkg = ai.packageName;
                a.label = names.getString(a.pkg, String.valueOf(ri.loadLabel(pm)).trim());
                a.category = category;
                a.component = new ComponentName(ai.packageName, ai.name);
                a.info = ri;
                found.put(a.pkg, a);
            }
        }
        List<App> apps = new ArrayList<>();
        for (String pkg : savedOrder()) {
            App a = found.remove(pkg);
            if (a != null) apps.add(a);
        }
        List<App> rest = new ArrayList<>(found.values());
        Collections.sort(rest, (x, y) -> x.label.compareToIgnoreCase(y.label));
        apps.addAll(rest);
        return apps;
    }

    /** The order arranged on the TV, then whatever config.xml lists that it doesn't mention. */
    private Set<String> savedOrder() {
        Set<String> all = new LinkedHashSet<>();
        String mine = getPreferences(MODE_PRIVATE).getString("order", "");
        if (!mine.isEmpty()) all.addAll(Arrays.asList(mine.split(",")));
        all.addAll(Arrays.asList(order));
        return all;
    }

    private void showApps(List<App> apps) {
        if (moving) stopMoving();
        boolean chipFocused = chip.isFocused() || pill.isFocused() || shelf.hasFocus();
        shelf.allowFocus();
        chip.setFocusable(true);
        chip.setFocusableInTouchMode(true);
        pill.setFocusable(true);
        pill.setFocusableInTouchMode(true);
        String keep = focusedPkg;
        int keepIndex = Math.max(0, indexOf(keep));
        for (TileView t : tiles) content.removeView(t);
        tiles.clear();
        int shadow = dp(28);
        if (tileShadow == null) {
            float k = TileView.FOCUS_SCALE;
            tileShadow = TileView.makeShadow(tileW, tileH, radius, shadow);
            tileSheen = TileView.makeSheen(Math.round(tileW * k), Math.round(tileH * k), radius * k);
        }

        for (int i = 0; i < apps.size(); i++) {
            App a = apps.get(i);
            TileView t = new TileView(this, a.tile, tileShadow, tileSheen, shadow);
            t.setId(View.generateViewId());
            t.setTag(a);
            t.setContentDescription(a.label);
            t.setOnClickListener(v -> unlocked(a.pkg, () -> open(a, v)));
            t.setOnLongClickListener(v -> { showOptions(t); return true; });
            t.setOnFocusChangeListener((v, has) -> { if (has) onTileFocused(tiles.indexOf(t)); });
            content.addView(t, at(margin + (i % cols) * (tileW + gapX), rowY(i / cols), tileW, tileH));
            tiles.add(t);
        }
        content.getLayoutParams().height = Math.max(screenH, rowY(lastRow()) + lastRow() * spread + pitchY);
        content.requestLayout();
        dock.setVisibility(tiles.isEmpty() ? View.INVISIBLE : View.VISIBLE);
        float open = Math.max(0f, Math.min(1f, shift / openShift));
        for (int i = 0; i < tiles.size(); i++) tiles.get(i).setBaseY(open * spread * (i / cols));
        wireFocus();

        if (!chipFocused) {
            int i = indexOf(keep);
            focusTile(i >= 0 ? i : Math.min(keepIndex, tiles.size() - 1));   // next in line if it was removed
        }
        web.forgetIcons();
        showTrack(playing.track());   // its app's icon and name are known now
        if (!entered && !tiles.isEmpty()) { entered = true; playEntrance(); }
    }

    private void onTileFocused(int i) {
        App a = (App) tiles.get(i).getTag();
        focusedPkg = a.pkg;
        shelf.show(false);
        int row = i / cols;
        if (row == 0) {
            dockColumn = i;
            chip.setNextFocusDownId(tiles.get(i).getId());
            pill.setNextFocusDownId(tiles.get(i).getId());
            setTitle(a.label);
            tileLabel.animate().alpha(0f).setDuration(120).start();
        } else {
            tileLabel.animate().cancel();
            tileLabel.setText(a.label);
            tileLabel.setTranslationX(margin + (i % cols) * (tileW + gapX) - gapX);
            // Just below the enlarged tile.
            tileLabel.setTranslationY(rowY(row) + row * spread + tileH * (1 + TileView.FOCUS_SCALE) / 2f + dp(6));
            tileLabel.setAlpha(0f);
            tileLabel.animate().alpha(1f).setDuration(220).start();
        }
        showSubtitle();
        slideTo(shiftFor(row));
    }

    /** The title, dissolving from one app's name to the next. */
    private void setTitle(String name) {
        if (name.equals(titleText)) return;
        titleText = name;
        title.animate().cancel();
        if (title.getText().length() == 0 || titleAlpha() == 0f) { snapTitle(); return; }
        title.animate().alpha(0f).setDuration(80).withEndAction(() -> {
            title.setText(titleText);
            title.setTranslationY(dp(5));
            title.animate().alpha(titleAlpha()).translationY(0f).setInterpolator(EASE).setDuration(240)
                    .withEndAction(null).start();
        }).start();
    }

    private void snapTitle() {
        title.animate().cancel();
        if (!titleText.contentEquals(title.getText())) title.setText(titleText);
        title.setTranslationY(0f);
        title.setAlpha(titleAlpha());
        subtitle.setAlpha(titleAlpha());
    }

    private float titleAlpha() { return Math.max(0f, 1f - 2.2f * shift / openShift); }

    /** Explicit D-pad targets: one tile or row per press, and the ends of rows don't wrap. */
    private void wireFocus() {
        int n = tiles.size();
        chip.setNextFocusUpId(chip.getId());
        boolean song = pill.getVisibility() != View.GONE;
        chip.setNextFocusLeftId(song ? pill.getId() : chip.getId());
        pill.setNextFocusLeftId(pill.getId());
        pill.setNextFocusUpId(pill.getId());
        pill.setNextFocusRightId(chip.getId());
        chip.setNextFocusRightId(chip.getId());
        dockColumn = Math.max(0, Math.min(dockColumn, Math.min(n, cols) - 1));
        chip.setNextFocusDownId(n == 0 ? chip.getId() : tiles.get(dockColumn).getId());
        pill.setNextFocusDownId(chip.getNextFocusDownId());
        int[] below = new int[5];
        for (int i = 0; i < 5; i++) below[i] = n == 0 ? chip.getId() : tiles.get(Math.min(n - 1, (int) ((i + 0.5f) * cols / 5))).getId();
        shelf.wire(chip.getId(), below);
        for (int i = 0; i < n; i++) {
            TileView t = tiles.get(i);
            int row = i / cols, col = i % cols;
            t.setNextFocusLeftId(tiles.get(col == 0 ? i : i - 1).getId());
            t.setNextFocusRightId(tiles.get(col == cols - 1 || i == n - 1 ? i : i + 1).getId());
            t.setNextFocusUpId(row == 0 ? shelf.from(col, cols).getId() : tiles.get(i - cols).getId());
            t.setNextFocusDownId(tiles.get(row == lastRow() ? i : Math.min(i + cols, n - 1)).getId());
        }
    }

    private void focusTile(int i) {
        if (tiles.isEmpty()) return;
        tiles.get(Math.max(0, Math.min(i, tiles.size() - 1))).requestFocus();
    }

    private int indexOf(String pkg) {
        for (int i = 0; i < tiles.size(); i++) if (((App) tiles.get(i).getTag()).pkg.equals(pkg)) return i;
        return -1;
    }

    private int lastRow() { return Math.max(0, tiles.size() - 1) / cols; }

    private int rowY(int row) { return firstRowY + row * pitchY; }

    // ---------------------------------------------------------------- sliding between dock and grid

    /** The dock row rests at 0. Lower rows open the grid, which only scrolls on when it's full. */
    private int shiftFor(int row) {
        if (row == 0) return 0;
        int bottom = rowY(lastRow()) + lastRow() * spread + tileH + dp(50);   // room for the last label
        return Math.min(Math.max(openShift, bottom - screenH), openShift + Math.max(0, row - 2) * (pitchY + spread));
    }

    private void slideTo(int target) {
        if (shiftAnim != null) shiftAnim.cancel();
        if (shift == target) return;
        shiftAnim = ValueAnimator.ofFloat(shift, target).setDuration(400);
        shiftAnim.setInterpolator(EASE);
        shiftAnim.addUpdateListener(a -> applyShift((float) a.getAnimatedValue()));
        shiftAnim.start();
    }

    private void applyShift(float v) {
        shift = v;
        content.setTranslationY(-v);
        snapTitle();
        float open = Math.max(0f, Math.min(1f, v / openShift));
        for (int i = 0; i < tiles.size(); i++) tiles.get(i).setBaseY(open * spread * (i / cols));
        if (!resting) {
            pill.animate().cancel();
            pill.setAlpha(Math.max(0f, 1f - 2.5f * open));
            chip.setAlpha(Math.max(0f, 1f - 2.5f * open));   // the grid has the screen to itself
        }
        backdrop.setOpen(open);
        moveBars();
    }

    private void playEntrance() {
        content.setAlpha(0f);
        content.animate().alpha(1f).setDuration(450).start();
        ValueAnimator rise = ValueAnimator.ofFloat(-dp(28), 0f).setDuration(650);
        rise.setInterpolator(EASE);
        rise.addUpdateListener(a -> applyShift((float) a.getAnimatedValue()));
        if (shift == 0) { shiftAnim = rise; rise.start(); }
        chip.setAlpha(0f);
        chip.animate().alpha(1f).setDuration(450).start();
    }

    // ---------------------------------------------------------------- control center

    private void showControls() {
        if (!busy()) controls.open(playing.track());
    }

    /** Wi-Fi, Settings and so on, and on real TVs the HDMI inputs and Live TV. */
    void addControls(ControlCenter c) {
        String network = wifiName();
        c.addTiles(new Item(Glyph.Kind.SLEEP, "Power Off", () -> { if (!Power.sleep()) toast("Turn on \u201cHome: sleep and phone remote\u201d in Accessibility settings"); }),
                new Item(Glyph.Kind.WIFI, "Wi-Fi", () -> network == null ? "Off" : network, false,
                        () -> start(new Intent(Settings.ACTION_WIFI_SETTINGS), null)),
                new Item(Glyph.Kind.BLUETOOTH, "Bluetooth", () -> {
                    if (!tryStart(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS), null)) start(new Intent(Settings.ACTION_SETTINGS), null);
                }),
                new Item(Glyph.Kind.MOON, "Saver", () -> later(this::restNow)),
                new Item(Glyph.Kind.TIMER, "Timer", this::sleepText, true, () -> Power.setTimer(this, Power.nextStep(Power.minutesLeft(this)))));
        int notices = NowPlaying.notices().size();
        List<Item> more = new ArrayList<>();
        more.add(new Item(Glyph.Kind.GEAR, "Settings", () -> start(new Intent(Settings.ACTION_SETTINGS), null)));
        more.add(new Item(Glyph.Kind.SEARCH, "Search", () -> later(this::showSearch)));
        more.add(new Item(Glyph.Kind.RECENT, "Recent Apps", () -> later(this::showRecents)));
        more.add(new Item(Glyph.Kind.BELL, notices > 0 ? "Notifications (" + notices + ")" : "Notifications", () -> later(this::showNotices)));
        if (wallpapers.length > 1) more.add(new Item(Glyph.Kind.PICTURE, "Next Wallpaper", this::changeWallpaper));
        // Since Android 14 an app can only close itself, so the button would do nothing.
        if (Build.VERSION.SDK_INT >= 34) more.add(new Item(Glyph.Kind.ADJUST, "Customize", () -> later(this::showCustomize)));
        else more.add(new Item(Glyph.Kind.CHIP, "Free Memory (" + Shelf.percent(Shelf.memory(this)) + "% used)", () -> { freeMemory(); toast(Shelf.percent(Shelf.memory(this)) + "% of memory used"); }));
        more.add(new Item(Glyph.Kind.PHONE, "Remote", () -> later(this::showPairing)));

        List<TvInputInfo> inputs = new ArrayList<>();
        try {
            TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
            if (tim != null) for (TvInputInfo t : tim.getTvInputList()) {
                if (t.isPassthroughInput() && !t.isHidden(this)) inputs.add(t);
            }
        } catch (RuntimeException ignored) { }   // a box without a TV input service
        Collections.sort(inputs, (x, y) -> inputLabel(x).compareToIgnoreCase(inputLabel(y)));
        for (TvInputInfo t : inputs) more.add(new Item(Glyph.Kind.INPUT, inputLabel(t), () -> {
            Intent i = new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(t.getId()));
            if (!tryStart(i, null)) openPackage(inputPickerPkg);
        }));
        if (launchIntent(liveTvPkg) != null) more.add(new Item(Glyph.Kind.INPUT, "Live TV", () -> openPackage(liveTvPkg)));
        if (inputs.isEmpty() && launchIntent(inputPickerPkg) != null) {
            more.add(new Item(Glyph.Kind.INPUT, "All Sources", () -> openPackage(inputPickerPkg)));
        }
        c.addCircles(more);
    }

    private String sleepText() {
        int left = Power.minutesLeft(this);
        return left == 0 ? "Off" : left + " min";
    }

    // ---------------------------------------------------------------- lists

    /** Opens a panel in the middle of the screen; only one is ever open. */
    private void showPanel(Panel p, int top) {
        options = p;
        p.open((screenW - p.width()) / 2, top < 0 ? (screenH - p.height()) / 2 : top, null, () -> options = null);
    }

    /** A widget's details. */
    void showList(String name, List<Feeds.Line> lines) {
        if (busy()) return;
        Panel p = new Panel(this);
        p.menu(dp(760), lines.size());
        for (Feeds.Line l : lines) p.addRow(null, l.left, l.right, () -> { if (l.link != null) searchYouTube(l.link); });
        showPanel(p, -1);
    }

    // ---------------------------------------------------------------- choosing widgets

    /** Hold OK on a widget. */
    void showWidgetOptions(Choices.Kind k) {
        if (busy()) return;
        List<Choices.Kind> all = shelf.choices.widgets();
        int i = all.indexOf(k);
        boolean before = i > 0, after = i < all.size() - 1, own = k == Choices.Kind.WEATHER || k == Choices.Kind.SPORTS;
        Panel p = new Panel(this);
        p.menu(dp(260), (own ? 1 : 0) + (before ? 1 : 0) + (after ? 1 : 0) + (all.size() > 1 ? 1 : 0) + 1);
        if (k == Choices.Kind.WEATHER) p.addSwitch(Glyph.Kind.SUN, "Temperature", shelf.choices::unitsName, () -> { shelf.choices.nextUnits(); shelf.refresh(); });
        if (k == Choices.Kind.SPORTS) p.addRow(Glyph.Kind.BALL, "Leagues", () -> later(this::showLeagues));
        if (before) p.addRow(Glyph.Kind.LEFT, "Move Left", () -> { shelf.choices.move(k, -1); shelf.rebuild(); });
        if (after) p.addRow(Glyph.Kind.RIGHT, "Move Right", () -> { shelf.choices.move(k, 1); shelf.rebuild(); });
        if (all.size() > 1) p.addRow(Glyph.Kind.HIDE, "Remove", () -> { shelf.choices.toggle(k); shelf.rebuild(); });
        p.addRow(Glyph.Kind.ADJUST, "Customize", () -> later(this::showCustomize));
        showPanel(p, -1);
    }

    /** Hold OK on something half-watched. */
    void showWatchOptions(String pkg, Runnable open) {
        if (busy()) return;
        Panel p = new Panel(this);
        p.menu(dp(300), 3);
        p.addRow(Glyph.Kind.OPEN, "Open", open);
        p.addRow(Glyph.Kind.HIDE, "Hide " + labelOf(pkg) + " Here", () -> { shelf.choices.setWatched(pkg, false); shelf.refresh(); });
        p.addRow(Glyph.Kind.ADJUST, "Continue Watching", () -> later(this::showWatchChoices));
        showPanel(p, -1);
    }

    /** Which widgets there are, and what else can be set. */
    private void showCustomize() {
        Panel p = new Panel(this);
        p.menu(dp(380), Choices.Kind.values().length + 3);
        for (Choices.Kind k : Choices.Kind.values()) {
            p.addSwitch(k.icon, k.title, () -> onOff(shelf.choices.widgets().contains(k)), () -> {
                String no = shelf.choices.toggle(k);
                if (no != null) toast(no); else shelf.rebuild();
            });
        }
        p.addSwitch(Glyph.Kind.SUN, "Temperature", shelf.choices::unitsName, () -> { shelf.choices.nextUnits(); shelf.refresh(); });
        p.addRow(Glyph.Kind.BALL, "Leagues", () -> later(this::showLeagues));
        p.addRow(Glyph.Kind.OPEN, "Continue Watching", () -> later(this::showWatchChoices));
        shelf.show(true);   // so the changes can be seen
        showPanel(p, -1);
    }

    private static String onOff(boolean on) { return on ? "On" : "Off"; }

    private void showLeagues() {
        Panel p = new Panel(this);
        p.menu(dp(340), Feeds.LEAGUES.length);
        for (String[] l : Feeds.LEAGUES) {
            p.addSwitch(null, l[1], () -> onOff(shelf.choices.leagues().contains(l[1])),
                    () -> { shelf.choices.setLeague(l[1], !shelf.choices.leagues().contains(l[1])); shelf.refresh(); });
        }
        showPanel(p, -1);
    }

    private void showWatchChoices() {
        Set<String> apps = watchedApps();
        List<String> some = new ArrayList<>(apps).subList(0, Math.min(8, apps.size()));
        Panel p = new Panel(this);
        p.menu(dp(400), 2 + some.size());
        p.addSwitch(Glyph.Kind.OPEN, "Continue Watching", () -> onOff(shelf.choices.watching()), () -> { shelf.choices.setWatching(!shelf.choices.watching()); shelf.refresh(); });
        for (String pkg : some) {
            p.addSwitch(Glyph.Kind.INPUT, labelOf(pkg), () -> onOff(!shelf.choices.unwatched().contains(pkg)),
                    () -> { shelf.choices.setWatched(pkg, shelf.choices.unwatched().contains(pkg)); shelf.refresh(); });
        }
        p.addSwitch(Glyph.Kind.PICTURE, "Find Missing Artwork", () -> onOff(shelf.choices.findArt()), () -> {
            boolean on = !shelf.choices.findArt();
            shelf.choices.setFindArt(on);
            if (on) toast("Looks up film titles on Cinemeta");
            shelf.refresh();
        });
        showPanel(p, -1);
    }

    /** Apps with something to continue, and any that were turned off. */
    private Set<String> watchedApps() {
        Set<String> all = shelf.sources(), here = openlyShown();
        all.addAll(shelf.choices.unwatched());
        all.retainAll(here);
        return all;
    }

    void storageSettings() { if (!tryStart(new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS), null)) start(new Intent(Settings.ACTION_SETTINGS), null); }

    private boolean busy() { return moving || options != null || controls.isOpen(); }

    private void showNotices() {
        List<NowPlaying.Notice> all = NowPlaying.notices();
        if (all.isEmpty()) { toast("No notifications"); return; }
        all = all.subList(0, Math.min(9, all.size()));
        Panel p = new Panel(this);
        p.menu(dp(700), all.size());
        for (NowPlaying.Notice n : all) p.addRow(Glyph.Kind.BELL, n.title, n.text, () -> { NowPlaying.dismiss(n.key); toast("Cleared"); });
        showPanel(p, -1);
    }

    private void showHidden() {
        List<String> all = new ArrayList<>(saved("hiddenApps"));
        if (all.size() > 9) all = all.subList(0, 9);
        if (all.isEmpty()) return;
        Panel p = new Panel(this);
        p.menu(dp(420), all.size());
        for (String pkg : all) {
            CharSequence name = pkg;
            try { name = getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0)); } catch (PackageManager.NameNotFoundException ignored) { }
            p.addRow(Glyph.Kind.HIDE, String.valueOf(name), "Show again", () -> { change("hiddenApps", pkg, false); loadApps(); });
        }
        showPanel(p, -1);
    }

    /** The last few apps used, newest first. */
    private void showRecents() {
        Map<String, Long> last = new HashMap<>();
        try {
            UsageStatsManager m = (UsageStatsManager) getSystemService(USAGE_STATS_SERVICE);
            long now = System.currentTimeMillis();
            for (UsageStats u : m.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 7 * 24 * 3600_000L, now)) {
                if (indexOf(u.getPackageName()) >= 0 && u.getLastTimeUsed() > 0) last.merge(u.getPackageName(), u.getLastTimeUsed(), Math::max);
            }
        } catch (RuntimeException ignored) { }   // no usage access
        List<String> pkgs = new ArrayList<>(last.keySet());
        Collections.sort(pkgs, (x, y) -> Long.compare(last.get(y), last.get(x)));
        if (pkgs.isEmpty()) { toast("No recent apps yet"); return; }
        int n = Math.min(5, pkgs.size()), pad = dp(18), gap = dp(16), w = Math.round(tileW * 1.1f), h = Math.round(tileH * 1.1f);
        Panel p = new Panel(this);
        Panel.Piece bed = p.piece(0, 0, 2 * pad + n * w + (n - 1) * gap, h + 2 * pad, dp(34));
        View[] line = new View[n];
        for (int i = 0; i < n; i++) {
            String pkg = pkgs.get(i);
            ControlCenter.Cover v = new ControlCenter.Cover(this, radius);
            v.setArt(null, tileOf(pkg));
            v.setContentDescription(labelOf(pkg));
            v.setFocusable(true);
            v.setFocusableInTouchMode(true);
            v.setDefaultFocusHighlightEnabled(false);
            v.setOnFocusChangeListener((x, has) -> {
                x.setTranslationZ(has ? 1 : 0);
                x.animate().scaleX(has ? 1.14f : 1f).scaleY(has ? 1.14f : 1f).setInterpolator(EASE).setDuration(200).start();
            });
            v.setOnClickListener(x -> { p.close(); openPackage(pkg); });
            bed.view.addView(v, at(pad + i * (w + gap), pad, w, h));
            line[i] = v;
        }
        p.line(line);
        showPanel(p, -1);
    }

    /** Closes what other apps left running, except the one that's playing. */
    void freeMemory() {
        ActivityManager m = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        String keep = playing.track() == null ? "" : playing.track().pkg;
        for (TileView t : tiles) {
            String pkg = ((App) t.getTag()).pkg;
            if (!pkg.equals(keep)) m.killBackgroundProcesses(pkg);
        }
    }

    // ---------------------------------------------------------------- search

    /** A field over the apps that match, and places to look for everything else. All above the keyboard. */
    private void showSearch() {
        if (moving || controls.isOpen() || options != null) return;
        int slots = 5, gap = dp(12);
        Panel.Piece[] piece = new Panel.Piece[slots];
        ControlCenter.Cover[] cover = new ControlCenter.Cover[slots];
        TextView[] name = new TextView[slots];
        Runnable[] go = new Runnable[slots];
        Pads.Typed update = q -> fillSearch(q, cover, name, go);
        Pads.Field field = new Pads.Field(this, "", "Search apps, films and videos", EditorInfo.IME_ACTION_SEARCH, update, () -> piece[0].view.requestFocus());
        Panel p = field.panel;
        int w = (field.width - (slots - 1) * gap) / slots, h = dp(124);
        View[] line = new View[slots];
        for (int i = 0; i < slots; i++) {
            int k = i;
            piece[i] = p.piece(i * (w + gap), field.height + dp(12), w, h, dp(24));
            cover[i] = new ControlCenter.Cover(this, dp(12));
            int cw = w - 2 * dp(14);
            piece[i].view.addView(cover[i], at(dp(14), dp(12) - (cw - cw * 3 / 5) / 2, cw, cw));
            name[i] = caption("");
            name[i].setGravity(Gravity.CENTER);
            piece[i].view.addView(name[i], at(dp(8), h - dp(28), w - 2 * dp(8), -2));
            piece[i].button("Result " + (i + 1), on -> name[k].setTextColor(on ? 0xFF1C1C1E : 0xD9FFFFFF), false, () -> {
                if (go[k] != null) { p.close(); go[k].run(); }
            });
            line[i] = piece[i].view;
        }
        p.line(line);
        update.done("");
        showPanel(p, dp(30));
    }

    private void fillSearch(String q, ControlCenter.Cover[] cover, TextView[] name, Runnable[] go) {
        List<App> hits = new ArrayList<>();
        String low = q.toLowerCase(Locale.getDefault());
        for (int pass = 0; pass < 2; pass++) for (TileView t : tiles) {   // names that start with it first
            App a = (App) t.getTag();
            String n = a.label.toLowerCase(Locale.getDefault());
            if (!hits.contains(a) && (pass == 0 ? n.startsWith(low) : n.contains(low))) hits.add(a);
        }
        int i = 0;
        boolean web = q.length() > 1;
        for (App a : hits) {
            if (i >= (web ? cover.length - 2 : cover.length)) break;
            cover[i].setArt(null, a.tile);
            name[i].setText(a.label);
            go[i++] = () -> openPackage(a.pkg);
        }
        if (web) {
            if (indexOf(YOUTUBE) >= 0) { cover[i].setArt(null, tileOf(YOUTUBE)); name[i].setText("Search YouTube"); go[i++] = () -> searchYouTube(q); }
            if (indexOf("com.android.vending") >= 0) {
                cover[i].setArt(null, tileOf("com.android.vending"));
                name[i].setText("Find in Play Store");
                go[i++] = () -> start(new Intent(Intent.ACTION_VIEW, Uri.parse("market://search?c=apps&q=" + Uri.encode(q))), null);
            }
        }
        for (int k = 0; k < cover.length; k++) cover[k].setVisibility(k < i ? View.VISIBLE : View.INVISIBLE);   // no grey squares
        for (; i < cover.length; i++) { cover[i].setArt(null, null); name[i].setText(""); go[i] = null; }
    }

    private static final String YOUTUBE = "com.google.android.youtube.tv";

    private void searchYouTube(String q) {
        unlocked(YOUTUBE, () -> start(youTubeSearch(q), null));
    }

    private static Intent youTubeSearch(String q) {
        return new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q))).setPackage(YOUTUBE);
    }

    void soundSettings() { if (!tryStart(new Intent(Settings.ACTION_SOUND_SETTINGS), null)) start(new Intent(Settings.ACTION_SETTINGS), null); }

    // ---------------------------------------------------------------- phone remote

    private TextView pairNote;

    /** Turns the remote on and shows how to reach it. */
    private void showPairing() {
        String ip = Web.address();
        if (ip == null) { toast("Connect to Wi-Fi first"); return; }
        if (!web.start()) { toast("Couldn\u2019t start the remote"); return; }
        String code = web.newCode(), url = "http://" + ip + ":" + Web.PORT;
        Panel p = new Panel(this);
        int w = dp(520), h = dp(224), qr = dp(168);
        FrameLayout in = p.piece(0, 0, w, h, dp(34)).view;
        in.addView(new QrView(this, url + "/#" + code), at(dp(28), dp(28), qr, qr));
        TextView head = headline(), where = body(url.substring(7)), digits = headline();
        head.setText("Remote");
        where.setTextColor(0xB3FFFFFF);
        digits.setText(code.substring(0, 3) + " " + code.substring(3));
        Type.set(digits, 70, Type.BOLD);
        pairNote = caption("Open this address on any phone or computer on the same Wi-Fi and enter the code, or just scan it.");
        pairNote.setSingleLine(false);
        int x = dp(28) + qr + dp(26), tw = w - x - dp(24);
        in.addView(head, at(x, dp(30), tw, -2));
        in.addView(where, at(x, dp(62), tw, -2));
        in.addView(digits, at(x, dp(88), tw, -2));
        in.addView(pairNote, at(x, dp(140), tw, -2));
        int bw = (w - dp(12)) / 2;
        View[] line = new View[2];
        for (int i = 0; i < 2; i++) {
            Panel.Piece b = p.piece(i * (bw + dp(12)), h + dp(12), bw, dp(50), dp(25));
            TextView t = body(i == 0 ? "Done" : "Turn Off and Forget All");
            t.setGravity(Gravity.CENTER);
            b.view.addView(t, new FrameLayout.LayoutParams(-1, -1));
            b.button(t.getText().toString(), on -> t.setTextColor(on ? 0xFF1C1C1E : Color.WHITE), i == 0 ? () -> { } : () -> { web.stop(true); toast("Remote is off"); });
            line[i] = b.view;
        }
        p.line(line);
        options = p;
        p.open((screenW - p.width()) / 2, (screenH - p.height()) / 2, null, () -> { options = null; pairNote = null; web.endCode(); });
    }

    void phonePaired() { if (pairNote != null) { pairNote.setText("Connected. You can put the TV remote down."); pairNote.setTextColor(Color.WHITE); } }

    void closePairing() { if (pairNote != null && options != null) options.close(); }

    /** Everything the phone shows. */
    JSONObject webState() throws JSONException {
        JSONObject o = new JSONObject();
        NowPlaying.Track t = playing.current();
        if (t != null) o.put("track", new JSONObject().put("pkg", t.pkg).put("title", t.title).put("artist", t.artist == null ? labelOf(t.pkg) : t.artist)
                .put("playing", t.playing).put("duration", t.duration).put("position", t.positionNow())
                .put("art", t.art == null ? "" : Integer.toHexString((t.title + t.art.getWidth() + t.pkg).hashCode()))
                .put("skips", t.can(PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS)));
        JSONArray apps = new JSONArray();
        Set<String> locked = saved("locked");
        for (TileView v : tiles) {
            App a = (App) v.getTag();
            apps.put(new JSONObject().put("pkg", a.pkg).put("label", a.label).put("locked", locked.contains(a.pkg)));
        }
        String[] box = Power.textBox();
        if (box != null) o.put("typing", new JSONObject().put("id", box[0]).put("secret", box[1].equals("secret")));
        return o.put("apps", apps).put("columns", cols).put("wallpapers", Web.strings(Arrays.asList(wallpapers)))
                .put("view", viewState()).put("showing", shownWallpaper).put("sleep", Power.minutesLeft(this)).put("remote", Power.ready());
    }

    private JSONObject viewState() throws JSONException {
        JSONArray apps = new JSONArray();
        Set<String> not = shelf.choices.unwatched();
        for (String pkg : watchedApps()) apps.put(new JSONObject().put("pkg", pkg).put("label", labelOf(pkg)).put("on", !not.contains(pkg)));
        return shelf.choices.state().put("apps", apps);
    }

    Bitmap webArt() { NowPlaying.Track t = playing.current(); return t == null ? null : t.art; }

    /** A small version of one of the listed wallpapers. Not the main thread. */
    byte[] webWallpaper(String name) throws IOException {
        if (!Arrays.asList(wallpapers).contains(name)) return null;
        BitmapFactory.Options half = new BitmapFactory.Options();
        half.inSampleSize = 4;
        Bitmap b;
        try (InputStream in = Walls.open(this, name)) { b = BitmapFactory.decodeStream(in, null, half); }
        if (b == null) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, 85, out);
        return out.toByteArray();
    }

    /** Carries out what the phone asked. Returns what went wrong, or null. */
    String webDo(String what, JSONObject o) {
        NowPlaying.Track t = playing.current();
        String pkg = o.optString("pkg");
        switch (what) {
            case "key":
                return webKey(o.optString("key")) ? null : o.optString("key").equals("menu") ? "Go to the home screen first" : "Turn on \u201cHome: sleep and phone remote\u201d in the TV\u2019s Accessibility settings";
            case "media":
                if (t == null) return "Nothing is playing";
                MediaController.TransportControls c = t.controller.getTransportControls();
                switch (o.optString("action")) {
                    case "toggle": if (t.playing) c.pause(); else c.play(); return null;
                    case "next": c.skipToNext(); return null;
                    case "previous": c.skipToPrevious(); return null;
                    case "seek": c.seekTo(Math.max(0, Math.min(t.duration, o.optLong("to")))); return null;
                    default: return "Unknown";
                }
            case "volume":
                ((AudioManager) getSystemService(AUDIO_SERVICE)).adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        o.optInt("by") > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                return null;
            case "open":
                if (indexOf(pkg) < 0) return "That app isn\u2019t on the TV";
                if (resting) wake();
                if (saved("locked").contains(pkg)) {   // the PIN is asked for on the TV
                    if (!inFront) return "It\u2019s locked. Go to the home screen first";
                    closePanels();
                    openPackage(pkg);
                } else {
                    Intent i = launchIntent(pkg);
                    if (i == null || !tryStart(i, null)) return "Couldn\u2019t open it";
                }
                return null;
            case "order":
                if (moving) return "Someone is moving apps on the TV";
                JSONArray a = o.optJSONArray("pkgs");
                Set<String> wanted = new LinkedHashSet<>();
                for (int i = 0; a != null && i < a.length(); i++) if (indexOf(a.optString(i)) >= 0) wanted.add(a.optString(i));
                for (TileView v : tiles) wanted.add(((App) v.getTag()).pkg);
                getPreferences(MODE_PRIVATE).edit().putString("order", TextUtils.join(",", wanted)).apply();
                loadApps();
                return null;
            case "wallpaper": showWallpaper(o.optString("name")); return null;
            case "remove":
                String n = o.optString("name");
                if (!n.startsWith("own/") || !Arrays.asList(wallpapers).contains(n)) return "That one came with the app";
                new File(Walls.own(this), n.substring(4)).delete();
                listWallpapers();
                if (n.equals(shownWallpaper)) changeWallpaper();
                return null;
            case "type":
                Power.typingElsewhere();
                return Power.type(o.optInt("rub"), o.optString("text"), o.optBoolean("enter")) ? null
                        : !Power.ready() ? "Turn on \u201cHome: sleep and phone remote\u201d in the TV\u2019s Accessibility settings" : "Open a text box on the TV first";
            case "view":
                shelf.choices.change(o);
                shelf.rebuild();
                return null;
            case "sleep": return Power.sleep() ? null : "Turn on \u201cHome: sleep and phone remote\u201d in the TV\u2019s Accessibility settings";
            case "timer": Power.setTimer(this, Math.max(0, Math.min(240, o.optInt("minutes")))); return null;
            case "search":
                String q = o.optString("text").trim();
                if (q.isEmpty()) return "Type something first";
                if (indexOf(YOUTUBE) < 0) return "YouTube isn\u2019t on the TV";
                if (saved("locked").contains(YOUTUBE)) return "YouTube is locked on the TV";
                start(youTubeSearch(q), null);
                return null;
            default: return "Unknown";
        }
    }

    private static final Map<String, Integer> KEYS = new HashMap<>();
    static {
        KEYS.put("up", KeyEvent.KEYCODE_DPAD_UP); KEYS.put("down", KeyEvent.KEYCODE_DPAD_DOWN); KEYS.put("left", KeyEvent.KEYCODE_DPAD_LEFT);
        KEYS.put("right", KeyEvent.KEYCODE_DPAD_RIGHT); KEYS.put("ok", KeyEvent.KEYCODE_DPAD_CENTER); KEYS.put("back", KeyEvent.KEYCODE_BACK);
    }

    private boolean webKey(String key) {
        if (key.equals("menu")) { if (inFront) { if (resting) wake(); else showControls(); } return inFront; }
        if (Power.press(key)) return true;
        Integer k = KEYS.get(key);   // without the service, this screen at least can be used
        if (k == null || !inFront || busy() && !moving) return false;
        dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, k));
        dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, k));
        return true;
    }

    int controlRight() { return screenW - edge; }

    /** The middle of the clock, which Control Center comes out of. */
    int clockX() { return screenW - edge - chipW / 2; }

    int clockY() { return chipY + chipH / 2; }

    int controlTop() { return chipY + chipH + dp(10); }

    private void closePanels() {
        controls.close();
        if (options != null) options.close();
    }

    // ---------------------------------------------------------------- an app's options

    /** Hold OK on an app. */
    private void showOptions(TileView t) {
        if (moving || options != null || controls.isOpen()) return;
        App a = (App) t.getTag();
        boolean system = (a.info.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0, locked = saved("locked").contains(a.pkg);
        Panel p = options = new Panel(this);
        int away = saved("hiddenApps").size();
        p.menu(dp(200), (system ? 6 : 7) + (away > 0 ? 1 : 0));
        p.addRow(Glyph.Kind.OPEN, "Open", () -> later(() -> unlocked(a.pkg, () -> open(a, t))));
        p.addRow(Glyph.Kind.MOVE, "Move", this::startMoving);
        p.addRow(Glyph.Kind.PEN, "Rename", () -> later(() -> rename(a)));
        p.addRow(Glyph.Kind.LOCK, locked ? "Unlock" : "Lock", () -> later(() -> setLocked(a.pkg, !locked)));
        p.addRow(Glyph.Kind.HIDE, "Hide", () -> { change("hiddenApps", a.pkg, true); loadApps(); toast("Hold OK on any app to bring it back"); });
        if (away > 0) p.addRow(Glyph.Kind.HIDE, "Hidden (" + away + ")", () -> later(this::showHidden));
        p.addRow(Glyph.Kind.INFO, "App Info", () -> start(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", a.pkg, null)), null));
        // Android asks before removing anything.
        if (!system) p.addRow(Glyph.Kind.TRASH, "Uninstall", () -> start(new Intent(Intent.ACTION_DELETE, Uri.fromParts("package", a.pkg, null)), null));
        // Beside the tile where it will come to rest, on whichever side has room.
        int i = tiles.indexOf(t), row = i / cols, grow = Math.round(tileW * (TileView.FOCUS_SCALE - 1) / 2);
        int left = margin + (i % cols) * (tileW + gapX), top = rowY(row) - shiftFor(row) + (row == 0 ? 0 : row * spread);
        int x = left + tileW + grow + dp(10);
        if (x + p.width() > screenW - edge) x = left - grow - dp(10) - p.width();
        p.open(x, Math.max(edge, Math.min(top - dp(8), screenH - edge - p.height())), null, () -> options = null);
    }

    /** After the panel that asked has gone. */
    private void later(Runnable r) { handler.post(() -> { if (inFront && !busy()) r.run(); }); }

    private void rename(App a) {
        Panel.Piece[] save = new Panel.Piece[1];
        Pads.Field pad = new Pads.Field(this, a.label, "Name", EditorInfo.IME_ACTION_DONE, q -> { }, () -> save[0].view.requestFocus());
        Panel.Piece ok = save[0] = pad.panel.piece((pad.width - dp(140)) / 2, pad.height + dp(12), dp(140), dp(48), dp(24));
        TextView t = body("Save");
        t.setGravity(Gravity.CENTER);
        ok.view.addView(t, new FrameLayout.LayoutParams(-1, -1));
        ok.button("Save", on -> t.setTextColor(on ? 0xFF1C1C1E : Color.WHITE), () -> {
            SharedPreferences.Editor e = names().edit();
            if (pad.text().isEmpty()) e.remove(a.pkg); else e.putString(a.pkg, pad.text());   // nothing typed: its own name again
            e.apply();
            loadApps();
        });
        pad.panel.line(ok.view);
        showPanel(pad.panel, dp(90));
    }

    private SharedPreferences names() { return getSharedPreferences("names", MODE_PRIVATE); }

    // ---------------------------------------------------------------- locked apps

    /** Runs open straight away, or after the PIN if this app is locked. */
    void unlocked(String pkg, Runnable open) {
        if (!saved("locked").contains(pkg) || !Pads.hasPin(this)) { open.run(); return; }
        askPin("Enter PIN for " + labelOf(pkg), open);
    }

    private void askPin(String why, Runnable then) {
        if (busy()) return;
        options = Pads.pin(this, why, pin -> {
            String error = Pads.checkPin(this, pin);
            if (error == null) { options.close(); then.run(); }
            return error;
        }, () -> options = null);
    }

    private void setLocked(String pkg, boolean on) {
        Runnable set = () -> { change("locked", pkg, on); toast(on ? labelOf(pkg) + " now asks for the PIN" : labelOf(pkg) + " is unlocked"); };
        if (Pads.hasPin(this)) { askPin("Enter PIN", set); return; }
        String[] first = {null};
        options = Pads.pin(this, "Choose a PIN", pin -> {
            if (first[0] == null) { first[0] = pin; return "Once more to check"; }
            if (!first[0].equals(pin)) { first[0] = null; return "Didn\u2019t match. Choose a PIN"; }
            Pads.setPin(this, pin);
            options.close();
            set.run();
            return null;
        }, () -> options = null);
    }

    /** A set of packages kept in preferences. */
    private Set<String> saved(String name) { return getPreferences(MODE_PRIVATE).getStringSet(name, Collections.emptySet()); }

    private void change(String name, String pkg, boolean in) {
        Set<String> s = new HashSet<>(saved(name));
        if (in) s.add(pkg); else s.remove(pkg);
        getPreferences(MODE_PRIVATE).edit().putStringSet(name, s).apply();
    }

    /** Apps whose half-watched films may show: not the locked ones. */
    Set<String> openlyShown() {
        Set<String> s = new HashSet<>();
        for (TileView t : tiles) s.add(((App) t.getTag()).pkg);
        s.removeAll(saved("locked"));
        return s;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    /** The arrows now carry the focused app around the grid; OK or Back puts it down. */
    private void startMoving() {
        if (indexOf(focusedPkg) < 0) return;
        moving = true;
        focusTile(indexOf(focusedPkg));
        jiggle = ValueAnimator.ofFloat(0f, (float) (2 * Math.PI)).setDuration(420);
        jiggle.setRepeatCount(ValueAnimator.INFINITE);
        jiggle.setInterpolator(null);
        jiggle.addUpdateListener(v -> {
            float t = (float) v.getAnimatedValue();
            for (int i = 0; i < tiles.size(); i++) {
                TileView tile = tiles.get(i);
                tile.setRotation(tile.isFocused() ? 0f : 0.55f * (float) Math.sin(t + i * 2.1f));
            }
        });
        jiggle.start();
        setTitle("Move " + ((App) tiles.get(indexOf(focusedPkg)).getTag()).label);
    }

    private void stopMoving() {
        moving = false;
        if (jiggle != null) jiggle.cancel();
        jiggle = null;
        StringBuilder s = new StringBuilder();
        for (TileView t : tiles) {
            t.setRotation(0f);
            if (s.length() > 0) s.append(',');
            s.append(((App) t.getTag()).pkg);
        }
        getPreferences(MODE_PRIVATE).edit().putString("order", s.toString()).apply();
        int i = indexOf(focusedPkg);
        if (i >= 0 && i < cols) setTitle(((App) tiles.get(i).getTag()).label);
    }

    private void moveBy(int key) {
        int i = indexOf(focusedPkg), n = tiles.size(), to = i;
        if (i < 0) return;
        if (key == KeyEvent.KEYCODE_DPAD_LEFT && i % cols > 0) to = i - 1;
        if (key == KeyEvent.KEYCODE_DPAD_RIGHT && i % cols < cols - 1 && i < n - 1) to = i + 1;
        if (key == KeyEvent.KEYCODE_DPAD_UP && i >= cols) to = i - cols;
        if (key == KeyEvent.KEYCODE_DPAD_DOWN && i / cols < lastRow()) to = Math.min(i + cols, n - 1);
        if (to == i) return;
        tiles.add(to, tiles.remove(i));
        float open = Math.max(0f, Math.min(1f, shift / openShift));
        for (int k = Math.min(i, to); k <= Math.max(i, to); k++) {
            TileView t = tiles.get(k);
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) t.getLayoutParams();
            int x = margin + (k % cols) * (tileW + gapX), y = rowY(k / cols);
            float dx = p.leftMargin - x, dy = p.topMargin + t.baseY() - y;
            p.leftMargin = x;
            p.topMargin = y;
            t.setLayoutParams(p);
            t.setBaseY(open * spread * (k / cols));
            t.slideFrom(dx, dy - t.baseY());
        }
        wireFocus();
        onTileFocused(to);
    }

    private String inputLabel(TvInputInfo t) {
        CharSequence c = t.loadCustomLabel(this);
        if (TextUtils.isEmpty(c)) c = t.loadLabel(this);
        return String.valueOf(c);
    }

    /** The network's name, or null if it isn't known. */
    private String wifiName() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            WifiInfo info = wm == null ? null : wm.getConnectionInfo();
            String name = info == null ? null : info.getSSID();
            if (name != null && !name.contains("unknown ssid")) return name.replace("\"", "");
        } catch (SecurityException ignored) { }
        return null;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        restLater();
        if (resting && e.getAction() == KeyEvent.ACTION_DOWN) { wake(); waking = true; }
        if (waking) {   // the press that wakes the screen does nothing else
            if (e.getAction() == KeyEvent.ACTION_UP) waking = false;
            return true;
        }
        int k = e.getKeyCode();
        if (moving) {
            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
            if (k >= KeyEvent.KEYCODE_DPAD_UP && k <= KeyEvent.KEYCODE_DPAD_RIGHT) { if (down) moveBy(k); return true; }
            if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_BACK) {
                // Answer a press that began here, not the release of the one that chose Move.
                if (down && e.getRepeatCount() == 0) putDown = true;
                else if (!down && putDown) { putDown = false; stopMoving(); }
                return true;
            }
        }
        // The remote's Menu key opens Control Center from anywhere.
        if (k == KeyEvent.KEYCODE_MENU) {
            if (e.getAction() == KeyEvent.ACTION_UP) showControls();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    // ---------------------------------------------------------------- resting

    private static final long REST_AFTER_MS = 2 * 60 * 1000, REST_CHANGE_MS = 45 * 1000;

    /**
     * Left alone for a while, everything but the wallpaper fades away and a clock comes up, which
     * keeps shifting a little: an OLED shouldn't show the same dock for hours.
     */
    private final Runnable rest = new Runnable() {
        @Override
        public void run() {
            if (!inFront) return;
            if (moving || controls.isOpen() || options != null || tiles.isEmpty()) { restLater(); return; }
            if (resting) {
                ambient.drift();
            } else {
                focusTile(dockColumn);
                resting = true;
                for (View v : new View[]{content, chip, pill}) v.animate().alpha(0f).setDuration(1200).start();
                shelf.show(false);
                ambient.show(true);
                moveBars();
                handler.postDelayed(second, 1000);
            }
            handler.postDelayed(this, REST_CHANGE_MS);
        }
    };

    private final Runnable second = new Runnable() {
        @Override public void run() { ambient.tick(); handler.postDelayed(this, 1000); }
    };

    /** Straight away, from Control Center. */
    private void restNow() {
        handler.removeCallbacks(rest);
        rest.run();
    }

    private void restLater() {
        handler.removeCallbacks(rest);
        handler.postDelayed(rest, REST_AFTER_MS);
    }

    private void wake() {
        if (!resting) return;
        resting = false;
        for (View v : new View[]{content, chip, pill}) v.animate().alpha(1f).setDuration(250).start();
        ambient.show(false);
        moveBars();
        handler.removeCallbacks(second);
    }

    // ---------------------------------------------------------------- clock

    private void updateClock() {
        clock.setText(android.text.format.DateFormat.getTimeFormat(this).format(new Date()));
        if (resting) ambient.showTime();
    }

    // ---------------------------------------------------------------- launching

    private void open(App a, View from) {
        // The category must match the app's own intent filter: Android 13+ blocks mismatches.
        start(new Intent(Intent.ACTION_MAIN).addCategory(a.category).setComponent(a.component)
                .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED), from);
    }

    void openPackage(String pkg) {
        Intent i = launchIntent(pkg);
        if (i != null) later(() -> unlocked(pkg, () -> start(i, null)));
    }

    private Intent launchIntent(String pkg) {
        if (TextUtils.isEmpty(pkg)) return null;
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        return i != null ? i : getPackageManager().getLaunchIntentForPackage(pkg);
    }

    private void start(Intent i, View from) {
        if (!tryStart(i, from)) Toast.makeText(this, "Couldn't open this app", Toast.LENGTH_SHORT).show();
    }

    boolean tryStart(Intent i, View from) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i, from == null ? null
                    : ActivityOptions.makeScaleUpAnimation(from, 0, 0, from.getWidth(), from.getHeight()).toBundle());
            return true;
        } catch (RuntimeException e) {   // not found, not exported, or disabled
            return false;
        }
    }

    // ---------------------------------------------------------------- helpers

    private TextView text(float pt, int weight, int color) {
        TextView t = new TextView(this);
        Type.set(t, pt, weight);
        t.setTextColor(color);
        return t;
    }

    /** Body: 29pt Medium. */
    @Override public TextView body(String s) {
        TextView t = Panel.oneLine(text(29, Type.MEDIUM, Color.WHITE));
        t.setText(s);
        return t;
    }

    /** Title 3: 48pt, a little smaller to sit in glass. */
    TextView headline() {
        TextView t = Panel.oneLine(new TextView(this));
        style(t);
        return t;
    }

    void style(TextView t) {
        Type.set(t, 41, Type.BOLD);
        t.setTextColor(Color.WHITE);
        t.setIncludeFontPadding(false);
    }

    /** Caption 1: 25pt Medium, dimmed. */
    TextView caption(String s) {
        TextView t = Panel.oneLine(text(25, Type.MEDIUM, 0x99FFFFFF));
        t.setText(s);
        return t;
    }

    /** Caption 2: 23pt Medium, dimmed, with even digits. */
    @Override public TextView footnote() {
        TextView t = text(23, Type.MEDIUM, 0x99FFFFFF);
        t.setFontFeatureSettings("tnum");
        return t;
    }

    @Override public int screenW() { return screenW; }

    @Override public int screenH() { return screenH; }

    interface Shot { void taken(Bitmap half); }

    /** What's on screen now, at half size, for glass to bend. Null if it can't be captured. */
    void captureScreen(Shot then) {
        int w = screenW / 2, h = screenH / 2;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        if (Scene.inMemory) {
            Canvas c = new Canvas(b);
            c.scale(0.5f, 0.5f);
            getWindow().getDecorView().draw(c);
            then.taken(b);
            return;
        }
        try {
            PixelCopy.request(getWindow(), b, result -> { then.taken(result == PixelCopy.SUCCESS ? b : null); }, handler);
        } catch (IllegalArgumentException e) {   // no surface yet
            then.taken(null);
        }
    }


    @Override public Context context() { return this; }

    @Override public Scene scene() { return backdrop.scene(); }

    @Override public Backdrop backdrop() { return backdrop; }

    boolean isInFront() { return inFront; }

    Handler main() { return handler; }

    @Override public void background(Runnable r) { if (!worker.isShutdown()) worker.execute(r); }

    @Override public void onMain(Runnable r) { handler.post(() -> { if (!isDestroyed()) r.run(); }); }

    @Override public Bitmap tileOf(String pkg) {
        int i = indexOf(pkg);
        return i < 0 ? null : ((App) tiles.get(i).getTag()).tile;
    }

    @Override public String labelOf(String pkg) {
        int i = indexOf(pkg);
        return i < 0 ? "" : ((App) tiles.get(i).getTag()).label;
    }

    @Override public int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static FrameLayout.LayoutParams at(int x, int y, int w, int h) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h, Gravity.TOP | Gravity.START);
        p.leftMargin = x;
        p.topMargin = y;
        return p;
    }

    /** A QR code on a white card. */
    static final class QrView extends View {
        private final QrCode code;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        QrView(Context c, String text) { super(c); code = QrCode.encodeText(text, QrCode.Ecc.MEDIUM); }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), r = w * 0.09f, m = (w * 0.86f) / code.size, o = w * 0.07f;
            paint.setColor(Color.WHITE);
            c.drawRoundRect(0, 0, w, w, r, r, paint);
            paint.setColor(Color.BLACK);
            for (int y = 0; y < code.size; y++) for (int x = 0; x < code.size; x++) {
                if (code.getModule(x, y)) c.drawRect(o + x * m, o + y * m, o + (x + 1) * m + 0.4f, o + (y + 1) * m + 0.4f, paint);
            }
        }
    }

    /** Generic profile picture: apps can't read the Google account's photo. */
    static final class Avatar extends View {
        private final Paint back = new Paint(Paint.ANTI_ALIAS_FLAG), person = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path circle = new Path();

        Avatar(Context c) {
            super(c);
            setDark(false);
        }

        void setDark(boolean dark) {
            back.setColor(dark ? 0x241C1C1E : 0x33FFFFFF);
            person.setColor(dark ? 0xE61C1C1E : 0xF2FFFFFF);
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            circle.reset();
            circle.addCircle(w / 2f, h / 2f, w / 2f, Path.Direction.CW);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            c.drawCircle(w / 2, w / 2, w / 2, back);
            c.save();
            c.clipPath(circle);
            c.drawCircle(w / 2, w * 0.40f, w * 0.17f, person);
            c.drawOval(w * 0.20f, w * 0.64f, w * 0.80f, w * 1.24f, person);
            c.restore();
        }
    }
}
