package tv.lounge.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewGroup;

import java.util.Random;

/**
 * Confetti falling over Home for as long as it is there: all day on a special day, whenever Home
 * is on screen (owner's choice, 1 January 2027).
 * It falls in a see-through surface of its own, drawn at half size on its own thread by the
 * processor, so Home is never redrawn for it. It still moves at about 15 frames a second on this
 * TV, drawn by either chip: the graphics chip must put the full-screen layers together each time.
 * Before this, as an ordinary view each piece's step redrew the whole screen, about
 * 97 ms a frame on this TV's graphics chip. Each piece's place is worked out from the clock, so a
 * slow frame never slows the fall. It takes no focus and no clicks.
 */
final class Confetti extends SurfaceView implements SurfaceHolder.Callback {
    private static final int BURST = 80, STEADY = 36; // pieces at the start of the party, and after it
    private static final float LATEST = 2.6f; // seconds over which the burst sets off
    private static final long FRAME_MS = 33;
    private static final int SCALE = 2; // the surface is this much smaller than the screen

    final int[] colours;
    private final int pieces;
    private final float unit; // one dp, in surface pixels
    private final Random random = new Random();
    private final double[] start = new double[BURST]; // doubles: a float second is too coarse after hours
    private final float[] x = new float[BURST], speed = new float[BURST],
            sway = new float[BURST], phase = new float[BURST], spin = new float[BURST], size = new float[BURST];
    private final int[] colour = new int[BURST];
    private volatile long began = SystemClock.uptimeMillis(); // moved on by each time spent hidden
    private volatile boolean hidden;
    private long hiddenAt;
    private volatile Thread drawing;

    /** burst: begin with a thick fall before the steady one. */
    Confetti(Context context, int[] colours, float dp, boolean burst) {
        super(context);
        this.colours = colours;
        this.unit = dp / SCALE;
        this.pieces = burst ? BURST : STEADY;
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setZOrderOnTop(true);
        getHolder().setFormat(PixelFormat.TRANSLUCENT);
        getHolder().addCallback(this);
        // The steady pieces set off over a whole fall's time, so they are spread out for good.
        for (int i = 0; i < pieces; i++) piece(i, random.nextFloat() * (burst ? LATEST : 5f));
    }

    private void piece(int i, double at) {
        x[i] = random.nextFloat();
        start[i] = at;
        speed[i] = 0.13f + random.nextFloat() * 0.13f; // screens a second: 4 to 8 s from top to bottom
        sway[i] = (10 + random.nextFloat() * 26) * unit;
        phase[i] = random.nextFloat() * 6.28f;
        spin[i] = (random.nextBoolean() ? 1 : -1) * (60 + random.nextFloat() * 160);
        size[i] = (8 + random.nextFloat() * 6) * unit;
        colour[i] = colours[random.nextInt(colours.length)];
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w > 0 && h > 0) getHolder().setFixedSize(w / SCALE, h / SCALE);
    }

    /**
     * Out of the way while the cards move (its full-screen layer made their frames 45 ms instead of
     * 32), then on again from the same spot. Only the layer is hidden: taking the view out would
     * lay the whole window out again, just as the first card starts to slide.
     */
    void hide(boolean hide) {
        if (hide == hidden) return;
        long now = SystemClock.uptimeMillis();
        if (hide) hiddenAt = now; else began += now - hiddenAt;
        hidden = hide;
        showLayer();
    }

    private void showLayer() {
        if (android.os.Build.VERSION.SDK_INT < 29) return; // there it only stands still
        android.view.SurfaceControl sc = getSurfaceControl();
        if (sc == null || !sc.isValid()) return;
        try (android.view.SurfaceControl.Transaction t = new android.view.SurfaceControl.Transaction()) {
            t.setVisibility(sc, !hidden).apply();
        }
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        if (hidden) showLayer(); // a new layer starts out shown
        Thread t = new Thread(() -> fall(holder.getSurface()), "confetti");
        t.setPriority(Thread.MIN_PRIORITY + 1);
        drawing = t;
        t.start();
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) { }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        Thread t = drawing;
        drawing = null; // the thread must be done with the surface before this returns
        if (t == null) return;
        t.interrupt();
        try { t.join(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void fall(Surface surface) {
        Paint paint = new Paint();
        int failed = 0; // in a row
        while (drawing == Thread.currentThread() && surface.isValid()) {
            if (hidden) {
                try { Thread.sleep(50); } catch (InterruptedException e) { return; }
                continue;
            }
            long now = SystemClock.uptimeMillis();
            try {
                Canvas c = surface.lockCanvas(null);
                try { draw(c, paint, (now - began) / 1000.0); }
                finally { surface.unlockCanvasAndPost(c); }
                failed = 0;
            } catch (RuntimeException e) { // the surface went away mid-frame, or a passing fault
                if (++failed >= 5) { android.util.Log.w("Lounge", "confetti stopped", e); return; }
            }
            try { Thread.sleep(failed > 0 ? 500 : Math.max(5, FRAME_MS - (SystemClock.uptimeMillis() - now))); }
            catch (InterruptedException e) { return; }
        }
    }

    private void draw(Canvas c, Paint paint, double t) {
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
        int w = c.getWidth(), h = c.getHeight();
        for (int i = 0; i < pieces; i++) {
            float age = (float) (t - start[i]);
            if (age < 0) continue;
            float y = -size[i] + age * speed[i] * h;
            if (y > h + size[i]) {
                if (i < STEADY) piece(i, t + random.nextFloat() * 1.5f); // round again, as a new piece
                continue;
            }
            float s = size[i];
            c.save();
            c.translate(x[i] * w + sway[i] * (float) Math.sin(age * 1.7f + phase[i]), y);
            c.rotate(age * spin[i]);
            c.scale(1f, (float) Math.cos(age * 4f + phase[i])); // turning over as it falls
            paint.setColor(colour[i]);
            c.drawRect(-s / 2, -s * 0.3f, s / 2, s * 0.3f, paint);
            c.restore();
        }
    }

    void remove() {
        if (getParent() instanceof ViewGroup) ((ViewGroup) getParent()).removeView(this);
    }
}
