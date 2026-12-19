package com.duck.gallery;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import java.util.zip.Inflater;

/** Forensic reader: lists everything a photo or video carries besides the picture itself. No Android classes. */
final class MetaScan {
    private MetaScan() { }

    static final int NORMAL = 0, IDENT = 1, LOC = 2;
    static final String C_LOC = "Ubicación", C_DEV = "Dispositivo", C_DATE = "Fechas", C_AUTH = "Autoría y derechos",
            C_SOFT = "Software", C_THUMB = "Miniaturas", C_ICC = "Color (ICC)", C_XMP = "XMP", C_IPTC = "IPTC",
            C_COM = "Comentarios y etiquetas", C_TECH = "Técnico y codificación", C_HID = "Ocultos y estructura";
    static final String[] ORDER = {C_LOC, C_DEV, C_DATE, C_AUTH, C_SOFT, C_THUMB, C_XMP, C_IPTC, C_COM, C_ICC, C_HID, C_TECH};

    static final class Item {
        final String cat, key, value;
        final int risk;
        Item(String c, String k, String v, int r) { cat = c; key = k; value = v; risk = r; }
        String sig() { return cat + "|" + key + "|" + value; }
    }

    static final class Result {
        String format = "?";
        boolean video;
        long size;
        int width, height;
        double lat = Double.NaN, lon = Double.NaN;
        final List<Item> items = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        boolean hasGps() { return !Double.isNaN(lat); }
        int identifiable() { int n = 0; for (Item i : items) if (i.risk > 0) n++; return n; }
        int count(String cat) { int n = 0; for (Item i : items) if (i.cat.equals(cat)) n++; return n; }
        void add(String c, String k, String v, int r) { if (v != null && !v.isEmpty()) items.add(new Item(c, k, v, r)); }
    }

    static String kind(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".jfif")) return "jpeg";
        if (n.endsWith(".png")) return "png";
        if (n.endsWith(".webp")) return "webp";
        if (n.endsWith(".gif")) return "gif";
        if (n.endsWith(".mp4") || n.endsWith(".mov") || n.endsWith(".3gp") || n.endsWith(".m4v")) return "mp4";
        if (n.endsWith(".heic") || n.endsWith(".heif") || n.endsWith(".avif")) return "heif";
        if (n.endsWith(".mkv") || n.endsWith(".webm")) return "mkv";
        return "other";
    }

    static Result scan(File f) throws IOException {
        Result r = new Result();
        r.size = f.length();
        String k = kind(f);
        // The real format is decided by the first bytes, not by the name.
        byte[] head = new byte[16];
        try (InputStream in = new FileInputStream(f)) { int n = in.read(head); if (n < 16) Arrays.fill(head, Math.max(0, n), 16, (byte) 0); }
        if ((head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8) k = "jpeg";
        else if ((head[0] & 0xFF) == 0x89 && head[1] == 'P') k = "png";
        else if (head[0] == 'R' && head[1] == 'I' && head[8] == 'W') k = "webp";
        else if (head[0] == 'G' && head[1] == 'I' && head[2] == 'F') k = "gif";
        else if (head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p') k = k.equals("heif") ? "heif" : "mp4";
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            switch (k) {
                case "jpeg": jpeg(raf, r); break;
                case "png": png(raf, r); break;
                case "webp": webp(raf, r); break;
                case "gif": gif(raf, r); break;
                case "mp4": r.video = true; Mp4.scan(raf, r); break;
                case "heif": heif(raf, r); break;
                default: r.format = k.equals("mkv") ? "Matroska/WebM" : "Otro formato"; r.video = k.equals("mkv");
                    r.notes.add("Este formato no tiene un analizador propio: solo se muestran datos básicos.");
            }
        }
        return r;
    }

    // ---- Shared helpers ----

    static String text(byte[] b, int off, int len) {
        int n = len;
        while (n > 0 && b[off + n - 1] == 0) n--;
        String s = new String(b, off, Math.max(0, n), StandardCharsets.UTF_8).replace("\0", "").trim();
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }

    static void tiff(Tiff t, Result r, String where) {
        if (t == null) return;
        for (Tiff.Entry e : t.entries) {
            if (e.ifd == Tiff.IFD1 || e.ifd == Tiff.INTEROP) continue;
            if (e.tag == 0x8769 || e.tag == 0x8825 || e.tag == 0xA005) continue;
            int c = Tiff.category(e);
            String name = Tiff.name(e.ifd, e.tag), val = t.show(e);
            if (e.tag == 0x927C) { r.add(C_DEV, "MakerNote", "datos propios del fabricante (" + e.data.length + " bytes)", IDENT); continue; }
            if (val.isEmpty()) continue;
            if ((c & Tiff.LOC) != 0) r.add(C_LOC, "GPS · " + name, val, MetaScan.LOC);
            else if ((c & Tiff.DEV) != 0) r.add(C_DEV, name, val, IDENT);
            else if ((c & Tiff.DATE) != 0) r.add(C_DATE, name, val, IDENT);
            else if ((c & Tiff.AUTH) != 0) r.add(C_AUTH, name, val, IDENT);
            else if ((c & Tiff.SOFT) != 0) r.add(C_SOFT, name, val, IDENT);
            else r.add(C_TECH, "EXIF · " + name, val, NORMAL);
        }
        double[] ll = t.coordinates();
        if (ll != null && !r.hasGps()) { r.lat = ll[0]; r.lon = ll[1]; }
        if (t.thumbnail != null) r.add(C_THUMB, "Miniatura EXIF", "imagen JPEG incrustada de " + t.thumbnail.length + " bytes (puede mostrar la foto antes de recortarla)", IDENT);
    }

    private static final Pattern ATTR = Pattern.compile("([A-Za-z0-9]+:[A-Za-z0-9]+)=\"([^\"]*)\"");
    private static final Pattern ELEM = Pattern.compile("<([A-Za-z0-9]+:[A-Za-z0-9]+)[^>]*>(.*?)</\\1>", Pattern.DOTALL);
    private static final Pattern LI = Pattern.compile("<rdf:li[^>]*>(.*?)</rdf:li>", Pattern.DOTALL);

    static void xmp(String xml, Result r, String origin) {
        Set<String> seen = new LinkedHashSet<>();
        Matcher m = ATTR.matcher(xml);
        while (m.find()) {
            String k = m.group(1);
            if (k.startsWith("xmlns") || k.startsWith("rdf:") || k.startsWith("x:")) continue;
            addXmp(r, k, m.group(2), seen);
        }
        m = ELEM.matcher(xml.replaceAll("</?(rdf:RDF|rdf:Description|x:xmpmeta)[^>]*>", ""));
        while (m.find()) {
            String k = m.group(1), body = m.group(2);
            if (k.startsWith("rdf:") || k.startsWith("x:")) continue;
            Matcher li = LI.matcher(body);
            StringBuilder sb = new StringBuilder();
            while (li.find()) { if (sb.length() > 0) sb.append(", "); sb.append(li.group(1).replaceAll("<[^>]+>", " ").trim()); }
            String v = sb.length() > 0 ? sb.toString() : body.replaceAll("<[^>]+>", " ").trim();
            if (!v.isEmpty()) addXmp(r, k, v, seen);
        }
        if (seen.isEmpty()) r.add(C_XMP, "Paquete XMP", "presente (" + xml.length() + " caracteres) sin propiedades legibles", NORMAL);
    }

    private static void addXmp(Result r, String k, String v, Set<String> seen) {
        v = v.replaceAll("\\s+", " ").trim();
        if (v.isEmpty() || !seen.add(k + "=" + v)) return;
        if (v.length() > 240) v = v.substring(0, 240) + "…";
        String l = k.toLowerCase(Locale.ROOT);
        int risk = NORMAL;
        String cat = C_XMP;
        if (l.contains("gps") || l.contains("location") || l.endsWith(":city") || l.endsWith(":state") || l.endsWith(":country")
                || l.contains("sublocation")) { risk = LOC; cat = C_LOC; }
        else if (l.contains("serial") || l.contains("creator") || l.contains("rights") || l.contains("description") || l.contains("title")
                || l.contains("credit") || l.contains("owner") || l.contains("author") || l.contains("subject") || l.contains("keywords")
                || l.contains("regionname") || l.endsWith(":name") || l.contains("documentid") || l.contains("instanceid")
                || l.contains("creatortool") || l.contains("softwareagent") || l.contains("make") || l.endsWith(":model")
                || l.contains("date") || l.contains("history")) risk = IDENT;
        if (cat == C_LOC) { r.add(C_LOC, "XMP · " + k, v, risk); if (!r.hasGps() && (l.contains("gpslatitude") || l.contains("gpslongitude"))) tryXmpGps(r, k, v); }
        else r.add(C_XMP, k, v, risk);
    }

    private static double xmpLat = Double.NaN;
    private static void tryXmpGps(Result r, String k, String v) {
        // "40,26.7717N" style
        Matcher m = Pattern.compile("(\\d+),([\\d.]+)([NSEW])").matcher(v);
        if (!m.find()) return;
        double d = Double.parseDouble(m.group(1)) + Double.parseDouble(m.group(2)) / 60;
        if (m.group(3).equals("S") || m.group(3).equals("W")) d = -d;
        if (k.toLowerCase(Locale.ROOT).contains("latitude")) xmpLat = d;
        else if (!Double.isNaN(xmpLat)) { r.lat = xmpLat; r.lon = d; xmpLat = Double.NaN; }
    }

    // ---- JPEG ----

    static final class Seg { int marker; long start, end; }

    static List<Seg> jpegIndex(RandomAccessFile f, long[] eoiEnd) throws IOException {
        List<Seg> out = new ArrayList<>();
        long len = f.length();
        BufferedReader0 in = new BufferedReader0(f);
        eoiEnd[0] = len;
        long pos = 0;
        Seg s = new Seg(); s.marker = 0xD8; s.start = 0; s.end = 2; out.add(s);
        pos = 2;
        in.seek(pos);
        while (pos < len) {
            int b = in.read();
            if (b < 0) break;
            if (b != 0xFF) { // garbage: stop indexing, the rest is "trailing"
                eoiEnd[0] = pos; break;
            }
            int m = in.read();
            while (m == 0xFF) m = in.read();
            if (m < 0) break;
            long start = in.pos() - 2;
            if (m == 0xD9) { s = new Seg(); s.marker = m; s.start = start; s.end = start + 2; out.add(s); eoiEnd[0] = start + 2; return out; }
            if (m == 0x01 || (m >= 0xD0 && m <= 0xD7) || m == 0x00) { s = new Seg(); s.marker = m; s.start = start; s.end = start + 2; out.add(s); pos = start + 2; continue; }
            int hi = in.read(), lo = in.read();
            if (hi < 0 || lo < 0) break;
            int l = hi << 8 | lo;
            long end = start + 2 + l;
            if (l < 2 || end > len) { eoiEnd[0] = start; break; }
            s = new Seg(); s.marker = m; s.start = start; s.end = end; out.add(s);
            in.seek(end);
            pos = end;
            if (m == 0xDA) {
                // entropy-coded data until the next real marker
                long es = end;
                while (true) {
                    int c = in.read();
                    if (c < 0) { pos = len; break; }
                    if (c != 0xFF) continue;
                    int n = in.read();
                    if (n < 0) { pos = len; break; }
                    if (n == 0 || (n >= 0xD0 && n <= 0xD7)) continue;
                    if (n == 0xFF) { in.seek(in.pos() - 1); continue; }
                    long mk = in.pos() - 2;
                    Seg e = new Seg(); e.marker = 0; e.start = es; e.end = mk; out.add(e);
                    in.seek(mk);
                    pos = mk;
                    break;
                }
            }
        }
        return out;
    }

    /** Small buffered reader over RandomAccessFile. */
    static final class BufferedReader0 {
        private final RandomAccessFile f;
        private final byte[] buf = new byte[1 << 16];
        private long base;
        private int n, i;
        BufferedReader0(RandomAccessFile f) { this.f = f; }
        void seek(long p) throws IOException {
            if (p >= base && p < base + n) { i = (int) (p - base); return; }
            base = p; n = 0; i = 0;
        }
        long pos() { return base + i; }
        int read() throws IOException {
            if (i >= n) {
                base += n; i = 0;
                f.seek(base);
                n = f.read(buf, 0, buf.length);
                if (n <= 0) { n = 0; return -1; }
            }
            return buf[i++] & 0xFF;
        }
    }

    private static byte[] payload(RandomAccessFile f, Seg s) throws IOException {
        int n = (int) (s.end - s.start - 4);
        if (n < 0) return new byte[0];
        byte[] b = new byte[n];
        f.seek(s.start + 4);
        f.readFully(b);
        return b;
    }

    private static void jpeg(RandomAccessFile f, Result r) throws IOException {
        r.format = "JPEG";
        long[] eoi = new long[1];
        List<Seg> segs = jpegIndex(f, eoi);
        boolean afterScan = false;
        StringBuilder icc = null;
        int iccParts = 0;
        for (Seg s : segs) {
            if (s.marker == 0xDA) afterScan = true;
            int m = s.marker;
            if (m >= 0xC0 && m <= 0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) {
                byte[] p = payload(f, s);
                if (p.length >= 6) {
                    r.height = (p[1] & 0xFF) << 8 | (p[2] & 0xFF);
                    r.width = (p[3] & 0xFF) << 8 | (p[4] & 0xFF);
                    r.add(C_TECH, "Codificación", (m == 0xC2 ? "JPEG progresivo" : m == 0xC0 ? "JPEG base" : "JPEG SOF" + (m - 0xC0)) + ", " + (p[0] & 0xFF) + " bits, " + (p[5] & 0xFF) + " componentes", NORMAL);
                }
            } else if (m == 0xFE) {
                byte[] p = payload(f, s);
                r.add(C_COM, "Comentario JPEG", text(p, 0, p.length), IDENT);
                if (afterScan) r.add(C_HID, "Comentario entre datos de imagen", "oculto tras el inicio de la imagen", IDENT);
            } else if (m >= 0xE0 && m <= 0xEF) {
                byte[] p = payload(f, s);
                if (afterScan) r.add(C_HID, "Segmento APP" + (m - 0xE0) + " tras los datos de imagen", p.length + " bytes", IDENT);
                if (m == 0xE0 && startsWith(p, "JFIF")) {
                    r.add(C_TECH, "JFIF", "versión " + (p[5] & 0xFF) + "." + String.format("%02d", p[6] & 0xFF) + (p.length > 13 && p[12] != 0 ? ", miniatura JFIF " + (p[12] & 0xFF) + "×" + (p[13] & 0xFF) : ""), NORMAL);
                    if (p.length > 13 && p[12] != 0) r.add(C_THUMB, "Miniatura JFIF", (p[12] & 0xFF) + "×" + (p[13] & 0xFF) + " píxeles", IDENT);
                } else if (m == 0xE0 && startsWith(p, "JFXX")) r.add(C_THUMB, "Extensión JFXX", "miniatura incrustada", IDENT);
                else if (m == 0xE1 && startsWith(p, "Exif\0\0")) {
                    Tiff t = Tiff.parse(p, 6, p.length - 6);
                    if (t == null) r.add(C_HID, "EXIF dañado", "no se pudo leer la estructura", NORMAL);
                    else tiff(t, r, "EXIF");
                } else if (m == 0xE1 && startsWith(p, "http://ns.adobe.com/xap/1.0/\0")) {
                    xmp(new String(p, 29, p.length - 29, StandardCharsets.UTF_8), r, "XMP");
                } else if (m == 0xE1 && startsWith(p, "http://ns.adobe.com/xmp/extension/")) {
                    r.add(C_XMP, "XMP extendido", "continuación del paquete XMP (" + p.length + " bytes)", IDENT);
                } else if (m == 0xE2 && startsWith(p, "ICC_PROFILE")) {
                    iccParts++;
                    if (icc == null) icc = new StringBuilder(describeIcc(p, 14));
                } else if (m == 0xE2 && startsWith(p, "MPF")) {
                    r.add(C_HID, "Imágenes múltiples (MPF)", "contiene imágenes adicionales incrustadas (" + p.length + " bytes de índice)", IDENT);
                } else if (m == 0xED && startsWith(p, "Photoshop 3.0")) irb(p, r);
                else if (m == 0xEE && startsWith(p, "Adobe")) r.add(C_TECH, "Adobe APP14", "marcador de color de Adobe", NORMAL);
                else r.add(C_HID, "Segmento APP" + (m - 0xE0), new String(p, 0, Math.min(p.length, 12), StandardCharsets.ISO_8859_1).replaceAll("[^\\x20-\\x7E]", "·") + " · " + p.length + " bytes", NORMAL);
            }
        }
        if (icc != null) r.add(C_ICC, "Perfil de color", icc + (iccParts > 1 ? " (en " + iccParts + " partes)" : ""), NORMAL);
        long extra = f.length() - eoi[0];
        if (extra > 0) {
            f.seek(eoi[0]);
            byte[] head = new byte[(int) Math.min(extra, 64)];
            f.readFully(head);
            boolean video = false;
            String hs = new String(head, StandardCharsets.ISO_8859_1);
            if (hs.contains("ftyp")) video = true;
            r.add(C_HID, "Datos tras el fin de la imagen", extra + " bytes" + (video ? " · parece un VIDEO incrustado (foto en movimiento)" : ""), IDENT);
        }
    }

    private static boolean startsWith(byte[] b, String s) {
        if (b.length < s.length()) return false;
        for (int i = 0; i < s.length(); i++) if (b[i] != (byte) s.charAt(i)) return false;
        return true;
    }

    static String describeIcc(byte[] p, int off) {
        try {
            int len = p.length - off;
            if (len < 132) return len + " bytes";
            String space = new String(p, off + 16, 4, StandardCharsets.US_ASCII).trim();
            int n = ((p[off + 128] & 0xFF) << 24) | ((p[off + 129] & 0xFF) << 16) | ((p[off + 130] & 0xFF) << 8) | (p[off + 131] & 0xFF);
            String desc = null;
            for (int i = 0; i < Math.min(n, 100); i++) {
                int e = off + 132 + i * 12;
                if (e + 12 > p.length) break;
                if (p[e] == 'd' && p[e + 1] == 'e' && p[e + 2] == 's' && p[e + 3] == 'c') {
                    int o = ((p[e + 4] & 0xFF) << 24) | ((p[e + 5] & 0xFF) << 16) | ((p[e + 6] & 0xFF) << 8) | (p[e + 7] & 0xFF);
                    int sz = ((p[e + 8] & 0xFF) << 24) | ((p[e + 9] & 0xFF) << 16) | ((p[e + 10] & 0xFF) << 8) | (p[e + 11] & 0xFF);
                    int at = off + o;
                    if (at + 12 <= p.length && sz > 12 && at + sz <= p.length) {
                        if (p[at] == 'd') { int l = ((p[at + 8] & 0xFF) << 24) | ((p[at + 9] & 0xFF) << 16) | ((p[at + 10] & 0xFF) << 8) | (p[at + 11] & 0xFF); desc = text(p, at + 12, Math.max(0, Math.min(l, p.length - at - 12))); }
                        else if (p[at] == 'm') desc = new String(p, at + 28, Math.max(0, Math.min(sz - 28, p.length - at - 28)), StandardCharsets.UTF_16BE).replace("\0", "").trim();
                    }
                }
            }
            return (desc == null || desc.isEmpty() ? "sin nombre" : desc) + " · espacio " + space + " · " + len + " bytes";
        } catch (RuntimeException e) {
            return "perfil ICC";
        }
    }

    private static void irb(byte[] p, Result r) {
        int i = 14;
        while (i + 12 <= p.length) {
            if (!(p[i] == '8' && p[i + 1] == 'B' && p[i + 2] == 'I' && p[i + 3] == 'M')) break;
            int id = (p[i + 4] & 0xFF) << 8 | (p[i + 5] & 0xFF);
            int nl = p[i + 6] & 0xFF;
            int o = i + 7 + nl;
            if ((nl + 1) % 2 != 0) o++;
            if (o + 4 > p.length) break;
            int size = ((p[o] & 0xFF) << 24) | ((p[o + 1] & 0xFF) << 16) | ((p[o + 2] & 0xFF) << 8) | (p[o + 3] & 0xFF);
            o += 4;
            if (size < 0 || o + size > p.length) break;
            if (id == 0x0404) iptc(p, o, size, r);
            else if (id == 0x0409 || id == 0x040C) r.add(C_THUMB, "Miniatura Photoshop", size + " bytes", IDENT);
            else if (id == 0x0409) { }
            else r.add(C_HID, "Recurso Photoshop 0x" + Integer.toHexString(id).toUpperCase(Locale.ROOT), size + " bytes", NORMAL);
            i = o + size + (size & 1);
        }
    }

    private static void iptc(byte[] p, int off, int len, Result r) {
        int i = off, end = off + len;
        while (i + 5 <= end && (p[i] & 0xFF) == 0x1C) {
            int rec = p[i + 1] & 0xFF, ds = p[i + 2] & 0xFF;
            int sz = (p[i + 3] & 0xFF) << 8 | (p[i + 4] & 0xFF);
            i += 5;
            if (sz > end - i) break;
            if (rec == 2) {
                String name; int risk = IDENT; String cat = C_IPTC;
                switch (ds) {
                    case 5: name = "Título"; break; case 15: name = "Categoría"; risk = NORMAL; break;
                    case 25: name = "Palabra clave"; cat = C_COM; break; case 40: name = "Instrucciones"; break;
                    case 55: name = "Fecha de creación"; break; case 60: name = "Hora de creación"; break;
                    case 80: name = "Autor (byline)"; break; case 85: name = "Cargo del autor"; break;
                    case 90: name = "Ciudad"; cat = C_LOC; risk = LOC; break; case 92: name = "Lugar"; cat = C_LOC; risk = LOC; break;
                    case 95: name = "Provincia/estado"; cat = C_LOC; risk = LOC; break; case 100: name = "Código de país"; cat = C_LOC; risk = LOC; break;
                    case 101: name = "País"; cat = C_LOC; risk = LOC; break; case 105: name = "Titular"; break;
                    case 110: name = "Crédito"; break; case 115: name = "Fuente"; break; case 116: name = "Copyright"; break;
                    case 120: name = "Descripción"; break; case 122: name = "Autor de la descripción"; break;
                    default: name = "Campo " + rec + ":" + ds; risk = NORMAL;
                }
                r.add(cat, "IPTC · " + name, text(p, i, sz), risk);
            }
            i += sz;
        }
    }

    // ---- PNG ----

    private static void png(RandomAccessFile f, Result r) throws IOException {
        r.format = "PNG";
        long len = f.length(), pos = 8;
        boolean ended = false;
        while (pos + 12 <= len) {
            f.seek(pos);
            byte[] h = new byte[8];
            f.readFully(h);
            long size = ((h[0] & 0xFFL) << 24) | ((h[1] & 0xFFL) << 16) | ((h[2] & 0xFFL) << 8) | (h[3] & 0xFFL);
            String type = new String(h, 4, 4, StandardCharsets.ISO_8859_1);
            if (pos + 12 + size > len) { r.add(C_HID, "Fragmento PNG dañado", type, NORMAL); break; }
            byte[] d = null;
            boolean readIt = size <= (4 << 20) && !type.equals("IDAT") && !type.equals("IEND");
            if (readIt) { d = new byte[(int) size]; f.readFully(d); }
            switch (type) {
                case "IHDR":
                    if (d != null && d.length >= 13) {
                        r.width = be32(d, 0); r.height = be32(d, 4);
                        r.add(C_TECH, "IHDR", r.width + "×" + r.height + ", " + (d[8] & 0xFF) + " bits, tipo de color " + (d[9] & 0xFF) + (d[12] != 0 ? ", entrelazado" : ""), NORMAL);
                    }
                    break;
                case "tEXt": if (d != null) pngText(r, d, false); break;
                case "zTXt": if (d != null) pngText(r, d, true); break;
                case "iTXt": if (d != null) pngItxt(r, d); break;
                case "eXIf": if (d != null) tiff(Tiff.parse(d, 0, d.length), r, "eXIf"); break;
                case "tIME": if (d != null && d.length >= 7) r.add(C_DATE, "Última modificación (tIME)", String.format(Locale.US, "%04d-%02d-%02d %02d:%02d:%02d", (d[0] & 0xFF) << 8 | (d[1] & 0xFF), d[2], d[3], d[4], d[5], d[6]), IDENT); break;
                case "iCCP": if (d != null) { int z = 0; while (z < d.length && d[z] != 0) z++; r.add(C_ICC, "Perfil de color (iCCP)", new String(d, 0, z, StandardCharsets.ISO_8859_1) + " · " + size + " bytes comprimidos", NORMAL); } break;
                case "pHYs": if (d != null && d.length >= 9) r.add(C_TECH, "Resolución física", be32(d, 0) + "×" + be32(d, 4) + (d[8] == 1 ? " px/m" : ""), NORMAL); break;
                case "gAMA": case "cHRM": case "sRGB": case "sBIT": case "bKGD": case "PLTE": case "tRNS": case "sPLT": case "hIST":
                    r.add(C_TECH, type, size + " bytes", NORMAL); break;
                case "acTL": r.add(C_TECH, "Animación (APNG)", "contiene fotogramas animados", NORMAL); break;
                case "IDAT": case "IEND": case "fcTL": case "fdAT": break;
                default: r.add(C_HID, "Fragmento " + type, size + " bytes" + (Character.isLowerCase(type.charAt(0)) ? " (auxiliar)" : ""), IDENT);
            }
            if (type.equals("IEND")) { ended = true; pos += 12 + size; break; }
            pos += 12 + size;
        }
        if (ended && len - pos > 0) r.add(C_HID, "Datos tras el fin del PNG", (len - pos) + " bytes", IDENT);
    }

    private static int be32(byte[] d, int i) { return ((d[i] & 0xFF) << 24) | ((d[i + 1] & 0xFF) << 16) | ((d[i + 2] & 0xFF) << 8) | (d[i + 3] & 0xFF); }

    private static void pngText(Result r, byte[] d, boolean z) {
        int k = 0;
        while (k < d.length && d[k] != 0) k++;
        String key = new String(d, 0, k, StandardCharsets.ISO_8859_1), val;
        if (z) {
            val = inflate(d, k + 2, d.length - k - 2);
        } else val = new String(d, Math.min(k + 1, d.length), Math.max(0, d.length - k - 1), StandardCharsets.ISO_8859_1);
        pngKeyword(r, key, val.length() > 300 ? val.substring(0, 300) + "…" : val);
    }

    private static void pngKeyword(Result r, String key, String val) {
        if (key.equals("XML:com.adobe.xmp")) { xmp(val, r, "XMP"); return; }
        String l = key.toLowerCase(Locale.ROOT);
        if (l.equals("software")) r.add(C_SOFT, "PNG · " + key, val, IDENT);
        else if (l.equals("author") || l.equals("copyright") || l.equals("description") || l.equals("title") || l.equals("creation time"))
            r.add(l.equals("creation time") ? C_DATE : C_AUTH, "PNG · " + key, val, IDENT);
        else if (l.equals("comment") || l.equals("parameters") || l.equals("prompt") || l.equals("workflow")) r.add(C_COM, "PNG · " + key, val, IDENT);
        else r.add(C_COM, "PNG · " + key, val, IDENT);
    }

    private static void pngItxt(Result r, byte[] d) {
        int k = 0;
        while (k < d.length && d[k] != 0) k++;
        String key = new String(d, 0, k, StandardCharsets.ISO_8859_1);
        if (k + 3 >= d.length) return;
        boolean compressed = d[k + 1] == 1;
        int p = k + 3;
        while (p < d.length && d[p] != 0) p++; // language
        p++;
        while (p < d.length && d[p] != 0) p++; // translated keyword
        p++;
        if (p > d.length) return;
        String val = compressed ? inflate(d, p, d.length - p) : new String(d, p, d.length - p, StandardCharsets.UTF_8);
        pngKeyword(r, key, val.length() > 100000 ? val.substring(0, 100000) : val);
    }

    private static String inflate(byte[] d, int off, int len) {
        try {
            Inflater inf = new Inflater();
            inf.setInput(d, off, Math.max(0, len));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            while (!inf.finished() && out.size() < (1 << 20)) {
                int n = inf.inflate(b);
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                out.write(b, 0, n);
            }
            inf.end();
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "(comprimido)";
        }
    }

    // ---- WebP ----

    private static void webp(RandomAccessFile f, Result r) throws IOException {
        r.format = "WebP";
        long len = f.length(), pos = 12;
        while (pos + 8 <= len) {
            f.seek(pos);
            byte[] h = new byte[8];
            f.readFully(h);
            String type = new String(h, 0, 4, StandardCharsets.ISO_8859_1);
            long size = (h[4] & 0xFFL) | (h[5] & 0xFFL) << 8 | (h[6] & 0xFFL) << 16 | (h[7] & 0xFFL) << 24;
            if (pos + 8 + size > len) { r.add(C_HID, "Fragmento WebP dañado", type, NORMAL); break; }
            byte[] d = null;
            if (size <= (4 << 20) && (type.equals("EXIF") || type.equals("XMP ") || type.equals("ICCP") || type.equals("VP8X") || type.equals("ANIM"))) { d = new byte[(int) size]; f.readFully(d); }
            switch (type) {
                case "VP8X":
                    if (d != null && d.length >= 10) {
                        r.width = 1 + ((d[4] & 0xFF) | (d[5] & 0xFF) << 8 | (d[6] & 0xFF) << 16);
                        r.height = 1 + ((d[7] & 0xFF) | (d[8] & 0xFF) << 8 | (d[9] & 0xFF) << 16);
                        r.add(C_TECH, "VP8X", r.width + "×" + r.height + (((d[0] & 0x10) != 0) ? ", animado" : "") + (((d[0] & 0x10) == 0 && (d[0] & 0x02) != 0) ? "" : ""), NORMAL);
                    }
                    break;
                case "EXIF": if (d != null) { int o = d.length > 6 && startsWith(d, "Exif\0\0") ? 6 : 0; tiff(Tiff.parse(d, o, d.length - o), r, "EXIF"); } break;
                case "XMP ": if (d != null) xmp(new String(d, StandardCharsets.UTF_8), r, "XMP"); break;
                case "ICCP": if (d != null) r.add(C_ICC, "Perfil de color", describeIcc(d, 0), NORMAL); break;
                case "ANIM": r.add(C_TECH, "Animación", "WebP animado", NORMAL); break;
                case "VP8 ": case "VP8L": case "ALPH": case "ANMF": break;
                default: r.add(C_HID, "Fragmento " + type.trim(), size + " bytes", IDENT);
            }
            pos += 8 + size + (size & 1);
        }
    }

    // ---- GIF ----

    private static void gif(RandomAccessFile f, Result r) throws IOException {
        r.format = "GIF";
        byte[] all = new byte[(int) Math.min(f.length(), 8 << 20)];
        f.seek(0);
        f.readFully(all);
        if (all.length < 13) return;
        r.width = (all[6] & 0xFF) | (all[7] & 0xFF) << 8;
        r.height = (all[8] & 0xFF) | (all[9] & 0xFF) << 8;
        r.add(C_TECH, "Versión", new String(all, 0, 6, StandardCharsets.US_ASCII), NORMAL);
        int p = 13;
        if ((all[10] & 0x80) != 0) p += 3 * (1 << ((all[10] & 7) + 1));
        while (p < all.length) {
            int b = all[p] & 0xFF;
            if (b == 0x3B) break;
            if (b == 0x2C) {
                if (p + 10 > all.length) break;
                int packed = all[p + 9] & 0xFF;
                p += 10;
                if ((packed & 0x80) != 0) p += 3 * (1 << ((packed & 7) + 1));
                p++;
                while (p < all.length && all[p] != 0) p += (all[p] & 0xFF) + 1;
                p++;
            } else if (b == 0x21) {
                int label = all[p + 1] & 0xFF;
                p += 2;
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                String app = null;
                int first = 0;
                while (p < all.length && all[p] != 0) {
                    int sz = all[p] & 0xFF;
                    if (p + 1 + sz > all.length) { p = all.length; break; }
                    if (first == 0 && label == 0xFF) app = new String(all, p + 1, sz, StandardCharsets.ISO_8859_1);
                    else data.write(all, p + 1, sz);
                    first++;
                    p += sz + 1;
                }
                p++;
                if (label == 0xFE) r.add(C_COM, "Comentario GIF", new String(data.toByteArray(), StandardCharsets.UTF_8).trim(), IDENT);
                else if (label == 0xFF && app != null && app.startsWith("XMP Data")) xmp(new String(data.toByteArray(), StandardCharsets.UTF_8), r, "XMP");
                else if (label == 0xFF && app != null && !app.startsWith("NETSCAPE")) r.add(C_HID, "Extensión de aplicación", app.trim() + " · " + data.size() + " bytes", NORMAL);
                else if (label == 0x01) r.add(C_COM, "Texto GIF", "bloque de texto", NORMAL);
            } else break;
        }
        if (p < all.length - 1 && (all[p] & 0xFF) == 0x3B && p + 1 < f.length()) r.add(C_HID, "Datos tras el fin del GIF", (f.length() - p - 1) + " bytes", IDENT);
    }

    // ---- HEIC / AVIF ----

    private static void heif(RandomAccessFile f, Result r) throws IOException {
        r.format = "HEIC/AVIF";
        Mp4.scan(f, r);
        r.video = false;
        r.notes.add("Formato HEIC/AVIF: se listan sus cajas y se buscan EXIF y XMP, pero no se editan por dentro. Al limpiar se guarda como JPEG.");
        byte[] buf = new byte[(int) Math.min(f.length(), 4 << 20)];
        f.seek(0);
        f.readFully(buf);
        String s = new String(buf, StandardCharsets.ISO_8859_1);
        if (s.contains("Exif\0\0\0\0") || s.contains("Exif\0\0")) r.add(C_HID, "EXIF incrustado", "presente (puede incluir ubicación y dispositivo)", IDENT);
        int x = s.indexOf("<x:xmpmeta");
        if (x >= 0) { int e = s.indexOf("</x:xmpmeta>", x); if (e > x) xmp(s.substring(x, e + 12), r, "XMP"); }
    }
}
