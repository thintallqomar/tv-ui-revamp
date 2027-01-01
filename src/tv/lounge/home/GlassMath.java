package tv.lounge.home;

/**
 * The numbers behind the day glass (Glass): how much warm-white milk a card needs over the
 * blurred photo behind it so its words stay readable. The milk is set from the darkest spot
 * under the card: just enough that even there the glass reaches a luminance target, and never
 * less than a floor, so a bright photo still shows through. Over a dark photo the dark glass
 * does the same with a smoke from the brightest spot (smoke), and dark says which a card takes.
 * The app cards instead take two tones of their banner's colour (bannerTones), the photo's light
 * and shade mapped onto them by a colour matrix (range, toneMatrix).
 * WCAG luminance and contrast.
 * Plain Java with no Android types, so tools/test-units.ps1 checks it on the PC.
 */
final class GlassMath {
    private GlassMath() {}

    /** sRGB channel (0 to 255) to linear light, for WCAG luminance. */
    private static final double[] LINEAR = new double[256];
    static {
        for (int i = 0; i < 256; i++) {
            double c = i / 255.0;
            LINEAR[i] = c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
        }
    }

    /** WCAG relative luminance of an sRGB colour; alpha is ignored. */
    static double luminance(int c) {
        return 0.2126 * LINEAR[c >> 16 & 0xFF] + 0.7152 * LINEAR[c >> 8 & 0xFF] + 0.0722 * LINEAR[c & 0xFF];
    }

    /** WCAG contrast ratio between two colours, 1 to 21. */
    static double contrast(int a, int b) {
        double la = luminance(a), lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    /** top laid over under at strength t (0 to 1), blended in sRGB as Android draws it; opaque. */
    static int over(int top, int under, double t) {
        int out = 0xFF000000;
        for (int s = 16; s >= 0; s -= 8)
            out |= (int) Math.round((top >> s & 0xFF) * t + (under >> s & 0xFF) * (1 - t)) << s;
        return out;
    }

    /**
     * The milk Glass needs over px (w x h, the blurred photo) in the area [x0, x1) x [y0, y1) of
     * px's own pixels, cut to the picture: the least, in steps of 0.01 from min, that lifts the
     * area's darkest pixel to luminance target under milk; max if none does, or if the area
     * misses the picture.
     */
    static float milk(int[] px, int w, int h, int x0, int y0, int x1, int y1, int milk, float min, float max, double target) {
        int dark = extreme(px, w, h, x0, y0, x1, y1, false);
        if (dark == 0) return max;
        for (int i = 0; ; i++) {
            float m = min + i * 0.01f;
            if (m >= max) return max;
            if (luminance(over(milk, dark, m)) >= target) return m;
        }
    }

    /**
     * The dark glass's twin of milk: the least smoke, in steps of 0.01 from min, that brings the
     * area's brightest pixel down to luminance target or under, so white words keep 4.5:1; max
     * if none does, or if the area misses the picture.
     */
    static float smoke(int[] px, int w, int h, int x0, int y0, int x1, int y1, int smoke, float min, float max, double target) {
        int bright = extreme(px, w, h, x0, y0, x1, y1, true);
        if (bright == 0) return max;
        for (int i = 0; ; i++) {
            float m = min + i * 0.01f;
            if (m >= max) return max;
            if (luminance(over(smoke, bright, m)) <= target) return m;
        }
    }

    /**
     * The darkest (or brightest) pixel of px in [x0, x1) x [y0, y1), cut to the picture; 0 when
     * the area misses it (a photo's pixels are all opaque, so 0 is never one of them).
     */
    private static int extreme(int[] px, int w, int h, int x0, int y0, int x1, int y1, boolean brightest) {
        int ax = Math.max(0, x0), ay = Math.max(0, y0), bx = Math.min(w, x1), by = Math.min(h, y1);
        if (ax >= bx || ay >= by) return 0;
        int best = px[ay * w + ax];
        double lb = luminance(best);
        for (int y = ay; y < by; y++)
            for (int x = ax; x < bx; x++) {
                int p = px[y * w + x];
                double l = luminance(p);
                if (brightest ? l > lb : l < lb) { lb = l; best = p; }
            }
        return best;
    }

    /**
     * Whether a card takes the dark glass (smoke, white words) rather than the light (milk, dark
     * words): when it lets more of the photo through, by more than lean, so mid tones keep the
     * day look's light glass.
     */
    static boolean dark(float milk, float smoke, float lean) {
        return smoke + lean < milk;
    }

    /**
     * c moved along the line from black through c to white until its WCAG luminance is l:
     * darker by scaling its channels (hue kept), lighter by mixing it with white. Opaque.
     */
    static int withLuminance(int c, double l) {
        c |= 0xFF000000;
        boolean darker = luminance(c) > l;
        double a = 0, b = 1;
        int x = c;
        for (int i = 0; i < 24; i++) {
            double t = (a + b) / 2;
            x = darker ? scale(c, t) : over(0xFFFFFFFF, c, t);
            // Either way luminance grows with t.
            if (luminance(x) > l) b = t; else a = t;
        }
        return x;
    }

    private static int scale(int c, double t) {
        int out = 0xFF000000;
        for (int s = 16; s >= 0; s -= 8) out |= (int) Math.round((c >> s & 0xFF) * t) << s;
        return out;
    }

    /**
     * An app card's glass by day in its banner's own colour, as the night card takes it: the
     * photo's light and shade drawn in two tones of edge (the banner's top colour), {low, high}.
     * Under dark words: from edge at lightTarget up toward white, so 72% day ink keeps 4.5:1.
     * Under white words: from edge at darkTarget down to a deep shade, so 78% white keeps it.
     */
    static int[] tones(int edge, boolean darkWords, double lightTarget, double darkTarget) {
        if (darkWords) {
            int lo = withLuminance(edge, lightTarget);
            return new int[]{lo, over(0xFFFFFFFF, lo, 0.75)};
        }
        int hi = withLuminance(edge, darkTarget);
        return new int[]{scale(hi, 0.3), hi};
    }

    /** An app card's low tone under dark words. Its own number, so tuning the music card's milk (Glass.TARGET) leaves the app cards alone. */
    static final double TONE_LIGHT = 0.6;
    /** An app card's high tone under white words: darker than the smoke's 0.09, since a saturated red or blue under white keeps less contrast at the same luminance. */
    static final double TONE_DARK = 0.08;
    /** The least spread of the photo's light and shade that a card's two tones stretch over (range), so a flat area isn't blown into blotches. */
    static final float TONE_LEAST = 0.25f;

    /**
     * The app's rule for a banner's words, by day and night alike: dark on a light banner, white
     * on a dark one. Gamma-encoded weights over 0.45 (not WCAG luminance), so a sky blue or a mid
     * green counts as light.
     */
    static boolean lightBanner(int edge) {
        return (0.2126f * (edge >> 16 & 0xFF) + 0.7152f * (edge >> 8 & 0xFF) + 0.0722f * (edge & 0xFF)) / 255f > 0.45f;
    }

    /** The two tones of an app card's glass by day for a banner whose top colour is edge, with the words the app gives it (GlassTest sweeps every colour). */
    static int[] bannerTones(int edge) {
        return tones(edge, lightBanner(edge), TONE_LIGHT, TONE_DARK);
    }

    /**
     * How the frost under an area runs, as the colour matrix reads it (y = 0.2126 R + 0.7152 G
     * + 0.0722 B, 0 to 1): {start, span} from its darkest to its brightest pixel, the span at
     * least least (widened about its middle, kept within 0 to 1) so a flat area isn't stretched
     * into blotches; {0, 1} when the area misses the picture.
     */
    static float[] range(int[] px, int w, int h, int x0, int y0, int x1, int y1, float least) {
        int ax = Math.max(0, x0), ay = Math.max(0, y0), bx = Math.min(w, x1), by = Math.min(h, y1);
        if (ax >= bx || ay >= by) return new float[]{0f, 1f};
        float lo = 1f, hi = 0f;
        for (int y = ay; y < by; y++)
            for (int x = ax; x < bx; x++) {
                int p = px[y * w + x];
                float v = (0.2126f * (p >> 16 & 0xFF) + 0.7152f * (p >> 8 & 0xFF) + 0.0722f * (p & 0xFF)) / 255f;
                if (v < lo) lo = v;
                if (v > hi) hi = v;
            }
        float span = hi - lo;
        if (span < least) {
            lo -= (least - span) / 2f;
            span = least;
        }
        return new float[]{Math.max(0f, Math.min(lo, 1f - span)), span};
    }

    /**
     * A ColorMatrix (Android's 20 numbers) drawing a pixel in two tones: its y from start to
     * start + span becomes lo to hi, in one pass (this TV's graphics chip pays per pass).
     */
    static float[] toneMatrix(int lo, int hi, float start, float span) {
        span = Math.max(span, 1e-3f); // range never gives less than its least, but a zero would make Infinity
        float[] m = new float[20];
        for (int row = 0; row < 3; row++) {
            int s = 16 - 8 * row;
            float l = lo >> s & 0xFF, d = (hi >> s & 0xFF) - l;
            float k = d / (span * 255f);
            m[row * 5] = k * 0.2126f;
            m[row * 5 + 1] = k * 0.7152f;
            m[row * 5 + 2] = k * 0.0722f;
            m[row * 5 + 4] = l - d * start / span;
        }
        m[18] = 1f; // alpha kept
        return m;
    }

    /** from moved toward to by t (0 to 1), each channel and alpha evenly: a colour on its way between the two glasses. */
    static int blend(int from, int to, float t) {
        int out = 0;
        for (int s = 24; s >= 0; s -= 8)
            out |= Math.round((from >>> s & 0xFF) * (1 - t) + (to >>> s & 0xFF) * t) << s;
        return out;
    }

    /**
     * The milk folded into the photo's own drawing, as a LightingColorFilter's two colours: each
     * channel multiplied by (1 - m), then the milk times m added. The same as laying the milk
     * over at strength m, in one pass instead of two (this TV's graphics chip pays per pass).
     */
    static int[] filter(int milk, float m) {
        int keep = Math.round((1 - m) * 255);
        int add = 0;
        for (int s = 16; s >= 0; s -= 8) add |= Math.round((milk >> s & 0xFF) * m) << s;
        return new int[]{0xFF000000 | keep << 16 | keep << 8 | keep, 0xFF000000 | add};
    }
}
