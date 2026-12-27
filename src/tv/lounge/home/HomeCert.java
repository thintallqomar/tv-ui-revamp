package tv.lounge.home;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import javax.security.auth.x500.X500Principal;

/**
 * The TV's own certificates for the phone remote over HTTPS: a home signing certificate (CA)
 * that a phone installs once, and a server certificate for the TV's current address.
 * Android has no public API to build certificates, so this writes the small X.509 structures
 * (DER) itself and signs them with the platform's SHA256withECDSA. Plain Java: tested on a PC
 * by tools/test-cert.ps1.
 */
public final class HomeCert {
    static final long DAY = 86_400_000L;
    static final int CA_DAYS = 3650;
    static final int SERVER_DAYS = 365; // iPhones refuse server certificates valid for more than 398 days
    static final String CA_NAME = "CN=Lounge Home CA, O=Lounge";

    private static final String OID_ECDSA_SHA256 = "1.2.840.10045.4.3.2";
    private static final String OID_BASIC_CONSTRAINTS = "2.5.29.19";
    private static final String OID_KEY_USAGE = "2.5.29.15";
    private static final String OID_EXT_KEY_USAGE = "2.5.29.37";
    private static final String OID_SAN = "2.5.29.17";
    private static final String OID_SKI = "2.5.29.14";
    private static final String OID_AKI = "2.5.29.35";
    private static final String OID_SERVER_AUTH = "1.3.6.1.5.5.7.3.1";

    private static final SecureRandom random = new SecureRandom();

    /** A new P-256 key pair. */
    public static KeyPair newKeyPair() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"), random);
        return g.generateKeyPair();
    }

    /** The home signing certificate, self-signed, valid for 10 years. */
    public static X509Certificate ca(KeyPair caKeys, long nowMs) throws GeneralSecurityException {
        byte[] name = new X500Principal(CA_NAME).getEncoded();
        byte[] keyId = keyId(caKeys.getPublic());
        byte[] exts = seq(
                ext(OID_BASIC_CONSTRAINTS, true, seq(bool(true))),
                ext(OID_KEY_USAGE, true, bitString(new byte[] { 0x06 }, 1)), // keyCertSign, cRLSign
                ext(OID_SKI, false, octets(keyId)));
        return sign(name, name, caKeys.getPublic(), nowMs, CA_DAYS, exts, caKeys.getPrivate());
    }

    /** A server certificate for one IPv4 address, signed by the home CA, valid for 1 year. */
    public static X509Certificate server(PrivateKey caKey, X509Certificate ca, PublicKey serverKey, String ipv4, long nowMs)
            throws GeneralSecurityException {
        byte[] ip = ipv4Bytes(ipv4);
        byte[] exts = seq(
                ext(OID_BASIC_CONSTRAINTS, true, seq()),
                ext(OID_KEY_USAGE, true, bitString(new byte[] { (byte) 0x80 }, 7)), // digitalSignature
                ext(OID_EXT_KEY_USAGE, false, seq(oid(OID_SERVER_AUTH))),
                ext(OID_SAN, false, seq(tlv(0x87, ip))),
                ext(OID_SKI, false, octets(keyId(serverKey))),
                ext(OID_AKI, false, seq(tlv(0x80, keyId(ca.getPublicKey())))));
        return sign(ca.getSubjectX500Principal().getEncoded(), new X500Principal("CN=" + ipv4).getEncoded(),
                serverKey, nowMs, SERVER_DAYS, exts, caKey);
    }

    /** Uppercase hex SHA-256 of the certificate (64 characters). */
    public static String fingerprint(X509Certificate c) throws GeneralSecurityException {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(c.getEncoded());
        StringBuilder s = new StringBuilder(64);
        for (byte b : d) s.append(String.format(Locale.ROOT, "%02X", b));
        return s.toString();
    }

    /** The first 16 characters of the fingerprint in groups of 4, e.g. "A7C3 F584 CA5C 3F09". */
    public static String shortFingerprint(X509Certificate c) throws GeneralSecurityException {
        String f = fingerprint(c);
        return f.substring(0, 4) + " " + f.substring(4, 8) + " " + f.substring(8, 12) + " " + f.substring(12, 16);
    }

    // ------------------------------------------------------------------ building

    private static X509Certificate sign(byte[] issuer, byte[] subject, PublicKey subjectKey, long nowMs, int days,
                                        byte[] extensions, PrivateKey signer) throws GeneralSecurityException {
        byte[] alg = seq(oid(OID_ECDSA_SHA256));
        byte[] serial = new byte[16];
        random.nextBytes(serial);
        serial[0] &= 0x7F; // positive
        if (serial[0] == 0) serial[0] = 1; // no leading zero byte, so DER stays minimal
        long from = (nowMs / 1000) * 1000 - DAY;
        long to = (nowMs / 1000) * 1000 + days * DAY;
        byte[] tbs = seq(
                tlv(0xA0, integer(BigInteger.valueOf(2))), // version 3
                integer(new BigInteger(1, serial)),
                alg,
                issuer,
                seq(time(from), time(to)),
                subject,
                subjectKey.getEncoded(),
                tlv(0xA3, extensions));
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(signer);
        s.update(tbs);
        byte[] der = seq(tbs, alg, bitString(s.sign(), 0));
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
    }

    /** SHA-1 of the public key bits (the BIT STRING inside SubjectPublicKeyInfo), as RFC 5280 suggests. */
    private static byte[] keyId(PublicKey k) throws GeneralSecurityException {
        byte[] spki = k.getEncoded();
        int[] outer = header(spki, 0);            // SEQUENCE
        int p = outer[0];
        int[] alg = header(spki, p);              // AlgorithmIdentifier
        p = alg[0] + alg[1];
        if ((spki[p] & 0xFF) != 0x03) throw new GeneralSecurityException("unexpected public key encoding");
        int[] bits = header(spki, p);             // BIT STRING
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        sha1.update(spki, bits[0] + 1, bits[1] - 1); // skip the unused-bits byte
        return sha1.digest();
    }

    /** For the element starting at pos: {offset of its contents, length of its contents}. */
    private static int[] header(byte[] d, int pos) throws GeneralSecurityException {
        int p = pos + 1;
        int len = d[p++] & 0xFF;
        if (len >= 0x80) {
            int n = len & 0x7F;
            if (n < 1 || n > 3) throw new GeneralSecurityException("bad DER length");
            len = 0;
            for (int i = 0; i < n; i++) len = (len << 8) | (d[p++] & 0xFF);
        }
        if (p + len > d.length) throw new GeneralSecurityException("truncated DER");
        return new int[] { p, len };
    }

    private static byte[] ipv4Bytes(String ip) throws GeneralSecurityException {
        String[] parts = ip.split("\\.", -1);
        if (parts.length != 4) throw new GeneralSecurityException("not an IPv4 address: " + ip);
        byte[] b = new byte[4];
        for (int i = 0; i < 4; i++) {
            if (!parts[i].matches("\\d{1,3}")) throw new GeneralSecurityException("not an IPv4 address: " + ip);
            int v = Integer.parseInt(parts[i]);
            if (v > 255) throw new GeneralSecurityException("not an IPv4 address: " + ip);
            b[i] = (byte) v;
        }
        return b;
    }

    // ------------------------------------------------------------------ DER

    private static byte[] ext(String id, boolean critical, byte[] value) {
        return critical ? seq(oid(id), bool(true), octets(value)) : seq(oid(id), octets(value));
    }

    private static byte[] time(long ms) {
        Date d = new Date(ms);
        boolean utc = d.before(new Date(2524608000000L)); // 2050-01-01: UTCTime before, GeneralizedTime after
        SimpleDateFormat f = new SimpleDateFormat(utc ? "yyMMddHHmmss'Z'" : "yyyyMMddHHmmss'Z'", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return tlv(utc ? 0x17 : 0x18, f.format(d).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] oid(String dotted) {
        String[] p = dotted.split("\\.");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(Integer.parseInt(p[0]) * 40 + Integer.parseInt(p[1]));
        for (int i = 2; i < p.length; i++) {
            long v = Long.parseLong(p[i]);
            int n = 0;
            byte[] tmp = new byte[10];
            do { tmp[n++] = (byte) (v & 0x7F); v >>>= 7; } while (v != 0);
            for (int j = n - 1; j >= 0; j--) out.write(tmp[j] | (j > 0 ? 0x80 : 0));
        }
        return tlv(0x06, out.toByteArray());
    }

    private static byte[] integer(BigInteger v) { return tlv(0x02, v.toByteArray()); }
    private static byte[] bool(boolean v) { return tlv(0x01, new byte[] { (byte) (v ? 0xFF : 0x00) }); }
    private static byte[] octets(byte[] v) { return tlv(0x04, v); }

    private static byte[] bitString(byte[] v, int unusedBits) {
        byte[] b = new byte[v.length + 1];
        b[0] = (byte) unusedBits;
        System.arraycopy(v, 0, b, 1, v.length);
        return tlv(0x03, b);
    }

    private static byte[] seq(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return tlv(0x30, out.toByteArray());
    }

    private static byte[] tlv(int tag, byte[] value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(value.length + 5);
        out.write(tag);
        int n = value.length;
        if (n < 0x80) out.write(n);
        else if (n < 0x100) { out.write(0x81); out.write(n); }
        else if (n < 0x10000) { out.write(0x82); out.write(n >> 8); out.write(n); }
        else { out.write(0x83); out.write(n >> 16); out.write(n >> 8); out.write(n); }
        out.write(value, 0, n);
        return out.toByteArray();
    }

    private HomeCert() { }
}
