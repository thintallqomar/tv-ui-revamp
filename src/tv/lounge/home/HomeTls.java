package tv.lounge.home;

import android.content.Context;
import android.os.UserManager;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.cert.X509Certificate;

import javax.net.ssl.SSLSocket;

/**
 * HTTPS for the phone remote: turns an accepted connection into a TLS one, with a server
 * certificate for the address the phone dialled. The keys live in the app's private files
 * (files/tls) and are only read once the TV user is unlocked; before that, connections fail.
 */
final class HomeTls {
    private static HomeKeys keys;

    static SSLSocket wrap(Context c, Socket plain) throws IOException {
        HomeKeys k = keys(c);
        if (k == null) throw new IOException("locked");
        String ip = plain.getLocalAddress().getHostAddress();
        try {
            SSLSocket s = (SSLSocket) k.contextFor(ip, System.currentTimeMillis()).getSocketFactory()
                    .createSocket(plain, ip, plain.getPort(), true);
            s.setUseClientMode(false);
            return s;
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    /** The home CA certificate (public, DER), or null while locked or on error. */
    static byte[] caDer(Context c) {
        X509Certificate ca = ca(c);
        try { return ca == null ? null : ca.getEncoded(); } catch (Exception e) { return null; }
    }

    static String fingerprint(Context c) {
        X509Certificate ca = ca(c);
        try { return ca == null ? null : HomeCert.fingerprint(ca); } catch (Exception e) { return null; }
    }

    static String shortFingerprint(Context c) {
        X509Certificate ca = ca(c);
        try { return ca == null ? null : HomeCert.shortFingerprint(ca); } catch (Exception e) { return null; }
    }

    private static X509Certificate ca(Context c) {
        HomeKeys k = keys(c);
        if (k == null) return null;
        try { return k.ca(); } catch (Exception e) { Log.w("Lounge", "home CA: " + e); return null; }
    }

    private static synchronized HomeKeys keys(Context c) {
        UserManager um = c.getSystemService(UserManager.class);
        if (um != null && !um.isUserUnlocked()) return null; // private files are not readable yet
        if (keys == null) keys = new HomeKeys(new File(c.getApplicationContext().getFilesDir(), "tls"));
        return keys;
    }

    private HomeTls() { }
}
