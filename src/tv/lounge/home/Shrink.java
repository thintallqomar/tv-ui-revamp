package tv.lounge.home;

/**
 * Shrinks a picture by area: each new pixel is the average of exactly the old pixels it covers,
 * part pixels counted by how much of them it covers. A smooth shrink in one step (Android's
 * createScaledBitmap) reads only the 2x2 pixels nearest each new one, so between 1x and 2x
 * smaller it skips some old pixels and repeats others: fine lettering on a cover turns jagged.
 * Used for the Now playing cover (HomeActivity.sharpCover). Plain Java with no Android types, so
 * tools/test-units.ps1 checks it on the PC.
 */
final class Shrink {
    private Shrink() {}

    /** px is sw x sh ARGB pixels, row by row; returns dw x dh. Alpha is averaged like the colours. */
    static int[] area(int[] px, int sw, int sh, int dw, int dh) {
        if (sw == dw && sh == dh) return px.clone();
        int[] fx = new int[dw], fy = new int[dh];
        float[][] wx = spans(sw, dw, fx), wy = spans(sh, dh, fy);
        // Across first (sw x sh to dw x sh, four channels kept as fractions), then down.
        float[] across = new float[dw * sh * 4];
        for (int y = 0; y < sh; y++) {
            int row = y * sw;
            for (int x = 0; x < dw; x++) {
                float a = 0, r = 0, g = 0, b = 0;
                float[] w = wx[x];
                for (int k = 0; k < w.length; k++) {
                    int p = px[row + fx[x] + k];
                    float f = w[k];
                    a += (p >>> 24) * f;
                    r += (p >> 16 & 0xFF) * f;
                    g += (p >> 8 & 0xFF) * f;
                    b += (p & 0xFF) * f;
                }
                int i = (y * dw + x) * 4;
                across[i] = a;
                across[i + 1] = r;
                across[i + 2] = g;
                across[i + 3] = b;
            }
        }
        int[] out = new int[dw * dh];
        for (int y = 0; y < dh; y++) {
            float[] w = wy[y];
            for (int x = 0; x < dw; x++) {
                float a = 0, r = 0, g = 0, b = 0;
                for (int k = 0; k < w.length; k++) {
                    int i = ((fy[y] + k) * dw + x) * 4;
                    float f = w[k];
                    a += across[i] * f;
                    r += across[i + 1] * f;
                    g += across[i + 2] * f;
                    b += across[i + 3] * f;
                }
                out[y * dw + x] = channel(a) << 24 | channel(r) << 16 | channel(g) << 8 | channel(b);
            }
        }
        return out;
    }

    /**
     * For each of n new pixels along one side: the first of the m old pixels it covers (into
     * first), and the share each covered old pixel has in it (the shares add up to 1).
     */
    private static float[][] spans(int m, int n, int[] first) {
        float[][] w = new float[n][];
        for (int i = 0; i < n; i++) {
            double from = (double) i * m / n, to = (double) (i + 1) * m / n;
            int s = (int) Math.floor(from), e = Math.min(m, (int) Math.ceil(to));
            first[i] = s;
            w[i] = new float[e - s];
            for (int k = s; k < e; k++)
                w[i][k - s] = (float) ((Math.min(to, k + 1) - Math.max(from, k)) / (to - from));
        }
        return w;
    }

    private static int channel(float v) {
        int i = (int) (v + 0.5f);
        return i < 0 ? 0 : Math.min(i, 255);
    }
}
