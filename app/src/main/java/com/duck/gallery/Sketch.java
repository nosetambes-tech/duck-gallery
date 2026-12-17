package com.duck.gallery;

import android.graphics.Bitmap;

/** Turns a photo into something that looks drawn by hand: pencil lines, ink, or a colored drawing. */
final class Sketch {
    static final int PENCIL = 8, INK = 9, COLOR = 10;

    private Sketch() { }

    static Bitmap make(Bitmap src, int style) {
        final int w = src.getWidth(), h = src.getHeight(), n = w * h;
        int[] px = new int[n];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int[] gray = new int[n];
        int[] inv = new int[n];
        for (int i = 0; i < n; i++) {
            int c = px[i];
            int g = (((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 151 + (c & 255) * 28) >> 8;
            gray[i] = g;
            inv[i] = 255 - g;
        }
        int r = Math.max(2, Math.min(w, h) / 70);
        int[] tmp = new int[n];
        for (int pass = 0; pass < 3; pass++) {
            blur(inv, tmp, w, h, r, true);
            blur(tmp, inv, w, h, r, false);
        }
        for (int i = 0; i < n; i++) {
            int d = 255 - inv[i];
            int v = d <= 0 ? 255 : Math.min(255, gray[i] * 255 / d); // color dodge
            if (style == INK) {
                float t = Math.max(0, Math.min(1, (v - 150) / 65f));
                v = Math.round(255 * t * t * (3 - 2 * t));
            } else if (style == COLOR) {
                int c = px[i];
                int rr = ((c >> 16) & 255), gg = ((c >> 8) & 255), bb = c & 255;
                float k = (v / 255f) * 0.55f + 0.45f * (v > 235 ? 1f : v / 255f);
                int boost = v > 245 ? 255 : 0;
                px[i] = 0xFF000000 | (Math.min(255, Math.max(boost, (int) (rr * k * 1.15f))) << 16)
                        | (Math.min(255, Math.max(boost, (int) (gg * k * 1.15f))) << 8)
                        | Math.min(255, Math.max(boost, (int) (bb * k * 1.15f)));
                continue;
            }
            px[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, w, 0, 0, w, h);
        return out;
    }

    /** One box blur pass with a running sum; the edges repeat their last pixel. */
    private static void blur(int[] in, int[] out, int w, int h, int r, boolean horizontal) {
        int len = horizontal ? w : h, lines = horizontal ? h : w;
        int step = horizontal ? 1 : w, jump = horizontal ? w : 1;
        int size = 2 * r + 1;
        for (int line = 0; line < lines; line++) {
            int base = line * jump;
            int sum = in[base] * r;
            for (int k = 0; k <= r; k++) sum += in[base + Math.min(k, len - 1) * step];
            for (int i = 0; i < len; i++) {
                out[base + i * step] = sum / size;
                int add = Math.min(len - 1, i + r + 1), drop = Math.max(0, i - r);
                sum += in[base + add * step] - in[base + drop * step];
            }
        }
    }
}
