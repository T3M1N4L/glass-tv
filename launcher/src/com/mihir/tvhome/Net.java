package com.mihir.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.cert.X509Certificate;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;

/** Small https downloads, kept on disk for a while. Answers on the main thread; null means it failed. */
final class Net {
    interface Text { void got(String s); }
    interface Picture { void got(Bitmap b); }

    private static final int MAX_BYTES = 3 * 1024 * 1024;
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    static boolean offline;   // for tests
    private static final Pattern AT_HOME = Pattern.compile("(10|192\\.168|172\\.(1[6-9]|2\\d|3[01]))\\..*");
    private static final Map<String, Long> SILENT = new ConcurrentHashMap<>();   // servers at home that didn't answer, and when

    private Net() { }

    static void text(Context c, String url, long keepMs, Text then) { parsed(c, new String[]{url}, keepMs, s -> s[0], then::got); }

    /** Fetches and reads some pages off the main thread, and hands over what came of them. */
    static <T> void parsed(Context c, String[] urls, long keepMs, Function<String[], T> parse, Consumer<T> then) {
        POOL.execute(() -> {
            String[] s = new String[urls.length];
            for (int i = 0; i < s.length; i++) {
                byte[] b = fetch(c, urls[i], keepMs);
                if (b != null) s[i] = new String(b, StandardCharsets.UTF_8);
            }
            T t = parse.apply(s);
            MAIN.post(() -> then.accept(t));
        });
    }

    static void picture(Context c, String url, int width, Picture then) {
        POOL.execute(() -> {
            byte[] b = fetch(c, url, 7 * 24 * 3600_000L);
            Bitmap p = null;
            if (b != null) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(b, 0, b.length, o);
                o.inJustDecodeBounds = false;
                o.inSampleSize = Math.max(1, Integer.highestOneBit(Math.max(1, o.outWidth / Math.max(1, width))));
                int have = o.outWidth / o.inSampleSize, want = Math.round(1.1f * width);   // it grows a little under focus
                if (have > want) { o.inDensity = have; o.inTargetDensity = want; }
                p = BitmapFactory.decodeByteArray(b, 0, b.length, o);
                if (p != null) p = Scene.hardware(p);
            }
            Bitmap done = p;
            MAIN.post(() -> then.got(done));
        });
    }

    /** Fresh from disk if recent enough, else from the network, else whatever is on disk. */
    private static byte[] fetch(Context c, String url, long keepMs) {
        if (url == null) return null;
        if (url.startsWith("content://") || url.startsWith("android.resource://")) {   // served by another app on the TV
            try (InputStream in = c.getContentResolver().openInputStream(Uri.parse(url))) { return Web.all(in); }
            catch (IOException | RuntimeException e) { return null; }
        }
        File f = new File(c.getCacheDir(), "net-" + Integer.toHexString(url.hashCode()) + "-" + url.length());
        try {
            if (f.exists() && System.currentTimeMillis() - f.lastModified() < keepMs) return Files.readAllBytes(f.toPath());
        } catch (IOException ignored) { }
        try {
            byte[] b = offline ? null : download(url, 3);
            if (b != null) { Files.write(f.toPath(), b); return b; }
        } catch (IOException | RuntimeException ignored) { }
        try { return f.exists() ? Files.readAllBytes(f.toPath()) : null; } catch (IOException e) { return null; }
    }

    private static byte[] download(String url, int hops) throws IOException {
        if (!url.startsWith("https://")) return null;
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        String host = h.getURL().getHost();
        boolean near = AT_HOME.matcher(host).matches();
        // A server that's switched off takes seconds to give up on: ask once for all of its pictures.
        Long since = SILENT.get(host);
        if (since != null && System.currentTimeMillis() - since < 2 * 60_000) return null;
        if (h instanceof HttpsURLConnection && near) {
            // A Plex server at home hands out its bare address, but its (valid) certificate is for a
            // plex.direct name. Accept exactly that, and only on the home network.
            HostnameVerifier usual = ((HttpsURLConnection) h).getHostnameVerifier();
            ((HttpsURLConnection) h).setHostnameVerifier((asked, tls) -> {
                if (usual.verify(asked, tls)) return true;
                try {
                    String name = ((X509Certificate) tls.getPeerCertificates()[0]).getSubjectX500Principal().getName();
                    return name.endsWith(".plex.direct") || name.contains(".plex.direct,");
                } catch (Exception e) {
                    return false;
                }
            });
        }
        h.setConnectTimeout(near ? 3000 : 8000);
        h.setReadTimeout(10000);
        h.setInstanceFollowRedirects(false);
        h.setRequestProperty("User-Agent", "tvhome");
        try {
            try { h.connect(); SILENT.remove(host); }
            catch (IOException e) { if (near) SILENT.put(host, System.currentTimeMillis()); throw e; }
            int code = h.getResponseCode();
            if (code >= 301 && code <= 308 && hops > 0) return download(new URL(new URL(url), h.getHeaderField("Location")).toString(), hops - 1);
            if (code != 200) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            try (InputStream in = h.getInputStream()) {
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    if (out.size() > MAX_BYTES) return null;
                }
            }
            return out.toByteArray();
        } finally {
            h.disconnect();
        }
    }
}
