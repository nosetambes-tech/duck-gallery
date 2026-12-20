package com.duck.gallery;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.*;

/** The reading library: books, covers, collections, annotations, reading time. Stored in Store.HOME/reading. */
final class ReadLib {
    private ReadLib() { }

    static final class Rec {
        String id, path, title, author = "", format;
        long added, opened, size;
        float progress;
        int chapter, page;
        float within;
        boolean fav, finished, missing;
        long readSeconds;
        final Set<String> cols = new LinkedHashSet<>();
    }

    static final String[] CATEGORIES = {"Libros (EPUB)", "PDF", "Cómics", "Documentos", "Texto y web"};

    static String category(String format) {
        switch (format) {
            case "EPUB": return CATEGORIES[0];
            case "PDF": return CATEGORIES[1];
            case "CBZ": case "CBR": return CATEGORIES[2];
            case "DOCX": case "RTF": return CATEGORIES[3];
            default: return CATEGORIES[4];
        }
    }

    static File home() { File d = new File(Store.HOME, "reading"); d.mkdirs(); return d; }
    static File libraryFolder() { File d = new File(Util.ROOT, "Documents/Libros Archivitos"); d.mkdirs(); return d; }
    static File covers() { File d = new File(home(), "covers"); d.mkdirs(); return d; }
    static File cover(Rec r) { return new File(covers(), r.id + ".jpg"); }

    static String idOf(File f) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(f.getAbsolutePath().getBytes("UTF-8"));
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < 8; i++) s.append(String.format("%02x", d[i]));
            return s.toString();
        } catch (Exception e) { return Integer.toHexString(f.getAbsolutePath().hashCode()); }
    }

    // ---------- storage ----------
    private static List<Rec> cache;

    static synchronized List<Rec> all() {
        if (cache != null) return cache;
        cache = new ArrayList<>();
        File f = new File(home(), "library.json");
        if (f.exists()) {
            try {
                JSONArray a = new JSONArray(new String(BookEngine.readAll(new FileInputStream(f), 32 << 20), "UTF-8"));
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    Rec r = new Rec();
                    r.id = o.getString("id"); r.path = o.getString("path"); r.title = o.optString("title"); r.author = o.optString("author");
                    r.format = o.optString("format"); r.added = o.optLong("added"); r.opened = o.optLong("opened"); r.size = o.optLong("size");
                    r.progress = (float) o.optDouble("progress", 0); r.chapter = o.optInt("chapter"); r.page = o.optInt("page");
                    r.within = (float) o.optDouble("within", 0); r.fav = o.optBoolean("fav"); r.finished = o.optBoolean("finished");
                    r.readSeconds = o.optLong("secs");
                    JSONArray c = o.optJSONArray("cols");
                    if (c != null) for (int k = 0; k < c.length(); k++) r.cols.add(c.getString(k));
                    cache.add(r);
                }
            } catch (IOException | JSONException ignored) { }
        }
        return cache;
    }

    static synchronized void save() {
        try {
            JSONArray a = new JSONArray();
            for (Rec r : all()) {
                JSONObject o = new JSONObject();
                o.put("id", r.id).put("path", r.path).put("title", r.title).put("author", r.author).put("format", r.format)
                        .put("added", r.added).put("opened", r.opened).put("size", r.size).put("progress", r.progress)
                        .put("chapter", r.chapter).put("page", r.page).put("within", r.within).put("fav", r.fav)
                        .put("finished", r.finished).put("secs", r.readSeconds).put("cols", new JSONArray(r.cols));
                a.put(o);
            }
            File t = new File(home(), "library.json.tmp");
            try (Writer w = new OutputStreamWriter(new FileOutputStream(t), "UTF-8")) { w.write(a.toString()); }
            t.renameTo(new File(home(), "library.json"));
        } catch (IOException | JSONException ignored) { }
    }

    static synchronized Rec byId(String id) { for (Rec r : all()) if (r.id.equals(id)) return r; return null; }
    static Rec byPath(File f) { return byId(idOf(f)); }

    static synchronized void remove(Rec r) {
        all().remove(r);
        cover(r).delete();
        new File(home(), "notes/" + r.id + ".json").delete();
        save();
    }

    // ---------- adding books ----------
    /** Reads title, author and cover and adds the book (call from a background thread). Returns null if it cannot be opened. */
    static synchronized Rec add(Context c, File f) {
        Rec old = byPath(f);
        if (old != null) return old;
        Rec r = new Rec();
        r.id = idOf(f); r.path = f.getAbsolutePath(); r.size = f.length(); r.added = System.currentTimeMillis();
        String k = BookEngine.kind(f);
        if (k == null) return null;
        r.format = k.toUpperCase(Locale.ROOT);
        r.title = BookEngine.stripExt(f.getName());
        try {
            byte[] cov = null;
            if (k.equals("pdf")) {
                pdfInfo(f, r);
                renderPdfCover(f, r);
            } else if (k.equals("cbz") || k.equals("cbr")) {
                File cacheDir = new File(c.getCacheDir(), "read/" + r.id);
                Comics cm = Comics.open(f, cacheDir, null);
                try {
                    if (!cm.title.isEmpty()) r.title = cm.title;
                    r.author = cm.author;
                    cov = BookEngine.readAll(cm.page(0), 40 << 20);
                } finally { cm.close(); }
            } else {
                Book b = BookEngine.open(f, new File(c.getCacheDir(), "read/" + r.id), true);
                try { r.title = b.title.isEmpty() ? r.title : b.title; r.author = b.author; cov = b.cover; } finally { b.close(); }
            }
            if (cov != null) saveCover(r, cov);
        } catch (IOException | RuntimeException e) { return null; }
        all().add(r);
        save();
        return r;
    }

    private static void saveCover(Rec r, byte[] data) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            int s = 1;
            while (o.outWidth / (s * 2) >= 420) s *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = s;
            Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (b == null) return;
            try (OutputStream os = new FileOutputStream(cover(r))) { b.compress(Bitmap.CompressFormat.JPEG, 85, os); }
            b.recycle();
        } catch (IOException | RuntimeException ignored) { }
    }

    private static void renderPdfCover(File f, Rec r) {
        try (ParcelFileDescriptor pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
             PdfRenderer pr = new PdfRenderer(pfd)) {
            if (pr.getPageCount() == 0) return;
            PdfRenderer.Page p = pr.openPage(0);
            int w = 360, h = Math.max(1, (int) (360f * p.getHeight() / Math.max(1, p.getWidth())));
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            b.eraseColor(0xFFFFFFFF);
            p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            p.close();
            try (OutputStream os = new FileOutputStream(cover(r))) { b.compress(Bitmap.CompressFormat.JPEG, 85, os); }
            b.recycle();
        } catch (IOException | RuntimeException ignored) { }
    }

    private static void pdfInfo(File f, Rec r) {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long len = raf.length();
            byte[] head = new byte[(int) Math.min(len, 262144)];
            raf.readFully(head);
            String s = new String(head, "ISO-8859-1");
            if (len > head.length) {
                byte[] tail = new byte[(int) Math.min(len - head.length, 262144)];
                raf.seek(len - tail.length);
                raf.readFully(tail);
                s += new String(tail, "ISO-8859-1");
            }
            Matcher t = Pattern.compile("/Title\\s*\\(([^)]{1,200})\\)").matcher(s);
            if (t.find()) { String v = t.group(1).trim(); if (!v.isEmpty() && v.indexOf('\\') < 0 && v.chars().allMatch(ch -> ch >= 32 && ch < 127 || ch >= 160)) r.title = new String(v.getBytes("ISO-8859-1"), "UTF-8").contains("\uFFFD") ? v : v; }
            Matcher a = Pattern.compile("/Author\\s*\\(([^)]{1,120})\\)").matcher(s);
            if (a.find()) { String v = a.group(1).trim(); if (!v.isEmpty() && v.indexOf('\\') < 0 && v.chars().allMatch(ch -> ch >= 32 && ch < 127 || ch >= 160)) r.author = v; }
        } catch (IOException | RuntimeException ignored) { }
    }

    /** Files of supported types in the phone that are not in the library yet. */
    static List<File> find(Set<String> kinds, Archives.Progress p) {
        List<File> out = new ArrayList<>();
        Set<String> known = new HashSet<>();
        for (Rec r : all()) known.add(r.path);
        walk(Util.ROOT, kinds, known, out, 0, p);
        return out;
    }

    private static void walk(File d, Set<String> kinds, Set<String> known, List<File> out, int depth, Archives.Progress p) {
        File[] fs = d.listFiles();
        if (fs == null || depth > 9) return;
        if (p != null) p.step(out.size(), 0, d.getName());
        for (File f : fs) {
            if (p != null && p.cancelled()) return;
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) {
                if (depth == 0 && n.equals("Android")) continue;
                walk(f, kinds, known, out, depth + 1, p);
            } else {
                String k = BookEngine.kind(f);
                if (k != null && kinds.contains(k) && f.length() > 0 && !known.contains(f.getAbsolutePath())) out.add(f);
            }
        }
    }

    // ---------- opening ----------
    static void open(Activity a, Rec r) {
        File f = new File(r.path);
        if (!f.isFile()) { r.missing = true; Util.toast(a, "No se encuentra el archivo. Quita el libro de la biblioteca o restáuralo."); return; }
        String k = r.format.toLowerCase(Locale.ROOT);
        Class<?> c = k.equals("pdf") || k.equals("cbz") || k.equals("cbr") ? PageReaderActivity.class : ReaderActivity.class;
        r.opened = System.currentTimeMillis();
        save();
        a.startActivity(new Intent(a, c).putExtra("id", r.id));
    }

    /** Opens a file from anywhere (viewer, file manager, another app). Files in the cache are first copied into the library folder. */
    static void openFile(Activity a, File f) { openFile(a, f, null); }

    static void openFile(Activity a, File f, Runnable then) {
        Util.toast(a, "Abriendo en Lectura…");
        new Thread(() -> {
            File use = f;
            try {
                if (f.getPath().startsWith(a.getCacheDir().getPath())) {
                    File dst = Util.unique(libraryFolder(), f.getName());
                    try (InputStream in = new FileInputStream(f); OutputStream os = new FileOutputStream(dst)) {
                        byte[] b = new byte[1 << 16];
                        for (int n; (n = in.read(b)) > 0; ) os.write(b, 0, n);
                    }
                    use = dst;
                }
            } catch (IOException e) { a.runOnUiThread(() -> { Util.toast(a, "No se pudo copiar el archivo"); if (then != null) then.run(); }); return; }
            Rec r = add(a, use);
            a.runOnUiThread(() -> { if (r == null) Util.toast(a, "No se pudo abrir este archivo"); else open(a, r); if (then != null) then.run(); });
        }).start();
    }

    static boolean isBookName(String n) { return n.toLowerCase(Locale.ROOT).matches(".*\\.(epub|docx|rtf|cbz|cbr)"); }

    // ---------- collections ----------
    static List<String> collections(Context c) {
        List<String> l = new ArrayList<>();
        for (String s : c.getSharedPreferences("reader", 0).getString("collections", "").split("\n")) if (!s.isEmpty()) l.add(s);
        return l;
    }
    static void setCollections(Context c, List<String> l) { c.getSharedPreferences("reader", 0).edit().putString("collections", String.join("\n", l)).apply(); }

    // ---------- annotations ----------
    static final class Marks { JSONArray bookmarks = new JSONArray(), highlights = new JSONArray(), notes = new JSONArray(); }

    static synchronized Marks marks(String id) {
        Marks m = new Marks();
        File f = new File(home(), "notes/" + id + ".json");
        if (!f.exists()) return m;
        try {
            JSONObject o = new JSONObject(new String(BookEngine.readAll(new FileInputStream(f), 16 << 20), "UTF-8"));
            if (o.has("bookmarks")) m.bookmarks = o.getJSONArray("bookmarks");
            if (o.has("highlights")) m.highlights = o.getJSONArray("highlights");
            if (o.has("notes")) m.notes = o.getJSONArray("notes");
        } catch (IOException | JSONException ignored) { }
        return m;
    }

    static synchronized void saveMarks(String id, Marks m) {
        try {
            File d = new File(home(), "notes");
            d.mkdirs();
            JSONObject o = new JSONObject().put("bookmarks", m.bookmarks).put("highlights", m.highlights).put("notes", m.notes);
            File t = new File(d, id + ".tmp");
            try (Writer w = new OutputStreamWriter(new FileOutputStream(t), "UTF-8")) { w.write(o.toString()); }
            t.renameTo(new File(d, id + ".json"));
        } catch (IOException | JSONException ignored) { }
    }

    static void removeAt(JSONArray a, String id) {
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))) { a.remove(i); return; }
        }
    }

    static String sizeText(long n) { return n >= 1 << 20 ? String.format(Locale.US, "%.1f MB", n / 1048576.0) : Math.max(1, n / 1024) + " KB"; }

    static String newId() { return Long.toString(System.nanoTime(), 36); }

    // ---------- reading time ----------
    private static File sessions() { return new File(home(), "sessions.tsv"); }
    private static final SimpleDateFormat DAY = new SimpleDateFormat("yyyyMMdd", Locale.US);

    static String today() { synchronized (DAY) { return DAY.format(new Date()); } }

    static synchronized void addTime(Rec r, int seconds) {
        if (seconds <= 0) return;
        try (Writer w = new OutputStreamWriter(new FileOutputStream(sessions(), true), "UTF-8")) { w.write(today() + "\t" + seconds + "\t" + r.id + "\n"); } catch (IOException ignored) { }
        r.readSeconds += seconds;
    }

    /** day (yyyyMMdd) -> seconds read that day. */
    static synchronized TreeMap<String, Integer> days() {
        TreeMap<String, Integer> m = new TreeMap<>();
        File f = sessions();
        if (!f.exists()) return m;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
            for (String s; (s = br.readLine()) != null; ) {
                String[] p = s.split("\t");
                if (p.length < 2) continue;
                try { m.merge(p[0], Integer.parseInt(p[1]), Integer::sum); } catch (NumberFormatException ignored) { }
            }
        } catch (IOException ignored) { }
        return m;
    }

    static synchronized void clearStats() { sessions().delete(); }

    static int goalMinutes(Context c) { return c.getSharedPreferences("reader", 0).getInt("goal", 20); }
    static void setGoal(Context c, int m) { c.getSharedPreferences("reader", 0).edit().putInt("goal", m).apply(); }

    /** Counts reading time while a reader is open and being used (stops counting after 5 minutes without touches). */
    static final class Session {
        private final Rec rec;
        private long started, lastTouch;
        private boolean keepCounting;
        Session(Rec r) { rec = r; }
        void resume() { started = lastTouch = System.currentTimeMillis(); }
        void touch() { lastTouch = System.currentTimeMillis(); }
        void keepAlive(boolean on) { keepCounting = on; }
        /** Writes the time since the last call; returns today's total seconds. */
        int flush(Context c) {
            if (started == 0) return 0;
            long now = System.currentTimeMillis();
            long end = keepCounting ? now : Math.min(now, lastTouch + 5 * 60 * 1000);
            int secs = (int) Math.max(0, (end - started) / 1000);
            started = now;
            if (secs > 0) addTime(rec, secs);
            return secs;
        }
        void pause(Context c) { flush(c); started = 0; save(); }
    }
}
