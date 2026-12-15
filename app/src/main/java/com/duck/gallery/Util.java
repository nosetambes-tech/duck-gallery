package com.duck.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.*;
import android.media.ExifInterface;
import android.media.MediaScannerConnection;
import android.media.ThumbnailUtils;
import android.provider.MediaStore;
import android.os.Environment;
import android.text.InputType;
import android.widget.*;
import java.io.*;
import java.util.*;

final class Util {
    static final File ROOT = Environment.getExternalStorageDirectory();
    static final File ALBUMS = new File(ROOT, "Pictures/DuckGallery");

    interface TextAction { void run(String text); }
    interface FolderAction { void run(File folder); }

    private static boolean ends(File f, String... exts) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        for (String e : exts) if (n.endsWith(e)) return true;
        return false;
    }

    static boolean isVideo(File f) { return ends(f, ".mp4", ".mkv", ".webm", ".3gp", ".mov", ".avi"); }
    static boolean isGif(File f) { return ends(f, ".gif"); }

    /** A photo, GIF or video. */
    static boolean isMedia(File f) {
        return f.isFile() && !f.getName().startsWith(".") && (isVideo(f)
                || ends(f, ".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif"));
    }

    static List<File> folders(File dir) {
        List<File> out = new ArrayList<>();
        File[] all = dir.listFiles();
        if (all != null) for (File f : all)
            if (f.isDirectory() && !f.getName().startsWith(".") && !f.equals(new File(ROOT, "Android"))) out.add(f);
        out.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return out;
    }

    static List<File> media(File dir) {
        List<File> out = new ArrayList<>();
        File[] all = dir.listFiles();
        if (all != null) for (File f : all) if (isMedia(f)) out.add(f);
        out.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return out;
    }

    /** Never overwrite: adds (1), (2)... when the name is taken. */
    static File unique(File dir, String name) {
        File f = new File(dir, name);
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; f.exists(); i++) f = new File(dir, base + " (" + i + ")" + ext);
        return f;
    }

    static void scan(Context c, File... files) {
        String[] paths = new String[files.length];
        for (int i = 0; i < files.length; i++) paths[i] = files[i].getAbsolutePath();
        MediaScannerConnection.scanFile(c.getApplicationContext(), paths, null, null);
    }

    private static void collect(File f, List<File> out) {
        if (f.isDirectory()) {
            File[] all = f.listFiles();
            if (all != null) for (File c : all) collect(c, out);
        } else out.add(f);
    }

    static boolean move(Context c, File src, File destDir) {
        if (destDir.equals(src.getParentFile())) return true;
        if (src.isDirectory() && (destDir.getAbsolutePath() + "/").startsWith(src.getAbsolutePath() + "/")) return false;
        List<File> old = new ArrayList<>();
        collect(src, old);
        File target = unique(destDir, src.getName());
        if (!src.renameTo(target)) return false;
        List<File> changed = new ArrayList<>(old);
        collect(target, changed);
        scan(c, changed.toArray(new File[0]));
        Store.moved(src, target);
        return true;
    }

    /** Sends photos and videos to the trash and removes the folders left empty. */
    static int delete(Context c, Collection<File> items) {
        List<File> files = new ArrayList<>(), dirs = new ArrayList<>();
        for (File f : items) gather(f, files, dirs);
        int failed = Store.trash(c, files);
        for (File d : dirs) d.delete(); // only succeeds when empty
        return failed;
    }

    private static void gather(File f, List<File> files, List<File> dirs) {
        if (f.isDirectory()) {
            File[] all = f.listFiles();
            if (all != null) for (File child : all)
                if (child.isDirectory() || isMedia(child)) gather(child, files, dirs);
            dirs.add(f); // children first
        } else files.add(f);
    }

    @SuppressWarnings("deprecation")
    static Bitmap load(File f, int maxSide) {
        if (isVideo(f)) return ThumbnailUtils.createVideoThumbnail(f.getPath(),
                MediaStore.Images.Thumbnails.MINI_KIND);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        o.inSampleSize = 1;
        while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > maxSide) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
        if (b == null) return null;
        Matrix m = new Matrix();
        try {
            switch (new ExifInterface(f.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                case 2: m.setScale(-1, 1); break;
                case 3: m.setRotate(180); break;
                case 4: m.setScale(1, -1); break;
                case 5: m.setRotate(90); m.postScale(-1, 1); break;
                case 6: m.setRotate(90); break;
                case 7: m.setRotate(-90); m.postScale(-1, 1); break;
                case 8: m.setRotate(-90); break;
                default: return b;
            }
        } catch (IOException e) { return b; }
        return Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
    }

    static void toast(Context c, String s) { Toast.makeText(c, s, Toast.LENGTH_SHORT).show(); }

    static Button button(Context c, String text, Runnable action) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    static void confirm(Activity a, String message, Runnable yes) {
        new AlertDialog.Builder(a).setMessage(message)
                .setPositiveButton("Sí", (d, w) -> yes.run())
                .setNegativeButton("Cancelar", null).show();
    }

    static void ask(Activity a, String title, String initial, TextAction action) {
        EditText e = new EditText(a);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setText(initial);
        new AlertDialog.Builder(a).setTitle(title).setView(e)
                .setPositiveButton("Aceptar", (d, w) -> {
                    String s = e.getText().toString().trim();
                    if (s.isEmpty() || s.contains("/") || s.startsWith(".")) toast(a, "Nombre no válido");
                    else action.run(s);
                })
                .setNegativeButton("Cancelar", null).show();
    }

    /** Folder browser used to choose where to move things. */
    static void pickFolder(Activity a, File dir, FolderAction action) {
        ALBUMS.mkdirs();
        List<File> subs = folders(dir);
        List<String> names = new ArrayList<>();
        boolean atRoot = dir.equals(ROOT);
        if (!atRoot) names.add("⬅ Atrás");
        for (File f : subs) names.add("📁 " + f.getName());
        String title = atRoot ? "Mover a…" : dir.getName();
        AlertDialog.Builder b = new AlertDialog.Builder(a).setTitle(title)
                .setItems(names.toArray(new String[0]), (d, i) -> {
                    if (!atRoot && i == 0) pickFolder(a, dir.getParentFile(), action);
                    else pickFolder(a, subs.get(atRoot ? i : i - 1), action);
                })
                .setNegativeButton("Cancelar", null)
                .setNeutralButton("Nuevo álbum", (d, w) -> ask(a, "Nuevo álbum", "", s -> {
                    File n = new File(dir, s);
                    if (n.isDirectory() || n.mkdirs()) pickFolder(a, n, action);
                    else toast(a, "No se pudo crear");
                }));
        if (!atRoot) b.setPositiveButton("Mover aquí", (d, w) -> action.run(dir));
        b.show();
    }
}
