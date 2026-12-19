package com.duck.gallery;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.CRC32;

/** Cleans and edits metadata by rewriting the file structure (no recompression unless the profile says so). No Android classes. */
final class MetaClean {
    private MetaClean() { }

    static final int LOC = 1, DEV = 2, DATE = 4, AUTH = 8, SOFT = 16, HID = 32, SERIAL = 64, ICC = 128;
    private static final int EXIF_BITS = LOC | DEV | DATE | AUTH | SOFT;

    static final class Profile {
        final String id, name, info;
        final int flags;
        final boolean reencode;
        Profile(String id, String name, int flags, boolean reencode, String info) { this.id = id; this.name = name; this.flags = flags; this.reencode = reencode; this.info = info; }
    }

    static final Profile BASIC = new Profile("basic", "Básica", LOC | AUTH | SERIAL | HID, false,
            "Quita ubicación, autor, derechos, descripción, comentarios, números de serie, XMP, IPTC y miniaturas. Conserva modelo de cámara, fechas, ajustes de toma y perfil de color.");
    static final Profile DEEP = new Profile("deep", "Profunda", LOC | DEV | DATE | AUTH | SOFT | HID, false,
            "Quita todos los metadatos del archivo: EXIF, XMP, IPTC, comentarios, miniaturas, datos tras la imagen y cajas ocultas. Conserva el perfil de color y la orientación. No toca los píxeles.");
    static final Profile EXTREME = new Profile("extreme", "Extrema", LOC | DEV | DATE | AUTH | SOFT | HID | ICC, true,
            "Vuelve a crear la imagen desde cero (nuevo archivo). Elimina también el perfil de color. Puede perder calidad en JPEG, colores de gama amplia, HDR, animaciones y fotos en movimiento.");

    static Profile custom(int flags) {
        return new Profile("custom", "Personalizada", flags, false, "Quita solo las categorías que elegiste.");
    }

    interface Reencoder { File reencode(File in, File outDir, boolean keepAlpha) throws IOException; }
    interface Checker { String check(File out, boolean video, MetaScan.Result before) ; }

    static Reencoder reencoder;
    static Checker checker;

    static final class Outcome {
        File out;
        Profile profile;
        MetaScan.Result before, after;
        final List<MetaScan.Item> removed = new ArrayList<>(), kept = new ArrayList<>(), changed = new ArrayList<>(), remaining = new ArrayList<>();
        final List<String> limits = new ArrayList<>(), actions = new ArrayList<>();
        boolean verified;
        String verifyMessage = "";
        int reduction = -1; // percent, -1 = there was nothing identifiable
    }

    static int neededFlag(MetaScan.Item i) {
        switch (i.cat) {
            case MetaScan.C_LOC: return LOC;
            case MetaScan.C_DEV: return i.key.contains("Serial") ? DEV | SERIAL : DEV;
            case MetaScan.C_DATE: return DATE;
            case MetaScan.C_AUTH: return AUTH;
            case MetaScan.C_SOFT: return SOFT;
            case MetaScan.C_ICC: return ICC;
            case MetaScan.C_XMP: case MetaScan.C_IPTC: case MetaScan.C_COM: case MetaScan.C_THUMB: case MetaScan.C_HID: return HID;
            default: return 0;
        }
    }

    static boolean isPhoto(File f) { String k = MetaScan.kind(f); return !k.equals("mp4") && !k.equals("mkv") && !k.equals("other"); }

    /** Writes a cleaned copy of `in` into `outDir` and checks it. The original is never touched. */
    static Outcome clean(File in, File outDir, Profile p) throws IOException {
        Outcome o = new Outcome();
        o.profile = p;
        outDir.mkdirs();
        o.before = MetaScan.scan(in);
        int flags = p.flags;
        // Location is often repeated in XMP/IPTC: if it is there, those blocks must go too or the place would survive.
        if ((flags & LOC) != 0 && (flags & HID) == 0) {
            for (MetaScan.Item i : o.before.items)
                if ((i.cat.equals(MetaScan.C_XMP) || i.cat.equals(MetaScan.C_IPTC)) || (i.cat.equals(MetaScan.C_LOC) && (i.key.startsWith("XMP") || i.key.startsWith("IPTC")))) {
                    flags |= HID;
                    o.limits.add("También se quitaron XMP e IPTC porque repiten la ubicación y otros datos.");
                    break;
                }
        }
        String kind = MetaScan.kind(in);
        String sniff = o.before.format;
        File out;
        boolean reenc = p.reencode;
        if (sniff.startsWith("JPEG")) kind = "jpeg"; else if (sniff.startsWith("PNG")) kind = "png"; else if (sniff.startsWith("WebP")) kind = "webp";
        else if (sniff.startsWith("GIF")) kind = "gif"; else if (o.before.video) kind = "mp4";
        if (kind.equals("heif") || kind.equals("other") && !o.before.video) reenc = true;
        if (kind.equals("mkv") ) throw new IOException("Este tipo de video no se puede limpiar sin recodificar");
        if (reenc && !kind.equals("mp4")) {
            if (reencoder == null) throw new IOException("No hay recodificador disponible");
            boolean alpha = kind.equals("png") || kind.equals("webp") || kind.equals("gif");
            out = reencoder.reencode(in, outDir, alpha);
            o.actions.add("La imagen se volvió a crear desde cero");
            if (kind.equals("gif")) o.limits.add("Los GIF animados se convierten en una imagen fija.");
            if (kind.equals("jpeg")) o.limits.add("Se volvió a comprimir el JPEG: puede perder algo de calidad.");
            if (kind.equals("heif")) o.limits.add("HEIC/AVIF se guarda como JPEG.");
            o.limits.add("Se pierde el perfil de color original (los colores pueden verse algo distintos) y cualquier video o capa incrustada.");
        } else {
            out = Util_unique(outDir, in.getName());
            switch (kind) {
                case "jpeg": jpeg(in, out, flags, o); break;
                case "png": png(in, out, flags, o); break;
                case "webp": webp(in, out, flags, o); break;
                case "gif": gif(in, out, flags, o); break;
                case "mp4": {
                    copy(in, out);
                    int mf = (flags & LOC) | (flags & DEV) | (flags & DATE) | (flags & AUTH) | (flags & SOFT) | (flags & HID);
                    for (String a : Mp4.clean(out, mf)) o.actions.add("Quitado: " + a);
                    o.limits.add("El video no se recodifica: imagen y sonido quedan idénticos. Los datos por fotograma de pistas de metadatos (GPS continuo, sensores) siguen en el archivo si existen.");
                    break;
                }
                default: copy(in, out); o.limits.add("Este formato no tiene metadatos que se puedan quitar de forma segura.");
            }
        }
        o.out = out;
        o.after = MetaScan.scan(out);
        compare(o, flags);
        if (checker != null) {
            String bad = checker.check(out, o.after.video, o.before);
            o.verified = bad == null;
            o.verifyMessage = bad == null ? "El archivo limpio se abre correctamente." : bad;
            if (bad != null) { out.delete(); throw new IOException("Verificación fallida: " + bad); }
        } else { o.verified = true; o.verifyMessage = "Estructura comprobada."; }
        return o;
    }

    private static File Util_unique(File dir, String name) {
        File f = new File(dir, name);
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; f.exists(); i++) f = new File(dir, base + " (" + i + ")" + ext);
        return f;
    }

    static void compare(Outcome o, int flags) {
        Map<String, MetaScan.Item> after = new HashMap<>(), afterKey = new HashMap<>();
        for (MetaScan.Item i : o.after.items) { after.put(i.sig(), i); afterKey.put(i.cat + "|" + i.key, i); }
        for (MetaScan.Item i : o.before.items) {
            if (after.containsKey(i.sig())) o.kept.add(i);
            else if (afterKey.containsKey(i.cat + "|" + i.key)) o.changed.add(i);
            else o.removed.add(i);
        }
        for (MetaScan.Item i : o.after.items) {
            if (i.risk == 0) continue;
            int need = neededFlag(i);
            if (need != 0 && (flags & need & ~SERIAL) != 0 && (need & SERIAL) == 0 || (need & SERIAL) != 0 && (flags & SERIAL) != 0) o.remaining.add(i);
        }
        int b = o.before.identifiable(), a = o.after.identifiable();
        o.reduction = b == 0 ? -1 : (int) Math.round(100.0 * (b - Math.min(a, b)) / b);
    }

    // ---- helpers ----

    static void copy(File in, File out) throws IOException {
        try (InputStream i = new FileInputStream(in); OutputStream o = new BufferedOutputStream(new FileOutputStream(out), 1 << 16)) {
            byte[] b = new byte[1 << 16];
            for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
        }
    }

    private static void copyRange(RandomAccessFile f, long from, long to, OutputStream o) throws IOException {
        f.seek(from);
        byte[] b = new byte[1 << 16];
        for (long p = from; p < to; ) {
            int n = f.read(b, 0, (int) Math.min(b.length, to - p));
            if (n <= 0) throw new EOFException();
            o.write(b, 0, n);
            p += n;
        }
    }

    private static Tiff.Keep exifKeep(int flags, boolean orientationOnly) {
        return e -> {
            if (e.ifd == Tiff.IFD0 && e.tag == 0x0112) return true;
            if (orientationOnly) return false;
            int cat = Tiff.category(e);
            return (cat & flags & (LOC | DEV | DATE | AUTH | SOFT | SERIAL)) == 0;
        };
    }

    /** New EXIF payload (TIFF bytes) for the flags, or null if nothing survives. */
    private static byte[] exifFor(byte[] d, int off, int len, int flags) {
        Tiff t = Tiff.parse(d, off, len);
        if (t == null) return null;
        boolean wipe = (flags & EXIF_BITS) == EXIF_BITS;
        return t.build(exifKeep(flags, wipe), null);
    }

    // ---- JPEG ----

    private static void jpeg(File in, File out, int flags, Outcome o) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(in, "r"); OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 1 << 16)) {
            long[] eoi = new long[1];
            List<MetaScan.Seg> segs = MetaScan.jpegIndex(f, eoi);
            os.write(0xFF); os.write(0xD8);
            int dropped = 0;
            for (MetaScan.Seg s : segs) {
                int m = s.marker;
                if (m == 0xD8) continue;
                if (m == 0xD9) { os.write(0xFF); os.write(0xD9); continue; }
                boolean isApp = m >= 0xE0 && m <= 0xEF;
                if (!isApp && m != 0xFE) { copyRange(f, s.start, s.end, os); continue; }
                byte[] p = new byte[(int) (s.end - s.start - 4)];
                f.seek(s.start + 4);
                f.readFully(p);
                String head = new String(p, 0, Math.min(p.length, 32), StandardCharsets.ISO_8859_1);
                byte[] repl = null;
                boolean keep = true;
                if (m == 0xFE) keep = (flags & HID) == 0;
                else if (m == 0xE0 && head.startsWith("JFIF")) {
                    if ((flags & HID) != 0 && p.length > 14 && p[12] != 0) { repl = Arrays.copyOf(p, 14); repl[12] = 0; repl[13] = 0; o.actions.add("Quitada la miniatura JFIF"); }
                } else if (m == 0xE0) keep = (flags & HID) == 0;
                else if (m == 0xE1 && head.startsWith("Exif\0\0")) {
                    byte[] t = exifFor(p, 6, p.length - 6, flags);
                    if (t == null) keep = false;
                    else {
                        repl = new byte[6 + t.length];
                        System.arraycopy(p, 0, repl, 0, 6);
                        System.arraycopy(t, 0, repl, 6, t.length);
                        o.actions.add("EXIF reconstruido con solo lo que conservas");
                    }
                    if (keep == false) o.actions.add("EXIF eliminado");
                } else if (m == 0xE1) keep = (flags & HID) == 0; // XMP and any other APP1
                else if (m == 0xE2 && head.startsWith("ICC_PROFILE")) keep = (flags & ICC) == 0;
                else if (m == 0xEE && head.startsWith("Adobe")) keep = true; // colour transform, needed to show the picture
                else keep = (flags & HID) == 0; // IPTC, MPF, vendor blocks
                if (!keep) { dropped++; continue; }
                if (repl != null) p = repl;
                int l = p.length + 2;
                if (l > 0xFFFF) { dropped++; continue; }
                os.write(0xFF); os.write(m); os.write(l >> 8); os.write(l);
                os.write(p, 0, p.length);
            }
            if ((flags & HID) == 0 && f.length() > eoi[0]) copyRange(f, eoi[0], f.length(), os);
            else if (f.length() > eoi[0]) o.actions.add("Quitados " + (f.length() - eoi[0]) + " bytes tras la imagen");
            if (dropped > 0) o.actions.add("Quitados " + dropped + " bloques de metadatos");
            if ((flags & HID) != 0 && o.before.items.toString().contains("video incrustado"))
                o.limits.add("La foto en movimiento perdió su video incrustado.");
        }
    }

    // ---- PNG ----

    private static void png(File in, File out, int flags, Outcome o) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(in, "r"); OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 1 << 16)) {
            byte[] sig = new byte[8];
            f.readFully(sig);
            os.write(sig);
            long len = f.length(), pos = 8;
            Set<String> known = new HashSet<>(Arrays.asList("IHDR", "PLTE", "IDAT", "IEND", "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "sBIT", "bKGD", "hIST", "pHYs", "sPLT", "acTL", "fcTL", "fdAT", "oFFs", "pCAL", "sCAL", "sTER", "gIFg", "gIFx", "vpAg"));
            int dropped = 0;
            boolean ended = false;
            while (pos + 12 <= len && !ended) {
                f.seek(pos);
                byte[] h = new byte[8];
                f.readFully(h);
                long size = ((h[0] & 0xFFL) << 24) | ((h[1] & 0xFFL) << 16) | ((h[2] & 0xFFL) << 8) | (h[3] & 0xFFL);
                String type = new String(h, 4, 4, StandardCharsets.ISO_8859_1);
                if (pos + 12 + size > len) break;
                boolean keep = true;
                byte[] repl = null;
                switch (type) {
                    case "tEXt": case "zTXt": case "iTXt": keep = (flags & HID) == 0; break;
                    case "tIME": keep = (flags & DATE) == 0; break;
                    case "iCCP": keep = (flags & ICC) == 0; break;
                    case "eXIf": {
                        byte[] d = new byte[(int) size];
                        f.readFully(d);
                        byte[] t = exifFor(d, 0, d.length, flags);
                        if (t == null) keep = false; else repl = t;
                        break;
                    }
                    default: if (!known.contains(type)) keep = (flags & HID) == 0;
                }
                if (type.equals("IEND")) ended = true;
                if (keep && repl == null) copyRange(f, pos, pos + 12 + size, os);
                else if (keep) chunk(os, type, repl);
                else dropped++;
                pos += 12 + size;
            }
            if ((flags & HID) == 0 && pos < len) copyRange(f, pos, len, os);
            else if (pos < len) o.actions.add("Quitados " + (len - pos) + " bytes tras el fin del PNG");
            if (dropped > 0) o.actions.add("Quitados " + dropped + " fragmentos de metadatos");
        }
    }

    private static void chunk(OutputStream os, String type, byte[] data) throws IOException {
        byte[] t = type.getBytes(StandardCharsets.ISO_8859_1);
        os.write(new byte[]{(byte) (data.length >>> 24), (byte) (data.length >> 16), (byte) (data.length >> 8), (byte) data.length});
        os.write(t);
        os.write(data);
        CRC32 c = new CRC32();
        c.update(t);
        c.update(data);
        long v = c.getValue();
        os.write(new byte[]{(byte) (v >>> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v});
    }

    // ---- WebP ----

    private static void webp(File in, File out, int flags, Outcome o) throws IOException {
        long len = in.length();
        if (len > 64L << 20) throw new IOException("Archivo demasiado grande para limpiar en memoria");
        byte[] d = new byte[(int) len];
        try (DataInputStream i = new DataInputStream(new FileInputStream(in))) { i.readFully(d); }
        ByteArrayOutputStream body = new ByteArrayOutputStream(d.length);
        int p = 12, dropped = 0;
        boolean exifKept = false;
        int vp8xAt = -1;
        while (p + 8 <= d.length) {
            String type = new String(d, p, 4, StandardCharsets.ISO_8859_1);
            long size = (d[p + 4] & 0xFFL) | (d[p + 5] & 0xFFL) << 8 | (d[p + 6] & 0xFFL) << 16 | (d[p + 7] & 0xFFL) << 24;
            int end = (int) Math.min(d.length, p + 8 + size + (size & 1));
            if (p + 8 + size > d.length) break;
            boolean keep = true;
            byte[] repl = null;
            if (type.equals("EXIF")) {
                int off = size > 6 && d[p + 8] == 'E' && d[p + 9] == 'x' ? 6 : 0;
                byte[] t = exifFor(d, p + 8 + off, (int) size - off, flags);
                if (t == null) keep = false; else { repl = t; exifKept = true; }
            } else if (type.equals("XMP ")) keep = (flags & HID) == 0;
            else if (type.equals("ICCP")) keep = (flags & ICC) == 0;
            else if (!Arrays.asList("VP8 ", "VP8L", "VP8X", "ALPH", "ANIM", "ANMF").contains(type)) keep = (flags & HID) == 0;
            if (keep) {
                if (type.equals("VP8X")) vp8xAt = body.size();
                if (repl != null) {
                    body.write(type.getBytes(StandardCharsets.ISO_8859_1));
                    int n = repl.length;
                    body.write(new byte[]{(byte) n, (byte) (n >> 8), (byte) (n >> 16), (byte) (n >>> 24)});
                    body.write(repl);
                    if ((n & 1) != 0) body.write(0);
                } else body.write(d, p, end - p);
            } else dropped++;
            p = end;
        }
        byte[] b = body.toByteArray();
        if (vp8xAt >= 0 && vp8xAt + 9 <= b.length) {
            int fl = b[vp8xAt + 8];
            if ((flags & ICC) != 0) fl &= ~0x20;
            if ((flags & HID) != 0) fl &= ~0x04;
            if (!exifKept) fl &= ~0x08;
            b[vp8xAt + 8] = (byte) fl;
        }
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out))) {
            int size = 4 + b.length;
            os.write(d, 0, 4);
            os.write(new byte[]{(byte) size, (byte) (size >> 8), (byte) (size >> 16), (byte) (size >>> 24)});
            os.write(d, 8, 4);
            os.write(b);
        }
        if (dropped > 0) o.actions.add("Quitados " + dropped + " fragmentos de metadatos");
    }

    // ---- GIF ----

    private static void gif(File in, File out, int flags, Outcome o) throws IOException {
        if ((flags & HID) == 0) { copy(in, out); o.limits.add("En GIF solo hay comentarios y extensiones: se quitan con la categoría «Ocultos»."); return; }
        long len = in.length();
        if (len > 64L << 20) throw new IOException("Archivo demasiado grande para limpiar en memoria");
        byte[] d = new byte[(int) len];
        try (DataInputStream i = new DataInputStream(new FileInputStream(in))) { i.readFully(d); }
        ByteArrayOutputStream os = new ByteArrayOutputStream(d.length);
        int p = 13;
        if ((d[10] & 0x80) != 0) p += 3 * (1 << ((d[10] & 7) + 1));
        os.write(d, 0, p);
        int dropped = 0;
        while (p < d.length) {
            int b = d[p] & 0xFF;
            if (b == 0x3B) { os.write(0x3B); p++; break; }
            int start = p;
            if (b == 0x2C) {
                int packed = d[p + 9] & 0xFF;
                p += 10;
                if ((packed & 0x80) != 0) p += 3 * (1 << ((packed & 7) + 1));
                p++;
                while (p < d.length && d[p] != 0) p += (d[p] & 0xFF) + 1;
                p++;
                os.write(d, start, Math.min(p, d.length) - start);
            } else if (b == 0x21) {
                int label = d[p + 1] & 0xFF;
                String app = label == 0xFF && p + 14 < d.length ? new String(d, p + 3, 11, StandardCharsets.ISO_8859_1) : "";
                p += 2;
                while (p < d.length && d[p] != 0) p += (d[p] & 0xFF) + 1;
                p++;
                p = Math.min(p, d.length);
                boolean keep = label == 0xF9 || (label == 0xFF && (app.startsWith("NETSCAPE") || app.startsWith("ANIMEXTS")));
                if (keep) os.write(d, start, p - start); else dropped++;
            } else break;
        }
        try (OutputStream f = new FileOutputStream(out)) { f.write(os.toByteArray()); }
        if (dropped > 0) o.actions.add("Quitados " + dropped + " bloques (comentarios y extensiones)");
    }

    // ---- Editing (JPEG) ----

    static final class Edits {
        final Map<String, String> text = new LinkedHashMap<>(); // description, make, model, software, artist, copyright, comment, date
        boolean clearGps;
        Double lat, lon;
    }

    /** Writes a copy with the changed fields. Empty text removes the field. Other metadata stays as it was. */
    static void edit(File in, File out, Edits e) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(in, "r"); OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 1 << 16)) {
            long[] eoi = new long[1];
            List<MetaScan.Seg> segs = MetaScan.jpegIndex(f, eoi);
            if (segs.isEmpty() || segs.get(0).marker != 0xD8) throw new IOException("Solo se pueden editar archivos JPEG");
            Tiff t = null;
            MetaScan.Seg exifSeg = null;
            for (MetaScan.Seg s : segs) if (s.marker == 0xE1) {
                byte[] p = new byte[(int) (s.end - s.start - 4)];
                f.seek(s.start + 4);
                f.readFully(p);
                if (p.length > 6 && p[0] == 'E' && p[1] == 'x' && p[2] == 'i' && p[3] == 'f') {
                    t = Tiff.parse(p, 6, p.length - 6);
                    exifSeg = s;
                    break;
                }
            }
            if (t == null) t = Tiff.empty(false);
            List<Tiff.Entry> extra = new ArrayList<>();
            Set<String> del = new HashSet<>();
            String[][] map = {{"description", "0:270"}, {"make", "0:271"}, {"model", "0:272"}, {"software", "0:305"}, {"artist", "0:315"}, {"copyright", "0:33432"}};
            for (String[] m : map) {
                if (!e.text.containsKey(m[0])) continue;
                int tag = Integer.parseInt(m[1].substring(2));
                String v = e.text.get(m[0]);
                if (v.isEmpty()) del.add("0:" + tag); else extra.add(t.makeAscii(Tiff.IFD0, tag, v));
            }
            if (e.text.containsKey("comment")) {
                String v = e.text.get("comment");
                if (v.isEmpty()) del.add("2:37510"); else extra.add(t.makeUserComment(v));
            }
            if (e.text.containsKey("date")) {
                String v = e.text.get("date");
                if (v.isEmpty()) { del.add("0:306"); del.add("2:36867"); del.add("2:36868"); }
                else {
                    extra.add(t.makeAscii(Tiff.IFD0, 0x0132, v));
                    extra.add(t.makeAscii(Tiff.EXIF, 0x9003, v));
                    extra.add(t.makeAscii(Tiff.EXIF, 0x9004, v));
                }
            }
            if (e.clearGps) for (Tiff.Entry x : t.entries) if (x.ifd == Tiff.GPS) del.add("3:" + x.tag);
            if (e.lat != null && e.lon != null) {
                Tiff.Entry ver = new Tiff.Entry();
                ver.ifd = Tiff.GPS; ver.tag = 0; ver.type = 1; ver.count = 4; ver.data = new byte[]{2, 3, 0, 0};
                extra.add(ver);
                extra.add(t.makeAscii(Tiff.GPS, 1, e.lat >= 0 ? "N" : "S"));
                extra.add(t.makeRationals(Tiff.GPS, 2, dms(Math.abs(e.lat)), false));
                extra.add(t.makeAscii(Tiff.GPS, 3, e.lon >= 0 ? "E" : "W"));
                extra.add(t.makeRationals(Tiff.GPS, 4, dms(Math.abs(e.lon)), false));
                for (Tiff.Entry x : t.entries) if (x.ifd == Tiff.GPS && x.tag > 4) del.add("3:" + x.tag);
            }
            final Set<String> deleted = del;
            byte[] tiff = t.build(x -> !deleted.contains(x.ifd + ":" + x.tag) || isExtra(extra, x), extra);
            byte[] seg = null;
            if (tiff != null) {
                seg = new byte[6 + tiff.length];
                System.arraycopy(new byte[]{'E', 'x', 'i', 'f', 0, 0}, 0, seg, 0, 6);
                System.arraycopy(tiff, 0, seg, 6, tiff.length);
                if (seg.length + 2 > 0xFFFF) throw new IOException("Los metadatos son demasiado grandes");
            }
            os.write(0xFF); os.write(0xD8);
            boolean placed = false;
            for (MetaScan.Seg s : segs) {
                if (s.marker == 0xD8) continue;
                if (s == exifSeg) {
                    if (seg != null) writeApp1(os, seg);
                    placed = true;
                    continue;
                }
                // with no EXIF before, the new block goes right after JFIF (or first)
                if (!placed && exifSeg == null && seg != null && s.marker != 0xE0) { writeApp1(os, seg); placed = true; }
                copyRange(f, s.start, s.end, os);
            }
            if (f.length() > eoi[0]) copyRange(f, eoi[0], f.length(), os);
        }
    }

    private static boolean isExtra(List<Tiff.Entry> extra, Tiff.Entry x) {
        for (Tiff.Entry e : extra) if (e == x) return true;
        return false;
    }

    private static void writeApp1(OutputStream os, byte[] seg) throws IOException {
        int l = seg.length + 2;
        os.write(0xFF); os.write(0xE1); os.write(l >> 8); os.write(l);
        os.write(seg);
    }

    private static double[] dms(double v) {
        double deg = Math.floor(v), min = Math.floor((v - deg) * 60), sec = (v - deg - min / 60) * 3600;
        return new double[]{deg, min, Math.round(sec * 1000) / 1000.0};
    }
}
