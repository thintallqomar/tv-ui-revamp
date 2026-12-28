package tv.lounge.home;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * Lounge's way to send keys, taps and scrolls to every app, not only the ones that describe
 * themselves to the accessibility service. It connects to the TV's own debugging service
 * (127.0.0.1:5555) with Lounge's own key and starts the input helper (Injector) as the shell
 * user, then talks to it over that one stream. The first time, the TV asks once to allow
 * Lounge's key ("Allow USB debugging?"); until it is allowed every call returns false and
 * the caller uses the accessibility way. Calls may come from any thread except the main one.
 */
final class Helper {

    private Helper() { }

    private static final String TAG = "Lounge";
    private static final int CONNECT_MS = 5000;
    private static final int APPROVAL_MS = 5 * 60_000;     // how long the approval box may stay up
    private static final long RETRY_UNKNOWN_MS = 30 * 60_000; // key not allowed: try again (no box) after this
    private static final long OFFER_GAP_MS = 24 * 3_600_000L; // the box is shown at most once a day ...
    private static final int MAX_OFFERS = 3;                 // ... and at most three times ever
    private static final int START_MS = 15_000;            // app_process takes about 2 s here
    private static final int WRITE_MS = 1000;
    private static final int ANSWER_MS = 1500;
    // It costs about 30 MB on this 1 GB TV, so it runs only while the phone remote is in use.
    private static final long IDLE_MS = 5 * 60_000;
    private static volatile long lastUse;
    private static final Object wake = new Object();

    private static Thread loop;
    private static volatile AdbClient client;
    private static volatile AdbClient.Stream stream;
    private static final Object io = new Object();      // one command at a time on the stream
    private static final StringBuilder pending = new StringBuilder();

    /** What became of a command. */
    private static final int DONE = 0, REFUSED = 1, NOT_SENT = 2, UNKNOWN = 3;

    /** Starts the background connection once. Needs the user unlocked (the key is a saved file). */
    static synchronized void start(Context c) {
        if (loop != null) return;
        Context app = c.getApplicationContext();
        loop = new Thread(() -> run(app), "lounge-helper");
        loop.setDaemon(true);
        loop.start();
    }

    static boolean ready() { AdbClient.Stream s = stream; return s != null && !s.isEnded(); }

    // True means the caller must not also try its own way: the command ran, or may have run
    // (an answer came too late), so a second try could press twice.
    static boolean key(int code) { return taken(send("key " + code)); }

    static boolean tap(int x, int y) { return taken(send("tap " + x + " " + y)); }

    static boolean wheel(int x, int y, float dx, float dy) { return taken(send("wheel " + x + " " + y + " " + dx + " " + dy)); }

    /** The power menu: "off" or "restart". Waits up to waitMs for the helper to start first. */
    static boolean power(String what, long waitMs) { return whenReady("power " + what, waitMs); }

    /**
     * Makes Lounge the TV's Home again. The stock launcher is switched off, so if Android ever
     * drops Lounge as Home (a force-stop does) there is no other Home to fall back to.
     */
    static boolean home(long waitMs) { return send(waitMs, "home", HOME_ANSWER_MS) == DONE; }

    // Setting Home goes through the role service and can take seconds on this 1 GB TV.
    private static final int HOME_ANSWER_MS = 12_000;

    private static boolean whenReady(String command, long waitMs) { return taken(send(waitMs, command, ANSWER_MS)); }

    private static int send(long waitMs, String command, int answerMs) {
        wanted();
        long end = android.os.SystemClock.elapsedRealtime() + waitMs;
        while (!ready() && android.os.SystemClock.elapsedRealtime() < end) {
            try { Thread.sleep(200); } catch (InterruptedException e) { return NOT_SENT; }
        }
        return send(command, answerMs);
    }

    private static int send(String command) { return send(command, ANSWER_MS); }

    private static boolean taken(int r) { return r == DONE || r == UNKNOWN; }

    // ------------------------------------------------------------------ talking

    /** The phone remote is in use: start the helper if it isn't running (ready in about 3 s). */
    static void wanted() {
        lastUse = android.os.SystemClock.elapsedRealtime();
        synchronized (wake) { wake.notifyAll(); }
    }

    private static boolean idle() { return android.os.SystemClock.elapsedRealtime() - lastUse > IDLE_MS; }

    private static int send(String command, int answerMs) {
        wanted();
        if (!ready()) return NOT_SENT; // without waiting for the lock
        synchronized (io) {
            AdbClient.Stream s = stream;
            if (s == null || s.isEnded()) return NOT_SENT;
            try {
                s.write((command + "\n").getBytes(StandardCharsets.UTF_8), WRITE_MS);
            } catch (IOException e) {
                drop("write failed: " + e.getMessage());
                return UNKNOWN; // the bytes went out; only the TV's receipt is missing
            }
            try {
                String answer = line(s, answerMs);
                if (answer == null) { drop("no answer to " + command.split(" ")[0]); return UNKNOWN; }
                return answer.equals("ok") ? DONE : REFUSED;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return UNKNOWN;
            }
        }
    }

    /** The next line from the helper, or null after ms (or once the stream has ended). */
    private static String line(AdbClient.Stream s, int ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (true) {
            int nl = pending.indexOf("\n");
            if (nl >= 0) {
                String l = pending.substring(0, nl).trim();
                pending.delete(0, nl + 1);
                return l;
            }
            long left = end - System.currentTimeMillis();
            if (left <= 0) return null;
            byte[] b = s.read((int) left);
            if (b == null) {
                if (s.isEnded()) return null;
                continue;
            }
            pending.append(new String(b, StandardCharsets.UTF_8));
        }
    }

    private static void drop(String why) {
        AdbClient.Stream s = stream;
        AdbClient c = client;
        stream = null;
        client = null;
        if (s == null && c == null) return;
        Log.w(TAG, "helper: stopped, " + why);
        if (s != null) s.close();
        if (c != null) c.close();
    }

    // ------------------------------------------------------------------ connecting

    private static void run(Context c) {
        long wait = 2000;
        while (true) {
            try {
                synchronized (wake) { while (idle()) wake.wait(); } // nothing to do until the remote is used
            } catch (InterruptedException e) {
                return;
            }
            long next = wait;
            AdbClient a = null;
            try {
                KeyPair key = key(c);
                a = new AdbClient("127.0.0.1", 5555, key, "lounge@tv");
                boolean offer = mayOffer(c);
                if (offer) noteOffer(c); // saved before the box shows, so a restart can't show it again
                AdbClient.Result r = a.connect(CONNECT_MS, APPROVAL_MS, offer);
                if (r == AdbClient.Result.OK) {
                    if (launch(c, a)) {
                        a = null; // the stream owns it now
                        wait = 2000;
                        while (ready() && !idle()) Thread.sleep(2000);
                        drop(idle() ? "idle, stopped to free memory" : "stream ended");
                        next = 2000;
                    } else {
                        next = wait;
                        wait = Math.min(60_000, wait * 2);
                    }
                } else if (r == AdbClient.Result.NEEDS_APPROVAL) {
                    Log.i(TAG, "helper: Lounge's key isn't allowed on this TV" + (offer ? " (asked)" : ""));
                    next = RETRY_UNKNOWN_MS;
                } else {
                    Log.i(TAG, "helper: no debugging connection, next try in " + wait / 1000 + " s");
                    next = wait;
                    wait = Math.min(60_000, wait * 2);
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                Log.w(TAG, "helper: " + e);
                next = wait;
                wait = Math.min(60_000, wait * 2);
            } finally {
                if (a != null) a.close();
            }
            try { Thread.sleep(next); } catch (InterruptedException e) { return; }
        }
    }

    private static android.content.SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("home", Context.MODE_PRIVATE);
    }

    private static boolean mayOffer(Context c) {
        android.content.SharedPreferences p = prefs(c);
        long last = p.getLong("helper_offer_at", 0);
        long now = System.currentTimeMillis();
        return p.getInt("helper_offers", 0) < MAX_OFFERS && (last == 0 || now - last >= OFFER_GAP_MS || now < last);
    }

    private static void noteOffer(Context c) {
        android.content.SharedPreferences p = prefs(c);
        p.edit().putInt("helper_offers", p.getInt("helper_offers", 0) + 1)
                .putLong("helper_offer_at", System.currentTimeMillis()).commit();
    }

    /** Starts Injector from Lounge's own APK and waits for its "ready" (no lock held meanwhile). */
    private static boolean launch(Context c, AdbClient a) throws IOException, InterruptedException {
        String apk = c.getApplicationInfo().sourceDir;
        if (apk == null || !apk.matches("[A-Za-z0-9_./=~+-]+")) { // it goes into a shell line
            Log.w(TAG, "helper: unexpected APK path");
            return false;
        }
        AdbClient.Stream s = a.open("exec:CLASSPATH=" + apk + " exec app_process /system/bin tv.lounge.home.Injector");
        if (s == null) { Log.w(TAG, "helper: the TV refused to start it"); return false; }
        String first;
        synchronized (io) { // nothing else reads yet: stream isn't published
            pending.setLength(0);
            first = line(s, START_MS);
            if ("ready".equals(first)) {
                client = a;
                stream = s;
            }
        }
        if (!"ready".equals(first)) {
            Log.w(TAG, "helper: didn't start (" + first + ")");
            s.close();
            return false;
        }
        Log.i(TAG, "helper: ready");
        return true;
    }

    /** Lounge's own adb key, made on first use and kept in its private files. */
    private static KeyPair key(Context c) throws Exception {
        File dir = new File(c.getFilesDir(), "adb");
        File priv = new File(dir, "key"), pub = new File(dir, "key.pub");
        KeyFactory kf = KeyFactory.getInstance("RSA");
        if (priv.isFile() && pub.isFile()) {
            try {
                return new KeyPair(kf.generatePublic(new X509EncodedKeySpec(Files.readAllBytes(pub.toPath()))),
                        kf.generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(priv.toPath()))));
            } catch (Exception e) {
                Log.w(TAG, "helper: saved key unreadable, making a new one");
            }
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair k = g.generateKeyPair();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("can't make " + dir);
        write(pub, k.getPublic().getEncoded());
        write(priv, k.getPrivate().getEncoded());
        return k;
    }

    private static void write(File f, byte[] b) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(b);
            o.getFD().sync();
        }
        if (!tmp.renameTo(f)) throw new IOException("can't save " + f);
    }
}
