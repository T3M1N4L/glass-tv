package com.mihir.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * The remote: a small web server for phones and computers on the same network.
 *
 * A new one must first enter the six digits shown on the TV; it then keeps a random key, in a cookie and
 * in the page's own storage, and is never asked again.
 * A computer connected by wireless debugging can hand over a code itself; see tools/remote.sh.
 * Requests are refused if they come from outside the local network, name any host but this TV's own
 * address (which stops a hostile web page from reaching in), or lack a header that other sites'
 * pages can't send. It is plain http, as there is no way to get a certificate for a TV at home.
 */
final class Web {
    static final int PORT = 8088;
    private static final int MAX_BODY = 16 * 1024 * 1024, TRIES = 5;
    private static final String PREFS = "web";

    private final MainActivity home;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, byte[]> icons = new HashMap<>();
    private ServerSocket server;
    private ExecutorService pool;
    private String code;     // what a new phone has to enter; null when none is being shown
    private int misses;

    Web(MainActivity home) { this.home = home; }

    // ---------------------------------------------------------------- on and off

    boolean isOn() { return server != null; }

    static boolean wanted(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on", true); }

    boolean start() {
        if (server != null) return true;
        try {
            ServerSocket s = server = new ServerSocket(PORT);
            pool = Executors.newFixedThreadPool(6);
            Thread t = new Thread(() -> {
                while (!s.isClosed()) {
                    try {
                        Socket c = s.accept();
                        pool.execute(() -> serve(c));
                    } catch (IOException | RuntimeException e) {
                        if (!s.isClosed()) Log.w("tvhome", "web", e);
                    }
                }
            }, "web");
            t.setDaemon(true);
            t.start();
            home.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", true).apply();
            return true;
        } catch (IOException e) {
            server = null;
            return false;
        }
    }

    /** @param forget also switches it off for good and forgets every phone */
    void stop(boolean forget) {
        if (server != null) {
            try { server.close(); } catch (IOException ignored) { }
            pool.shutdownNow();
            server = null;
        }
        code = null;
        if (forget) home.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().putBoolean("on", false).apply();
    }

    /** This TV's address on the home network, or null without one. */
    static String address() {
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback() || n.isPointToPoint()) continue;   // point to point is a VPN
                for (InterfaceAddress a : n.getInterfaceAddresses()) {
                    if (a.getAddress() instanceof Inet4Address && a.getAddress().isSiteLocalAddress()) return a.getAddress().getHostAddress();
                }
            }
        } catch (IOException ignored) { }
        return null;
    }

    synchronized String newCode() {
        misses = 0;
        return code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
    }

    synchronized void endCode() { code = null; }

    // ---------------------------------------------------------------- http

    private static final class Refused extends Exception { final int status; Refused(int s, String why) { super(why); status = s; } }

    private static final class Request {
        String method, path;
        final Map<String, String> head = new HashMap<>(), query = new HashMap<>();
        byte[] body = new byte[0];

        JSONObject json() throws Refused {
            try { return new JSONObject(new String(body, StandardCharsets.UTF_8)); } catch (JSONException e) { throw new Refused(400, "Not JSON"); }
        }
    }

    private void serve(Socket s) {
        try (Socket c = s) {
            c.setSoTimeout(15000);
            OutputStream out = c.getOutputStream();
            try {
                InetAddress from = c.getInetAddress();
                if (!from.isSiteLocalAddress() && !from.isLoopbackAddress() && !from.isLinkLocalAddress()) return;
                Request r = read(new BufferedInputStream(c.getInputStream()));
                if (r != null) answer(r, out);
            } catch (Refused e) {
                send(out, e.status, "application/json", new JSONObject(Collections.singletonMap("error", e.getMessage())).toString().getBytes(StandardCharsets.UTF_8), null);
            }
        } catch (IOException | RuntimeException e) {
            Log.d("tvhome", "web: " + e);
        }
    }

    private Request read(InputStream in) throws IOException, Refused {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        for (int c, last = 0; (c = in.read()) >= 0; ) {
            if (c == '\r') continue;
            if (c == '\n' && last == '\n') break;
            raw.write(last = c);
            if (raw.size() > 16384) throw new Refused(431, "Too long");
        }
        String[] lines = raw.toString("ISO-8859-1").split("\n");
        String[] first = lines[0].split(" ");
        if (first.length < 2) return null;
        Request r = new Request();
        r.method = first[0];
        for (int i = 1; i < lines.length; i++) {
            int k = lines[i].indexOf(':');
            if (k > 0) r.head.put(lines[i].substring(0, k).trim().toLowerCase(Locale.ROOT), lines[i].substring(k + 1).trim());
        }
        int q = first[1].indexOf('?');
        r.path = q < 0 ? first[1] : first[1].substring(0, q);
        if (q >= 0) for (String kv : first[1].substring(q + 1).split("&")) {
            int e = kv.indexOf('=');
            try { if (e > 0) r.query.put(kv.substring(0, e), URLDecoder.decode(kv.substring(e + 1), "UTF-8")); }
            catch (IllegalArgumentException x) { throw new Refused(400, "Bad address"); }
        }
        int n;
        try { n = Integer.parseInt(r.head.getOrDefault("content-length", "0")); } catch (NumberFormatException e) { throw new Refused(400, "Bad length"); }
        // Nothing big is taken in before knowing who sends it.
        if (n < 0 || n > (known(r) ? MAX_BODY : 4096)) throw new Refused(413, "Too big");
        r.body = new byte[n];
        for (int at = 0; at < n; ) {
            int got = in.read(r.body, at, n - at);
            if (got < 0) throw new IOException("cut off");
            at += got;
        }
        return r;
    }

    private static void send(OutputStream out, int status, String type, byte[] body, String cookie) throws IOException {
        String head = "HTTP/1.1 " + status + " " + (status == 200 ? "OK" : "No") + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nConnection: close\r\nCache-Control: " + (type.startsWith("image/") ? "private, max-age=3600" : "no-store")
                + "\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\nReferrer-Policy: no-referrer"
                + "\r\nContent-Security-Policy: default-src 'self'; img-src 'self' blob: data:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'"
                + (cookie == null ? "" : "\r\nSet-Cookie: tv=" + cookie + "; Path=/; Max-Age=31536000; HttpOnly; SameSite=Strict") + "\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    // ---------------------------------------------------------------- who is asking

    private static String hash(String s) {
        try {
            StringBuilder b = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))) b.append(String.format("%02x", x));
            return b.toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private boolean known(Request r) {
        for (String c : r.head.getOrDefault("cookie", "").split(";")) {
            c = c.trim();
            if (c.startsWith("tv=") && phones().contains(hash(c.substring(3)))) return true;
        }
        return false;
    }

    private Set<String> phones() { return home.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet("phones", Collections.emptySet()); }

    int phoneCount() { return phones().size(); }

    /** Returns the new phone's key. */
    private synchronized String pair(String entered) throws Refused {
        // Only someone with debugging access can put a code here, and each is good once.
        String handed = Settings.Global.getString(home.getContentResolver(), "tvhome_pair");
        SharedPreferences kept = home.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean fromComputer = handed != null && handed.length() == 6 && handed.equals(entered) && !hash(handed).equals(kept.getString("used", ""));
        if (fromComputer) {
            kept.edit().putString("used", hash(handed)).apply();
            code = entered;
        }
        if (code == null) throw new Refused(403, "On the TV, open Control Center and choose Remote to see a code");
        if (!MessageDigest.isEqual(code.getBytes(StandardCharsets.UTF_8), entered.getBytes(StandardCharsets.UTF_8))) {
            if (++misses >= TRIES) { code = null; home.onMain(home::closePairing); }
            throw new Refused(403, code == null ? "Too many tries. Choose Remote on the TV again" : "That’s not the code on the TV");
        }
        code = null;
        byte[] b = new byte[24];
        random.nextBytes(b);
        String key = android.util.Base64.encodeToString(b, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
        SharedPreferences p = home.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> all = new HashSet<>(phones());
        all.add(hash(key));
        p.edit().putStringSet("phones", all).apply();
        home.onMain(home::phonePaired);
        return key;
    }

    // ---------------------------------------------------------------- answers

    private void answer(Request r, OutputStream out) throws IOException, Refused {
        String host = r.head.getOrDefault("host", "");
        if (!host.equals(address() + ":" + PORT) && !host.equals("127.0.0.1:" + PORT) && !host.equals("localhost:" + PORT)) throw new Refused(421, "Wrong address");
        boolean get = r.method.equals("GET");
        if (get && !r.path.startsWith("/api/")) {
            String f = r.path.equals("/") ? "index.html" : r.path.equals("/app.js") || r.path.equals("/app.css") || r.path.equals("/icon.png") ? r.path.substring(1) : null;
            if (f == null) throw new Refused(404, "Nothing here");
            try (InputStream in = home.getAssets().open("web/" + f)) {
                send(out, 200, f.endsWith("html") ? "text/html; charset=utf-8" : f.endsWith("js") ? "text/javascript; charset=utf-8" : f.endsWith("css") ? "text/css; charset=utf-8" : "image/png", all(in), null);
            }
            return;
        }
        if (!get && !(r.method.equals("POST") && "1".equals(r.head.get("x-tv")))) throw new Refused(405, "Not like that");
        if (!get && r.path.equals("/api/pair")) {
            String key = pair(r.json().optString("code"));
            send(out, 200, "application/json", ("{\"key\":\"" + key + "\"}").getBytes(), key);
            return;
        }
        if (!get && r.path.equals("/api/resume")) {   // the page kept its key but the browser dropped the cookie
            String key = r.json().optString("key");
            if (!phones().contains(hash(key))) throw new Refused(401, "Enter the code on the TV");
            send(out, 200, "application/json", "{}".getBytes(), key);
            return;
        }
        if (!known(r)) throw new Refused(401, "Enter the code on the TV");
        byte[] image = null;
        String json = "{}";
        if (get) switch (r.path) {
            case "/api/state":
                if (r.query.containsKey("typist")) home.onMain(Power::typingElsewhere);
                json = main(home::webState).toString(); break;
            case "/api/icon": image = icon(r.query.getOrDefault("pkg", "")); break;
            case "/api/art": image = png(main(home::webArt), 512); break;
            case "/api/wallpaper": image = home.webWallpaper(r.query.getOrDefault("name", "")); break;
            default: throw new Refused(404, "Nothing here");
        } else if (r.path.equals("/api/upload")) {
            upload(r.body);
        } else {
            JSONObject o = r.json();
            String error = main(() -> home.webDo(r.path.substring(5), o));
            if (error != null) throw new Refused(409, error);
        }
        if (get && !r.path.equals("/api/state")) {
            if (image == null) throw new Refused(404, "No picture");
            send(out, 200, image.length > 1 && (image[0] & 255) == 0xFF ? "image/jpeg" : "image/png", image, null);
        } else {
            send(out, 200, "application/json", json.getBytes(StandardCharsets.UTF_8), null);
        }
    }

    private <T> T main(Callable<T> c) throws Refused {
        FutureTask<T> f = new FutureTask<>(c);
        home.main().post(f);
        try { return f.get(5, TimeUnit.SECONDS); } catch (Exception e) { Log.w("tvhome", "web", e); throw new Refused(503, "The TV is busy"); }
    }

    private byte[] icon(String pkg) throws Refused {
        synchronized (icons) { if (icons.containsKey(pkg)) return icons.get(pkg); }
        byte[] b = png(main(() -> home.tileOf(pkg)), 400);
        synchronized (icons) { if (b != null) icons.put(pkg, b); }
        return b;
    }

    /** After apps change. */
    void forgetIcons() { synchronized (icons) { icons.clear(); } }

    private static byte[] png(Bitmap b, int max) {
        if (b == null) return null;
        if (b.getConfig() == Bitmap.Config.HARDWARE) b = b.copy(Bitmap.Config.ARGB_8888, false);
        if (b.getWidth() > max) b = Bitmap.createScaledBitmap(b, max, max * b.getHeight() / b.getWidth(), true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, out);
        return out.toByteArray();
    }

    /** Pictures are decoded and saved afresh at the TV's size, so only pixels are ever kept. */
    private void upload(byte[] b) throws Refused, IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(b, 0, b.length, o);
        if (o.outWidth < 320 || o.outHeight < 180 || (long) o.outWidth * o.outHeight > 80_000_000L) throw new Refused(415, "That picture can’t be used");
        o.inJustDecodeBounds = false;
        o.inSampleSize = Math.max(1, Integer.highestOneBit(Math.max(1, Math.min(o.outWidth / home.screenW(), o.outHeight / home.screenH()))));
        Bitmap p = BitmapFactory.decodeByteArray(b, 0, b.length, o);
        if (p == null) throw new Refused(415, "That picture can’t be used");
        if (!home.addWallpaper(Scene.cover(p, home.screenW(), home.screenH()))) throw new Refused(507, "There’s no room for more wallpapers");
    }

    static byte[] all(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }

    // ---------------------------------------------------------------- for the TV's own list

    static JSONArray strings(Iterable<String> s) { JSONArray a = new JSONArray(); for (String x : s) a.put(x); return a; }
}
