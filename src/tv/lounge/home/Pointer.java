package tv.lounge.home;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * Pointer mode for the phone remote: a cursor drawn over every app, moved by the phone's
 * touch pad, and a tap where it points. For apps that draw their own screen and ignore the
 * arrow route (Spotify, for one) but do take touch. Uses the accessibility service's overlay
 * and gestures, so it needs no special permission beyond the service itself.
 * Calls come from the photo server's worker threads; all window work runs on the main thread.
 */
final class Pointer {

    private Pointer() { }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final int SIZE = 44;        // cursor, in screen pixels
    private static final long HIDE_MS = 6000;  // the cursor fades after this long untouched

    private static View cursor;
    private static WindowManager.LayoutParams lp;
    private static AccessibilityService owner;
    // Written by move() on the server's threads (once the screen size is known) and by ready()
    // on the main thread; read by tap and scroll on the server's threads.
    private static volatile int x = -1, y, w, h;

    private static final Runnable hide = () -> { if (cursor != null) cursor.setVisibility(View.GONE); };

    /** Moves the cursor by (dx, dy) screen pixels, showing it first. */
    static boolean move(int dx, int dy) {
        if (KeyService.running == null) return false;
        synchronized (Pointer.class) {
            if (w > 0 && x >= 0) { // known: move now, so a tap right after uses the new point
                x = clamp(x + dx, 0, w - 1);
                y = clamp(y + dy, 0, h - 1);
                main.post(() -> { if (ready()) place(); });
                return true;
            }
        }
        main.post(() -> {
            if (!ready()) return;
            synchronized (Pointer.class) {
                x = clamp(x + dx, 0, w - 1);
                y = clamp(y + dy, 0, h - 1);
            }
            place();
        });
        return true;
    }

    /** A tap where the cursor points. */
    static boolean tap() {
        KeyService s = KeyService.running;
        if (s == null) return false;
        int px, py;
        synchronized (Pointer.class) { px = x; py = y; }
        if (px >= 0 && Helper.tap(px, py)) { // a real touch, which every app takes
            main.post(() -> { if (ready()) { place(); pulse(); } });
            return true;
        }
        main.post(() -> {
            if (!ready()) return;
            // This firmware cancels accessibility touch gestures, so press the item under the
            // cursor directly; the gesture is only a fallback for screens that describe nothing.
            if (!clickAt(s, x, y)) {
                Path p = new Path();
                p.moveTo(x, y);
                p.lineTo(x, y + 1); // a one-point path counts as empty and Android refuses it
                gesture(s, p, 60);
            }
            place();
            pulse();
        });
        return true;
    }

    /** Scrolls the page under the cursor: a swipe the same way the phone's two fingers moved. */
    static boolean scroll(int dx, int dy) {
        KeyService s = KeyService.running;
        if (s == null) return false;
        int px, py;
        synchronized (Pointer.class) { px = x; py = y; }
        // A mouse wheel at the cursor, which every app takes. Fingers up (dy < 0) shows what is
        // further down, as a wheel turned towards you does (negative VSCROLL); fingers left
        // shows what is further right (positive HSCROLL).
        if (px >= 0 && (dx != 0 || dy != 0) && Helper.wheel(px, py, -notches(dx), notches(dy))) {
            main.post(() -> { if (ready()) place(); });
            return true;
        }
        main.post(() -> {
            if (!ready()) return;
            // A list under the cursor scrolls a page at a time (gestures are cancelled here).
            android.view.accessibility.AccessibilityNodeInfo list = at(s, x, y, n -> n.isScrollable());
            android.view.accessibility.AccessibilityNodeInfo root = s.getRootInActiveWindow();
            String app = root == null || root.getPackageName() == null ? "?" : root.getPackageName().toString();
            if (list != null) {
                boolean fwd = Math.abs(dy) >= Math.abs(dx) ? dy < 0 : dx < 0; // fingers up/left = further down/right
                boolean done = list.performAction(fwd ? android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        : android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
                android.util.Log.i("LoungePointer", "scroll " + app + ": list " + list.getClassName() + (fwd ? " forward " : " back ") + (done ? "done" : "refused"));
                if (done) { place(); return; }
            } else {
                android.util.Log.i("LoungePointer", "scroll " + app + ": no scrollable list under the cursor, swiping");
            }
            int len = Math.max(1, (int) Math.hypot(dx, dy));
            float k = Math.min(1f, (h * 0.45f) / len); // keep the swipe on screen
            Path p = new Path();
            p.moveTo(x, y);
            p.lineTo(clamp(x + (int) (dx * k), 0, w - 1), clamp(y + (int) (dy * k), 0, h - 1));
            gesture(s, p, 220);
            place();
        });
        return true;
    }

    /** Presses the smallest clickable item on screen that contains the point. */
    private static boolean clickAt(AccessibilityService s, int px, int py) {
        android.view.accessibility.AccessibilityNodeInfo n = at(s, px, py, android.view.accessibility.AccessibilityNodeInfo::isClickable);
        return n != null && n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
    }

    interface Want { boolean ok(android.view.accessibility.AccessibilityNodeInfo n); }

    /** The smallest visible item containing the point that passes the test, in the top window first. */
    private static android.view.accessibility.AccessibilityNodeInfo at(AccessibilityService s, int px, int py, Want want) {
        android.view.accessibility.AccessibilityNodeInfo best = null;
        long bestArea = Long.MAX_VALUE;
        android.graphics.Rect r = new android.graphics.Rect();
        java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
        android.view.accessibility.AccessibilityNodeInfo root = s.getRootInActiveWindow();
        if (root == null) return null;
        q.add(root);
        int seen = 0;
        while (!q.isEmpty() && seen++ < 1500) {
            android.view.accessibility.AccessibilityNodeInfo n = q.poll();
            n.getBoundsInScreen(r);
            if (!r.contains(px, py) || !n.isVisibleToUser()) continue; // children sit inside their parent
            if (want.ok(n)) {
                long area = (long) r.width() * r.height();
                if (area < bestArea) { best = n; bestArea = area; }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                android.view.accessibility.AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return best;
    }

    private static void gesture(AccessibilityService s, Path p, long ms) {
        try {
            boolean sent = s.dispatchGesture(new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0, ms)).build(),
                    new AccessibilityService.GestureResultCallback() {
                        @Override public void onCompleted(GestureDescription g) { android.util.Log.i("LoungePointer", "gesture done"); }
                        @Override public void onCancelled(GestureDescription g) { android.util.Log.w("LoungePointer", "gesture cancelled"); }
                    }, null);
            android.util.Log.i("LoungePointer", "gesture sent=" + sent);
        } catch (RuntimeException e) {
            android.util.Log.w("LoungePointer", "gesture failed", e);
        }
    }

    /** Builds the cursor window the first time, or again after the service restarted. */
    private static boolean ready() {
        AccessibilityService s = KeyService.running;
        if (s == null) return false;
        if (cursor != null && owner == s) return true;
        drop();
        WindowManager wm = s.getSystemService(WindowManager.class);
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        synchronized (Pointer.class) {
            w = dm.widthPixels; h = dm.heightPixels;
            if (x < 0) { x = w / 2; y = h / 2; }
        }
        lp = new WindowManager.LayoutParams(SIZE, SIZE,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        cursor = new Dot(s);
        try {
            wm.addView(cursor, lp);
            owner = s;
            return true;
        } catch (RuntimeException e) {
            cursor = null;
            return false;
        }
    }

    /** Removes the cursor (the service is going away). */
    static void drop() {
        if (cursor != null && owner != null) {
            try { owner.getSystemService(WindowManager.class).removeView(cursor); } catch (RuntimeException ignored) { }
        }
        cursor = null;
        owner = null;
    }

    private static void place() {
        lp.x = x - SIZE / 2;
        lp.y = y - SIZE / 2;
        cursor.setVisibility(View.VISIBLE);
        cursor.setAlpha(1f);
        try { owner.getSystemService(WindowManager.class).updateViewLayout(cursor, lp); } catch (RuntimeException ignored) { }
        main.removeCallbacks(hide);
        main.postDelayed(hide, HIDE_MS);
    }

    private static void pulse() {
        cursor.setScaleX(0.7f);
        cursor.setScaleY(0.7f);
        cursor.animate().scaleX(1f).scaleY(1f).setDuration(160).start();
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    /** Phone finger travel (screen pixels) as wheel notches: one per 60 px, at least one, at most 8. */
    static int notches(int d) {
        if (d == 0) return 0;
        int n = Math.max(1, Math.min(8, Math.round(Math.abs(d) / 60f)));
        return d < 0 ? -n : n;
    }

    /** A white dot with a dark ring, readable on any picture. */
    private static final class Dot extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        Dot(Context c) {
            super(c);
            fill.setColor(0xFFFFFFFF);
            fill.setShadowLayer(6, 0, 2, 0x99000000);
            ring.setColor(0xCC111111);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(3);
            setLayerType(LAYER_TYPE_SOFTWARE, null); // for the shadow
        }
        @Override protected void onDraw(Canvas cv) {
            float r = SIZE / 2f - 8;
            cv.drawCircle(SIZE / 2f, SIZE / 2f, r, fill);
            cv.drawCircle(SIZE / 2f, SIZE / 2f, r, ring);
        }
    }
}
