package com.duck.gallery;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Size;
import java.io.File;
import java.util.HashMap;

/**
 * Thumbnails made by the system itself. The phone already keeps small cached pictures of every photo and video,
 * so asking for them is much faster than opening and shrinking each file again.
 */
final class Index {
    private static Context app;
    private static volatile HashMap<String, Long> ids; // path -> id * 2 + (1 when it is a video)
    private static volatile long builtAt;

    static Context context() { return app; }

    static void init(Context c) {
        if (app == null && c != null) app = c.getApplicationContext();
    }

    /** Reads the whole media index once (a second or less for tens of thousands of files). */
    static synchronized void build() {
        if (app == null) return;
        long now = System.currentTimeMillis();
        if (ids != null && now - builtAt < 30_000) return;
        HashMap<String, Long> m = new HashMap<>();
        try (Cursor c = app.getContentResolver().query(MediaStore.Files.getContentUri("external"),
                new String[]{"_id", "_data", "media_type"}, "media_type IN (1,3)", null, null)) {
            if (c != null) while (c.moveToNext()) {
                String p = c.getString(1);
                if (p != null) m.put(p, c.getLong(0) * 2 + (c.getInt(2) == 3 ? 1 : 0));
            }
        } catch (RuntimeException ignored) { }
        ids = m;
        builtAt = System.currentTimeMillis();
    }

    /** The system's thumbnail, or null when the file is not in the index (the caller then shrinks it itself). */
    @SuppressWarnings("deprecation")
    static Bitmap thumb(File f, int side) {
        if (app == null) return null;
        if (ids == null) build();
        Long v = ids == null ? null : ids.get(f.getPath());
        if (v == null) {
            if (ids != null && System.currentTimeMillis() - builtAt > 30_000) { // maybe a new file: look again, rarely
                build();
                v = ids.get(f.getPath());
            }
            if (v == null) return null;
        }
        boolean video = (v & 1) != 0;
        long id = v >> 1;
        ContentResolver cr = app.getContentResolver();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                Uri u = ContentUris.withAppendedId(video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        : MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
                return cr.loadThumbnail(u, new Size(side, side), null);
            }
            return video ? MediaStore.Video.Thumbnails.getThumbnail(cr, id, MediaStore.Video.Thumbnails.MINI_KIND, null)
                    : MediaStore.Images.Thumbnails.getThumbnail(cr, id, MediaStore.Images.Thumbnails.MINI_KIND, null);
        } catch (Exception e) {
            return null;
        }
    }
}
