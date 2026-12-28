package tv.lounge.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A small web page on the home Wi-Fi for sending photos to the TV frame.
 * Open http://<tv address>:8765 on a phone, enter the 4-digit code shown under
 * the frame, choose photos. Uploads without the right code are refused, and
 * repeated wrong codes lock uploads for a minute.
 */
final class PhotoServer {

    static final int PORT = 8765;
    /** The same pages over HTTPS, with the TV's own certificate (HomeTls). */
    static final int TLS_PORT = 8766;
    static final int MAX_PHOTOS = 60;
    static final int MAX_BYTES = 15 * 1024 * 1024;
    static final int MAX_SIDE = 1600;

    interface Listener { void onPhotosChanged(boolean added); }

    /** File names the server writes: 13-digit time stamp plus .jpg. Anything else is refused. */
    private static final java.util.regex.Pattern NAME = java.util.regex.Pattern.compile("\\d{13}\\.jpg");
    private static final int THUMB_SIDE = 360;

    static volatile Listener listener;
    /** Told when a new photo interval is chosen on the phone page. */
    static volatile Runnable intervalChanged;
    /** Told when light, dark or automatic is chosen on the phone page. */
    static volatile Runnable lookChanged;

    /** How often Home's photo changes, in minutes. The phone page offers these. */
    static final int[] INTERVALS = {1, 5, 15, 30, 60};
    static final int DEFAULT_INTERVAL = 5;

    static int intervalMinutes(SharedPreferences prefs) {
        int m = prefs.getInt("slide_min", DEFAULT_INTERVAL);
        for (int ok : INTERVALS) if (ok == m) return m;
        return DEFAULT_INTERVAL;
    }
    /** Empty (no name), or up to 20 letters with spaces, hyphens, apostrophes or full stops. */
    static boolean validName(String s) {
        return s != null && s.length() <= 20 && s.matches("[\\p{L}][\\p{L} .'\\-]*|");
    }

    /** "MM-DD" with a real month and day (29 February allowed). */
    static boolean validBirthday(String s) {
        if (s == null || !s.matches("\\d\\d-\\d\\d")) return false;
        int m = Integer.parseInt(s.substring(0, 2)), d = Integer.parseInt(s.substring(3));
        int[] days = {31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
        return m >= 1 && m <= 12 && d >= 1 && d <= days[m - 1];
    }

    /** True on the birthday saved from the phone page. Not on 28 February when it is 29 February. */
    static boolean isBirthday(SharedPreferences prefs, Calendar today) {
        String b = prefs.getString("birthday", "");
        if (!validBirthday(b)) return false;
        return Integer.parseInt(b.substring(0, 2)) == today.get(Calendar.MONTH) + 1
                && Integer.parseInt(b.substring(3)) == today.get(Calendar.DAY_OF_MONTH);
    }

    private static PhotoServer instance;

    /** Two albums: photos behind Home, and photos for the slideshow (screensaver). */
    static final String HOME = "home", SHOW = "show";

    private final Context app;
    private final File dir, showDir;
    private volatile String code;
    /** A new code no phone has used yet: Home shows it until one connects or the owner closes it. */
    private volatile boolean codeUnused;
    /** Told when the first phone connects with a new code. */
    static volatile Runnable codeUsed;
    // One thread per allowed connection: Safari opens up to 6 at once and may leave some idle,
    // which must never delay a key press. MAX_OPEN caps it.
    private final ExecutorService workers = Executors.newFixedThreadPool(MAX_OPEN);
    /** Open connections; past MAX_OPEN new ones are closed at once, so slow clients cannot pile up. */
    private final java.util.concurrent.Semaphore open = new java.util.concurrent.Semaphore(MAX_OPEN);
    private static final int MAX_OPEN = 12;
    /** Closes HTTPS connections whose handshake is not done 5 s after they arrive. */
    private static final java.util.concurrent.ScheduledExecutorService DEADLINES =
            Executors.newSingleThreadScheduledExecutor((r) -> {
                Thread t = new Thread(r, "lounge-tls-deadline");
                t.setDaemon(true);
                return t;
            });
    /** Wrong codes per phone (by address): a lock that doubles each time, so guessing never pays. */
    private static final class Tries { int wrong, locks; long lockedUntil; }
    private final java.util.Map<String, Tries> tries = new java.util.HashMap<>();

    static synchronized PhotoServer get(Context context) {
        if (instance == null) {
            instance = new PhotoServer(context.getApplicationContext());
            instance.start();
        }
        return instance;
    }

    private PhotoServer(Context app) {
        this.app = app;
        this.dir = new File(app.getFilesDir(), "frame"); // the wallpaper album (its first and only album before)
        this.showDir = new File(app.getFilesDir(), "show");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        //noinspection ResultOfMethodCallIgnored
        showDir.mkdirs();
        SharedPreferences prefs = app.getSharedPreferences("home", Context.MODE_PRIVATE);
        String saved = prefs.getString("frame_code", null);
        if (saved == null) saved = newCode();
        else codeUnused = prefs.getBoolean("code_unused", false);
        code = saved;
    }

    /** Makes and keeps a new code. Every phone, the owner's included, must then type it again. */
    String newCode() { // not synchronized: it must not wait for a photo being saved
        String made;
        do made = String.format(Locale.ROOT, "%04d", new SecureRandom().nextInt(10000)); while (made.equals(code));
        app.getSharedPreferences("home", Context.MODE_PRIVATE).edit()
                .putString("frame_code", made).putBoolean("code_unused", true).apply();
        code = made;
        codeUnused = true;
        return made;
    }

    boolean codeUnused() { return codeUnused; }

    /** From now on the TV never shows this code again; only a new one. */
    void codeSeen() {
        codeUnused = false;
        app.getSharedPreferences("home", Context.MODE_PRIVATE).edit().putBoolean("code_unused", false).apply();
    }

    String code() { return code; }

    /** Which folder an album lives in. Anything but "show" is the wallpaper album. */
    private File dirOf(String album) { return SHOW.equals(album) ? showDir : dir; }

    /** The album a photo file belongs to. */
    static String albumOf(File f) { return "show".equals(f.getParentFile().getName()) ? SHOW : HOME; }

    /** Photos in one album, newest first. */
    List<File> photos(String album) {
        File[] files = dirOf(album).listFiles((d, name) -> name.endsWith(".jpg"));
        List<File> list = files == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(files));
        Collections.sort(list, (a, b) -> b.getName().compareTo(a.getName()));
        return list;
    }

    /** Removes one photo. Returns false for an unknown name. */
    boolean delete(String album, String name) {
        if (name == null || !NAME.matcher(name).matches()) return false;
        File f = new File(dirOf(album), name);
        if (!f.isFile() || !f.delete()) return false;
        notifyChanged(false);
        return true;
    }

    /** The TV's address on the local network, for the caption under the frame. */
    static String address() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        return a.getHostAddress() + ":" + PORT;
                    }
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    private void start() {
        listen(PORT, false);
        listen(TLS_PORT, true);
    }

    /** Accepts on one port. tls: the connection becomes HTTPS in its worker (HomeTls), never here. */
    private void listen(int port, boolean tls) {
        Thread t = new Thread(() -> {
            while (true) {
                try (ServerSocket server = new ServerSocket()) {
                    server.setReuseAddress(true);
                    server.bind(new InetSocketAddress(port));
                    while (true) {
                        Socket s = server.accept();
                        // Home network only: refuse anything that is not a local address.
                        InetAddress from = s.getInetAddress();
                        if (from == null || !(from.isSiteLocalAddress() || from.isLinkLocalAddress() || from.isLoopbackAddress())
                                || !open.tryAcquire()) {
                            try { s.close(); } catch (IOException ignored) { }
                            continue;
                        }
                        workers.execute(() -> { try { handle(s, tls); } finally { open.release(); } });
                    }
                } catch (IOException e) {
                    SystemClock.sleep(5000); // port busy or network down: try again shortly
                }
            }
        }, tls ? "photo-server-tls" : "photo-server");
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------------ HTTP

    /** tls: wrap and finish the handshake here, in the worker, within the same 5 s as a request head. */
    private void handle(Socket s, boolean tls) {
        Socket socket = s;
        if (tls) {
            // The read timeout limits each read only: a client trickling one byte every few seconds
            // could hold the handshake (and a connection slot) for hours. Cut it off at 5 s overall.
            java.util.concurrent.ScheduledFuture<?> cut = DEADLINES.schedule(() -> {
                try { s.close(); } catch (IOException ignored) { }
            }, 5, java.util.concurrent.TimeUnit.SECONDS);
            try {
                s.setSoTimeout(5000);
                javax.net.ssl.SSLSocket t = HomeTls.wrap(app, s);
                socket = t;
                t.startHandshake();
                cut.cancel(false);
            } catch (IOException e) {
                cut.cancel(false);
                android.util.Log.w("Lounge", "https handshake: " + e.getMessage());
                try { socket.close(); } catch (IOException ignored) { }
                try { s.close(); } catch (IOException ignored) { }
                return;
            }
        }
        serve(socket, tls);
    }

    /** Other Lounge pages (the remote at an old address) may read the API: https, a home address, our port. */
    private static final java.util.regex.Pattern LOUNGE_ORIGIN = java.util.regex.Pattern.compile(
            "https://(10\\.\\d{1,3}|172\\.(1[6-9]|2\\d|3[01])|192\\.168)\\.\\d{1,3}\\.\\d{1,3}:" + TLS_PORT);
    /** The Origin allowed to read this response (CORS), or null. Set per request, read by send. */
    private static final ThreadLocal<String> corsOrigin = new ThreadLocal<>();

    /** The TV's IPv4 address as the phone reached it, for links on the setup page. */
    private static String hostFor(Socket socket) {
        InetAddress local = socket.getLocalAddress();
        if (local instanceof Inet4Address) return local.getHostAddress();
        String a = address();
        return a == null ? "" : a.substring(0, a.indexOf(':'));
    }

    private void serve(Socket s, boolean tls) {
        corsOrigin.remove();
        try (Socket socket = s) {
            socket.setSoTimeout(5000);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            String head = readHead(in, SystemClock.elapsedRealtime() + 5000); // the whole head within 5 s
            if (head == null) return;
            socket.setSoTimeout(20000); // a photo upload may take longer
            String from = socket.getInetAddress().getHostAddress();
            String[] lines = head.split("\r\n");
            String[] first = lines[0].split(" ");
            if (first.length < 2) { send(out, 400, "text/plain", bytes("Bad request")); return; }
            String method = first[0];
            String target = first[1];
            String path = target.contains("?") ? target.substring(0, target.indexOf('?')) : target;
            String given = query(target, "code");
            String album = SHOW.equals(query(target, "album")) ? SHOW : HOME;
            int length = 0;
            for (String line : lines) {
                String lower = line.toLowerCase(Locale.ROOT);
                if (lower.startsWith("content-length:")) {
                    try { length = Integer.parseInt(line.substring(15).trim()); } catch (NumberFormatException ignored) { }
                } else if (tls && lower.startsWith("origin:")) {
                    String origin = line.substring(7).trim();
                    if (LOUNGE_ORIGIN.matcher(origin).matches()) corsOrigin.set(origin);
                }
            }

            if (!tls) {
                // Plain HTTP is for setting a phone up only: the setup page, the home certificate,
                // and what that page shows. Every control and photo goes over HTTPS.
                boolean setup = "GET".equals(method)
                        && ("/".equals(path) || "/ca.crt".equals(path) || "/icon.png".equals(path) || "/font.ttf".equals(path));
                if (!setup) {
                    send(out, 404, "text/plain", bytes("Open https://" + hostFor(socket) + ":" + TLS_PORT + "/"));
                    return;
                }
                if ("/".equals(path)) {
                    send(out, 200, "text/html; charset=utf-8", setupPage(hostFor(socket)));
                    return;
                }
            }

            if ("GET".equals(method) && "/".equals(path)) {
                send(out, 200, "text/html; charset=utf-8", page());
                return;
            }
            // Lets the remote at an old address check that a TV it finds is this one. No code needed,
            // and nothing private: the home certificate is public.
            if (tls && "GET".equals(method) && "/api/hello".equals(path)) {
                String fp = HomeTls.fingerprint(app);
                if (fp == null) send(out, 503, "text/plain", bytes("Not ready"));
                else send(out, 200, "application/json", bytes("{\"lounge\":1,\"fp\":\"" + fp + "\"}"));
                return;
            }
            // What the phone needs to keep the page on its home screen, and the TV's typeface.
            // Nothing private, so no code.
            if ("GET".equals(method) && "/manifest.webmanifest".equals(path)) {
                // An iPhone Home Screen app keeps its own storage, apart from Safari, so it would
                // start without the code. With the right code the manifest starts the app with it.
                // (Checked like any other code, so this cannot be used to guess it.)
                String start = given != null && checkCode(socket.getInetAddress().getHostAddress(), given) == 200
                        ? "/?code=" + given : "/";
                send(out, 200, "application/manifest+json", bytes(MANIFEST.replace("\"start_url\":\"/\"", "\"start_url\":\"" + start + "\"")));
                return;
            }
            if ("GET".equals(method) && "/icon.png".equals(path)) {
                send(out, 200, "image/png", appIcon(), true);
                return;
            }
            if ("GET".equals(method) && "/ca.crt".equals(path)) {
                // The home CA's public certificate, for a phone to install and trust. Never a key.
                byte[] ca = HomeTls.caDer(app);
                if (ca == null) send(out, 503, "text/plain", bytes("Not ready"));
                else send(out, 200, "application/x-x509-ca-cert", ca);
                return;
            }
            if ("GET".equals(method) && "/sw.js".equals(path)) {
                // The service worker that keeps the remote on the phone. Checked again on every open.
                send(out, 200, "text/javascript", serviceWorker(), false);
                return;
            }
            if ("GET".equals(method) && "/font.ttf".equals(path)) {
                send(out, 200, "font/ttf", font(), true);
                return;
            }
            boolean get = "GET".equals(method) && ("/list".equals(path) || "/photo".equals(path) || "/settings".equals(path)
                    || "/api/state".equals(path) || "/api/apps".equals(path) || "/api/icon".equals(path) || "/api/inputs".equals(path));
            boolean post = "POST".equals(method)
                    && ("/upload".equals(path) || "/clear".equals(path) || "/delete".equals(path) || "/settings".equals(path)
                    || path.startsWith("/api/"));
            if (!get && !post) {
                send(out, 404, "text/plain", bytes("Not found"));
                return;
            }
            int verdict = checkCode(from, given);
            if (verdict != 200) { send(out, verdict, "text/plain", bytes(verdict == 429 ? "Locked" : "Wrong code")); return; }
            // An action from a phone (not the page's own polling) counts as someone using the TV,
            // so it stays on after a power cut.
            if (post) KeyService.lastKeyAt = android.os.SystemClock.elapsedRealtime();

            if (path.startsWith("/api/")) {
                api(out, method, path, target);
                return;
            }

            if ("/settings".equals(path)) {
                SharedPreferences prefs = app.getSharedPreferences("home", Context.MODE_PRIVATE);
                if ("POST".equals(method)) {
                    String minutes = query(target, "minutes");
                    String birthday = query(target, "birthday");
                    String name = query(target, "name");
                    String look = query(target, "look");
                    if (minutes == null && birthday == null && name == null && look == null) { send(out, 400, "text/plain", bytes("Nothing to set")); return; }
                    // Check every value first, then save them together: a bad one changes nothing.
                    if (look != null && !look.matches("auto|light|dark")) { send(out, 400, "text/plain", bytes("Bad look")); return; }
                    if (name != null) {
                        // For the greeting ("Good morning, Sam"). Kept on the TV only.
                        try { name = java.net.URLDecoder.decode(name, "UTF-8").trim(); } catch (Exception e) { name = null; }
                        if (name == null || !validName(name)) { send(out, 400, "text/plain", bytes("Bad name")); return; }
                    }
                    // "MM-DD", or empty to clear. Kept on the TV only.
                    if (birthday != null && !birthday.isEmpty() && !validBirthday(birthday)) { send(out, 400, "text/plain", bytes("Bad date")); return; }
                    int m = -1;
                    if (minutes != null) {
                        try { m = Integer.parseInt(minutes); } catch (RuntimeException e) { m = -1; }
                        boolean ok = false;
                        for (int allowed : INTERVALS) ok |= allowed == m;
                        if (!ok) { send(out, 400, "text/plain", bytes("Bad interval")); return; }
                    }
                    SharedPreferences.Editor ed = prefs.edit();
                    if (look != null) ed.putString("look_mode", look);
                    if (name != null) ed.putString("name", name);
                    if (birthday != null) ed.putString("birthday", birthday);
                    if (minutes != null) ed.putInt("slide_min", m);
                    ed.apply();
                    Runnable r = look != null ? lookChanged : null;
                    if (r != null) r.run();
                    r = minutes != null ? intervalChanged : null;
                    if (r != null) r.run();
                }
                send(out, 200, "application/json", bytes("{\"minutes\":" + intervalMinutes(prefs)
                        + ",\"birthday\":\"" + prefs.getString("birthday", "")
                        + "\",\"name\":\"" + prefs.getString("name", "") // validName allows no quotes or backslashes
                        + "\",\"look\":\"" + prefs.getString("look_mode", "auto") + "\"}"));
                return;
            }
            if ("/list".equals(path)) {
                StringBuilder json = new StringBuilder("[");
                for (File f : photos(album)) json.append(json.length() > 1 ? "," : "").append('"').append(f.getName()).append('"');
                send(out, 200, "application/json", bytes(json.append(']').toString()));
                return;
            }
            if ("/photo".equals(path)) {
                byte[] thumb = thumbnail(album, query(target, "name"));
                if (thumb == null) send(out, 404, "text/plain", bytes("Not found"));
                else send(out, 200, "image/jpeg", thumb);
                return;
            }
            if ("/delete".equals(path)) {
                boolean ok = delete(album, query(target, "name"));
                send(out, ok ? 200 : 404, "text/plain", bytes(ok ? "Removed" : "Not found"));
                return;
            }
            if ("/clear".equals(path)) {
                for (File f : photos(album)) //noinspection ResultOfMethodCallIgnored
                    f.delete();
                notifyChanged(false);
                send(out, 200, "text/plain", bytes("Cleared"));
                return;
            }
            if (length <= 0 || length > MAX_BYTES) { send(out, 413, "text/plain", bytes("Too large")); return; }
            byte[] body = readBody(in, length);
            if (body == null || !save(album, body)) { send(out, 415, "text/plain", bytes("Not a photo")); return; }
            notifyChanged(true);
            send(out, 200, "text/plain", bytes("Saved"));
        } catch (Throwable ignored) {
            // A dropped phone connection, or a photo too big to decode (OutOfMemoryError),
            // must never take the TV's home screen down with it.
        }
    }

    /** The phone remote (Remote.java). Every reply is JSON. */
    private void api(OutputStream out, String method, String path, String target) throws IOException {
        SharedPreferences prefs = app.getSharedPreferences("home", Context.MODE_PRIVATE);
        String name = path.substring(5);
        if ("GET".equals(method)) {
            switch (name) {
                case "state": // the phone remote is open: have the input helper ready for its first press
                    Helper.wanted();
                    send(out, 200, "application/json", bytes(Remote.state(app, prefs))); return;
                case "apps": send(out, 200, "application/json", bytes(Remote.apps(app))); return;
                case "inputs":
                    if (!TvInputs.available() && app instanceof android.app.Application) {
                        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(1);
                        TvInputs.connect((android.app.Application) app, ready::countDown);
                        try { ready.await(3, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
                    }
                    send(out, 200, "application/json", bytes(Remote.inputs(app)));
                    return;
                case "icon": {
                    byte[] png = Remote.icon(app, query(target, "pkg"));
                    if (png == null) send(out, 404, "text/plain", bytes("Not found"));
                    else send(out, 200, "image/png", png, true);
                    return;
                }
                default: send(out, 404, "text/plain", bytes("Not found")); return;
            }
        }
        boolean ok;
        String extra = "";
        switch (name) {
            case "key": ok = Remote.key(app, String.valueOf(query(target, "k"))); break;
            case "media": ok = Remote.media(app, String.valueOf(query(target, "a"))); break;
            case "volume": ok = Remote.volume(app, String.valueOf(query(target, "a"))); break;
            case "launch": ok = Remote.launch(app, query(target, "pkg")); break;
            case "off": ok = Remote.off(); break;
            case "pointer": ok = Pointer.move(num(query(target, "dx")), num(query(target, "dy"))); break;
            case "tap": ok = Pointer.tap(); break;
            case "scroll": ok = Pointer.scroll(num(query(target, "dx")), num(query(target, "dy"))); break;
            case "input": {
                int id;
                try { id = Integer.parseInt(String.valueOf(query(target, "id"))); } catch (NumberFormatException e) { id = -1; }
                ok = id == Remote.MEDIA_ID ? Remote.openMedia(app, prefs) : id >= 0 && Remote.input(app, prefs, id);
                break;
            }
            case "type": {
                String text = query(target, "text");
                try { text = text == null ? null : java.net.URLDecoder.decode(text, "UTF-8"); } catch (Exception e) { text = null; }
                if (text != null && text.length() > 200) text = text.substring(0, 200);
                String r = Remote.type(text, "1".equals(query(target, "enter")));
                ok = "ok".equals(r);
                extra = ",\"why\":\"" + r + "\"";
                break;
            }
            default: send(out, 404, "text/plain", bytes("Not found")); return;
        }
        send(out, 200, "application/json", bytes("{\"ok\":" + ok + extra + "}"));
    }

    /** A pointer step from the phone, in screen pixels; anything odd counts as 0. */
    private static int num(String s) {
        try { return Math.max(-2000, Math.min(2000, Integer.parseInt(String.valueOf(s)))); } catch (NumberFormatException e) { return 0; }
    }

    private static final String MANIFEST = "{\"name\":\"Lounge\",\"short_name\":\"Lounge\",\"id\":\"/\",\"scope\":\"/\",\"start_url\":\"/\","
            + "\"display\":\"standalone\",\"background_color\":\"#F3F3F5\",\"theme_color\":\"#F3F3F5\","
            // the light look's ground: the iPhone paints the strip behind its clock in this colour
            + "\"icons\":[{\"src\":\"/icon.png\",\"sizes\":\"180x180\",\"type\":\"image/png\"}]}";

    private byte[] iconPng, fontBytes;

    /** Lounge's icon, square and full-bleed, for the phone's home screen (the phone rounds it). */
    private synchronized byte[] appIcon() {
        if (iconPng != null) return iconPng;
        Bitmap b = Bitmap.createBitmap(180, 180, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas cv = new android.graphics.Canvas(b);
        cv.drawColor(0xFF13203A);
        android.graphics.drawable.Drawable d = app.getDrawable(R.drawable.icon);
        if (d != null) { d.setBounds(0, 0, 180, 180); d.draw(cv); }
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, buf);
        b.recycle();
        return iconPng = buf.toByteArray();
    }

    /** The TV's own typeface (Plus Jakarta Sans, OFL), so the phone page matches the screen. */
    private synchronized byte[] font() throws IOException {
        if (fontBytes != null) return fontBytes;
        try (InputStream raw = app.getAssets().open(HomeActivity.FONT)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = raw.read(chunk)) > 0) buf.write(chunk, 0, n);
            return fontBytes = buf.toByteArray();
        }
    }

    /**
     * Counted per phone, so one device guessing cannot lock out another. After 10 wrong codes
     * that phone waits 1 minute, then 2, 4 ... up to an hour, so guessing 4 digits takes weeks.
     */
    private synchronized int checkCode(String from, String given) {
        long now = SystemClock.elapsedRealtime();
        Tries t = tries.get(from);
        if (t != null && now < t.lockedUntil) return 429;
        if (code.equals(given)) {
            tries.remove(from);
            if (codeUnused) {
                codeSeen();
                Runnable r = codeUsed;
                if (r != null) r.run();
            }
            return 200;
        }
        if (t == null) {
            if (tries.size() > 256) tries.clear(); // bounded memory
            tries.put(from, t = new Tries());
        }
        if (++t.wrong >= 10) {
            t.wrong = 0;
            t.lockedUntil = now + Math.min(3_600_000L, 60_000L << Math.min(t.locks, 6));
            t.locks++;
        }
        return 403;
    }

    /** One photo decoded at a time: two big ones together could run the TV out of memory. */
    private synchronized boolean save(String album, byte[] data) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (opts.inSampleSize * 2) >= MAX_SIDE) opts.inSampleSize *= 2;
        Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        if (bmp == null) return false;
        float scale = Math.min(1f, MAX_SIDE / (float) Math.max(bmp.getWidth(), bmp.getHeight()));
        if (scale < 1f) {
            Bitmap scaled = Bitmap.createScaledBitmap(bmp, Math.round(bmp.getWidth() * scale), Math.round(bmp.getHeight() * scale), true);
            if (scaled != bmp) bmp.recycle();
            bmp = scaled;
        }
        String name = String.format(Locale.ROOT, "%013d", System.currentTimeMillis());
        File into = dirOf(album);
        File tmp = new File(into, name + ".tmp");
        try (FileOutputStream fo = new FileOutputStream(tmp)) {
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, fo);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        } finally {
            bmp.recycle();
        }
        if (!tmp.renameTo(new File(into, name + ".jpg"))) return false;
        List<File> all = photos(album);
        for (int i = MAX_PHOTOS; i < all.size(); i++) //noinspection ResultOfMethodCallIgnored
            all.get(i).delete();
        return true;
    }

    private static void notifyChanged(boolean added) {
        Listener l = listener;
        if (l != null) l.onPhotosChanged(added);
    }

    /** A small copy of one photo for the list on the phone page. */
    private byte[] thumbnail(String album, String name) {
        if (name == null || !NAME.matcher(name).matches()) return null;
        File f = new File(dirOf(album), name);
        if (!f.isFile()) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (Math.min(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= THUMB_SIDE) o.inSampleSize *= 2;
        Bitmap bmp = BitmapFactory.decodeFile(f.getPath(), o);
        if (bmp == null) return null;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, 75, buf);
        bmp.recycle();
        return buf.toByteArray();
    }

    private static String readHead(InputStream in, long deadline) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int state = 0;
        while (buf.size() < 16384) {
            if (SystemClock.elapsedRealtime() > deadline) return null; // a byte now and then must not hold a worker
            int b = in.read();
            if (b < 0) return null;
            buf.write(b);
            state = (b == '\r' && (state == 0 || state == 2)) ? state + 1
                    : (b == '\n' && (state == 1 || state == 3)) ? state + 1 : 0;
            if (state == 4) return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
        }
        return null;
    }

    private static byte[] readBody(InputStream in, int length) throws IOException {
        byte[] body = new byte[length];
        int read = 0;
        while (read < length) {
            int n = in.read(body, read, length - read);
            if (n < 0) return null;
            read += n;
        }
        return body;
    }

    private static String query(String target, String key) {
        int q = target.indexOf('?');
        if (q < 0) return null;
        for (String part : target.substring(q + 1).split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(key)) return part.substring(eq + 1);
        }
        return null;
    }

    /** res/raw/sw.js with this build's version, so a new build makes phones refresh their copy. */
    private byte[] serviceWorker() throws IOException {
        long build;
        try { build = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).getLongVersionCode(); }
        catch (Exception e) { build = 0; }
        try (InputStream raw = app.getResources().openRawResource(R.raw.sw)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = raw.read(chunk)) > 0) buf.write(chunk, 0, n);
            return bytes(new String(buf.toByteArray(), StandardCharsets.UTF_8).replace("__BUILD__", String.valueOf(build)));
        }
    }

    /** The HTTP setup page: install the home certificate, check its code, open the secure remote. */
    private byte[] setupPage(String host) throws IOException {
        String fp = HomeTls.shortFingerprint(app);
        String html;
        try (InputStream raw = app.getResources().openRawResource(R.raw.setup)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = raw.read(chunk)) > 0) buf.write(chunk, 0, n);
            html = new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }
        return bytes(html.replace("{{FP}}", fp == null ? "Not ready yet: reload in a moment" : fp)
                .replace("{{HTTPS}}", "https://" + host + ":" + TLS_PORT + "/"));
    }

    private byte[] page() throws IOException {
        try (InputStream raw = app.getResources().openRawResource(R.raw.frame)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = raw.read(chunk)) > 0) buf.write(chunk, 0, n);
            return buf.toByteArray();
        }
    }

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private static void send(OutputStream out, int status, String type, byte[] body) throws IOException {
        send(out, status, type, body, false);
    }

    /** cache: files that never change (icons, the typeface) may be kept by the phone for a day. */
    private static void send(OutputStream out, int status, String type, byte[] body, boolean cache) throws IOException {
        String reason = status == 200 ? "OK" : status == 403 ? "Forbidden" : status == 404 ? "Not Found"
                : status == 400 ? "Bad Request"
                : status == 413 ? "Payload Too Large" : status == 415 ? "Unsupported Media Type"
                : status == 429 ? "Too Many Requests" : status == 503 ? "Service Unavailable" : "Bad Request";
        String head = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + (cache ? "Cache-Control: max-age=86400\r\n" : "Cache-Control: no-store\r\n")
                + (corsOrigin.get() != null ? "Access-Control-Allow-Origin: " + corsOrigin.get() + "\r\nVary: Origin\r\n" : "")
                + "X-Content-Type-Options: nosniff\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }
}
