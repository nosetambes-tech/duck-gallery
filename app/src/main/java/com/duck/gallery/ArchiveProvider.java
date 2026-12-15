package com.duck.gallery;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Locale;

/** Lets other apps read files the person chose to open or send, and nothing hidden. */
public class ArchiveProvider extends ContentProvider {
    static final String AUTH = "com.duck.gallery.archive";

    private static final String VOL = "/_vol";

    static Uri uri(File f) {
        if (!f.getPath().startsWith(Util.ROOT.getPath() + "/"))
            return new Uri.Builder().scheme("content").authority(AUTH).encodedPath(VOL + Uri.encode(f.getPath(), "/")).build(); // USB or SD card
        String rel = f.getPath().substring(Util.ROOT.getPath().length() + 1);
        return new Uri.Builder().scheme("content").authority(AUTH).encodedPath("/" + Uri.encode(rel, "/")).build();
    }

    static String mime(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        String type = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(n.substring(dot + 1));
        return type != null ? type : "application/octet-stream";
    }

    private File file(Uri u) throws FileNotFoundException {
        try {
            String rel = u.getPath() == null ? "" : u.getPath();
            if (rel.startsWith(VOL + "/storage/")) {
                File v = new File(rel.substring(VOL.length())).getCanonicalFile();
                String p = v.getPath();
                if (!p.startsWith("/storage/") || p.startsWith("/storage/emulated") || p.startsWith("/storage/self") || !v.isFile())
                    throw new FileNotFoundException();
                for (String part : p.split("/")) if (part.startsWith(".")) throw new FileNotFoundException();
                return v;
            }
            File f = new File(Util.ROOT, rel).getCanonicalFile();
            String root = Util.ROOT.getCanonicalPath() + File.separator;
            if (!f.getPath().startsWith(root) || !f.isFile()) throw new FileNotFoundException();
            // Hidden folders (the vault, notes, trash) are never handed to other apps.
            for (String part : f.getPath().substring(root.length()).split("/"))
                if (part.startsWith(".")) throw new FileNotFoundException();
            return f;
        } catch (IOException e) {
            throw new FileNotFoundException();
        }
    }

    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
        return ParcelFileDescriptor.open(file(u), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri u) {
        try { return mime(file(u)); } catch (FileNotFoundException e) { return null; }
    }

    @Override public Cursor query(Uri u, String[] projection, String sel, String[] args, String order) {
        try {
            File f = file(u);
            MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
            c.addRow(new Object[]{f.getName(), f.length()});
            return c;
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
