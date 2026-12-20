package com.duck.gallery;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Collections;
import java.util.Locale;

/** Receives "open with Archivitos" from other apps and sends the file to the right screen. */
public class OpenActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        final Intent in = getIntent();
        final Uri u = in == null ? null : in.getData();
        if (u == null) { finish(); return; }
        final String type = in.getType() == null ? "" : in.getType();
        new Thread(() -> {
            File f = null;
            try { f = local(u); } catch (Exception ignored) { }
            final File file = f;
            runOnUiThread(() -> route(u, type, file));
        }).start();
    }

    private File local(Uri u) throws Exception {
        if ("file".equals(u.getScheme()) && u.getPath() != null) return new File(u.getPath());
        String name = null;
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (RuntimeException ignored) { }
        if (name == null) name = u.getLastPathSegment() == null ? "archivo" : u.getLastPathSegment();
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        File dir = new File(getCacheDir(), "open");
        dir.mkdirs();
        File out = new File(dir, name);
        try (InputStream in = getContentResolver().openInputStream(u); OutputStream o = new FileOutputStream(out)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        }
        return out;
    }

    private void route(Uri u, String type, File f) {
        String n = f == null ? "" : f.getName().toLowerCase(Locale.ROOT);
        Intent go;
        if (type.startsWith("audio/") || n.matches(".*\\.(mp3|m4a|aac|flac|wav|ogg|opus)")) {
            go = new Intent(this, MusicActivity.class).setAction(Intent.ACTION_VIEW).setData(u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else if (f != null && (type.startsWith("image/") || type.startsWith("video/") || Util.isMedia(f))) {
            ViewerActivity.sequence = f.getPath().startsWith(getCacheDir().getPath()) ? Collections.singletonList(f) : null;
            go = new Intent(this, ViewerActivity.class).putExtra("path", f.getPath());
        } else if (f != null && (ReadLib.isBookName(n) || type.equals("application/epub+zip"))) {
            ReadLib.openFile(this, f, this::finish);
            return;
        } else if (f != null && n.matches(".*\\.(zip|rar|7z|tar|gz|tgz|xz|001)")) {
            go = new Intent(this, ArchiveViewActivity.class).putExtra("path", f.getPath());
        } else if (type.contains("pdf") || type.startsWith("text/") || n.endsWith(".pdf") || n.matches(".*\\.(txt|md|csv|json|xml|html|log)")) {
            go = new Intent(this, DocsActivity.class).setAction(Intent.ACTION_VIEW).setData(u).setType(type.isEmpty() ? null : type);
            go.setDataAndType(u, type.isEmpty() ? null : type);
        } else {
            Util.toast(this, "Archivitos no puede abrir este tipo de archivo");
            finish();
            return;
        }
        startActivity(go);
        finish();
    }
}
