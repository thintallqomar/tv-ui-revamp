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
    private static final int APPROVAL_MS = 5 * 60_000;   // how long the approval box may stay up
    private static final long APPROVAL_RETRY_MS = 30 * 60_000; // an unanswered box isn't shown again sooner
    private static final int START_MS = 15_000;          // app_process takes about 2 s here
    private static final int ANSWER_MS = 1500;

    private static Thread loop;
    private static volatile AdbClient client;
    private static volatile AdbClient.Stream stream;
    private static final StringBuilder pending = new StringBuilder();

    /** Starts the background connection once. Needs the user unlocked (the key is a saved file). */
    static synchronized void start(Context c) {
        if (loop != null) return;
        Context app = c.getApplicationContext();
        loop = new Thread(() -> run(app), "lounge-helper");
        loop.setDaemon(true);
        loop.start();
    }

    static boolean ready() { return stream != null && !stream.isEnded(); }

    static boolean key(int code) { return send("key " + code); }

    static boolean tap(int x, int y) { return send("tap " + x + " " + y); }

    static boolean wheel(int x, int y, float dx, float dy) { return send("wheel " + x + " " + y + " " + dx + " " + dy); }

    // ------------------------------------------------------------------ talking

    private static synchronized boolean send(String command) {
        AdbClient.Stream s = stream;
        if (s == null || s.isEnded()) return false;
        try {
            s.write((command + "\n").getBytes(StandardCharsets.UTF_8));
            String answer = line(s, ANSWER_MS);
            if (answer == null) { drop("no answer to " + command.split(" ")[0]); return false; }
            return answer.equals("ok");
        } catch (IOException | InterruptedException e) {
            drop("send failed: " + e.getMessage());
            return false;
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

    private static synchronized void drop(String why) {
        if (stream == null && client == null) return;
        Log.w(TAG, "helper: stopped, " + why);
        AdbClient.Stream s = stream;
        AdbClient c = client;
        stream = null;
        client = null;
        pending.setLength(0);
        if (s != null) s.close();
        if (c != null) c.close();
        synchronized (Helper.class) { Helper.class.notifyAll(); }
    }

    // ------------------------------------------------------------------ connecting

    private static void run(Context c) {
        long wait = 2000;
        while (true) {
            long next = wait;
            try {
                KeyPair key = key(c);
                AdbClient a = new AdbClient("127.0.0.1", 5555, key, "lounge@tv");
                AdbClient.Result r = a.connect(CONNECT_MS, APPROVAL_MS);
                if (r == AdbClient.Result.OK) {
                    if (launch(c, a)) {
                        wait = 2000;
                        // Wait here until the stream ends, then connect again.
                        synchronized (Helper.class) {
                            while (ready()) Helper.class.wait(10_000);
                        }
                        drop("stream ended");
                        next = 2000;
                    } else {
                        a.close();
                        next = wait;
                        wait = Math.min(60_000, wait * 2);
                    }
                } else if (r == AdbClient.Result.NEEDS_APPROVAL) {
                    Log.i(TAG, "helper: Lounge's key isn't allowed on this TV yet");
                    next = APPROVAL_RETRY_MS;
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
            }
            try { Thread.sleep(next); } catch (InterruptedException e) { return; }
        }
    }

    /** Starts Injector from Lounge's own APK and waits for its "ready". */
    private static boolean launch(Context c, AdbClient a) throws IOException, InterruptedException {
        String apk = c.getApplicationInfo().sourceDir;
        if (apk == null || !apk.matches("[A-Za-z0-9_./=~+-]+")) { // it goes into a shell line
            Log.w(TAG, "helper: unexpected APK path");
            return false;
        }
        AdbClient.Stream s = a.open("exec:CLASSPATH=" + apk + " exec app_process /system/bin tv.lounge.home.Injector");
        if (s == null) { Log.w(TAG, "helper: the TV refused to start it"); return false; }
        synchronized (Helper.class) {
            pending.setLength(0);
            String first = line(s, START_MS);
            if (!"ready".equals(first)) {
                Log.w(TAG, "helper: didn't start (" + first + ")");
                s.close();
                return false;
            }
            client = a;
            stream = s;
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
