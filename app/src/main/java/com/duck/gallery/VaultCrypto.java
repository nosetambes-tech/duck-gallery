package com.duck.gallery;

import android.media.MediaDataSource;

import java.io.*;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.function.LongConsumer;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * File format of the vault ("AVT1"), AES-256-GCM everywhere:
 * <pre>
 *  magic(4) | wrapIv(12) | wrappedFileKey(48) | noncePrefix(4) | chunkSize(4) | metaIv(12) | meta(1024+16) | chunks...
 * </pre>
 * Every file has its own random 256-bit key, wrapped with the vault master key. The data is cut in 64 KB chunks,
 * each with its own nonce (random prefix + counter) and a flag telling if it is the last one, so a damaged,
 * reordered or truncated file is detected. Reading is random access (chunk by chunk), so big videos are never
 * loaded whole and never written back to disk in clear.
 */
final class VaultCrypto {
    static final int CH = 64 * 1024, TAG = 16, META = 1024, HEADER = 4 + 12 + 48 + 4 + 4 + 12 + META + TAG;
    private static final int META_AT = 4 + 12 + 48 + 4 + 4;
    static final byte[] MAGIC = {'A', 'V', 'T', '1'};
    private static final byte[] META_AAD = {'M', 'E', 'T', 'A'};
    private static final SecureRandom RND = new SecureRandom();

    private VaultCrypto() { }

    static final class Meta {
        String name = "", album = "", origDir = "";
        long date, size;
    }

    static class Damaged extends IOException {
        Damaged(String m) { super(m); }
    }

    static byte[] random(int n) {
        byte[] b = new byte[n];
        RND.nextBytes(b);
        return b;
    }

    static Cipher gcm(int mode, byte[] key, byte[] iv, byte[] aad) throws IOException {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            if (aad != null) c.updateAAD(aad);
            return c;
        } catch (GeneralSecurityException e) {
            throw new IOException("Cifrado no disponible: " + e.getMessage());
        }
    }

    private static byte[] nonce(byte[] prefix, long i) {
        return ByteBuffer.allocate(12).put(prefix).putLong(i).array();
    }

    // ---- Metadata ----

    private static String cut(String s, int max) { return s.length() > max ? s.substring(0, max) : s; }

    static byte[] metaBytes(Meta m) throws IOException {
        for (int attempt = 0; attempt < 3; attempt++) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(bo);
            d.writeByte(1);
            d.writeUTF(cut(m.name, attempt == 0 ? 220 : 80));
            d.writeUTF(cut(m.album, attempt == 0 ? 80 : 30));
            d.writeUTF(attempt < 2 ? cut(m.origDir, attempt == 0 ? 300 : 120) : "");
            d.writeLong(m.date);
            d.writeLong(m.size);
            if (bo.size() <= META) return Arrays.copyOf(bo.toByteArray(), META);
        }
        throw new IOException("Nombre demasiado largo");
    }

    static Meta parseMeta(byte[] b) throws IOException {
        DataInputStream d = new DataInputStream(new ByteArrayInputStream(b));
        d.readUnsignedByte();
        Meta m = new Meta();
        m.name = d.readUTF();
        m.album = d.readUTF();
        m.origDir = d.readUTF();
        m.date = d.readLong();
        m.size = d.readLong();
        return m;
    }

    // ---- Header ----

    static final class Header {
        byte[] fileKey, prefix;
        int chunk;
        Meta meta;
    }

    static Header readHeader(RandomAccessFile raf, byte[] master) throws IOException {
        byte[] h = new byte[HEADER];
        raf.seek(0);
        raf.readFully(h);
        for (int i = 0; i < 4; i++) if (h[i] != MAGIC[i]) throw new Damaged("Archivo no válido");
        Header r = new Header();
        try {
            r.fileKey = gcm(Cipher.DECRYPT_MODE, master, Arrays.copyOfRange(h, 4, 16), MAGIC).doFinal(h, 16, 48);
            r.prefix = Arrays.copyOfRange(h, 64, 68);
            r.chunk = ByteBuffer.wrap(h, 68, 4).getInt();
            if (r.chunk < 4096 || r.chunk > (1 << 20)) throw new Damaged("Archivo dañado");
            byte[] iv = Arrays.copyOfRange(h, META_AT, META_AT + 12);
            r.meta = parseMeta(gcm(Cipher.DECRYPT_MODE, r.fileKey, iv, META_AAD).doFinal(h, META_AT + 12, META + TAG));
        } catch (GeneralSecurityException e) {
            throw new Damaged("No se pudo verificar el archivo (clave incorrecta o archivo alterado)");
        }
        return r;
    }

    static Meta readMeta(File f, byte[] master) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) { return readHeader(raf, master).meta; }
    }

    /** Rewrites only the 1 KB metadata block (new name, album…), with a fresh nonce. */
    static void writeMeta(File f, byte[] master, Meta m) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) {
            Header h = readHeader(raf, master);
            byte[] iv = random(12);
            try {
                byte[] ct = gcm(Cipher.ENCRYPT_MODE, h.fileKey, iv, META_AAD).doFinal(metaBytes(m));
                raf.seek(META_AT);
                raf.write(iv);
                raf.write(ct);
            } catch (GeneralSecurityException e) {
                throw new IOException(e.getMessage());
            }
        }
    }

    // ---- Writing ----

    /** Encrypts the stream into `out`. Returns the SHA-256 of the clear data, to check it later. */
    static byte[] encrypt(InputStream in, File out, byte[] master, Meta meta, LongConsumer progress) throws IOException {
        byte[] fileKey = random(32), prefix = random(4), wrapIv = random(12), metaIv = random(12);
        MessageDigest sha;
        try { sha = MessageDigest.getInstance("SHA-256"); } catch (GeneralSecurityException e) { throw new IOException(e); }
        try (OutputStream raw = new BufferedOutputStream(new FileOutputStream(out), 1 << 16)) {
            try {
                raw.write(MAGIC);
                raw.write(wrapIv);
                raw.write(gcm(Cipher.ENCRYPT_MODE, master, wrapIv, MAGIC).doFinal(fileKey));
                raw.write(prefix);
                raw.write(ByteBuffer.allocate(4).putInt(CH).array());
                raw.write(metaIv);
                raw.write(gcm(Cipher.ENCRYPT_MODE, fileKey, metaIv, META_AAD).doFinal(metaBytes(meta)));
                byte[] cur = new byte[CH], next = new byte[CH];
                int curLen = fill(in, cur);
                long i = 0, done = 0;
                while (true) {
                    int nextLen = curLen == CH ? fill(in, next) : 0;
                    boolean last = nextLen == 0;
                    sha.update(cur, 0, curLen);
                    Cipher c = gcm(Cipher.ENCRYPT_MODE, fileKey, nonce(prefix, i), new byte[]{(byte) (last ? 1 : 0)});
                    raw.write(c.doFinal(cur, 0, curLen));
                    done += curLen;
                    if (progress != null) progress.accept(done);
                    if (last) break;
                    byte[] t = cur; cur = next; next = t;
                    curLen = nextLen;
                    i++;
                }
            } catch (GeneralSecurityException e) {
                throw new IOException(e.getMessage());
            } finally {
                Arrays.fill(fileKey, (byte) 0);
            }
        }
        return sha.digest();
    }

    private static int fill(InputStream in, byte[] b) throws IOException {
        int n = 0;
        while (n < b.length) {
            int r = in.read(b, n, b.length - n);
            if (r < 0) break;
            n += r;
        }
        return n;
    }

    // ---- Reading (random access) ----

    static final class Reader extends MediaDataSource {
        private final RandomAccessFile raf;
        private final byte[] fileKey, prefix;
        private final int ch;
        private final long chunks, plain, lastCipher;
        final Meta meta;
        private long cachedAt = -1;
        private byte[] cached;

        Reader(File f, byte[] master) throws IOException {
            if (master == null) throw new IOException("La bóveda está bloqueada");
            raf = new RandomAccessFile(f, "r");
            try {
                Header h = readHeader(raf, master);
                fileKey = h.fileKey;
                prefix = h.prefix;
                ch = h.chunk;
                meta = h.meta;
                long body = raf.length() - HEADER;
                if (body < TAG) throw new Damaged("Archivo incompleto");
                long full = ch + TAG;
                chunks = (body + full - 1) / full;
                lastCipher = body - (chunks - 1) * full;
                if (lastCipher < TAG) throw new Damaged("Archivo incompleto");
                plain = (chunks - 1) * (long) ch + (lastCipher - TAG);
            } catch (IOException | RuntimeException e) {
                raf.close();
                throw e;
            }
        }

        private byte[] chunk(long i) throws IOException {
            if (i == cachedAt) return cached;
            boolean last = i == chunks - 1;
            int len = (int) (last ? lastCipher : ch + TAG);
            byte[] ct = new byte[len];
            raf.seek(HEADER + i * (long) (ch + TAG));
            raf.readFully(ct);
            try {
                byte[] pt = gcm(Cipher.DECRYPT_MODE, fileKey, nonce(prefix, i), new byte[]{(byte) (last ? 1 : 0)}).doFinal(ct);
                cachedAt = i;
                cached = pt;
                return pt;
            } catch (GeneralSecurityException e) {
                throw new Damaged("El archivo está dañado o fue alterado");
            }
        }

        @Override public synchronized int readAt(long pos, byte[] buf, int off, int size) throws IOException {
            if (pos >= plain) return -1;
            int total = 0;
            while (size > 0 && pos < plain) {
                byte[] c = chunk(pos / ch);
                int inChunk = (int) (pos % ch), n = Math.min(size, c.length - inChunk);
                if (n <= 0) break;
                System.arraycopy(c, inChunk, buf, off, n);
                off += n; pos += n; size -= n; total += n;
            }
            return total;
        }

        @Override public long getSize() { return plain; }
        @Override public synchronized void close() throws IOException { cached = null; raf.close(); }

        InputStream stream() {
            return new InputStream() {
                long pos;
                @Override public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
                }
                @Override public int read(byte[] b, int o, int l) throws IOException {
                    int n = readAt(pos, b, o, l);
                    if (n > 0) pos += n;
                    return n;
                }
            };
        }

        /** Reads every chunk, checking each tag; returns the SHA-256 of the clear data. */
        byte[] digest(LongConsumer progress) throws IOException {
            try {
                MessageDigest sha = MessageDigest.getInstance("SHA-256");
                for (long i = 0; i < chunks; i++) {
                    byte[] c = chunk(i);
                    sha.update(c);
                    if (progress != null) progress.accept(Math.min(plain, (i + 1) * (long) ch));
                }
                return sha.digest();
            } catch (GeneralSecurityException e) {
                throw new IOException(e);
            }
        }
    }
}
