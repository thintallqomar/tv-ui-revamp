package tv.lounge.home;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * When to start music again after the internet comes back (the owner's choice, 31 December 2026).
 *
 * The router's internet sometimes stalls for minutes. The music app runs out of data, stops, and
 * does not start again by itself; the router may also drop the TV from its Wi-Fi. Only a stop that
 * happens while the internet is down counts, with the screen on (standby closes the apps anyway),
 * and not within USER_MS of a key press on the remote or the phone page (that stop is the owner's).
 * Once the internet works again the app is started, if it is still stopped, the stop was under
 * WINDOW_MS ago, and no key has been pressed since (the owner is then in charge). At most MAX_RESUMES restarts per app in LIMIT_MS, so a shaky connection can't loop.
 *
 * Plain logic with no Android types, so tools/test-units.ps1 checks it on the PC.
 * MediaListener feeds it, on its main thread: playback states, internet checks and the time of the
 * last key press. The methods are synchronized anyway, so any thread may call them safely.
 */
final class AutoResume {
    static final long WINDOW_MS = 5 * 60_000;
    static final long USER_MS = 5_000;
    static final long LIMIT_MS = 15 * 60_000;
    static final int MAX_RESUMES = 3;

    /** android.media.session.PlaybackState states, copied so this class needs no Android. */
    static final int NONE = 0, STOPPED = 1, PAUSED = 2, PLAYING = 3, ERROR = 7;

    enum Action { RESUME, WAIT, DROP }

    /**
     * True when a change from state last to state now is a stop worth asking the internet about: it
     * lands on paused, stopped, error or none, from playing or from trying to play (buffering,
     * connecting, skipping). PLAYING to BUFFERING alone is a song change or a short wait, not a stop,
     * so it costs no internet check; if the app then gives up, BUFFERING to PAUSED is the stop.
     */
    static boolean isStop(int last, int now) {
        boolean stoppedNow = now == PAUSED || now == STOPPED || now == ERROR || now == NONE;
        boolean wasGoing = last == PLAYING || (last >= 4 && last <= 6) || last >= 8; // 4 ff, 5 rew, 6 buffering, 8+ connecting, skipping
        return stoppedNow && wasGoing;
    }

    private final Map<String, Long> stoppedAt = new HashMap<>();
    private final Map<String, List<Long>> restarts = new HashMap<>();

    /**
     * pkg stopped playing at now. online: the internet answered just then. keyAt: the last key
     * press (elapsedRealtime, 0 if none). True if it should be started again once the internet works.
     */
    synchronized boolean stopped(String pkg, long now, boolean online, boolean screenOn, long keyAt) {
        if (online || !screenOn) return false;
        if (keyAt != 0 && now - keyAt < USER_MS) return false;
        stoppedAt.put(pkg, now);
        return true;
    }

    /** pkg plays again (by itself, or the owner pressed play): nothing to do for it. */
    synchronized void playing(String pkg) { stoppedAt.remove(pkg); }

    /** The screen went off: forget every stop. */
    synchronized void clear() { stoppedAt.clear(); }

    /**
     * The apps still waiting for the internet. Forgotten: stops older than WINDOW_MS, and stops
     * followed by a key press (keyAt), because then the owner is in charge: they may have paused
     * it themselves, or moved on to another app or input.
     */
    synchronized List<String> waiting(long now, long keyAt) {
        for (Iterator<Long> it = stoppedAt.values().iterator(); it.hasNext(); ) {
            long at = it.next();
            if (now - at > WINDOW_MS || keyAt > at) it.remove();
        }
        return new ArrayList<>(stoppedAt.keySet());
    }

    /** The internet works again. state: pkg's playback state now, -1 if its session is gone. */
    synchronized Action back(String pkg, int state, long now, long keyAt) {
        Long at = stoppedAt.get(pkg);
        if (at == null || now - at > WINDOW_MS || keyAt > at || state < 0 || state == PLAYING) {
            stoppedAt.remove(pkg);
            return Action.DROP;
        }
        if (state != PAUSED && state != STOPPED && state != ERROR && state != NONE)
            return Action.WAIT; // buffering, connecting, skipping: the app is trying by itself
        stoppedAt.remove(pkg);
        List<Long> times = restarts.computeIfAbsent(pkg, k -> new ArrayList<>());
        times.removeIf(t -> now - t >= LIMIT_MS);
        if (times.size() >= MAX_RESUMES) return Action.DROP;
        times.add(now);
        return Action.RESUME;
    }
}
