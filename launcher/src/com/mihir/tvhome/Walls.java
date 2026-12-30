package com.mihir.tvhome;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The wallpapers: those added from a phone ("own/..."), then the ones that came with the app. */
final class Walls {
    private Walls() { }

    static File own(Context c) { return new File(c.getFilesDir(), "wallpapers"); }

    static String[] list(Context c) {
        List<String> all = new ArrayList<>();
        String[] own = own(c).list();
        if (own != null) { Arrays.sort(own); for (String n : own) all.add("own/" + n); }
        try { all.addAll(Arrays.asList(c.getAssets().list("wallpapers"))); } catch (IOException ignored) { }
        return all.toArray(new String[0]);
    }

    static InputStream open(Context c, String name) throws IOException {
        return name.startsWith("own/") ? new FileInputStream(new File(own(c), name.substring(4))) : c.getAssets().open("wallpapers/" + name);
    }

    // ---------------------------------------------------------------- whose turn it is

    static final long EACH_MS = 60 * 60 * 1000;   // an hour, on the home screen and the screen saver alike

    private static SharedPreferences saved(Context c) { return c.getSharedPreferences("MainActivity", Context.MODE_PRIVATE); }

    /** The one to show now; moves on when its hour is up. */
    static String now(Context c, String[] all) {
        SharedPreferences p = saved(c);
        long at = p.getLong("wallpaperAt", 0), since = System.currentTimeMillis() - at;
        if (at == 0 || since < 0 || since >= EACH_MS) next(c, all);
        return all[Math.floorMod(p.getInt("wallpaper", 0), all.length)];
    }

    static void next(Context c, String[] all) { choose(c, (saved(c).getInt("wallpaper", -1) + 1) % all.length); }

    static void choose(Context c, int i) { saved(c).edit().putInt("wallpaper", i).putLong("wallpaperAt", System.currentTimeMillis()).apply(); }

    /** Until the next one's turn. */
    static long left(Context c) { return Math.max(1000, Math.min(EACH_MS, saved(c).getLong("wallpaperAt", 0) + EACH_MS - System.currentTimeMillis())); }
}
