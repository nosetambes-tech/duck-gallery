package com.duck.gallery;

import com.github.junrar.Archive;
import com.github.junrar.exception.RarException;
import com.github.junrar.rarfile.FileHeader;

import java.io.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Pages of a comic (CBZ or CBR). ZIP is read in place; RAR is unpacked once into the cache. No Android classes. */
final class Comics implements Closeable {
    final List<String> names = new ArrayList<>();
    String title = "", author = "";
    private ZipFile zip;
    private File dir;

    static boolean isImage(String n) {
        n = n.toLowerCase(Locale.ROOT);
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp") || n.endsWith(".gif") || n.endsWith(".bmp");
    }

    static final Comparator<String> NATURAL = (a, b) -> {
        String x = a.toLowerCase(Locale.ROOT), y = b.toLowerCase(Locale.ROOT);
        int i = 0, j = 0;
        while (i < x.length() && j < y.length()) {
            char c = x.charAt(i), d = y.charAt(j);
            if (Character.isDigit(c) && Character.isDigit(d)) {
                int si = i, sj = j;
                while (i < x.length() && Character.isDigit(x.charAt(i))) i++;
                while (j < y.length() && Character.isDigit(y.charAt(j))) j++;
                String nx = x.substring(si, i).replaceFirst("^0+(?=.)", ""), ny = y.substring(sj, j).replaceFirst("^0+(?=.)", "");
                if (nx.length() != ny.length()) return nx.length() - ny.length();
                int cmp = nx.compareTo(ny);
                if (cmp != 0) return cmp;
            } else {
                if (c != d) return c - d;
                i++; j++;
            }
        }
        return (x.length() - i) - (y.length() - j);
    };

    private static boolean rar(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            byte[] h = new byte[4];
            int n = in.read(h);
            return n == 4 && h[0] == 'R' && h[1] == 'a' && h[2] == 'r' && h[3] == '!';
        }
    }

    static Comics open(File f, File cache, Archives.Progress p) throws IOException {
        Comics c = new Comics();
        try {
            if (rar(f)) c.openRar(f, cache, p); else c.openZip(f);
        } catch (IOException | RuntimeException e) { c.close(); throw e instanceof IOException ? (IOException) e : new IOException(e); }
        if (c.names.isEmpty()) { c.close(); throw new IOException("El cómic no tiene imágenes"); }
        return c;
    }

    private void openZip(File f) throws IOException {
        zip = new ZipFile(f);
        for (Enumeration<? extends ZipEntry> en = zip.entries(); en.hasMoreElements(); ) {
            ZipEntry e = en.nextElement();
            String n = e.getName();
            if (e.isDirectory() || !isImage(n) || n.startsWith("__MACOSX") || new File(n).getName().startsWith(".")) continue;
            names.add(n);
        }
        Collections.sort(names, NATURAL);
        ZipEntry ci = zip.getEntry("ComicInfo.xml");
        if (ci != null) {
            String x = new String(BookEngine.readAll(zip.getInputStream(ci), 1 << 20), "UTF-8");
            Matcher t = Pattern.compile("<Title>(.*?)</Title>", Pattern.DOTALL).matcher(x);
            if (t.find()) title = BookEngine.clean(t.group(1));
            Matcher w = Pattern.compile("<Writer>(.*?)</Writer>", Pattern.DOTALL).matcher(x);
            if (w.find()) author = BookEngine.clean(w.group(1));
        }
    }

    private void openRar(File f, File cache, Archives.Progress p) throws IOException {
        dir = new File(cache, "cbr");
        File marker = new File(dir, ".done");
        if (!marker.exists()) {
            if (dir.exists()) { File[] o = dir.listFiles(); if (o != null) for (File x : o) x.delete(); }
            dir.mkdirs();
            try {
                Archive a = new Archive(f);
                List<FileHeader> hs = new ArrayList<>();
                for (FileHeader h : a.getFileHeaders()) if (!h.isDirectory() && isImage(h.getFileName())) hs.add(h);
                Collections.sort(hs, (x, y) -> NATURAL.compare(x.getFileName(), y.getFileName()));
                int i = 0;
                for (FileHeader h : hs) {
                    if (p != null) { if (p.cancelled()) throw new Archives.Cancelled(); p.step(i, hs.size(), h.getFileName()); }
                    String n = h.getFileName().replace('\\', '/');
                    File out = new File(dir, String.format(Locale.US, "%05d%s", i, n.substring(n.lastIndexOf('.')).toLowerCase(Locale.ROOT)));
                    try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out))) { a.extractFile(h, os); }
                    i++;
                }
                a.close();
                if (i == 0) throw new IOException("El cómic no tiene imágenes");
                new FileOutputStream(marker).close();
            } catch (com.github.junrar.exception.UnsupportedRarV5Exception e) {
                throw new IOException("Este CBR usa RAR 5, que aún no se puede abrir. Conviértelo a CBZ.");
            } catch (RarException e) {
                throw new IOException("El CBR está dañado o protegido con contraseña");
            }
        }
        String[] l = dir.list((d, n) -> isImage(n));
        if (l != null) { Arrays.sort(l); for (String s : l) names.add(s); }
    }

    int count() { return names.size(); }

    InputStream page(int i) throws IOException {
        if (zip != null) return zip.getInputStream(zip.getEntry(names.get(i)));
        return new FileInputStream(new File(dir, names.get(i)));
    }

    @Override public void close() { try { if (zip != null) zip.close(); } catch (IOException ignored) { } zip = null; }
}
