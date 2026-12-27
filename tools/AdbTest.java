import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;

import tv.lounge.home.AdbClient;

/**
 * Checks AdbClient against the real TV with this PC's adb key, which the TV already trusts
 * (so no approval box appears on the TV). Usage: java AdbTest <tv ip> <dir with adbkey, adbkey.pub>
 */
public class AdbTest {
    static int bad = 0;

    static void check(String name, boolean ok, String detail) {
        if (!ok) bad++;
        System.out.println((ok ? "PASS  " : "FAIL  ") + name + (detail.isEmpty() ? "" : "  " + detail));
    }

    public static void main(String[] a) throws Exception {
        String ip = a[0];
        Path dir = Path.of(a[1]);
        String pem = Files.readString(dir.resolve("adbkey"));
        byte[] der = Base64.getMimeDecoder().decode(pem.replaceAll("-----[^-]+-----", ""));
        KeyFactory kf = KeyFactory.getInstance("RSA");
        RSAPrivateCrtKey priv = (RSAPrivateCrtKey) kf.generatePrivate(new PKCS8EncodedKeySpec(der));
        RSAPublicKey pub = (RSAPublicKey) kf.generatePublic(new RSAPublicKeySpec(priv.getModulus(), priv.getPublicExponent()));
        KeyPair key = new KeyPair(pub, priv);

        String want = Files.readString(dir.resolve("adbkey.pub")).trim().split(" ")[0];
        String got = AdbClient.publicKey(pub, "test").split(" ")[0];
        check("pubKeyMatchesAdb", want.equals(got), want.equals(got) ? "" : got.substring(0, 24) + "… vs " + want.substring(0, 24) + "…");

        fakeChecks(key);

        AdbClient c = new AdbClient(ip, 5555, key);
        AdbClient.Result r = c.connect(5000);
        check("connects", r == AdbClient.Result.OK, String.valueOf(r));
        if (r != AdbClient.Result.OK) { System.out.println(bad + " failed"); System.exit(1); }

        AdbClient.Stream echo = c.open("exec:echo lounge");
        String out = readAll(echo, 5000);
        check("execEcho", out.trim().equals("lounge"), "[" + out.trim() + "]");

        AdbClient.Stream cat = c.open("exec:cat");
        cat.write("hello lounge\n".getBytes(StandardCharsets.UTF_8));
        String back = readUntil(cat, "hello lounge", 5000);
        check("stdinRoundTrip", back.contains("hello lounge"), "[" + back.trim() + "]");
        cat.close();

        // Two streams at once, and a second exec after the first ended.
        AdbClient.Stream s1 = c.open("exec:echo one");
        AdbClient.Stream s2 = c.open("exec:echo two");
        String o2 = readAll(s2, 5000), o1 = readAll(s1, 5000);
        check("twoStreams", o1.trim().equals("one") && o2.trim().equals("two"), "[" + o1.trim() + "] [" + o2.trim() + "]");
        c.close();

        System.out.println(bad == 0 ? "test-adb: all passed" : bad + " failed");
        System.exit(bad == 0 ? 0 : 1);
    }

    // ---------------------------------------------------------------- a fake adbd on this PC

    static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f, OKAY = 0x59414b4f;

    interface Script { void run(java.io.DataInputStream in, java.io.OutputStream out, java.util.List<int[]> seen) throws Exception; }

    /** Runs one connection of a scripted adbd; seen gets {command, arg0} of each message read. */
    static int fake(Script s, java.util.List<int[]> seen) throws Exception {
        java.net.ServerSocket ss = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            try (java.net.Socket so = ss.accept()) {
                s.run(new java.io.DataInputStream(so.getInputStream()), so.getOutputStream(), seen);
            } catch (Exception ignored) {
            } finally {
                try { ss.close(); } catch (Exception ignored) { }
            }
        });
        t.setDaemon(true);
        t.start();
        return ss.getLocalPort();
    }

    static int[] take(java.io.DataInputStream in, java.util.List<int[]> seen) throws Exception {
        byte[] h = new byte[24];
        in.readFully(h);
        java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(h).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int cmd = b.getInt(), a0 = b.getInt(), a1 = b.getInt(), len = b.getInt();
        in.readFully(new byte[len]);
        int[] m = {cmd, a0, a1};
        synchronized (seen) { seen.add(m); }
        return m;
    }

    static void give(java.io.OutputStream out, int cmd, int a0, int a1, byte[] data) throws Exception {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(24 + data.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int sum = 0;
        for (byte x : data) sum += x & 0xff;
        b.putInt(cmd).putInt(a0).putInt(a1).putInt(data.length).putInt(sum).putInt(~cmd).put(data);
        out.write(b.array());
        out.flush();
    }

    static boolean offered(java.util.List<int[]> seen) {
        synchronized (seen) { for (int[] m : seen) if (m[0] == AUTH && m[1] == 3) return true; }
        return false;
    }

    static void fakeChecks(KeyPair key) throws Exception {
        byte[] token = new byte[20];
        // The owner presses Cancel: adbd closes the connection after the key was offered.
        java.util.List<int[]> seen = new java.util.ArrayList<>();
        int port = fake((in, out, s) -> {
            take(in, s);                          // CNXN
            give(out, AUTH, 1, 0, token);
            take(in, s);                          // signature
            give(out, AUTH, 1, 0, token);
            take(in, s);                          // public key
        }, seen);
        AdbClient.Result r = new AdbClient("127.0.0.1", port, key).connect(2000, 2000, true);
        check("declinedIsApproval", r == AdbClient.Result.NEEDS_APPROVAL && offered(seen), r + " offered=" + offered(seen));

        // Not allowed to offer: an unknown key gives NEEDS_APPROVAL and no box.
        seen = new java.util.ArrayList<>();
        port = fake((in, out, s) -> {
            take(in, s);
            give(out, AUTH, 1, 0, token);
            take(in, s);
            give(out, AUTH, 1, 0, token);
            Thread.sleep(800);                    // long enough to see a public key if one came
        }, seen);
        r = new AdbClient("127.0.0.1", port, key).connect(2000, 2000, false);
        Thread.sleep(300);
        check("noOfferWhenNotAllowed", r == AdbClient.Result.NEEDS_APPROVAL && !offered(seen), r + " offered=" + offered(seen));

        // adbd stops answering: a write gives up after its own timeout, not 10 s.
        seen = new java.util.ArrayList<>();
        port = fake((in, out, s) -> {
            take(in, s);
            give(out, CNXN, 0x01000001, 4096, "device::\0".getBytes(StandardCharsets.UTF_8));
            int[] open = take(in, s);
            give(out, OKAY, 7, open[1], new byte[0]);
            take(in, s);                          // the WRTE, never OKAYed
            Thread.sleep(5000);
        }, seen);
        AdbClient c = new AdbClient("127.0.0.1", port, key);
        r = c.connect(2000);
        AdbClient.Stream st = r == AdbClient.Result.OK ? c.open("exec:cat") : null;
        long t0 = System.currentTimeMillis();
        boolean threw = false;
        try { if (st != null) st.write("ping\n".getBytes(StandardCharsets.UTF_8), 300); } catch (java.io.IOException e) { threw = true; }
        long took = System.currentTimeMillis() - t0;
        check("writeTimesOut", st != null && threw && took < 1500, r + " threw=" + threw + " " + took + " ms");
        c.close();
    }

    /** Everything the stream sends until it closes. */
    static String readAll(AdbClient.Stream s, int ms) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        long end = System.currentTimeMillis() + ms;
        for (byte[] d; (d = s.read(Math.max(1, (int) (end - System.currentTimeMillis())))) != null; ) b.write(d);
        return b.toString(StandardCharsets.UTF_8);
    }

    static String readUntil(AdbClient.Stream s, String want, int ms) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end && !b.toString(StandardCharsets.UTF_8).contains(want)) {
            byte[] d = s.read(Math.max(1, (int) (end - System.currentTimeMillis())));
            if (d == null) break;
            b.write(d);
        }
        return b.toString(StandardCharsets.UTF_8);
    }
}
