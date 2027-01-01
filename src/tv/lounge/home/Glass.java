package tv.lounge.home;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LightingColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.View;

/**
 * The day look's frosted glass for the Home cards (owner's choice, 31 December 2026): each card
 * shows the photo behind it, blurred, under a warm milk, with a lit rim along its top edge.
 * Live blur is far too much for this TV's graphics chip, so Home blurs a small copy of each
 * photo once (Frost, made by HomeActivity.frostOf) and each card draws the part of it that lies
 * behind the card, stretched back to the screen's size. The milk is folded into that same
 * drawing (one pass, as costly as the plain fill it replaces) and set per card from the darkest
 * spot behind it (GlassMath), so the faintest words keep 4.5:1.
 * Over a dark photo the light glass would need so much milk that it hid the photo, so there the
 * glass turns dark (owner's choice, 31 December 2026): a warm smoke instead of the milk, set from
 * the brightest spot behind it, with white words. Whichever lets more of the photo through wins
 * (GlassMath.dark), and HomeActivity sets the music card's words to match (darkness).
 * The app cards instead take their banner's colour, as the night cards do (owner's choice,
 * 31 December 2026; the photo's own colour beside a banner's looked muddy): the photo's light
 * and shade drawn in two tones of the banner's top colour (toned), dark under white words and
 * light under dark ones, so the glass runs into the banner like one tile.
 * A card that slides is drawn once into a layer and moved as a picture, so its glass is lined
 * up with where it will come to rest (rest): it lands exactly in place, with no jump.
 */
final class Glass extends Drawable {

    /** A small, blurred copy of what lies behind the cards, with its pixels kept for the milk. */
    static final class Frost {
        final Bitmap bmp;
        final int[] px;
        final int w, h;

        Frost(Bitmap bmp) {
            this.bmp = bmp;
            w = bmp.getWidth();
            h = bmp.getHeight();
            px = new int[w * h];
            bmp.getPixels(px, 0, w, 0, 0, w, h);
        }
    }

    /** What every glass on Home draws from: the frost now, the next while the photo changes, and how far it has come. */
    static final class Backdrop {
        Frost now, next;
        float t;
        int screenW, screenH;
    }

    /** The luminance the glass reaches even over its darkest spot (GlassTest: the faintest words keep 4.5:1). */
    static final double TARGET = 0.6;
    /** The least milk, so it always reads as frosted glass; the most, so a dark photo still tints it. */
    static final float MIN_MILK = 0.35f, MAX_MILK = 0.94f;
    /** The dark glass's luminance at most, even over its brightest spot (GlassTest: white words, the faintest at 78%, keep 4.5:1). */
    static final double DARK_TARGET = 0.09;
    /** The least smoke, so the dark glass still reads as a tinted pane; the most, as for the milk. */
    static final float MIN_SMOKE = 0.4f, MAX_SMOKE = 0.94f;
    /** How much less the dark glass must need before a card takes it, so mid tones keep the day look's light glass. */
    static final float LEAN = 0.05f;
    /** The outer hairline on the dark glass: light, as on the night card. */
    static final int EDGE_DARK = 0x2EFFFFFF;

    private final View host;
    private final Backdrop back;
    private final float radius, line, rimW;
    private final int edge;
    private int milkColor = 0xFFFAF8F5, smokeColor = 0xFF1D1A16;
    private boolean toned;
    private int toneLo, toneHi;
    private float restX, restY, restScale = 1f;
    // The last two light-or-dark answers (one per frost while the photos cross-fade), with the area
    // each was for. A toned card never asks light or dark: it keeps its colour filters here instead
    // (keptTone), so the 1.2 s photo fade doesn't rescan and rebuild them every frame.
    private final Frost[] keptFor = new Frost[2];
    private final long[] keptWhere = new long[2];
    private final boolean[] kept = new boolean[2];
    private final ColorFilter[] keptTone = new ColorFilter[2];
    private int keptNext;

    private final Paint photo = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint plain = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hairline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Matrix m = new Matrix();
    private final int[] at = new int[2];
    private Frost shaderNowOf, shaderNextOf;
    private BitmapShader shaderNow, shaderNext;
    private int rimFor = -1;
    private float drawnX = Float.NaN, drawnY = Float.NaN;

    /**
     * host is the card; radius its corners; edge an outer hairline colour (0: the card draws
     * its own rim, as the app cards' foreground does), line that rim's width. All in pixels.
     */
    Glass(View host, Backdrop back, float radius, int edge, float line) {
        this.host = host;
        this.back = back;
        this.radius = radius;
        this.edge = edge;
        this.line = line;
        this.rimW = line;
        hairline.setStyle(Paint.Style.STROKE);
        hairline.setStrokeWidth(line);
        hairline.setColor(edge);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(rimW);
    }

    /**
     * The milk's colour (warm white) and the smoke's (warm near-black), both touched by the
     * song's cover on the music card.
     */
    void setTint(int milk, int smoke) {
        milk |= 0xFF000000;
        smoke |= 0xFF000000;
        if (milk == milkColor && smoke == smokeColor) return;
        milkColor = milk;
        smokeColor = smoke;
        keptFor[0] = keptFor[1] = null; // the answers depended on the old colours
        invalidateSelf();
    }

    /** For an app card: the photo drawn in two tones of its banner's colour, lo for its darkest, hi for its brightest (GlassMath.bannerTones). */
    Glass toned(int lo, int hi) {
        toned = true;
        toneLo = lo | 0xFF000000;
        toneHi = hi | 0xFF000000;
        return this;
    }

    /**
     * How dark this glass is drawn now: 0 light (milk, dark words), 1 dark (smoke, white words),
     * between while the photos cross-fade. HomeActivity colours the music card's words from it.
     * (A toned app card's words follow its banner instead.)
     */
    float darkness() {
        if (toned) return 0f;
        Frost now = back.now, next = back.next;
        float a = now != null && darkOn(now) ? 1f : 0f;
        if (next == null || back.t <= 0f) return a;
        float b = darkOn(next) ? 1f : 0f;
        return a + (b - a) * back.t;
    }

    /** Whether this glass is dark over frost f, decided over its own area at rest. */
    private boolean darkOn(Frost f) {
        float kx = back.screenW / (float) f.w, ky = back.screenH / (float) f.h;
        float[] o = origin();
        float s = restScale;
        int x0 = (int) Math.floor(o[0] / kx), y0 = (int) Math.floor(o[1] / ky);
        int x1 = (int) Math.ceil((o[0] + host.getWidth() * s) / kx), y1 = (int) Math.ceil((o[1] + host.getHeight() * s) / ky);
        long where = where(x0, y0, x1, y1);
        for (int i = 0; i < 2; i++) if (keptFor[i] == f && keptWhere[i] == where) return kept[i];
        float milk = GlassMath.milk(f.px, f.w, f.h, x0, y0, x1, y1, milkColor, MIN_MILK, MAX_MILK, TARGET);
        float smoke = GlassMath.smoke(f.px, f.w, f.h, x0, y0, x1, y1, smokeColor, MIN_SMOKE, MAX_SMOKE, DARK_TARGET);
        boolean dark = GlassMath.dark(milk, smoke, LEAN);
        keptFor[keptNext] = f;
        keptWhere[keptNext] = where;
        kept[keptNext] = dark;
        keptNext ^= 1;
        return dark;
    }

    /** A toned card's colour filter over frost f's area x0..y1: the darkest and brightest of the photo there become the two tones. */
    private ColorFilter toneFilter(Frost f, int x0, int y0, int x1, int y1) {
        long where = where(x0, y0, x1, y1);
        for (int i = 0; i < 2; i++) if (keptFor[i] == f && keptWhere[i] == where) return keptTone[i];
        float[] range = GlassMath.range(f.px, f.w, f.h, x0, y0, x1, y1, GlassMath.TONE_LEAST);
        ColorFilter cf = new ColorMatrixColorFilter(GlassMath.toneMatrix(toneLo, toneHi, range[0], range[1]));
        keptFor[keptNext] = f;
        keptWhere[keptNext] = where;
        keptTone[keptNext] = cf;
        keptNext ^= 1;
        return cf;
    }

    /** An area of a frost, in frost pixels, as one key. */
    private static long where(int x0, int y0, int x1, int y1) {
        return ((long) (x0 & 0xFFFF) << 48) | ((long) (y0 & 0xFFFF) << 32) | ((long) (x1 & 0xFFFF) << 16) | (y1 & 0xFFFF);
    }

    /** Where the card comes to rest, as translation and scale (layoutCards); the glass lines up with that. */
    void rest(float x, float y, float scale) {
        if (x == restX && y == restY && scale == restScale) return;
        restX = x;
        restY = y;
        restScale = scale;
        invalidateSelf();
    }

    /** After a layout pass: draw again only if the card now stands somewhere else. */
    void realign() {
        if (back.now == null && back.next == null) return; // the plain card, before any photo: nothing to line up
        float[] o = origin();
        if (o[0] != drawnX || o[1] != drawnY) invalidateSelf();
    }

    /** The card's top-left corner on the screen when at rest. */
    private float[] origin() {
        int px = 0, py = 0;
        if (host.getParent() instanceof View) {
            ((View) host.getParent()).getLocationOnScreen(at);
            px = at[0];
            py = at[1];
        }
        float s = restScale;
        return new float[]{px + host.getLeft() + restX + host.getPivotX() * (1 - s),
                py + host.getTop() + restY + host.getPivotY() * (1 - s)};
    }

    @Override public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.isEmpty()) return;
        r.set(b);
        Frost now = back.now, next = back.next;
        if (now == null) {
            // Until the first photo: the old near-white card, or for an app card its banner's middle tone.
            plain.setColor(toned ? GlassMath.over(toneHi, toneLo, 0.5) : (milkColor & 0x00FFFFFF) | 0xF5000000);
            canvas.drawRoundRect(r, radius, radius, plain);
        }
        if (now != null || next != null) {
            float[] o = origin();
            drawnX = o[0];
            drawnY = o[1];
            if (now != null) {
                if (shaderNowOf != now) { shaderNowOf = now; shaderNow = shader(now); }
                frost(canvas, now, shaderNow, 255, o[0], o[1]);
            }
            if (next != null && back.t > 0f) {
                if (shaderNextOf != next) { shaderNextOf = next; shaderNext = shader(next); }
                frost(canvas, next, shaderNext, Math.round(255 * back.t), o[0], o[1]);
            }
        }
        // The rim: an outer hairline (when the card has none of its own), then a line of light
        // just inside it, bright along the top and fading down the sides: light from above.
        if (edge != 0) {
            float i = line / 2f;
            hairline.setColor(GlassMath.blend(edge, EDGE_DARK, darkness()));
            r.set(b.left + i, b.top + i, b.right - i, b.bottom - i);
            canvas.drawRoundRect(r, radius - i, radius - i, hairline);
        }
        if (rimFor != b.height()) {
            rimFor = b.height();
            rim.setShader(new LinearGradient(0, b.top, 0, b.bottom, 0xB3FFFFFF, 0x29FFFFFF, Shader.TileMode.CLAMP));
        }
        float i = line + rimW / 2f;
        r.set(b.left + i, b.top + i, b.right - i, b.bottom - i);
        canvas.drawRoundRect(r, Math.max(0f, radius - i), Math.max(0f, radius - i), rim);
    }

    private static BitmapShader shader(Frost f) {
        return new BitmapShader(f.bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
    }

    /** One frost, its milk or smoke (or two tones) folded in, through the card's rounded shape, lined up with the screen. */
    private void frost(Canvas canvas, Frost f, BitmapShader sh, int alpha, float ox, float oy) {
        float s = restScale;
        float kx = back.screenW / (float) f.w, ky = back.screenH / (float) f.h;
        // A frost pixel F lies on the screen at F * k; the card's own point L at o + L * s.
        m.setScale(kx / s, ky / s);
        m.postTranslate(-ox / s, -oy / s);
        sh.setLocalMatrix(m);
        float w = host.getWidth() * s, h = host.getHeight() * s;
        int x0 = (int) Math.floor(ox / kx), y0 = (int) Math.floor(oy / ky);
        int x1 = (int) Math.ceil((ox + w) / kx), y1 = (int) Math.ceil((oy + h) / ky);
        if (toned) {
            photo.setColorFilter(toneFilter(f, x0, y0, x1, y1));
        } else {
            // Light or dark is decided once per frost (darkOn); how much is set by this card's own area.
            boolean dark = darkOn(f);
            int tint = dark ? smokeColor : milkColor;
            float amount = dark ? GlassMath.smoke(f.px, f.w, f.h, x0, y0, x1, y1, smokeColor, MIN_SMOKE, MAX_SMOKE, DARK_TARGET)
                    : GlassMath.milk(f.px, f.w, f.h, x0, y0, x1, y1, milkColor, MIN_MILK, MAX_MILK, TARGET);
            int[] lf = GlassMath.filter(tint, amount);
            photo.setColorFilter(new LightingColorFilter(lf[0] & 0x00FFFFFF, lf[1] & 0x00FFFFFF));
        }
        photo.setShader(sh);
        photo.setAlpha(alpha);
        r.set(getBounds());
        canvas.drawRoundRect(r, radius, radius, photo);
    }

    @Override public void getOutline(Outline outline) {
        outline.setRoundRect(getBounds(), radius);
    }

    @Override public void setAlpha(int alpha) {}

    @Override public void setColorFilter(ColorFilter colorFilter) {}

    @Override public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
