package com.duck.gallery;

import android.content.Context;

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
 * Photos locked with their own password. The picture is really encrypted (AES-256-GCM, key from the password),
 * taken out of the gallery, and can only be opened again with that password.
 */
final class PhotoLock {
    static final File DIR = new File(Store.HOME, "locked");
    private static final byte[] MAGIC = {'A', 'L', 'K', '1'};
    private static final long MAX = 80L * 1024 * 1024;

    private PhotoLock() { }

    static final class Opened {
        String name, dir;
        byte[] data;
    }

    static List<File> list() {
        File[] fs = DIR.listFiles((d, n) -> n.endsWith(".lck"));
        List<File> out = fs == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(fs));
        Collections.sort(out, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return out;
    }

    private static SecretKey key(char[] pw, byte[] salt) throws GeneralSecurityException {
        SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        byte[] k = f.generateSecret(new PBEKeySpec(pw, salt, 120_000, 256)).getEncoded();
        return new SecretKeySpec(k, "AES");
    }

    static void lock(Context c, File src, char[] pw) throws Exception {
        if (!src.isFile()) throw new IOException("La foto ya no existe");
        if (src.length() > MAX) throw new IOException("La foto es demasiado grande");
        DIR.mkdirs();
        SecureRandom rnd = new SecureRandom();
        byte[] salt = new byte[16], iv = new byte[12];
        rnd.nextBytes(salt);
        rnd.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(pw, salt), new GCMParameterSpec(128, iv));
        File out = new File(DIR, System.nanoTime() + ".lck");
        File parent = src.getParentFile();
        try {
            try (OutputStream raw = new BufferedOutputStream(new FileOutputStream(out))) {
                raw.write(MAGIC);
                raw.write(salt);
                raw.write(iv);
                CipherOutputStream enc = new CipherOutputStream(raw, cipher);
                DataOutputStream d = new DataOutputStream(enc);
                d.writeUTF(src.getName());
                d.writeUTF(parent == null ? "" : parent.getPath());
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
        if (!src.delete()) { out.delete(); throw new IOException("No se pudo quitar la foto del álbum"); }
        Util.scan(c, src);
    }

    /** Wrong password or damaged file → IOException/GeneralSecurityException. */
    static Opened open(File lck, char[] pw) throws Exception {
        try (InputStream raw = new BufferedInputStream(new FileInputStream(lck))) {
            byte[] head = new byte[4 + 16 + 12];
            new DataInputStream(raw).readFully(head);
            for (int i = 0; i < 4; i++) if (head[i] != MAGIC[i]) throw new IOException("Archivo no válido");
            byte[] salt = Arrays.copyOfRange(head, 4, 20), iv = Arrays.copyOfRange(head, 20, 32);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(pw, salt), new GCMParameterSpec(128, iv));
            DataInputStream in = new DataInputStream(new CipherInputStream(raw, cipher));
            Opened o = new Opened();
            o.name = in.readUTF();
            o.dir = in.readUTF();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            o.data = bo.toByteArray();
            return o;
        }
    }

    /** Puts the photo back in its album and removes the password. */
    static File unlock(Context c, File lck, char[] pw) throws Exception {
        Opened o = open(lck, pw);
        File dir = o.dir.isEmpty() ? Util.ALBUMS : new File(o.dir);
        if (!dir.isDirectory() && !dir.mkdirs()) dir = Util.ALBUMS;
        dir.mkdirs();
        File out = Util.unique(dir, o.name);
        try (OutputStream os = new FileOutputStream(out)) { os.write(o.data); }
        Util.scan(c, out);
        lck.delete();
        return out;
    }
}
