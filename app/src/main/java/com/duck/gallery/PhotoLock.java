package com.duck.gallery;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;

import java.io.*;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.CipherOutputStream;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Photos locked with their own code. The picture is really encrypted (AES-256-GCM, key from the code) and stays in
 * its album as "name.lck", shown blurred with a padlock. Code types: words, numbers or pattern.
 * Old files from the first version live in {@link #DIR} and keep opening with their password.
 */
final class PhotoLock {
    static final File DIR = new File(Store.HOME, "locked");
    private static final File INDEX = new File(Store.HOME, "locked.index");
    private static final byte[] OLD = {'A', 'L', 'K', '1'}, NEW = {'A', 'L', 'K', '2'};
    private static final long MAX = 80L * 1024 * 1024;

    private PhotoLock() { }

    static final class Opened {
        String name, dir;
        byte[] data;
    }

    static boolean is(File f) { return f.getName().endsWith(".lck"); }

    // ---- Where the locked photos are (MediaStore does not know about them) ----

    static synchronized List<File> registered() {
        List<File> out = new ArrayList<>();
        if (!INDEX.isFile()) return out;
        try (BufferedReader r = new BufferedReader(new FileReader(INDEX))) {
            for (String l; (l = r.readLine()) != null; ) {
                File f = new File(l);
                if (f.isFile()) out.add(f);
            }
        } catch (IOException ignored) { }
        return out;
    }

    private static synchronized void register(File f, boolean add) {
        Set<String> all = new LinkedHashSet<>();
        for (File x : registered()) all.add(x.getPath());
        if (add) all.add(f.getPath()); else all.remove(f.getPath());
        try (PrintWriter w = new PrintWriter(new FileWriter(INDEX))) {
            for (String p : all) w.println(p);
        } catch (IOException ignored) { }
    }

    static void forget(File f) { register(f, false); }

    /** Old locked photos (first version), kept in their own folder. */
    static List<File> list() {
        File[] fs = DIR.listFiles((d, n) -> n.endsWith(".lck"));
        List<File> out = fs == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(fs));
        Collections.sort(out, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return out;
    }

    // ---- Header: code type and the blurred preview ----

    /** Code type of a locked file (Vault.WORDS for the old format). */
    static int method(File lck) {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(lck), 64))) {
            byte[] m = new byte[4];
            in.readFully(m);
            if (!Arrays.equals(m, NEW)) return Vault.WORDS;
            int v = in.readUnsignedByte();
            return v >= 1 && v <= 3 ? v : Vault.WORDS;
        } catch (IOException e) {
            return Vault.WORDS;
        }
    }

    static boolean legacy(File lck) {
        try (InputStream in = new FileInputStream(lck)) {
            byte[] m = new byte[4];
            return in.read(m) == 4 && Arrays.equals(m, OLD);
        } catch (IOException e) {
            return false;
        }
    }

    /** Blurred picture with a padlock, as big as asked. Never shows the real photo. */
    static Bitmap cover(File lck, int side) {
        Bitmap small = null;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(lck)))) {
            byte[] m = new byte[4];
            in.readFully(m);
            if (Arrays.equals(m, NEW)) {
                in.readUnsignedByte();
                in.skipBytes(28);
                int n = in.readInt();
                if (n > 0 && n < 20000) {
                    byte[] p = new byte[n];
                    in.readFully(p);
                    small = BitmapFactory.decodeByteArray(p, 0, n);
                }
            }
        } catch (IOException ignored) { }
        side = Math.max(96, side);
        Bitmap out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        if (small != null) {
            // Two steps up with filtering keep it soft instead of blocky.
            Bitmap mid = Bitmap.createScaledBitmap(small, Math.max(2, small.getWidth() * 3), Math.max(2, small.getHeight() * 3), true);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            float s = Math.max(side / (float) mid.getWidth(), side / (float) mid.getHeight());
            float w = mid.getWidth() * s, h = mid.getHeight() * s;
            c.drawBitmap(mid, null, new RectF((side - w) / 2, (side - h) / 2, (side + w) / 2, (side + h) / 2), p);
        } else c.drawColor(0xFF555560);
        c.drawColor(0x55000000);
        // Padlock
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float cx = side / 2f, cy = side / 2f, u = side / 100f;
        p.setColor(0xCC000000);
        c.drawCircle(cx, cy, 24 * u, p);
        p.setColor(Color.WHITE);
        c.drawRoundRect(new RectF(cx - 10 * u, cy - 3 * u, cx + 10 * u, cy + 12 * u), 3 * u, 3 * u, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3.2f * u);
        c.drawArc(new RectF(cx - 6.5f * u, cy - 15 * u, cx + 6.5f * u, cy + 1 * u), 180, 180, false, p);
        c.drawLine(cx - 6.5f * u, cy - 7 * u, cx - 6.5f * u, cy - 2 * u, p);
        c.drawLine(cx + 6.5f * u, cy - 7 * u, cx + 6.5f * u, cy - 2 * u, p);
        return out;
    }

    private static byte[] preview(File src) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(src.getPath(), o);
            int big = Math.max(o.outWidth, o.outHeight), s = 1;
            while (big / (s * 2) >= 64) s *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = s;
            Bitmap b = BitmapFactory.decodeFile(src.getPath(), o);
            if (b == null) return new byte[0];
            float k = 14f / Math.max(b.getWidth(), b.getHeight());
            Bitmap t = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)),
                    Math.max(1, Math.round(b.getHeight() * k)), true);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            t.compress(Bitmap.CompressFormat.JPEG, 60, bo);
            return bo.toByteArray();
        } catch (Throwable e) {
            return new byte[0];
        }
    }

    private static SecretKey key(char[] pw, byte[] salt) throws GeneralSecurityException {
        SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        byte[] k = f.generateSecret(new PBEKeySpec(pw, salt, 120_000, 256)).getEncoded();
        return new SecretKeySpec(k, "AES");
    }

    /** Locks the photo in place: "name.lck" next to where it was, with the same date. */
    static File lock(Context c, File src, int method, char[] pw) throws Exception {
        if (!src.isFile()) throw new IOException("La foto ya no existe");
        if (src.length() > MAX) throw new IOException("La foto es demasiado grande");
        File parent = src.getParentFile();
        if (parent == null) throw new IOException("Carpeta no válida");
        SecureRandom rnd = new SecureRandom();
        byte[] salt = new byte[16], iv = new byte[12];
        rnd.nextBytes(salt);
        rnd.nextBytes(iv);
        byte[] prev = preview(src);
        long date = src.lastModified();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(pw, salt), new GCMParameterSpec(128, iv));
        File out = Util.unique(parent, src.getName() + ".lck");
        try {
            try (OutputStream raw = new BufferedOutputStream(new FileOutputStream(out))) {
                DataOutputStream h = new DataOutputStream(raw);
                h.write(NEW);
                h.writeByte(method);
                h.write(salt);
                h.write(iv);
                h.writeInt(prev.length);
                h.write(prev);
                h.flush();
                CipherOutputStream enc = new CipherOutputStream(raw, cipher);
                DataOutputStream d = new DataOutputStream(enc);
                d.writeUTF(src.getName());
                try (InputStream in = new FileInputStream(src)) {
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) d.write(buf, 0, n);
                }
                d.close(); // finishes the encryption
            }
            open(out, pw); // makes sure it opens again before the original goes away
        } catch (Exception e) {
            out.delete();
            throw e;
        }
        if (!src.delete()) { out.delete(); throw new IOException("No se pudo quitar la foto original"); }
        out.setLastModified(date);
        register(out, true);
        Util.scan(c, src);
        return out;
    }

    /** Wrong code or damaged file → IOException/GeneralSecurityException. */
    static Opened open(File lck, char[] pw) throws Exception {
        try (InputStream raw = new BufferedInputStream(new FileInputStream(lck))) {
            DataInputStream h = new DataInputStream(raw);
            byte[] m = new byte[4];
            h.readFully(m);
            boolean old = Arrays.equals(m, OLD);
            if (!old && !Arrays.equals(m, NEW)) throw new IOException("Archivo no válido");
            if (!old) h.readUnsignedByte();
            byte[] salt = new byte[16], iv = new byte[12];
            h.readFully(salt);
            h.readFully(iv);
            if (!old) {
                int n = h.readInt();
                if (n < 0 || n > 20000 || h.skipBytes(n) != n) throw new IOException("Archivo no válido");
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(pw, salt), new GCMParameterSpec(128, iv));
            DataInputStream in = new DataInputStream(new CipherInputStream(raw, cipher));
            Opened o = new Opened();
            o.name = in.readUTF();
            o.dir = old ? in.readUTF() : (lck.getParent() == null ? "" : lck.getParent());
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            o.data = bo.toByteArray();
            return o;
        }
    }

    /** Puts the photo back as a normal picture and removes the code. */
    static File unlock(Context c, File lck, char[] pw) throws Exception {
        Opened o = open(lck, pw);
        File dir = o.dir.isEmpty() ? Util.ALBUMS : new File(o.dir);
        if (!dir.isDirectory() && !dir.mkdirs()) dir = Util.ALBUMS;
        File out = Util.unique(dir, o.name);
        long date = lck.lastModified();
        try (OutputStream os = new FileOutputStream(out)) { os.write(o.data); }
        out.setLastModified(date);
        Util.scan(c, out);
        lck.delete();
        forget(lck);
        return out;
    }
}
