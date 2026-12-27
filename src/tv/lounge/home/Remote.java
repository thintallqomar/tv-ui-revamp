package tv.lounge.home;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The phone remote (the Remote tab of the phone page). Android keeps real key presses for
 * system apps, so each control takes the nearest route an ordinary app has:
 * - On Home, keys go through Home's own key handling (HomeActivity.remoteKey).
 * - In other apps, arrows and OK move and press the selection through the accessibility
 *   service (KeyService): this works in apps built from standard Android views, and may
 *   not in apps that draw their own menus.
 * - Play, pause and skipping use Android's media controls; volume uses the sound settings.
 * Every call here is made from the photo server's worker threads.
 */
final class Remote {

    private Remote() { }

    // ------------------------------------------------------------------ keys

    /** up, down, left, right, ok, back, home. Returns false when the key could not be used. */
    static boolean key(Context c, String k) {
        int code;
        switch (k) {
            case "up": code = KeyEvent.KEYCODE_DPAD_UP; break;
            case "down": code = KeyEvent.KEYCODE_DPAD_DOWN; break;
            case "left": code = KeyEvent.KEYCODE_DPAD_LEFT; break;
            case "right": code = KeyEvent.KEYCODE_DPAD_RIGHT; break;
            case "ok": code = KeyEvent.KEYCODE_DPAD_CENTER; break;
            case "back": code = KeyEvent.KEYCODE_BACK; break;
            case "home": KeyService.open(c, false); return true;
            default: return false;
        }
        if (HomeActivity.remoteKey(code)) return true;
        if (Helper.key(code)) return true; // a real key press, which every app takes
        KeyService s = KeyService.running;
        if (s == null) return false;
        if (code == KeyEvent.KEYCODE_BACK) return s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
        if (code == KeyEvent.KEYCODE_DPAD_CENTER) return press(s);
        int dir = code == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : code == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN
                : code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT : View.FOCUS_RIGHT;
        return move(s, dir);
    }

    /** Moves the selection one step, or scrolls a list that has no more items showing that way. */
    private static boolean move(KeyService s, int dir) {
        AccessibilityNodeInfo focus = s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (focus == null) {
            AccessibilityNodeInfo first = firstMatch(s.getRootInActiveWindow(), n -> n.isFocusable() && n.isVisibleToUser());
            return first != null && first.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        }
        AccessibilityNodeInfo next = focus.focusSearch(dir);
        if (next != null && !next.equals(focus) && next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) return true;
        boolean forward = dir == View.FOCUS_DOWN || dir == View.FOCUS_RIGHT;
        for (AccessibilityNodeInfo p = focus.getParent(); p != null; p = p.getParent()) {
            if (p.isScrollable()) return p.performAction(forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        }
        return false;
    }

    /** OK: presses the selected item, or the nearest pressable item around it. */
    private static boolean press(KeyService s) {
        AccessibilityNodeInfo focus = s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        for (AccessibilityNodeInfo n = focus; n != null; n = n.getParent()) {
            if (n.isClickable()) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        return false;
    }

    // ------------------------------------------------------------------ typing

    /**
     * Puts text into the text box selected on the TV (or the first one on screen), and
     * with enter, sends it as if Enter were pressed (a search, say).
     */
    static String type(String text, boolean enter) {
        KeyService s = KeyService.running;
        if (s == null) return "off";
        AccessibilityNodeInfo box = s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (box == null || !box.isEditable()) {
            // Prefer the app's own text box (a search or address bar) over boxes inside a web page.
            AccessibilityNodeInfo root = s.getRootInActiveWindow();
            box = firstMatch(root, n -> n.isEditable() && n.isVisibleToUser()
                    && n.getClassName() != null && n.getClassName().toString().endsWith("EditText"));
            if (box == null) box = firstMatch(root, n -> n.isEditable() && n.isVisibleToUser());
        }
        if (box == null) return "none";
        box.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        if (text != null) {
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            if (!box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return "none";
        }
        if (enter) box.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
        return "ok";
    }

    interface Test { boolean ok(AccessibilityNodeInfo n); }

    private static AccessibilityNodeInfo firstMatch(AccessibilityNodeInfo root, Test test) {
        if (root == null) return null;
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int seen = 0;
        while (!queue.isEmpty() && seen++ < 600) {
            AccessibilityNodeInfo n = queue.poll();
            if (test.ok(n)) return n;
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo ch = n.getChild(i);
                if (ch != null) queue.add(ch);
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ media and sound

    private static MediaController playing(Context c) {
        try {
            MediaSessionManager m = c.getSystemService(MediaSessionManager.class);
            List<MediaController> list = m.getActiveSessions(new ComponentName(c, MediaListener.class));
            MediaController best = null;
            for (MediaController mc : list) {
                PlaybackState st = mc.getPlaybackState();
                if (st != null && st.getState() == PlaybackState.STATE_PLAYING) return mc;
                if (best == null) best = mc;
            }
            return best;
        } catch (RuntimeException e) {
            return null; // media access not allowed on this TV
        }
    }

    /** toggle, next, prev, back10, fwd10. */
    static boolean media(Context c, String a) {
        MediaController mc = playing(c);
        if (mc == null) return false;
        MediaController.TransportControls t = mc.getTransportControls();
        PlaybackState st = mc.getPlaybackState();
        boolean isPlaying = st != null && st.getState() == PlaybackState.STATE_PLAYING;
        // getPosition() is where the player last reported; add the time played since then.
        long pos = st == null ? 0 : st.getPosition();
        if (isPlaying && st.getLastPositionUpdateTime() > 0)
            pos += (long) ((android.os.SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime()) * st.getPlaybackSpeed());
        android.media.MediaMetadata md = mc.getMetadata();
        long dur = md == null ? 0 : md.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION);
        if (dur > 0) pos = Math.min(pos, dur);
        switch (a) {
            case "toggle": if (isPlaying) t.pause(); else t.play(); return true;
            case "next": t.skipToNext(); return true;
            case "prev": t.skipToPrevious(); return true;
            case "back10": t.seekTo(Math.max(0, pos - 10_000)); return true;
            case "fwd10": t.seekTo(dur > 0 ? Math.min(dur, pos + 10_000) : pos + 10_000); return true;
            default: return false;
        }
    }

    /** up, down, mute. Shows the TV's own volume bar. */
    static boolean volume(Context c, String a) {
        AudioManager am = c.getSystemService(AudioManager.class);
        if (am == null) return false;
        int dir = "up".equals(a) ? AudioManager.ADJUST_RAISE : "down".equals(a) ? AudioManager.ADJUST_LOWER
                : "mute".equals(a) ? AudioManager.ADJUST_TOGGLE_MUTE : 0;
        if (dir == 0) return false;
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI);
        return true;
    }

    // ------------------------------------------------------------------ state

    /** What the phone shows: what is playing, the volume, and the look. As JSON. */
    static String state(Context c, SharedPreferences prefs) {
        StringBuilder j = new StringBuilder("{");
        MediaController mc = playing(c);
        if (mc != null) {
            MediaMetadata md = mc.getMetadata();
            PlaybackState st = mc.getPlaybackState();
            String title = md == null ? null : md.getString(MediaMetadata.METADATA_KEY_TITLE);
            String artist = md == null ? null : md.getString(MediaMetadata.METADATA_KEY_ARTIST);
            j.append("\"media\":{\"title\":").append(str(title))
                    .append(",\"artist\":").append(str(artist))
                    .append(",\"app\":").append(str(label(c, mc.getPackageName())))
                    .append(",\"playing\":").append(st != null && st.getState() == PlaybackState.STATE_PLAYING)
                    .append("},");
        }
        AudioManager am = c.getSystemService(AudioManager.class);
        if (am != null) {
            j.append("\"volume\":{\"level\":").append(am.getStreamVolume(AudioManager.STREAM_MUSIC))
                    .append(",\"max\":").append(am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
                    .append(",\"muted\":").append(am.isStreamMute(AudioManager.STREAM_MUSIC)).append("},");
        }
        j.append("\"look\":").append(str(prefs.getString("look_mode", "auto")))
                .append(",\"remote\":").append(KeyService.running != null)
                .append(",\"home\":").append(HomeActivity.front != null)
                // Goes up whenever an app is installed, updated or removed, so the phone reloads its apps.
                .append(",\"apps\":").append(appsSeq(c)).append('}');
        return j.toString();
    }

    // ------------------------------------------------------------------ apps

    /** Android's count of package changes since boot (0 if it can't tell). */
    private static int appsSeq(Context c) {
        try {
            android.content.pm.ChangedPackages cp = c.getPackageManager().getChangedPackages(0);
            return cp == null ? 0 : cp.getSequenceNumber();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** Every app that opens on a TV, by name. "card" says which are on Home. */
    static String apps(Context c) {
        PackageManager pm = c.getPackageManager();
        List<ResolveInfo> found = pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0);
        List<String[]> rest = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : found) {
            String p = ri.activityInfo.packageName;
            if (p.equals(c.getPackageName()) || !seen.add(p) || HomeActivity.HIDDEN.contains(p)) continue;
            rest.add(new String[]{p, HomeActivity.label(p, ri.loadLabel(pm))});
        }
        rest.sort((a, b) -> a[1].compareToIgnoreCase(b[1]));
        List<String> cards = HomeActivity.homeCards(c);
        StringBuilder j = new StringBuilder("[");
        for (String[] a : rest) {
            j.append(j.length() > 1 ? "," : "").append("{\"pkg\":").append(str(a[0]))
                    .append(",\"name\":").append(str(a[1])).append(",\"card\":").append(cards.contains(a[0])).append('}');
        }
        return j.append(']').toString();
    }

    static boolean launch(Context c, String pkg) {
        if (pkg == null || !pkg.matches("[A-Za-z0-9_.]+")) return false;
        PackageManager pm = c.getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(pkg);
        if (i == null) return false;
        try {
            c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** An app's icon as a 128 px PNG, for the phone's app row. */
    static byte[] icon(Context c, String pkg) {
        if (pkg == null || !pkg.matches("[A-Za-z0-9_.]+")) return null;
        try {
            Drawable d = c.getPackageManager().getApplicationIcon(pkg);
            Bitmap b = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
            d.setBounds(0, 0, 128, 128);
            d.draw(new Canvas(b));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
            b.recycle();
            return out.toByteArray();
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ inputs and power

    /** The TV's inputs (HDMI and so on) as JSON. */
    /** The phone's "Media and USB" entry; real input ids are never negative. */
    static final int MEDIA_ID = -2;

    /** The same list, names and order as the TV's own input list. */
    static String inputs(Context c) {
        StringBuilder j = new StringBuilder("[");
        List<TvInputs.Input> all = TvInputs.list();
        for (TvInputs.Input in : all) {
            if (TvInputs.isAndroid(in)) continue;
            j.append(j.length() > 1 ? "," : "").append("{\"id\":").append(in.id)
                    .append(",\"name\":").append(str(TvActivity.friendly(in))).append('}');
        }
        if (c.getPackageManager().resolveActivity(new Intent().setComponent(TvActivity.MEDIA), 0) != null) {
            j.append(j.length() > 1 ? "," : "").append("{\"id\":").append(MEDIA_ID)
                    .append(",\"name\":").append(str("Media and USB")).append('}');
        }
        return j.append(']').toString();
    }

    /** Opens the TV's USB browser, as chosen on the phone, so the popup block lets it through. */
    static boolean openMedia(Context c, SharedPreferences prefs) {
        TvInputs.backToAndroid(prefs); // the browser is an Android app: take the picture off any input
        KeyService.mediaChosen = true;
        KeyService.mediaChosenAt = android.os.SystemClock.uptimeMillis();
        try {
            c.startActivity(new Intent().setComponent(TvActivity.MEDIA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (RuntimeException e) {
            KeyService.mediaChosen = false;
            return false;
        }
    }

    static boolean input(Context c, SharedPreferences prefs, int id) {
        boolean ok = TvInputs.show(prefs, id);
        if (ok) {
            Intent i = new Intent(c, TvActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { c.startActivity(i); } catch (RuntimeException ignored) { }
        }
        return ok;
    }

    /** Puts the TV to sleep, as the remote's power button does (Android's lock-screen action). */
    static boolean off() {
        KeyService s = KeyService.running;
        return s != null && s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN);
    }

    // ------------------------------------------------------------------ helpers

    private static String label(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            return HomeActivity.label(pkg, pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }

    /** A JSON string, or null. */
    static String str(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            if (ch == '"' || ch == '\\') b.append('\\').append(ch);
            else if (ch < 0x20) b.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
            else b.append(ch);
        }
        return b.append('"').toString();
    }
}
