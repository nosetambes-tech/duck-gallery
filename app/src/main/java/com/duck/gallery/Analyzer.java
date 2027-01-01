package com.duck.gallery;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Measures every photo once (sharpness, brightness and how much of each color family it has) and remembers it,
 * so blurry, dark and color searches take seconds the second time, even after closing the app.
 * Work runs on several threads at once.
 */
final class Analyzer {
    private Analyzer() { }

    static final int BLUR = 0, BRIGHT = 1, COLORS = 2, SIZE = 14;
    private static final ConcurrentHashMap<String, float[]> memo = new ConcurrentHashMap<>();
    private static boolean loaded;

    interface Progress { void at(int done, int total); }

    private static String key(File f) { return f.getPath() + '|' + f.lastModified() + '|' + f.length(); }

    /** Measures of a photo already known, or null. */
    static float[] known(File f) { return memo.get(key(f)); }

    /** Analyzes what is missing (in parallel) and returns once every file has its measures. Stops early if cancel is set. */
    static void run(Context c, List<File> files, Progress progress, java.util.function.BooleanSupplier cancelled) {
        load(c);
        final List<File> todo = new ArrayList<>();
        for (File f : files) if (!memo.containsKey(key(f))) todo.add(f);
        final int total = todo.size();
        if (progress != null) progress.at(0, total);
        if (total == 0) return;
        int threads = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() - 1));
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        final AtomicInteger done = new AtomicInteger();
        final AtomicInteger next = new AtomicInteger();
        List<Future<?>> jobs = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            jobs.add(pool.submit(() -> {
                int i;
                while ((i = next.getAndIncrement()) < total && !cancelled.getAsBoolean()) {
                    File f = todo.get(i);
                    float[] m = measure(f);
                    memo.put(key(f), m != null ? m : new float[SIZE]);
                    int d = done.incrementAndGet();
                    if (progress != null && (d % 20 == 0 || d == total)) progress.at(d, total);
                }
            }));
        }
        for (Future<?> j : jobs) {
            try { j.get(); } catch (Exception ignored) { }
        }
        pool.shutdown();
        save(c);
    }

    /** All the numbers for one photo, from a small copy of it (no rotation needed: none of them depends on it). */
    private static float[] measure(File f) {
        Bitmap b = decode(f, 256);
        if (b == null) return null;
        try {
            int w = b.getWidth(), h = b.getHeight();
            int[] px = new int[w * h];
            b.getPixels(px, 0, w, 0, 0, w, h);
            float[] out = new float[SIZE];
            int[] g = new int[px.length];
            long sum = 0;
            for (int i = 0; i < px.length; i++) {
                int c = px[i];
                g[i] = (((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 151 + (c & 255) * 28) >> 8;
                sum += g[i];
            }
            out[BRIGHT] = px.length == 0 ? 0 : sum / (float) px.length;
            if (w >= 8 && h >= 8) {
                double s = 0, s2 = 0;
                int n = 0;
                for (int y = 1; y < h - 1; y++) {
                    for (int x = 1; x < w - 1; x++) {
                        int i = y * w + x;
                        int l = 4 * g[i] - g[i - 1] - g[i + 1] - g[i - w] - g[i + w];
                        s += l;
                        s2 += (double) l * l;
                        n++;
                    }
                }
                double mean = s / n;
                out[BLUR] = (float) (s2 / n - mean * mean);
            } else out[BLUR] = 1e9f; // too small to call blurry
            float[] hsv = new float[3];
            int n = 0;
            for (int y = 0; y < h; y += 2) {
                for (int x = 0; x < w; x += 2) {
                    android.graphics.Color.colorToHSV(px[y * w + x], hsv);
                    out[COLORS + MainActivity.family(hsv)]++;
                    n++;
                }
            }
            if (n > 0) for (int i = 0; i < 12; i++) out[COLORS + i] /= n;
            return out;
        } finally { b.recycle(); }
    }

    private static Bitmap decode(File f, int maxSide) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            if (o.outWidth <= 0) return null;
            o.inSampleSize = 1;
            while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > maxSide) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            return BitmapFactory.decodeFile(f.getPath(), o);
        } catch (Throwable t) {
            return null;
        }
    }

    // ---- remembered between launches ----

    private static File store(Context c) { return new File(c.getCacheDir(), "metrics.bin"); }

    private static synchronized void load(Context c) {
        if (loaded) return;
        loaded = true;
        File f = store(c);
        if (!f.isFile()) return;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 1 << 16))) {
            if (in.readInt() != SIZE) return;
            int n = in.readInt();
            for (int i = 0; i < n; i++) {
                String k = in.readUTF();
                float[] m = new float[SIZE];
                for (int j = 0; j < SIZE; j++) m[j] = in.readFloat();
                memo.put(k, m);
            }
        } catch (Exception ignored) { }
    }

    private static synchronized void save(Context c) {
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(store(c)), 1 << 16))) {
            out.writeInt(SIZE);
            out.writeInt(memo.size());
            for (Map.Entry<String, float[]> e : memo.entrySet()) {
                out.writeUTF(e.getKey());
                for (float v : e.getValue()) out.writeFloat(v);
            }
        } catch (Exception ignored) { }
    }
}
