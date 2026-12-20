package com.duck.gallery;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Holds everything about Bluetooth transfers that must outlive the screen: sessions, server, history. */
final class BtHub {
    private BtHub() { }

    static final UUID ID = UUID.fromString("7f3c2a10-5b4e-4d7a-9c61-41726368764f");
    static final long IDLE_MS = 10 * 60 * 1000L;
    static final Handler main = new Handler(Looper.getMainLooper());

    interface Listener { void changed(); }

    /** A request from another phone waiting for the person's answer. */
    static final class Incoming {
        final String sender;
        final List<BtProto.Item> items;
        final long total;
        final int dup, unsafe;
        private final CountDownLatch latch = new CountDownLatch(1);
        volatile boolean accepted;
        Incoming(String sender, List<BtProto.Item> items) {
            this.sender = sender;
            this.items = items;
            long t = 0;
            int d = 0, u = 0;
            for (BtProto.Item i : items) { if (i.unsafe) u++; else if (i.duplicate) d++; else t += i.size; }
            total = t;
            dup = d;
            unsafe = u;
        }
        void decide(boolean ok) { accepted = ok; latch.countDown(); }
        boolean await(long ms) { try { latch.await(ms, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) { } return latch.getCount() == 0 && accepted; }
    }

    static Context app;
    static volatile Listener ui;
    static volatile BtProto.Control active;
    static volatile boolean sending;
    static volatile Incoming pending;
    static volatile boolean listening;
    static volatile String result = "";      // summary of the last session, until dismissed
    static volatile boolean resultOk;
    static volatile double speed;            // bytes per second, smoothed
    private static volatile int okFiles, badFiles, skipFiles;
    private static long sampleT, sampleD;
    private static BluetoothServerSocket server;

    static void init(Context c) { if (app == null) app = c.getApplicationContext(); }

    static BluetoothAdapter adapter() { return BluetoothAdapter.getDefaultAdapter(); }

    static File inbox() { return new File(Util.ROOT, "Archivitos/Bluetooth"); }

    static String myName() {
        try {
            BluetoothAdapter a = adapter();
            String n = a == null ? null : a.getName();
            if (n != null && !n.isEmpty()) return n;
        } catch (RuntimeException ignored) { }
        return Build.MODEL;
    }

    static void changed() {
        main.post(() -> { Listener l = ui; if (l != null) l.changed(); });
    }

    static boolean busy() { return active != null; }

    // ---------------------------------------------------------------- permissions

    static String[] wanted() {
        List<String> l = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            l.add("android.permission.BLUETOOTH_CONNECT");
            l.add("android.permission.BLUETOOTH_SCAN");
            l.add("android.permission.BLUETOOTH_ADVERTISE");
        } else l.add("android.permission.ACCESS_FINE_LOCATION");
        if (Build.VERSION.SDK_INT >= 33) l.add("android.permission.POST_NOTIFICATIONS");
        return l.toArray(new String[0]);
    }

    /** Notifications are optional; the Bluetooth ones are needed. */
    static boolean granted(Context c) {
        for (String p : wanted()) {
            if (p.endsWith("POST_NOTIFICATIONS")) continue;
            if (c.checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    // ---------------------------------------------------------------- progress and results

    private static void progress() {
        BtProto.Control c = active;
        if (c == null) return;
        long now = System.nanoTime();
        if (sampleT == 0) { sampleT = now; sampleD = c.done; }
        else if (now - sampleT > 700_000_000L) {
            double inst = (c.done - sampleD) * 1e9 / (now - sampleT);
            speed = speed <= 0 ? inst : speed * 0.6 + inst * 0.4;
            sampleT = now;
            sampleD = c.done;
        }
        BtService.refresh(app);
        changed();
    }

    private static BtProto.Control begin(boolean send) {
        BtProto.Control c = new BtProto.Control();
        c.tick = BtHub::progress;
        speed = 0;
        sampleT = 0;
        okFiles = badFiles = skipFiles = 0;
        result = "";
        sending = send;
        active = c;
        return c;
    }

    private static void record(BtProto.Control c, BtProto.Item it, int status, File saved, boolean sent) {
        if (status == BtProto.DONE) okFiles++; else if (status == BtProto.SKIPPED) skipFiles++; else badFiles++;
        String path = saved != null ? saved.getPath() : it.ref instanceof File ? ((File) it.ref).getPath() : "";
        BtHistory.add(sent, it.rel, path, c.peer, it.size, status);
        if (saved != null) Util.scan(app, saved);
    }

    private static String friendly(Exception e, boolean connecting) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        if (e instanceof SecurityException) return "Falta el permiso de Bluetooth";
        if (connecting) return "No se pudo conectar. En el otro celular abre Archivitos → Bluetooth → Recibir archivos y vuelve a intentar.";
        if (m.contains("Archivitos") || m.contains("cambió") || m.contains("demasiados") || m.contains("no válidos")) return m;
        return "Se perdió la conexión. Si vuelves a enviarlo, continúa donde quedó.";
    }

    private static void finish(BtProto.Control c, boolean sent, String error, boolean connected) {
        BtProto.Item open = c.open;
        if (open != null) {
            BtHistory.add(sent, open.rel, open.ref instanceof File ? ((File) open.ref).getPath() : "", c.peer, open.size,
                    c.cancelled ? BtProto.CANCELLED : BtProto.FAILED);
            badFiles++;
        }
        String who = c.peer.isEmpty() ? "el otro celular" : c.peer;
        if (c.rejected) { result = who + " no aceptó los archivos"; resultOk = false; }
        else if (c.cancelled) { result = "Transferencia cancelada"; resultOk = false; }
        else if (error != null) { result = error; resultOk = false; }
        else {
            result = (sent ? "Enviado a " : "Recibido de ") + who + ": " + okFiles + (okFiles == 1 ? " archivo" : " archivos")
                    + (skipFiles > 0 ? " · " + skipFiles + " ya estaban o se omitieron" : "") + (badFiles > 0 ? " · " + badFiles + " fallaron" : "");
            resultOk = badFiles == 0;
        }
        active = null;
        BtService.refresh(app);
        BtService.stopIfIdle(app);
        changed();
    }

    static void dismissResult() { result = ""; changed(); }

    // ---------------------------------------------------------------- sending

    static boolean send(Context ctx, BluetoothDevice dev, List<BtProto.Item> items) {
        init(ctx);
        if (active != null || items.isEmpty()) return false;
        BtService.start(app);
        final BtProto.Control c = begin(true);
        String name;
        try { name = dev.getName() == null ? dev.getAddress() : dev.getName(); } catch (SecurityException e) { name = dev.getAddress(); }
        c.peer = name;
        c.fileDone = (it, st, f) -> record(c, it, st, null, true);
        changed();
        new Thread(() -> {
            BluetoothSocket s = null;
            String err = null;
            boolean connected = false;
            try {
                BluetoothAdapter a = adapter();
                if (a != null) a.cancelDiscovery();
                s = dev.createInsecureRfcommSocketToServiceRecord(ID);
                c.closer = s;
                try { s.connect(); } catch (IOException e) { throw new ConnectFail(e); }
                connected = true;
                BtProto.send(s.getInputStream(), s.getOutputStream(), myName(), items, c);
            } catch (ConnectFail e) {
                if (!c.cancelled) err = friendly(e, true);
            } catch (IOException | RuntimeException e) {
                if (!c.cancelled) err = friendly(e, false);
            } finally {
                if (s != null) try { s.close(); } catch (IOException ignored) { }
            }
            finish(c, true, err, connected);
        }, "bt-send").start();
        return true;
    }

    private static final class ConnectFail extends IOException { ConnectFail(IOException e) { super(e); } }

    // ---------------------------------------------------------------- receiving

    static void startListening(Context ctx) {
        init(ctx);
        if (listening) return;
        BluetoothAdapter a = adapter();
        if (a == null || !a.isEnabled()) return;
        listening = true;
        BtService.start(app);
        changed();
        new Thread(() -> {
            long idle = System.currentTimeMillis();
            int quick = 0;
            try {
                BluetoothServerSocket ss = a.listenUsingInsecureRfcommWithServiceRecord("Archivitos", ID);
                server = ss;
                cleanPartials();
                while (listening && System.currentTimeMillis() - idle < IDLE_MS && a.isEnabled()) {
                    long t0 = System.currentTimeMillis();
                    BluetoothSocket s;
                    try { s = ss.accept(30000); }
                    catch (IOException e) {
                        if (System.currentTimeMillis() - t0 < 1000 && ++quick > 5) break;
                        continue;
                    }
                    quick = 0;
                    handle(s);
                    idle = System.currentTimeMillis();
                }
            } catch (IOException | RuntimeException e) {
                if (listening) { result = "No se pudo activar la recepción: " + (e instanceof SecurityException ? "falta el permiso de Bluetooth" : "revisa que el Bluetooth esté encendido"); resultOk = false; }
            } finally {
                BluetoothServerSocket ss = server;
                server = null;
                if (ss != null) try { ss.close(); } catch (IOException ignored) { }
                listening = false;
                BtService.refresh(app);
                BtService.stopIfIdle(app);
                changed();
            }
        }, "bt-listen").start();
    }

    static void stopListening() {
        listening = false;
        BluetoothServerSocket ss = server;
        if (ss != null) try { ss.close(); } catch (IOException ignored) { }
        changed();
    }

    private static void handle(BluetoothSocket s) {
        if (active != null) { try { s.close(); } catch (IOException ignored) { } return; }
        final BtProto.Control c = begin(false);
        c.closer = s;
        c.fileDone = (it, st, f) -> record(c, it, st, f, false);
        changed();
        String err = null;
        try {
            BtProto.receive(s.getInputStream(), s.getOutputStream(), myName(), (sender, items) -> {
                Incoming in = new Incoming(sender, items);
                pending = in;
                BtService.ask(app, in);
                changed();
                boolean ok = in.await(90_000);
                if (!ok) in.decide(false);
                pending = null;
                BtService.clearAsk(app);
                return ok;
            }, new InboxSink(c), c);
        } catch (IOException | RuntimeException e) {
            if (!c.cancelled) err = friendly(e, false);
        } finally {
            try { s.close(); } catch (IOException ignored) { }
        }
        finish(c, false, err, true);
    }

    static void cancel() {
        BtProto.Control c = active;
        if (c != null) c.cancel();
        Incoming in = pending;
        if (in != null) in.decide(false);
    }

    private static void cleanPartials() {
        File[] fs = new File(Store.HOME, "bt/partial").listFiles();
        long old = System.currentTimeMillis() - 7L * 24 * 3600 * 1000;
        if (fs != null) for (File f : fs) if (f.lastModified() < old) f.delete();
    }

    /** Where received files land; partial files stay apart so an interrupted one can continue later. */
    private static final class InboxSink implements BtProto.Sink {
        private final BtProto.Control c;
        private final File base = inbox();
        private final File parts = new File(Store.HOME, "bt/partial");

        InboxSink(BtProto.Control c) { this.c = c; parts.mkdirs(); }

        private File part(String rel, long size) {
            try {
                byte[] h = MessageDigest.getInstance("SHA-1").digest((c.peer + "|" + rel + "|" + size).getBytes("UTF-8"));
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < 12; i++) sb.append(String.format("%02x", h[i]));
                return new File(parts, sb + ".part");
            } catch (Exception e) { throw new IllegalStateException(e); }
        }

        private File target(String rel) throws IOException {
            File t = new File(base, rel);
            if (!t.getCanonicalPath().startsWith(base.getCanonicalPath() + "/")) throw new IOException("Ruta no permitida");
            return t;
        }

        @Override public boolean exists(String rel, long size) {
            try { File f = target(rel); return f.isFile() && f.length() == size; } catch (IOException e) { return false; }
        }
        @Override public long partialLength(String rel, long size) { File f = part(rel, size); return f.isFile() ? f.length() : 0; }
        @Override public InputStream readPart(String rel, long size) throws IOException { return new FileInputStream(part(rel, size)); }
        @Override public OutputStream openPart(String rel, long size, long offset) throws IOException {
            File p = part(rel, size);
            if (offset == 0 && p.exists()) p.delete();
            if (!parts.isDirectory() && !parts.mkdirs()) throw new IOException("No se puede guardar aquí");
            return new FileOutputStream(p, offset > 0);
        }
        @Override public File finish(String rel, long size) throws IOException {
            File t = target(rel);
            File dir = t.getParentFile();
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("No se pudo crear la carpeta Bluetooth");
            File dest = Util.unique(dir, t.getName());
            File p = part(rel, size);
            if (!Util.rename(p, dest)) throw new IOException("No se pudo guardar el archivo");
            return dest;
        }
        @Override public void discard(String rel, long size) { part(rel, size).delete(); }
    }

    // ---------------------------------------------------------------- helpers for the screens

    static String size(long n) {
        if (n >= 1L << 30) return String.format(Locale.getDefault(), "%.2f GB", n / 1073741824.0);
        if (n >= 1 << 20) return String.format(Locale.getDefault(), "%.1f MB", n / 1048576.0);
        if (n >= 1024) return (n / 1024) + " KB";
        return n + " B";
    }

    static String eta(long sec) {
        if (sec < 0) return "—";
        if (sec >= 3600) return (sec / 3600) + " h " + (sec % 3600 / 60) + " min";
        if (sec >= 60) return (sec / 60) + " min " + (sec % 60) + " s";
        return sec + " s";
    }

    static void open(Activity a, File f) {
        if (!f.exists()) { Util.toast(a, "El archivo ya no está en el teléfono"); return; }
        try {
            if (Util.isMedia(f)) {
                ViewerActivity.sequence = new ArrayList<>(Collections.singletonList(f));
                a.startActivity(new Intent(a, ViewerActivity.class).putExtra("path", f.getPath()));
            } else if (ReadLib.isBookName(f.getName())) ReadLib.openFile(a, f);
            else if (Archives.isArchive(f)) a.startActivity(new Intent(a, ArchiveViewActivity.class).putExtra("path", f.getPath()));
            else a.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(ArchiveProvider.uri(f), ArchiveProvider.mime(f))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (RuntimeException e) { Util.toast(a, "No hay una app para abrir este archivo"); }
    }

    /** Opens the Bluetooth screen ready to send these files (used by the other sections). */
    static void sendFiles(Activity a, List<File> files) {
        String[] p = new String[files.size()];
        for (int i = 0; i < p.length; i++) p[i] = files.get(i).getPath();
        a.startActivity(new Intent(a, BluetoothActivity.class).putExtra("paths", p));
    }
}
