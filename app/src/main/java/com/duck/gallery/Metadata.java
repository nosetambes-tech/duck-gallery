package com.duck.gallery;

import android.graphics.Bitmap;
import android.media.ExifInterface;

import java.io.*;
import java.util.*;

/** Reads what a photo gives away about you (place, camera, date) and makes copies without any of it. */
final class Metadata {
    private Metadata() { }

    static boolean isPhoto(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp")
                || n.endsWith(".heic") || n.endsWith(".heif") || n.endsWith(".avif") || n.endsWith(".bmp") || n.endsWith(".jfif");
    }

    /** Human-readable list of the private things found in the photo (empty = nothing found). */
    static List<String> found(File f) {
        List<String> out = new ArrayList<>();
        try {
            ExifInterface e = new ExifInterface(f.getPath());
            float[] ll = new float[2];
            if (e.getLatLong(ll)) out.add(String.format(Locale.US, "Ubicación GPS (%.4f, %.4f)", ll[0], ll[1]));
            String make = e.getAttribute(ExifInterface.TAG_MAKE), model = e.getAttribute(ExifInterface.TAG_MODEL);
            if (make != null || model != null) out.add("Dispositivo: " + ((make == null ? "" : make + " ") + (model == null ? "" : model)).trim());
            String date = e.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
            if (date == null) date = e.getAttribute(ExifInterface.TAG_DATETIME);
            if (date != null) out.add("Fecha de captura: " + date);
            if (e.getAttribute(ExifInterface.TAG_SOFTWARE) != null) out.add("Programa: " + e.getAttribute(ExifInterface.TAG_SOFTWARE));
            if (e.getAttribute(ExifInterface.TAG_ARTIST) != null) out.add("Autor: " + e.getAttribute(ExifInterface.TAG_ARTIST));
        } catch (IOException | RuntimeException ignored) { }
        return out;
    }

    private static byte[] readAll(File f) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(f), 1 << 16);
             ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(f.length() + 16, Integer.MAX_VALUE - 16))) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    /**
     * Writes a copy of {@code in} without EXIF, GPS, XMP, IPTC or comments. JPEG, PNG and WebP are cleaned
     * without touching the pixels; other formats are saved again as JPEG. Returns the file written
     * (its name may end in .jpg when the format had to change).
     */
    static File strip(File in, File outDir) throws IOException {
        outDir.mkdirs();
        String name = in.getName();
        String low = name.toLowerCase(Locale.ROOT);
        File out = Util.unique(outDir, name);
        byte[] d;
        try {
            if (low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".jfif")) {
                d = readAll(in);
                if (d.length > 4 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8) {
                    int orientation = orientation(in);
                    write(out, jpeg(d));
                    if (orientation > 1) {
                        try {
                            ExifInterface e = new ExifInterface(out.getPath());
                            e.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(orientation));
                            e.saveAttributes();
                        } catch (IOException | RuntimeException ex) {
                            out.delete();
                            return reencode(in, outDir);
                        }
                    }
                    return out;
                }
            } else if (low.endsWith(".png")) {
                d = readAll(in);
                byte[] r = png(d);
                if (r != null) { write(out, r); return out; }
            } else if (low.endsWith(".webp")) {
                d = readAll(in);
                byte[] r = webp(d);
                if (r != null) { write(out, r); return out; }
            }
        } catch (OutOfMemoryError e) {
            throw new IOException("Foto demasiado grande");
        }
        out.delete();
        return reencode(in, outDir);
    }

    private static int orientation(File f) {
        try { return new ExifInterface(f.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1); }
        catch (IOException | RuntimeException e) { return 1; }
    }

    private static void write(File out, byte[] data) throws IOException {
        try (OutputStream o = new FileOutputStream(out)) { o.write(data); }
    }

    private static File reencode(File in, File outDir) throws IOException {
        Bitmap b = Util.load(in, 1 << 14);
        if (b == null) throw new IOException("No se pudo leer la foto");
        String n = in.getName();
        int dot = n.lastIndexOf('.');
        File out = Util.unique(outDir, (dot > 0 ? n.substring(0, dot) : n) + ".jpg");
        try (OutputStream o = new BufferedOutputStream(new FileOutputStream(out))) {
            b.compress(Bitmap.CompressFormat.JPEG, 95, o);
        }
        return out;
    }

    private static byte[] jpeg(byte[] d) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(d.length);
        out.write(0xFF);
        out.write(0xD8);
        int i = 2;
        while (i + 3 < d.length) {
            if ((d[i] & 0xFF) != 0xFF) break;
            int m = d[i + 1] & 0xFF;
            if (m == 0xFF) { i++; continue; }
            if (m == 0xDA) break; // start of the picture data: copy the rest as is
            if (m == 0x01 || (m >= 0xD0 && m <= 0xD8)) { out.write(d, i, 2); i += 2; continue; }
            int len = ((d[i + 2] & 0xFF) << 8) | (d[i + 3] & 0xFF);
            if (len < 2 || i + 2 + len > d.length) break;
            boolean drop = (m >= 0xE1 && m <= 0xEF && m != 0xEE) || m == 0xFE;
            if (m == 0xE2 && len > 14 && new String(d, i + 4, 11).equals("ICC_PROFILE")) drop = false; // colors, not private
            if (!drop) out.write(d, i, 2 + len);
            i += 2 + len;
        }
        out.write(d, i, d.length - i);
        return out.toByteArray();
    }

    private static int be(byte[] d, int i) {
        return ((d[i] & 0xFF) << 24) | ((d[i + 1] & 0xFF) << 16) | ((d[i + 2] & 0xFF) << 8) | (d[i + 3] & 0xFF);
    }

    private static byte[] png(byte[] d) {
        if (d.length < 12 || (d[0] & 0xFF) != 0x89 || d[1] != 'P') return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream(d.length);
        out.write(d, 0, 8);
        int i = 8;
        Set<String> drop = new HashSet<>(Arrays.asList("tEXt", "zTXt", "iTXt", "eXIf", "tIME"));
        while (i + 12 <= d.length) {
            int len = be(d, i);
            if (len < 0 || i + 12 + len > d.length) return null;
            String type = new String(d, i + 4, 4);
            if (!drop.contains(type)) out.write(d, i, 12 + len);
            i += 12 + len;
        }
        return out.toByteArray();
    }

    private static int le(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8) | ((d[i + 2] & 0xFF) << 16) | ((d[i + 3] & 0xFF) << 24);
    }

    private static byte[] webp(byte[] d) {
        if (d.length < 20 || d[0] != 'R' || d[8] != 'W') return null;
        ByteArrayOutputStream body = new ByteArrayOutputStream(d.length);
        int i = 12;
        while (i + 8 <= d.length) {
            String type = new String(d, i, 4);
            int len = le(d, i + 4);
            int padded = len + (len & 1);
            if (len < 0 || i + 8 + padded > d.length + 1) return null;
            int end = Math.min(d.length, i + 8 + padded);
            if (!type.equals("EXIF") && !type.equals("XMP ")) {
                byte[] chunk = Arrays.copyOfRange(d, i, end);
                if (type.equals("VP8X") && chunk.length > 8) chunk[8] &= ~(0x08 | 0x04);
                body.write(chunk, 0, chunk.length);
            }
            i = end;
        }
        byte[] b = body.toByteArray();
        byte[] out = new byte[12 + b.length];
        System.arraycopy(d, 0, out, 0, 12);
        int size = 4 + b.length;
        out[4] = (byte) size;
        out[5] = (byte) (size >> 8);
        out[6] = (byte) (size >> 16);
        out[7] = (byte) (size >> 24);
        System.arraycopy(b, 0, out, 12, b.length);
        return out;
    }
}
