package com.duck.gallery;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** Android side of the privacy lab: recoding, verification, history and rules. The engine itself has no Android classes. */
final class MetaLab {
    private MetaLab() { }

    static File outDir() { return new File(Util.ROOT, "Pictures/Copias limpias"); }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("settings", Context.MODE_PRIVATE); }
    static boolean rule(Context c, String k, boolean def) { return prefs(c).getBoolean("lab_" + k, def); }
    static void setRule(Context c, String k, boolean v) { prefs(c).edit().putBoolean("lab_" + k, v).apply(); }
    static int lastProfile(Context c) { return prefs(c).getInt("lab_profile", 0); }
    static int lastFlags(Context c) { return prefs(c).getInt("lab_flags", MetaClean.BASIC.flags); }
    static void remember(Context c, int profile, int flags) {
        if (rule(c, "remember", true)) prefs(c).edit().putInt("lab_profile", profile).putInt("lab_flags", flags).apply();
    }

    static MetaClean.Profile profile(int i, int flags) {
        switch (i) {
            case 1: return MetaClean.DEEP;
            case 2: return MetaClean.EXTREME;
            case 3: return MetaClean.custom(flags);
            default: return MetaClean.BASIC;
        }
    }

    private static boolean ready;

    static void init() {
        if (ready) return;
        ready = true;
        MetaClean.reencoder = (in, dir, alpha) -> {
            dir.mkdirs();
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(in.getPath(), o);
            int s = 1;
            while ((long) (o.outWidth / s) * (o.outHeight / s) > 36_000_000L) s *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = s;
            Bitmap b = BitmapFactory.decodeFile(in.getPath(), o);
            if (b == null) throw new IOException("No se pudo leer la imagen");
            int rot = 0;
            try {
                int ori = new ExifInterface(in.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
                rot = ori == 6 ? 90 : ori == 3 ? 180 : ori == 8 ? 270 : 0;
            } catch (IOException | RuntimeException ignored) { }
            if (rot != 0) {
                Matrix m = new Matrix();
                m.postRotate(rot);
                Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
                if (r != b) b.recycle();
                b = r;
            }
            boolean png = alpha && b.hasAlpha();
            String name = in.getName();
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name;
            File out = Util.unique(dir, base + (png ? ".png" : ".jpg"));
            try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out))) {
                b.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, png ? 100 : 95, os);
            } finally { b.recycle(); }
            return out;
        };
        MetaClean.checker = (out, video, before) -> {
            try {
                if (video) {
                    MediaMetadataRetriever r = new MediaMetadataRetriever();
                    try {
                        r.setDataSource(out.getPath());
                        String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                        if (d == null || Long.parseLong(d) <= 0) return "El video limpio no tiene duración válida";
                        if (r.getFrameAtTime(0) == null) return "No se pudo leer el primer fotograma del video limpio";
                    } finally { try { r.release(); } catch (Exception ignored) { } }
                    return null;
                }
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(out.getPath(), o);
                if (o.outWidth <= 0) return "La imagen limpia no se puede leer";
                boolean same = o.outWidth == before.width && o.outHeight == before.height
                        || o.outWidth == before.height && o.outHeight == before.width;
                if (before.width > 0 && !same && !before.format.startsWith("HEI") && !before.format.startsWith("AVIF"))
                    return "El tamaño de la imagen cambió";
                o = new BitmapFactory.Options();
                o.inSampleSize = 8;
                Bitmap b = BitmapFactory.decodeFile(out.getPath(), o);
                if (b == null) return "La imagen limpia no se pudo decodificar";
                b.recycle();
                return null;
            } catch (RuntimeException e) { return "Error al verificar: " + e.getMessage(); }
        };
    }

    // ---------- history ----------
    private static File hist() { File d = new File(Store.HOME, "metalab"); d.mkdirs(); return new File(d, "history.tsv"); }

    static synchronized void log(String op, File f, String format, int removed, String verify, String error) {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(hist(), true), "UTF-8")) {
            w.write(System.currentTimeMillis() + "\t" + op + "\t" + clean(f.getName()) + "\t" + clean(format) + "\t" + removed + "\t" + clean(verify) + "\t" + clean(error) + "\n");
        } catch (IOException ignored) { }
    }

    private static String clean(String s) { return s == null ? "" : s.replace('\t', ' ').replace('\n', ' '); }

    static final class Entry { long time; String op, name, format, verify, error; int removed; }

    static synchronized List<Entry> history() {
        List<Entry> l = new ArrayList<>();
        File h = hist();
        if (!h.exists()) return l;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(h), "UTF-8"))) {
            for (String s; (s = r.readLine()) != null; ) {
                String[] p = s.split("\t", -1);
                if (p.length < 7) continue;
                Entry e = new Entry();
                try { e.time = Long.parseLong(p[0]); e.removed = Integer.parseInt(p[4]); } catch (NumberFormatException x) { continue; }
                e.op = p[1]; e.name = p[2]; e.format = p[3]; e.verify = p[5]; e.error = p[6];
                l.add(e);
            }
        } catch (IOException ignored) { }
        Collections.reverse(l);
        return l;
    }

    static synchronized void clearHistory() { hist().delete(); }

    static String when(long t) { return new SimpleDateFormat("d MMM yyyy HH:mm", new Locale("es")).format(new Date(t)); }

    // ---------- helpers ----------
    /** Photos and videos under ROOT, skipping hidden folders and the clean copies. */
    static void walk(File dir, List<File> out, int depth) {
        File[] fs = dir.listFiles();
        if (fs == null || depth > 8) return;
        for (File f : fs) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) { if (!n.equals("Copias limpias") && !n.equals("Android")) walk(f, out, depth + 1); }
            else if (Util.isMedia(f)) out.add(f);
        }
    }

    static boolean hasGps(File f) {
        try { return MetaScan.scan(f).hasGps(); } catch (IOException | RuntimeException e) { return false; }
    }

    /** Clean copy for sharing following the rules: only place and serial numbers when "solo GPS" is on. */
    static File cleanForShare(Context c, File in, File dir) throws IOException {
        init();
        if (rule(c, "gpsonly", false) && !Util.isVideo(in)) {
            String k = MetaScan.kind(in);
            if (k.equals("jpeg") || k.equals("png") || k.equals("webp")) {
                MetaClean.Outcome o = MetaClean.clean(in, dir, MetaClean.custom(MetaClean.LOC | MetaClean.SERIAL));
                log("Compartir", in, o.before.format, o.removed.size(), o.verifyMessage, "");
                return o.out;
            }
        }
        File out = Metadata.strip(in, dir);
        log("Compartir", in, "", 0, "Copia creada", "");
        return out;
    }

    /** Every file (not just media) of the folder, for the trace detector. */
    static void walkAll(File dir, List<File> out, int depth) {
        File[] fs = dir.listFiles();
        if (fs == null || depth > 6) return;
        for (File f : fs) {
            if (f.isDirectory()) walkAll(f, out, depth + 1);
            else if (Util.isMedia(f)) out.add(f);
        }
    }
}
