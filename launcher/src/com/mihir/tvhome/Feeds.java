package com.mihir.tvhome;

import android.content.Context;
import android.net.Uri;
import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.StringReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the widgets show. All of it is public and needs no account or key: Open-Meteo for weather,
 * GeoJS to guess the town from the internet address, Google News, ESPN scoreboards, and Cinemeta for
 * popular films. Nothing about this TV is sent beyond what any web request reveals, except that a
 * half-watched film's title goes to Cinemeta if "Find Missing Artwork" is turned on.
 */
final class Feeds {
    static final class Line { String left, right, link; Line(String l, String r) { left = l; right = r; } }

    static final class Card { String big, small; final List<Line> lines = new ArrayList<>(); }

    interface Ready { void got(Card c); }

    private static final long MIN = 60_000L;

    private Feeds() { }

    // ---------------------------------------------------------------- weather

    /** @param units "f", "c", or "auto" to go by the country */
    static void weather(Context c, String units, Ready then) {
        Net.text(c, "https://get.geojs.io/v1/ip/geo.json", 24 * 60 * MIN, where -> {
            try {
                JSONObject p = new JSONObject(where == null ? "" : where);
                String town = p.optString("city", "");
                boolean f = units.equals("auto") ? "US".equals(p.optString("country_code")) : units.equals("f");
                // Two decimals is about a kilometre: plenty for weather.
                String url = String.format(Locale.ROOT, "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f"
                        + "&current=temperature_2m,weather_code&daily=weather_code,temperature_2m_max,temperature_2m_min"
                        + "&timezone=auto&forecast_days=6%s", p.getDouble("latitude"), p.getDouble("longitude"), f ? "&temperature_unit=fahrenheit" : "");
                Net.text(c, url, 15 * MIN, s -> then.got(parseWeather(s, town)));
            } catch (JSONException e) {
                then.got(null);
            }
        });
    }

    static Card parseWeather(String s, String town) {
        try {
            JSONObject o = new JSONObject(s), now = o.getJSONObject("current"), d = o.getJSONObject("daily");
            JSONArray max = d.getJSONArray("temperature_2m_max"), min = d.getJSONArray("temperature_2m_min");
            Card c = new Card();
            c.big = Math.round(now.getDouble("temperature_2m")) + "°";
            c.small = sky(now.getInt("weather_code")) + (town.isEmpty() ? "" : " in " + town);
            SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT), out = new SimpleDateFormat("EEEE", Locale.getDefault());
            for (int i = 0; i < max.length(); i++) {
                String day = i == 0 ? "Today" : out.format(in.parse(d.getJSONArray("time").getString(i)));
                c.lines.add(new Line(day + "  ·  " + sky(d.getJSONArray("weather_code").getInt(i)),
                        Math.round(min.getDouble(i)) + "° – " + Math.round(max.getDouble(i)) + "°"));
            }
            return c;
        } catch (Exception e) {
            return null;
        }
    }

    /** WMO weather codes. */
    static String sky(int code) {
        if (code == 0) return "Clear";
        if (code <= 2) return "Partly cloudy";
        if (code == 3) return "Cloudy";
        if (code <= 48) return "Fog";
        if (code <= 57) return "Drizzle";
        if (code <= 67) return "Rain";
        if (code <= 77) return "Snow";
        if (code <= 82) return "Showers";
        if (code <= 86) return "Snow showers";
        return "Thunderstorms";
    }

    // ---------------------------------------------------------------- news

    static void news(Context c, Ready then) {
        Locale l = Locale.getDefault();
        String country = l.getCountry().isEmpty() ? "US" : l.getCountry(), lang = l.getLanguage();
        Net.parsed(c, new String[]{"https://news.google.com/rss?hl=" + lang + "-" + country + "&gl=" + country + "&ceid=" + country + ":" + lang},
                15 * MIN, s -> parseNews(s[0]), then::got);
    }

    static Card parseNews(String s) {
        if (s == null) return null;
        try {
            XmlPullParser x = Xml.newPullParser();
            x.setInput(new StringReader(s));
            Card c = new Card();
            boolean item = false;
            for (int t = x.next(); t != XmlPullParser.END_DOCUMENT && c.lines.size() < 8; t = x.next()) {
                if (t == XmlPullParser.START_TAG && "item".equals(x.getName())) item = true;
                else if (t == XmlPullParser.END_TAG && "item".equals(x.getName())) item = false;
                else if (item && t == XmlPullParser.START_TAG && "title".equals(x.getName())) {
                    String line = x.nextText().trim();
                    int cut = line.lastIndexOf(" - ");   // "Headline - Publisher"
                    c.lines.add(cut > 0 ? new Line(line.substring(0, cut), line.substring(cut + 3)) : new Line(line, ""));
                }
            }
            if (c.lines.isEmpty()) return null;
            c.small = c.lines.get(0).left;
            return c;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- sports

    static final String[][] LEAGUES = {{"football/nfl", "NFL"}, {"basketball/nba", "NBA"}, {"baseball/mlb", "MLB"}, {"hockey/nhl", "NHL"},
            {"football/college-football", "College Football"}, {"soccer/eng.1", "Premier League"}, {"soccer/uefa.champions", "Champions League"},
            {"soccer/esp.1", "La Liga"}, {"soccer/usa.1", "MLS"}};

    /** @param wanted names from LEAGUES */
    static void sports(Context c, Set<String> wanted, Ready then) {
        String[] urls = new String[LEAGUES.length];   // the rest stay null, and are never asked for
        for (int i = 0; i < urls.length; i++) if (wanted.contains(LEAGUES[i][1])) urls[i] = "https://site.api.espn.com/apis/site/v2/sports/" + LEAGUES[i][0] + "/scoreboard";
        Net.parsed(c, urls, MIN, Feeds::parseSports, then::got);
    }

    private static final class Game { String teams, when, league; int rank; long at; }

    /** Live games first, then the next to start, then the latest finals. */
    static Card parseSports(String[] boards) {
        List<Game> games = new ArrayList<>();
        SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm'Z'", Locale.ROOT), out = new SimpleDateFormat("EEE h:mm a", Locale.getDefault());
        in.setTimeZone(TimeZone.getTimeZone("UTC"));
        for (int b = 0; b < boards.length; b++) {
            if (boards[b] == null) continue;
            try {
                JSONArray ev = new JSONObject(boards[b]).getJSONArray("events");
                for (int i = 0; i < ev.length(); i++) {
                    JSONObject k = ev.getJSONObject(i).getJSONArray("competitions").getJSONObject(0), st = k.getJSONObject("status").getJSONObject("type");
                    JSONObject one = k.getJSONArray("competitors").getJSONObject(0), two = k.getJSONArray("competitors").getJSONObject(1);
                    JSONObject home = "home".equals(one.optString("homeAway")) ? one : two, away = home == one ? two : one;
                    String h = home.getJSONObject("team").getString("abbreviation"), a = away.getJSONObject("team").getString("abbreviation"), state = st.getString("state");
                    Game g = new Game();
                    Date at = in.parse(ev.getJSONObject(i).getString("date"));
                    g.league = LEAGUES[b][1];
                    g.rank = "in".equals(state) ? 0 : "pre".equals(state) ? 1 : 2;
                    g.at = g.rank == 2 ? -at.getTime() : at.getTime();
                    g.teams = g.rank == 1 ? a + " at " + h : a + " " + away.optString("score") + " \u2013 " + home.optString("score") + " " + h;
                    g.when = g.rank == 1 ? out.format(at) : st.optString("shortDetail");
                    games.add(g);
                }
            } catch (Exception ignored) { }   // that league is missing today
        }
        if (games.isEmpty()) return null;
        Collections.sort(games, (x, y) -> x.rank != y.rank ? x.rank - y.rank : Long.compare(x.at, y.at));
        Card c = new Card();
        c.big = games.get(0).teams;
        c.small = games.get(0).league + "  ·  " + games.get(0).when;
        for (Game g : games.subList(0, Math.min(8, games.size()))) c.lines.add(new Line(g.teams, g.league + "  ·  " + g.when));
        return c;
    }

    // ---------------------------------------------------------------- films

    static void films(Context c, Ready then) {
        Net.parsed(c, new String[]{"https://v3-cinemeta.strem.io/catalog/movie/top.json"}, 12 * 60 * MIN, s -> parseFilms(s[0]), then::got);
    }

    /**
     * Looks for a picture of a film by name. Servers at home often put their own words in front, as in
     * "Movie Hub Superman", so words are dropped from the start until one matches exactly; then the
     * year has to agree too. Answers null if nothing certainly fits.
     */
    static void still(Context c, String title, int year, Consumer<String> then) {
        String clean = title.replaceAll("\\([^)]*\\)|\\[[^]]*\\]", " ").trim().replaceAll("\\s+", " ");
        if (clean.isEmpty()) then.accept(null); else still(c, clean, year, true, then);
    }

    private static void still(Context c, String name, int year, boolean whole, Consumer<String> then) {
        String end = "/top/search=" + Uri.encode(name) + ".json", from = "https://v3-cinemeta.strem.io/catalog/";
        Net.parsed(c, new String[]{from + "movie" + end, from + "series" + end}, 7L * 24 * 60 * MIN, s -> {
            String found = match(s[0], name, year, !whole);
            return found != null ? found : match(s[1], name, year, !whole);
        }, found -> {
            int cut = name.indexOf(' ');
            if (found != null || cut < 0 || year == 0) then.accept(found);
            else still(c, name.substring(cut + 1), year, false, then);
        });
    }

    /** @param strict for part of a title, when the year must be known and right */
    static String match(String s, String name, int year, boolean strict) {
        try {
            JSONArray m = new JSONObject(s).getJSONArray("metas");
            for (int i = 0; i < m.length(); i++) {
                JSONObject f = m.getJSONObject(i);
                if (!plain(f.optString("name")).equals(plain(name))) continue;
                Matcher y = Pattern.compile("^\\d{4}").matcher(f.optString("releaseInfo"));
                int made = y.find() ? Integer.parseInt(y.group()) : 0;
                if (year > 0 && made > 0 ? Math.abs(year - made) > (strict ? 0 : 1) : strict) continue;
                String id = f.optString("id");
                if (id.matches("tt\\d+")) return "https://images.metahub.space/background/medium/" + id + "/img";
            }
        } catch (Exception ignored) { }   // no answer, or not one we understand
        return null;
    }

    private static String plain(String s) { return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", ""); }

    static Card parseFilms(String s) {
        try {
            JSONArray m = new JSONObject(s).getJSONArray("metas");
            Card c = new Card();
            for (int i = 0; i < m.length() && c.lines.size() < 8; i++) {
                JSONObject f = m.getJSONObject(i);
                String stars = f.optString("imdbRating", "");
                Line l = new Line(f.getString("name"), (stars.isEmpty() ? "" : "★ " + stars + "  ·  ") + f.optString("releaseInfo", ""));
                l.link = f.getString("name") + " trailer";
                c.lines.add(l);
            }
            if (c.lines.isEmpty()) return null;
            c.small = c.lines.get(0).left;
            return c;
        } catch (Exception e) {
            return null;
        }
    }
}
