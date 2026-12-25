package com.duck.gallery;

import android.graphics.Bitmap;
import android.widget.ImageView;
import android.util.LruCache;
import java.io.File;
import java.util.concurrent.*;

/** Thumbnails shared by every screen: one cache, newest request first, and no work for views that already scrolled away. */
final class Thumbs {
    private static final LruCache<String, Bitmap> cache =
            new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 6)) {
                @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
            };

    private static final ExecutorService pool = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
            new LinkedBlockingDeque<Runnable>() {
                @Override public boolean offer(Runnable r) { return offerFirst(r); }
            }, r -> {
                Thread t = new Thread(r, "thumbs");
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            });

    static void load(ImageView image, File f, long stamp, int side) {
        Index.init(image.getContext());
        String key = f.getPath() + '|' + stamp + '|' + side;
        image.setTag(key);
        Bitmap b = cache.get(key);
        if (b != null) {
            image.animate().cancel();
            image.setAlpha(1f);
            image.setImageBitmap(b);
            return;
        }
        image.animate().cancel();
        image.setAlpha(1f);
        image.setImageDrawable(null);
        pool.execute(() -> {
            if (!key.equals(image.getTag())) return; // scrolled away before we started
            Bitmap t = Util.thumb(f, side);
            if (t == null) return;
            cache.put(key, t);
            image.post(() -> {
                if (!key.equals(image.getTag())) return;
                image.setAlpha(0.35f);
                image.setImageBitmap(t);
                image.animate().alpha(1f).setDuration(110).start();
            });
        });
    }

    static void clear() { cache.evictAll(); }
}
