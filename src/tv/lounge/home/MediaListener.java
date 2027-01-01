package tv.lounge.home;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.util.Log;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Android only lets an app see which music or video is playing
 * (MediaSessionManager.getActiveSessions) if one of its notification listeners is
 * allowed. install.ps1 allows this one; the slideshow and the phone remote use it for
 * "Now playing". It reads no notifications.
 *
 * It also brings Lounge back after the TV's memory manager (HiRMS RamManager) force-stops
 * it, which it does when a heavy app such as a browser opens. A force-stop switches off
 * the Home button handler (KeyService) and stops the phone page. Android restarts this
 * listener about a second later, and that restart turns both back on.
 *
 * And it starts music again after the internet comes back (AutoResume has the rules). It runs
 * here because this listener stays bound whatever is on screen.
 */
public class MediaListener extends NotificationListenerService {

    private static final String TAG = "Lounge";

    @Override
    public void onCreate() {
        super.onCreate();
        KeyService.ensureEnabled(this);
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        KeyService.ensureEnabled(this);
        android.os.UserManager um = getSystemService(android.os.UserManager.class);
        if (um == null || um.isUserUnlocked()) PhotoServer.get(this);
        startResume();
    }

    @Override
    public void onListenerDisconnected() {
        stopResume();
        super.onListenerDisconnected();
    }

    @Override
    public void onDestroy() {
        stopResume();
        probes.shutdownNow();
        super.onDestroy();
    }

    // ---- Which apps count: music and Apple TV

    /**
     * Only music and Apple TV show what is playing on Home, and only they are started again after
     * the internet comes back (the owner's choice, 31 December 2026); other video apps never are.
     * Music: the apps below, and any app Android files as an audio app.
     */
    static final String APPLE_TV = "com.apple.atve.androidtv.appletv";
    static final Set<String> MUSIC_APPS = new HashSet<>(Arrays.asList(
            "com.spotify.tv.android", "com.spotify.music", "com.google.android.apps.youtube.music",
            "com.apple.android.music", "deezer.android.tv", "deezer.android.app", "com.aspiro.tidal",
            "com.amazon.mp3", "com.soundcloud.android", "com.audiomack", "com.afmobi.boomplayer"));

    static boolean showsOnHome(Context c, String pkg) {
        if (APPLE_TV.equals(pkg) || MUSIC_APPS.contains(pkg)) return true;
        try {
            return c.getPackageManager().getApplicationInfo(pkg, 0).category == ApplicationInfo.CATEGORY_AUDIO;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    // ---- Auto-resume: start music again after the internet comes back

    /**
     * Android's own internet check (its default captive_portal_https_url): answers 204 with no body.
     * Any other answer, or none within PROBE_MS, means the internet is down. This TV has Android's
     * own check switched off ("Validation disabled"), so Lounge asks itself.
     */
    private static final String PROBE_URL = "https://www.google.com/generate_204";
    private static final int PROBE_MS = 4_000;
    private static final long POLL_MS = 5_000;   // how often to try the internet while an app waits
    private static final long SETTLE_MS = 2_000; // the internet answered: give the app a moment first

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService probes = Executors.newSingleThreadExecutor(); // network off the main thread
    private final AutoResume resume = new AutoResume();
    private final Map<MediaSession.Token, Watch> watched = new HashMap<>(); // main thread only
    private MediaSessionManager sessions;
    private boolean resumeOn;

    private final MediaSessionManager.OnActiveSessionsChangedListener changed = this::watch;

    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            resume.clear(); // standby: the TV closes the apps anyway, and nothing may start in the dark
            handler.removeCallbacks(poll);
            handler.removeCallbacks(check);
        }
    };

    /** Follows one music app's playback, to see it stop. */
    private final class Watch extends MediaController.Callback {
        final MediaController c;
        final String pkg;
        int last;

        Watch(MediaController c) {
            this.c = c;
            pkg = c.getPackageName();
            last = state(c);
        }

        @Override public void onPlaybackStateChanged(PlaybackState s) {
            int st = s == null ? AutoResume.NONE : s.getState();
            if (st == AutoResume.PLAYING) resume.playing(pkg);
            else if (AutoResume.isStop(last, st)) left(this);
            last = st;
        }
    }

    private void startResume() {
        if (resumeOn) return;
        try {
            registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
            sessions = getSystemService(MediaSessionManager.class);
            ComponentName me = new ComponentName(this, MediaListener.class);
            sessions.addOnActiveSessionsChangedListener(changed, me, handler);
            resumeOn = true;
            watch(sessions.getActiveSessions(me));
        } catch (RuntimeException e) {
            Log.w(TAG, "auto-resume: off, " + e);
            stopResume(); // let go of whatever did start
            try { unregisterReceiver(screenOff); } catch (IllegalArgumentException ignored) { }
        }
    }

    private void stopResume() {
        if (!resumeOn) return;
        resumeOn = false;
        try { sessions.removeOnActiveSessionsChangedListener(changed); } catch (RuntimeException ignored) { }
        for (Watch w : watched.values()) {
            try { w.c.unregisterCallback(w); } catch (RuntimeException ignored) { }
        }
        watched.clear();
        try { unregisterReceiver(screenOff); } catch (IllegalArgumentException ignored) { }
        handler.removeCallbacks(poll);
        handler.removeCallbacks(check);
        resume.clear();
    }

    /** The playing apps changed: follow the music ones, let go of the rest. */
    private void watch(List<MediaController> list) {
        if (!resumeOn) return;
        Map<MediaSession.Token, Watch> keep = new HashMap<>();
        if (list != null) {
            for (MediaController c : list) {
                if (!showsOnHome(this, c.getPackageName())) continue;
                Watch w = watched.remove(c.getSessionToken());
                if (w == null) {
                    w = new Watch(c);
                    c.registerCallback(w, handler);
                }
                keep.put(c.getSessionToken(), w);
            }
        }
        for (Watch w : watched.values()) {
            // Left while playing: if this is how an app gives up when the internet stalls, the stop
            // is never seen. Logged so a real stall shows whether that happens.
            if (w.last != AutoResume.PAUSED && w.last != AutoResume.STOPPED && w.last != AutoResume.NONE)
                Log.i(TAG, "auto-resume: " + w.pkg + " session ended in state " + w.last);
            try { w.c.unregisterCallback(w); } catch (RuntimeException ignored) { }
        }
        watched.clear();
        watched.putAll(keep);
    }

    /** One chain of internet checks at a time: whatever was waiting to run is replaced by r. */
    private void next(Runnable r, long ms) {
        handler.removeCallbacks(poll);
        handler.removeCallbacks(check);
        handler.postDelayed(r, ms);
    }

    /** w stopped playing: if the internet is down just then, wait for it to come back. */
    private void left(Watch w) {
        final long now = SystemClock.elapsedRealtime();
        final long keyAt = KeyService.lastKeyAt;
        final boolean screenOn = screenOn();
        if (!screenOn || (keyAt != 0 && now - keyAt < AutoResume.USER_MS)) return; // no need to ask the internet
        probe(online -> {
            if (state(w.c) == AutoResume.PLAYING) return; // going again already
            if (resume.stopped(w.pkg, now, online, screenOn, keyAt)) {
                Log.i(TAG, "auto-resume: " + w.pkg + " stopped while the internet was down");
                next(poll, POLL_MS);
            }
        });
    }

    /** While an app waits: try the internet every POLL_MS; once it answers, look at the apps. */
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!resumeOn || resume.waiting(SystemClock.elapsedRealtime(), KeyService.lastKeyAt).isEmpty()) return;
            probe(online -> next(online ? check : poll, online ? SETTLE_MS : POLL_MS));
        }
    };

    /** The internet is back: start each waiting app that is still stopped. */
    private final Runnable check = new Runnable() {
        @Override public void run() {
            if (!resumeOn) return;
            if (!screenOn()) { resume.clear(); return; }
            long now = SystemClock.elapsedRealtime();
            long keyAt = KeyService.lastKeyAt;
            for (String pkg : resume.waiting(now, keyAt)) {
                Watch w = watchOf(pkg);
                if (resume.back(pkg, w == null ? -1 : state(w.c), now, keyAt) != AutoResume.Action.RESUME) continue;
                try {
                    w.c.getTransportControls().play();
                    Log.i(TAG, "auto-resume: started " + pkg + " again");
                } catch (RuntimeException e) {
                    Log.w(TAG, "auto-resume: " + pkg + " didn't start, " + e);
                }
            }
            if (!resume.waiting(now, keyAt).isEmpty()) next(poll, POLL_MS); // still buffering
        }
    };

    private Watch watchOf(String pkg) {
        for (Watch w : watched.values()) if (w.pkg.equals(pkg)) return w;
        return null;
    }

    private interface Answer { void run(boolean online); }

    /** Asks the internet off the main thread; the answer comes back on the main thread. */
    private void probe(Answer then) {
        try {
            probes.execute(() -> {
                boolean online = online(this);
                handler.post(() -> { if (resumeOn) then.run(online); });
            });
        } catch (RejectedExecutionException ignored) { } // shutting down
    }

    private static boolean online(Context c) {
        HttpURLConnection h = null;
        try {
            android.net.ConnectivityManager cm = c.getSystemService(android.net.ConnectivityManager.class);
            android.net.Network n = cm == null ? null : cm.getActiveNetwork();
            if (n == null) return false;
            h = (HttpURLConnection) n.openConnection(new URL(PROBE_URL));
            h.setConnectTimeout(PROBE_MS);
            h.setReadTimeout(PROBE_MS);
            h.setInstanceFollowRedirects(false);
            h.setUseCaches(false);
            return h.getResponseCode() == 204;
        } catch (java.io.IOException | RuntimeException e) {
            return false;
        } finally {
            if (h != null) h.disconnect();
        }
    }

    private boolean screenOn() {
        PowerManager pm = getSystemService(PowerManager.class);
        return pm == null || pm.isInteractive();
    }

    private static int state(MediaController c) {
        try {
            PlaybackState s = c.getPlaybackState();
            return s == null ? AutoResume.NONE : s.getState();
        } catch (RuntimeException e) {
            return -1; // the session is gone
        }
    }
}
