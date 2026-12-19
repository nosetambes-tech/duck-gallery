package com.duck.gallery;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Reads and writes the TIFF structure that holds EXIF (IFD0, Exif, GPS, Interop, thumbnail IFD). No Android classes. */
final class Tiff {
    static final int IFD0 = 0, IFD1 = 1, EXIF = 2, GPS = 3, INTEROP = 4;
    private static final int[] SIZE = {0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8};

    static final class Entry {
        int ifd, tag, type, count;
        byte[] data;
    }

    boolean le;
    final List<Entry> entries = new ArrayList<>();
    byte[] thumbnail; // JPEG bytes found through IFD1
    boolean hasMakerNote;

    private byte[] d;
    private int base;

    private int u16(int p) { return le ? (d[p] & 0xFF) | (d[p + 1] & 0xFF) << 8 : (d[p] & 0xFF) << 8 | (d[p + 1] & 0xFF); }
    private long u32(int p) {
        return le ? ((d[p] & 0xFFL) | (d[p + 1] & 0xFFL) << 8 | (d[p + 2] & 0xFFL) << 16 | (d[p + 3] & 0xFFL) << 24)
                : ((d[p] & 0xFFL) << 24 | (d[p + 1] & 0xFFL) << 16 | (d[p + 2] & 0xFFL) << 8 | (d[p + 3] & 0xFFL));
    }

    /** d[off..off+len) starts with "II" or "MM". Returns null when it is not valid TIFF. */
    static Tiff parse(byte[] d, int off, int len) {
        if (len < 8 || off < 0 || off + len > d.length) return null;
        Tiff t = new Tiff();
        t.d = d;
        t.base = off;
        if (d[off] == 'I' && d[off + 1] == 'I') t.le = true;
        else if (d[off] == 'M' && d[off + 1] == 'M') t.le = false;
        else return null;
        try {
            Set<Integer> seen = new HashSet<>();
            long first = t.u32(off + 4);
            t.ifd(first, IFD0, len, seen, 0);
        } catch (RuntimeException e) {
            // keep what was read before the damage
        }
        t.d = null;
        return t;
    }

    private void ifd(long rel, int which, int len, Set<Integer> seen, int depth) {
        if (rel < 8 || rel + 2 > len || depth > 6 || !seen.add((int) rel)) return;
        int p = base + (int) rel;
        int n = u16(p);
        if (n > 1000 || rel + 2 + n * 12L > len) return;
        long exifPtr = -1, gpsPtr = -1, interPtr = -1, thumbOff = -1, thumbLen = -1;
        for (int i = 0; i < n; i++) {
            int e = p + 2 + i * 12;
            Entry en = new Entry();
            en.ifd = which;
            en.tag = u16(e);
            en.type = u16(e + 2);
            en.count = (int) Math.min(u32(e + 4), Integer.MAX_VALUE);
            int ts = en.type >= 1 && en.type <= 12 ? SIZE[en.type] : 1;
            long total = (long) ts * en.count;
            if (total > len || total < 0) continue;
            int at;
            if (total <= 4) at = e + 8;
            else {
                long o = u32(e + 8);
                if (o + total > len) continue;
                at = base + (int) o;
            }
            en.data = Arrays.copyOfRange(d, at, at + (int) total);
            if (which == IFD0 || which == EXIF || which == GPS || which == INTEROP || which == IFD1) {
                if (which == IFD0 && en.tag == 0x8769) exifPtr = u32(e + 8);
                else if (which == IFD0 && en.tag == 0x8825) gpsPtr = u32(e + 8);
                else if (which == EXIF && en.tag == 0xA005) interPtr = u32(e + 8);
                else if (which == IFD1 && en.tag == 0x0201) thumbOff = u32(e + 8);
                else if (which == IFD1 && en.tag == 0x0202) thumbLen = u32(e + 8);
            }
            if (which == EXIF && en.tag == 0x927C) hasMakerNote = true;
            entries.add(en);
        }
        long next = p + 2 + n * 12 + 4 <= base + len ? u32(p + 2 + n * 12) : 0;
        if (exifPtr > 0) ifd(exifPtr, EXIF, len, seen, depth + 1);
        if (gpsPtr > 0) ifd(gpsPtr, GPS, len, seen, depth + 1);
        if (interPtr > 0) ifd(interPtr, INTEROP, len, seen, depth + 1);
        if (which == IFD0 && next > 0) ifd(next, IFD1, len, seen, depth + 1);
        if (which == IFD1 && thumbOff > 0 && thumbLen > 0 && thumbOff + thumbLen <= len)
            thumbnail = Arrays.copyOfRange(d, base + (int) thumbOff, base + (int) (thumbOff + thumbLen));
    }

    Entry find(int ifd, int tag) {
        for (Entry e : entries) if (e.ifd == ifd && e.tag == tag) return e;
        return null;
    }

    // ---- Reading values ----

    long num(Entry e, int i) {
        int ts = SIZE[Math.max(1, Math.min(12, e.type))];
        if ((i + 1) * ts > e.data.length) return 0;
        int p = i * ts;
        switch (e.type) {
            case 3: case 8: return le ? (e.data[p] & 0xFF) | (e.data[p + 1] & 0xFF) << 8 : (e.data[p] & 0xFF) << 8 | (e.data[p + 1] & 0xFF);
            case 4: case 9: case 13: {
                long v = 0;
                for (int k = 0; k < 4; k++) v |= (long) (e.data[p + (le ? k : 3 - k)] & 0xFF) << (8 * k);
                return e.type == 9 ? (int) v : v;
            }
            default: return e.data[p] & 0xFF;
        }
    }

    double rational(Entry e, int i) {
        if (e.type != 5 && e.type != 10) return Double.NaN;
        if ((i + 1) * 8 > e.data.length) return Double.NaN;
        long n = 0, dd = 0;
        for (int k = 0; k < 4; k++) {
            n |= (long) (e.data[i * 8 + (le ? k : 3 - k)] & 0xFF) << (8 * k);
            dd |= (long) (e.data[i * 8 + 4 + (le ? k : 3 - k)] & 0xFF) << (8 * k);
        }
        if (e.type == 10) { n = (int) n; dd = (int) dd; }
        return dd == 0 ? Double.NaN : (double) n / dd;
    }

    String ascii(Entry e) {
        int n = e.data.length;
        while (n > 0 && e.data[n - 1] == 0) n--;
        return new String(e.data, 0, n, StandardCharsets.UTF_8).trim();
    }

    /** Readable value for the lab. */
    String show(Entry e) {
        try {
            switch (e.type) {
                case 2: return ascii(e);
                case 5: case 10: {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < Math.min(e.count, 6); i++) {
                        if (i > 0) sb.append(", ");
                        double v = rational(e, i);
                        sb.append(Double.isNaN(v) ? "?" : trim(v));
                    }
                    return sb.toString();
                }
                case 3: case 4: case 8: case 9: {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < Math.min(e.count, 8); i++) { if (i > 0) sb.append(", "); sb.append(num(e, i)); }
                    if (e.count > 8) sb.append("…");
                    return sb.toString();
                }
                case 7: case 1:
                    if (e.tag == 0x9286 && e.data.length > 8) return new String(e.data, 8, e.data.length - 8, StandardCharsets.UTF_8).replace("\0", "").trim();
                    if (e.tag == 0x9000 || e.tag == 0xA000) return new String(e.data, StandardCharsets.US_ASCII);
                    if (e.tag >= 0x9C9B && e.tag <= 0x9C9F) return new String(e.data, StandardCharsets.UTF_16LE).replace("\0", "").trim();
                    return e.data.length + " bytes";
                default: return e.data.length + " bytes";
            }
        } catch (RuntimeException ex) {
            return "(ilegible)";
        }
    }

    static String trim(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e9) return String.valueOf((long) v);
        return String.format(Locale.US, "%.4f", v).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    /** Decimal degrees from the GPS entries, or NaN. */
    double[] coordinates() {
        Entry la = find(GPS, 2), lar = find(GPS, 1), lo = find(GPS, 4), lor = find(GPS, 3);
        if (la == null || lo == null || la.count < 3 || lo.count < 3) return null;
        double lat = rational(la, 0) + rational(la, 1) / 60 + rational(la, 2) / 3600;
        double lon = rational(lo, 0) + rational(lo, 1) / 60 + rational(lo, 2) / 3600;
        if (Double.isNaN(lat) || Double.isNaN(lon)) return null;
        if (lar != null && ascii(lar).startsWith("S")) lat = -lat;
        if (lor != null && ascii(lor).startsWith("W")) lon = -lon;
        return new double[]{lat, lon};
    }

    // ---- Names and categories ----

    static String name(int ifd, int tag) {
        if (ifd == GPS) {
            switch (tag) {
                case 0: return "GPSVersion"; case 1: return "GPSLatitudeRef"; case 2: return "GPSLatitude";
                case 3: return "GPSLongitudeRef"; case 4: return "GPSLongitude"; case 5: return "GPSAltitudeRef";
                case 6: return "GPSAltitude"; case 7: return "GPSTimeStamp"; case 8: return "GPSSatellites";
                case 9: return "GPSStatus"; case 10: return "GPSMeasureMode"; case 11: return "GPSDOP";
                case 12: return "GPSSpeedRef"; case 13: return "GPSSpeed"; case 14: return "GPSTrackRef";
                case 15: return "GPSTrack"; case 16: return "GPSImgDirectionRef"; case 17: return "GPSImgDirection";
                case 18: return "GPSMapDatum"; case 19: return "GPSDestLatitudeRef"; case 20: return "GPSDestLatitude";
                case 21: return "GPSDestLongitudeRef"; case 22: return "GPSDestLongitude"; case 27: return "GPSProcessingMethod";
                case 28: return "GPSAreaInformation"; case 29: return "GPSDateStamp"; case 30: return "GPSDifferential";
                case 31: return "GPSHPositioningError";
                default: return String.format("GPS 0x%04X", tag);
            }
        }
        switch (tag) {
            case 0x000B: return "ProcessingSoftware"; case 0x0100: return "ImageWidth"; case 0x0101: return "ImageLength";
            case 0x0102: return "BitsPerSample"; case 0x0103: return "Compression"; case 0x0106: return "PhotometricInterpretation";
            case 0x010E: return "ImageDescription"; case 0x010F: return "Make"; case 0x0110: return "Model";
            case 0x0112: return "Orientation"; case 0x011A: return "XResolution"; case 0x011B: return "YResolution";
            case 0x0128: return "ResolutionUnit"; case 0x0131: return "Software"; case 0x0132: return "DateTime";
            case 0x013B: return "Artist"; case 0x013C: return "HostComputer"; case 0x0213: return "YCbCrPositioning";
            case 0x8298: return "Copyright"; case 0x829A: return "ExposureTime"; case 0x829D: return "FNumber";
            case 0x8822: return "ExposureProgram"; case 0x8827: return "ISO"; case 0x9000: return "ExifVersion";
            case 0x9003: return "DateTimeOriginal"; case 0x9004: return "DateTimeDigitized";
            case 0x9010: return "OffsetTime"; case 0x9011: return "OffsetTimeOriginal"; case 0x9012: return "OffsetTimeDigitized";
            case 0x9101: return "ComponentsConfiguration"; case 0x9201: return "ShutterSpeedValue"; case 0x9202: return "ApertureValue";
            case 0x9203: return "BrightnessValue"; case 0x9204: return "ExposureBiasValue"; case 0x9205: return "MaxApertureValue";
            case 0x9207: return "MeteringMode"; case 0x9208: return "LightSource"; case 0x9209: return "Flash";
            case 0x920A: return "FocalLength"; case 0x927C: return "MakerNote"; case 0x9286: return "UserComment";
            case 0x9290: return "SubSecTime"; case 0x9291: return "SubSecTimeOriginal"; case 0x9292: return "SubSecTimeDigitized";
            case 0x9C9B: return "XPTitle"; case 0x9C9C: return "XPComment"; case 0x9C9D: return "XPAuthor";
            case 0x9C9E: return "XPKeywords"; case 0x9C9F: return "XPSubject"; case 0xA000: return "FlashpixVersion";
            case 0xA001: return "ColorSpace"; case 0xA002: return "PixelXDimension"; case 0xA003: return "PixelYDimension";
            case 0xA005: return "InteroperabilityIFD"; case 0xA20E: return "FocalPlaneXResolution"; case 0xA20F: return "FocalPlaneYResolution";
            case 0xA217: return "SensingMethod"; case 0xA300: return "FileSource"; case 0xA301: return "SceneType";
            case 0xA401: return "CustomRendered"; case 0xA402: return "ExposureMode"; case 0xA403: return "WhiteBalance";
            case 0xA404: return "DigitalZoomRatio"; case 0xA405: return "FocalLengthIn35mmFilm"; case 0xA406: return "SceneCaptureType";
            case 0xA407: return "GainControl"; case 0xA408: return "Contrast"; case 0xA409: return "Saturation";
            case 0xA40A: return "Sharpness"; case 0xA40C: return "SubjectDistanceRange"; case 0xA420: return "ImageUniqueID";
            case 0xA430: return "CameraOwnerName"; case 0xA431: return "BodySerialNumber"; case 0xA432: return "LensSpecification";
            case 0xA433: return "LensMake"; case 0xA434: return "LensModel"; case 0xA435: return "LensSerialNumber";
            case 0xC4A5: return "PrintIM"; case 0x0001: return "InteropIndex";
            default: return String.format("Tag 0x%04X", tag);
        }
    }

    static final int LOC = 1, DEV = 2, DATE = 4, AUTH = 8, SOFT = 16, TECH = 32, SERIAL = 64;

    /** Category flags of an entry (SERIAL is also DEV). */
    static int category(Entry e) {
        if (e.ifd == GPS) return LOC;
        if (e.ifd == IFD1) return TECH;
        switch (e.tag) {
            case 0x010F: case 0x0110: case 0xA433: case 0xA434: case 0xA432: case 0x927C: return DEV;
            case 0xA431: case 0xA435: return DEV | SERIAL;
            case 0x0132: case 0x9003: case 0x9004: case 0x9010: case 0x9011: case 0x9012: case 0x9290: case 0x9291: case 0x9292: return DATE;
            case 0x013B: case 0x8298: case 0x010E: case 0x9286: case 0xA430: case 0xA420:
            case 0x9C9B: case 0x9C9C: case 0x9C9D: case 0x9C9E: case 0x9C9F: return AUTH;
            case 0x0131: case 0x013C: case 0x000B: return SOFT;
            default: return TECH;
        }
    }

    static String categoryName(int c) {
        if ((c & LOC) != 0) return "Ubicación";
        if ((c & DEV) != 0) return "Dispositivo";
        if ((c & DATE) != 0) return "Fechas";
        if ((c & AUTH) != 0) return "Autoría y derechos";
        if ((c & SOFT) != 0) return "Software";
        return "Técnico";
    }

    // ---- Writing ----

    /** Chooses which entries survive when a new EXIF block is built. */
    interface Keep { boolean keep(Entry e); }

    /** Builds a new TIFF block with only the entries accepted (no thumbnail, no maker note, no pointers into old data). */
    byte[] build(Keep keep, List<Entry> extra) {
        List<Entry> i0 = new ArrayList<>(), ex = new ArrayList<>(), gp = new ArrayList<>();
        List<Entry> all = new ArrayList<>(entries);
        if (extra != null) all.addAll(extra);
        Set<String> done = new HashSet<>();
        // later entries (extra) override earlier ones with the same tag
        for (int k = all.size() - 1; k >= 0; k--) {
            Entry e = all.get(k);
            if (e.ifd == IFD1 || e.ifd == INTEROP || e.data == null) continue;
            if (e.tag == 0x8769 || e.tag == 0x8825 || e.tag == 0xA005 || e.tag == 0x927C) continue;
            if (e.ifd == IFD0 && (e.tag == 0x0111 || e.tag == 0x0117 || e.tag == 0x0201 || e.tag == 0x0202 || e.tag == 0x0116)) continue;
            if (!done.add(e.ifd + ":" + e.tag)) continue;
            if (!keep.keep(e)) continue;
            (e.ifd == GPS ? gp : e.ifd == EXIF ? ex : i0).add(e);
        }
        for (List<Entry> l : Arrays.asList(i0, ex, gp)) l.sort((a, b) -> Integer.compare(a.tag, b.tag));
        if (i0.isEmpty() && ex.isEmpty() && gp.isEmpty()) return null;
        if (!ex.isEmpty()) i0.add(pointer(0x8769));
        if (!gp.isEmpty()) i0.add(pointer(0x8825));
        i0.sort((a, b) -> Integer.compare(a.tag, b.tag));
        int s0 = ifdSize(i0), s1 = ex.isEmpty() ? 0 : ifdSize(ex), s2 = gp.isEmpty() ? 0 : ifdSize(gp);
        int offEx = 8 + s0, offGps = offEx + s1;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(le ? 'I' : 'M'); out.write(le ? 'I' : 'M');
        w16(out, 42); w32(out, 8);
        writeIfd(out, i0, 8, offEx, offGps);
        if (!ex.isEmpty()) writeIfd(out, ex, offEx, 0, 0);
        if (!gp.isEmpty()) writeIfd(out, gp, offGps, 0, 0);
        return out.toByteArray();
    }

    private Entry pointer(int tag) {
        Entry e = new Entry();
        e.ifd = IFD0; e.tag = tag; e.type = 4; e.count = 1; e.data = new byte[4];
        return e;
    }

    private static int ifdSize(List<Entry> l) {
        int s = 2 + 12 * l.size() + 4;
        for (Entry e : l) if (e.data.length > 4) s += e.data.length + (e.data.length & 1);
        return s;
    }

    private void writeIfd(ByteArrayOutputStream out, List<Entry> l, int at, int exOff, int gpsOff) {
        w16(out, l.size());
        int dataAt = at + 2 + 12 * l.size() + 4;
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        for (Entry e : l) {
            w16(out, e.tag);
            w16(out, e.type);
            w32(out, e.count);
            if (e.tag == 0x8769 && e.ifd == IFD0 && e.data.length == 4 && exOff > 0) w32(out, exOff);
            else if (e.tag == 0x8825 && e.ifd == IFD0 && e.data.length == 4 && gpsOff > 0) w32(out, gpsOff);
            else if (e.data.length <= 4) {
                out.write(e.data, 0, e.data.length);
                for (int k = e.data.length; k < 4; k++) out.write(0);
            } else {
                w32(out, dataAt + data.size());
                data.write(e.data, 0, e.data.length);
                if ((e.data.length & 1) != 0) data.write(0);
            }
        }
        w32(out, 0);
        out.write(data.toByteArray(), 0, data.size());
    }

    private void w16(ByteArrayOutputStream o, int v) {
        if (le) { o.write(v); o.write(v >> 8); } else { o.write(v >> 8); o.write(v); }
    }

    private void w32(ByteArrayOutputStream o, int v) {
        if (le) { o.write(v); o.write(v >> 8); o.write(v >> 16); o.write(v >>> 24); }
        else { o.write(v >>> 24); o.write(v >> 16); o.write(v >> 8); o.write(v); }
    }

    // ---- Helpers to make entries (for the editor) ----

    Entry makeAscii(int ifd, int tag, String s) {
        Entry e = new Entry();
        e.ifd = ifd; e.tag = tag; e.type = 2;
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        e.data = Arrays.copyOf(b, b.length + 1);
        e.count = e.data.length;
        return e;
    }

    Entry makeUserComment(String s) {
        Entry e = new Entry();
        e.ifd = EXIF; e.tag = 0x9286; e.type = 7;
        byte[] b = s.getBytes(StandardCharsets.UTF_8), head = "UNICODE\0".getBytes(StandardCharsets.US_ASCII);
        // charset "ASCII" for plain text, "UNICODE" would need UTF-16; use UTF-8 under the "ASCII\0\0\0" header, the common practice
        head = new byte[]{'A', 'S', 'C', 'I', 'I', 0, 0, 0};
        e.data = new byte[head.length + b.length];
        System.arraycopy(head, 0, e.data, 0, head.length);
        System.arraycopy(b, 0, e.data, head.length, b.length);
        e.count = e.data.length;
        return e;
    }

    Entry makeRationals(int ifd, int tag, double[] v, boolean signed) {
        Entry e = new Entry();
        e.ifd = ifd; e.tag = tag; e.type = 5; e.count = v.length;
        e.data = new byte[v.length * 8];
        for (int i = 0; i < v.length; i++) {
            long num = Math.round(v[i] * 1_000_000L), den = 1_000_000L;
            while (num % 10 == 0 && den > 1) { num /= 10; den /= 10; }
            put32(e.data, i * 8, num);
            put32(e.data, i * 8 + 4, den);
        }
        return e;
    }

    Entry makeShort(int ifd, int tag, int v) {
        Entry e = new Entry();
        e.ifd = ifd; e.tag = tag; e.type = 3; e.count = 1; e.data = new byte[2];
        if (le) { e.data[0] = (byte) v; e.data[1] = (byte) (v >> 8); } else { e.data[0] = (byte) (v >> 8); e.data[1] = (byte) v; }
        return e;
    }

    private void put32(byte[] b, int p, long v) {
        for (int k = 0; k < 4; k++) b[p + (le ? k : 3 - k)] = (byte) (v >> (8 * k));
    }

    static Tiff empty(boolean littleEndian) {
        Tiff t = new Tiff();
        t.le = littleEndian;
        return t;
    }
}
