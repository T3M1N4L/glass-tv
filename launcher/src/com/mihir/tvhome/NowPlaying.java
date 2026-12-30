package com.mihir.tvhome;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * What's playing in other apps, and their notifications.
 *
 * Android only tells an app about either if it holds notification access, which needs a service like
 * this one. Notifications are read only while their list is open, and never stored or sent anywhere.
 * The install script grants the access; without it the home screen simply has neither.
 */
public final class NowPlaying extends NotificationListenerService {
    private static volatile NowPlaying connected;

    @Override public void onListenerConnected() { connected = this; }

    @Override public void onListenerDisconnected() { connected = null; }

    static final class Notice { String key, pkg, title, text; }

    /** What a person would want to see: not players, ongoing services or empty group headers. */
    static List<Notice> notices() {
        List<Notice> all = new ArrayList<>();
        NowPlaying n = connected;
        if (n == null) return all;
        try {
            for (StatusBarNotification s : n.getActiveNotifications()) {
                Notification x = s.getNotification();
                if (!s.isClearable() || (x.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || Notification.CATEGORY_TRANSPORT.equals(x.category)) continue;
                CharSequence title = x.extras.getCharSequence(Notification.EXTRA_TITLE), text = x.extras.getCharSequence(Notification.EXTRA_TEXT);
                if (TextUtils.isEmpty(title)) continue;
                Notice o = new Notice();
                o.key = s.getKey(); o.pkg = s.getPackageName(); o.title = title.toString(); o.text = text == null ? "" : text.toString();
                all.add(o);
            }
        } catch (RuntimeException ignored) { }   // access was just taken away
        return all;
    }

    static void dismiss(String key) {
        NowPlaying n = connected;
        if (n != null) n.cancelNotification(key);
    }

    /** One app's playback at a moment in time. */
    static final class Track {
        String pkg, title, artist;
        Bitmap art;
        boolean playing;
        long duration, position, updated;
        float speed;
        MediaController controller;

        long positionNow() {
            long p = playing ? position + (long) ((SystemClock.elapsedRealtime() - updated) * speed) : position;
            return Math.max(0, duration > 0 ? Math.min(duration, p) : p);
        }

        boolean can(long action) {
            PlaybackState s = controller.getPlaybackState();
            return s != null && (s.getActions() & action) != 0;
        }
    }

    /** Follows the most relevant session while started, and reports every change on the main thread. */
    static final class Watcher {
        interface Listener { void onTrack(Track t); }

        private static final long FORGET_PAUSED_MS = 30 * 60 * 1000;
        private static final int ART = 224;   // pixels; twice the largest place it goes

        private final Context context;
        private final MediaSessionManager manager;
        private final ComponentName access;
        private final Listener listener;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final List<MediaController> followed = new ArrayList<>();
        private boolean started;
        private String last;   // package that played most recently
        private Track track;

        private final MediaSessionManager.OnActiveSessionsChangedListener sessions = this::follow;
        private final Runnable update = this::update;
        private final MediaController.Callback changes = new MediaController.Callback() {
            @Override public void onPlaybackStateChanged(PlaybackState s) { soon(); }
            @Override public void onMetadataChanged(MediaMetadata m) { soon(); }
            @Override public void onSessionDestroyed() { soon(); }
        };

        Watcher(Context c, Listener l) {
            context = c;
            listener = l;
            manager = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            access = new ComponentName(c, NowPlaying.class);
        }

        Track track() { return track; }

        void start() {
            if (started || manager == null) return;
            try {
                manager.addOnActiveSessionsChangedListener(sessions, access, handler);
                started = true;
                follow(manager.getActiveSessions(access));
            } catch (SecurityException e) {   // no notification access
                started = false;
            }
        }

        void stop() {
            handler.removeCallbacks(update);
            if (!started) return;
            started = false;
            manager.removeOnActiveSessionsChangedListener(sessions);
            unfollow();
        }

        private void unfollow() {
            for (MediaController c : followed) c.unregisterCallback(changes);
            followed.clear();
        }

        private void follow(List<MediaController> active) {
            unfollow();
            if (active != null) for (MediaController c : active) {
                if (context.getPackageName().equals(c.getPackageName())) continue;
                c.registerCallback(changes, handler);
                followed.add(c);
            }
            update();
        }

        /** Apps send bursts of changes when a song starts; answer them once. */
        private void soon() {
            handler.removeCallbacks(update);
            handler.postDelayed(update, 60);
        }

        private void update() {
            Track best = pick(followed);
            if (best != null && best.playing) last = best.pkg;
            if (best != null && best.art != null) best.art = small(best.art, track);
            track = best;
            listener.onTrack(best);
        }

        private Track pick(List<MediaController> from) {
            Track best = null;
            for (MediaController c : from) {
                Track t = context.getPackageName().equals(c.getPackageName()) ? null : read(c);
                if (t != null && (best == null || rank(t) > rank(best))) best = t;
            }
            return best;
        }

        /** What's on right now, even while not started, and with its picture at full size. For the remote. */
        Track current() {
            if (manager == null) return null;
            try { return pick(manager.getActiveSessions(access)); } catch (SecurityException e) { return null; }
        }

        /** Apps hand over a fresh large copy on every change. Keep one no bigger than it's shown, and the same one. */
        private static Bitmap small(Bitmap b, Track old) {
            float k = ART / (float) Math.max(b.getWidth(), b.getHeight());
            if (k < 1f) b = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)), Math.max(1, Math.round(b.getHeight() * k)), true);
            return old != null && old.art != null && b.sameAs(old.art) ? old.art : b;
        }

        private int rank(Track t) { return (t.playing ? 2 : 0) + (t.pkg.equals(last) ? 1 : 0); }

        private static Track read(MediaController c) {
            PlaybackState s = c.getPlaybackState();
            MediaMetadata m = c.getMetadata();
            if (s == null || m == null) return null;
            int st = s.getState();
            boolean playing = st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING;
            if (!playing && st != PlaybackState.STATE_PAUSED) return null;
            Track t = new Track();
            t.title = first(m, MediaMetadata.METADATA_KEY_DISPLAY_TITLE, MediaMetadata.METADATA_KEY_TITLE);
            if (t.title == null) return null;
            t.updated = s.getLastPositionUpdateTime();
            if (!playing && t.updated > 0 && SystemClock.elapsedRealtime() - t.updated > FORGET_PAUSED_MS) return null;
            t.artist = first(m, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM_ARTIST,
                    MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            t.pkg = c.getPackageName();
            t.playing = playing;
            t.duration = m.getLong(MediaMetadata.METADATA_KEY_DURATION);
            t.position = Math.max(0, s.getPosition());
            t.speed = st == PlaybackState.STATE_PLAYING ? s.getPlaybackSpeed() : 0f;
            t.controller = c;
            for (String k : new String[]{MediaMetadata.METADATA_KEY_ALBUM_ART, MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_DISPLAY_ICON}) {
                t.art = m.getBitmap(k);
                if (t.art != null) break;
            }
            return t;
        }

        private static String first(MediaMetadata m, String... keys) {
            for (String k : keys) {
                CharSequence v = m.getText(k);
                if (!TextUtils.isEmpty(v) && !v.toString().trim().isEmpty()) return v.toString().trim();
            }
            return null;
        }
    }
}
