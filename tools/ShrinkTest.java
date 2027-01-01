package tv.lounge.home;

/** Desktop checks for Shrink, the area-average picture shrink. Run by tools/test-units.ps1. */
public class ShrinkTest {
    static int failures;

    interface Check { void run(); }

    static void check(String name, Check c) {
        try { c.run(); System.out.println("PASS " + name); }
        catch (AssertionError | RuntimeException e) { failures++; System.out.println("FAIL " + name + ": " + e.getMessage()); }
    }

    static void is(Object want, Object got) {
        if (want == null ? got != null : !want.equals(got)) throw new AssertionError("want " + want + ", got " + got);
    }

    static int grey(int v) { return 0xFF000000 | v << 16 | v << 8 | v; }

    /** One-pixel black and white stripes, the hardest case for a shrink. */
    static int[] stripes(int w, int h) {
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) px[y * w + x] = grey(x % 2 == 0 ? 0 : 255);
        return px;
    }

    public static void main(String[] args) {
        check("stripes shrink to an even grey, not bands (300 to 168, the Spotify cover)", () -> {
            int[] out = Shrink.area(stripes(300, 300), 300, 300, 168, 168);
            is(168 * 168, out.length);
            int lo = 255, hi = 0;
            for (int p : out) { int g = p & 0xFF; lo = Math.min(lo, g); hi = Math.max(hi, g); }
            if (lo < 112 || hi > 143) throw new AssertionError("grey ranges " + lo + ".." + hi + ", want 112..143");
        });
        check("a flat colour stays exactly that colour", () -> {
            int[] px = new int[300 * 300];
            java.util.Arrays.fill(px, 0xFF3366CC);
            for (int p : Shrink.area(px, 300, 300, 168, 168)) is(0xFF3366CC, p);
        });
        check("exact halving averages each 2x2 block", () -> {
            int[] px = { grey(0), grey(100), grey(200), grey(40) };
            is(grey(85), Shrink.area(px, 2, 2, 1, 1)[0]); // (0+100+200+40)/4 = 85
        });
        check("each half of the picture stays on its side", () -> {
            int w = 300, h = 300;
            int[] px = new int[w * h];
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) px[y * w + x] = grey(x < 150 ? 0 : 255);
            int[] out = Shrink.area(px, w, h, 168, 168);
            is(0, out[10] & 0xFF);          // well inside the left half: black
            is(255, out[160] & 0xFF);       // well inside the right half: white
            // x=150 falls exactly between pixels 83 and 84 (150 * 168 / 300 = 84), so both stay pure.
            int mid = out[83] & 0xFF, mid2 = out[84] & 0xFF;
            if (!(mid == 0 && mid2 == 255)) throw new AssertionError("edge smeared: " + mid + ", " + mid2);
        });
        check("alpha is averaged too", () -> {
            int[] px = { 0x00000000, 0xFF000000 };
            is(0x80, Shrink.area(px, 2, 1, 1, 1)[0] >>> 24);
        });
        check("same size: unchanged", () -> {
            int[] px = { grey(1), grey(2), grey(3), grey(4) };
            is(java.util.Arrays.toString(px), java.util.Arrays.toString(Shrink.area(px, 2, 2, 2, 2)));
        });
        if (failures > 0) { System.out.println(failures + " failed"); System.exit(1); }
        System.out.println("test-shrink: all passed");
    }
}
