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

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkg = event.getPackageName();
        CharSequence cls = event.getClassName();
        if (pkg == null || cls == null) return;
        // Backup: a stock launcher screen came up (switching the TV on, or a path we did not
        // catch). Any of its screens counts, not only its home page.
        String name = cls.toString();
        if (STOCK_LAUNCHER.contentEquals(pkg) && name.startsWith(STOCK_LAUNCHER) && !allowStock) {
            open(this, false);
        } else if (bootTv && STOCK_TV.contentEquals(pkg)) {
            // Power-on straight into the last input: show Home instead (once; after
            // that the TV's own input screen opens normally when chosen).
            bootTv = false;
            open(this, false);
        } else if (STOCK_TV.contentEquals(pkg) && SystemClock.uptimeMillis() - homeAt < LEAK_MS) {
            // The Home press leaked to the firmware: when the TV is short of memory (music
            // playing) this app can answer the key too late, Android then hands it on and the
            // firmware opens the last input on top of Home. Undo that: Android back on screen,
            // then Home.
            homeAt = 0;
            undoInput();
            open(this, false);
        }
    }

    /** How long after our Home press the firmware's input screen counts as a leaked press. */
    static final long LEAK_MS = 3000; // the leaked screen came 0.6 to 1 s after the press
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
                    else if (pkg != null && bootTv && STOCK_TV.contentEquals(pkg)) { bootTv = false; open(KeyService.this, false); }
                    else if (pkg != null && "tv.lounge.home".contentEquals(pkg)) bootTv = false;
                }
            } catch (RuntimeException ignored) { }
            if (SystemClock.uptimeMillis() < watchUntil) handler.postDelayed(this, 1500);
        }
    };

    private final android.content.BroadcastReceiver screenOn = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { startWatch(20_000); }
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
        registerReceiver(screenOn, new android.content.IntentFilter(Intent.ACTION_SCREEN_ON));
        bootTv = SystemClock.elapsedRealtime() < 120_000; // only a fresh power-on
        // Fresh power-on: this runs just before the screen lights up, so open Home now
        // rather than waiting to see the stock screen appear.
        if (bootTv) open(this, false);
        startWatch(45_000);
    }

    private final android.content.BroadcastReceiver unlocked = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            try { unregisterReceiver(this); } catch (IllegalArgumentException ignored) { }
            startPhotos();
        }
    };

    private void startPhotos() {
        PhotoServer.get(this); // the frame can receive photos from start-up, before Home is opened
    }

    @Override
    public void onDestroy() {
        if (running == this) running = null;
        handler.post(Pointer::drop);
        handler.removeCallbacks(watch);
        try { unregisterReceiver(screenOn); } catch (IllegalArgumentException ignored) { }
        try { unregisterReceiver(unlocked); } catch (IllegalArgumentException ignored) { }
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
