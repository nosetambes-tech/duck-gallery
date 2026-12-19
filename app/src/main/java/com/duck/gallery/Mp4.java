package com.duck.gallery;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.*;

/** Box (atom) reader and cleaner for MP4, MOV, 3GP, HEIC and AVIF. Cleaning never moves data: boxes become "free" space. */
final class Mp4 {
    private Mp4() { }

    static final int LOC = 1, DEV = 2, DATE = 4, AUTH = 8, SOFT = 16, HID = 32;

    private static final class Box {
        long start, end, payload;
        String type;
        String path;
    }

    private static final Set<String> CONTAINERS = new HashSet<>(Arrays.asList("moov", "trak", "mdia", "minf", "stbl", "udta", "edts", "dinf"));

    private static String fourcc(byte[] b, int o) {
        char[] c = new char[4];
        for (int i = 0; i < 4; i++) c[i] = (char) (b[o + i] & 0xFF);
        return new String(c);
    }

    private static List<Box> children(RandomAccessFile f, long start, long end, String path) throws IOException {
        List<Box> out = new ArrayList<>();
        long pos = start;
        byte[] h = new byte[16];
        while (pos + 8 <= end) {
            f.seek(pos);
            f.readFully(h, 0, 8);
            long size = ((h[0] & 0xFFL) << 24) | ((h[1] & 0xFFL) << 16) | ((h[2] & 0xFFL) << 8) | (h[3] & 0xFFL);
            String type = fourcc(h, 4);
            long head = 8;
            if (size == 1) {
                if (pos + 16 > end) break;
                f.readFully(h, 8, 8);
                size = 0;
                for (int i = 0; i < 8; i++) size = size << 8 | (h[8 + i] & 0xFF);
                head = 16;
            } else if (size == 0) size = end - pos;
            if (size < head || pos + size > end) break;
            Box b = new Box();
            b.start = pos; b.end = pos + size; b.payload = pos + head; b.type = type; b.path = path + "/" + type;
            out.add(b);
            pos += size;
        }
        return out;
    }

    private static byte[] read(RandomAccessFile f, long from, long to, int max) throws IOException {
        int n = (int) Math.max(0, Math.min(max, to - from));
        byte[] b = new byte[n];
        f.seek(from);
        f.readFully(b);
        return b;
    }

    private static long u(byte[] b, int o, int n) {
        long v = 0;
        for (int i = 0; i < n; i++) v = v << 8 | (b[o + i] & 0xFF);
        return v;
    }

    static String date(long sec1904) {
        if (sec1904 <= 0) return null;
        long ms = (sec1904 - 2082844800L) * 1000L;
        if (ms < 0 || ms > 4102444800000L) return null;
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    private static final Pattern ISO6709 = Pattern.compile("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)?");

    /** Category of an item inside udta or ilst (by its four letters or its mdta key). */
    static int classify(String t) {
        String l = t.toLowerCase(Locale.ROOT);
        if (t.equals("\u00A9xyz") || t.equals("loci") || l.contains("location") || l.contains("gps")) return LOC;
        if (t.equals("\u00A9mak") || t.equals("\u00A9mod") || l.endsWith(".make") || l.endsWith(".model") || t.equals("\u00A9dev")) return DEV;
        if (t.equals("\u00A9day") || l.contains("creation") || l.contains("date")) return DATE;
        if (t.equals("\u00A9swr") || t.equals("\u00A9too") || t.equals("\u00A9enc") || l.contains("software") || l.contains("version")) return SOFT;
        if (t.equals("\u00A9nam") || t.equals("\u00A9cmt") || t.equals("\u00A9ART") || t.equals("\u00A9des") || t.equals("\u00A9alb")
                || t.equals("\u00A9aut") || t.equals("cprt") || t.equals("\u00A9cpy") || t.equals("auth") || t.equals("titl") || t.equals("dscp")
                || l.contains("author") || l.contains("title") || l.contains("comment") || l.contains("artist")) return AUTH;
        return HID;
    }

    // ---- Scan ----

    static void scan(RandomAccessFile f, MetaScan.Result r) throws IOException {
        long len = f.length();
        r.format = "MP4/MOV";
        List<Box> top = children(f, 0, len, "");
        long validEnd = 0;
        int trackNo = 0;
        for (Box b : top) {
            validEnd = b.end;
            switch (b.type) {
                case "ftyp": {
                    byte[] p = read(f, b.payload, b.end, 64);
                    if (p.length >= 8) {
                        String brand = fourcc(p, 0).trim();
                        StringBuilder compat = new StringBuilder();
                        for (int i = 8; i + 4 <= p.length; i += 4) compat.append(compat.length() > 0 ? ", " : "").append(fourcc(p, i).trim());
                        r.format = brand.equals("qt") ? "QuickTime MOV" : brand.startsWith("hei") || brand.startsWith("mif") ? "HEIC" : brand.startsWith("avi") ? "AVIF" : "MP4 (" + brand + ")";
                        r.add(MetaScan.C_TECH, "Tipo de archivo (ftyp)", brand + (compat.length() > 0 ? " · compatible con " + compat : ""), MetaScan.NORMAL);
                    }
                    break;
                }
                case "moov": moov(f, b, r); break;
                case "meta": meta(f, b, r, "meta"); break;
                case "uuid": {
                    byte[] p = read(f, b.payload, b.end, 16);
                    StringBuilder hex = new StringBuilder();
                    for (int i = 0; i < Math.min(16, p.length); i++) hex.append(String.format("%02x", p[i]));
                    String note = "";
                    if (hex.toString().startsWith("be7acfcb97a942e89c71999491e3afac")) {
                        note = " · XMP";
                        byte[] x = read(f, b.payload + 16, b.end, 1 << 20);
                        MetaScan.xmp(new String(x, StandardCharsets.UTF_8), r, "XMP");
                    }
                    r.add(MetaScan.C_HID, "Caja uuid", hex + " · " + (b.end - b.start) + " bytes" + note, MetaScan.IDENT);
                    break;
                }
                case "free": case "skip": case "wide":
                    if (b.end - b.start > 8) r.add(MetaScan.C_HID, "Espacio libre (" + b.type + ")", (b.end - b.start) + " bytes (puede contener restos)", MetaScan.NORMAL);
                    break;
                case "mdat": case "moof": case "mfra": case "sidx": case "styp": break;
                default: r.add(MetaScan.C_HID, "Caja " + b.type.replace('\u00A9', '©'), (b.end - b.start) + " bytes", MetaScan.NORMAL);
            }
        }
        for (Box b : top) if (b.type.equals("mdat")) {
            long at = findSignature(f, b, false);
            if (at >= 0) {
                byte[] t = read(f, at, Math.min(b.end, at + 160), 160);
                int n = 0;
                while (n < t.length && t[n] != 0) n++;
                r.add(MetaScan.C_SOFT, "Firma del codificador en el video", new String(t, 0, n, StandardCharsets.ISO_8859_1).replaceAll("\\s+", " ").trim(), MetaScan.IDENT);
            }
            break;
        }
        if (len - validEnd > 0) r.add(MetaScan.C_HID, "Datos tras la última caja", (len - validEnd) + " bytes" + (tail(f, len).contains("SEFT") ? " · bloque Samsung (SEF)" : ""), MetaScan.IDENT);
    }

    /** Offset of an encoder text (x264, x265…) written inside the video stream as an SEI message, or -1. */
    private static long findSignature(RandomAccessFile f, Box mdat, boolean onlySei) throws IOException {
        byte[] w = read(f, mdat.payload, mdat.end, 1 << 16);
        String s = new String(w, StandardCharsets.ISO_8859_1);
        for (String k : new String[]{"x264 - core", "x265 (build", "x265 - H.265", "Lavc"}) {
            if (onlySei && k.equals("Lavc")) continue; // inside the audio or video data: reported, never rewritten
            int i = s.indexOf(k);
            if (k.equals("Lavc") && (i < 0 || i + 4 >= s.length() || !Character.isDigit(s.charAt(i + 4)))) continue;
            if (i >= 0) return mdat.payload + i;
        }
        return -1;
    }

    private static String tail(RandomAccessFile f, long len) throws IOException {
        return new String(read(f, Math.max(0, len - 512), len, 512), StandardCharsets.ISO_8859_1);
    }

    private static int trackCounter;

    private static void moov(RandomAccessFile f, Box moov, MetaScan.Result r) throws IOException {
        trackCounter = 0;
        for (Box b : children(f, moov.payload, moov.end, "/moov")) {
            switch (b.type) {
                case "mvhd": {
                    byte[] p = read(f, b.payload, b.end, 40);
                    if (p.length < 20) break;
                    boolean v1 = p[0] == 1;
                    long c = v1 ? u(p, 4, 8) : u(p, 4, 4), m = v1 ? u(p, 12, 8) : u(p, 8, 4);
                    long ts = v1 ? u(p, 20, 4) : u(p, 12, 4), du = v1 ? u(p, 24, 8) : u(p, 16, 4);
                    String dc = date(c), dm = date(m);
                    if (dc != null) r.add(MetaScan.C_DATE, "Fecha de creación (mvhd)", dc, MetaScan.IDENT);
                    if (dm != null) r.add(MetaScan.C_DATE, "Fecha de modificación (mvhd)", dm, MetaScan.IDENT);
                    if (ts > 0) r.add(MetaScan.C_TECH, "Duración", String.format(Locale.US, "%.1f s", (double) du / ts), MetaScan.NORMAL);
                    break;
                }
                case "trak": trackCounter++; track(f, b, r, trackCounter); break;
                case "udta": udta(f, b, r); break;
                case "meta": meta(f, b, r, "moov/meta"); break;
                default: break;
            }
        }
    }

    private static void track(RandomAccessFile f, Box trak, MetaScan.Result r, int no) throws IOException {
        String handler = "?";
        for (Box b : children(f, trak.payload, trak.end, "/trak")) {
            if (b.type.equals("tkhd")) {
                byte[] p = read(f, b.payload, b.end, 100);
                boolean v1 = p.length > 0 && p[0] == 1;
                int base = v1 ? 88 : 76;
                if (p.length >= base + 8) {
                    long w = u(p, base, 4) >> 16, h = u(p, base + 4, 4) >> 16;
                    if (w > 0 && h > 0 && r.width == 0) { r.width = (int) w; r.height = (int) h; }
                }
                long c = p.length > 8 ? (v1 ? u(p, 4, 8) : u(p, 4, 4)) : 0;
                String dc = date(c);
                if (dc != null) r.add(MetaScan.C_DATE, "Pista " + no + " · creación (tkhd)", dc, MetaScan.IDENT);
            } else if (b.type.equals("mdia")) {
                for (Box m : children(f, b.payload, b.end, "/mdia")) {
                    if (m.type.equals("hdlr")) {
                        byte[] p = read(f, m.payload, m.end, 200);
                        if (p.length >= 24) {
                            handler = fourcc(p, 8);
                            String name = MetaScan.text(p, 24, p.length - 24);
                            r.add(MetaScan.C_TECH, "Pista " + no + " · tipo", handler.equals("vide") ? "video" : handler.equals("soun") ? "audio" : handler.equals("text") || handler.equals("sbtl") ? "texto/subtítulos" : handler.equals("meta") || handler.equals("mett") ? "metadatos (" + handler + ")" : handler, MetaScan.NORMAL);
                            if (!name.isEmpty()) r.add(MetaScan.C_SOFT, "Pista " + no + " · nombre del manejador", name, MetaScan.IDENT);
                            if (handler.equals("meta") || handler.equals("mett") || handler.equals("camm") || handler.equals("gpmd"))
                                r.add(MetaScan.C_HID, "Pista " + no + " · pista de metadatos", "datos por fotograma (" + handler + "); pueden incluir GPS o sensores", MetaScan.IDENT);
                        }
                    } else if (m.type.equals("mdhd")) {
                        byte[] p = read(f, m.payload, m.end, 40);
                        if (p.length >= 24) {
                            boolean v1 = p[0] == 1;
                            long c = v1 ? u(p, 4, 8) : u(p, 4, 4);
                            String dc = date(c);
                            if (dc != null) r.add(MetaScan.C_DATE, "Pista " + no + " · creación (mdhd)", dc, MetaScan.IDENT);
                            int lang = (int) u(p, v1 ? 32 : 20, 2);
                            if (lang != 0 && lang != 0x55C4)
                                r.add(MetaScan.C_TECH, "Pista " + no + " · idioma", "" + (char) (((lang >> 10) & 31) + 0x60) + (char) (((lang >> 5) & 31) + 0x60) + (char) ((lang & 31) + 0x60), MetaScan.NORMAL);
                        }
                    } else if (m.type.equals("minf")) {
                        for (Box s : children(f, m.payload, m.end, "/minf")) if (s.type.equals("stbl"))
                            for (Box t : children(f, s.payload, s.end, "/stbl")) if (t.type.equals("stsd")) stsd(f, t, r, no, handler);
                    }
                }
            } else if (b.type.equals("udta")) udta(f, b, r);
            else if (b.type.equals("meta")) meta(f, b, r, "trak/meta");
        }
    }

    private static void stsd(RandomAccessFile f, Box stsd, MetaScan.Result r, int no, String handler) throws IOException {
        byte[] p = read(f, stsd.payload, stsd.end, 400);
        if (p.length < 16) return;
        String codec = fourcc(p, 12);
        if (handler.equals("vide") && p.length >= 8 + 8 + 42 + 32) {
            int base = 8 + 8; // version/flags+count, then entry size+type
            int nl = p[base + 42] & 0xFF;
            String enc = nl > 0 && nl <= 31 ? new String(p, base + 43, nl, StandardCharsets.ISO_8859_1).trim() : "";
            r.add(MetaScan.C_TECH, "Pista " + no + " · códec de video", codec + " " + (int) u(p, base + 24, 2) + "×" + (int) u(p, base + 26, 2), MetaScan.NORMAL);
            if (!enc.isEmpty()) r.add(MetaScan.C_SOFT, "Pista " + no + " · nombre del codificador", enc, MetaScan.IDENT);
        } else if (handler.equals("soun") && p.length >= 16 + 28) {
            int base = 16;
            r.add(MetaScan.C_TECH, "Pista " + no + " · audio", codec + " · " + (int) u(p, base + 16, 2) + " canales · " + (u(p, base + 24, 4) >> 16) + " Hz", MetaScan.NORMAL);
        } else r.add(MetaScan.C_TECH, "Pista " + no + " · formato", codec, MetaScan.NORMAL);
    }

    private static void udta(RandomAccessFile f, Box udta, MetaScan.Result r) throws IOException {
        for (Box b : children(f, udta.payload, udta.end, "/udta")) {
            if (b.type.equals("meta")) { meta(f, b, r, "udta/meta"); continue; }
            byte[] p = read(f, b.payload, b.end, 4096);
            String t = b.type;
            String pretty = t.replace('\u00A9', '©');
            int cls = classify(t);
            if (t.charAt(0) == '\u00A9' && p.length >= 4) {
                String val = MetaScan.text(p, 4, p.length - 4);
                if (t.equals("\u00A9xyz")) {
                    place(r, val, "Ubicación (©xyz)");
                } else {
                    String cat = cls == DEV ? MetaScan.C_DEV : cls == DATE ? MetaScan.C_DATE : cls == SOFT ? MetaScan.C_SOFT : cls == AUTH ? MetaScan.C_AUTH : MetaScan.C_COM;
                    r.add(cat, "Etiqueta " + pretty, val, MetaScan.IDENT);
                }
            } else if (t.equals("loci")) r.add(MetaScan.C_LOC, "Ubicación 3GPP (loci)", (b.end - b.start) + " bytes", MetaScan.LOC);
            else if (t.equals("smta") || t.equals("Xtra") || t.equals("SDLN") || t.equals("SAUT")) r.add(MetaScan.C_HID, "Datos de fabricante (" + t + ")", (b.end - b.start) + " bytes" + (t.equals("smta") ? " · Samsung" : ""), MetaScan.IDENT);
            else r.add(MetaScan.C_HID, "Caja " + pretty, (b.end - b.start) + " bytes", MetaScan.NORMAL);
        }
    }

    private static void place(MetaScan.Result r, String iso, String label) {
        Matcher m = ISO6709.matcher(iso);
        if (m.find()) {
            double lat = Double.parseDouble(m.group(1)), lon = Double.parseDouble(m.group(2));
            if (!r.hasGps()) { r.lat = lat; r.lon = lon; }
            r.add(MetaScan.C_LOC, label, String.format(Locale.US, "%.6f, %.6f", lat, lon) + (m.group(3) != null ? " · altitud " + m.group(3) + " m" : ""), MetaScan.LOC);
        } else r.add(MetaScan.C_LOC, label, iso, MetaScan.LOC);
    }

    /** `meta` may be a full box (4 extra bytes) or not; ilst items are the tags. */
    private static void meta(RandomAccessFile f, Box meta, MetaScan.Result r, String where) throws IOException {
        long start = metaStart(f, meta);
        List<Box> kids = children(f, start, meta.end, "/meta");
        List<String> keys = new ArrayList<>();
        for (Box b : kids) if (b.type.equals("keys")) {
            byte[] p = read(f, b.payload, b.end, 1 << 16);
            int n = (int) u(p, 4, 4), o = 8;
            for (int i = 0; i < n && o + 8 <= p.length; i++) {
                int sz = (int) u(p, o, 4);
                if (sz < 8 || o + sz > p.length) break;
                keys.add(new String(p, o + 8, sz - 8, StandardCharsets.UTF_8));
                o += sz;
            }
        }
        boolean any = false;
        for (Box b : kids) {
            if (b.type.equals("ilst")) {
                for (Box it : children(f, b.payload, b.end, "/ilst")) {
                    any = true;
                    String name = it.type;
                    if (keys.size() > 0) {
                        int idx = (int) u(fourBytes(it.type), 0, 4);
                        if (idx >= 1 && idx <= keys.size()) name = keys.get(idx - 1);
                    }
                    String val = "";
                    for (Box d : children(f, it.payload, it.end, "/item"))
                        if (d.type.equals("data")) { byte[] p = read(f, d.payload, d.end, 1024); if (p.length > 8) val = MetaScan.text(p, 8, p.length - 8); }
                    int cls = classify(name);
                    if (cls == LOC) place(r, val, "Ubicación (" + name.replace('\u00A9', '©') + ")");
                    else {
                        String cat = cls == DEV ? MetaScan.C_DEV : cls == DATE ? MetaScan.C_DATE : cls == SOFT ? MetaScan.C_SOFT : cls == AUTH ? MetaScan.C_AUTH : MetaScan.C_COM;
                        r.add(cat, "Etiqueta " + name.replace('\u00A9', '©'), val.isEmpty() ? (it.end - it.start) + " bytes" : val, cls == HID ? MetaScan.NORMAL : MetaScan.IDENT);
                    }
                }
            }
        }
        if (!any && kids.size() > 0) r.add(MetaScan.C_HID, "Caja meta (" + where + ")", (meta.end - meta.start) + " bytes", MetaScan.NORMAL);
    }

    private static byte[] fourBytes(String s) {
        byte[] b = new byte[4];
        for (int i = 0; i < 4 && i < s.length(); i++) b[i] = (byte) s.charAt(i);
        return b;
    }

    private static long metaStart(RandomAccessFile f, Box meta) throws IOException {
        byte[] p = read(f, meta.payload, meta.end, 12);
        if (p.length >= 12) {
            String t = fourcc(p, 8);
            long sz = u(p, 4, 4);
            if (t.matches("[a-z\\u00A9][A-Za-z0-9 \\u00A9]{3}") && sz >= 8 && p[0] == 0 && p[1] == 0 && p[2] == 0 && p[3] == 0) return meta.payload + 4;
            String t0 = fourcc(p, 4);
            if (!t0.matches("[a-zA-Z0-9\\u00A9 ]{4}")) return meta.payload + 4;
        }
        return meta.payload;
    }

    // ---- Clean ----

    /** What was removed (descriptions) from the copy. `flags` are the categories to remove. */
    static List<String> clean(File file, int flags) throws IOException {
        List<String> done = new ArrayList<>();
        try (RandomAccessFile f = new RandomAccessFile(file, "rw")) {
            long len = f.length();
            List<Box> top = children(f, 0, len, "");
            long validEnd = 0;
            for (Box b : top) {
                validEnd = b.end;
                switch (b.type) {
                    case "moov": cleanMoov(f, b, flags, done); break;
                    case "mdat":
                        if ((flags & SOFT) != 0) {
                            long at = findSignature(f, b, true);
                            if (at >= 0) {
                                byte[] t = read(f, at, Math.min(b.end, at + 2000), 2000);
                                int n = 0;
                                while (n < t.length && t[n] != 0) n++;
                                f.seek(at);
                                byte[] sp = new byte[n];
                                Arrays.fill(sp, (byte) 0x20);
                                f.write(sp);
                                done.add("firma del codificador dentro del video (" + n + " caracteres)");
                            }
                        }
                        break;
                    case "meta": if ((flags & HID) != 0) { free(f, b); done.add("meta de nivel superior"); } break;
                    case "uuid": if ((flags & HID) != 0) { free(f, b); done.add("caja uuid"); } break;
                    case "free": case "skip": case "wide": if ((flags & HID) != 0 && b.end - b.start > 8) { zero(f, b.payload, b.end); done.add("espacio libre residual"); } break;
                    default: break;
                }
            }
            if ((flags & HID) != 0 && len - validEnd > 0 && validEnd > 0) {
                f.setLength(validEnd);
                done.add((len - validEnd) + " bytes tras la última caja");
            }
        }
        return done;
    }

    private static void zero(RandomAccessFile f, long from, long to) throws IOException {
        f.seek(from);
        byte[] z = new byte[(int) Math.min(1 << 16, Math.max(1, to - from))];
        for (long p = from; p < to; p += z.length) f.write(z, 0, (int) Math.min(z.length, to - p));
    }

    /** Turns a box into free space of the same size, zeroing its content (so nothing stays in the file). */
    private static void free(RandomAccessFile f, Box b) throws IOException {
        zero(f, b.payload, b.end);
        f.seek(b.start + 4);
        f.write(new byte[]{'f', 'r', 'e', 'e'});
    }

    private static void cleanMoov(RandomAccessFile f, Box moov, int flags, List<String> done) throws IOException {
        for (Box b : children(f, moov.payload, moov.end, "/moov")) {
            if (b.type.equals("mvhd") && (flags & DATE) != 0) { if (zeroDates(f, b, 4)) done.add("fechas del video (mvhd)"); }
            else if (b.type.equals("udta")) cleanUdta(f, b, flags, done);
            else if (b.type.equals("meta")) cleanMeta(f, b, flags, done);
            else if (b.type.equals("trak")) {
                for (Box t : children(f, b.payload, b.end, "/trak")) {
                    if (t.type.equals("tkhd") && (flags & DATE) != 0) { if (zeroDates(f, t, 4)) done.add("fecha de pista (tkhd)"); }
                    else if (t.type.equals("udta")) cleanUdta(f, t, flags, done);
                    else if (t.type.equals("meta")) cleanMeta(f, t, flags, done);
                    else if (t.type.equals("mdia")) {
                        String handler = "";
                        for (Box m : children(f, t.payload, t.end, "/mdia")) {
                            if (m.type.equals("hdlr")) {
                                byte[] p = read(f, m.payload, m.end, 24);
                                if (p.length >= 12) handler = fourcc(p, 8);
                                if ((flags & SOFT) != 0 && m.end - m.payload > 24) { zero(f, m.payload + 24, m.end); done.add("nombre del manejador de pista"); }
                            } else if (m.type.equals("mdhd") && (flags & DATE) != 0) { if (zeroDates(f, m, 4)) done.add("fecha de pista (mdhd)"); }
                            else if (m.type.equals("minf") && handler.equals("vide") && (flags & SOFT) != 0) {
                                for (Box s : children(f, m.payload, m.end, "/minf")) if (s.type.equals("stbl"))
                                    for (Box st : children(f, s.payload, s.end, "/stbl")) if (st.type.equals("stsd")) {
                                        byte[] p = read(f, st.payload, st.end, 400);
                                        int base = 16;
                                        if (p.length >= base + 42 + 32 && (p[base + 42] & 0xFF) != 0) {
                                            zero(f, st.payload + base + 42, st.payload + base + 42 + 32);
                                            done.add("nombre del codificador");
                                        }
                                    }
                            }
                        }
                    }
                }
            }
        }
    }

    private static boolean zeroDates(RandomAccessFile f, Box b, int unused) throws IOException {
        byte[] p = read(f, b.payload, b.end, 24);
        if (p.length < 20) return false;
        boolean v1 = p[0] == 1;
        int n = v1 ? 16 : 8;
        boolean had = false;
        for (int i = 0; i < n; i++) if (p[4 + i] != 0) had = true;
        if (!had) return false;
        f.seek(b.payload + 4);
        f.write(new byte[n]);
        return true;
    }

    private static void cleanUdta(RandomAccessFile f, Box udta, int flags, List<String> done) throws IOException {
        for (Box b : children(f, udta.payload, udta.end, "/udta")) {
            if (b.type.equals("meta")) { cleanMeta(f, b, flags, done); continue; }
            int c = classify(b.type);
            if ((flags & c) != 0) { free(f, b); done.add("etiqueta " + b.type.replace('\u00A9', '©')); }
        }
    }

    private static void cleanMeta(RandomAccessFile f, Box meta, int flags, List<String> done) throws IOException {
        long start = metaStart(f, meta);
        List<Box> kids = children(f, start, meta.end, "/meta");
        List<String> keys = new ArrayList<>();
        for (Box b : kids) if (b.type.equals("keys")) {
            byte[] p = read(f, b.payload, b.end, 1 << 16);
            int n = (int) u(p, 4, 4), o = 8;
            for (int i = 0; i < n && o + 8 <= p.length; i++) {
                int sz = (int) u(p, o, 4);
                if (sz < 8 || o + sz > p.length) break;
                keys.add(new String(p, o + 8, sz - 8, StandardCharsets.UTF_8));
                o += sz;
            }
        }
        for (Box b : kids) if (b.type.equals("ilst")) {
            for (Box it : children(f, b.payload, b.end, "/ilst")) {
                String name = it.type;
                if (!keys.isEmpty()) {
                    int idx = (int) u(fourBytes(it.type), 0, 4);
                    if (idx >= 1 && idx <= keys.size()) name = keys.get(idx - 1);
                }
                if ((flags & classify(name)) != 0) { free(f, it); done.add("etiqueta " + name.replace('\u00A9', '©')); }
            }
        }
        // XMP or other unknown content inside meta goes with "hidden"
        if ((flags & HID) != 0) for (Box b : kids) if (!b.type.equals("hdlr") && !b.type.equals("keys") && !b.type.equals("ilst") && !b.type.equals("free")) {
            free(f, b);
            done.add("caja " + b.type + " dentro de meta");
        }
    }
}
