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
        if (intent.getBooleanExtra(EXTRA_PICK, false)) showPicker();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Leaving the TV picture: hand the screen back to Android so input sound stops.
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

    /** Leave the input and always land on Home, never on whatever app was open before. */
    private void goHome() {
        KeyService.open(this, false);
        finish();
    }

    private void loadInputs() {
        new Thread(() -> {
            List<TvInputs.Input> all = TvInputs.list();
            TvInputs.androidSource(prefs); // remember Android's own source while it is on screen
            handler.post(() -> {
                inputs.clear();
                for (TvInputs.Input i : all) if (!TvInputs.isAndroid(i)) inputs.add(i);
                showing = prefs.getInt("input_on", -1);
                boolean pick = getIntent().getBooleanExtra(EXTRA_PICK, false);
                int last = prefs.getInt("last_input", -1);
                if (!pick && last >= 0 && hasInput(last)) select(last);
                else showPicker();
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
    private static String friendly(TvInputs.Input in) {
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
