package tv.lounge.home;

import java.util.List;

/** Desktop checks for AutoResume, the rules for starting music again. Run by tools/test-units.ps1. */
public class AutoResumeTest {
    static final String SPOTIFY = "com.spotify.tv.android", APPLE = "com.apple.atve.androidtv.appletv";
    static final int NONE = 0, STOPPED = 1, PAUSED = 2, PLAYING = 3, BUFFERING = 6, ERROR = 7, GONE = -1;
    static final long T = 1_000_000; // a moment long after any key press
    static int failures;

    interface Check { void run(); }

    static void check(String name, Check c) {
        try { c.run(); System.out.println("PASS " + name); }
        catch (AssertionError | RuntimeException e) { failures++; System.out.println("FAIL " + name + ": " + e.getMessage()); }
    }

    static void is(Object want, Object got) {
        if (want == null ? got != null : !want.equals(got)) throw new AssertionError("want " + want + ", got " + got);
    }

    /** A stop while the internet is down, with the screen on and no key pressed for a while. */
    static AutoResume stoppedOffline(String pkg) {
        AutoResume r = new AutoResume();
        is(true, r.stopped(pkg, T, false, true, 0));
        return r;
    }

    public static void main(String[] args) {
        check("a stop while offline is started again once the internet is back", () -> {
            AutoResume r = stoppedOffline(SPOTIFY);
            is(List.of(SPOTIFY), r.waiting(T + 10_000, 0));
            is(AutoResume.Action.RESUME, r.back(SPOTIFY, PAUSED, T + 10_000, 0));
            is(List.of(), r.waiting(T + 10_000, 0));
        });
        check("stopped, error and none count as stopped", () -> {
            for (int st : new int[] { STOPPED, ERROR, NONE })
                is(AutoResume.Action.RESUME, stoppedOffline(SPOTIFY).back(SPOTIFY, st, T + 5_000, 0));
        });
        check("a stop while online is the owner's, never started again", () -> {
            AutoResume r = new AutoResume();
            is(false, r.stopped(SPOTIFY, T, true, true, 0));
            is(List.of(), r.waiting(T + 1, 0));
            is(AutoResume.Action.DROP, r.back(SPOTIFY, PAUSED, T + 1, 0));
        });
        check("a stop with the screen off (standby) is never started again", () -> {
            AutoResume r = new AutoResume();
            is(false, r.stopped(SPOTIFY, T, false, false, 0));
            is(List.of(), r.waiting(T + 1, 0));
        });
        check("a stop within 5 s of a key press is the owner's", () -> {
            AutoResume r = new AutoResume();
            is(false, r.stopped(SPOTIFY, T, false, true, T - 4_999));
            is(List.of(), r.waiting(T + 1, 0));
        });
        check("a key press over 5 s before the stop doesn't count", () -> {
            AutoResume r = new AutoResume();
            is(true, r.stopped(SPOTIFY, T, false, true, T - 5_000));
        });
        check("playing again by itself: nothing to do", () -> {
            AutoResume r = stoppedOffline(SPOTIFY);
            r.playing(SPOTIFY);
            is(List.of(), r.waiting(T + 1, 0));
            is(AutoResume.Action.DROP, r.back(SPOTIFY, PLAYING, T + 1, 0));
        });
        check("already playing when the internet is back: dropped, not pressed", () -> {
            AutoResume r = stoppedOffline(SPOTIFY);
            is(AutoResume.Action.DROP, r.back(SPOTIFY, PLAYING, T + 1, 0));
            is(List.of(), r.waiting(T + 1, 0));
        });
        check("still buffering when the internet is back: wait, keep it", () -> {
            AutoResume r = stoppedOffline(SPOTIFY);
            is(AutoResume.Action.WAIT, r.back(SPOTIFY, BUFFERING, T + 1, 0));
            is(List.of(SPOTIFY), r.waiting(T + 1, 0));
            is(AutoResume.Action.RESUME, r.back(SPOTIFY, PAUSED, T + 6_000, 0));
        });
        check("the app was closed (its session gone): dropped", () -> {
            AutoResume r = stoppedOffline(SPOTIFY);
            is(AutoResume.Action.DROP, r.back(SPOTIFY, GONE, T + 1, 0));
            is(List.of(), r.waiting(T + 1, 0));
        });
        check("internet back after 5 minutes: too late, dropped", () -> {
            AutoResume r = stoppedOffline(SPOTIFY);
            is(List.of(SPOTIFY), r.waiting(T + AutoResume.WINDOW_MS, 0));
            is(List.of(), r.waiting(T + AutoResume.WINDOW_MS + 1, 0));
            is(AutoResume.Action.DROP, r.back(SPOTIFY, PAUSED, T + AutoResume.WINDOW_MS + 1, 0));
        });
        check("screen off while waiting clears everything", () -> {
            AutoResume r = stoppedOffline(SPOTIFY);
            r.clear();
            is(List.of(), r.waiting(T + 1, 0));
            is(AutoResume.Action.DROP, r.back(SPOTIFY, PAUSED, T + 1, 0));
        });
        check("at most 3 restarts per app in 15 minutes", () -> {
            AutoResume r = new AutoResume();
            long t = T;
            for (int i = 0; i < 3; i++) {
                is(true, r.stopped(SPOTIFY, t, false, true, 0));
                is(AutoResume.Action.RESUME, r.back(SPOTIFY, PAUSED, t + 1_000, 0));
                t += 60_000;
            }
            is(true, r.stopped(SPOTIFY, t, false, true, 0));
            is(AutoResume.Action.DROP, r.back(SPOTIFY, PAUSED, t + 1_000, 0));
            // 15 minutes after the first restart, one more is allowed
            long later = T + 1_000 + AutoResume.LIMIT_MS;
            is(true, r.stopped(SPOTIFY, later, false, true, 0));
            is(AutoResume.Action.RESUME, r.back(SPOTIFY, PAUSED, later + 1_000, 0));
        });
        check("apps are counted apart", () -> {
            AutoResume r = new AutoResume();
            is(true, r.stopped(SPOTIFY, T, false, true, 0));
            is(true, r.stopped(APPLE, T, false, true, 0));
            is(2, r.waiting(T + 1, 0).size());
            is(AutoResume.Action.RESUME, r.back(APPLE, PAUSED, T + 1, 0));
            is(List.of(SPOTIFY), r.waiting(T + 1, 0));
        });
        check("a key press after the stop cancels it: the owner is in charge", () -> {
            AutoResume r = stoppedOffline(SPOTIFY);
            is(List.of(), r.waiting(T + 2_000, T + 1));
            is(AutoResume.Action.DROP, r.back(SPOTIFY, PAUSED, T + 2_000, T + 1));
        });
        check("a key press before the stop doesn't cancel it", () -> {
            AutoResume r = new AutoResume();
            is(true, r.stopped(SPOTIFY, T, false, true, T - 6_000));
            is(List.of(SPOTIFY), r.waiting(T + 2_000, T - 6_000));
            is(AutoResume.Action.RESUME, r.back(SPOTIFY, PAUSED, T + 2_000, T - 6_000));
        });
        check("a stop is landing on paused, stopped, error or none from playing or buffering", () -> {
            final int SKIPPING_TO_NEXT = 10, CONNECTING = 8;
            is(true, AutoResume.isStop(PLAYING, PAUSED));
            is(true, AutoResume.isStop(PLAYING, STOPPED));
            is(true, AutoResume.isStop(PLAYING, ERROR));
            is(true, AutoResume.isStop(PLAYING, NONE));
            is(true, AutoResume.isStop(BUFFERING, PAUSED));   // gave up after buffering
            is(true, AutoResume.isStop(BUFFERING, ERROR));
            is(true, AutoResume.isStop(CONNECTING, STOPPED));
            is(true, AutoResume.isStop(SKIPPING_TO_NEXT, PAUSED));
        });
        check("buffering, skipping and changes between stopped states are not stops", () -> {
            final int SKIPPING_TO_NEXT = 10;
            is(false, AutoResume.isStop(PLAYING, BUFFERING));      // a song change: no internet check
            is(false, AutoResume.isStop(PLAYING, SKIPPING_TO_NEXT));
            is(false, AutoResume.isStop(BUFFERING, PLAYING));
            is(false, AutoResume.isStop(PLAYING, PLAYING));
            is(false, AutoResume.isStop(PAUSED, STOPPED));          // already stopped
            is(false, AutoResume.isStop(NONE, PAUSED));
            is(false, AutoResume.isStop(STOPPED, ERROR));
        });
        check("state numbers match android.media.session.PlaybackState", () -> {
            is(0, AutoResume.NONE); is(1, AutoResume.STOPPED); is(2, AutoResume.PAUSED);
            is(3, AutoResume.PLAYING); is(7, AutoResume.ERROR);
        });
        if (failures > 0) { System.out.println(failures + " failed"); System.exit(1); }
        System.out.println("test-autoresume: all passed");
    }
}
