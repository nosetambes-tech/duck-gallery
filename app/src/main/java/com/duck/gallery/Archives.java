package com.duck.gallery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.exception.ZipException;
import net.lingala.zip4j.io.inputstream.ZipInputStream;
import net.lingala.zip4j.io.outputstream.ZipOutputStream;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.CompressionLevel;
import net.lingala.zip4j.model.enums.CompressionMethod;
import net.lingala.zip4j.model.enums.EncryptionMethod;

import org.apache.commons.compress.PasswordRequiredException;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.sevenz.SevenZMethod;
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipParameters;
import org.tukaani.xz.LZMA2Options;
import org.tukaani.xz.XZInputStream;
import org.tukaani.xz.XZOutputStream;

import com.github.junrar.Archive;
import com.github.junrar.exception.RarException;
import com.github.junrar.exception.UnsupportedRarV5Exception;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.GZIPInputStream;

/**
 * Engine for compressed files, independent from the screens: lists, extracts, tests and creates
 * ZIP, RAR (extract only), 7Z, TAR, TAR.GZ and TAR.XZ, and joins split volumes (.001, .002...).
 * Everything here is blocking: callers run it on a background thread through {@link Work}.
 */
final class Archives {
    private Archives() { }

    static final String ZIP = "zip", RAR = "rar", SEVEN = "7z", TAR = "tar", TGZ = "tgz", TXZ = "txz", SPLIT = "split";

    /** One entry of an archive. {@code path} uses "/" and has no leading or trailing slash. */
    static final class Item {
        String path;
        boolean dir;
        long size, time;
        String name() { return path.substring(path.lastIndexOf('/') + 1); }
        String parent() { int i = path.lastIndexOf('/'); return i < 0 ? "" : path.substring(0, i); }
    }

    /** An error whose message is already written for the user. */
    static class Failure extends IOException {
        Failure(String m) { super(m); }
        Failure(String m, Throwable cause) { super(m, cause); }
    }

    static final class Cancelled extends Failure {
        Cancelled() { super("Cancelado"); }
    }

    /** The archive needs a password ({@code wrong} = the one given did not work). */
    static final class Password extends Failure {
        final boolean wrong;
        Password(boolean wrong) {
            super(wrong ? "Contraseña incorrecta" : "El archivo tiene contraseña");
            this.wrong = wrong;
        }
    }

    interface Progress {
        void step(long done, long total, String name);
        boolean cancelled();
    }

    static final Progress QUIET = new Progress() {
        public void step(long done, long total, String name) { }
        public boolean cancelled() { return false; }
    };

    // ---- Formats ----

    /** The format a file name says it has, or null when it is not a compressed file we handle. */
    static String kind(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".zip")) return ZIP;
        if (n.endsWith(".rar")) return RAR;
        if (n.endsWith(".7z")) return SEVEN;
        if (n.endsWith(".tar.gz") || n.endsWith(".tgz")) return TGZ;
        if (n.endsWith(".tar.xz") || n.endsWith(".txz")) return TXZ;
        if (n.endsWith(".tar")) return TAR;
        if (n.matches(".*\\.[0-9]{3}")) return SPLIT;
        return null;
    }

    static String kind(File f) { return f.isFile() ? kind(f.getName()) : null; }

    static boolean isArchive(File f) { return kind(f) != null; }

    /** "photos.tar.gz" -> "photos". */
    static String baseName(String name) {
        String n = name;
        String low = n.toLowerCase(Locale.ROOT);
        for (String e : new String[]{".tar.gz", ".tar.xz", ".tgz", ".txz", ".zip", ".rar", ".7z", ".tar"})
            if (low.endsWith(e)) return n.substring(0, n.length() - e.length());
        if (low.matches(".*\\.[0-9]{3}")) return baseName(n.substring(0, n.length() - 4));
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    static String label(String kind) {
        if (kind == null) return "";
        switch (kind) {
            case ZIP: return "ZIP";
            case RAR: return "RAR";
            case SEVEN: return "7Z";
            case TAR: return "TAR";
            case TGZ: return "TAR.GZ";
            case TXZ: return "TAR.XZ";
            default: return "ZIP.001";
        }
    }

    static int color(String kind) {
        if (kind == null) return 0xFF8E8E93;
        switch (kind) {
            case ZIP: return 0xFFF0A93B;
            case RAR: return 0xFF8E44C8;
            case SEVEN: return 0xFF1F9E8F;
            case TAR: return 0xFF2F7DE1;
            case TGZ: return 0xFFE0434B;
            case TXZ: return 0xFF7CB342;
            default: return 0xFF6D5BD0;
        }
    }

    /** Rounded colored square with the format written on it (ZIP, RAR, 7Z, TAR...). */
    static Drawable badge(Context c, String name) {
        String k = kind(name);
        if (k == null) return null;
        final String text = k.equals(TGZ) ? "TGZ" : k.equals(TXZ) ? "TXZ" : k.equals(SPLIT) ? "001" : label(k);
        final int color = color(k);
        final float dp = c.getResources().getDisplayMetrics().density;
        return new Drawable() {
            final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
            { fill.setColor(color); ink.setColor(0xFFFFFFFF); ink.setTypeface(Typeface.DEFAULT_BOLD); ink.setTextAlign(Paint.Align.CENTER); }
            @Override public void draw(Canvas cv) {
                RectF r = new RectF(getBounds());
                cv.drawRoundRect(r, 12 * dp, 12 * dp, fill);
                ink.setTextSize(r.width() * (text.length() > 3 ? 0.27f : 0.34f));
                cv.drawText(text, r.centerX(), r.centerY() - (ink.ascent() + ink.descent()) / 2, ink);
            }
            @Override public void setAlpha(int a) { }
            @Override public void setColorFilter(android.graphics.ColorFilter f) { }
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        };
    }

    // ---- Split volumes ----

    /**
     * Archives cut in pieces (name.zip.001, name.zip.002...) are joined into one file in the cache;
     * any other file is returned as it is.
     */
    static File resolve(Context c, File f, Progress p) throws IOException {
        if (!SPLIT.equals(kind(f.getName()))) return f;
        String n = f.getName();
        String stem = n.substring(0, n.length() - 4);
        if (!n.endsWith(".001")) throw new Failure("Abre la primera parte (.001) del archivo dividido");
        if (kind(stem) == null) stem += ".zip";
        List<File> parts = new ArrayList<>();
        long total = 0;
        for (int i = 1; ; i++) {
            File part = new File(f.getParentFile(), n.substring(0, n.length() - 3) + String.format(Locale.ROOT, "%03d", i));
            if (!part.isFile()) break;
            parts.add(part);
            total += part.length();
        }
        File dir = new File(c.getCacheDir(), "joined");
        dir.mkdirs();
        File joined = new File(dir, Integer.toHexString(f.getAbsolutePath().hashCode()) + "_" + stem);
        if (joined.isFile() && joined.length() == total) return joined;
        File tmp = new File(joined.getPath() + ".part");
        long done = 0;
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp), 1 << 16)) {
            byte[] buf = new byte[1 << 16];
            for (File part : parts) {
                try (InputStream in = new FileInputStream(part)) {
                    for (int n2; (n2 = in.read(buf)) > 0; ) {
                        if (p.cancelled()) throw new Cancelled();
                        out.write(buf, 0, n2);
                        done += n2;
                        p.step(done, total, part.getName());
                    }
                }
            }
        } catch (IOException e) {
            tmp.delete();
            if (e instanceof Failure) throw e;
            throw new Failure("No se pudieron unir las partes del archivo (¿falta alguna o no hay espacio?)", e);
        }
        if (!tmp.renameTo(joined)) { tmp.delete(); throw new Failure("No se pudieron unir las partes del archivo"); }
        return joined;
    }

    static void cleanCache(Context c) {
        File[] all = new File(c.getCacheDir(), "joined").listFiles();
        if (all == null) return;
        long old = System.currentTimeMillis() - 24L * 3600 * 1000;
        for (File f : all) if (f.lastModified() < old) f.delete();
    }

    // ---- Reading ----

    /** Decides what to do with each entry while an archive is walked. */
    interface Visitor {
        boolean want(Item it);
        /** Stream that receives the entry's bytes, or null to skip it. Closed by the engine. */
        OutputStream begin(Item it) throws IOException;
    }

    private static final class Meter {
        final Progress p;
        long done, total;
        String name = "";
        Meter(Progress p, long total) { this.p = p; this.total = total; }
        void add(int n) throws IOException {
            done += n;
            if (p.cancelled()) throw new Cancelled();
            p.step(done, total, name);
        }
    }

    private static final class Counting extends FilterInputStream {
        long count;
        Counting(InputStream in) { super(in); }
        @Override public int read() throws IOException { int b = super.read(); if (b >= 0) count++; return b; }
        @Override public int read(byte[] b, int o, int l) throws IOException { int n = super.read(b, o, l); if (n > 0) count += n; return n; }
        @Override public long skip(long n) throws IOException { long s = super.skip(n); if (s > 0) count += s; return s; }
    }

    /** Writes to the destination and tells apart "disk problem" from "damaged archive". */
    private static class Guard extends OutputStream {
        final OutputStream out;
        Guard(OutputStream out) { this.out = out; }
        @Override public void write(int b) throws IOException { try { out.write(b); } catch (IOException e) { throw fail(e); } }
        @Override public void write(byte[] b, int o, int l) throws IOException { try { out.write(b, o, l); } catch (IOException e) { throw fail(e); } }
        @Override public void flush() throws IOException { try { out.flush(); } catch (IOException e) { throw fail(e); } }
        @Override public void close() throws IOException { try { out.close(); } catch (IOException e) { throw fail(e); } }
        private static IOException fail(IOException e) {
            return e instanceof Failure ? e : new Failure("No se pudo escribir el archivo (¿almacenamiento lleno?)", e);
        }
    }

    static String clean(String raw) {
        String s = raw.replace('\\', '/');
        while (s.startsWith("./")) s = s.substring(2);
        while (s.startsWith("/")) s = s.substring(1);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static boolean unsafe(String path) {
        for (String part : path.split("/")) if (part.equals("..")) return true;
        return false;
    }

    private static Item item(String raw, boolean dir, long size, long time) {
        Item it = new Item();
        it.path = clean(raw);
        it.dir = dir;
        it.size = Math.max(size, 0);
        it.time = Math.max(time, 0);
        return it.path.isEmpty() || unsafe(it.path) ? null : it;
    }

    /** All entries, including the folders the archive only implies. */
    static List<Item> list(File f, char[] pw) throws IOException {
        List<Item> all = new ArrayList<>();
        walk(f, pw, new Visitor() {
            public boolean want(Item it) { return false; }
            public OutputStream begin(Item it) { return null; }
        }, QUIET, all);
        Set<String> seen = new HashSet<>();
        for (Item i : all) seen.add(i.path);
        List<Item> extra = new ArrayList<>();
        for (Item i : all) {
            String p = i.parent();
            while (!p.isEmpty() && seen.add(p)) {
                Item d = new Item();
                d.path = p;
                d.dir = true;
                extra.add(d);
                int s = p.lastIndexOf('/');
                p = s < 0 ? "" : p.substring(0, s);
            }
        }
        all.addAll(extra);
        return all;
    }

    /** Reads everything and throws if the archive is damaged (or the password is wrong). */
    static int test(File f, char[] pw, Progress p) throws IOException {
        final int[] count = {0};
        walk(f, pw, new Visitor() {
            public boolean want(Item it) { return true; }
            public OutputStream begin(Item it) {
                if (!it.dir) count[0]++;
                return new OutputStream() {
                    public void write(int b) { }
                    public void write(byte[] b, int o, int l) { }
                };
            }
        }, p, null);
        return count[0];
    }

    private static void walk(File f, char[] pw, Visitor v, Progress p, List<Item> all) throws IOException {
        String kind = kind(f.getName());
        if (kind == null || SPLIT.equals(kind)) throw new Failure("Formato no compatible");
        if (!f.isFile() || !f.canRead()) throw new Failure("No se puede leer el archivo");
        try {
            switch (kind) {
                case ZIP: walkZip(f, pw, v, p, all); break;
                case SEVEN: walkSeven(f, pw, v, p, all); break;
                case RAR: walkRar(f, pw, v, p, all); break;
                default: walkTar(f, kind, v, p, all); break;
            }
        } catch (Failure e) {
            throw e;
        } catch (OutOfMemoryError e) {
            throw new Failure("No hay memoria suficiente para abrir este archivo");
        } catch (IOException | RuntimeException e) {
            if (p.cancelled()) throw new Cancelled();
            throw new Failure("El archivo está dañado o incompleto", e);
        }
    }

    private static void pump(InputStream in, OutputStream out, Meter m) throws IOException {
        byte[] buf = new byte[1 << 16];
        for (int n; (n = in.read(buf)) > 0; ) {
            out.write(buf, 0, n);
            m.add(n);
        }
    }

    private static void walkZip(File f, char[] pw, Visitor v, Progress p, List<Item> all) throws IOException {
        ZipFile z = new ZipFile(f, pw);
        List<net.lingala.zip4j.model.FileHeader> headers = z.getFileHeaders();
        if (headers == null) throw new Failure("El archivo está dañado o incompleto");
        List<Item> its = new ArrayList<>();
        List<net.lingala.zip4j.model.FileHeader> hs = new ArrayList<>();
        long total = 0;
        for (net.lingala.zip4j.model.FileHeader h : headers) {
            Item it = item(h.getFileName(), h.isDirectory(), h.getUncompressedSize(), h.getLastModifiedTimeEpoch());
            if (it == null) continue;
            if (all != null) all.add(it);
            its.add(it);
            hs.add(h);
            if (!it.dir && v.want(it)) total += it.size;
        }
        Meter m = new Meter(p, total);
        for (int i = 0; i < its.size(); i++) {
            Item it = its.get(i);
            if (!v.want(it)) continue;
            OutputStream os = v.begin(it);
            if (os == null) continue;
            if (it.dir) { os.close(); continue; }
            net.lingala.zip4j.model.FileHeader h = hs.get(i);
            if (h.isEncrypted() && (pw == null || pw.length == 0)) { os.close(); throw new Password(false); }
            m.name = it.name();
            try (ZipInputStream in = z.getInputStream(h); OutputStream out = new Guard(os)) {
                pump(in, out, m);
            } catch (ZipException e) {
                if (e.getType() == ZipException.Type.WRONG_PASSWORD) throw new Password(true);
                if (pw != null && e.getType() == ZipException.Type.CHECKSUM_MISMATCH) throw new Password(true);
                throw e;
            }
        }
    }

    private static void walkSeven(File f, char[] pw, Visitor v, Progress p, List<Item> all) throws IOException {
        boolean pass = pw != null && pw.length > 0;
        try (SevenZFile s = pass ? new SevenZFile(f, pw) : new SevenZFile(f)) {
            List<SevenZArchiveEntry> entries = new ArrayList<>();
            for (SevenZArchiveEntry e : s.getEntries()) entries.add(e);
            long total = 0;
            for (SevenZArchiveEntry e : entries) {
                Item it = item(e.getName(), e.isDirectory(), e.getSize(), e.getHasLastModifiedDate() ? e.getLastModifiedDate().getTime() : 0);
                if (it == null) continue;
                if (all != null) all.add(it);
                if (!it.dir && !e.isAntiItem() && v.want(it)) total += it.size;
            }
            Meter m = new Meter(p, total);
            SevenZArchiveEntry e;
            byte[] buf = new byte[1 << 16];
            while ((e = s.getNextEntry()) != null) {
                Item it = item(e.getName(), e.isDirectory(), e.getSize(), e.getHasLastModifiedDate() ? e.getLastModifiedDate().getTime() : 0);
                if (it == null || e.isAntiItem() || !v.want(it)) continue;
                OutputStream os = v.begin(it);
                if (os == null) continue;
                if (it.dir) { os.close(); continue; }
                m.name = it.name();
                try (OutputStream out = new Guard(os)) {
                    for (int n; (n = s.read(buf)) > 0; ) {
                        out.write(buf, 0, n);
                        m.add(n);
                    }
                }
            }
        } catch (PasswordRequiredException e) {
            throw new Password(false);
        } catch (Failure e) {
            throw e;
        } catch (IOException e) {
            if (pass && !p.cancelled()) throw new Password(true);
            throw e;
        }
    }

    private static void walkRar(File f, char[] pw, Visitor v, Progress p, List<Item> all) throws IOException {
        boolean pass = pw != null && pw.length > 0;
        Archive a;
        try {
            a = new Archive(f, pass ? new String(pw) : null);
        } catch (UnsupportedRarV5Exception e) {
            throw new Failure("Este RAR es de la versión 5, que aún no se puede abrir aquí. Usa ZIP o 7Z.");
        } catch (RarException e) {
            String msg = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
            if (msg.contains("password") || msg.contains("encrypt")) throw new Password(pass);
            throw new Failure("El archivo RAR está dañado o no es compatible", e);
        }
        try {
            List<com.github.junrar.rarfile.FileHeader> hs = new ArrayList<>();
            List<Item> its = new ArrayList<>();
            long total = 0;
            for (com.github.junrar.rarfile.FileHeader h : a.getFileHeaders()) {
                Date d = h.getMTime();
                Item it = item(h.getFileName(), h.isDirectory(), h.getFullUnpackSize(), d == null ? 0 : d.getTime());
                if (it == null) continue;
                if (all != null) all.add(it);
                hs.add(h);
                its.add(it);
                if (!it.dir && v.want(it)) total += it.size;
            }
            Meter m = new Meter(p, total);
            for (int i = 0; i < its.size(); i++) {
                Item it = its.get(i);
                if (!v.want(it)) continue;
                OutputStream os = v.begin(it);
                if (os == null) continue;
                if (it.dir) { os.close(); continue; }
                com.github.junrar.rarfile.FileHeader h = hs.get(i);
                if (h.isEncrypted() && !pass) { os.close(); throw new Password(false); }
                m.name = it.name();
                OutputStream sink = new Guard(os) {
                    @Override public void write(int b) throws IOException { super.write(b); m.add(1); }
                    @Override public void write(byte[] b, int o, int l) throws IOException { super.write(b, o, l); m.add(l); }
                };
                try {
                    a.extractFile(h, sink);
                    sink.close();
                } catch (RarException e) {
                    try { sink.close(); } catch (IOException ignored) { }
                    if (p.cancelled()) throw new Cancelled();
                    String msg = e.getClass().getSimpleName().toLowerCase(Locale.ROOT);
                    if (pass && (msg.contains("crc") || msg.contains("decipher"))) throw new Password(true);
                    throw new Failure("El archivo RAR está dañado o incompleto", e);
                }
            }
        } finally {
            try { a.close(); } catch (Exception ignored) { }
        }
    }

    private static void walkTar(File f, String kind, Visitor v, Progress p, List<Item> all) throws IOException {
        Counting raw = new Counting(new BufferedInputStream(new FileInputStream(f), 1 << 16));
        try (InputStream dec = kind.equals(TGZ) ? new GZIPInputStream(raw, 1 << 16)
                : kind.equals(TXZ) ? new XZInputStream(raw) : raw;
             TarArchiveInputStream t = new TarArchiveInputStream(dec)) {
            long length = Math.max(f.length(), 1);
            Meter m = new Meter(p, length);
            byte[] buf = new byte[1 << 16];
            TarArchiveEntry e;
            while ((e = t.getNextTarEntry()) != null) {
                if (e.isSymbolicLink() || e.isLink() || (!e.isDirectory() && !e.isFile())) continue;
                Item it = item(e.getName(), e.isDirectory(), e.getSize(), e.getModTime() == null ? 0 : e.getModTime().getTime());
                if (it == null) continue;
                if (all != null) all.add(it);
                m.done = raw.count;
                if (p.cancelled()) throw new Cancelled();
                p.step(m.done, length, it.name());
                if (!v.want(it)) continue;
                OutputStream os = v.begin(it);
                if (os == null) continue;
                if (it.dir) { os.close(); continue; }
                try (OutputStream out = new Guard(os)) {
                    for (int n; (n = t.read(buf)) > 0; ) {
                        out.write(buf, 0, n);
                        m.done = raw.count;
                        if (p.cancelled()) throw new Cancelled();
                        p.step(m.done, length, it.name());
                    }
                }
            }
        }
    }

    // ---- Extracting ----

    /**
     * Extracts into {@code dest}. {@code sel} = paths inside the archive to extract (folders bring their
     * contents; null = everything). Names already taken are never overwritten: the new one gets (1), (2)...
     * On error or cancel, everything created is removed. Returns the files written.
     */
    static List<File> extract(File arc, char[] pw, Collection<String> sel, File dest, boolean ownFolder, Progress p) throws IOException {
        final List<File> tops = new ArrayList<>();
        final List<File> written = new ArrayList<>();
        File root = dest;
        if (ownFolder) {
            root = Util.unique(dest, baseName(arc.getName()).replace('/', '_'));
            tops.add(root);
        }
        if (!root.isDirectory() && !root.mkdirs()) throw new Failure("No se pudo crear la carpeta de destino");
        if (!root.canWrite()) throw new Failure("No hay permiso para escribir en esa carpeta");
        final File base = root;
        final String canon = base.getCanonicalPath() + "/";
        final Map<String, String> topNames = new HashMap<>();
        final List<String> roots = sel == null ? null : new ArrayList<>(sel);
        final Visitor v = new Visitor() {
            String rel(Item it) {
                if (roots == null) return it.path;
                for (String s : roots) {
                    if (it.path.equals(s) || it.path.startsWith(s + "/")) return it.path.substring(s.lastIndexOf('/') + 1 == 0 ? 0 : s.lastIndexOf('/') + 1);
                }
                return null;
            }
            public boolean want(Item it) { return rel(it) != null; }
            public OutputStream begin(Item it) throws IOException {
                String r = rel(it);
                int slash = r.indexOf('/');
                String top = slash < 0 ? r : r.substring(0, slash);
                String mapped = topNames.get(top);
                if (mapped == null) {
                    File free = ownFolder ? new File(base, top) : Util.unique(base, top);
                    mapped = free.getName();
                    topNames.put(top, mapped);
                    if (!ownFolder) tops.add(free);
                }
                File target = new File(base, mapped + (slash < 0 ? "" : r.substring(slash)));
                if (!target.getCanonicalPath().startsWith(canon)) return null; // path trying to escape the folder
                if (it.dir) {
                    if (!target.isDirectory() && !target.mkdirs()) throw new Failure("No se pudo crear la carpeta «" + target.getName() + "»");
                    if (it.time > 0) target.setLastModified(it.time);
                    return null;
                }
                File parent = target.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs()) throw new Failure("No se pudo crear la carpeta «" + parent.getName() + "»");
                if (target.exists() && ownFolder) target = Util.unique(parent, target.getName());
                final File file = target;
                written.add(file);
                final long time = it.time;
                return new FilterOutputStream(new FileOutputStream(file)) {
                    @Override public void write(byte[] b, int o, int l) throws IOException { out.write(b, o, l); }
                    @Override public void close() throws IOException {
                        super.close();
                        if (time > 0) file.setLastModified(time);
                    }
                };
            }
        };
        try {
            walk(arc, pw, v, p, null);
            if (roots != null && written.isEmpty() && topNames.isEmpty()) throw new Failure("No se encontró nada para extraer");
        } catch (IOException | RuntimeException e) {
            for (File t : tops) deleteTree(t);
            throw e;
        }
        return written;
    }

    static void deleteTree(File f) {
        File[] all = f.listFiles();
        if (all != null) for (File c : all) deleteTree(c);
        f.delete();
    }

    // ---- Creating ----

    private static final class Src {
        final File f;
        final String name;
        Src(File f, String name) { this.f = f; this.name = name; }
    }

    private static void collect(File f, String name, File out, List<Src> acc) {
        if (f.equals(out) || Files.isSymbolicLink(f.toPath())) return;
        acc.add(new Src(f, name));
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids == null) return;
            Arrays.sort(kids);
            for (File k : kids) collect(k, name + "/" + k.getName(), out, acc);
        }
    }

    static String extension(String fmt) {
        switch (fmt) {
            case ZIP: return ".zip";
            case SEVEN: return ".7z";
            case TAR: return ".tar";
            case TGZ: return ".tar.gz";
            default: return ".tar.xz";
        }
    }

    /** Whether the format can protect the archive with a password (7Z and TAR cannot here). */
    static boolean canLock(String fmt) { return ZIP.equals(fmt); }

    /**
     * Creates {@code baseName + extension} in {@code destDir}. {@code level}: 0 = store, 1 = fast, 2 = normal, 3 = maximum.
     * The result never replaces an existing file; on error or cancel the partial file is deleted.
     */
    static File compress(List<File> sources, File destDir, String baseName, String fmt, int level, char[] pw, Progress p) throws IOException {
        if (!destDir.isDirectory() && !destDir.mkdirs()) throw new Failure("No se pudo crear la carpeta de destino");
        if (!destDir.canWrite()) throw new Failure("No hay permiso para escribir en esa carpeta");
        File out = Util.unique(destDir, baseName + extension(fmt));
        List<Src> list = new ArrayList<>();
        for (File s : sources) collect(s, s.getName(), out, list);
        long total = 0;
        for (Src s : list) if (s.f.isFile()) total += s.f.length();
        Meter m = new Meter(p, total);
        try {
            switch (fmt) {
                case ZIP: writeZip(list, out, level, pw, m); break;
                case SEVEN: writeSeven(list, out, level, m); break;
                default: writeTar(list, out, fmt, level, m); break;
            }
        } catch (Failure e) {
            out.delete();
            throw e;
        } catch (OutOfMemoryError e) {
            out.delete();
            throw new Failure("No hay memoria suficiente; prueba con un nivel de compresión menor");
        } catch (IOException | RuntimeException e) {
            out.delete();
            throw new Failure("No se pudo crear el archivo comprimido (¿almacenamiento lleno o archivo ilegible?)", e);
        }
        return out;
    }

    private static void copyFile(File f, OutputStream out, Meter m) throws IOException {
        m.name = f.getName();
        try (InputStream in = new FileInputStream(f)) {
            pump(in, out, m);
        }
    }

    private static void writeZip(List<Src> list, File out, int level, char[] pw, Meter m) throws IOException {
        boolean lock = pw != null && pw.length > 0;
        CompressionLevel cl = level == 0 ? CompressionLevel.NO_COMPRESSION : level == 1 ? CompressionLevel.FASTEST
                : level == 2 ? CompressionLevel.NORMAL : CompressionLevel.ULTRA;
        try (ZipOutputStream z = lock ? new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out), 1 << 16), pw)
                : new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out), 1 << 16))) {
            for (Src s : list) {
                ZipParameters zp = new ZipParameters();
                zp.setCompressionMethod(CompressionMethod.DEFLATE);
                zp.setCompressionLevel(cl);
                zp.setLastModifiedFileTime(s.f.lastModified());
                if (s.f.isDirectory()) {
                    zp.setFileNameInZip(s.name + "/");
                    z.putNextEntry(zp);
                    z.closeEntry();
                    continue;
                }
                zp.setFileNameInZip(s.name);
                if (lock) {
                    zp.setEncryptFiles(true);
                    zp.setEncryptionMethod(EncryptionMethod.AES);
                    zp.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
                }
                z.putNextEntry(zp);
                copyFile(s.f, z, m);
                z.closeEntry();
            }
        }
    }

    private static int preset(int level) { return level == 1 ? 1 : level == 2 ? 5 : 7; }

    private static void writeSeven(List<Src> list, File out, int level, Meter m) throws IOException {
        try (SevenZOutputFile o = new SevenZOutputFile(out)) {
            o.setContentMethods(Collections.singletonList(level == 0
                    ? new SevenZMethodConfiguration(SevenZMethod.COPY)
                    : new SevenZMethodConfiguration(SevenZMethod.LZMA2, preset(level))));
            for (Src s : list) {
                SevenZArchiveEntry e = o.createArchiveEntry(s.f, s.name);
                o.putArchiveEntry(e);
                if (s.f.isFile()) {
                    m.name = s.f.getName();
                    try (InputStream in = new FileInputStream(s.f)) {
                        byte[] buf = new byte[1 << 16];
                        for (int n; (n = in.read(buf)) > 0; ) {
                            o.write(buf, 0, n);
                            m.add(n);
                        }
                    }
                }
                o.closeArchiveEntry();
            }
            o.finish();
        }
    }

    private static void writeTar(List<Src> list, File out, String fmt, int level, Meter m) throws IOException {
        OutputStream raw = new BufferedOutputStream(new FileOutputStream(out), 1 << 16);
        OutputStream comp = raw;
        try {
            if (fmt.equals(TGZ)) {
                GzipParameters gp = new GzipParameters();
                gp.setCompressionLevel(level == 0 ? 0 : level == 1 ? 1 : level == 2 ? 6 : 9);
                comp = new GzipCompressorOutputStream(raw, gp);
            } else if (fmt.equals(TXZ)) {
                comp = new XZOutputStream(raw, new LZMA2Options(level == 0 ? 0 : level == 1 ? 1 : level == 2 ? 5 : 7));
            }
        } catch (IOException | RuntimeException e) {
            raw.close();
            throw e;
        }
        try (TarArchiveOutputStream t = new TarArchiveOutputStream(comp)) {
            t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            t.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
            for (Src s : list) {
                TarArchiveEntry e = new TarArchiveEntry(s.f, s.name);
                t.putArchiveEntry(e);
                if (s.f.isFile()) copyFile(s.f, t, m);
                t.closeArchiveEntry();
            }
            t.finish();
        }
    }
}
