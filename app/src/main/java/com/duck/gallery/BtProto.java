package com.duck.gallery;

import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;

/**
 * Archivitos-to-Archivitos transfer protocol over any pair of streams (Bluetooth RFCOMM in the app).
 * Pure Java: no Android classes, so it can be tested on a computer.
 *
 * Flow: hello both ways, the sender lists its files, the receiver answers accept/reject plus the offset
 * each file can resume from (-1 = skip), then every file goes in chunks followed by its SHA-256.
 */
final class BtProto {
    private BtProto() { }

    static final int MAGIC = 0x41524254, VERSION = 1, CHUNK = 32 * 1024, MAX_ITEMS = 20000;
    static final int DONE = 0, CANCELLED = 1, FAILED = 2, SKIPPED = 3;

    /** Where a file to send comes from. */
    interface Source { InputStream open() throws IOException; }

    static final class Item {
        String rel;           // path inside the transfer, with "/" separators
        long size;
        Source src;           // sender only
        long offset;          // agreed starting point; -1 = not transferred
        boolean unsafe;       // receiver only: the name was refused
        boolean duplicate;    // receiver only: already there
        Object ref;           // free slot for the app (original file, uri…)
        Item(String rel, long size, Source src) { this.rel = rel; this.size = size; this.src = src; }
    }

    /** Receiver side storage. */
    interface Sink {
        boolean exists(String rel, long size);
        long partialLength(String rel, long size);
        InputStream readPart(String rel, long size) throws IOException;
        OutputStream openPart(String rel, long size, long offset) throws IOException;
        File finish(String rel, long size) throws IOException;
        void discard(String rel, long size);
    }

    /** Asked on the receiving side; may block while the person decides. */
    interface Decider { boolean accept(String sender, List<Item> items); }

    /** Shared progress and cancellation state of one session. */
    static final class Control {
        volatile long total, done, base;
        volatile String peer = "", current = "";
        volatile int index, count;
        volatile boolean cancelled, rejected;
        volatile Item open;               // file in flight
        volatile Closeable closer;        // closing it unblocks a read
        final long start = System.currentTimeMillis();
        Runnable tick = () -> { };
        FileDone fileDone = (it, st, f) -> { };
        private long last;

        interface FileDone { void done(Item it, int status, File saved); }

        void add(long n) {
            done += n;
            long now = System.currentTimeMillis();
            if (now - last > 250) { last = now; tick.run(); }
        }
        void cancel() {
            cancelled = true;
            Closeable c = closer;
            if (c != null) try { c.close(); } catch (IOException ignored) { }
        }
        void check() throws IOException { if (cancelled) throw new IOException("Transferencia cancelada"); }
    }

    private static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static String readName(DataInputStream in) throws IOException {
        String s = in.readUTF();
        if (s.length() > 600) throw new IOException("Datos no válidos");
        return s;
    }

    // ------------------------------------------------------------------ sender

    static void send(InputStream rawIn, OutputStream rawOut, String me, List<Item> items, Control c) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(rawIn, 1 << 16));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(rawOut, 1 << 16));
        out.writeInt(MAGIC);
        out.writeShort(VERSION);
        out.writeUTF(me);
        out.flush();
        if (in.readInt() != MAGIC) throw new IOException("Ese dispositivo no usa Archivitos");
        in.readShort();
        c.peer = readName(in);
        c.tick.run();
        if (items.size() > MAX_ITEMS) throw new IOException("Son demasiados archivos de una vez");
        long all = 0;
        for (Item it : items) all += it.size;
        out.writeInt(items.size());
        out.writeLong(all);
        for (Item it : items) { out.writeUTF(it.rel); out.writeLong(it.size); }
        out.flush();
        c.check();
        if (in.readByte() != 1) { c.rejected = true; return; }
        long total = 0, done = 0;
        int count = 0;
        for (Item it : items) {
            it.offset = in.readLong();
            if (it.offset >= 0) { total += it.size; done += Math.min(it.offset, it.size); count++; }
        }
        c.total = total;
        c.base = done;
        c.done = done;
        c.count = count;
        c.tick.run();
        byte[] buf = new byte[CHUNK];
        int n = 0;
        for (Item it : items) {
            if (it.offset < 0) { c.fileDone.done(it, SKIPPED, null); continue; }
            c.check();
            c.index = ++n;
            c.current = it.rel;
            c.open = it;
            MessageDigest md = sha();
            try (InputStream src = it.src.open()) {
                long left = Math.min(it.offset, it.size);
                while (left > 0) {
                    int r = src.read(buf, 0, (int) Math.min(buf.length, left));
                    if (r < 0) throw new IOException("El archivo cambió mientras se enviaba");
                    md.update(buf, 0, r);
                    left -= r;
                }
                long remain = it.size - Math.min(it.offset, it.size);
                while (remain > 0) {
                    c.check();
                    int r = src.read(buf, 0, (int) Math.min(buf.length, remain));
                    if (r < 0) throw new IOException("El archivo cambió mientras se enviaba");
                    md.update(buf, 0, r);
                    out.writeInt(r);
                    out.write(buf, 0, r);
                    remain -= r;
                    c.add(r);
                }
            }
            out.writeInt(0);
            out.write(md.digest());
            out.flush();
            boolean ok = in.readByte() == 1;
            c.open = null;
            c.fileDone.done(it, ok ? DONE : FAILED, null);
        }
        out.writeByte('E');
        out.flush();
        in.readByte();
    }

    // ---------------------------------------------------------------- receiver

    static void receive(InputStream rawIn, OutputStream rawOut, String me, Decider decider, Sink sink, Control c) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(rawIn, 1 << 16));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(rawOut, 1 << 16));
        if (in.readInt() != MAGIC) throw new IOException("Ese dispositivo no usa Archivitos");
        in.readShort();
        c.peer = readName(in);
        out.writeInt(MAGIC);
        out.writeShort(VERSION);
        out.writeUTF(me);
        out.flush();
        c.tick.run();
        int count = in.readInt();
        if (count < 0 || count > MAX_ITEMS) throw new IOException("Datos no válidos");
        in.readLong();
        List<Item> items = new java.util.ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String rel = readName(in);
            long size = in.readLong();
            Item it = new Item(rel, Math.max(0, size), null);
            String clean = size < 0 ? null : cleanPath(rel);
            if (clean == null) it.unsafe = true; else it.rel = clean;
            it.duplicate = !it.unsafe && sink.exists(it.rel, it.size);
            items.add(it);
        }
        c.check();
        boolean ok = decider.accept(c.peer, items);
        out.writeByte(ok ? 1 : 0);
        if (!ok) { out.flush(); c.rejected = true; return; }
        long total = 0, done = 0;
        int wanted = 0;
        for (Item it : items) {
            if (it.unsafe || it.duplicate) it.offset = -1;
            else it.offset = Math.max(0, Math.min(sink.partialLength(it.rel, it.size), it.size));
            out.writeLong(it.offset);
            if (it.offset >= 0) { total += it.size; done += it.offset; wanted++; }
        }
        out.flush();
        c.total = total;
        c.base = done;
        c.done = done;
        c.count = wanted;
        c.tick.run();
        byte[] buf = new byte[CHUNK];
        byte[] hash = new byte[32];
        int n = 0;
        for (Item it : items) {
            if (it.offset < 0) { c.fileDone.done(it, SKIPPED, null); continue; }
            c.check();
            c.index = ++n;
            c.current = it.rel;
            c.open = it;
            MessageDigest md = sha();
            if (it.offset > 0) {
                try (InputStream p = sink.readPart(it.rel, it.size)) {
                    long left = it.offset;
                    while (left > 0) {
                        int r = p.read(buf, 0, (int) Math.min(buf.length, left));
                        if (r < 0) break;
                        md.update(buf, 0, r);
                        left -= r;
                    }
                }
            }
            long want = it.size - it.offset, got = 0;
            try (OutputStream o = sink.openPart(it.rel, it.size, it.offset)) {
                while (true) {
                    c.check();
                    int len = in.readInt();
                    if (len == 0) break;
                    if (len < 0 || len > CHUNK * 2 || got + len > want) throw new IOException("Datos no válidos");
                    in.readFully(buf, 0, len);
                    md.update(buf, 0, len);
                    o.write(buf, 0, len);
                    got += len;
                    c.add(len);
                }
            }
            in.readFully(hash);
            boolean good = got == want && MessageDigest.isEqual(md.digest(), hash);
            File saved = null;
            if (good) saved = sink.finish(it.rel, it.size); else sink.discard(it.rel, it.size);
            out.writeByte(good ? 1 : 0);
            out.flush();
            c.open = null;
            c.fileDone.done(it, good ? DONE : FAILED, saved);
        }
        in.readByte();
        out.writeByte(1);
        out.flush();
    }

    /** Safe relative path for a name sent by another phone, or null when it is not acceptable. */
    static String cleanPath(String rel) {
        if (rel == null || rel.isEmpty() || rel.length() > 400) return null;
        String[] parts = rel.split("/", -1);
        if (parts.length > 12) return null;
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty() || p.equals(".") || p.equals("..")) return null;
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < p.length(); i++) {
                char ch = p.charAt(i);
                if (ch < 32 || ch == 127 || "\\:*?\"<>|".indexOf(ch) >= 0) s.append('_'); else s.append(ch);
            }
            String q = s.toString();
            while (q.endsWith(".") || q.endsWith(" ")) q = q.substring(0, q.length() - 1);
            if (q.startsWith(".")) q = "_" + q.substring(1);
            if (q.isEmpty()) return null;
            if (q.length() > 120) q = q.substring(0, 120);
            if (sb.length() > 0) sb.append('/');
            sb.append(q);
        }
        return sb.toString();
    }
}
