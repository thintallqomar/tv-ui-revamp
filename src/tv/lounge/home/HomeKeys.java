package tv.lounge.home;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.List;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * Keeps the TV's home CA and its current server certificate in one private folder, and gives a
 * TLS context for the address a phone dialled. The server certificate is issued again when the
 * address changes or fewer than 30 days remain. Plain Java: tested on a PC by tools/test-cert.ps1.
 *
 * Files: ca.key, srv.key (PKCS8 DER), ca.crt, srv.crt (DER). The keys never leave this folder.
 */
public final class HomeKeys {
    static final long RENEW_BEFORE_MS = 30 * HomeCert.DAY;
    private static final char[] PASS = "lounge".toCharArray(); // in-memory key store only, never written

    private final File dir;
    private PrivateKey caKey;
    private X509Certificate ca;
    private PrivateKey srvKey;
    private X509Certificate srv;
    private SSLContext context;

    public HomeKeys(File dir) {
        this.dir = dir;
    }

    /** The home CA: loaded from the folder, or made (and saved) if it is missing or unreadable. */
    public synchronized X509Certificate ca() throws IOException, GeneralSecurityException {
        if (ca != null) return ca;
        try {
            PrivateKey k = readKey("ca.key");
            X509Certificate c = readCert("ca.crt");
            c.verify(c.getPublicKey());
            if (!matches(k, c.getPublicKey())) throw new GeneralSecurityException("CA key and certificate differ");
            caKey = k;
            ca = c;
        } catch (IOException | GeneralSecurityException | RuntimeException unreadable) {
            // Missing or damaged: start a new CA. Phones must install it again (the TV shows the new code).
            KeyPair kp = HomeCert.newKeyPair();
            X509Certificate c = HomeCert.ca(kp, System.currentTimeMillis());
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
            delete("srv.key");
            delete("srv.crt");
            write("ca.key", kp.getPrivate().getEncoded());
            write("ca.crt", c.getEncoded());
            caKey = kp.getPrivate();
            ca = c;
            srvKey = null;
            srv = null;
            context = null;
        }
        return ca;
    }

    /** A TLS context whose server certificate names ipv4 and has at least 30 days left at nowMs. */
    public synchronized SSLContext contextFor(String ipv4, long nowMs) throws IOException, GeneralSecurityException {
        ca();
        if (srv == null) loadServer();
        if (srv != null && usable(srv, ipv4, nowMs)) {
            if (context == null) context = build();
            return context;
        }
        KeyPair kp = HomeCert.newKeyPair();
        X509Certificate c = HomeCert.server(caKey, ca, kp.getPublic(), ipv4, nowMs);
        write("srv.key", kp.getPrivate().getEncoded());
        write("srv.crt", c.getEncoded());
        srvKey = kp.getPrivate();
        srv = c;
        context = build();
        return context;
    }

    private void loadServer() {
        try {
            PrivateKey k = readKey("srv.key");
            X509Certificate c = readCert("srv.crt");
            c.verify(ca.getPublicKey()); // issued by this CA, not an older one
            if (!matches(k, c.getPublicKey())) return;
            srvKey = k;
            srv = c;
        } catch (IOException | GeneralSecurityException | RuntimeException none) {
            srvKey = null;
            srv = null;
        }
    }

    private static boolean usable(X509Certificate c, String ipv4, long nowMs) throws GeneralSecurityException {
        if (c.getNotBefore().getTime() > nowMs) return false;
        if (c.getNotAfter().getTime() - nowMs < RENEW_BEFORE_MS) return false;
        java.util.Collection<List<?>> sans = c.getSubjectAlternativeNames();
        if (sans == null) return false;
        for (List<?> san : sans) {
            if (((Integer) san.get(0)) == 7 && ipv4.equals(san.get(1))) return true;
        }
        return false;
    }

    private SSLContext build() throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        ks.setKeyEntry("lounge", srvKey, PASS, new Certificate[] { srv, ca });
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, PASS);
        SSLContext c = SSLContext.getInstance("TLS");
        c.init(kmf.getKeyManagers(), null, null);
        return c;
    }

    private static boolean matches(PrivateKey k, PublicKey pub) throws GeneralSecurityException {
        byte[] probe = { 'l', 'o', 'u', 'n', 'g', 'e' };
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(k);
        s.update(probe);
        byte[] sig = s.sign();
        s.initVerify(pub);
        s.update(probe);
        return s.verify(sig);
    }

    private PrivateKey readKey(String name) throws IOException, GeneralSecurityException {
        return KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(new File(dir, name).toPath())));
    }

    private X509Certificate readCert(String name) throws IOException, GeneralSecurityException {
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(Files.readAllBytes(new File(dir, name).toPath())));
    }

    private void write(String name, byte[] data) throws IOException {
        File tmp = new File(dir, name + ".tmp");
        Files.write(tmp.toPath(), data);
        Files.move(tmp.toPath(), new File(dir, name).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private void delete(String name) throws IOException {
        Files.deleteIfExists(new File(dir, name).toPath());
    }
}
