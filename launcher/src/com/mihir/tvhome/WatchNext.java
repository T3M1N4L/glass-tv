package com.mihir.tvhome;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.media.tv.TvContract;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Half-watched films and next episodes that apps publish to Android TV's Watch Next list. */
final class WatchNext {
    String pkg, title, detail, poster, intent;
    float progress;   // 0..1, or -1 if the app doesn't say
    int year;         // 0 if it doesn't say

    /** Newest first. Empty if the apps publish nothing or access wasn't granted. Not for the main thread. */
    static List<WatchNext> load(Context c, Set<String> allowed, int max) {
        List<WatchNext> all = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try (Cursor q = c.getContentResolver().query(TvContract.WatchNextPrograms.CONTENT_URI, null, null, null,
                TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS + " DESC")) {
            while (q != null && q.moveToNext() && all.size() < max) {
                WatchNext w = new WatchNext();
                w.pkg = text(q, "package_name");
                w.title = text(q, TvContract.WatchNextPrograms.COLUMN_TITLE);
                w.intent = text(q, TvContract.WatchNextPrograms.COLUMN_INTENT_URI);
                if (w.pkg == null || w.title == null || !allowed.contains(w.pkg) || !seen.add(w.pkg + w.title)) continue;
                w.detail = text(q, TvContract.WatchNextPrograms.COLUMN_EPISODE_TITLE);
                w.poster = text(q, TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI);
                if (w.poster == null) w.poster = text(q, TvContract.WatchNextPrograms.COLUMN_THUMBNAIL_URI);
                long at = number(q, TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS);
                long of = number(q, TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS);
                w.progress = of > 0 && at > 0 ? Math.min(1f, at / (float) of) : -1f;
                String made = text(q, TvContract.WatchNextPrograms.COLUMN_RELEASE_DATE);
                if (made != null && made.matches("\\d{4}.*")) w.year = Integer.parseInt(made.substring(0, 4));
                all.add(w);
            }
        } catch (RuntimeException ignored) { }   // no access, or a TV without the provider
        return all;
    }

    /** Opens the exact programme, but only ever in the app that published it. */
    Intent open() {
        try {
            Intent i = Intent.parseUri(intent, Intent.URI_INTENT_SCHEME);
            i.setPackage(pkg);
            i.setSelector(null);
            if (i.getComponent() != null && !pkg.equals(i.getComponent().getPackageName())) return null;
            i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return i;
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(Cursor q, String column) {
        int i = q.getColumnIndex(column);
        String s = i < 0 ? null : q.getString(i);
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    private static long number(Cursor q, String column) {
        int i = q.getColumnIndex(column);
        return i < 0 ? 0 : q.getLong(i);
    }
}
