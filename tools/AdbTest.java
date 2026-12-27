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
