package com.duck.gallery;

import java.io.*;
import java.util.*;

/**
 * A book opened for reading, reduced to what the reader needs: chapters (pages of HTML) and
 * resources, all reachable through virtual paths ("z/..." inside the zip, "g/..." generated, "d/..." next to an HTML file).
 * No Android classes, so it can be tested on a PC.
 */
final class Book implements Closeable {
    static final class Chap {
        final String path;
        final long size;
        String title = "";
        Chap(String path, long size) { this.path = path; this.size = size; }
    }

    static final class Toc {
        final String label;
        final int chapter;
        final String fragment;
        final int level;
        Toc(String label, int chapter, String fragment, int level) { this.label = label; this.chapter = chapter; this.fragment = fragment == null ? "" : fragment; this.level = level; }
    }

    String title = "", author = "", format = "";
    byte[] cover;
    boolean rtl;
    final List<Chap> chapters = new ArrayList<>();
    final List<Toc> toc = new ArrayList<>();
    java.util.zip.ZipFile zip;
    File genDir;     // generated chapters
    File sideDir;    // folder next to a standalone HTML file
    long total;

    InputStream open(String path) throws IOException {
        if (path.startsWith("z/") && zip != null) {
            java.util.zip.ZipEntry e = BookEngine.entry(zip, path.substring(2));
            if (e == null) throw new FileNotFoundException(path);
            return zip.getInputStream(e);
        }
        if (path.startsWith("g/") && genDir != null) {
            File f = new File(genDir, path.substring(2));
            if (!f.getCanonicalPath().startsWith(genDir.getCanonicalPath() + File.separator)) throw new FileNotFoundException(path);
            return new FileInputStream(f);
        }
        if (path.startsWith("d/") && sideDir != null) {
            File f = new File(sideDir, path.substring(2));
            if (!f.getCanonicalPath().startsWith(sideDir.getCanonicalPath() + File.separator)) throw new FileNotFoundException(path);
            return new FileInputStream(f);
        }
        throw new FileNotFoundException(path);
    }


    static String mime(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        int q = p.indexOf('?'); if (q >= 0) p = p.substring(0, q);
        if (p.endsWith(".xhtml") || p.endsWith(".xht")) return "application/xhtml+xml";
        if (p.endsWith(".html") || p.endsWith(".htm")) return "text/html";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg") || p.endsWith(".jfif")) return "image/jpeg";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".gif")) return "image/gif";
        if (p.endsWith(".webp")) return "image/webp";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".bmp")) return "image/bmp";
        if (p.endsWith(".ttf")) return "font/ttf";
        if (p.endsWith(".otf")) return "font/otf";
        if (p.endsWith(".woff")) return "font/woff";
        if (p.endsWith(".woff2")) return "font/woff2";
        if (p.endsWith(".xml") || p.endsWith(".ncx")) return "application/xml";
        return "application/octet-stream";
    }

    int chapterOf(String path) {
        for (int i = 0; i < chapters.size(); i++) if (chapters.get(i).path.equals(path)) return i;
        return -1;
    }

    /** Share of the whole book before the start of chapter i, 0..1. */
    float before(int i) {
        if (total <= 0) return chapters.isEmpty() ? 0 : i / (float) chapters.size();
        long s = 0;
        for (int k = 0; k < i && k < chapters.size(); k++) s += chapters.get(k).size;
        return s / (float) total;
    }

    float progress(int chapter, float within) {
        if (chapters.isEmpty()) return 0;
        chapter = Math.max(0, Math.min(chapters.size() - 1, chapter));
        float a = before(chapter), b = chapter + 1 < chapters.size() ? before(chapter + 1) : 1f;
        return Math.max(0f, Math.min(1f, a + (b - a) * Math.max(0f, Math.min(1f, within))));
    }

    @Override public void close() { try { if (zip != null) zip.close(); } catch (IOException ignored) { } zip = null; }
}
