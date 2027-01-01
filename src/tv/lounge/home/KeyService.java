package tv.lounge.home;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * On this TV the firmware sends the Home button straight to the stock launcher
 * (CvteHomeManager.startTVOrHome), ignoring the default home app. Accessibility
 * services see key presses before that code runs, so this service takes Home
 * and opens our screen instead. The stock launcher stays enabled, so if this
 * service is ever off, Home still works (it just opens the stock screen).
 *
 * Press Home: home screen. Hold Home: Control Centre. Sources: our input list.
 */
public class KeyService extends AccessibilityService {

    static final String STOCK_LAUNCHER = "com.cvte.tv.launcher.saturn";
    static final String STOCK_HOME_CLASS = "com.cvte.tv.launcher.saturn.home.MainActivity";
    static final long HOLD_MS = 600;

    // The TV maker's own buttons. Their key codes are not standard Android numbers, so they
    // are looked up by name on the TV (0 if a firmware does not have them).
    static final int KEY_SOURCE = KeyEvent.keyCodeFromString("KEYCODE_KEY_SOURCE");
    static final int KEY_TVSETUP = KeyEvent.keyCodeFromString("KEYCODE_KEY_TVSETUP");

    /** This service while it is on, for the phone remote (Remote.java). */
    static volatile KeyService running;

    /** True while the person has chosen to open the stock screen from ours. */
    static volatile boolean allowStock = false;

    private long downAt;
    private boolean held;

    /*
     * Answer every key at once and open screens afterwards (handler.post). Android waits only
     * about 0.5 s for this answer; past that it hands the key on to the firmware as if we had
     * not taken it. Starting an activity inside onKeyEvent took longer than that while Spotify
     * was playing, so Home leaked: the firmware opened HDMI, took the sound, and the music
     * stopped.
     */
    private void later(final Runnable r) { handler.post(r); }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        lastKeyAt = SystemClock.elapsedRealtime(); // any press keeps the TV on after a power cut
        if (code == KeyEvent.KEYCODE_TV_INPUT || (KEY_SOURCE != KeyEvent.KEYCODE_UNKNOWN && code == KEY_SOURCE)) {
            // Sources opens our input list instead of the stock screen's.
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) later(() -> openInputs(this));
            return true;
        }
        if (KEY_TVSETUP != KeyEvent.KEYCODE_UNKNOWN && code == KEY_TVSETUP) {
            // The TV setup button opens our Control Centre (inputs, photos, settings).
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) later(() -> open(this, true));
            return true;
        }
        if (code == KeyEvent.KEYCODE_GUIDE) {
            // The Hisense EPG button: this TV has no channel guide, so it opens the All apps list.
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) later(() -> shortcut(this, "apps"));
            return true;
        }
        if (code == KeyEvent.KEYCODE_F12) {
            // The Hisense remote's Power button (key.xml maps it to F12): the power menu.
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) later(() -> PowerMenu.open(this));
            return true;
        }
        String app = hisenseApp(code);
        if (app != null || (code >= KeyEvent.KEYCODE_F4 && code <= KeyEvent.KEYCODE_F8)) {
            // The Hisense remote's own buttons (key.xml maps them to F1 to F8): Netflix (opens Apple TV), YouTube
            // (SmartTube here), Google Play, TV (back to the last input, HDMI 1 here),
            // 123 (Android's Settings), PVR (the last app), R/G/Y/B (the photo slideshow)
            // and TXT (the phone remote).
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                later(() -> {
                    try {
                        if (code == KeyEvent.KEYCODE_F4) TvActivity.resume(this);
                        // Not the TV maker's Settings: over HDMI it only shows a small input panel.
                        else if (code == KeyEvent.KEYCODE_F5) startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        else if (code == KeyEvent.KEYCODE_F6) lastApp();
                        else if (code == KeyEvent.KEYCODE_F7) shortcut(this, "slideshow");
                        else if (code == KeyEvent.KEYCODE_F8) shortcut(this, "phone");
                        else launchApp(app);
                    } catch (RuntimeException e) {
                        android.util.Log.w("Lounge", "hisense: key " + code + " failed", e);
                    }
                });
            }
            return true;
        }
        if (event.getKeyCode() != KeyEvent.KEYCODE_HOME) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() == 0) {
                downAt = SystemClock.uptimeMillis();
                held = false;
            } else if (!held && SystemClock.uptimeMillis() - downAt >= HOLD_MS) {
                held = true;
                allowStock = false;
                later(() -> open(this, true));
            }
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
            if (!held && !event.isCanceled()) {
                if (SystemClock.uptimeMillis() - downAt >= HOLD_MS) {
                    later(() -> open(this, true)); // remotes that send no repeats while held
                } else {
                    allowStock = false;
                    homeAt = SystemClock.uptimeMillis();
                    later(() -> open(this, false));
                }
            }
            held = false;
        }
        return true; // consume Home, so the firmware never sees it
    }

    // ------------------------------------------------------------------ last app (Hisense PVR)
    // Window changes tell us which app is in front. The last two apps (ones with a launcher
    // entry, not Lounge or the stock launcher) are kept: PVR swaps between them, and from
    // Lounge's Home it reopens the app just left.

    private String frontPkg, lastApp, prevApp;
    private final java.util.Map<String, Boolean> launchable = new java.util.HashMap<>();

    private void noteFront(String pkg) {
        if (pkg.equals(getPackageName()) || pkg.equals(STOCK_LAUNCHER)) { frontPkg = pkg; return; }
        Boolean ok = launchable.get(pkg);
        if (ok == null) {
            android.content.pm.PackageManager pm = getPackageManager();
            ok = pm.getLeanbackLaunchIntentForPackage(pkg) != null || pm.getLaunchIntentForPackage(pkg) != null;
            launchable.put(pkg, ok);
        }
        if (!ok) return; // a volume bar or other system window: the app behind is still in front
        frontPkg = pkg;
        if (pkg.equals(lastApp)) return;
        prevApp = lastApp;
        lastApp = pkg;
    }

    private void lastApp() {
        String target = lastApp != null && lastApp.equals(frontPkg) ? prevApp : lastApp;
        if (target == null) {
            android.widget.Toast.makeText(this, "No earlier app yet", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        launchApp(target);
    }

    /** Opens Home and runs a Hisense shortcut there (HomeActivity.EXTRA_SHORTCUT). */
    static void shortcut(Context context, String which) {
        Intent intent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .setComponent(new ComponentName(context, HomeActivity.class))
                .putExtra(HomeActivity.EXTRA_SHORTCUT, which)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        allowStock = false;
        context.startActivity(intent);
    }

    /** The app a Hisense app button opens, or null if the key is not one of them. */
    private static String hisenseApp(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_F1: return "com.apple.atve.androidtv.appletv"; // the Netflix button opens Apple TV
            case KeyEvent.KEYCODE_F2: return "org.smarttube.stable"; // the YouTube button
            case KeyEvent.KEYCODE_F3: return "com.android.vending";
            default: return null;
        }
    }

    private void launchApp(String pkg) {
        android.content.pm.PackageManager pm = getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(pkg);
        if (i == null) {
            android.widget.Toast.makeText(this, "That app isn't installed", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(i); } catch (RuntimeException e) { android.util.Log.w("Lounge", "hisense: can't open " + pkg, e); }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkg = event.getPackageName();
        CharSequence cls = event.getClassName();
        if (pkg == null || cls == null) return;
        noteFront(pkg.toString());
        // Backup: a stock launcher screen came up (switching the TV on, or a path we did not
        // catch). Any of its screens counts, not only its home page.
        String name = cls.toString();
        if (MEDIA_PKG.contentEquals(pkg)) {
            // The TV's USB browser pops up by itself whenever a drive is found (power-on too).
            // Only let it through when the person chose "Media and USB".
            if (!mediaChosen) { // check at once, then again in case it was not in front yet
                handler.post(this::dismissMedia);
                handler.postDelayed(this::dismissMedia, 120);
                handler.postDelayed(this::dismissMedia, 300);
            }
            return;
        }
        // Back in Lounge. Ignore Lounge's own windows for a moment after choosing the browser:
        // the input screen closing can report after the browser has opened.
        if (getPackageName().contentEquals(pkg) && SystemClock.uptimeMillis() - mediaChosenAt > 2000) mediaChosen = false;
        if (STOCK_LAUNCHER.contentEquals(pkg) && name.startsWith(STOCK_LAUNCHER) && !allowStock) {
            open(this, false);
        } else if (bootTv && STOCK_TV.contentEquals(pkg)) {
            // Power-on straight into the last input: show Home instead (once; after
            // that the TV's own input screen opens normally when chosen).
            bootTv = false;
            openAfterPowerOn();
        } else if (STOCK_TV.contentEquals(pkg) && SystemClock.uptimeMillis() - homeAt
                < (name.endsWith(".TvSettingActivity") ? LEAK_SCREEN_MS : LEAK_MS)) {
            // The Home press leaked to the firmware: when the TV is short of memory (music
            // playing) this app can answer the key too late, Android then hands it on and the
            // firmware opens the last input on top of Home. Undo that: Android back on screen,
            // then Home.
            android.util.Log.i("Lounge", "home leak: input screen " + (SystemClock.uptimeMillis() - homeAt) + " ms after Home, undone");
            homeAt = 0;
            undoInput();
            open(this, false);
        }
    }

    static final String MEDIA_PKG = "com.cvte.tv.media";
    /** True from choosing "Media and USB" until a Lounge screen shows again. */
    static volatile boolean mediaChosen;
    static volatile long mediaChosenAt;

    /** Closes the USB browser's popup with Back, only if it is still the window in front. */
    private long mediaBackAt;

    private void dismissMedia() {
        if (mediaChosen) return;
        // One Back at a time: a second one while the popup closes could reach the input screen.
        if (SystemClock.uptimeMillis() - mediaBackAt < 500) return;
        try {
            android.view.accessibility.AccessibilityNodeInfo root = getRootInActiveWindow();
            CharSequence front = root == null ? null : root.getPackageName();
            if (front != null && MEDIA_PKG.contentEquals(front)) {
                mediaBackAt = SystemClock.uptimeMillis();
                performGlobalAction(GLOBAL_ACTION_BACK);
            }
        } catch (RuntimeException ignored) { }
    }

    /** How long after our Home press the firmware's input screen counts as a leaked press. */
    static final long LEAK_MS = 3000; // the leaked screen came 0.6 to 1 s after the press
    /**
     * The same for the full input screen itself, which nobody opens by hand here (Sources opens
     * Lounge's own list). With an app still starting it can take many seconds to appear: on
     * 31 December 2026 one stayed up for 16 s until Home was pressed again.
     */
    static final long LEAK_SCREEN_MS = 12_000;
    private volatile long homeAt;

    /** Switches the TV back to Android's own source after the firmware opened an input. */
    private void undoInput() {
        // Before the user is unlocked the preferences cannot be read: just open Home then.
        android.os.UserManager um = getSystemService(android.os.UserManager.class);
        if (um != null && !um.isUserUnlocked()) return;
        final android.content.SharedPreferences prefs =
                getSharedPreferences("home", MODE_PRIVATE); // HomeActivity's preferences
        prefs.edit().putInt("input_on", 0).apply();
        TvInputs.connect(getApplication(), () -> new Thread(() -> TvInputs.backToAndroid(prefs),
                "input-undo").start());
    }

    /** Replaces the firmware's power-on input view: our input screen if one was on, else Home. */
    private void openAfterPowerOn() {
        if (TvActivity.wasShowingInput(this)) TvActivity.resume(this);
        else open(this, false);
    }

    /** The firmware's full-screen input view, which it may open at power-on. */
    static final String STOCK_TV = "com.cvte.tv.setting";
    /** True from a cold start until Home has replaced the first screen the firmware opened. */
    private volatile boolean bootTv;

    @Override
    public void onInterrupt() {
    }

    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private long watchUntil;

    /**
     * Switching the TV on, the firmware opens the stock launcher, sometimes before this
     * service is running and so before we would see it open. For a while after start-up
     * and after every screen-on, look at what is on screen and replace the stock launcher.
     */
    private final Runnable watch = new Runnable() {
        @Override public void run() {
            try {
                android.view.accessibility.AccessibilityNodeInfo root = getRootInActiveWindow();
                if (root != null) {
                    CharSequence pkg = root.getPackageName();
                    if (pkg != null && STOCK_LAUNCHER.contentEquals(pkg) && !allowStock) open(KeyService.this, false);
                    else if (pkg != null && bootTv && STOCK_TV.contentEquals(pkg)) { bootTv = false; openAfterPowerOn(); }
                    else if (pkg != null && "tv.lounge.home".contentEquals(pkg)) bootTv = false;
                }
            } catch (RuntimeException ignored) { }
            if (SystemClock.uptimeMillis() < watchUntil) handler.postDelayed(this, 1500);
        }
    };

    private final android.content.BroadcastReceiver screenOn = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { markPower("on"); startWatch(20_000); savePowerMode(c); }
    };

    private final android.content.BroadcastReceiver screenOff = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { if (!shuttingDown) markPower("asleep"); }
    };

    // ------------------------------------------------------------------ power cuts
    /*
     * After a power cut (and after a full power-off) the TV's start-up firmware ignores the
     * Hisense remote; only the original remote and the TV's button can start it. Tested 31 Dec
     * 2026: not even with the Hisense code first in the wake list the TV's IR service saves in
     * flash (deviceinfo, from the KEY_POWER lines of key.xml). Changing that firmware could leave
     * the TV unable to start, so it is left alone.
     * So the TV is set (factory menu, General setting, Power mode: On) to start whenever power
     * comes back, and here it goes back to standby, whether it was in standby or on before the
     * cut (the owner asked for standby after every cut). Standby is a light sleep the Hisense
     * remote wakes from, and the power menu has no Power off for the same reason (PowerMenu).
     * This happens only while Power mode is On, read from the board's library. With Standby the
     * TV does not start by itself, so a fresh start is a remote's or the TV button's, and Lounge
     * leaves the TV on. With Last it starts by itself only if it was on before the cut, which is
     * what Last is for: it stays on.
     * The state is kept in device storage, readable at power-on before the user is unlocked:
     *   on      the screen was on: a fresh start means the power came back while watching
     *   asleep  standby, which on this TV is a light sleep: waking from it is not a fresh start,
     *           so a fresh start found in this state means the power came back
     *   off     a Restart from the power menu: the next start is the owner's, stay on
     */
    static final String POWER_STATE = "power_state";
    // From this service starting, which is after Android has started: the IR service (a vendor
    // service that starts long before) has loaded the code by then. Short, so the TV is back in
    // standby as soon as it can be; the owner asked for that over a chance to keep it on.
    static final long BACK_TO_SLEEP_MS = 3_000;
    private static boolean powerChecked;
    /** The last key the TV received, any remote; 0 since this start-up. */
    static volatile long lastKeyAt;

    private android.content.SharedPreferences bootPrefs() {
        return createDeviceProtectedStorageContext().getSharedPreferences("boot", MODE_PRIVATE);
    }

    /** commit, not apply: standby follows straight after the screen goes off. */
    void markPower(String state) {
        try { bootPrefs().edit().putString(POWER_STATE, state).commit(); } catch (RuntimeException ignored) { }
    }

    // How long to wait for the board's library to say which Power mode is set.
    static final long POWER_MODE_WAIT_MS = 15_000;
    // The factory Power mode last read from the board's library (TvInputs.powerMode).
    static final String POWER_MODE = "power_mode";

    private void checkPowerCut() {
        if (powerChecked) return;
        powerChecked = true;
        String read;
        try { read = bootPrefs().getString(POWER_STATE, "on"); } catch (RuntimeException e) { read = "on"; }
        final String was = read;
        markPower("on");
        if ("off".equals(was)) { notePower(was, "stayed on: started after a Restart"); return; }
        lastKeyAt = 0; // only presses from now on count, not keys the firmware sends while starting
        // Only with Power mode On does Lounge put it back to standby (see above), so ask for it.
        TvInputs.connect(getApplication(), () -> { });
        long start = SystemClock.uptimeMillis();
        handler.postAtTime(() -> decideAfterStart(was, start), POWER_CUT, start + BACK_TO_SLEEP_MS);
    }

    private void decideAfterStart(String was, long start) {
        if (lastKeyAt != 0) { notePower(was, "stayed on: a key was pressed"); return; }
        if (!TvInputs.powerModeReady() && SystemClock.uptimeMillis() - start < POWER_MODE_WAIT_MS) {
            // Asked again: a first try made before the unlock may never answer. TvInputs makes a
            // new try only when the last one is 5 s old, so this is not a request every 500 ms.
            TvInputs.connect(getApplication(), () -> { });
            handler.postAtTime(() -> decideAfterStart(was, start), POWER_CUT, SystemClock.uptimeMillis() + 500);
            return;
        }
        new Thread(() -> {
            String saved = null;
            try { saved = bootPrefs().getString(POWER_MODE, null); } catch (RuntimeException ignored) { }
            String read = TvInputs.powerMode();
            // Not saved here: so early, the library may still give its default (On). savePowerMode
            // saves it once the TV has been up a minute. Putting the TV to standby when the owner
            // just woke it is the worst mistake, so a live answer that differs from the saved one
            // keeps the TV on.
            String mode = read == null ? saved
                    : saved == null || saved.equals(read) ? read
                    : "AC_POWER_MODE_UNSURE";
            String how = (read == null ? "saved " : "") + "power mode " + (mode != null && mode.endsWith("UNSURE") ? read + " but saved " + saved : mode)
                    + " (" + (SystemClock.uptimeMillis() - start) + " ms)";
            handler.postAtTime(() -> {
                if (running != KeyService.this) return; // the service stopped meanwhile
                if (lastKeyAt != 0) { notePower(was, "stayed on: a key was pressed"); return; }
                // A late answer must not put the TV to standby under someone already watching.
                if (SystemClock.uptimeMillis() - start > POWER_MODE_WAIT_MS + 5_000) { notePower(was, "stayed on: " + how + ", decided too late"); return; }
                if (mode != null && !mode.endsWith("BOOTUP")) {
                    notePower(was, "stayed on: " + how + ", so a remote or the TV's button started it");
                    return;
                }
                // On, or never read (the TV has been on On since this was added): the power came
                // back. Back to standby, the power menu's Standby.
                boolean ok = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
                notePower(was, "back to standby, " + how + ": " + (ok ? "ok" : "failed"));
            }, POWER_CUT, SystemClock.uptimeMillis());
        }, "lounge-power-mode").start();
    }

    private static volatile long modeSavedAt;

    /**
     * Saves the factory Power mode for the next start, so a change made in the factory menu is
     * known even if the board's library is slow to answer then. Called when the screen comes on
     * and when Home shows (the factory menu is opened from Home). At most every 5 s, and not in
     * the first minute after power-on, when the library may still give its default.
     */
    static void savePowerMode(Context c) {
        if (!TvInputs.powerModeReady() || SystemClock.elapsedRealtime() < 60_000) return;
        long now = SystemClock.uptimeMillis();
        if (modeSavedAt != 0 && now - modeSavedAt < 5_000) return;
        modeSavedAt = now;
        Context store = c.getApplicationContext().createDeviceProtectedStorageContext();
        new Thread(() -> {
            String mode = TvInputs.powerMode();
            if (mode == null) return;
            try { store.getSharedPreferences("boot", MODE_PRIVATE).edit().putString(POWER_MODE, mode).apply(); } catch (RuntimeException ignored) { }
        }, "lounge-power-mode-save").start();
    }

    /** Logs the start-up decision and keeps it: the TV's log is too small to still hold it later. */
    private void notePower(String was, String what) {
        String line = new java.util.Date() + ": started while " + was + "; " + what;
        android.util.Log.i("Lounge", "power: " + line);
        try { bootPrefs().edit().putString("last_check", line).commit(); } catch (RuntimeException ignored) { }
    }

    private static final Object POWER_CUT = new Object(); // the token of the step above

    /** Set once Android announces a shutdown; the screens that stop after it are not exits. */
    static volatile boolean shuttingDown;

    /** How soon before a shutdown leaving an input still counts as "was watching it". */
    static final long SHUTDOWN_LEFT_MS = 20_000;

    private final android.content.BroadcastReceiver shutdown = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            shuttingDown = true; // the input screen stops after this; it must not count as an exit
            // Not marked "off" here: when the mains fails, this TV shuts Android down cleanly in
            // its last moment of power, so a shutdown is not the owner's choice. Only the power
            // menu's Restart marks "off" (PowerMenu).
            try {
                android.content.SharedPreferences p = getSharedPreferences("home", MODE_PRIVATE);
                int on = p.getInt("input_on", -1);
                int left = p.getInt("left_input", -1);
                long ago = SystemClock.elapsedRealtime() - p.getLong("left_at", -SHUTDOWN_LEFT_MS * 10);
                int resume = on >= 0 && on == p.getInt("last_input", -1) ? on
                        : left >= 0 && ago < SHUTDOWN_LEFT_MS ? left : -1;
                if (resume >= 0) {
                    p.edit().putInt("resume_input", resume).commit();
                    TvActivity.markResume(KeyService.this, resume);
                }
            } catch (RuntimeException ignored) { } // locked user: nothing saved to resume
        }
    };

    private void startWatch(long forMs) {
        allowStock = false;
        watchUntil = SystemClock.uptimeMillis() + forMs;
        handler.removeCallbacks(watch);
        handler.post(watch);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // Fresh power-on: Android creates this service about 1.5 s before it connects, and
        // it connects only after the boot animation has ended, by when the stock launcher
        // (which the firmware opens at boot) is already on screen. Opening Home here puts
        // Lounge up while the boot animation still covers the screen.
        if (SystemClock.elapsedRealtime() < 120_000) open(this, false);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        running = this; // the phone remote moves the selection through this service
        // directBootAware (see the manifest): at power-on this runs seconds before the user
        // is unlocked, so it can replace the stock screen early. Saved files (the photo
        // frame) can only be opened after the unlock.
        android.os.UserManager um = getSystemService(android.os.UserManager.class);
        if (um == null || um.isUserUnlocked()) {
            startPhotos();
        } else {
            registerReceiver(unlocked, new android.content.IntentFilter(Intent.ACTION_USER_UNLOCKED));
        }
        bootTv = SystemClock.elapsedRealtime() < 120_000; // only a fresh power-on
        if (bootTv) checkPowerCut(); // before the screen receivers can overwrite the saved state
        registerReceiver(screenOn, new android.content.IntentFilter(Intent.ACTION_SCREEN_ON));
        registerReceiver(screenOff, new android.content.IntentFilter(Intent.ACTION_SCREEN_OFF));
        registerReceiver(shutdown, new android.content.IntentFilter(Intent.ACTION_SHUTDOWN));
        // Fresh power-on: this runs just before the screen lights up, so open Home now
        // rather than waiting to see the stock screen appear.
        if (bootTv) open(this, false);
        startWatch(45_000);
        holdWifi();
    }

    private android.net.wifi.WifiManager.WifiLock wifiLock;

    /**
     * Wi-Fi and Bluetooth share one 2.4 GHz radio here. With Wi-Fi power save on, the radio
     * dozes between beacons and, while a Bluetooth speaker plays, misses its Wi-Fi turns until
     * the router drops it. A high-performance lock makes Android switch power save off.
     */
    private void holdWifi() {
        if (wifiLock != null) return;
        android.net.wifi.WifiManager wm = getApplicationContext().getSystemService(android.net.wifi.WifiManager.class);
        if (wm == null) return;
        wifiLock = wm.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "lounge:no-power-save");
        wifiLock.setReferenceCounted(false);
        wifiLock.acquire();
    }

    private final android.content.BroadcastReceiver unlocked = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            try { unregisterReceiver(this); } catch (IllegalArgumentException ignored) { }
            startPhotos();
        }
    };

    private void startPhotos() {
        PhotoServer.get(this); // the frame can receive photos from start-up, before Home is opened
        Helper.start(this);    // keys, taps and scrolls for every app (its key is a saved file)
        keepHome();
    }

    /**
     * The stock launcher is switched off on this TV (it ran ads and used 56 MB). If Android has
     * dropped Lounge as Home, as a force-stop does, ask the helper to set it back, so the TV is
     * never left without a Home. Runs off the main thread: the helper takes a few seconds to start.
     */
    // A force-stop can also unbind this service, so this is a best effort, not a guarantee.
    private void keepHome() {
        if (isHome(this)) return;
        new Thread(() -> {
            for (int attempt = 1; attempt <= 5; attempt++) {
                boolean ok = Helper.home(60_000);
                android.util.Log.i("Lounge", "home: Lounge was not Home; set back try " + attempt + ": " + (ok ? "ok" : "failed"));
                if (ok || isHome(this)) return;
                try { Thread.sleep(60_000); } catch (InterruptedException e) { return; }
            }
        }, "keep-home").start();
    }

    /** Whether Lounge holds the Home role (resolving HOME is not enough: Settings' fallback answers). */
    static boolean isHome(Context c) {
        android.app.role.RoleManager rm = c.getSystemService(android.app.role.RoleManager.class);
        return rm == null || rm.isRoleHeld(android.app.role.RoleManager.ROLE_HOME);
    }

    @Override
    public void onDestroy() {
        if (running == this) running = null;
        handler.post(Pointer::drop);
        handler.removeCallbacks(watch);
        handler.removeCallbacksAndMessages(POWER_CUT);
        try { unregisterReceiver(screenOn); } catch (IllegalArgumentException ignored) { }
        try { unregisterReceiver(screenOff); } catch (IllegalArgumentException ignored) { }
        try { unregisterReceiver(shutdown); } catch (IllegalArgumentException ignored) { }
        try { unregisterReceiver(unlocked); } catch (IllegalArgumentException ignored) { }
        if (wifiLock != null) { wifiLock.release(); wifiLock = null; }
        super.onDestroy();
    }

    /**
     * Android removes an app's accessibility service from the enabled list whenever the app
     * is force-stopped (an update, a compile, a memory manager). Without it, Home goes to the
     * firmware, which opens the last input and then the stock screen. Home calls this each
     * time it shows, so the handler comes back by itself. Needs WRITE_SECURE_SETTINGS,
     * granted by install.ps1; without the grant this does nothing.
     */
    static void ensureEnabled(Context context) {
        try {
            android.content.ContentResolver cr = context.getContentResolver();
            String me = new ComponentName(context, KeyService.class).flattenToString();
            String list = android.provider.Settings.Secure.getString(cr,
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (list != null) {
                for (String s : list.split(":")) {
                    ComponentName c = ComponentName.unflattenFromString(s);
                    if (c != null && c.flattenToString().equals(me)) return; // already on
                }
            }
            String next = (list == null || list.isEmpty() || "null".equals(list)) ? me : list + ":" + me;
            android.provider.Settings.Secure.putString(cr,
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next);
            android.provider.Settings.Secure.putInt(cr,
                    android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1);
        } catch (SecurityException ignored) {
            // Permission not granted on this TV: install.ps1 turns the handler on instead.
        }
    }

    static void openInputs(Context context) {
        Intent intent = new Intent(context, TvActivity.class)
                .putExtra(TvActivity.EXTRA_PICK, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            context.startActivity(intent);
        } catch (RuntimeException ignored) {
        }
    }

    static void open(Context context, boolean controlCentre) {
        Intent intent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .setComponent(new ComponentName(context, HomeActivity.class))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        if (controlCentre) intent.putExtra(HomeActivity.EXTRA_CONTROL, true);
        try {
            context.startActivity(intent);
        } catch (RuntimeException ignored) {
            // Never let a failed start take the service down.
        }
    }
}
