package tv.lounge.home;

/** Desktop checks for GlassMath, how milky the day glass must be to keep its words readable. Run by tools/test-units.ps1. */
public class GlassTest {
    static int failures;

    interface Check { void run(); }

    static void check(String name, Check c) {
        try { c.run(); System.out.println("PASS " + name); }
        catch (AssertionError | RuntimeException e) { failures++; System.out.println("FAIL " + name + ": " + e.getMessage()); }
    }

    static void that(boolean ok, String why) { if (!ok) throw new AssertionError(why); }

    static final int WHITE = 0xFFFFFFFF, BLACK = 0xFF000000;
    static final int DAY_CARD = 0xFFFAF8F5, DAY_INK = 0xFF1D1A16; // HomeActivity's day colours
    static final double TARGET = 0.6;
    // The dark glass by day (Glass): a warm smoke, the day ink's own near-black, over a dark photo.
    static final int SMOKE = DAY_INK;
    // Glass's own numbers, copied: Glass is an Android class the PC can't load.
    static final double DARK_TARGET = 0.09;
    static final float MIN_SMOKE = 0.4f, MAX_SMOKE = 0.94f, LEAN = 0.05f;
    // The banner-coloured glass's tones come from GlassMath itself (bannerTones, lightBanner), so
    // the app and these checks can't drift apart.
    // The words' faintest strengths as HomeActivity.withAlpha rounds them: 72% dark, 78% white.
    static final double FAINT_DARK = Math.round(0.72f * 255) / 255.0, FAINT_WHITE = Math.round(0.78f * 255) / 255.0;
    static final double DIM = 0x1F / 255.0; // a card sitting back

    static int[] fill(int w, int h, int c) { int[] p = new int[w * h]; java.util.Arrays.fill(p, c); return p; }

    /** A pixel through a ColorMatrix's 20 numbers, as Android applies it (channels 0 to 255, clamped). */
    static int apply(float[] m, int p) {
        float r = p >> 16 & 0xFF, g = p >> 8 & 0xFF, b = p & 0xFF, a = p >>> 24;
        int out = 0;
        for (int row = 0; row < 4; row++) {
            float v = m[row * 5] * r + m[row * 5 + 1] * g + m[row * 5 + 2] * b + m[row * 5 + 3] * a + m[row * 5 + 4];
            int c = Math.max(0, Math.min(255, Math.round(v)));
            out |= c << (row == 3 ? 24 : 16 - 8 * row);
        }
        return out;
    }

    public static void main(String[] args) {
        check("luminance and contrast follow WCAG: black on white is 21:1", () -> {
            that(Math.abs(GlassMath.luminance(WHITE) - 1) < 1e-9, "white " + GlassMath.luminance(WHITE));
            that(GlassMath.luminance(BLACK) == 0, "black " + GlassMath.luminance(BLACK));
            that(Math.abs(GlassMath.contrast(BLACK, WHITE) - 21) < 1e-6, "contrast " + GlassMath.contrast(BLACK, WHITE));
        });
        check("over a black photo the milk is just enough to reach the target", () -> {
            float m = GlassMath.milk(fill(10, 10, BLACK), 10, 10, 0, 0, 10, 10, DAY_CARD, 0.35f, 0.94f, TARGET);
            that(GlassMath.luminance(GlassMath.over(DAY_CARD, BLACK, m)) >= TARGET, "too little: " + m);
            that(GlassMath.luminance(GlassMath.over(DAY_CARD, BLACK, m - 0.02f)) < TARGET, "more than needed: " + m);
        });
        check("over a bright photo the milk stays at its least, so the photo shows through", () -> {
            float m = GlassMath.milk(fill(10, 10, 0xFFF0F0E8), 10, 10, 0, 0, 10, 10, DAY_CARD, 0.35f, 0.94f, TARGET);
            that(m == 0.35f, "milk " + m);
        });
        check("the darkest spot under the card decides", () -> {
            int[] px = fill(10, 10, WHITE);
            px[5 * 10 + 7] = BLACK; // one dark spot inside the card's area
            float spot = GlassMath.milk(px, 10, 10, 2, 2, 9, 9, DAY_CARD, 0.35f, 0.94f, TARGET);
            float black = GlassMath.milk(fill(10, 10, BLACK), 10, 10, 0, 0, 10, 10, DAY_CARD, 0.35f, 0.94f, TARGET);
            that(spot == black, spot + " vs " + black);
        });
        check("a dark spot outside the card's area doesn't count", () -> {
            int[] px = fill(10, 10, WHITE);
            px[0] = BLACK;
            that(GlassMath.milk(px, 10, 10, 2, 2, 9, 9, DAY_CARD, 0.35f, 0.94f, TARGET) == 0.35f, "counted");
        });
        check("an area running off the picture is cut to it, never out of range", () -> {
            float m = GlassMath.milk(fill(4, 4, BLACK), 4, 4, -3, -3, 9, 9, DAY_CARD, 0.35f, 0.94f, TARGET);
            that(m > 0.35f && m <= 0.94f, "milk " + m);
            that(GlassMath.milk(fill(4, 4, BLACK), 4, 4, 6, 6, 9, 9, DAY_CARD, 0.35f, 0.94f, TARGET) == 0.94f, "an area off the picture is treated as unknown: most milk");
        });
        check("never more than the most milk, even when the target can't be met", () -> {
            that(GlassMath.milk(fill(4, 4, BLACK), 4, 4, 0, 0, 4, 4, 0xFF404040, 0.35f, 0.94f, TARGET) == 0.94f, "over the cap");
        });
        check("the faintest words (day ink at 72%) stay 4.5:1 on the darkest glass, on a card sitting back (12% dim) too", () -> {
            float m = GlassMath.milk(fill(4, 4, BLACK), 4, 4, 0, 0, 4, 4, DAY_CARD, 0.35f, 0.94f, TARGET);
            int glass = GlassMath.over(DAY_CARD, BLACK, m);
            int words = GlassMath.over(DAY_INK, glass, 0.72);
            that(GlassMath.contrast(words, glass) >= 4.5, "on the music card: " + GlassMath.contrast(words, glass));
            double dim = 0x1F / 255.0;
            int glassBack = GlassMath.over(BLACK, glass, dim), wordsBack = GlassMath.over(BLACK, words, dim);
            that(GlassMath.contrast(wordsBack, glassBack) >= 4.5, "on a card sitting back: " + GlassMath.contrast(wordsBack, glassBack));
        });
        check("milk folded into one pass matches drawing it on top (the colour filter's numbers)", () -> {
            float m = 0.6f;
            int[] f = GlassMath.filter(DAY_CARD, m); // multiply, add
            int photo = 0xFF3A6E9C;
            int folded = 0xFF000000;
            for (int s = 16; s >= 0; s -= 8) {
                int ch = (photo >> s & 0xFF) * (f[0] >> s & 0xFF) / 255 + (f[1] >> s & 0xFF);
                folded |= Math.min(255, ch) << s;
            }
            int drawn = GlassMath.over(DAY_CARD, photo, m);
            for (int s = 16; s >= 0; s -= 8)
                that(Math.abs((folded >> s & 0xFF) - (drawn >> s & 0xFF)) <= 2, Integer.toHexString(folded) + " vs " + Integer.toHexString(drawn));
        });
        // ---- The dark glass: over a dark photo, smoke and white words instead of milk and dark ones.
        check("over a white photo the smoke is just enough to bring it down to the dark target", () -> {
            float s = GlassMath.smoke(fill(10, 10, WHITE), 10, 10, 0, 0, 10, 10, SMOKE, MIN_SMOKE, MAX_SMOKE, DARK_TARGET);
            that(GlassMath.luminance(GlassMath.over(SMOKE, WHITE, s)) <= DARK_TARGET, "too little: " + s);
            that(GlassMath.luminance(GlassMath.over(SMOKE, WHITE, s - 0.02f)) > DARK_TARGET, "more than needed: " + s);
        });
        check("over a dark photo the smoke stays at its least, so the photo shows through", () -> {
            float s = GlassMath.smoke(fill(10, 10, 0xFF181410), 10, 10, 0, 0, 10, 10, SMOKE, MIN_SMOKE, MAX_SMOKE, DARK_TARGET);
            that(s == MIN_SMOKE, "smoke " + s);
        });
        check("the brightest spot under the card decides the smoke, and one outside it doesn't count", () -> {
            int[] px = fill(10, 10, BLACK);
            px[5 * 10 + 7] = WHITE;
            float spot = GlassMath.smoke(px, 10, 10, 2, 2, 9, 9, SMOKE, MIN_SMOKE, MAX_SMOKE, DARK_TARGET);
            float white = GlassMath.smoke(fill(10, 10, WHITE), 10, 10, 0, 0, 10, 10, SMOKE, MIN_SMOKE, MAX_SMOKE, DARK_TARGET);
            that(spot == white, spot + " vs " + white);
            int[] out = fill(10, 10, BLACK);
            out[0] = WHITE;
            that(GlassMath.smoke(out, 10, 10, 2, 2, 9, 9, SMOKE, MIN_SMOKE, MAX_SMOKE, DARK_TARGET) == MIN_SMOKE, "counted");
        });
        check("smoke over an area off the picture is the most, as for the milk", () -> {
            that(GlassMath.smoke(fill(4, 4, WHITE), 4, 4, 6, 6, 9, 9, SMOKE, MIN_SMOKE, MAX_SMOKE, DARK_TARGET) == MAX_SMOKE, "not the most");
        });
        check("white words, the faintest at 78%, stay 4.5:1 on the lightest dark glass, on a card sitting back too", () -> {
            for (int photo : new int[]{WHITE, 0xFFE03020, 0xFF40C0FF, 0xFFFFE040}) { // white, a red shirt, sky, yellow
                float s = GlassMath.smoke(fill(4, 4, photo), 4, 4, 0, 0, 4, 4, SMOKE, MIN_SMOKE, MAX_SMOKE, DARK_TARGET);
                int glass = GlassMath.over(SMOKE, photo, s);
                int words = GlassMath.over(WHITE, glass, 0.78);
                String on = " over " + Integer.toHexString(photo);
                that(GlassMath.contrast(words, glass) >= 4.5, "on the glass" + on + ": " + GlassMath.contrast(words, glass));
                double dim = 0x1F / 255.0;
                int glassBack = GlassMath.over(BLACK, glass, dim), wordsBack = GlassMath.over(BLACK, words, dim);
                that(GlassMath.contrast(wordsBack, glassBack) >= 4.5, "sitting back" + on + ": " + GlassMath.contrast(wordsBack, glassBack));
            }
        });
        check("dark glass only where it needs clearly less than light: mid tones stay light by day", () -> {
            that(GlassMath.dark(0.6f, 0.4f, LEAN), "a dark photo stayed light");
            that(!GlassMath.dark(0.35f, 0.9f, LEAN), "a bright photo went dark");
            that(!GlassMath.dark(0.6f, 0.57f, LEAN), "a photo near the line went dark");
        });
        check("through the real numbers, a black photo goes dark and a white one stays light", () -> {
            float ml = GlassMath.milk(fill(4, 4, BLACK), 4, 4, 0, 0, 4, 4, DAY_CARD, 0.35f, 0.94f, TARGET);
            float md = GlassMath.smoke(fill(4, 4, BLACK), 4, 4, 0, 0, 4, 4, SMOKE, MIN_SMOKE, MAX_SMOKE, DARK_TARGET);
            that(GlassMath.dark(ml, md, LEAN), "black: milk " + ml + ", smoke " + md);
            float wl = GlassMath.milk(fill(4, 4, WHITE), 4, 4, 0, 0, 4, 4, DAY_CARD, 0.35f, 0.94f, TARGET);
            float wd = GlassMath.smoke(fill(4, 4, WHITE), 4, 4, 0, 0, 4, 4, SMOKE, MIN_SMOKE, MAX_SMOKE, DARK_TARGET);
            that(!GlassMath.dark(wl, wd, LEAN), "white: milk " + wl + ", smoke " + wd);
        });
        check("the words' colour moves evenly from the light glass's to the dark glass's, alpha too", () -> {
            that(GlassMath.blend(0x00000000, 0xFFFFFFFF, 0f) == 0x00000000, "start");
            that(GlassMath.blend(0x00000000, 0xFFFFFFFF, 1f) == 0xFFFFFFFF, "end");
            int half = GlassMath.blend(0x00000000, 0xFFFFFFFF, 0.5f);
            that(half == 0x80808080, Integer.toHexString(half));
            int quarter = GlassMath.blend(0x40000000, 0xC0FFFFFF, 0.25f); // alpha 64 to 192, black to white
            that(quarter == 0x60404040, Integer.toHexString(quarter));
        });
        // ---- The app cards by day: glass in the banner's own colour (the photo's light and shade, in two tones).
        check("a colour moved to a luminance keeps its hue: darker by scaling, lighter by mixing with white", () -> {
            int blue = GlassMath.withLuminance(0xFF1A98FF, DARK_TARGET);
            that(Math.abs(GlassMath.luminance(blue) - DARK_TARGET) < 0.005, "blue " + GlassMath.luminance(blue));
            that((blue & 0xFF) > (blue >> 16 & 0xFF), "still blue: " + Integer.toHexString(blue));
            int grey = GlassMath.withLuminance(BLACK, DARK_TARGET);
            that(Math.abs(GlassMath.luminance(grey) - DARK_TARGET) < 0.005, "black lifted " + GlassMath.luminance(grey));
            int paper = GlassMath.withLuminance(WHITE, TARGET);
            that(Math.abs(GlassMath.luminance(paper) - TARGET) < 0.005, "white lowered " + GlassMath.luminance(paper));
        });
        check("the app's light-banner rule: gamma-encoded weights over 0.45, so a sky blue or a mid green takes dark words", () -> {
            that(GlassMath.lightBanner(WHITE) && GlassMath.lightBanner(0xFFFFD400), "white and yellow are light");
            that(GlassMath.lightBanner(0xFF1A98FF) && GlassMath.lightBanner(0xFF00A86B), "sky blue and mid green are light");
            that(!GlassMath.lightBanner(BLACK) && !GlassMath.lightBanner(0xFFE50914) && !GlassMath.lightBanner(0xFF1C1C1E), "black, red, near-black are dark");
        });
        // Every banner colour, in steps of 15 per channel: the words the app gives it, at their faintest,
        // keep 4.5:1 anywhere between the two tones, a card sitting back too.
        check("every banner colour's glass keeps its words at 4.5:1, dark or white as the app picks, sitting back too", () -> {
            double worst = 21;
            String worstAt = "";
            for (int r = 0; r <= 255; r += 15) for (int g = 0; g <= 255; g += 15) for (int b = 0; b <= 255; b += 15) {
                int banner = 0xFF000000 | r << 16 | g << 8 | b;
                boolean light = GlassMath.lightBanner(banner);
                int[] t = GlassMath.bannerTones(banner);
                int ink = light ? DAY_INK : WHITE;
                double faint = light ? FAINT_DARK : FAINT_WHITE;
                for (int i = 0; i <= 20; i++) {
                    int glass = GlassMath.over(t[1], t[0], i / 20.0);
                    int words = GlassMath.over(ink, glass, faint);
                    String on = Integer.toHexString(banner) + (light ? " dark words" : " white words") + " at " + i + "/20";
                    double front = GlassMath.contrast(words, glass);
                    double back = GlassMath.contrast(GlassMath.over(BLACK, words, DIM), GlassMath.over(BLACK, glass, DIM));
                    that(front >= 4.5, on + ": " + front);
                    that(back >= 4.5, on + " sitting back: " + back);
                    if (Math.min(front, back) < worst) { worst = Math.min(front, back); worstAt = on; }
                }
            }
            System.out.printf("  closest: %.3f (%s)%n", worst, worstAt);
        });
        check("the two tones differ, so the photo's light and shade show through", () -> {
            for (int banner : new int[]{0xFF000000, 0xFFE50914, 0xFF1C1C1E, 0xFF0F79AF}) { // dark banners: white words
                int[] t = GlassMath.bannerTones(banner);
                that(GlassMath.luminance(t[1]) - GlassMath.luminance(t[0]) > 0.04, Integer.toHexString(banner) + " too flat");
            }
            int[] w = GlassMath.bannerTones(WHITE);
            that(GlassMath.luminance(w[1]) - GlassMath.luminance(w[0]) > 0.15, "white too flat");
        });
        check("the frost's range under a card is its darkest and brightest y, with a floor so a flat area isn't stretched", () -> {
            int[] px = fill(10, 10, 0xFF808080);
            px[3 * 10 + 3] = 0xFF404040;
            px[6 * 10 + 6] = 0xFFC0C0C0;
            float[] r = GlassMath.range(px, 10, 10, 0, 0, 10, 10, 0.25f);
            that(Math.abs(r[0] - 0x40 / 255f) < 0.01 && Math.abs(r[1] - (0xC0 - 0x40) / 255f) < 0.01, r[0] + ", " + r[1]);
            float[] flat = GlassMath.range(fill(10, 10, 0xFF808080), 10, 10, 0, 0, 10, 10, 0.25f);
            that(Math.abs(flat[1] - 0.25f) < 1e-6, "span " + flat[1]);
            that(flat[0] + flat[1] <= 1.0001f && flat[0] >= 0f, "the stretched range stays in 0..1: " + flat[0]);
            float[] off = GlassMath.range(px, 10, 10, 20, 20, 30, 30, 0.25f);
            that(off[0] == 0f && off[1] == 1f, "off the picture: the whole range");
        });
        check("the colour matrix turns the range's darkest into the low tone and its brightest into the high", () -> {
            int lo = 0xFF0A2440, hi = 0xFF2B6DB0;
            float[] m = GlassMath.toneMatrix(lo, hi, 0.25f, 0.5f);
            int dark = apply(m, 0xFF404040), bright = apply(m, 0xFFBFBFBF); // y 0.25 and 0.75
            for (int s = 16; s >= 0; s -= 8) {
                that(Math.abs((dark >> s & 0xFF) - (lo >> s & 0xFF)) <= 1, "low " + Integer.toHexString(dark));
                that(Math.abs((bright >> s & 0xFF) - (hi >> s & 0xFF)) <= 1, "high " + Integer.toHexString(bright));
            }
        });
        check("a range with no spread still gives a usable colour matrix, never Infinity or NaN", () -> {
            for (float v : GlassMath.toneMatrix(0xFF0A2440, 0xFF2B6DB0, 0.5f, 0f))
                that(!Float.isNaN(v) && !Float.isInfinite(v), "matrix value " + v);
        });
        if (failures > 0) { System.out.println(failures + " failed"); System.exit(1); }
        System.out.println("test-glass: all passed");
    }
}
