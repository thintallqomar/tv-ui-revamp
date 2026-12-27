import tv.lounge.home.HomeCert;
import tv.lounge.home.HomeKeys;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import javax.security.auth.x500.X500Principal;

/** Desktop checks for HomeCert and HomeKeys. Run by tools/test-cert.ps1. Usage: CertTest <empty temp dir> */
public class CertTest {
    static final long DAY = 86_400_000L;
    static int failures;

    interface Check { void run() throws Exception; }

    static void check(String name, Check c) {
        try { c.run(); System.out.println("PASS " + name); }
        catch (Throwable t) { failures++; System.out.println("FAIL " + name + ": " + t); }
    }

    static void expect(boolean ok, String why) { if (!ok) throw new AssertionError(why); }

    static File fresh(File root, String name) throws Exception {
        File d = new File(root, name);
        Files.createDirectories(d.toPath());
        return d;
    }

    static X509Certificate read(File f) throws Exception {
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(Files.readAllBytes(f.toPath())));
    }

    static long days(X509Certificate c) {
        return (c.getNotAfter().getTime() - c.getNotBefore().getTime()) / DAY;
    }

    static boolean hasIpSan(X509Certificate c, String ip) throws Exception {
        if (c.getSubjectAlternativeNames() == null) return false;
        for (List<?> san : c.getSubjectAlternativeNames()) {
            if (((Integer) san.get(0)) == 7 && ip.equals(san.get(1))) return true;
        }
        return false;
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02X", x));
        return s.toString();
    }

    static SSLContext trusting(X509Certificate ca) throws Exception {
        KeyStore ts = KeyStore.getInstance(KeyStore.getDefaultType());
        ts.load(null, null);
        ts.setCertificateEntry("ca", ca);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ts);
        SSLContext c = SSLContext.getInstance("TLS");
        c.init(null, tmf.getTrustManagers(), null);
        return c;
    }

    /** Serves one HTTPS request with the server context; returns the client's HTTP status, or throws. */
    static int fetchOnce(SSLContext server, SSLContext client) throws Exception {
        SSLServerSocket ss = (SSLServerSocket) server.getServerSocketFactory()
                .createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            try (SSLSocket s = (SSLSocket) ss.accept()) {
                s.setSoTimeout(5000);
                InputStream in = s.getInputStream();
                int n = 0, c;
                while ((c = in.read()) != -1) { n = (c == '\r' || c == '\n') ? n + 1 : 0; if (n == 4) break; }
                OutputStream out = s.getOutputStream();
                out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
            } catch (Exception ignored) { }
        });
        t.start();
        try {
            HttpsURLConnection con = (HttpsURLConnection) new URL("https://127.0.0.1:" + ss.getLocalPort() + "/").openConnection();
            con.setSSLSocketFactory(client.getSocketFactory());
            con.setConnectTimeout(5000);
            con.setReadTimeout(5000);
            return con.getResponseCode();
        } finally {
            ss.close();
            t.join(6000);
        }
    }

    static String pem(X509Certificate c) throws Exception {
        return "-----BEGIN CERTIFICATE-----\n" + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(c.getEncoded())
                + "\n-----END CERTIFICATE-----\n";
    }

    public static void main(String[] args) throws Exception {
        File root = new File(args[0]);
        long now = System.currentTimeMillis();
        KeyPair caKeys = HomeCert.newKeyPair();
        X509Certificate ca = HomeCert.ca(caKeys, now);
        KeyPair srvKeys = HomeCert.newKeyPair();
        X509Certificate srv = HomeCert.server(caKeys.getPrivate(), ca, srvKeys.getPublic(), "192.168.100.34", now);

        check("caFields", () -> {
            expect(ca.getBasicConstraints() == Integer.MAX_VALUE, "basicConstraints CA:TRUE without path length");
            expect(ca.getKeyUsage() != null && ca.getKeyUsage()[5] && ca.getKeyUsage()[6], "keyCertSign and cRLSign");
            expect(ca.getCriticalExtensionOIDs().contains("2.5.29.19"), "basicConstraints critical");
            expect(ca.getCriticalExtensionOIDs().contains("2.5.29.15"), "keyUsage critical");
            expect(Math.abs(days(ca) - 3650) <= 2, "valid about 3650 days, got " + days(ca));
            ca.verify(ca.getPublicKey());
            expect(ca.getSubjectX500Principal().equals(new X500Principal("CN=Lounge Home CA, O=Lounge")), "subject " + ca.getSubjectX500Principal());
        });

        check("serverFields", () -> {
            expect(hasIpSan(srv, "192.168.100.34"), "IP SAN");
            expect(srv.getExtendedKeyUsage() != null && srv.getExtendedKeyUsage().contains("1.3.6.1.5.5.7.3.1"), "serverAuth");
            expect(srv.getBasicConstraints() == -1, "not a CA");
            expect(days(srv) <= 398, "at most 398 days, got " + days(srv));
            srv.verify(ca.getPublicKey());
            expect(srv.getIssuerX500Principal().equals(ca.getSubjectX500Principal()), "issuer is the CA");
        });

        check("pkixPath", () -> {
            PKIXParameters p = new PKIXParameters(Collections.singleton(new TrustAnchor(ca, null)));
            p.setRevocationEnabled(false);
            CertPathValidator.getInstance("PKIX").validate(
                    CertificateFactory.getInstance("X.509").generateCertPath(Collections.singletonList(srv)), p);
        });

        check("tlsHandshake", () -> {
            HomeKeys keys = new HomeKeys(fresh(root, "tls"));
            SSLContext server = keys.contextFor("127.0.0.1", System.currentTimeMillis());
            expect(fetchOnce(server, trusting(keys.ca())) == 200, "trusted client gets 200");
            X509Certificate other = HomeCert.ca(HomeCert.newKeyPair(), System.currentTimeMillis());
            try {
                fetchOnce(server, trusting(other));
                throw new AssertionError("client trusting another CA connected");
            } catch (SSLHandshakeException expected) { /* refused, as it should be */ }
        });

        check("fingerprintFormat", () -> {
            String fp = HomeCert.fingerprint(ca);
            expect(fp.equals(hex(MessageDigest.getInstance("SHA-256").digest(ca.getEncoded()))), "SHA-256 of DER, uppercase hex");
            String s = HomeCert.shortFingerprint(ca);
            expect(s.matches("^[0-9A-F]{4}( [0-9A-F]{4}){3}$"), "short form " + s);
            expect(s.replace(" ", "").equals(fp.substring(0, 16)), "short form is the first 16 chars");
        });

        check("keysPersist", () -> {
            File d = fresh(root, "persist");
            String a = HomeCert.fingerprint(new HomeKeys(d).ca());
            String b = HomeCert.fingerprint(new HomeKeys(d).ca());
            expect(a.equals(b), "same CA after reload");
        });

        check("ipChangeReissues", () -> {
            File d = fresh(root, "ipchange");
            HomeKeys k = new HomeKeys(d);
            long t = System.currentTimeMillis();
            k.contextFor("10.0.0.5", t);
            String caFp = HomeCert.fingerprint(k.ca());
            expect(hasIpSan(read(new File(d, "srv.crt")), "10.0.0.5"), "first address");
            k.contextFor("10.0.0.6", t);
            expect(hasIpSan(read(new File(d, "srv.crt")), "10.0.0.6"), "re-issued for the new address");
            expect(caFp.equals(HomeCert.fingerprint(k.ca())), "CA unchanged");
        });

        check("renewNearExpiry", () -> {
            File d = fresh(root, "renew");
            HomeKeys k = new HomeKeys(d);
            long t = System.currentTimeMillis();
            k.contextFor("10.0.0.7", t);
            long first = read(new File(d, "srv.crt")).getNotBefore().getTime();
            k.contextFor("10.0.0.7", t + 100 * DAY);
            expect(read(new File(d, "srv.crt")).getNotBefore().getTime() == first, "kept while plenty of time is left");
            k.contextFor("10.0.0.7", t + 340 * DAY);
            expect(read(new File(d, "srv.crt")).getNotBefore().getTime() > first, "renewed with 25 days left");
        });

        check("corruptCa", () -> {
            File d = fresh(root, "corrupt");
            HomeKeys k = new HomeKeys(d);
            long t = System.currentTimeMillis();
            k.contextFor("10.0.0.8", t);
            String before = HomeCert.fingerprint(k.ca());
            Files.write(new File(d, "ca.key").toPath(), new byte[] { 1, 2, 3, 4, 5 });
            HomeKeys again = new HomeKeys(d);
            X509Certificate newCa = again.ca();
            expect(!before.equals(HomeCert.fingerprint(newCa)), "a new CA was made");
            again.contextFor("10.0.0.8", t);
            read(new File(d, "srv.crt")).verify(newCa.getPublicKey());
        });

        Files.write(new File(root, "ca.pem").toPath(), pem(ca).getBytes(StandardCharsets.US_ASCII));
        Files.write(new File(root, "srv.pem").toPath(), pem(srv).getBytes(StandardCharsets.US_ASCII));
        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
