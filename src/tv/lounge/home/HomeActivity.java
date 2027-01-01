package tv.lounge.home;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The home screen. Your photos fill the background; on the left the time, a
 * greeting and the weather; on the right your favourite apps as cards; along
 * the top a slim bar for Home, Apps, Photos, TV inputs and Settings; bottom
 * right a code to scan for sending photos from a phone.
 */
public class HomeActivity extends Activity {

    static final String EXTRA_CONTROL = "control_centre";
    /** A Hisense remote shortcut (KeyService): "slideshow" (R/G/Y/B), "phone" (TXT) or "apps" (EPG). */
    static final String EXTRA_SHORTCUT = "shortcut";

    /** Runs the shortcut an intent asks for; true if it asked for one. */
    private boolean shortcut(Intent intent) {
        String s = intent.getStringExtra(EXTRA_SHORTCUT);
        if (s == null || !built) return false;
        intent.removeExtra(EXTRA_SHORTCUT); // once: not again when the screen is rebuilt
        hideControl();
        hideApps();
        if ("slideshow".equals(s)) { if (!ambient) startAmbient(); }
        else if ("phone".equals(s)) { endAmbient(); phoneRemote(); }
        else if ("apps".equals(s)) { endAmbient(); showApps(); }
        return true;
    }
    static final long SHOW_MS = 10_000;           // photo in the slideshow
    static final long IDLE_MS = 5 * 60_000;       // untouched Home starts the slideshow
    static final long WEATHER_MS = 30 * 60_000;
    /** The clock slideshow (screensaver). Off for now: it did not look right on the TV. */
    static final boolean SCREENSAVER = false;
    /** Slow zoom on the photo behind Home. Off: too costly for this TV (see showSlide). */
    static final boolean DRIFT = false;

    // ---- Look. Change these to restyle the whole screen. ----
    static final int WHITE = 0xFFFFFFFF;
    static final int SOFT = 0xB8FFFFFF;          // secondary text
    static final int FAINT = 0x8CFFFFFF;         // labels
    static final int INK = 0xFF0A0A0B;           // the dark the photo fades into
    static final int DARK_TEXT = 0xFF111111;
    // Plus Jakarta Sans, variable weight (OFL, see assets/jakarta-OFL.txt). Kept at the top of
    // assets: the Windows build tool writes sub-folder paths with a backslash.
    static final String FONT = "jakarta.ttf";

    // Card size and the gap between cards, in dp.
    static final int CARD_W = 264, CARD_H = 304;
    /** How much of each card under the front one shows at its right edge, and how many show. */
    static final int CARD_PEEK = 9, CARDS_UNDER = 2;
    /** Open, the cards stand this far apart. They close again after this long without a press. */
    static final int CARD_GAP = 20;
    static final long CARDS_CLOSE_MS = 5_000, CARDS_CLOSE_MOUSE_MS = 30_000;
    // Room around the row so a raised card is never cut off.
    static final int ROW_PAD_X = 20, ROW_PAD_Y = 30;

    /** Keys the slideshow lets through untouched: volume and media controls. */
    static final Set<Integer> PASS_THROUGH = new HashSet<>(Arrays.asList(
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_HEADSETHOOK));

    /** First run only: these become the cards on Home, in this order, if installed. */
    static final String[] DEFAULT_FAVOURITES = {
            "org.smarttube.stable",               // YouTube for this TV (the official app refuses to run here)
            "com.amazon.amazonvideo.livingroom",
            "com.spotify.tv.android",
            "com.rmedia.rplayer",
            "com.cricfytv.sports",
            "com.android.vending",
    };

    /** Put on Home once, when first seen installed after the first run. */
    static final String[] ADDED_LATER = {
            "com.apple.atve.androidtv.appletv",   // Apple TV
            "com.phlox.tvwebbrowser.gecko",       // TV Bro, the web browser
            "com.phlox.tvwebbrowser",             // TV Bro's light build (the TV's own web engine)
    };

    /** Names shown instead of the app's own, where two apps share one or the app's own shouts. */
    static final Map<String, String> LABELS = new HashMap<>();
    static {
        LABELS.put("com.phlox.tvwebbrowser", "TV Bro Lite");
        LABELS.put("com.cvte.tv.steward", "TV Assistant"); // its own name is "TV ASSISTANT"
    }

    static String label(String pkg, CharSequence own) {
        String l = LABELS.get(pkg);
        return l != null ? l : String.valueOf(own);
    }

    /** A short line under the app's name on its card. */
    static final Map<String, String> BLURBS = new HashMap<>();
    static {
        BLURBS.put("org.smarttube.stable", "YouTube without the ads.");
        BLURBS.put("com.google.android.youtube.tv", "Videos, music and live streams.");
        BLURBS.put("com.amazon.amazonvideo.livingroom", "Films and series.");
        BLURBS.put("com.spotify.tv.android", "Music and podcasts.");
        BLURBS.put("com.cvte.tv.steward", "Free up memory, test the network.");
        BLURBS.put("com.android.vending", "Find more apps for the TV.");
        BLURBS.put("com.cricfytv.sports", "Live sport.");
        BLURBS.put("com.phlox.tvwebbrowser.gecko", "The web, made for the remote.");
        BLURBS.put("com.phlox.tvwebbrowser", "The web, light and quick.");
    }

    /** Never shown. */
    static final Set<String> HIDDEN = new HashSet<>(Arrays.asList(
            "tv.lounge.home",
            KeyService.STOCK_LAUNCHER,
            "com.android.traceur",
            "com.android.inputmethod.latin",
            "io.freemytv"));

    static final class App {
        String pkg, label;
        Drawable banner, icon;
        int tint, edge;
        Intent launch;
    }

    private final Map<String, App> apps = new LinkedHashMap<>();
    private final List<String> favourites = new ArrayList<>();

    /** Home while it is on screen, for the phone remote (Remote.java). */
    static volatile HomeActivity front;
    /** False while a dialog covers Home; its keys then go through the accessibility route. */
    private volatile boolean windowFocused = true;

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        windowFocused = hasFocus;
    }

    /**
     * A key from the phone remote while Home is on screen: handled exactly like the TV
     * remote's, through this window's own key handling (cards, top bar, Control Centre).
     */
    static boolean remoteKey(final int code) {
        final HomeActivity a = front;
        if (a == null || !a.windowFocused) return false;
        a.runOnUiThread(() -> {
            long t = android.os.SystemClock.uptimeMillis();
            boolean used = a.dispatchKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0));
            a.dispatchKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0));
            if (used) return;
            // A real key also gets Android's own focus step (from the cards up to the top bar,
            // say), which happens outside dispatchKeyEvent. Do that step here.
            int dir = code == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : code == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN
                    : code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT : code == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT : 0;
            if (dir == 0) return;
            View f = a.getCurrentFocus();
            View next = f == null ? null : f.focusSearch(dir);
            if (next != null && next != f) next.requestFocus(dir);
            else if (f != null) a.nudge(f, dir); // nowhere to go: show the press arrived
        });
        return true;
    }

    static final int FOCUS_AMBER = 0xFFF5B54A;

    /** A short push of the selection towards the arrow pressed, and back. */
    private void nudge(View v, int dir) {
        float d = dp(10);
        boolean across = dir == View.FOCUS_LEFT || dir == View.FOCUS_RIGHT;
        float sign = dir == View.FOCUS_LEFT || dir == View.FOCUS_UP ? -1 : 1;
        final float baseX = v.getTranslationX(), baseY = v.getTranslationY();
        android.view.ViewPropertyAnimator out = v.animate().setDuration(90);
        if (across) out.translationX(baseX + sign * d); else out.translationY(baseY + sign * d);
        out.withEndAction(() -> v.animate().translationX(baseX).translationY(baseY).setDuration(140).start()).start();
    }

    /** The cards on Home, in order, for the app row on the phone. */
    static List<String> homeCards(Context c) {
        String s = c.getSharedPreferences("home", MODE_PRIVATE).getString("home_cards", "");
        List<String> out = new ArrayList<>();
        for (String p : s.split(",")) if (!p.trim().isEmpty()) out.add(p.trim());
        return out;
    }
    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private PhotoServer photos;

    // Background: two layers that cross-fade. Each holds one photo.
    static final class Slot { FrameLayout root; ImageView photo; ObjectAnimator drift; }

    /**
     * Light look, after the iPhone lock screen and Apple TV: the photo is never covered in
     * white. By day it is lifted a little on a curve (black stays black, white stays white)
     * and warmed a touch; the words stay white with a soft shadow, and the screen's own
     * parts (top-bar buttons, app cards) turn light. Done once per photo, a row at a time,
     * off the UI thread.
     */
    private static Bitmap sunlit(Bitmap b) {
        Bitmap m = b.isMutable() ? b : b.copy(Bitmap.Config.ARGB_8888, true);
        if (m == null) return b;
        if (m != b) b.recycle();
        int w = m.getWidth(), h = m.getHeight();
        int[] row = new int[w];
        // Lift only as much as this photo needs: a dark photo is brought up to a bright
        // mid-tone, an already bright one is left almost as it is (lifting it washes it out).
        long sum = 0;
        int n = 0;
        for (int y = 0; y < h; y += 8) {
            m.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x += 8) {
                int c = row[x];
                sum += (((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 151 + (c & 255) * 28) >> 8;
                n++;
            }
        }
        double mean = Math.max(0.04, Math.min(0.96, sum / (255.0 * Math.max(1, n))));
        float gamma = (float) Math.max(0.8, Math.min(1.0, Math.log(0.5) / Math.log(mean)));
        int[] lut = new int[256];
        for (int i = 0; i < 256; i++) lut[i] = Math.round(255f * (float) Math.pow(i / 255f, gamma));
        for (int y = 0; y < h; y++) {
            m.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int c = row[x];
                int r = lut[(c >> 16) & 255], g = lut[(c >> 8) & 255], bl = lut[c & 255];
                bl = (bl * 97) / 100; // warm; colour kept at full strength so it never looks milky
                row[x] = 0xFF000000 | (Math.max(0, Math.min(255, r)) << 16)
                        | (Math.max(0, Math.min(255, g)) << 8) | Math.max(0, Math.min(255, bl));
            }
            m.setPixels(row, 0, w, 0, y, w, 1);
        }
        return m;
    }

    private View leftCol, qrBoxView;

    /** "Good morning" becomes "Good morning, Sam" when a name is set (setHeadline puts the name on its own line). */
    private String withName(String greeting) {
        String name = prefs == null ? "" : prefs.getString("name", "").trim();
        return name.isEmpty() ? greeting : greeting + ", " + name;
    }

    private Slot slotA, slotB;
    private boolean bgShowingA = true;
    private View scrimSide, scrimBottom, scrimTop;
    private TextView showHint;
    private List<File> slides = new ArrayList<>();
    private int slide;
    private long lastInput = android.os.SystemClock.uptimeMillis();
    private final android.util.SparseArray<Typeface> fonts = new android.util.SparseArray<>();

    // Content
    private FrameLayout ui;
    private FrameLayout words; // the greeting and the box on the right, in the background layer
    private LinearLayout navRow;
    private FrameLayout cardsRow;
    private int currentCard;
    private TextView timeLabel, timeText, headline, dateLine;
    private LinearLayout weatherBox;
    private View qrBox;
    private ImageView qrImage;
    private TextView qrCode;
    private String qrFor;

    // Overlays
    private FrameLayout appsPanel;
    private LinearLayout appsGrid;
    private LinearLayout control;
    private TextView controlTime;
    private boolean ambient;

    private String moving;
    private ObjectAnimator wiggle;
    private boolean appsDirty = true;
    private boolean resumed;
    private long weatherAt;
    private Weather.Report weather;
    private String city = "";

    private final Runnable nextSlide = new Runnable() {
        @Override public void run() {
            if (slides.size() > 1) { slide = (slide + 1) % slides.size(); showSlide(); }
            handler.postDelayed(this, slideMs());
        }
    };

    /** Home left alone for a while turns into the photo slideshow. */
    private final Runnable idleCheck = new Runnable() {
        @Override public void run() {
            boolean overlay = appsPanel.getVisibility() == View.VISIBLE || control.getVisibility() == View.VISIBLE;
            if (SCREENSAVER && !ambient && !overlay && moving == null && !slides.isEmpty()
                    && android.os.SystemClock.uptimeMillis() - lastInput >= IDLE_MS) {
                startAmbient();
            }
            handler.postDelayed(this, 30_000);
        }
    };

    /** Home's photo changes every few minutes: 5 unless chosen on the phone page (PhotoServer). */
    private long slideMs() { return ambient ? SHOW_MS : PhotoServer.intervalMinutes(prefs) * 60_000L; }

    // ---- Light and dark look. The words over the photo are white in both, as on the iPhone
    // lock screen: dark words on a photo need it covered in white. Day (sunrise to sunset
    // where the TV is): a lifted photo, a lighter warm shade only where the words need it,
    // a soft shadow under the words, and light top-bar buttons and app cards. Night: the
    // photo fades into a dark veil, and the cards take their apps' colours.
    static final int DAY_CARD = 0xFFFAF8F5;       // the light cards by day: a warm white
    static final int DAY_INK = 0xFF1D1A16;        // warm near-black on the light cards
    static final int DAY_SHADE = 0xFF2A1F15;      // the shade behind the words by day: warm, not black
    private boolean dayLook;
    private int fg, fgSoft, fgFaint, pillInk, veil, barInk, barFill;

    private void setLook(boolean day) {
        dayLook = day;
        fg = WHITE;
        fgSoft = withAlpha(fg, 0.74f);
        fgFaint = withAlpha(fg, 0.6f);
        barInk = day ? DAY_INK : WHITE;           // a top-bar icon at rest
        barFill = day ? DAY_INK : WHITE;          // a selected top-bar button
        pillInk = day ? WHITE : DARK_TEXT;        // icon and words on a selected top-bar button
        veil = day ? DAY_SHADE : INK;
    }

    /** At sunrise and sunset, rebuild Home in the other look (not while an overlay is open). */
    private void checkLook() {
        if (daytime() == dayLook || !resumed || ambient || moving != null
                || appsPanel.getVisibility() == View.VISIBLE || control.getVisibility() == View.VISIBLE) return;
        recreate();
    }

    private final BroadcastReceiver tick = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            checkLook();
            updateTime();
            if (System.currentTimeMillis() - weatherAt > WEATHER_MS) loadWeather();
        }
    };

    private final BroadcastReceiver packagesChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            appsDirty = true;
            if (resumed) refresh();
        }
    };

    // ================================================================== life cycle

    // Power-on: Android shows the home screen a few seconds before the user is unlocked,
    // and saved data cannot be read until then. Meanwhile we show only the dark backdrop.
    private boolean waiting;
    /** Fresh power-on that went straight back to an input: Home is black until it is shown. */
    private boolean resumingInput;
    /**
     * True once this instance has built Home's views. stopWaiting() rebuilds through recreate(),
     * which runs later: Home pressed during the power-on black screen calls onNewIntent, then
     * onResume on this same unbuilt instance, which crashed on the missing clock (28 Dec 2026).
     */
    private boolean built;

    private final BroadcastReceiver unlocked = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { stopWaiting(); }
    };

    private static boolean isUnlocked(Context c) {
        android.os.UserManager um = c.getSystemService(android.os.UserManager.class);
        return um == null || um.isUserUnlocked();
    }

    private void waitForUnlock() {
        waiting = true;
        // Power-on back to an input: black with a quiet "Back to HDMI 1" rather than Home's backdrop.
        if (TvActivity.mayResume(this)) {
            setContentView(resumeScreen());
        } else {
            View v = new View(this);
            v.setBackgroundResource(R.drawable.backdrop);
            setContentView(v);
        }
        registerReceiver(unlocked, new IntentFilter(Intent.ACTION_USER_UNLOCKED));
        if (isUnlocked(this)) handler.post(this::stopWaiting); // unlocked while we registered
        else handler.postDelayed(unlockPoll, 200);
    }

    private TextView resumeText;

    /** Black, with the input it is going back to in quiet text in the middle. */
    private View resumeScreen() {
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(0xFF000000);
        resumeText = new TextView(this);
        resumeText.setText(TvActivity.resumeLabel(this));
        resumeText.setTextColor(0x99FFFFFF);
        resumeText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22);
        resumeText.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        f.addView(resumeText, new FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER));
        return f;
    }

    /** The unlock broadcast reached us about 3 s after the unlock at power-on; look sooner. */
    private final Runnable unlockPoll = new Runnable() {
        @Override public void run() {
            if (!waiting) return;
            if (isUnlocked(HomeActivity.this)) stopWaiting();
            else handler.postDelayed(this, 200);
        }
    };

    private void stopWaiting() {
        if (!waiting) return;
        waiting = false;
        try { unregisterReceiver(unlocked); } catch (IllegalArgumentException ignored) { }
        recreate();
    }

    /**
     * Testing only: force the light or dark look until the app restarts.
     * adb shell am start -n tv.lounge.home/.HomeActivity --es look day   (or night, or auto)
     */
    static final String EXTRA_LOOK = "look";
    private static volatile Boolean testLook;

    private boolean daytime() {
        Boolean t = testLook;
        if (t != null) return t;
        String mode = lookMode();
        if (LOOK_LIGHT.equals(mode)) return true;
        if (LOOK_DARK.equals(mode)) return false;
        return Weather.isDaytime(this);
    }

    // ------------------------------------------------------------------ look button
    // Top bar: automatic (follows sunrise and sunset), always light, or always dark.
    // OK steps through them; the choice is kept (pref "look_mode").

    static final String LOOK_AUTO = "auto", LOOK_LIGHT = "light", LOOK_DARK = "dark";
    private LinearLayout lookPill;
    /** Set before a look change rebuilds the screen, so the button keeps the focus. */
    private static boolean refocusLook;

    private String lookMode() {
        String m = prefs == null ? LOOK_AUTO : prefs.getString("look_mode", LOOK_AUTO);
        return LOOK_LIGHT.equals(m) || LOOK_DARK.equals(m) ? m : LOOK_AUTO;
    }

    private int lookIcon() {
        String m = lookMode();
        return LOOK_LIGHT.equals(m) ? R.drawable.ic_look_light
                : LOOK_DARK.equals(m) ? R.drawable.ic_look_dark : R.drawable.ic_look_auto;
    }

    private String lookLabel() {
        String m = lookMode();
        return LOOK_LIGHT.equals(m) ? "Always light" : LOOK_DARK.equals(m) ? "Always dark" : "Light and dark: automatic";
    }

    private void nextLook() {
        String m = lookMode();
        String next = LOOK_AUTO.equals(m) ? LOOK_LIGHT : LOOK_LIGHT.equals(m) ? LOOK_DARK : LOOK_AUTO;
        prefs.edit().putString("look_mode", next).apply();
        testLook = null;
        if (daytime() != dayLook) { refocusLook = true; recreate(); return; }
        // Same look as now (for example Automatic by day, then Always light): just relabel.
        ((ImageView) lookPill.getChildAt(0)).setImageResource(lookIcon());
        ((TextView) lookPill.getChildAt(1)).setText(lookLabel());
        lookPill.setContentDescription(lookLabel());
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (getIntent() != null) readable(getIntent());
        if (!isUnlocked(this)) { waitForUnlock(); return; }
        prefs = getSharedPreferences("home", MODE_PRIVATE);
        final boolean freshStart = android.os.SystemClock.elapsedRealtime() < 180_000;
        // Power went while an input was showing: go straight back to it. Building Home first
        // flashed its full screen and kept the input waiting about 3 s, so stay black and
        // build Home only when it is next shown (onResume).
        if (freshStart && TvActivity.wasShowingInput(this)) {
            waiting = true;
            resumingInput = true;
            setContentView(resumeScreen());
            TvActivity.resume(this);
            return;
        }
        setLook(daytime());
        city = prefs.getString("loc_city", "");
        photos = PhotoServer.get(this);
        setContentView(buildScreen());
        built = true;
        // The screen paints its own backdrop; the window's would be one more full-screen pass.
        getWindow().setBackgroundDrawable(null);

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED);
        f.addAction(Intent.ACTION_PACKAGE_REPLACED);
        f.addDataScheme("package");
        registerReceiver(packagesChanged, f);
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_CONTROL, false)) {
            handler.post(this::showControl);
        }
        final Intent started = getIntent();
        if (started != null) handler.post(() -> shortcut(started));
        // If the TV was left on an input (for example after a restart), put Android back on screen.
        // The firmware may also power on straight into the last input (HDMI): on a fresh start
        // always switch back, as if we had chosen that input ourselves.
        TvInputs.connect(getApplication(), () -> new Thread(() -> {
            if (TvActivity.homeWanted) return; // the input screen hands the picture back itself
            if (freshStart && prefs.getInt("input_on", -1) < 0) prefs.edit().putInt("input_on", 0).apply();
            TvInputs.backToAndroid(prefs);
        }, "input-check").start());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (resumingInput) {
            // Safety net: Home in front with no input screen over it must not stay black.
            handler.postDelayed(() -> {
                if (resumingInput && !TvActivity.onScreen && hasWindowFocus()) {
                    resumingInput = false;
                    TvActivity.homeWanted = true;
                    stopWaiting();
                }
            }, 1500);
        }
        if (waiting || !built) return;
        resumed = true;
        KeyService.ensureEnabled(this);
        KeyService.savePowerMode(this); // a change made in the factory menu, opened from here
        if (daytime() != dayLook) { recreate(); return; } // sun rose or set while away
        KeyService.allowStock = false;
        IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(tick, f);
        updateTime();
        if (appsDirty) refresh();
        PhotoServer.listener = added -> runOnUiThread(() -> loadSlides(added));
        // A new interval chosen on the phone: count from now with the new length.
        PhotoServer.intervalChanged = () -> runOnUiThread(() -> {
            handler.removeCallbacks(nextSlide);
            handler.postDelayed(nextSlide, slideMs());
        });
        // Light, dark or automatic chosen on the phone.
        PhotoServer.lookChanged = () -> runOnUiThread(() -> {
            testLook = null;
            if (daytime() != dayLook) { recreate(); return; }
            if (lookPill != null) {
                ((ImageView) lookPill.getChildAt(0)).setImageResource(lookIcon());
                ((TextView) lookPill.getChildAt(1)).setText(lookLabel());
                lookPill.setContentDescription(lookLabel());
            }
        });
        PhotoServer.codeUsed = () -> runOnUiThread(this::phoneConnected);
        front = this;
        mouseOnCards = false;
        if (cardsOpen) { cardsOpen = false; layoutCards(currentCard, false); }
        loadSlides(false);
        updateQr();
        handler.removeCallbacks(nextSlide);
        handler.postDelayed(nextSlide, slideMs());
        lastInput = android.os.SystemClock.uptimeMillis();
        handler.removeCallbacks(idleCheck);
        handler.postDelayed(idleCheck, 30_000);
        handler.removeCallbacks(wifiCheck);
        wifiCheck.run();
        watchMedia();
        if (System.currentTimeMillis() - weatherAt > WEATHER_MS) loadWeather();
        handler.removeCallbacks(freeMemory);
        handler.postDelayed(freeMemory, 5_000);
    }

    // The TV has 1 GB. Apps that stay loaded after use (Play Store alone holds about 60 MB) make
    // everything slow, so a few seconds after Home comes back it closes the ones nobody is using.
    // Android only lets this close idle background apps, never what is on screen or playing.
    // Keep media apps (Spotify, video apps) off this list: music may be playing in the background.
    // Tools, not things people leave playing. com.google.android.gsf owns Google's idle helper
    // processes (gapps, gservices); Google services itself (gms) is always in use and is left alone.
    private static final String[] IDLE_HOGS = { "com.android.vending", "com.cvte.settings", "com.android.tv.settings",
            "com.cvte.fac.menu", "com.cvte.tv.steward", "com.google.android.gsf", "com.phlox.tvwebbrowser.gecko",
            "com.phlox.tvwebbrowser", "com.esaba.downloader", "de.szalkowski.activitylauncher.oss" };
    private static long freedAt;
    private final Runnable freeMemory = () -> {
        // Only while Home is truly in front: an overlay such as the factory menu takes the focus.
        if (!resumed || !hasWindowFocus()) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (freedAt != 0 && now - freedAt < 120_000) return;
        freedAt = now;
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            // The factory menu's service stays loaded after its menu closes: stop it first, so its
            // app is idle by the time the list below closes it.
            try {
                app.stopService(new Intent().setClassName("com.cvte.fac.menu",
                        "com.cvte.fac.menu.app.TvMenuWindowManagerService"));
                Thread.sleep(1_000);
            } catch (RuntimeException | InterruptedException ignored) { }
            android.app.ActivityManager am = app.getSystemService(android.app.ActivityManager.class);
            for (String pkg : IDLE_HOGS) {
                try { am.killBackgroundProcesses(pkg); } catch (RuntimeException ignored) { }
            }
        }, "free-memory").start();
    };

    @Override
    protected void onPause() {
        super.onPause();
        // The input screen has taken over: the label must not sit over the input's picture.
        if (resumingInput && resumeText != null) resumeText.setVisibility(View.GONE);
        hideCodeBanner();
        if (waiting || !built) return;
        resumed = false;
        stopConfetti();
        PhotoServer.listener = null;
        PhotoServer.intervalChanged = null;
        PhotoServer.lookChanged = null;
        PhotoServer.codeUsed = null;
        if (front == this) front = null;
        handler.removeCallbacks(nextSlide);
        handler.removeCallbacks(freeMemory);
        handler.removeCallbacks(idleCheck);
        handler.removeCallbacks(wifiCheck);
        handler.removeCallbacks(closeCards);
        stopWatchingMedia();
        try { unregisterReceiver(tick); } catch (IllegalArgumentException ignored) { }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { unregisterReceiver(unlocked); } catch (IllegalArgumentException ignored) { }
        try { unregisterReceiver(packagesChanged); } catch (IllegalArgumentException ignored) { }
    }

    /** Any app can open Home: extras holding a class this app doesn't have throw when first read, so those are dropped here. */
    private static void readable(Intent intent) {
        try { intent.hasExtra(""); } catch (RuntimeException e) { intent.replaceExtras((android.os.Bundle) null); }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        readable(intent);
        // Black after a power-on that went back to an input: every way to Home (the remote's
        // Home, Back on the input screen) arrives here, so build Home now.
        if (resumingInput) { resumingInput = false; TvActivity.homeWanted = true; stopWaiting(); return; }
        if (waiting || !built) return;
        if (intent.hasExtra("greeting")) { // testing only, from adb: shown until the next minute
            String said = String.valueOf(intent.getStringExtra("greeting"));
            handler.postDelayed(() -> setHeadline(said), 500); // after onResume has set the real one
            return;
        }
        if (intent.hasExtra("date")) { // testing only, from adb
            String[] p = String.valueOf(intent.getStringExtra("date")).split("-");
            try { testDay = p.length == 3 ? new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])} : null; }
            catch (NumberFormatException e) { testDay = null; } // any app can send this: never a crash
            partyDay = -1;
            updateTime(); // onResume, just after, starts the confetti
            return;
        }
        if (intent.hasExtra("photo")) { stepSlide(1); return; } // testing only, from adb: the next photo
        if (intent.hasExtra("slide")) { // testing only, from adb: steps along the cards by itself, to time them
            slideTest(Math.min(50, intent.getIntExtra("slide", 0)), 2500); // any app can send this: never for long
            return;
        }
        if (intent.hasExtra(EXTRA_LOOK)) { // testing only, from adb
            String l = intent.getStringExtra(EXTRA_LOOK);
            testLook = "day".equals(l) ? Boolean.TRUE : "night".equals(l) ? Boolean.FALSE : null;
            recreate();
            return;
        }
        if (intent.getBooleanExtra(EXTRA_CONTROL, false)) { showControl(); return; }
        if (shortcut(intent)) return;
        // Home pressed while already home: close everything, back to the first card.
        hideControl();
        hideApps();
        endAmbient();
        stopMoving();
        focusFirstCard();
    }

    @Override
    public void onBackPressed() {
        if (waiting || !built) return;
        if (ambient) { endAmbient(); return; }
        if (control.getVisibility() == View.VISIBLE) { hideControl(); return; }
        if (appsPanel.getVisibility() == View.VISIBLE) { hideApps(); return; }
        if (moving != null) { stopMoving(); return; }
        focusFirstCard();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (waiting || !built) return super.dispatchKeyEvent(e);
        lastInput = android.os.SystemClock.uptimeMillis();
        mouseOnCards = false; // the remote is in use now
        if (cardsOpen) closeCardsLater();
        // Slideshow: left and right step through the photos, OK offers to remove the
        // one on screen, volume and play/pause work as usual, any other key brings Home back.
        if (ambient && e.getKeyCode() != KeyEvent.KEYCODE_HOME) {
            int k = e.getKeyCode();
            if (PASS_THROUGH.contains(k)) return super.dispatchKeyEvent(e);
            boolean step = k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT;
            boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER;
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                if (step) stepSlide(k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                return true;
            }
            if (e.getAction() == KeyEvent.ACTION_UP && !step) {
                if (ok) photoOptions(); else endAmbient();
            }
            return true;
        }
        // Menu opens the TV's own Picture and Sound menu, as it does over an input; the
        // Assistant button and holding Home open the Control Centre.
        if (e.getKeyCode() == KeyEvent.KEYCODE_MENU && moving == null && control.getVisibility() != View.VISIBLE) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) openTvMenu();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    /** The mouse opens the cards when it comes over them and closes them as it leaves; its wheel steps through them. */
    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent e) {
        int a = e.getActionMasked();
        boolean hover = a == android.view.MotionEvent.ACTION_HOVER_MOVE || a == android.view.MotionEvent.ACTION_HOVER_ENTER;
        if (!waiting && built && !ambient && moving == null && e.isFromSource(android.view.InputDevice.SOURCE_CLASS_POINTER)
                && (hover || a == android.view.MotionEvent.ACTION_SCROLL)) {
            lastInput = android.os.SystemClock.uptimeMillis();
            boolean on = overCards(e.getRawX(), e.getRawY());
            boolean left = mouseOnCards && !on;
            mouseOnCards = on;
            if (on) setCardsOpen(true); else if (left) setCardsOpen(false);
            float wheel = e.getAxisValue(android.view.MotionEvent.AXIS_VSCROLL);
            int n = favourites.size();
            if (on && !hover && wheel != 0 && n > 1) {
                int next = (currentCard + (wheel < 0 ? 1 : n - 1)) % n;
                slideTo(next);
                cardsRow.getChildAt(next).requestFocus();
                return true;
            }
        }
        return super.dispatchGenericMotionEvent(e);
    }

    // ================================================================== layout

    private int side, screenW, screenH;

    private View buildScreen() {
        screenW = getResources().getDisplayMetrics().widthPixels;
        screenH = getResources().getDisplayMetrics().heightPixels;
        side = dp(72);
        backdrop.screenW = screenW;
        backdrop.screenH = screenH;

        FrameLayout root = new FrameLayout(this);
        // The backdrop, photos and veils live in one hardware layer. This TV's graphics chip
        // took about 80 ms a frame to draw them as five full-screen passes, so moving between
        // cards showed only two or three frames (a flash, no slide). As one layer they are
        // drawn once and reused while the cards move; only a photo change redraws them.
        FrameLayout bg = new FrameLayout(this);
        bg.setBackgroundResource(R.drawable.backdrop);
        bg.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        root.addView(bg, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout backdropHolder = root;
        root = bg; // the background views below go into the layer

        slotA = slot();
        slotB = slot();
        root.addView(slotA.root, new FrameLayout.LayoutParams(-1, -1));
        root.addView(slotB.root, new FrameLayout.LayoutParams(-1, -1));
        // The photo fades into the veil (dark at night, pale by day) where the words sit:
        // strongest on the left, along the bottom, and under the top bar. How strong is
        // worked out for each photo (see veilFor), so the words always stay readable.
        scrimSide = new View(this);
        sideVeil = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0, 0, 0});
        scrimSide.setBackground(sideVeil);
        root.addView(scrimSide, new FrameLayout.LayoutParams(-1, -1));
        scrimBottom = new View(this);
        bottomVeil = new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0, 0, 0});
        scrimBottom.setBackground(bottomVeil);
        root.addView(scrimBottom, new FrameLayout.LayoutParams(-1, (int) (screenH * 0.55f), Gravity.BOTTOM));
        scrimTop = new View(this);
        topVeil = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0, 0});
        scrimTop.setBackground(topVeil);
        root.addView(scrimTop, new FrameLayout.LayoutParams(-1, dp(180), Gravity.TOP));
        // What is playing tints Home: a deep shade of its artwork's colour rises from the bottom
        // left, behind the music card (showHomeNow). Deep enough that the white words stay
        // readable over it; in this layer it costs nothing while the cards move.
        glow = new View(this);
        glowShape = new GradientDrawable();
        glowShape.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glowShape.setGradientCenter(0.3f, 1.05f);
        glowShape.setGradientRadius(screenW * 0.62f);
        glowShape.setColors(new int[]{0, 0, 0});
        glow.setBackground(glowShape);
        glow.setVisibility(View.GONE);
        root.addView(glow, new FrameLayout.LayoutParams(-1, -1));
        glowTo = 0;
        applyVeil(veilNow);
        // The greeting and the box on the right never move, so they are part of that one picture too.
        words = new FrameLayout(this);
        words.setClipChildren(false);
        root.addView(words, new FrameLayout.LayoutParams(-1, -1));
        root = backdropHolder; // everything from here on sits above the background layer
        root.addView(buildLock(), new FrameLayout.LayoutParams(-1, -1));

        // Slideshow help, shown for a few seconds when it starts.
        showHint = text(16, SOFT, 500);
        showHint.setText("Left and right to browse. OK to remove a photo. Back for Home.");
        showHint.setAlpha(0f);
        showHint.setShadowLayer(dp(8), 0, dp(1), 0x99000000);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        hlp.bottomMargin = dp(48);
        hlp.rightMargin = dp(56);
        root.addView(showHint, hlp);

        FrameLayout content = new FrameLayout(this);
        content.setClipChildren(false);
        ui = content;
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));

        // Top bar and its hairline.
        navRow = new LinearLayout(this);
        navRow.setOrientation(LinearLayout.HORIZONTAL);
        navRow.setGravity(Gravity.CENTER_VERTICAL);
        // The buttons sit in one row and take only the room they need, so the selected
        // one opens out and pushes its neighbours along instead of covering them.
        // Left: places. Right: Wi-Fi status and Settings. (No Home button: this is Home.)
        appsPill = pill(R.drawable.ic_apps, "Apps", this::showApps);
        addNav(appsPill);
        if (SCREENSAVER) addNav(pill(R.drawable.ic_photos, "Photos", this::startAmbient));
        addNav(pill(R.drawable.ic_inputs, "TV inputs", this::openInputs));
        lookPill = pill(lookIcon(), lookLabel(), this::nextLook);
        addNav(lookPill);
        if (refocusLook) { refocusLook = false; handler.post(() -> lookPill.requestFocus()); }
        navRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        wifiPill = pill(R.drawable.ic_wifi_3, "Wi-Fi", this::openWifi);
        addNav(wifiPill);
        addNav(pill(R.drawable.ic_settings, "Settings", this::openSettings));
        FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(-1, dp(52), Gravity.TOP);
        nlp.topMargin = dp(32);
        nlp.leftMargin = side - dp(14);
        nlp.rightMargin = side - dp(14);
        content.addView(navRow, nlp);
        View line = new View(this);
        line.setBackgroundColor(withAlpha(fg, 0.2f));
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(-1, Math.max(1, dp(1)), Gravity.TOP);
        llp.topMargin = dp(96);
        llp.leftMargin = side;
        llp.rightMargin = side;
        if (!dayLook) content.addView(line, llp); // by day the light buttons mark the bar instead

        // The cards sit in the middle of the screen's height. The words on the left keep their own, higher place.
        int middleTop = (screenH - dp(CARD_H)) / 2;

        // Left: time, greeting, date.
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        timeLabel = text(15, fgFaint, 500);
        timeText = text(30, fg, 500);
        timeText.setFontFeatureSettings("tnum");
        headline = text(MAX_HEAD, fg, 600);
        headline.setLetterSpacing(-0.035f);
        headline.setLineSpacing(0, 0.9f);
        headline.setMaxLines(2);
        headline.setEllipsize(android.text.TextUtils.TruncateAt.END);
        headline.setPadding(0, dp(30), 0, 0);
        dateLine = text(22, fgSoft, 400);
        dateLine.setPadding(0, dp(10), 0, 0);
        left.addView(timeLabel);
        left.addView(timeText);
        left.addView(headline);
        left.addView(dateLine);
        FrameLayout.LayoutParams leftLp = new FrameLayout.LayoutParams((int) (screenW * 0.46f), -2, Gravity.TOP | Gravity.START);
        leftLp.topMargin = dp(148);
        leftLp.leftMargin = side;
        onePicture(left, leftLp, wordRoom());
        words.addView(left, leftLp);
        leftCol = left;

        // Bottom left: weather (placed below, with the music card).
        weatherBox = new LinearLayout(this);
        weatherBox.setOrientation(LinearLayout.HORIZONTAL);
        weatherBox.setGravity(Gravity.BOTTOM);

        // Right: favourite apps as cards, running off the right edge.
        // Carousel: the selected card always sits in the first place, the next cards follow
        // to its right and run off the edge, and the row loops, so after the last app the
        // first ones come round again. The cards are placed by hand in layoutCards().
        int cardsLeft = (int) (screenW * 0.55f);
        cardsRow = new FrameLayout(this);
        cardsRow.setClipChildren(false);
        cardsRow.setClipToPadding(false);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(-1, dp(CARD_H) + 2 * dp(ROW_PAD_Y), Gravity.TOP);
        clp.topMargin = middleTop - dp(ROW_PAD_Y);
        clp.leftMargin = cardsLeft - dp(ROW_PAD_X);
        content.addView(cardsRow, clp);

        // Bottom right: scan to send photos.
        qrBoxView = buildQrBox();
        FrameLayout.LayoutParams qlp = qrParams();
        onePicture(qrBoxView, qlp, wordRoom());
        words.addView(qrBoxView, qlp);

        // Bottom left: the weather and, while something plays, the music card beside it. The
        // row goes in after the box on the right, so that box is measured first (homeNowWidth).
        LinearLayout bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.BOTTOM);
        bottomRow.setClipChildren(false);
        bottomRow.setClipToPadding(false);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
        onePicture(weatherBox, blp, wordRoom());
        bottomRow.addView(weatherBox, blp);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-2, -2);
        mlp.leftMargin = dp(36);
        bottomRow.addView(buildHomeNow(), mlp);
        // A wider or narrower box on the right (a new address, its check code) re-measures the card;
        // Android would otherwise keep the card's old width.
        qrBoxView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol) homeNow.post(homeNow::requestLayout);
        });
        FrameLayout.LayoutParams wlp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        wlp.leftMargin = side;
        wlp.bottomMargin = dp(52);
        content.addView(bottomRow, wlp);
        root.addView(buildApps(), new FrameLayout.LayoutParams(-1, -1));
        root.addView(buildControl(), new FrameLayout.LayoutParams(dp(380), -1, Gravity.END));
        return root;
    }

    /**
     * By day the words over the photo have soft shadows (text), and this TV's graphics chip blurred
     * them all again for every frame while the cards slid: 53 ms a frame, 34 with this and the
     * greeting in the background's picture (1 January 2027). So each block of words is drawn once
     * into a layer and reused as a picture until it changes. A layer ends at its view's edges, so the block gets p more on every side for its
     * shadows, taken off its margins (lp): the words stay where they were. With p 0 (night, no
     * shadows) it is left as it was.
     */
    private void onePicture(View v, ViewGroup.MarginLayoutParams lp, int p) {
        if (p == 0) return;
        v.setPadding(v.getPaddingLeft() + p, v.getPaddingTop() + p, v.getPaddingRight() + p, v.getPaddingBottom() + p);
        lp.setMargins(lp.leftMargin - p, lp.topMargin - p, lp.rightMargin - p, lp.bottomMargin - p);
        if (lp.width > 0) lp.width += 2 * p;
        if (lp.height > 0) lp.height += 2 * p;
        v.setLayerType(View.LAYER_TYPE_HARDWARE, null);
    }

    /** The room round a block of words for its shadows by day (the greeting's, the widest, reaches 43 pixels); none at night. */
    private int wordRoom() {
        return dayLook ? dp(30) : 0;
    }

    // ================================================================== slideshow face

    private FrameLayout lock;
    private LinearLayout lockClock, nowCard;
    private TextView lockDate, lockTime, lockTemp, lockSky, nowFrom, nowTitle, nowArtist;
    private ImageView lockIcon, nowArt;

    /**
     * What the slideshow shows over the photos, like a tablet's lock screen: the date and
     * a large clock at the top, the weather under it, and what is playing, bottom left.
     */
    private View buildLock() {
        lock = new FrameLayout(this);
        lock.setAlpha(0f);
        lock.setVisibility(View.GONE);

        // Light shade only where the words sit, so the photo stays the picture.
        View top = new View(this);
        top.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{withAlpha(INK, 0.55f), withAlpha(INK, 0.35f), withAlpha(INK, 0f)}));
        lock.addView(top, new FrameLayout.LayoutParams(-1, (int) (screenH * 0.68f), Gravity.TOP));
        View bottom = new View(this);
        bottom.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{withAlpha(INK, 0.55f), withAlpha(INK, 0f)}));
        lock.addView(bottom, new FrameLayout.LayoutParams(-1, (int) (screenH * 0.38f), Gravity.BOTTOM));

        lockClock = new LinearLayout(this);
        lockClock.setOrientation(LinearLayout.VERTICAL);
        lockClock.setGravity(Gravity.CENTER_HORIZONTAL);
        lockDate = text(26, withAlpha(WHITE, 0.92f), 500);
        lockDate.setShadowLayer(dp(10), 0, dp(1), 0x59000000);
        lockTime = text(190, withAlpha(WHITE, 0.95f), 600);
        lockTime.setFontFeatureSettings("tnum");
        lockTime.setLetterSpacing(-0.03f);
        lockTime.setShadowLayer(dp(28), 0, dp(2), 0x47000000);
        // One line always. Android measures tightly spaced big text a little short, so give
        // it room either side (equal, so it stays centred) rather than let "38" wrap away.
        lockTime.setSingleLine(true);
        lockTime.setGravity(Gravity.CENTER_HORIZONTAL);
        lockTime.setPadding(0, dp(2), 0, 0);
        LinearLayout sky = new LinearLayout(this);
        sky.setOrientation(LinearLayout.HORIZONTAL);
        sky.setGravity(Gravity.CENTER_VERTICAL);
        lockIcon = new ImageView(this);
        lockIcon.setColorFilter(WHITE);
        lockTemp = text(26, WHITE, 600);
        lockTemp.setShadowLayer(dp(10), 0, dp(1), 0x59000000);
        lockSky = text(20, withAlpha(WHITE, 0.85f), 400);
        lockSky.setShadowLayer(dp(10), 0, dp(1), 0x59000000);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(30), dp(30));
        ilp.rightMargin = dp(10);
        sky.addView(lockIcon, ilp);
        sky.addView(lockTemp);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
        slp.leftMargin = dp(14);
        sky.addView(lockSky, slp);
        lockDate.setGravity(Gravity.CENTER_HORIZONTAL);
        lockClock.addView(lockDate, new LinearLayout.LayoutParams(-1, -2));
        // Full width, centred: big variable-font text is measured short at wrap size and clipped.
        lockClock.addView(lockTime, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-2, -2);
        wlp.topMargin = dp(6);
        lockClock.addView(sky, wlp);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        clp.topMargin = dp(56);
        lock.addView(lockClock, clp);

        // Now playing: a dark glass card with the cover, the song and the artist.
        nowCard = new LinearLayout(this);
        nowCard.setOrientation(LinearLayout.HORIZONTAL);
        nowCard.setGravity(Gravity.CENTER_VERTICAL);
        nowCard.setPadding(dp(14), dp(14), dp(26), dp(14));
        GradientDrawable glass = new GradientDrawable();
        glass.setColor(0xA6101012);
        glass.setCornerRadius(dp(24));
        glass.setStroke(Math.max(1, dp(1)), 0x26FFFFFF);
        nowCard.setBackground(glass);
        nowCard.setVisibility(View.GONE);
        nowArt = new ImageView(this);
        nowArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable artBg = new GradientDrawable();
        artBg.setColor(0x33FFFFFF);
        artBg.setCornerRadius(dp(14));
        nowArt.setBackground(artBg);
        nowArt.setClipToOutline(true);
        nowCard.addView(nowArt, new LinearLayout.LayoutParams(dp(84), dp(84)));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        nowFrom = text(14, FAINT, 500);
        nowTitle = text(22, WHITE, 600);
        nowTitle.setSingleLine(true);
        nowTitle.setEllipsize(TextUtils.TruncateAt.END);
        nowTitle.setPadding(0, dp(6), 0, 0);
        nowArtist = text(17, SOFT, 400);
        nowArtist.setSingleLine(true);
        nowArtist.setEllipsize(TextUtils.TruncateAt.END);
        nowArtist.setPadding(0, dp(4), 0, 0);
        words.addView(nowFrom);
        words.addView(nowTitle);
        words.addView(nowArtist);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(dp(340), -2);
        wl.leftMargin = dp(18);
        nowCard.addView(words, wl);
        FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        nlp.leftMargin = dp(56);
        nlp.bottomMargin = dp(48);
        lock.addView(nowCard, nlp);
        return lock;
    }

    private void updateLockWeather() {
        Weather.Report r = weather;
        View row = (View) lockTemp.getParent();
        if (r == null) { row.setVisibility(View.GONE); return; }
        row.setVisibility(View.VISIBLE);
        lockIcon.setImageResource(Weather.icon(r.code, r.day));
        lockTemp.setText(r.temp + "°");
        lockSky.setText(Weather.describe(r.code) + ", high " + r.high + "° low " + r.low + "°");
    }

    // ---- Now playing (music apps and Apple TV only, see MediaListener.showsOnHome)

    private android.media.session.MediaSessionManager sessions;
    private android.media.session.MediaController player;

    private final android.media.session.MediaController.Callback playerChanged =
            new android.media.session.MediaController.Callback() {
                @Override public void onPlaybackStateChanged(android.media.session.PlaybackState s) { showNowPlaying(); }
                @Override public void onMetadataChanged(android.media.MediaMetadata m) { showNowPlaying(); }
                @Override public void onSessionDestroyed() { pickPlayer(null); }
            };

    private final android.media.session.MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged =
            this::pickPlayer;

    private void watchMedia() {
        try {
            sessions = getSystemService(android.media.session.MediaSessionManager.class);
            ComponentName me = new ComponentName(this, MediaListener.class);
            sessions.addOnActiveSessionsChangedListener(sessionsChanged, me, handler);
            pickPlayer(sessions.getActiveSessions(me));
        } catch (RuntimeException e) {
            sessions = null; // listener not allowed (see install.ps1): no now-playing card
        }
    }

    private void stopWatchingMedia() {
        if (sessions != null) {
            try { sessions.removeOnActiveSessionsChangedListener(sessionsChanged); } catch (RuntimeException ignored) { }
        }
        if (player != null) player.unregisterCallback(playerChanged);
        player = null;
        handler.removeCallbacks(progressTick);
        handler.removeCallbacks(nowRecheck);
        handler.removeCallbacks(hideLater);
        hidePending = false;
    }

    /**
     * Follows the music app or Apple TV that is playing (or about to: buffering, skipping); if none
     * is, the most recent one that is paused; if none is, any of them, so that its start is heard.
     */
    private void pickPlayer(List<android.media.session.MediaController> list) {
        if (list == null && sessions != null) {
            try { list = sessions.getActiveSessions(new ComponentName(this, MediaListener.class)); }
            catch (RuntimeException e) { list = null; }
        }
        android.media.session.MediaController best = null, going = null, paused = null, any = null;
        if (list != null) {
            for (android.media.session.MediaController c : list) {
                if (!MediaListener.showsOnHome(this, c.getPackageName())) continue;
                android.media.session.PlaybackState s = c.getPlaybackState();
                int st = s == null ? 0 : s.getState();
                if (st == android.media.session.PlaybackState.STATE_PLAYING) { best = c; break; }
                if (going == null && between(st)) going = c;
                if (paused == null && st == android.media.session.PlaybackState.STATE_PAUSED) paused = c;
                if (any == null) any = c;
            }
        }
        if (best == null) best = going != null ? going : paused != null ? paused : any;
        boolean same = best != null && player != null && best.getSessionToken().equals(player.getSessionToken());
        if (player != null) player.unregisterCallback(playerChanged);
        player = best;
        if (player != null) player.registerCallback(playerChanged, handler);
        if (!same) pausedSince = 0; // a new player: read again from its own state (showHomeNow)
        showNowPlaying();
    }

    private void showNowPlaying() {
        if (nowCard == null) return;
        android.media.MediaMetadata m = player == null ? null : player.getMetadata();
        android.media.session.PlaybackState s = player == null ? null : player.getPlaybackState();
        int st = s == null ? 0 : s.getState();
        boolean playing = st == android.media.session.PlaybackState.STATE_PLAYING || between(st);
        boolean show = m != null && (playing || st == android.media.session.PlaybackState.STATE_PAUSED);
        String title = show ? m.getString(android.media.MediaMetadata.METADATA_KEY_TITLE) : null;
        if (TextUtils.isEmpty(title) && show) title = m.getString(android.media.MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        if (TextUtils.isEmpty(title)) {
            nowCard.setVisibility(View.GONE);
            showHomeNow(null, 0, null, null, null, null, null);
            return;
        }
        String artist = m.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST);
        if (TextUtils.isEmpty(artist)) artist = m.getString(android.media.MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        Bitmap art = m.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (art == null) art = m.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART);
        if (art == null) art = m.getBitmap(android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        String app = player.getPackageName();
        App a = apps.get(app);
        String from = a != null ? a.label : app;
        nowFrom.setText((playing ? "Now playing on " : "Paused on ") + from);
        nowTitle.setText(title);
        nowArtist.setText(artist == null ? "" : artist);
        nowArtist.setVisibility(TextUtils.isEmpty(artist) ? View.GONE : View.VISIBLE);
        art = cover(from + "|" + title, art); // shrunk with care, once per song
        if (art != null) nowArt.setImageBitmap(art);
        else if (a != null) nowArt.setImageDrawable(copy(a.icon));
        else nowArt.setImageDrawable(null);
        nowCard.setVisibility(View.VISIBLE);
        showHomeNow(s, m.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION), title, artist, art, a, from);
    }

    // Which apps show here: MediaListener.showsOnHome (music apps and Apple TV only).

    /** Between songs (skipping, buffering, connecting) or winding: still playing, as far as the cards go. */
    private static boolean between(int st) {
        return st == android.media.session.PlaybackState.STATE_BUFFERING
                || st == android.media.session.PlaybackState.STATE_FAST_FORWARDING
                || st == android.media.session.PlaybackState.STATE_REWINDING
                || st == android.media.session.PlaybackState.STATE_CONNECTING
                || st == android.media.session.PlaybackState.STATE_SKIPPING_TO_NEXT
                || st == android.media.session.PlaybackState.STATE_SKIPPING_TO_PREVIOUS
                || st == android.media.session.PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM;
    }

    // ---- Now playing on Home: a glass card beside the weather, in the artwork's colours

    private LinearLayout homeNow;
    private FrameLayout homeArtBox;
    private ImageView homeArt, playIcon;
    private TextView homeFrom, homeTitle, homeArtist;
    private View homePrev, homePlay, homeNext, homeBar, homeBarFill, glow;
    private GradientDrawable homeGlass, glowShape;
    private Glass homeFrost; // the music card's glass by day
    /** Colours on a glass card that follow its glass by day: 0 light glass (dark words), 1 dark (white words), between while it changes. */
    private interface Inked { void ink(float dark); }
    private Inked homeInk; // the music card's words, line and buttons, by day
    private final List<Inked> homeKeys = new ArrayList<>(); // its three buttons
    private boolean homeShown, hidePending;
    private int glowTo;
    private String tintKey;
    private android.media.session.PlaybackState lastState;
    private long lastDuration, pausedSince;
    /** A paused song keeps its card this long; then Home tidies it away (Play on the remote brings it back). */
    static final long PAUSED_SHOW_MS = 15 * 60_000L;
    private final Runnable nowRecheck = this::showNowPlaying;
    private final Runnable hideLater = this::hideHomeNow;
    private final Runnable progressTick = new Runnable() {
        @Override public void run() {
            updateProgress();
            handler.postDelayed(this, 1_000);
        }
    };

    /**
     * The music card on Home: the cover (OK opens the app that is playing), the song, a thin line
     * for how far it has got, and previous, play or pause, next. Down from the apps reaches it.
     */
    private View buildHomeNow() {
        homeKeys.clear();
        final int ink = dayLook ? DAY_INK : WHITE;
        // The cover sits the same gap in from the glass's top, left and bottom edges, and its
        // corners curve round the same centres as the glass's: its radius is the glass's less the gap.
        final int gap = 14, round = 26, coverRound = round - gap;
        homeNow = new LinearLayout(this) {
            @Override protected void onMeasure(int w, int h) {
                int wide = View.MeasureSpec.makeMeasureSpec(homeNowWidth(), View.MeasureSpec.EXACTLY);
                super.onMeasure(wide, h);
                // The cover is square and as tall as the words beside it (they set the card's
                // height), so it reaches the gap above and below as well as on its left.
                int tall = getChildAt(1).getMeasuredHeight();
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) homeArtBox.getLayoutParams();
                if (tall > 0 && lp.height != tall) {
                    lp.width = tall;
                    lp.height = tall;
                    super.onMeasure(wide, h);
                    coverSizeIs(tall);
                }
            }
        };
        homeNow.setOrientation(LinearLayout.HORIZONTAL);
        homeNow.setGravity(Gravity.CENTER_VERTICAL);
        homeNow.setPadding(dp(gap), dp(gap), dp(18), dp(gap));
        homeNow.setClipChildren(false);
        homeNow.setClipToPadding(false);
        homeGlass = new GradientDrawable();
        homeGlass.setCornerRadius(dp(round));
        homeGlass.setColor(glassFor(0));
        homeGlass.setStroke(Math.max(1, dp(1)), dayLook ? 0x1F000000 : 0x2EFFFFFF);
        if (dayLook) {
            // By day, frosted glass: the photo behind it, blurred, under a warm milk (Glass).
            homeFrost = new Glass(homeNow, backdrop, dp(round), 0x1F000000, Math.max(1, dp(1)));
            homeNow.setBackground(homeFrost);
            // A layout pass can move the card (the weather beside it changes): line the glass up again.
            homeNow.getViewTreeObserver().addOnGlobalLayoutListener(this::realignGlass);
        } else {
            homeNow.setBackground(homeGlass);
        }
        homeNow.setVisibility(View.GONE);

        homeArtBox = new FrameLayout(this);
        homeArtBox.setFocusable(true);
        homeArt = new ImageView(this);
        homeArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable artBg = new GradientDrawable();
        artBg.setColor(withAlpha(ink, 0.12f));
        artBg.setCornerRadius(dp(coverRound));
        homeArt.setBackground(artBg);
        homeArt.setClipToOutline(true);
        homeArtBox.addView(homeArt, new FrameLayout.LayoutParams(-1, -1));
        // Selected: the amber ring, with a dark one inside it so it shows on any cover, yellow too.
        // A stroke is drawn along a line half its width in from the edge, so each ring's radius is
        // the cover's less that line's inset: both curve round the cover's own corner centres.
        final GradientDrawable artRing = new GradientDrawable();
        artRing.setCornerRadius(dp(coverRound) - dp(3) / 2f);
        artRing.setColor(Color.TRANSPARENT);
        final GradientDrawable artInner = new GradientDrawable();
        artInner.setCornerRadius(dp(coverRound) - dp(3) - dp(2) / 2f); // set 3 dp in (below), its line 2 dp wide
        artInner.setColor(Color.TRANSPARENT);
        // A hairline edge, so a dark cover doesn't melt into the night glass, or a pale one into the day card.
        GradientDrawable artEdge = new GradientDrawable();
        artEdge.setCornerRadius(dp(coverRound));
        artEdge.setColor(Color.TRANSPARENT);
        artEdge.setStroke(1, dayLook ? 0x1A000000 : 0x29FFFFFF);
        android.graphics.drawable.LayerDrawable rings =
                new android.graphics.drawable.LayerDrawable(new Drawable[]{artEdge, artRing, artInner});
        rings.setLayerInset(2, dp(3), dp(3), dp(3), dp(3));
        homeArtBox.setForeground(rings);
        homeArtBox.setOnFocusChangeListener((v, has) -> {
            artRing.setStroke(has ? dp(3) : 0, has ? FOCUS_AMBER : Color.TRANSPARENT);
            artInner.setStroke(has ? dp(2) : 0, has ? 0xD9000000 : Color.TRANSPARENT);
            grow(v, has);
        });
        homeArtBox.setOnClickListener(v -> openPlayer());
        homeArtBox.setOnKeyListener(this::onHomeNowKey);
        homeNow.addView(homeArtBox, new LinearLayout.LayoutParams(dp(COVER_GUESS), dp(COVER_GUESS))); // then sized in onMeasure

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setClipChildren(false);
        words.setClipToPadding(false);
        homeFrom = text(13, withAlpha(ink, dayLook ? 0.72f : 0.66f), 500); // by day 72%, for 4.5:1 on the glass (GlassTest)
        homeFrom.setSingleLine(true);
        homeFrom.setEllipsize(TextUtils.TruncateAt.END);
        homeTitle = text(21, ink, 600);
        homeTitle.setSingleLine(true);
        homeTitle.setEllipsize(TextUtils.TruncateAt.END);
        homeTitle.setPadding(0, dp(5), 0, 0);
        homeArtist = text(16, withAlpha(ink, 0.74f), 400);
        homeArtist.setSingleLine(true);
        homeArtist.setEllipsize(TextUtils.TruncateAt.END);
        homeArtist.setPadding(0, dp(3), 0, 0);
        words.addView(homeFrom);
        words.addView(homeTitle);
        words.addView(homeArtist);

        // How far through: a thin line, moved by scaling only, so the card is never laid out again.
        FrameLayout bar = new FrameLayout(this);
        GradientDrawable track = new GradientDrawable();
        track.setColor(withAlpha(ink, 0.2f));
        track.setCornerRadius(dp(2));
        bar.setBackground(track);
        homeBarFill = new View(this);
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(withAlpha(ink, 0.9f));
        fill.setCornerRadius(dp(2));
        homeBarFill.setBackground(fill);
        homeBarFill.setPivotX(0f);
        homeBarFill.setScaleX(0f);
        bar.addView(homeBarFill, new FrameLayout.LayoutParams(-1, -1));
        homeBar = bar;
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, dp(3));
        blp.topMargin = dp(11);
        words.addView(bar, blp);

        LinearLayout keys = new LinearLayout(this);
        keys.setOrientation(LinearLayout.HORIZONTAL);
        keys.setGravity(Gravity.CENTER_VERTICAL);
        keys.setClipChildren(false);
        keys.setClipToPadding(false);
        homePrev = mediaButton(R.drawable.ic_prev, 40, "Previous", () -> transport(-1));
        homePlay = mediaButton(R.drawable.ic_pause, 46, "Pause", () -> transport(0));
        playIcon = (ImageView) ((FrameLayout) homePlay).getChildAt(0);
        homeNext = mediaButton(R.drawable.ic_next, 40, "Next", () -> transport(1));
        keys.addView(homePrev, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(46), dp(46));
        plp.leftMargin = dp(12);
        plp.rightMargin = dp(12);
        keys.addView(homePlay, plp);
        keys.addView(homeNext, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(-2, -2);
        klp.topMargin = dp(10);
        words.addView(keys, klp);

        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(0, -2, 1f);
        wlp.leftMargin = dp(18);
        homeNow.addView(words, wlp);

        // By day the glass turns dark over a dark photo (Glass): then the words, the line and
        // the buttons turn white, as on the night card, the faint words a little stronger (78%,
        // GlassTest). They cross-fade with the photo (inkGlass).
        if (dayLook) homeInk = new Inked() {
            float was;
            @Override public void ink(float d) {
                if (d == was) return;
                was = d;
                homeFrom.setTextColor(GlassMath.blend(withAlpha(DAY_INK, 0.72f), withAlpha(WHITE, 0.78f), d));
                homeTitle.setTextColor(GlassMath.blend(DAY_INK, WHITE, d));
                homeArtist.setTextColor(GlassMath.blend(withAlpha(DAY_INK, 0.74f), withAlpha(WHITE, 0.82f), d));
                track.setColor(GlassMath.blend(withAlpha(DAY_INK, 0.2f), withAlpha(WHITE, 0.2f), d));
                fill.setColor(GlassMath.blend(withAlpha(DAY_INK, 0.9f), withAlpha(WHITE, 0.9f), d));
                artEdge.setStroke(1, GlassMath.blend(0x1A000000, 0x29FFFFFF, d));
                for (Inked k : homeKeys) k.ink(d);
            }
        };
        return homeNow;
    }

    /**
     * As wide as there is room for beside the weather, up to 400 dp: short of the box on the right
     * and of the app cards' column. Never under 340 dp, what the full-height cover and three
     * buttons need.
     */
    private int homeNowWidth() {
        int room = 2 * wordRoom(); // in the boxes' widths, but taken off their margins
        int left = side + weatherBox.getMeasuredWidth() - room + dp(36);
        int right = qrBoxView == null || qrBoxView.getVisibility() == View.GONE ? screenW - side
                : screenW - side - qrBoxView.getMeasuredWidth() + room - dp(36);
        right = Math.min(right, (int) (screenW * 0.55f) - dp(24));
        return Math.max(dp(340), Math.min(dp(400), right - left));
    }

    /** The cover's side before the card is first measured: about the words' height on this TV. */
    static final int COVER_GUESS = 140;
    /** The cover's picture size in pixels: its side grown 8% (selected), so it stays sharp then too. */
    private int coverPx;
    private final Runnable coverAgain = this::showNowPlaying;

    /** The card measured the cover at side px: when that changes the picture, make it again at the new size. */
    private void coverSizeIs(int side) {
        int px = Math.round(side * 1.08f);
        if (px == coverPx) return;
        coverPx = px;
        if (coverSharp != null && coverSharp.getWidth() != px) {
            handler.removeCallbacks(coverAgain); // two size changes in a row make it once
            handler.post(coverAgain);
        }
    }

    /** A round button on the music card: a soft disc at rest; filled, with the amber ring, when selected. */
    private View mediaButton(int icon, int size, String label, Runnable action) {
        final int ink = dayLook ? DAY_INK : WHITE;
        final int rest = withAlpha(ink, dayLook ? 0.08f : 0.14f);
        // Its colours: the disc and icon at rest, then selected. By day they follow the glass (homeInk).
        final int[] c = {rest, ink, barFill, pillInk};
        final FrameLayout b = new FrameLayout(this);
        b.setFocusable(true);
        final GradientDrawable disc = new GradientDrawable();
        disc.setShape(GradientDrawable.OVAL);
        disc.setColor(rest);
        b.setBackground(disc);
        final ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(ink);
        int s = dp(size * 0.5f);
        b.addView(iv, new FrameLayout.LayoutParams(s, s, Gravity.CENTER));
        b.setContentDescription(label);
        b.setOnFocusChangeListener((v, has) -> {
            disc.setColor(has ? c[2] : c[0]);
            disc.setStroke(has ? dp(3) : 0, has ? FOCUS_AMBER : Color.TRANSPARENT);
            iv.setColorFilter(has ? c[3] : c[1]);
            grow(v, has);
        });
        // On the dark glass: a white disc with a dark icon when selected, as at night.
        if (dayLook) homeKeys.add(d -> {
            c[0] = GlassMath.blend(withAlpha(DAY_INK, 0.08f), withAlpha(WHITE, 0.14f), d);
            c[1] = GlassMath.blend(DAY_INK, WHITE, d);
            c[2] = GlassMath.blend(DAY_INK, WHITE, d);
            c[3] = GlassMath.blend(WHITE, DARK_TEXT, d);
            boolean has = b.isFocused();
            disc.setColor(has ? c[2] : c[0]);
            iv.setColorFilter(has ? c[3] : c[1]);
        });
        b.setOnClickListener(v -> action.run());
        b.setOnKeyListener(this::onHomeNowKey);
        return b;
    }

    private static void grow(View v, boolean has) {
        v.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f).setDuration(150).start();
    }

    /**
     * Shows what is playing on Home, or puts the card away: nothing playing, or paused for longer
     * than PAUSED_SHOW_MS. The card's glass and the wash behind it take the artwork's colour.
     */
    private void showHomeNow(android.media.session.PlaybackState s, long duration, String title, String artist,
                             Bitmap art, App a, String from) {
        if (homeNow == null) return;
        int st = s == null ? 0 : s.getState();
        long now = android.os.SystemClock.elapsedRealtime();
        boolean paused = st == android.media.session.PlaybackState.STATE_PAUSED;
        if (!paused) pausedSince = 0;
        else if (pausedSince == 0) {
            long t = s.getLastPositionUpdateTime(); // when the player paused, by its own account
            pausedSince = t > 0 && t <= now ? t : now;
        }
        handler.removeCallbacks(nowRecheck);
        if (paused && now - pausedSince >= PAUSED_SHOW_MS) { hideHomeNow(); return; }
        if (title == null) {
            // Some players stop for a moment, or drop the song's details, between songs: wait a
            // little before putting the card away, so it does not blink and take the focus with it.
            handler.removeCallbacks(progressTick);
            if (!homeShown) hideHomeNow();
            else if (!hidePending) { hidePending = true; handler.postDelayed(hideLater, 1_500); }
            return;
        }
        hidePending = false;
        handler.removeCallbacks(hideLater);
        if (paused) handler.postDelayed(nowRecheck, PAUSED_SHOW_MS - (now - pausedSince) + 500);
        lastState = s;
        lastDuration = duration;
        homeFrom.setText((paused ? "Paused on " : "Now playing on ") + from);
        homeTitle.setText(title);
        homeArtist.setText(artist == null ? "" : artist);
        homeArtist.setVisibility(TextUtils.isEmpty(artist) ? View.GONE : View.VISIBLE);
        Drawable icon = a == null ? null : a.icon;
        homeArtBox.setContentDescription("Open " + from);
        playIcon.setImageResource(paused ? R.drawable.ic_play : R.drawable.ic_pause);
        homePlay.setContentDescription(paused ? "Play" : "Pause");
        long actions = s.getActions();
        setUsable(homePrev, (actions & android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0);
        setUsable(homeNext, (actions & android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT) != 0);
        // The cover and colours change with the song, not with every pause or seek (each new
        // picture is another upload to the graphics chip).
        String key = from + "|" + title + "|" + (art == null ? "-" : art.getWidth() + "x" + art.getHeight());
        if (!key.equals(tintKey)) {
            tintKey = key;
            if (art != null) showCover(art);
            else homeArt.setImageDrawable(icon == null ? null : copy(icon));
            int c = art != null ? artColour(art) : icon != null ? artColour(icon) : 0;
            homeGlass.setColor(glassFor(c));
            if (homeFrost != null) {
                homeFrost.setTint(c == 0 ? DAY_CARD : mix(c, DAY_CARD, 0.12f),
                        c == 0 ? DAY_INK : mix(deepShade(c, 0.04), DAY_INK, 0.7f)); // the night glass's tint, on the warm near-black
                inkGlass(); // the new colours can tip the card from light to dark
            }
            setGlow(c == 0 ? 0 : withAlpha(deepShade(c, 0.05), dayLook ? 0.6f : 0.78f));
        }
        updateProgress();
        handler.removeCallbacks(progressTick);
        if (st == android.media.session.PlaybackState.STATE_PLAYING && duration > 0) handler.postDelayed(progressTick, 1_000);
        if (!homeShown) revealHomeNow();
    }

    /** A new song's cover fades in over the last one (a quarter second, the cover's own small area). */
    private void showCover(Bitmap art) {
        Drawable next = new android.graphics.drawable.BitmapDrawable(getResources(), art);
        Drawable was = homeArt.getDrawable();
        if (was instanceof android.graphics.drawable.TransitionDrawable)
            was = ((android.graphics.drawable.TransitionDrawable) was).getDrawable(1);
        if (homeShown && was instanceof android.graphics.drawable.BitmapDrawable) {
            android.graphics.drawable.TransitionDrawable fade =
                    new android.graphics.drawable.TransitionDrawable(new Drawable[]{ was, next });
            fade.setCrossFadeEnabled(true);
            homeArt.setImageDrawable(fade);
            fade.startTransition(250);
        } else {
            homeArt.setImageDrawable(next);
        }
    }

    private void revealHomeNow() {
        homeShown = true;
        homeNow.setDescendantFocusability(android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS);
        boolean out = homeNow.getVisibility() == View.VISIBLE; // still fading away: come back from there
        homeNow.animate().cancel();
        if (!out) {
            homeNow.setAlpha(0f);
            homeNow.setTranslationY(dp(12));
            homeNow.setVisibility(View.VISIBLE);
            fitWeather();
        }
        homeNow.animate().alpha(1f).translationY(0f).setDuration(320)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(2f)).withLayer().start();
    }

    private void hideHomeNow() {
        hidePending = false;
        handler.removeCallbacks(hideLater);
        handler.removeCallbacks(progressTick);
        tintKey = null;
        lastState = null;
        setGlow(0);
        if (!homeShown) return;
        homeShown = false;
        if (homeNow.hasFocus()) focusCurrentCard();
        // While it fades, the remote must not land on it.
        homeNow.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        homeNow.animate().cancel();
        homeNow.animate().alpha(0f).setDuration(200).withLayer().withEndAction(() -> {
            if (homeShown) return;
            homeNow.setVisibility(View.GONE);
            fitWeather();
        }).start();
    }

    /** Previous or next, when the app offers it: dimmed and passed over by the remote when it does not. */
    private void setUsable(View b, boolean on) {
        if (!on && b.hasFocus()) homePlay.requestFocus();
        b.setFocusable(on);
        b.setAlpha(on ? 1f : 0.35f);
    }

    /** In the music card: left and right along its row (cover, previous, play, next), up back to the apps. */
    private boolean onHomeNowKey(View v, int code, KeyEvent e) {
        int dir = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
        boolean up = code == KeyEvent.KEYCODE_DPAD_UP, down = code == KeyEvent.KEYCODE_DPAD_DOWN;
        if (dir == 0 && !up && !down) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        if (up) { focusCurrentCard(); return true; }
        if (down) return true;
        List<View> row = Arrays.asList(homeArtBox, homePrev, homePlay, homeNext);
        for (int j = row.indexOf(v) + dir; j >= 0 && j < row.size(); j += dir) {
            if (row.get(j).isFocusable()) { row.get(j).requestFocus(); break; }
        }
        return true;
    }

    /** Back to the app card in front, or the top bar when there are no cards. */
    private void focusCurrentCard() {
        View c = favourites.isEmpty() ? null : cardsRow.getChildAt(Math.min(currentCard, favourites.size() - 1));
        if (c != null) c.requestFocus(); else appsPill.requestFocus();
    }

    /** The hourly forecast steps aside while the music card is out, so the card has room. */
    private void fitWeather() {
        boolean card = homeNow != null && homeNow.getVisibility() == View.VISIBLE;
        for (int i = 1; i < weatherBox.getChildCount(); i++) {
            weatherBox.getChildAt(i).setVisibility(card ? View.GONE : View.VISIBLE);
        }
    }

    private void transport(int step) {
        android.media.session.MediaController p = player;
        if (p == null) return;
        try {
            android.media.session.MediaController.TransportControls t = p.getTransportControls();
            if (step < 0) t.skipToPrevious();
            else if (step > 0) t.skipToNext();
            else if (lastState != null && lastState.getState() != android.media.session.PlaybackState.STATE_PAUSED) {
                long a = lastState.getActions(); // live radio may offer Stop but no Pause
                boolean canPause = (a & (android.media.session.PlaybackState.ACTION_PAUSE
                        | android.media.session.PlaybackState.ACTION_PLAY_PAUSE)) != 0;
                if (canPause || (a & android.media.session.PlaybackState.ACTION_STOP) == 0) t.pause(); else t.stop();
            }
            else t.play();
        } catch (RuntimeException ignored) { }
    }

    /** The cover opens the app that is playing, at its own now-playing screen when it has one. */
    private void openPlayer() {
        android.media.session.MediaController p = player;
        if (p == null) return;
        android.app.PendingIntent screen = p.getSessionActivity();
        if (screen != null) {
            try { screen.send(); return; } catch (android.app.PendingIntent.CanceledException | RuntimeException ignored) { }
        }
        App a = apps.get(p.getPackageName());
        if (a != null) launch(a); else openPackage(p.getPackageName());
    }

    /** Moves the line on from the last state the player sent, without asking it again. */
    private void updateProgress() {
        if (homeBar == null) return;
        android.media.session.PlaybackState s = lastState;
        long d = lastDuration;
        if (s == null || d <= 0) { homeBar.setVisibility(View.INVISIBLE); return; }
        // Out of sight (slideshow, all-apps panel): no redraw; the next tick catches up.
        if (ambient || appsPanel != null && appsPanel.getVisibility() == View.VISIBLE) return;
        long pos = s.getPosition();
        long at = s.getLastPositionUpdateTime();
        if (s.getState() == android.media.session.PlaybackState.STATE_PLAYING && at > 0) {
            pos += (long) ((android.os.SystemClock.elapsedRealtime() - at) * s.getPlaybackSpeed());
        }
        homeBar.setVisibility(View.VISIBLE);
        homeBarFill.setScaleX(Math.max(0f, Math.min(1f, pos / (float) d)));
    }

    /** The card's glass: dark and see-through at night, near-white by day, both touched by the artwork's colour. */
    private int glassFor(int c) {
        if (dayLook) return c == 0 ? 0xF5FAF8F5 : withAlpha(mix(c, DAY_CARD, 0.12f), 0.96f);
        return c == 0 ? 0xD6141416 : withAlpha(mix(deepShade(c, 0.04), 0xFF141416, 0.7f), 0.86f);
    }

    /**
     * Sets the wash behind the card in one step; 0 takes it away. It lives in the background
     * layer, so a fade would redraw that whole layer every frame (about 80 ms each on this TV);
     * one step redraws it once, together with the new song.
     */
    private void setGlow(int to) {
        if (glowShape == null || to == glowTo) return;
        glowTo = to;
        float a = Color.alpha(to) / 255f;
        glowShape.setColors(new int[]{to, withAlpha(to, a * 0.45f), withAlpha(to, 0f)});
        glow.setVisibility(a == 0f ? View.GONE : View.VISIBLE);
    }

    /**
     * The artwork's own colour: its pixels sorted by hue into twelve bins, the vivid and bright
     * ones counting most; the fullest bin wins. 0 when it has no real colour (greys, black, white).
     */
    private String coverKey;
    private Bitmap coverSharp;

    /**
     * The song's cover, shrunk once with care (sharpCover) to the size the Home card shows it at,
     * grown 8% when selected. The same song reuses it: each new picture is another upload to the
     * graphics chip. The slideshow card shows the same picture a little smaller.
     */
    private Bitmap cover(String key, Bitmap art) {
        if (art == null) return null;
        int px = coverPx > 0 ? coverPx : Math.round(dp(COVER_GUESS) * 1.08f);
        key = key + "|" + art.getWidth() + "x" + art.getHeight() + "|" + px;
        if (!key.equals(coverKey) || coverSharp == null) {
            coverKey = key;
            coverSharp = sharpCover(art, px);
            android.util.Log.i("Lounge", "now playing: cover " + art.getWidth() + "x" + art.getHeight()
                    + " shown at " + coverSharp.getWidth() + " px");
        }
        return coverSharp;
    }

    /**
     * art cropped to a square (as CENTER_CROP shows it), then halved step by step, each step
     * averaging 2x2 pixels, with a last step to px that averages every pixel it covers (Shrink).
     * Drawn straight into a small box, a big cover is shrunk in one step that skips pixels:
     * lettering turns jagged and dark areas blocky. A cover smaller than px is grown smoothly.
     */
    private static Bitmap sharpCover(Bitmap art, int px) {
        try {
            Bitmap b = art.getConfig() == Bitmap.Config.HARDWARE ? art.copy(Bitmap.Config.ARGB_8888, false) : art;
            int w = b.getWidth(), h = b.getHeight(), side = Math.min(w, h);
            if (side <= 0) return art;
            if (w != h) b = Bitmap.createBitmap(b, (w - side) / 2, (h - side) / 2, side, side);
            while (side >= px * 2) {
                side /= 2;
                b = Bitmap.createScaledBitmap(b, side, side, true);
            }
            if (side > px) {
                int[] from = new int[side * side];
                b.getPixels(from, 0, side, 0, 0, side, side);
                b = Bitmap.createBitmap(Shrink.area(from, side, side, px, px), px, px, Bitmap.Config.ARGB_8888);
            } else if (side < px) {
                b = Bitmap.createScaledBitmap(b, px, px, true);
            }
            return b;
        } catch (RuntimeException e) {
            return art;
        }
    }

    private static int artColour(Bitmap art) {
        try {
            Bitmap src = art.getConfig() == Bitmap.Config.HARDWARE ? art.copy(Bitmap.Config.ARGB_8888, false) : art;
            Bitmap small = Bitmap.createScaledBitmap(src, 24, 24, true);
            int[] px = new int[24 * 24];
            small.getPixels(px, 0, 24, 0, 0, 24, 24);
            if (small != src) small.recycle();
            if (src != art) src.recycle();
            float[] weight = new float[12], r = new float[12], g = new float[12], b = new float[12];
            float[] hsv = new float[3];
            for (int p : px) {
                if (Color.alpha(p) < 128) continue;
                Color.colorToHSV(p, hsv);
                if (hsv[2] < 0.15f || hsv[1] < 0.2f) continue;
                float w = hsv[1] * hsv[1] * (0.3f + hsv[2]);
                int bin = Math.min(11, (int) (hsv[0] / 30f));
                weight[bin] += w;
                r[bin] += Color.red(p) * w;
                g[bin] += Color.green(p) * w;
                b[bin] += Color.blue(p) * w;
            }
            int best = 0;
            for (int i = 1; i < 12; i++) if (weight[i] > weight[best]) best = i;
            float w = weight[best];
            if (w < px.length * 0.03f) return 0; // too little colour to go on
            return Color.rgb(Math.round(r[best] / w), Math.round(g[best] / w), Math.round(b[best] / w));
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** The colour of an app's icon, for players that send no artwork. */
    private static int artColour(Drawable icon) {
        try {
            Bitmap b = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
            Drawable d = copy(icon);
            d.setBounds(0, 0, 48, 48);
            d.draw(new Canvas(b));
            int c = artColour(b);
            b.recycle();
            return c;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** A deep shade of a colour: dark enough (WCAG relative luminance at most `most`) for white words over it. */
    private static int deepShade(int c, double most) {
        float[] hsv = new float[3];
        Color.colorToHSV(c, hsv);
        hsv[1] = Math.min(Math.max(hsv[1], 0.35f), 0.85f);
        hsv[2] = Math.min(hsv[2], 0.75f);
        int out = Color.HSVToColor(hsv);
        while (lum(out) > most && hsv[2] > 0.04f) {
            hsv[2] -= 0.02f;
            out = Color.HSVToColor(hsv);
        }
        return out;
    }

    private Slot slot() {
        Slot s = new Slot();
        s.root = new FrameLayout(this);
        s.root.setAlpha(0f);
        s.photo = new ImageView(this);
        s.root.addView(s.photo, new FrameLayout.LayoutParams(-1, -1));
        return s;
    }

    private void addNav(View pill) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.gravity = Gravity.CENTER_VERTICAL;
        if (navRow.getChildCount() > 0) lp.leftMargin = dp(10);
        navRow.addView(pill, lp);
    }

    /** A top-bar button: an icon that opens into a white pill with its name when selected. */
    private LinearLayout pill(int icon, String label, Runnable action) {
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(14), dp(9), dp(14), dp(9));
        pill.setFocusable(true);
        // By day each button is a light chip with a dark icon, like the cards, and turns dark
        // when selected; at night it is just the icon, and turns white when selected.
        final int rest = dayLook ? 0xF2FAF8F5 : Color.TRANSPARENT;
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(rest);
        bg.setCornerRadius(dp(22));
        pill.setBackground(bg);
        if (dayLook) pill.setElevation(dp(2));
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(barInk);
        iv.setAlpha(dayLook ? 1f : 0.8f);
        pill.addView(iv, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView name = text(16, barInk, "sans-serif-medium", Typeface.NORMAL); // no shadow: it sits on the chip
        name.setText(label);
        name.setPadding(dp(10), 0, dp(2), 0);
        name.setVisibility(View.GONE);
        pill.addView(name);
        pill.setContentDescription(label);
        pill.setOnFocusChangeListener((v, has) -> {
            bg.setColor(has ? barFill : rest);
            // An amber ring and a little growth, so the selection is plain from across the room.
            // It grows by padding, not scale, so the row lays out again and every gap stays dp(10).
            if (has) bg.setStroke(dp(3), FOCUS_AMBER); else bg.setStroke(0, Color.TRANSPARENT);
            int grow = has ? dp(3) : 0;
            v.setPadding(dp(14) + grow, dp(9) + grow, dp(14) + grow, dp(9) + grow);
            iv.setColorFilter(has ? pillInk : barInk);
            iv.setAlpha(has || dayLook ? 1f : 0.8f);
            // The Wi-Fi pill keeps its words showing while there is no internet.
            boolean keep = pill == wifiPill && wifiAlert;
            name.setTextColor(has ? pillInk : barInk);
            name.setVisibility(has || keep ? View.VISIBLE : View.GONE);
        });
        pill.setOnClickListener(v -> action.run());
        // Down from the top bar goes to the card in the first place, not the nearest one.
        pill.setOnKeyListener((v, code, e) -> {
            if (code != KeyEvent.KEYCODE_DPAD_DOWN || favourites.isEmpty()) return false;
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                View c = cardsRow.getChildAt(Math.min(currentCard, favourites.size() - 1));
                if (c != null) c.requestFocus();
            }
            return true;
        });
        return pill;
    }

    // ================================================================== Wi-Fi status

    private LinearLayout wifiPill, appsPill;
    private boolean wifiAlert;

    private final Runnable wifiCheck = new Runnable() {
        @Override public void run() {
            updateWifi();
            updateQr(); // the code appears as soon as the TV has a network address
            handler.postDelayed(this, 5_000);
        }
    };

    /** Top bar: signal bars, and in words when selected (always, when offline). */
    private void updateWifi() {
        if (wifiPill == null) return;
        int icon;
        String words;
        boolean alert = false;
        try {
            android.net.ConnectivityManager cm = getSystemService(android.net.ConnectivityManager.class);
            android.net.Network n = cm.getActiveNetwork();
            android.net.NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
            boolean online = nc != null && nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            if (nc == null) {
                icon = R.drawable.ic_wifi_off;
                words = "Not connected";
                alert = true;
            } else if (nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) {
                icon = R.drawable.ic_wifi_3;
                words = online ? "Connected by cable" : "Cable connected, no internet";
                alert = !online;
            } else {
                android.net.wifi.WifiManager wm = getApplicationContext().getSystemService(android.net.wifi.WifiManager.class);
                android.net.wifi.WifiInfo info = wm.getConnectionInfo();
                int max = Math.max(1, wm.getMaxSignalLevel());
                int bars = Math.round(wm.calculateSignalLevel(info.getRssi()) * 3f / max);
                icon = bars >= 3 ? R.drawable.ic_wifi_3 : bars == 2 ? R.drawable.ic_wifi_2
                        : bars == 1 ? R.drawable.ic_wifi_1 : R.drawable.ic_wifi_0;
                String ssid = info.getSSID();
                if (ssid == null || ssid.contains("unknown ssid")) ssid = "Wi-Fi";
                ssid = ssid.replace("\"", "");
                String strength = bars >= 3 ? "strong signal" : bars == 2 ? "good signal"
                        : bars == 1 ? "weak signal" : "very weak signal";
                words = online ? ssid + ", " + strength : ssid + ", no internet";
                alert = !online;
            }
        } catch (RuntimeException e) {
            icon = R.drawable.ic_wifi_off;
            words = "Network status unavailable";
        }
        ImageView iv = (ImageView) wifiPill.getChildAt(0);
        TextView name = (TextView) wifiPill.getChildAt(1);
        iv.setImageResource(icon);
        name.setText(words);
        wifiPill.setContentDescription(words);
        wifiAlert = alert;
        boolean has = wifiPill.hasFocus();
        name.setTextColor(has ? pillInk : barInk);
        name.setVisibility(has || alert ? View.VISIBLE : View.GONE);
    }

    private void openWifi() {
        try {
            startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            openSettings();
        }
    }

    private View buildQrBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_photos);
        icon.setColorFilter(fg);
        icon.setAlpha(0.85f);
        box.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));
        View rule = new View(this);
        rule.setBackgroundColor(withAlpha(fg, 0.3f));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(Math.max(1, dp(1)), dp(40));
        rlp.leftMargin = dp(16);
        rlp.rightMargin = dp(16);
        box.addView(rule, rlp);
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView label = text(14, fgFaint, 500);
        label.setText("Phone remote and photos");
        qrCode = text(18, fg, 500);
        qrCode.setPadding(0, dp(6), 0, 0);
        words.addView(label);
        words.addView(qrCode);
        box.addView(words);
        FrameLayout tile = new FrameLayout(this);
        GradientDrawable tbg = new GradientDrawable();
        tbg.setColor(WHITE);
        tbg.setCornerRadius(dp(10));
        tile.setBackground(tbg);
        tile.setPadding(dp(5), dp(5), dp(5), dp(5));
        qrImage = new ImageView(this);
        qrImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        tile.addView(qrImage, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(104), dp(104));
        tlp.leftMargin = dp(18);
        box.addView(tile, tlp);
        qrBox = box;
        return box;
    }

    private FrameLayout.LayoutParams qrParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        lp.rightMargin = side;
        lp.bottomMargin = dp(44);
        return lp;
    }

    // ================================================================== cards

    /**
     * One app card. The app's own artwork fills the card: its banner runs edge to edge
     * along the bottom and the top takes the banner's own edge colour (by day as glass in
     * that colour), so card and art read as one picture. Name and line sit on that colour in
     * white or dark, whichever reads better.
     */
    private View card(App app, int index) {
        int w = dp(CARD_W), h = dp(CARD_H);
        FrameLayout card = new FrameLayout(this) {
            // A hidden card lies over or under the pile: a mouse must never reach it.
            @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) { return cardShows(index) && super.dispatchTouchEvent(e); }
            @Override protected boolean dispatchHoverEvent(android.view.MotionEvent e) { return cardShows(index) && super.dispatchHoverEvent(e); }
        };
        card.setFocusable(true);
        card.setTag(app.pkg);
        final boolean day = dayLook;
        // Light banners get dark words, dark ones white, by day and night alike.
        final boolean light = GlassMath.lightBanner(app.edge);
        // At night the card takes the colour of its artwork's edge, so the two run together.
        // By day the same colour as glass: the photo behind, blurred, in two tones of it
        // (Glass.toned; GlassTest checks the words' contrast on every banner colour).
        if (day) {
            int[] tone = GlassMath.bannerTones(app.edge);
            card.setBackground(new Glass(card, backdrop, dp(22), 0, Math.max(1, dp(1))).toned(tone[0], tone[1]));
        } else {
            final GradientDrawable bg = new GradientDrawable();
            bg.setColor(app.edge);
            bg.setCornerRadius(dp(22));
            card.setBackground(bg);
        }
        card.setClipToOutline(true);
        // No shadows: the pile's order comes from translationZ (layoutCards), and on this TV's
        // graphics chip the large soft shadows that Z casts cost a sixth of every frame while
        // the cards slide. The rim and the dimming already set each card apart.
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            card.setOutlineAmbientShadowColor(Color.TRANSPARENT);
            card.setOutlineSpotShadowColor(Color.TRANSPARENT);
        }

        int ink = light ? (day ? DAY_INK : DARK_TEXT) : WHITE;

        // Artwork first, so the words and button sit over it. The banner runs edge to edge
        // along the bottom in both looks (by day too: owner's choice, 31 December 2026).
        final LinearLayout words = new LinearLayout(this);
        ImageView img = new ImageView(this);
        if (app.banner != null) {
            img.setImageDrawable(copy(app.banner));
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            final int bannerH = w * 9 / 16;
            if (day) card.addView(bannerFade(app.edge, bannerH, words), new FrameLayout.LayoutParams(-1, -1));
            card.addView(img, new FrameLayout.LayoutParams(w, bannerH, Gravity.BOTTOM));
        } else {
            img.setImageDrawable(copy(app.icon));
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(88), dp(88), Gravity.BOTTOM | Gravity.START);
            ilp.leftMargin = dp(22);
            ilp.bottomMargin = dp(26);
            card.addView(img, ilp);
        }

        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(24), dp(24), dp(24), 0);
        TextView title = text(27, ink, 600);
        title.setText(app.label);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setLetterSpacing(-0.015f);
        title.setLineSpacing(0, 0.95f);
        // By day the faint line is 72% dark or 78% white, the strengths GlassTest checks on the glass.
        TextView blurb = text(15, withAlpha(ink, day && !light ? 0.78f : 0.72f), 400);
        String b = BLURBS.get(app.pkg);
        // Only one card shows at a time, so while moving it says where it has got to.
        blurb.setText(app.pkg.equals(moving) ? "Place " + (index + 1) + " of " + favourites.size() + ". Left or right to move."
                : b == null ? "Press OK to open." : b);
        blurb.setMaxLines(2);
        blurb.setLineSpacing(0, 1.15f);
        blurb.setPadding(0, dp(8), 0, 0);
        if (day) for (TextView t : new TextView[]{title, blurb}) t.setShadowLayer(0, 0, 0, 0); // on the card's own glass, not the photo
        words.addView(title);
        words.addView(blurb);
        card.addView(words, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // Round arrow button, bottom right.
        FrameLayout arrow = new FrameLayout(this);
        final GradientDrawable abtn = new GradientDrawable();
        abtn.setShape(GradientDrawable.OVAL);
        abtn.setColor(0x66000000);
        abtn.setStroke(Math.max(1, dp(1)), 0x40FFFFFF);
        arrow.setBackground(abtn);
        final ImageView arrowIcon = new ImageView(this);
        arrowIcon.setImageResource(R.drawable.ic_arrow);
        arrowIcon.setColorFilter(WHITE);
        arrow.addView(arrowIcon, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
        FrameLayout.LayoutParams arlp = new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM | Gravity.END);
        arlp.rightMargin = dp(16);
        arlp.bottomMargin = dp(16);
        card.addView(arrow, arlp);

        // Edge and dimming on top of everything: unselected cards sit back a little.
        final int dim = day ? 0x1F000000 : 0x47000000;
        // A light rim, clear enough to part two black cards; by day a dark one on a light card.
        final int rim = day && light ? 0x2E000000 : 0x4DFFFFFF;
        final int ring = 0xE6FFFFFF;
        final GradientDrawable edge = new GradientDrawable();
        edge.setCornerRadius(dp(22));
        edge.setColor(dim);
        edge.setStroke(Math.max(1, dp(1)), rim);
        card.setForeground(edge);

        card.setOnFocusChangeListener((v, has) -> {
            boolean isMoving = app.pkg.equals(moving);
            edge.setColor(has ? Color.TRANSPARENT : dim);
            edge.setStroke(has ? dp(4) : Math.max(1, dp(1)), has ? (isMoving ? FOCUS_AMBER : ring) : rim);
            abtn.setColor(has ? WHITE : 0x66000000);
            abtn.setStroke(Math.max(1, dp(1)), has ? WHITE : 0x40FFFFFF);
            arrowIcon.setColorFilter(has ? DARK_TEXT : WHITE);
            if (has) slideTo(favourites.indexOf(app.pkg));
            else handler.post(() -> { // up to the top bar, or a panel opened: once the focus has settled
                if (cardsOpen && !mouseOnCards && moving == null && !cardsRow.hasFocus()) setCardsOpen(false);
            });
        });
        card.setOnClickListener(v -> {
            if (moving != null) { stopMoving(); return; }
            if (index != currentCard && !cardsOpen) { slideTo(index); v.requestFocus(); return; } // the edge of a card under the front one
            // A click made just as the cards open was meant for the front card, not the one sliding under the mouse.
            if (index != currentCard && android.os.SystemClock.uptimeMillis() - openedAt < 600) {
                launch(apps.get(favourites.get(currentCard)));
                return;
            }
            launch(app);
        });
        card.setOnLongClickListener(v -> {
            if (moving == null && (cardsOpen || index == currentCard)) showCardOptions(app);
            return true;
        });
        card.setOnKeyListener((v, code, e) -> onCardKey(app, code, e));
        card.setContentDescription(app.label);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h, Gravity.TOP | Gravity.START);
        lp.leftMargin = dp(ROW_PAD_X);
        lp.topMargin = dp(ROW_PAD_Y);
        card.setLayoutParams(lp);
        return card;
    }

    /**
     * By day, the banner's top-edge colour rising from the banner into the glass, so the two
     * meet as one tile, as the night card's colour runs into its banner. It fills the gap
     * between the words and the banner (at most 72 dp), starting 6 dp under the words so they
     * keep their tested contrast on the glass (GlassTest); faint at first, solid at the banner.
     */
    private View bannerFade(final int edge, final int bannerH, final View words) {
        final View fade = new View(this) {
            final android.graphics.Paint p = new android.graphics.Paint();
            int forTop = -1, forBottom = -1;

            @Override protected void onDraw(Canvas c) {
                int bottom = getHeight() - bannerH;
                // 72 dp of fade, or at least 12 where the words leave less room; but never up
                // under the words (a large font scale), where the raw banner colour is untested.
                int under = words.getBottom() + dp(6);
                int top = Math.max(Math.min(Math.max(under, bottom - dp(72)), bottom - dp(12)), under);
                if (top >= bottom) return;
                if (top != forTop || bottom != forBottom) {
                    forTop = top;
                    forBottom = bottom;
                    int e = edge | 0xFF000000;
                    p.setShader(new android.graphics.LinearGradient(0, top, 0, bottom,
                            new int[]{e & 0x00FFFFFF, withAlpha(e, 0.35f), e}, new float[]{0f, 0.55f, 1f},
                            android.graphics.Shader.TileMode.CLAMP));
                }
                c.drawRect(0, top, getWidth(), bottom + 1, p); // one pixel into the banner, so no seam shows
            }
        };
        // Words that grow or shrink (the "Place 2 of 6" line while moving) move the fade's start.
        words.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { if (b != ob) fade.invalidate(); });
        return fade;
    }

    /** Whether the cards are spread out to choose from, or stacked in a pile. */
    private boolean cardsOpen, mouseOnCards;
    private long openedAt;
    private final Runnable closeCards = () -> { if (moving != null) closeCardsLater(); else setCardsOpen(false); };

    private void closeCardsLater() {
        handler.removeCallbacks(closeCards);
        handler.postDelayed(closeCards, mouseOnCards ? CARDS_CLOSE_MOUSE_MS : CARDS_CLOSE_MS);
    }

    private void setCardsOpen(boolean open) {
        if (open && (favourites.size() < 2 || appsPanel.getVisibility() == View.VISIBLE || control.getVisibility() == View.VISIBLE)) return;
        if (open) closeCardsLater(); else handler.removeCallbacks(closeCards);
        if (open == cardsOpen) return;
        cardsOpen = open;
        if (open) { openedAt = android.os.SystemClock.uptimeMillis(); hushConfetti(); }
        layoutCards(currentCard, true);
    }

    /** Whether a point on the screen is on the pile or, when open, on the row of cards. */
    private boolean overCards(float x, float y) {
        int[] at = new int[2];
        cardsRow.getLocationOnScreen(at);
        float top = at[1] + dp(ROW_PAD_Y), start = at[0] + dp(ROW_PAD_X);
        if (y < top || y > top + dp(CARD_H)) return false;
        return cardsOpen ? x >= start : x >= start + pileFront() && x <= screenW - side;
    }

    /** Where the pile's front card stands, from the row's start: the pile ends at the right margin. */
    private float pileFront() {
        int under = Math.max(0, Math.min(CARDS_UNDER, favourites.size() - 1));
        return screenW - side - (int) (screenW * 0.55f) - under * dp(CARD_PEEK) - dp(CARD_W);
    }

    /**
     * Stacked, the cards are one pile against the right margin: the selected card in front, the
     * next ones tucked under it with only a thin edge showing, the rest hidden at the bottom.
     * Open, the selected card stands in the first place and the next ones to its right, round
     * the loop. Either way the card before the selected one waits, unseen, to the left.
     */
    private void layoutCards(int focus, boolean animate) {
        int n = favourites.size();
        if (n == 0 || cardsRow.getChildCount() < n) return;
        currentCard = focus;
        int under = Math.min(CARDS_UNDER, n - 1);
        float w = dp(CARD_W), step = w + dp(CARD_GAP), front = pileFront();
        for (int i = 0; i < n; i++) {
            final View c = cardsRow.getChildAt(i);
            int k = (i - focus + n) % n;
            boolean before = k == n - 1 && k > (cardsOpen ? 1 : under);
            float s, x;
            if (cardsOpen) {
                s = k == 0 && c.hasFocus() ? 1.06f : 1f;
                x = before ? -step : k * step;
            } else {
                int depth = before ? 0 : Math.min(k, under);
                s = 1f - 0.05f * depth;
                // Cards shrink about their middle, so move each right by what it lost on that side.
                x = before ? front - dp(56) : front + depth * dp(CARD_PEEK) + w * (1 - s) / 2;
            }
            // The third card to the right of the selected one is already past the screen's edge.
            float a = !before && k <= (cardsOpen ? 3 : under) ? 1f : 0f;
            android.animation.Animator old = cardSlides.remove(c);
            if (old != null) old.cancel();
            // The glass lines up with where the card will rest: it slides as a picture and lands in place.
            if (c.getBackground() instanceof Glass) ((Glass) c.getBackground()).rest(x, 0f, s);
            c.setTranslationZ(before ? dp(24) : dp(20) - dp(4) * Math.min(k, 4)); // at once, before anything overlaps
            if (cardsOpen && k > 0 && !before && c.getAlpha() == 0f && c.getTranslationX() < 0) c.setTranslationX(x + step); // comes round from the right
            boolean unseen = c.getAlpha() == 0f && (a == 0f || cardsOpen && k >= 3);
            if (!animate || unseen) {
                c.setTranslationX(x);
                c.setScaleX(s);
                c.setScaleY(s);
                c.setAlpha(a);
                continue;
            }
            // The card leaving to the left fades out quickly, so it does not linger as a ghost.
            // (Durations are halved again by the TV's animation speed, set to 0.5.)
            ObjectAnimator slide = ObjectAnimator.ofPropertyValuesHolder(c,
                    android.animation.PropertyValuesHolder.ofFloat(View.TRANSLATION_X, x),
                    android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, s),
                    android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, s));
            slide.setDuration(400); // 200 ms on screen: quick enough to keep up with the remote
            ObjectAnimator fade = ObjectAnimator.ofFloat(c, View.ALPHA, a);
            fade.setDuration(a < c.getAlpha() ? 160 : 240);
            android.animation.AnimatorSet set = new android.animation.AnimatorSet();
            set.playTogether(slide, fade);
            set.setInterpolator(new android.view.animation.DecelerateInterpolator(2.2f));
            // While it slides, the card is drawn once into a layer and moved as a picture:
            // redrawing every card's banner each frame was too much for this TV.
            set.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationStart(android.animation.Animator a) { c.setLayerType(View.LAYER_TYPE_HARDWARE, null); }
                @Override public void onAnimationEnd(android.animation.Animator a) { c.setLayerType(View.LAYER_TYPE_NONE, null); }
            });
            cardSlides.put(c, set);
            set.start();
        }
    }

    /** Each card's running slide, so a new press can take over from it (see layoutCards). */
    private final Map<View, android.animation.Animator> cardSlides = new HashMap<>();
    private void buildCards(String focusPkg) {
        for (android.animation.Animator a : cardSlides.values()) a.cancel();
        cardSlides.clear();
        cardsRow.removeAllViews();
        for (int i = 0; i < favourites.size(); i++) cardsRow.addView(card(apps.get(favourites.get(i)), i));
        if (favourites.isEmpty()) {
            TextView empty = text(18, fgSoft, "sans-serif", Typeface.NORMAL);
            empty.setText("Open Apps at the top and hold OK on an app to put it here.");
            empty.setMaxWidth(dp(420));
            cardsRow.addView(empty);
        }
        if (favourites.size() < 2) cardsOpen = false;
        View target = focusPkg == null ? null : findCard(focusPkg);
        if (target == null && !favourites.isEmpty()) target = cardsRow.getChildAt(0);
        if (target != null) layoutCards(cardsRow.indexOfChild(target), false);
        if (target != null && appsPanel.getVisibility() != View.VISIBLE && control.getVisibility() != View.VISIBLE
                && (lookPill == null || !lookPill.hasFocus()) && (homeNow == null || !homeNow.hasFocus())) {
            target.requestFocus();
        }
    }

    private View findCard(String pkg) {
        int i = favourites.indexOf(pkg);
        return i < 0 ? null : cardsRow.getChildAt(i);
    }

    private void focusFirstCard() {
        if (!favourites.isEmpty() && cardsRow.getChildCount() > 0) cardsRow.getChildAt(0).requestFocus();
        else appsPill.requestFocus();
        setCardsOpen(false);
    }

    private void showCardOptions(App app) {
        options(app.label,
                new String[]{"Remove from Home", "App info"}, // the row keeps itself A to Z
                new Runnable[]{
                        () -> { favourites.remove(app.pkg); saveFavourites(); buildCards(null); buildAppsGrid(); },
                        () -> appInfo(app.pkg)});
    }

    private void startMoving(App app) {
        moving = app.pkg;
        cardsOpen = true; // so its new neighbours show
        closeCardsLater();
        buildCards(app.pkg); // the card now says which place it is in
        View c = findCard(app.pkg);
        if (c != null) startWiggle(c);
    }

    private void startWiggle(View v) {
        if (wiggle != null) wiggle.cancel();
        wiggle = ObjectAnimator.ofFloat(v, View.ROTATION, -1.2f, 1.2f);
        wiggle.setDuration(130);
        wiggle.setRepeatMode(ValueAnimator.REVERSE);
        wiggle.setRepeatCount(ValueAnimator.INFINITE);
        wiggle.start();
    }

    private void stopMoving() {
        if (moving == null) return;
        if (wiggle != null) { wiggle.cancel(); wiggle = null; }
        String pkg = moving;
        moving = null;
        saveFavourites();
        buildCards(pkg);
    }

    /** Whether card `index` is the front one or one of the others in sight. */
    private boolean cardShows(int index) {
        int n = favourites.size();
        if (n == 0) return false;
        int k = (index - currentCard + n) % n;
        return cardsOpen ? k <= 1 || k < n - 1 && k <= 3 : k <= CARDS_UNDER;
    }

    /** Testing only (--ei slide 12): after wait ms opens the cards and steps right `left` times, 300 ms apart, as quick presses would. */
    private void slideTest(int left, long wait) {
        handler.removeCallbacks(slideStep); // one test at a time
        slideStep = () -> {
            int n = favourites.size();
            if (left <= 0 || n < 2 || !resumed || ambient) return;
            setCardsOpen(true);
            closeCardsLater();
            cardsRow.getChildAt((currentCard + 1) % n).requestFocus();
            slideTest(left - 1, 300);
        };
        handler.postDelayed(slideStep, wait);
    }

    private Runnable slideStep = () -> { };

    /** Brings card `index` to the front of the pile; the rest follow round the loop. */
    private void slideTo(int index) {
        if (index < 0 || index == currentCard) return;
        hushConfetti();
        layoutCards(index, true);
    }

    private boolean onCardKey(App app, int code, KeyEvent e) {
        if (moving == null) {
            // Down goes to the music card, when there is one.
            if (code == KeyEvent.KEYCODE_DPAD_DOWN && homeShown) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) homePlay.requestFocus();
                return true;
            }
            // Left and right step through the cards and wrap around at both ends.
            if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
            int n = favourites.size();
            if (n < 2) return true;
            int i = favourites.indexOf(app.pkg);
            int j = (i + (code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1) + n) % n;
            View next = cardsRow.getChildAt(j);
            if (next == null) return true;
            boolean opening = !cardsOpen;
            cardsOpen = true; // open and step in the same press
            if (opening) openedAt = android.os.SystemClock.uptimeMillis();
            closeCardsLater();
            next.requestFocus();
            return true;
        }
        if (!moving.equals(app.pkg)) return false;
        if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) return true;
        if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        int i = favourites.indexOf(app.pkg);
        int j = i + (code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
        if (j >= 0 && j < favourites.size()) {
            Collections.swap(favourites, i, j);
            if (wiggle != null) { wiggle.cancel(); wiggle = null; }
            buildCards(app.pkg);
            View c = findCard(app.pkg);
            if (c != null) startWiggle(c);
        }
        return true;
    }

    // ================================================================== all apps

    private View buildApps() {
        appsPanel = new FrameLayout(this);
        appsPanel.setBackgroundColor(0xF20C0C0C);
        appsPanel.setVisibility(View.GONE);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(side, dp(52), side, dp(60));
        col.setClipChildren(false);
        col.setClipToPadding(false);
        TextView title = text(40, WHITE, "sans-serif", Typeface.BOLD);
        title.setText("All apps");
        TextView hint = text(16, SOFT, "sans-serif", Typeface.NORMAL);
        hint.setText("Hold OK on an app to put it on Home, or to delete it.");
        hint.setPadding(0, dp(6), 0, dp(26));
        col.addView(title);
        col.addView(hint);
        appsGrid = new LinearLayout(this);
        appsGrid.setOrientation(LinearLayout.VERTICAL);
        appsGrid.setClipChildren(false);
        appsGrid.setClipToPadding(false);
        col.addView(appsGrid);
        scroll.addView(col);
        appsPanel.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        return appsPanel;
    }

    private void buildAppsGrid() {
        appsGrid.removeAllViews();
        int cols = 6, gap = dp(24);
        int w = (screenW - 2 * side - (cols - 1) * gap) / cols;
        int h = w * 9 / 16;
        List<App> all = new ArrayList<>(apps.values());
        Collections.sort(all, (x, y) -> x.label.compareToIgnoreCase(y.label));
        LinearLayout row = null;
        for (int i = 0; i < all.size(); i++) {
            if (i % cols == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setClipChildren(false);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.bottomMargin = dp(18);
                appsGrid.addView(row, rlp);
            }
            View t = appTile(all.get(i), w, h);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, -2);
            if (i % cols != 0) lp.leftMargin = gap;
            row.addView(t, lp);
        }
    }

    private View appTile(App app, int w, int h) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        FrameLayout card = new FrameLayout(this);
        card.setFocusable(true);
        card.setTag(app.pkg);
        card.setClipToOutline(true);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{lighten(app.tint, 0.15f), app.tint});
        bg.setCornerRadius(dp(12));
        card.setBackground(bg);
        final GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(dp(12));
        ring.setStroke(dp(3), Color.TRANSPARENT);
        card.setForeground(ring);
        ImageView img = new ImageView(this);
        if (app.banner != null) {
            img.setImageDrawable(copy(app.banner));
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            card.addView(img, new FrameLayout.LayoutParams(-1, -1));
        } else {
            img.setImageDrawable(copy(app.icon));
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int s = (int) (h * 0.55f);
            card.addView(img, new FrameLayout.LayoutParams(s, s, Gravity.CENTER));
        }
        box.addView(card, new LinearLayout.LayoutParams(w, h));
        TextView name = text(15, SOFT, "sans-serif-medium", Typeface.NORMAL);
        name.setText(favourites.contains(app.pkg) ? app.label + "  (on Home)" : app.label);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(dp(2), dp(8), dp(2), 0);
        box.addView(name);
        card.setOnFocusChangeListener((v, has) -> {
            ring.setStroke(dp(3), has ? WHITE : Color.TRANSPARENT);
            float s = has ? 1.08f : 1f;
            v.animate().scaleX(s).scaleY(s).translationZ(has ? dp(10) : 0).setDuration(140).start();
            name.setTextColor(has ? WHITE : SOFT);
        });
        card.setOnClickListener(v -> launch(app));
        card.setOnLongClickListener(v -> { showAppOptions(app); return true; });
        card.setContentDescription(app.label);
        return box;
    }

    private void showAppOptions(App app) {
        boolean onHome = favourites.contains(app.pkg);
        options(app.label,
                new String[]{onHome ? "Remove from Home" : "Put on Home", "App info", "Delete app"},
                new Runnable[]{
                        () -> {
                            if (onHome) favourites.remove(app.pkg); else favourites.add(app.pkg);
                            sortFavourites();
                            saveFavourites();
                            buildCards(null);
                            buildAppsGrid();
                            View t = appsGrid.findViewWithTag(app.pkg);
                            if (t != null) t.requestFocus();
                        },
                        () -> appInfo(app.pkg),
                        () -> {
                            try {
                                startActivity(new Intent(Intent.ACTION_DELETE, Uri.fromParts("package", app.pkg, null))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                            } catch (RuntimeException ignored) { }
                        }});
    }

    /** The TV's Picture and Sound quick menu, drawn by the TV's settings app over Home. */
    private void openTvMenu() {
        Intent i = new Intent("com.cvte.intent.action.QUICK_MENU")
                .setClassName("com.cvte.tv.setting", "com.cvte.tv.setting.quickmenu.QuickMenuService");
        boolean started;
        try { started = startService(i) != null; } catch (RuntimeException ex) { started = false; }
        if (!started) showControl(); // no TV menu on this TV: the Control Centre has the settings
    }

    private void showApps() {
        buildAppsGrid();
        appsPanel.setAlpha(0f);
        appsPanel.setVisibility(View.VISIBLE);
        stopConfetti(); // its surface lies over everything, menus too
        appsPanel.animate().alpha(1f).setDuration(200).start();
        ui.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        View first = firstFocusable(appsGrid);
        if (first != null) first.requestFocus();
    }

    private void hideApps() {
        if (appsPanel.getVisibility() != View.VISIBLE) return;
        appsPanel.animate().alpha(0f).setDuration(160).withEndAction(() -> {
            appsPanel.setVisibility(View.GONE);
            updateTime(); // a special day's confetti comes back
        }).start();
        ui.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        appsPill.requestFocus();
    }

    private static View firstFocusable(ViewGroup g) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.isFocusable()) return c;
            if (c instanceof ViewGroup) {
                View f = firstFocusable((ViewGroup) c);
                if (f != null) return f;
            }
        }
        return null;
    }

    // ================================================================== Control Centre

    private View buildControl() {
        control = new LinearLayout(this);
        control.setOrientation(LinearLayout.VERTICAL);
        control.setPadding(dp(28), dp(40), dp(28), dp(28));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF21A1A1A);
        bg.setCornerRadius(dp(28));
        control.setBackground(bg);
        control.setVisibility(View.GONE);
        control.setElevation(dp(24));
        controlTime = text(44, WHITE, "sans-serif", Typeface.BOLD);
        controlTime.setPadding(0, 0, 0, dp(26));
        control.addView(controlTime);
        addControlButton("TV inputs", this::openInputs);
        if (SCREENSAVER) addControlButton("Photos", this::startAmbient);
        addControlButton("Settings", this::openSettings);
        addControlButton("Phone remote", this::phoneRemote);
        addControlButton("Pair a remote", () -> RemotePairing.show(this));
        addControlButton("Screen share", () -> openPackage("com.hisilicon.miracast"));
        addControlButton("Factory menu", this::openFactoryMenu);
        addControlButton("Close", () -> { });
        return control;
    }

    // ------------------------------------------------------------------ the phone code
    // The TV shows a code once: in this banner, from the moment it is made until the first phone
    // connects or the owner closes it. After that it is only in Settings on a connected phone.
    // Control Centre can make a new one, never show the old one, so a visitor holding the TV
    // remote cannot quietly read it.

    private android.app.Dialog codeBanner;
    private AlertDialog codeQuestion;

    private void showCodeBanner() {
        if (codeBanner != null || isFinishing() || !photos.codeUnused()) return;
        String address = PhotoServer.address();
        if (address == null) return; // no network yet: updateQr asks again when there is one
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(28), dp(24), dp(32), dp(24));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF1A1A1A);
        bg.setCornerRadius(dp(28));
        row.setBackground(bg);

        ImageView qr = new ImageView(this);
        GradientDrawable tile = new GradientDrawable();
        tile.setColor(WHITE);
        tile.setCornerRadius(dp(12));
        qr.setBackground(tile);
        qr.setPadding(dp(6), dp(6), dp(6), dp(6));
        BitmapDrawable d = new BitmapDrawable(getResources(), Qr.bitmap("http://" + address + "/", 4, 2));
        d.setFilterBitmap(false);
        qr.setImageDrawable(d);
        row.addView(qr, new LinearLayout.LayoutParams(dp(140), dp(140)));

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(28, WHITE, 600);
        title.setText("Connect your phone");
        TextView steps = text(18, WHITE, 500);
        steps.setText("Scan with a phone on this Wi-Fi, then type the code.");
        steps.setPadding(0, dp(10), 0, 0);
        TextView safe = text(16, withAlpha(WHITE, 0.75f), 500);
        safe.setText("Keep it safe. The TV shows this code only once; your phone keeps it.");
        safe.setPadding(0, dp(8), 0, 0);
        words.addView(title);
        words.addView(steps);
        words.addView(safe);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(0, -2, 1);
        wlp.leftMargin = dp(28);
        row.addView(words, wlp);

        TextView number = text(64, WHITE, 600);
        number.setFontFeatureSettings("tnum");
        number.setLetterSpacing(0.08f);
        number.setSingleLine(true);
        number.setText(photos.code());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
        clp.leftMargin = dp(28);
        clp.rightMargin = dp(28);
        row.addView(number, clp);

        TextView close = text(19, DARK_TEXT, 600);
        close.setText("Close");
        close.setPadding(dp(26), dp(16), dp(26), dp(16));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setColor(WHITE);
        cbg.setCornerRadius(dp(16));
        close.setBackground(cbg);
        close.setFocusable(true);
        close.setOnClickListener(v -> askCloseCode());
        row.addView(close);

        android.app.Dialog b = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        b.setContentView(row);
        b.setCancelable(false);
        b.setOnKeyListener((x, k, e) -> {
            if (k != KeyEvent.KEYCODE_BACK) return false;
            if (e.getAction() == KeyEvent.ACTION_UP) askCloseCode();
            return true;
        });
        android.view.Window w = b.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM);
            w.setDimAmount(0.45f);
            android.view.WindowManager.LayoutParams a = w.getAttributes();
            a.width = screenW - 2 * dp(48);
            a.height = -2;
            a.y = dp(36);
            w.setAttributes(a);
        }
        codeBanner = b;
        b.show();
        close.requestFocus();
    }

    private void askCloseCode() {
        if (codeQuestion != null) return;
        codeQuestion = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("No phone is connected yet")
                .setMessage("The TV won't show this code again. To connect a phone later, hold Home, choose "
                        + "Phone remote and make a new code.")
                .setPositiveButton("Keep showing it", null)
                .setNegativeButton("Close", (d, which) -> { photos.codeSeen(); hideCodeBanner(); })
                .setOnDismissListener(d -> codeQuestion = null)
                .show();
    }

    /** Takes the banner down. While the code is still unused, it comes back when Home shows again. */
    private void hideCodeBanner() {
        if (codeQuestion != null) codeQuestion.dismiss();
        if (codeBanner != null) codeBanner.dismiss();
        codeBanner = null;
    }

    private void phoneConnected() {
        if (codeBanner == null) return;
        hideCodeBanner();
        android.widget.Toast.makeText(this, "Phone connected. The code is in its Settings.", android.widget.Toast.LENGTH_LONG).show();
    }

    /** Control Centre, Phone remote. */
    private void phoneRemote() {
        if (photos.codeUnused()) { showCodeBanner(); return; }
        if (codeQuestion != null) return;
        codeQuestion = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Phone remote")
                .setMessage("To add a phone, scan the QR code on Home and type the code. The code is in "
                        + "Settings on a phone that is already connected.\n\n"
                        + "Lost it, or want to remove a phone? Make a new code. Every phone is then "
                        + "disconnected, yours too, until you type the new code on it.")
                .setPositiveButton("Done", null)
                .setNegativeButton("Make a new code", (d, which) -> { photos.newCode(); handler.post(this::showCodeBanner); })
                .setOnDismissListener(d -> codeQuestion = null)
                .show();
    }

    private void addControlButton(String label, Runnable action) {
        TextView b = text(19, WHITE, "sans-serif-medium", Typeface.NORMAL);
        b.setText(label);
        b.setPadding(dp(22), dp(16), dp(22), dp(16));
        b.setFocusable(true);
        b.setId(View.generateViewId());
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x1FFFFFFF);
        bg.setCornerRadius(dp(16));
        b.setBackground(bg);
        b.setOnFocusChangeListener((v, has) -> {
            bg.setColor(has ? WHITE : 0x1FFFFFFF);
            b.setTextColor(has ? DARK_TEXT : WHITE);
        });
        b.setOnClickListener(v -> { hideControl(); action.run(); });
        b.setNextFocusLeftId(b.getId());
        b.setNextFocusRightId(b.getId());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        control.addView(b, lp);
    }

    private void showControl() {
        endAmbient();
        updateTime();
        control.setVisibility(View.VISIBLE);
        stopConfetti();
        control.setTranslationX(dp(400));
        control.animate().translationX(0).setDuration(220).start();
        ui.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        appsPanel.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        control.getChildAt(1).requestFocus();
    }

    private void hideControl() {
        if (control.getVisibility() != View.VISIBLE) return;
        control.animate().translationX(dp(400)).setDuration(180)
                .withEndAction(() -> {
                    control.setVisibility(View.GONE);
                    updateTime(); // a special day's confetti comes back
                }).start();
        appsPanel.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (appsPanel.getVisibility() == View.VISIBLE) {
            View f = firstFocusable(appsGrid);
            if (f != null) f.requestFocus();
        } else {
            ui.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            focusFirstCard();
        }
    }

    // ================================================================== photos

    /**
     * Home shows the wallpaper album; the slideshow shows the screensaver album. Each
     * falls back to the other while it is empty, so neither is ever blank.
     */
    private List<File> albumNow() {
        String first = ambient ? PhotoServer.SHOW : PhotoServer.HOME;
        String other = ambient ? PhotoServer.HOME : PhotoServer.SHOW;
        List<File> list = photos.photos(first);
        return list.isEmpty() ? photos.photos(other) : list;
    }

    private void loadSlides(boolean justArrived) {
        String current = slides.isEmpty() ? null : slides.get(Math.min(slide, slides.size() - 1)).getPath();
        slides = albumNow();
        if (slides.isEmpty()) {
            slotA.root.animate().alpha(0f).setDuration(400).start();
            slotB.root.animate().alpha(0f).setDuration(400).start();
            if (ambient) endAmbient();
            return;
        }
        int before = slide;
        slide = 0;
        if (!justArrived && current != null) {
            for (int i = 0; i < slides.size(); i++) if (slides.get(i).getPath().equals(current)) { slide = i; return; }
            slide = Math.min(before, slides.size() - 1); // the photo on screen was removed: show the next one
        }
        showSlide();
        handler.removeCallbacks(nextSlide);
        handler.postDelayed(nextSlide, slideMs());
    }

    private void stepSlide(int by) {
        if (slides.size() < 2) return;
        slide = (slide + by + slides.size()) % slides.size();
        showSlide();
        handler.removeCallbacks(nextSlide);
        handler.postDelayed(nextSlide, slideMs());
    }

    /**
     * Shows the current photo: all of it, in its natural shape, with the whole screen filled
     * (see wholeScreen). Never cropped, never pulled out of shape, no bars.
     */
    private void showSlide() {
        if (slides.isEmpty()) return;
        final File file = slides.get(slide);
        new Thread(() -> {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return;
            // Decode no larger than it will be shown.
            float cover = Math.max(screenW / (float) o.outWidth, screenH / (float) o.outHeight);
            o.inJustDecodeBounds = false;
            o.inSampleSize = 1;
            while (o.inSampleSize * 2 * cover <= 1f) o.inSampleSize *= 2;
            final boolean day = dayLook;
            Bitmap decoded = BitmapFactory.decodeFile(file.getPath(), o);
            if (decoded == null) return;
            decoded = wholeScreen(decoded);
            final android.graphics.Matrix fit = fitMatrix(decoded);
            final Bitmap bmp = day ? sunlit(decoded) : decoded;
            final float[] veilTo = veilFor(bmp, fit); // measured on what is shown
            final Glass.Frost frost = day ? frostOf(bmp, fit, veilTo) : null;
            runOnUiThread(() -> {
                if (!ambient) animateVeil(veilTo);
                if (frost != null) showFrost(frost);
                Slot in = bgShowingA ? slotB : slotA;
                Slot out = bgShowingA ? slotA : slotB;
                bgShowingA = !bgShowingA;
                in.photo.setScaleType(ImageView.ScaleType.MATRIX);
                in.photo.setImageBitmap(bmp);
                in.photo.setImageMatrix(fit);
                // The new photo draws above the old one; both stay behind everything else.
                in.root.setTranslationZ(-1);
                out.root.setTranslationZ(-2);
                // A slow drift in while it is on screen. Off: it redrew the whole screen
                // every frame and left too little of this TV's graphics chip for the cards.
                if (in.drift != null) in.drift.cancel();
                in.root.setScaleX(1f);
                in.root.setScaleY(1f);
                if (DRIFT) {
                    in.drift = ObjectAnimator.ofPropertyValuesHolder(in.root,
                            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.04f),
                            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.04f));
                    in.drift.setInterpolator(new android.view.animation.LinearInterpolator());
                    in.drift.setDuration(slideMs() + 2000);
                    in.drift.start();
                }
                in.root.animate().alpha(1f).setDuration(1200).start();
                out.root.animate().alpha(0f).setDuration(1200).start();
            });
        }, "photo-load").start();
    }

    // ================================================================== readable over any photo

    private GradientDrawable sideVeil, bottomVeil, topVeil;
    /** Veil strength (0 to 1) at the strong end of: the left side, the bottom, the top bar. */
    private float[] veilNow = {0.92f, 0.9f, 0.6f};
    private ValueAnimator veilAnim;

    private void applyVeil(float[] v) {
        veilNow = v;
        int[][] c = veilColors(v);
        sideVeil.setColors(c[0]);
        bottomVeil.setColors(c[1]);
        topVeil.setColors(c[2]);
    }

    /** The veils' colours at strengths v: the left side, the bottom, the top bar. */
    private int[][] veilColors(float[] v) {
        if (dayLook) {
            // By day the shade stays behind the words and is gone by three quarters of the
            // way across, so the rest of the photo is shown as it is. The top bar needs none:
            // its buttons are light chips.
            return new int[][]{
                    {withAlpha(veil, v[0]), withAlpha(veil, v[0] * 0.8f), withAlpha(veil, v[0] * 0.45f),
                            withAlpha(veil, v[0] * 0.1f), withAlpha(veil, 0f)},
                    {withAlpha(veil, v[1]), withAlpha(veil, v[1] * 0.7f), withAlpha(veil, 0f)},
                    {0, 0}};
        }
        return new int[][]{
                {withAlpha(veil, v[0]), withAlpha(veil, v[0] * 0.72f), withAlpha(veil, v[0] * 0.41f)},
                {withAlpha(veil, v[1]), withAlpha(veil, v[1] * 0.8f), withAlpha(veil, 0f)},
                {withAlpha(veil, v[2]), withAlpha(veil, v[2] * 0.8f), withAlpha(veil, 0f)}};
    }

    // ================================================================== the day glass

    /** The blurred photo every glass card draws from by day (Glass). */
    private final Glass.Backdrop backdrop = new Glass.Backdrop();
    private ValueAnimator frostFade;

    /**
     * What lies behind the cards by day, the photo as shown with its veils, made small and
     * blurred for the glass (Glass): an eighth of the screen across, then three passes of a box
     * blur, about 18 dp soft on the screen. Made on the photo's loading thread.
     */
    private Glass.Frost frostOf(Bitmap photo, android.graphics.Matrix fit, float[] veilTo) {
        try {
            final int W = 480, H = Math.max(2, Math.round(480f * screenH / screenW));
            Bitmap big = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(big);
            android.graphics.Matrix m = new android.graphics.Matrix(fit);
            m.postScale(W / (float) screenW, H / (float) screenH);
            cv.drawBitmap(photo, m, new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
            int[][] c = veilColors(veilTo); // as applyVeil lays them (no top bar shade by day)
            GradientDrawable sideV = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, c[0]);
            sideV.setBounds(0, 0, W, H);
            sideV.draw(cv);
            GradientDrawable bottomV = new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, c[1]);
            bottomV.setBounds(0, H - Math.round(H * 0.55f), W, H);
            bottomV.draw(cv);
            int w = W / 2, h = H / 2;
            Bitmap small = Bitmap.createScaledBitmap(big, w, h, true); // halved: 2x2 averages
            big.recycle();
            int[] a = new int[w * h], z = new int[w * h];
            small.getPixels(a, 0, w, 0, 0, w, h);
            small.recycle();
            for (int pass = 0; pass < 3; pass++) {
                blurLines(a, z, w, h, 3);
                blurLines(z, a, h, w, 3);
            }
            return new Glass.Frost(Bitmap.createBitmap(a, w, h, Bitmap.Config.ARGB_8888));
        } catch (RuntimeException | OutOfMemoryError e) {
            android.util.Log.w("Lounge", "glass: no frost for this photo", e);
            return null;
        }
    }

    /** The glass takes the new photo as the photos cross-fade: its frost fades across with them. */
    private void showFrost(Glass.Frost f) {
        if (frostFade != null && frostFade.isRunning()) frostFade.end(); // the last change finishes at once
        backdrop.next = f;
        backdrop.t = 0f;
        frostFade = ValueAnimator.ofFloat(0f, 1f);
        frostFade.setDuration(1200); // as the photos (loadPhoto)
        frostFade.addUpdateListener(a -> {
            backdrop.t = (float) a.getAnimatedValue();
            invalidateGlass();
        });
        frostFade.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                if (backdrop.next != null) backdrop.now = backdrop.next;
                backdrop.next = null;
                backdrop.t = 0f;
                invalidateGlass();
            }
        });
        frostFade.start();
    }

    /** Every glass on Home draws again (a new frost, or a step of its fade), and its words follow it. */
    private void invalidateGlass() {
        if (homeNow != null && homeNow.getBackground() instanceof Glass) homeNow.getBackground().invalidateSelf();
        if (cardsRow != null) for (int i = 0; i < cardsRow.getChildCount(); i++) {
            View c = cardsRow.getChildAt(i);
            // A sliding card is a picture in a layer: redrawing it each frame would redraw the
            // whole layer, banner and all. Its slide's end (LAYER_TYPE_NONE) draws it anew anyway.
            if (c.getLayerType() != View.LAYER_TYPE_NONE) continue;
            Drawable d = c.getBackground();
            if (d instanceof Glass) d.invalidateSelf();
        }
        inkGlass();
    }

    /** After a layout pass: each glass that now stands somewhere else lines up again. */
    private void realignGlass() {
        if (homeNow != null && homeNow.getBackground() instanceof Glass) ((Glass) homeNow.getBackground()).realign();
        if (cardsRow != null) for (int i = 0; i < cardsRow.getChildCount(); i++) {
            Drawable d = cardsRow.getChildAt(i).getBackground();
            if (d instanceof Glass) ((Glass) d).realign();
        }
        inkGlass();
    }

    /**
     * By day the music card's words follow its glass: dark on the light glass, white on the
     * dark (Glass.darkness), cross-fading as the photos do. (The app cards' words follow their
     * banners, as at night.)
     */
    private void inkGlass() {
        if (dayLook && homeInk != null && homeFrost != null) homeInk.ink(homeFrost.darkness());
    }

    /** Eases the veil to suit the next photo while the photos cross-fade. */
    private void animateVeil(float[] to) {
        if (veilAnim != null) veilAnim.cancel();
        final float[] from = veilNow.clone();
        veilAnim = ValueAnimator.ofFloat(0f, 1f);
        veilAnim.setDuration(1200);
        veilAnim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            applyVeil(new float[]{from[0] + (to[0] - from[0]) * t, from[1] + (to[1] - from[1]) * t, from[2] + (to[2] - from[2]) * t});
        });
        veilAnim.start();
    }

    /**
     * How strong the veil must be over this photo. Draws a small copy of what the screen
     * will show, then for each block of words finds the brightest spot behind it (by night;
     * the darkest by day) and the weakest veil that still gives the faintest words there
     * WCAG contrast of 4.5:1 (3:1 for the top-bar icons). A floor keeps the look steady.
     * Each block sits where its veil has faded a little; `reach` is how much is left there.
     */
    private float[] veilFor(Bitmap photo, android.graphics.Matrix fit) {
        final int w = 96, h = 54;
        Bitmap m = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(m);
        android.graphics.Matrix small = new android.graphics.Matrix(fit);
        small.postScale(w / (float) screenW, h / (float) screenH);
        cv.drawBitmap(photo, small, new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
        int[] px = new int[w * h];
        m.getPixels(px, 0, w, 0, 0, w, h);
        m.recycle();
        // By day the side shade fades sooner (applyVeil), so less of it reaches the words.
        boolean day = dayLook;
        //                  zone: left, top, right, bottom (share of the screen), reach, contrast
        float words = need(px, w, h, 0.04f, 0.20f, 0.52f, 0.64f, day ? 0.48f : 0.72f, 4.5);   // time, greeting, date
        float weather = need(px, w, h, 0.04f, 0.74f, 0.46f, 0.96f, day ? 0.5f : 0.74f, 4.5);
        float qr = need(px, w, h, 0.55f, 0.78f, 0.95f, 0.96f, day ? 0.76f : 0.84f, 4.5);      // send-photos words
        float bar = need(px, w, h, 0.04f, 0.02f, 0.96f, 0.10f, 0.84f, 3.0);     // top-bar icons
        // By day the floors are lower, so a bright photo stays bright; the contrast check
        // above still adds whatever shade the words need. The top bar needs none by day.
        return new float[]{Math.max(day ? 0.25f : 0.6f, Math.max(words, weather)),
                Math.max(day ? 0.2f : 0.5f, qr), day ? 0f : Math.max(0.3f, bar)};
    }

    /** The most a photo may be stretched to meet the edges: too little to notice, even on faces. */
    static final float MAX_STRETCH = 1.08f;

    /**
     * Makes a screen-shaped picture from a photo without cropping it. A photo close to the
     * screen's shape is stretched a hair to meet every edge. Any other keeps its shape and the
     * picture is carried on past its edges: a mirror image at the join, so there is no seam,
     * melting into a soft blur further out. A square or tall photo stands at the right, so what
     * is carried on lies to the left, in the shade behind the greeting. (Tried and turned down
     * by the owner: whole photos between blurred bands, cropping, and stretching all the way.)
     */
    private Bitmap wholeScreen(Bitmap b) {
        final int W = 1600, H = Math.round(1600f * screenH / screenW);
        float s = Math.min(W / (float) b.getWidth(), H / (float) b.getHeight());
        float w = Math.min(W, b.getWidth() * s * MAX_STRETCH), h = Math.min(H, b.getHeight() * s * MAX_STRETCH);
        float gapX = W - w, gapY = H - h;
        float x = gapX > W * 0.2f ? gapX : gapX / 2f, y = gapY / 2f;
        Bitmap out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        // The photo with its mirror images all round it: a tile that repeats by reflection.
        android.graphics.BitmapShader tile = new android.graphics.BitmapShader(b,
                android.graphics.Shader.TileMode.MIRROR, android.graphics.Shader.TileMode.MIRROR);
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(w / b.getWidth(), h / b.getHeight());
        m.postTranslate(x, y);
        tile.setLocalMatrix(m);
        paint.setShader(tile);
        c.drawRect(0, 0, W, H, paint);
        if (gapX >= 1f || gapY >= 1f) {
            Bitmap soft = softCopy(out);
            float melt = W * 0.12f;
            if (x >= 1f) melt(c, soft, new android.graphics.RectF(0, 0, x, H), x, 0, x - melt, 0);
            if (gapX - x >= 1f) melt(c, soft, new android.graphics.RectF(x + w, 0, W, H), x + w, 0, x + w + melt, 0);
            if (y >= 1f) {
                melt(c, soft, new android.graphics.RectF(0, 0, W, y), 0, y, 0, y - melt);
                melt(c, soft, new android.graphics.RectF(0, y + h, W, H), 0, y + h, 0, y + h + melt);
            }
            soft.recycle();
        }
        b.recycle();
        return out;
    }

    /** Lays the soft copy over `area`: not at all at the first point (the join), fully at the second. */
    private static void melt(Canvas c, Bitmap soft, android.graphics.RectF area, float x0, float y0, float x1, float y1) {
        int layer = c.saveLayer(area, null);
        c.drawBitmap(soft, null, new android.graphics.RectF(0, 0, c.getWidth(), c.getHeight()),
                new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
        android.graphics.Paint mask = new android.graphics.Paint();
        mask.setShader(new android.graphics.LinearGradient(x0, y0, x1, y1, 0, 0xFF000000, android.graphics.Shader.TileMode.CLAMP));
        mask.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN));
        c.drawRect(area, mask);
        c.restoreToCount(layer);
    }

    /** A small, strongly blurred copy: three passes of a box blur, across then down. */
    private static Bitmap softCopy(Bitmap b) {
        final int w = 200, h = Math.max(1, Math.round(200f * b.getHeight() / b.getWidth())), r = 7;
        Bitmap half = Bitmap.createScaledBitmap(b, w * 3, h * 3, true); // in two steps, so detail averages out
        Bitmap small = Bitmap.createScaledBitmap(half, w, h, true);
        half.recycle();
        int[] a = new int[w * h], z = new int[w * h];
        small.getPixels(a, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 3; pass++) {
            blurLines(a, z, w, h, r);  // z is a, blurred along its rows and turned on its side
            blurLines(z, a, h, w, r);
        }
        small.recycle();
        return Bitmap.createBitmap(a, w, h, Bitmap.Config.ARGB_8888);
    }

    private static void blurLines(int[] in, int[] out, int w, int h, int r) {
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int red = 0, green = 0, blue = 0;
            for (int d = -r; d <= r; d++) {
                int p = in[y * w + Math.max(0, Math.min(w - 1, x + d))];
                red += (p >> 16) & 255;
                green += (p >> 8) & 255;
                blue += p & 255;
            }
            int n = 2 * r + 1;
            out[x * h + y] = 0xFF000000 | (red / n) << 16 | (green / n) << 8 | blue / n;
        }
    }

    private android.graphics.Matrix fitMatrix(Bitmap b) {
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(screenW / (float) b.getWidth(), screenH / (float) b.getHeight());
        return m;
    }

    private float need(int[] px, int w, int h, float x0, float y0, float x1, float y1, float reach, double ratio) {
        List<Integer> zone = new ArrayList<>();
        for (int y = (int) (y0 * h); y < (int) Math.ceil(y1 * h); y++)
            for (int x = (int) (x0 * w); x < (int) Math.ceil(x1 * w); x++) zone.add(px[y * w + x]);
        if (zone.isEmpty()) return 0f;
        Collections.sort(zone, (a, b) -> Double.compare(lum(a), lum(b)));
        // The worst spot for white words, ignoring the odd stray pixel: 5% from the bright end.
        int worst = zone.get(zone.size() - 1 - zone.size() / 20);
        int faint = Color.alpha(fgFaint); // the faintest words on Home
        for (float a = 0f; a <= 0.97f; a += 0.02f) {
            int bg = mix(veil, worst, a);
            int text = mix(fg, bg, faint / 255f);
            if (contrast(text, bg) >= ratio) return Math.min(0.97f, a / reach);
        }
        return 0.97f;
    }

    /** `top` laid over `under` at strength a, as solid colours. */
    private static int mix(int top, int under, float a) {
        return Color.rgb(Math.round(Color.red(top) * a + Color.red(under) * (1 - a)),
                Math.round(Color.green(top) * a + Color.green(under) * (1 - a)),
                Math.round(Color.blue(top) * a + Color.blue(under) * (1 - a)));
    }

    /** WCAG relative luminance. */
    private static double lum(int c) {
        return 0.2126 * channel(Color.red(c)) + 0.7152 * channel(Color.green(c)) + 0.0722 * channel(Color.blue(c));
    }

    private static double channel(int v) {
        double s = v / 255.0;
        return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    private static double contrast(int a, int b) {
        double la = lum(a), lb = lum(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    /** Slideshow: the photos fill the screen and change every few seconds. */
    private void startAmbient() {
        if (slides.isEmpty()) {
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("No photos yet")
                    .setMessage("Scan the code at the bottom right of Home with your phone camera, then choose some photos.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        ambient = true;
        slide = 0;
        loadSlides(true); // switch to the screensaver album
        for (View v : new View[]{ui, words, scrimSide, scrimBottom, scrimTop, glow}) v.animate().alpha(0f).setDuration(600).start();
        updateTime();
        updateLockWeather();
        showNowPlaying();
        lock.animate().cancel();
        lock.setVisibility(View.VISIBLE);
        lock.animate().alpha(1f).setStartDelay(200).setDuration(800).start();
        showHint.animate().alpha(1f).setDuration(400).withEndAction(() ->
                showHint.animate().alpha(0f).setStartDelay(4000).setDuration(600).start()).start();
        handler.removeCallbacks(nextSlide);
        handler.postDelayed(nextSlide, SHOW_MS);
    }

    private void endAmbient() {
        if (!ambient) return;
        ambient = false;
        updateTime(); // a special day's confetti comes back with Home, not at the next minute
        showHint.animate().cancel();
        showHint.setAlpha(0f);
        lock.animate().cancel();
        lock.animate().alpha(0f).setStartDelay(0).setDuration(250).withEndAction(() -> lock.setVisibility(View.GONE)).start();
        for (View v : new View[]{ui, words, scrimSide, scrimBottom, scrimTop, glow}) v.animate().alpha(1f).setDuration(300).start();
        slide = 0;
        loadSlides(true); // back to the wallpaper album
        handler.removeCallbacks(nextSlide);
        handler.postDelayed(nextSlide, slideMs());
        focusFirstCard();
    }

    /** OK during the slideshow: remove the photo on screen, or carry on. */
    private void photoOptions() {
        if (slides.isEmpty()) return;
        final File shown = slides.get(Math.min(slide, slides.size() - 1));
        handler.removeCallbacks(nextSlide);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("This photo")
                .setItems(new String[]{"Remove this photo from the TV", "Keep it"}, (d, which) -> {
                    if (which == 0) photos.delete(PhotoServer.albumOf(shown), shown.getName()); // the next photo shows
                })
                .setOnDismissListener(d -> {
                    handler.removeCallbacks(nextSlide);
                    handler.postDelayed(nextSlide, slideMs());
                })
                .show();
    }

    private static volatile String homeFp;
    private static volatile boolean homeFpAsked;

    /** Shows or hides the box bottom right; the music card's width depends on it (homeNowWidth). */
    private void showQrBox(boolean on) {
        int vis = on ? View.VISIBLE : View.GONE;
        if (qrBox.getVisibility() == vis) return;
        qrBox.setVisibility(vis);
        if (homeNow != null) homeNow.requestLayout();
    }

    private void updateQr() {
        String address = PhotoServer.address();
        if (address == null) { showQrBox(false); return; }
        showQrBox(true);
        if (resumed) showCodeBanner();
        // The QR code opens the page and no more. The code is not in it, so a visitor who scans it
        // cannot use the TV: the owner types the code, which the TV shows once (showCodeBanner).
        // The home certificate's short code, so the owner can check the phone setup page shows the same.
        String fp = homeFp;
        if (fp == null && !homeFpAsked) {
            homeFpAsked = true;
            new Thread(() -> {
                String f = HomeTls.shortFingerprint(this);
                if (f == null) { homeFpAsked = false; return; } // locked or not ready: ask again next time
                homeFp = f;
                runOnUiThread(() -> { if (!isDestroyed()) updateQr(); });
            }, "home-fp").start();
        }
        qrCode.setText("Scan, or open " + address + (fp == null ? "" : "\nCheck code " + fp));
        qrCode.setLineSpacing(dp(4), 1f);
        String url = "http://" + address + "/";
        if (url.equals(qrFor)) return;
        qrFor = url;
        try {
            BitmapDrawable d = new BitmapDrawable(getResources(), Qr.bitmap(url, 4, 2));
            d.setFilterBitmap(false);
            qrImage.setImageDrawable(d);
        } catch (RuntimeException e) {
            showQrBox(false);
        }
    }

    // ================================================================== time and weather

    private void updateTime() {
        Calendar cal = Calendar.getInstance();
        if (testDay != null) cal.set(testDay[0], testDay[1] - 1, testDay[2]);
        Date now = cal.getTime();
        String t = String.valueOf(DateFormat.format(DateFormat.is24HourFormat(this) ? "HH:mm" : "h:mm a", now));
        timeText.setText(t);
        controlTime.setText(t);
        timeLabel.setText(city.isEmpty() ? "Local time" : "Local time in " + city);
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        // The birthday and name are set on the phone page and kept on the TV only. A special day
        // (Holidays, any year) speaks before the time of day, and the birthday before both.
        boolean birthday = PhotoServer.isBirthday(prefs, cal);
        Holidays.Day special = birthday ? new Holidays.Day("Happy birthday", Holidays.PARTY)
                : Holidays.on(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
        String greet = special != null ? special.words
                : hour < 5 ? "Good night" : hour < 12 ? "Good morning" : hour < 17 ? "Good afternoon" : "Good evening";
        String said = withName(greet);
        setHeadline(said);
        celebrate(special == null ? null : special.colours, cal.get(Calendar.DAY_OF_YEAR));
        dateLine.setText(DateFormat.format("EEEE d MMMM", now));
        lockDate.setText(DateFormat.format("EEEE d MMMM", now));
        lockTime.setText(DateFormat.format(DateFormat.is24HourFormat(this) ? "HH:mm" : "h:mm", now));
        if (ambient) {
            // Move the clock a few pixels each minute so it never stays burnt into one spot.
            java.util.Random r = new java.util.Random();
            lockClock.animate().translationX((r.nextFloat() - 0.5f) * dp(24))
                    .translationY((r.nextFloat() - 0.5f) * dp(16)).setDuration(3000).start();
        }
    }

    /** Testing only, from adb (--es date 2027-12-25, or today): the day the greeting believes it is. */
    private static int[] testDay;
    private static int partyDay = -1;
    private static long partyAt;
    private static final long PARTY_AGAIN_MS = 3_600_000;
    private Confetti confetti;
    private Runnable startConfetti = () -> { };

    /**
     * Confetti over Home all day on a special day (owner's choice, 1 January 2027), while Home is on
     * screen; colours null on any other day. It starts thick when Home first shows that day, then at
     * most once an hour, and falls gently the rest of the time.
     */
    private void celebrate(int[] colours, int day) {
        if (colours == null || !partyRoom()) { stopConfetti(); return; }
        if (confetti != null && java.util.Arrays.equals(confetti.colours, colours)) return; // falling already
        stopConfetti();
        handler.removeCallbacks(startConfetti);
        startConfetti = () -> { // once Home itself is drawn
            if (!partyRoom() || confetti != null || !(ui.getParent() instanceof FrameLayout)) return;
            long now = android.os.SystemClock.elapsedRealtime();
            boolean burst = day != partyDay || now - partyAt >= PARTY_AGAIN_MS;
            if (burst) { partyDay = day; partyAt = now; }
            confetti = new Confetti(this, colours, getResources().getDisplayMetrics().density, burst);
            ((FrameLayout) ui.getParent()).addView(confetti, new FrameLayout.LayoutParams(-1, -1));
        };
        handler.postDelayed(startConfetti, 1200);
    }

    /** Home itself is on screen: no slideshow, and no menu the confetti would fall over. */
    private boolean partyRoom() {
        return resumed && !ambient && appsPanel.getVisibility() != View.VISIBLE && control.getVisibility() != View.VISIBLE;
    }

    /** The confetti keeps out of the way while the owner moves through the cards (their choice, 1 January 2027), and comes back this long after the last move. */
    private static final long CONFETTI_BACK_MS = 1500;
    private final Runnable confettiBack = () -> { if (confetti != null) confetti.hide(false); };

    private void hushConfetti() {
        if (confetti == null) return;
        confetti.hide(true);
        handler.removeCallbacks(confettiBack);
        handler.postDelayed(confettiBack, CONFETTI_BACK_MS);
    }

    private void stopConfetti() {
        handler.removeCallbacks(confettiBack);
        handler.removeCallbacks(startConfetti);
        if (confetti != null) confetti.remove();
        confetti = null;
    }

    /**
     * Shows the greeting on one line and the name on the next, never more: a third line would push
     * the date onto the weather. One size fits the widest greeting, so the heading does not change
     * size through the day; only a long name makes it smaller, and past MIN_HEAD it is cut short.
     */
    private void setHeadline(String said) {
        String text = said.replaceFirst(", ", ",\n");
        if (text.contentEquals(headline.getText())) return;
        float width = screenW * 0.46f - dp(4);
        float widest = 0;
        headSize(MAX_HEAD);
        for (String line : ("Good afternoon,\nHappy birthday,\n" + text).split("\n")) {
            widest = Math.max(widest, headline.getPaint().measureText(line));
        }
        headSize(Math.max(MIN_HEAD, MAX_HEAD * Math.min(1f, width / widest)));
        headline.setText(text);
    }

    /** The heading's letters sit close together, so its words get a little more room to stay apart. */
    private void headSize(float sp) {
        headline.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (android.os.Build.VERSION.SDK_INT >= 29) headline.getPaint().setWordSpacing(headline.getTextSize() * 0.07f);
    }

    private static final float MAX_HEAD = 84, MIN_HEAD = 46; // the least fits "Happy Independence Day,"

    private void loadWeather() {
        weatherAt = System.currentTimeMillis();
        new Thread(() -> {
            Weather.Report r;
            try { r = Weather.fetch(this); } catch (Exception e) { r = null; }
            final Weather.Report report = r;
            runOnUiThread(() -> showWeather(report));
        }, "weather").start();
    }

    private void showWeather(Weather.Report r) {
        weatherBox.removeAllViews();
        if (r == null) {
            if (weather != null) { showWeather(weather); return; } // keep the last good report
            weatherAt = System.currentTimeMillis() - WEATHER_MS + 5 * 60_000; // try again in 5 minutes
            TextView none = text(15, fgFaint, "sans-serif-medium", Typeface.NORMAL);
            none.setText("Weather unavailable right now");
            weatherBox.addView(none);
            return;
        }
        weather = r;
        updateLockWeather();
        if (r.city != null && !r.city.isEmpty()) { city = r.city; updateTime(); }

        LinearLayout now = new LinearLayout(this);
        now.setOrientation(LinearLayout.VERTICAL);
        TextView what = text(15, fgSoft, "sans-serif-medium", Typeface.NORMAL);
        what.setText(Weather.describe(r.code) + " right now");
        LinearLayout temps = new LinearLayout(this);
        temps.setOrientation(LinearLayout.HORIZONTAL);
        temps.setGravity(Gravity.CENTER_VERTICAL);
        TextView big = text(68, fg, 300);
        big.setText(r.temp + "°");
        big.setLetterSpacing(-0.03f);
        big.setPadding(0, dp(8), 0, 0);
        TextView range = text(16, fgSoft, 500);
        range.setText("High " + r.high + "°\nLow " + r.low + "°");
        range.setLineSpacing(dp(4), 1f);
        range.setPadding(dp(16), dp(8), 0, 0);
        temps.addView(big);
        temps.addView(range);
        now.addView(what);
        now.addView(temps);
        weatherBox.addView(now);

        for (Weather.Hour h : r.next) {
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView when = text(13, fgFaint, "sans-serif-medium", Typeface.NORMAL);
            when.setText(hourLabel(h.time));
            when.setSingleLine(true);
            when.setGravity(Gravity.CENTER_HORIZONTAL);
            ImageView icon = new ImageView(this);
            icon.setImageResource(Weather.icon(h.code, h.day));
            icon.setColorFilter(fg);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(28), dp(28));
            ilp.topMargin = dp(8);
            ilp.bottomMargin = dp(6);
            TextView t = text(17, fg, "sans-serif-medium", Typeface.NORMAL);
            t.setText(h.temp + "°");
            t.setGravity(Gravity.CENTER_HORIZONTAL);
            col.addView(when, new LinearLayout.LayoutParams(-1, -2));
            col.addView(icon, ilp);
            col.addView(t, new LinearLayout.LayoutParams(-1, -2));
            col.setContentDescription(hourLabel(h.time) + ", " + Weather.describe(h.code) + ", " + h.temp + " degrees");
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(72), -2);
            clp.leftMargin = dp(20);
            clp.bottomMargin = dp(6);
            weatherBox.addView(col, clp);
        }
        fitWeather(); // the hours stay out of the way while the music card shows
    }

    private String hourLabel(String iso) {
        try {
            int hour = Integer.parseInt(iso.substring(11, 13));
            if (DateFormat.is24HourFormat(this)) return String.format(java.util.Locale.ROOT, "%02d:00", hour);
            int h12 = hour % 12 == 0 ? 12 : hour % 12;
            return h12 + (hour < 12 ? " AM" : " PM");
        } catch (RuntimeException e) {
            return "";
        }
    }

    // ================================================================== apps data

    private boolean loadingApps;

    /**
     * Reads the installed apps (names, icons, banners, colours) off the main thread, so
     * Home draws at once; the cards appear as soon as the list is ready.
     */
    private void refresh() {
        if (loadingApps) { appsDirty = true; return; } // once this load ends, load again
        appsDirty = false;
        loadingApps = true;
        new Thread(() -> {
            Map<String, App> fresh = new LinkedHashMap<>();
            PackageManager pm = getPackageManager();
            addResolved(pm, Intent.CATEGORY_LEANBACK_LAUNCHER, fresh);
            addResolved(pm, Intent.CATEGORY_LAUNCHER, fresh);
            runOnUiThread(() -> {
                loadingApps = false;
                if (isDestroyed()) return;
                apps.clear();
                apps.putAll(fresh);
                loadFavourites();
                buildCards(null);
                if (player != null) showNowPlaying(); // the playing app's own name, now that the list is in
                if (appsPanel.getVisibility() == View.VISIBLE) buildAppsGrid();
                if (appsDirty && resumed) refresh();
            });
        }, "apps-load").start();
    }

    private void addResolved(PackageManager pm, String category, Map<String, App> apps) {
        List<ResolveInfo> found = pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category), 0);
        for (ResolveInfo ri : found) {
            String pkg = ri.activityInfo.packageName;
            if (HIDDEN.contains(pkg) || apps.containsKey(pkg)) continue;
            App a = new App();
            a.pkg = pkg;
            a.label = label(pkg, ri.loadLabel(pm));
            a.banner = ri.activityInfo.loadBanner(pm);
            a.icon = ri.loadIcon(pm);
            a.tint = averageColour(a.icon);
            a.edge = edgeColour(a.banner, a.tint);
            a.launch = new Intent(Intent.ACTION_MAIN)
                    .addCategory(category)
                    .setComponent(new ComponentName(pkg, ri.activityInfo.name))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            apps.put(pkg, a);
        }
    }

    private void loadFavourites() {
        favourites.clear();
        String saved = prefs.getString("home_cards", null);
        List<String> wanted = saved == null ? Arrays.asList(DEFAULT_FAVOURITES) : Arrays.asList(TextUtils.split(saved, ","));
        for (String pkg : wanted) if (apps.containsKey(pkg) && !favourites.contains(pkg)) favourites.add(pkg);
        // Apps added to Home after the first run, once each (so removing one later sticks).
        for (String pkg : ADDED_LATER) {
            String flag = "added_" + pkg;
            if (prefs.getBoolean(flag, false) || !apps.containsKey(pkg)) continue;
            if (!favourites.contains(pkg)) favourites.add(pkg);
            prefs.edit().putBoolean(flag, true).apply();
        }
        sortFavourites();
        saveFavourites();
    }

    /** The Home row, A to Z by the names it shows (as the all-apps grid and the phone remote). */
    private void sortFavourites() {
        Collections.sort(favourites, (x, y) -> {
            App a = apps.get(x), b = apps.get(y);
            return (a == null ? x : a.label).compareToIgnoreCase(b == null ? y : b.label);
        });
    }

    private void saveFavourites() {
        prefs.edit().putString("home_cards", TextUtils.join(",", favourites)).remove("favourites").remove("order").apply();
    }

    // ================================================================== actions

    private void launch(App app) {
        try {
            startActivity(app.launch);
        } catch (RuntimeException e) {
            openPackage(app.pkg);
        }
    }

    private void openPackage(String pkg) {
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) return;
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (RuntimeException ignored) { }
    }

    /** HDMI and other inputs open in our own full-screen view, never the stock screen. */
    private void openInputs() {
        startActivity(new Intent(this, TvActivity.class).putExtra(TvActivity.EXTRA_PICK, true));
    }

    private void openSettings() {
        Intent i = getPackageManager().getLaunchIntentForPackage("com.cvte.settings");
        if (i == null) i = new Intent(Settings.ACTION_SETTINGS);
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (RuntimeException ignored) { }
    }

    // The TV maker's factory menu, the one Menu then 1147 opens (USB debugging, ADB and the rest).
    // It has no screen of its own: its service draws it over whatever is showing, given this command.
    private void openFactoryMenu() {
        Intent i = new Intent().setClassName("com.cvte.fac.menu", "com.cvte.fac.menu.app.TvMenuWindowManagerService")
                .putExtra("com.cvte.fac.menu.commmand", "com.cvte.fac.menu.commmand.factory_menu"); // "commmand" is their spelling
        boolean started;
        try { started = startService(i) != null; } catch (RuntimeException e) { started = false; }
        if (!started) android.widget.Toast.makeText(this, "The factory menu isn't on this TV.", android.widget.Toast.LENGTH_LONG).show();
    }

    private void appInfo(String pkg) {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", pkg, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException ignored) { }
    }

    private void options(String title, String[] labels, Runnable[] actions) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setItems(labels, (d, which) -> actions[which].run())
                .show();
    }

    // ================================================================== helpers

    private TextView text(float sp, int color, String family, int style) {
        int weight = style == Typeface.BOLD ? 700
                : family.endsWith("light") ? 300 : family.endsWith("medium") ? 500 : 400;
        return text(sp, color, weight);
    }

    /** Text in the screen's typeface at the given weight (300 light to 700 bold). */
    private TextView text(float sp, int color, int weight) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(font(weight));
        t.setIncludeFontPadding(false);
        // By day white words over the photo get a soft shadow, as on the iPhone lock screen.
        if (dayLook && (color | 0xFF000000) == WHITE) t.setShadowLayer(dp(10) + sp / 3f, 0, dp(1), 0x59000000);
        return t;
    }

    private Typeface font(int weight) {
        Typeface f = fonts.get(weight);
        if (f != null) return f;
        try {
            f = new Typeface.Builder(getAssets(), FONT)
                    .setFontVariationSettings("'wght' " + weight)
                    .build();
        } catch (RuntimeException e) {
            f = null;
        }
        if (f == null) f = Typeface.create("sans-serif", weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
        fonts.put(weight, f);
        return f;
    }

    private static int withAlpha(int color, float alpha) {
        return (Math.round(alpha * 255) << 24) | (color & 0x00FFFFFF);
    }

    private static float luminance(int c) {
        return (0.2126f * Color.red(c) + 0.7152f * Color.green(c) + 0.0722f * Color.blue(c)) / 255f;
    }

    /** The colour along the top edge of an app's banner, so the card can continue it upwards. */
    private static int edgeColour(Drawable banner, int fallback) {
        if (banner == null) return fallback;
        try {
            Bitmap b = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888);
            Drawable d = copy(banner);
            d.setBounds(0, 0, 32, 18);
            d.draw(new Canvas(b));
            long r = 0, g = 0, bl = 0, n = 0;
            for (int x = 0; x < 32; x++) for (int y = 0; y < 2; y++) {
                int p = b.getPixel(x, y);
                if (Color.alpha(p) < 200) continue;
                r += Color.red(p); g += Color.green(p); bl += Color.blue(p); n++;
            }
            b.recycle();
            return n == 0 ? fallback : Color.rgb((int) (r / n), (int) (g / n), (int) (bl / n));
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static Drawable copy(Drawable d) {
        Drawable.ConstantState cs = d.getConstantState();
        return cs == null ? d : cs.newDrawable().mutate();
    }

    /** A calm colour taken from the app's icon, for tiles without a banner. */
    private static int averageColour(Drawable icon) {
        try {
            Bitmap b = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888);
            Drawable d = copy(icon);
            d.setBounds(0, 0, 12, 12);
            d.draw(new Canvas(b));
            long r = 0, g = 0, bl = 0, n = 0;
            for (int x = 0; x < 12; x++) for (int y = 0; y < 12; y++) {
                int p = b.getPixel(x, y);
                if (Color.alpha(p) < 200) continue;
                r += Color.red(p); g += Color.green(p); bl += Color.blue(p); n++;
            }
            b.recycle();
            if (n == 0) return 0xFF2A2A2E;
            float[] hsv = new float[3];
            Color.RGBToHSV((int) (r / n), (int) (g / n), (int) (bl / n), hsv);
            hsv[1] = Math.min(hsv[1], 0.5f);
            hsv[2] = Math.min(Math.max(hsv[2] * 0.6f, 0.18f), 0.4f);
            return Color.HSVToColor(hsv);
        } catch (RuntimeException e) {
            return 0xFF2A2A2E;
        }
    }

    private static int lighten(int c, float by) {
        float[] hsv = new float[3];
        Color.colorToHSV(c, hsv);
        hsv[2] = Math.min(1f, hsv[2] + by);
        return Color.HSVToColor(hsv);
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
