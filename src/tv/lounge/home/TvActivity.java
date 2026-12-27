package tv.lounge.home;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Shows an HDMI or other input full screen. The TV draws input video on a
 * hardware layer behind all apps, so this screen is see-through and nothing
 * else is drawn behind it. Sources (or OK) opens the input list; Back or Home
 * leaves, and the TV switches back to its Android picture.
 */
public class TvActivity extends Activity {

    static final String EXTRA_PICK = "pick";

    /**
     * True when an input was still on screen as the power went (a real exit clears input_on),
     * so power-on should go back to it like an ordinary TV. False before the user unlocks,
     * when the saved choice cannot be read yet.
     */
    static boolean wasShowingInput(android.content.Context c) {
        if (homeWanted) return false;
        android.os.UserManager um = c.getSystemService(android.os.UserManager.class);
        if (um != null && !um.isUserUnlocked()) return false;
        SharedPreferences p = c.getSharedPreferences("home", MODE_PRIVATE);
        int on = p.getInt("input_on", -1);
        int last = p.getInt("last_input", -1);
        int resume = p.getInt("resume_input", -1);
        return last >= 0 && (on == last || resume == last);
    }

    /**
     * Copy of "an input to return to" in device storage, readable at power-on before the
     * user is unlocked, so Home can stay black instead of showing its backdrop. -1: none.
     */
    static void markResume(android.content.Context c, int id) {
        c.createDeviceProtectedStorageContext().getSharedPreferences("boot", MODE_PRIVATE)
                .edit().putInt("resume", id).commit();
    }

    static void markResumeName(android.content.Context c, String name) {
        c.createDeviceProtectedStorageContext().getSharedPreferences("boot", MODE_PRIVATE)
                .edit().putString("resume_name", name).apply();
    }

    /** "Back to HDMI 1", shown on black at power-on while the TV unlocks. */
    static String resumeLabel(android.content.Context c) {
        String n = c.createDeviceProtectedStorageContext().getSharedPreferences("boot", MODE_PRIVATE)
                .getString("resume_name", null);
        return n == null ? "Back to your input" : "Back to " + n;
    }

    static boolean mayResume(android.content.Context c) {
        return c.createDeviceProtectedStorageContext().getSharedPreferences("boot", MODE_PRIVATE)
                .getInt("resume", -1) >= 0;
    }

    /** The TV maker's USB media browser, offered in the input list as "Media and USB". */
    static final android.content.ComponentName MEDIA = new android.content.ComponentName(
            "com.cvte.tv.media", "com.cvte.tv.media.BrowserActivity");

    /**
     * Set once Home has been asked for after a power-on resume. The resume check would
     * otherwise still pass (input_on is cleared later, off the main thread) and send the
     * rebuilt Home straight back to the input.
     */
    static volatile boolean homeWanted;

    /** Opens this screen on the last input (no list). */
    static void resume(android.content.Context c) {
        c.startActivity(new Intent(c, TvActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<TvInputs.Input> inputs = new ArrayList<>();
    private int showing = -1;   // input this screen switched to, or -1
    private SharedPreferences prefs;

    private LinearLayout picker;
    private TextView badge;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setFormat(PixelFormat.TRANSLUCENT);
        prefs = getSharedPreferences("home", MODE_PRIVATE);

        FrameLayout root = new FrameLayout(this);
        picker = new LinearLayout(this);
        picker.setOrientation(LinearLayout.VERTICAL);
        picker.setPadding(dp(28), dp(32), dp(28), dp(28));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE61A1A1A);
        bg.setCornerRadius(dp(24));
        picker.setBackground(bg);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(dp(340), -2, Gravity.START | Gravity.CENTER_VERTICAL);
        plp.leftMargin = dp(56);
        root.addView(picker, plp);
        // Going straight back to an input: keep the list hidden; showPicker() reveals it if needed.
        if (!getIntent().getBooleanExtra(EXTRA_PICK, false)) picker.setVisibility(View.GONE);

        badge = new TextView(this);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        badge.setTextColor(0xFFFFFFFF);
        badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        badge.setPadding(dp(20), dp(10), dp(20), dp(10));
        GradientDrawable bb = new GradientDrawable();
        bb.setColor(0xB3000000);
        bb.setCornerRadius(dp(14));
        badge.setBackground(bb);
        badge.setAlpha(0f);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        blp.topMargin = dp(40);
        blp.leftMargin = dp(56);
        root.addView(badge, blp);
        setContentView(root);

        showMessage("Finding inputs...");
        TvInputs.connect(getApplication(), this::loadInputs);
        handler.postDelayed(() -> {
            if (!TvInputs.available()) showMessage("This TV did not allow switching inputs.");
        }, 6000);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // The phone switches the input first, then brings this screen forward. Android pauses and
        // resumes the screen to hand it the new intent, and onResume shows `showing` again: take
        // the phone's choice now, or the old input (say AV1) would replace it.
        int on = prefs.getInt("input_on", -1);
        if (on >= 0) showing = on;
        if (intent.getBooleanExtra(EXTRA_PICK, false)) showPicker();
    }

    /** True while this screen is in front (Home checks it before leaving its black wait). */
    static volatile boolean onScreen;

    @Override
    protected void onPause() {
        super.onPause();
        onScreen = false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        onScreen = true;
        // Back from standby with an input still chosen: the panel may have dropped to
        // the Android picture while it slept, so switch the input on again, like an HDMI
        // set waking to the same source. First launch has showing == -1, so this is skipped.
        if (showing >= 0) {
            final int id = showing;
            new Thread(() -> TvInputs.show(prefs, id), "input-resume").start();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Standby only turns the screen off; keep the input selected so waking returns to
        // it. Only a real exit (Back, Home or another app, all with the screen on) hands
        // the picture back to Android so its input sound stops.
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) return;
        if (KeyService.shuttingDown) return; // keep the input chosen for the next power-on
        // Holding Power shuts down with the screen still on, so this looks like a real exit.
        // Note what was left; KeyService turns it back into "resume" if a shutdown follows.
        prefs.edit().putInt("left_input", showing).putLong("left_at", android.os.SystemClock.elapsedRealtime())
                .remove("resume_input").apply();
        showing = -1;
        new Thread(() -> TvInputs.backToAndroid(prefs), "input-back").start();
        if (!isFinishing()) finish();
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_TV_INPUT
                || ((code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_MENU)
                && picker.getVisibility() != View.VISIBLE)) {
            showPicker();
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    public void onBackPressed() {
        if (picker.getVisibility() == View.VISIBLE && showing >= 0) {
            picker.setVisibility(View.GONE);
            return;
        }
        goHome();
    }

    /** The USB browser, chosen by the person, so KeyService lets its screens through. */
    private void openMedia() {
        KeyService.mediaChosen = true;
        KeyService.mediaChosenAt = android.os.SystemClock.uptimeMillis();
        try {
            startActivity(new Intent().setComponent(MEDIA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            KeyService.mediaChosen = false;
            showMessage("Could not open Media and USB.");
        }
    }

    /** Leave the input and always land on Home, never on whatever app was open before. */
    private void goHome() {
        KeyService.open(this, false);
        finish();
    }

    private void loadInputs() {
        new Thread(() -> {
            boolean pick = getIntent().getBooleanExtra(EXTRA_PICK, false);
            int last = prefs.getInt("last_input", -1);
            TvInputs.androidSource(prefs); // remember Android's own source while it is on screen
            // Going back to the last input: switch first, list afterwards (saves a second or so).
            boolean early = !pick && last >= 0 && TvInputs.show(prefs, last);
            List<TvInputs.Input> all = TvInputs.list();
            handler.post(() -> {
                inputs.clear();
                for (TvInputs.Input i : all) if (!TvInputs.isAndroid(i)) inputs.add(i);
                showing = prefs.getInt("input_on", -1);
                if (early && hasInput(last)) {
                    picker.setVisibility(View.GONE);
                    showing = last;
                    for (TvInputs.Input i : inputs) if (i.id == last) {
                        showMessage(friendly(i));
                        markResumeName(this, friendly(i));
                    }
                } else if (!pick && last >= 0 && hasInput(last)) select(last);
                else {
                    if (!pick) { // could not go back to the last input: do not try again next power-on
                        prefs.edit().remove("resume_input").apply();
                        new Thread(() -> markResume(getApplicationContext(), -1), "resume-clear").start();
                    }
                    showPicker();
                }
            });
        }, "input-list").start();
    }

    private boolean hasInput(int id) {
        for (TvInputs.Input i : inputs) if (i.id == id) return true;
        return false;
    }

    private void showPicker() {
        picker.removeAllViews();
        TextView title = text(30, 0xFFFFFFFF, Typeface.BOLD);
        title.setText("TV inputs");
        title.setPadding(dp(6), 0, 0, dp(18));
        picker.addView(title);
        if (inputs.isEmpty()) {
            TextView none = text(18, 0xB3FFFFFF, Typeface.NORMAL);
            none.setText(TvInputs.available() ? "No inputs found." : "Finding inputs...");
            none.setPadding(dp(6), 0, 0, dp(12));
            picker.addView(none);
        }
        View first = null;
        for (TvInputs.Input in : inputs) {
            View b = button(friendly(in), () -> select(in.id), in.id == showing);
            if (first == null || in.id == showing) first = b;
        }
        if (getPackageManager().resolveActivity(new Intent().setComponent(MEDIA), 0) != null) {
            View m = button("Media and USB", this::openMedia, false);
            if (first == null) first = m;
        }
        button("Back to Home", this::goHome, false);
        picker.setVisibility(View.VISIBLE);
        if (first != null) first.requestFocus();
        else if (picker.getChildCount() > 0) picker.getChildAt(picker.getChildCount() - 1).requestFocus();
    }

    private View button(String label, Runnable action, boolean current) {
        TextView b = text(20, 0xFFFFFFFF, Typeface.NORMAL);
        b.setText(current ? label + "  (on now)" : label);
        b.setPadding(dp(20), dp(15), dp(20), dp(15));
        b.setFocusable(true);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x1FFFFFFF);
        bg.setCornerRadius(dp(14));
        b.setBackground(bg);
        b.setOnFocusChangeListener((v, has) -> {
            bg.setColor(has ? 0xFFFFFFFF : 0x1FFFFFFF);
            b.setTextColor(has ? 0xFF111111 : 0xFFFFFFFF);
        });
        b.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(10);
        picker.addView(b, lp);
        return b;
    }

    private void select(int id) {
        picker.setVisibility(View.GONE);
        String name = "Input";
        for (TvInputs.Input i : inputs) if (i.id == id) name = friendly(i);
        final String label = name;
        new Thread(() -> {
            boolean ok = TvInputs.show(prefs, id);
            handler.post(() -> {
                if (ok) {
                    showing = id;
                    showMessage(label);
                    markResumeName(this, label);
                } else {
                    showMessage("Could not switch to " + label + ".");
                    showPicker();
                }
            });
        }, "input-select").start();
    }

    private void showMessage(String s) {
        badge.setText(s);
        badge.animate().cancel();
        badge.setAlpha(1f);
        badge.animate().alpha(0f).setStartDelay(3000).setDuration(600).start();
    }

    /** "HDMI1" becomes "HDMI 1". */
    static String friendly(TvInputs.Input in) {
        String n = in.name.trim();
        return n.replaceAll("(?i)^(hdmi|av|ypbpr|vga|pc|tv|atv|dtv)\\s*(\\d)", "$1 $2").toUpperCase(java.util.Locale.ROOT)
                .replace("ATV", "TV aerial").replace("DTV", "Digital TV");
    }

    private TextView text(float sp, int color, int style) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create("sans-serif-medium", style));
        return t;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
