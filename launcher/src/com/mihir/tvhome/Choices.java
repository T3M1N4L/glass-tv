package com.mihir.tvhome;

import android.content.SharedPreferences;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** What the row of widgets shows, as chosen on the TV or the web page. */
final class Choices {
    enum Kind {
        WEATHER("Weather", Glyph.Kind.SUN), NEWS("News", Glyph.Kind.NEWS), SPORTS("Sports", Glyph.Kind.BALL), FILMS("Popular Films", Glyph.Kind.FILM),
        CALENDAR("Calendar", Glyph.Kind.CALENDAR), MEMORY("Memory", Glyph.Kind.CHIP), STORAGE("Storage", Glyph.Kind.DISK);

        final String title;
        final Glyph.Kind icon;

        Kind(String title, Glyph.Kind icon) { this.title = title; this.icon = icon; }

        String id() { return name().toLowerCase(Locale.ROOT); }

        static Kind of(String id) { for (Kind k : values()) if (k.id().equals(id)) return k; return null; }
    }

    static final int MOST = 5;   // side by side
    static final String[] UNITS = {"auto", "f", "c"};
    private static final String USUAL = "weather,news,sports,films,memory", LEAGUES = "NFL,NBA,Premier League";

    private final SharedPreferences saved;

    Choices(SharedPreferences saved) { this.saved = saved; }

    // ---------------------------------------------------------------- widgets

    /** Left to right; never empty. */
    List<Kind> widgets() { return known(Arrays.asList(saved.getString("widgets", USUAL).split(","))); }

    private static List<Kind> known(List<String> ids) {
        Set<Kind> all = new LinkedHashSet<>();
        for (String id : ids) { Kind k = Kind.of(id); if (k != null && all.size() < MOST) all.add(k); }
        if (all.isEmpty()) all.add(Kind.WEATHER);
        return new ArrayList<>(all);
    }

    void setWidgets(List<Kind> all) {
        List<String> ids = new ArrayList<>();
        for (Kind k : all) ids.add(k.id());
        saved.edit().putString("widgets", TextUtils.join(",", ids)).apply();
    }

    /** Adds it at the end or takes it away. Returns why it can't, or null. */
    String toggle(Kind k) {
        List<Kind> all = widgets();
        if (all.contains(k)) {
            if (all.size() == 1) return "Keep at least one";
            all.remove(k);
        } else {
            if (all.size() == MOST) return "There’s room for " + MOST + ". Turn one off first";
            all.add(k);
        }
        setWidgets(all);
        return null;
    }

    void move(Kind k, int by) {
        List<Kind> all = widgets();
        int i = all.indexOf(k), to = i + by;
        if (i < 0 || to < 0 || to >= all.size()) return;
        Collections.swap(all, i, to);
        setWidgets(all);
    }

    // ---------------------------------------------------------------- what's in them

    /** "auto" goes by the country. */
    String units() { return saved.getString("units", UNITS[0]); }

    String unitsName() { String u = units(); return u.equals("f") ? "°F" : u.equals("c") ? "°C" : "Automatic"; }

    void nextUnits() { setUnits(UNITS[(Arrays.asList(UNITS).indexOf(units()) + 1) % UNITS.length]); }

    void setUnits(String u) { if (Arrays.asList(UNITS).contains(u)) saved.edit().putString("units", u).apply(); }

    Set<String> leagues() { return new HashSet<>(Arrays.asList(saved.getString("leagues", LEAGUES).split(","))); }

    void setLeague(String name, boolean on) {
        Set<String> s = leagues();
        if (on) s.add(name); else s.remove(name);
        List<String> kept = new ArrayList<>();
        for (String[] l : Feeds.LEAGUES) if (s.contains(l[1])) kept.add(l[1]);
        saved.edit().putString("leagues", TextUtils.join(",", kept)).apply();
    }

    // ---------------------------------------------------------------- Continue Watching

    boolean watching() { return saved.getBoolean("watching", true); }

    void setWatching(boolean on) { saved.edit().putBoolean("watching", on).apply(); }

    /** Apps kept out of the row. */
    Set<String> unwatched() { return new HashSet<>(saved.getStringSet("unwatched", Collections.emptySet())); }

    void setWatched(String pkg, boolean on) {
        Set<String> s = unwatched();
        if (on) s.remove(pkg); else s.add(pkg);
        saved.edit().putStringSet("unwatched", s).apply();
    }

    /** Whether a film's title may be sent to Cinemeta when its app has no picture to give. Off until asked for. */
    boolean findArt() { return saved.getBoolean("findArt", false); }

    void setFindArt(boolean on) { saved.edit().putBoolean("findArt", on).apply(); }

    // ---------------------------------------------------------------- web page

    JSONObject state() throws JSONException {
        JSONArray on = new JSONArray(), kinds = new JSONArray(), leagues = new JSONArray();
        for (Kind k : widgets()) on.put(k.id());
        for (Kind k : Kind.values()) kinds.put(new JSONObject().put("id", k.id()).put("name", k.title));
        Set<String> mine = leagues();
        for (String[] l : Feeds.LEAGUES) leagues.put(new JSONObject().put("name", l[1]).put("on", mine.contains(l[1])));
        return new JSONObject().put("widgets", on).put("kinds", kinds).put("most", MOST).put("leagues", leagues)
                .put("units", units()).put("watching", watching()).put("findArt", findArt());
    }

    /** Takes over whichever of these the page sent. */
    void change(JSONObject o) {
        JSONArray w = o.optJSONArray("widgets");
        if (w != null) {
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < w.length(); i++) ids.add(w.optString(i));
            setWidgets(known(ids));
        }
        if (o.has("units")) setUnits(o.optString("units"));
        if (o.has("watching")) setWatching(o.optBoolean("watching"));
        if (o.has("findArt")) setFindArt(o.optBoolean("findArt"));
        if (o.has("league")) setLeague(o.optString("league"), o.optBoolean("on"));
        if (o.has("app")) setWatched(o.optString("app"), o.optBoolean("on"));
    }
}
