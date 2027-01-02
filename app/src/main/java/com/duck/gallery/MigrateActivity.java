package com.duck.gallery;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Change of phone: packs every photo and video, with its album, into one ".duckbak" file and unpacks such a file
 * on another phone. Photos keep their album (folder) and favorites are restored.
 * Not included: the vault, locked photos, notes and app settings.
 */
public class MigrateActivity extends Activity {
    private static final int MAKE = 4101, TAKE = 4102;
    private static final byte[] MAGIC = "DUCKBAK1".getBytes(StandardCharsets.US_ASCII);

    private LinearLayout root;
    private TextView status, detail;
    private ProgressBar bar;
    private View buttons, cancelBtn;
    private volatile boolean cancel, busy;
    private Uri lastUri;

    private int dp(float v) { return Ui.dp(this, v); }
    private int grey() { return Look.light ? 0xFF666666 : 0xFF9A9A9A; }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(Look.background());
        setContentView(root);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(4), dp(8), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, this::leave), dp(48), dp(48));
        TextView t = Ui.text(this, "Cambiar de celular", 20, Look.text(), Gravity.START);
        t.setTypeface(Look.bold());
        t.setPadding(dp(6), 0, 0, 0);
        top.addView(t);
        root.addView(top, -1, dp(52));

        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(10), dp(16), dp(20));
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));

        TextView how = Ui.text(this, "1. En este celular crea un archivo con todas tus fotos y videos, con sus álbumes.\n"
                + "2. Mándalo al otro celular (Bluetooth, Quick Share, cable, nube…).\n"
                + "3. En el otro celular abre Archivitos y elige «Importar archivo». Tus fotos aparecen en los mismos álbumes.", 14, grey(), Gravity.START);
        how.setLineSpacing(0, 1.15f);
        how.setPadding(0, 0, 0, dp(14));
        body.addView(how);

        buttons = new LinearLayout(this);
        ((LinearLayout) buttons).setOrientation(LinearLayout.VERTICAL);
        ((LinearLayout) buttons).addView(big(R.drawable.ic_download, 0xFF3B82F6, "Crear archivo de mis fotos",
                "Guarda todo en un solo archivo .duckbak", this::startMake));
        ((LinearLayout) buttons).addView(big(R.drawable.ic_move, 0xFF2FB36B, "Importar archivo",
                "Elige un .duckbak que recibiste", this::startTake));
        body.addView(buttons);

        status = Ui.text(this, "", 17, Look.text(), Gravity.CENTER);
        status.setTypeface(Look.bold());
        status.setPadding(0, dp(22), 0, dp(4));
        body.addView(status);
        detail = Ui.text(this, "", 13, grey(), Gravity.CENTER);
        body.addView(detail);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setVisibility(View.GONE);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, dp(6));
        bl.topMargin = dp(12);
        body.addView(bar, bl);
        cancelBtn = Ui.pill(this, "Cancelar", () -> { cancel = true; detail.setText("Cancelando…"); });
        cancelBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, -2);
        cl.gravity = Gravity.CENTER_HORIZONTAL;
        cl.topMargin = dp(14);
        body.addView(cancelBtn, cl);

        TextView note = Ui.text(this, "No incluye la bóveda, las fotos con candado, las notas ni los ajustes. Mientras trabaja, deja la pantalla encendida y no cierres la app.", 12, grey(), Gravity.START);
        note.setPadding(0, dp(24), 0, 0);
        body.addView(note);
    }

    private View big(int icon, int color, String title, String sub, Runnable run) {
        LinearLayout row = Ui.press(new LinearLayout(this));
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(14), dp(14), dp(14));
        row.setBackground(Ui.round(this, Look.card(), 22));
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(0xFFFFFFFF);
        i.setPadding(dp(13), dp(13), dp(13), dp(13));
        i.setBackground(Ui.round(this, color, 28));
        row.addView(i, dp(54), dp(54));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), 0, 0, 0);
        TextView a = Ui.text(this, title, 17, Look.text(), Gravity.START);
        a.setTypeface(Look.bold());
        col.addView(a);
        col.addView(Ui.text(this, sub, 13, grey(), Gravity.START));
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        row.setOnClickListener(v -> { if (!busy) run.run(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(10);
        row.setLayoutParams(lp);
        return row;
    }

    private void leave() {
        if (busy) Util.confirm(this, "Hay un proceso en marcha. ¿Cancelarlo y salir?", () -> { cancel = true; finish(); });
        else finish();
    }

    @Override public void onBackPressed() { leave(); }

    // ------------------------------------------------------------------ create

    private void startMake() {
        String name = "Archivitos-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date()) + ".duckbak";
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, name);
        startActivityForResult(i, MAKE);
    }

    private void startTake() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        startActivityForResult(i, TAKE);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        if (req == MAKE) make(data.getData());
        else if (req == TAKE) take(data.getData());
    }

    private void working(String what) {
        busy = true;
        cancel = false;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buttons.setVisibility(View.GONE);
        bar.setVisibility(View.VISIBLE);
        bar.setProgress(0);
        cancelBtn.setVisibility(View.VISIBLE);
        status.setText(what);
        detail.setText("");
    }

    private void finished(String title, String info, Runnable extra) {
        busy = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        bar.setVisibility(View.GONE);
        cancelBtn.setVisibility(View.GONE);
        buttons.setVisibility(View.VISIBLE);
        status.setText(title);
        detail.setText(info);
        if (extra != null) extra.run();
    }

    private void progress(long done, long total, String line) {
        runOnUiThread(() -> {
            bar.setProgress(total <= 0 ? 0 : (int) (done * 1000L / total));
            detail.setText(line + "\n" + Formatter.formatFileSize(this, done) + " de " + Formatter.formatFileSize(this, total));
        });
    }

    private static String relative(File f) {
        String root = Util.ROOT.getPath();
        String p = f.getPath();
        return p.startsWith(root + "/") ? p.substring(root.length() + 1) : null;
    }

    private void make(final Uri uri) {
        working("Preparando…");
        new Thread(() -> {
            boolean ok = false;
            String error = null;
            int written = 0;
            long total = 0;
            try {
                Library lib = Library.cached != null ? Library.cached : Library.scan();
                List<File> files = new ArrayList<>();
                for (File f : lib.media) {
                    if (f.isFile() && !PhotoLock.is(f) && !Vault.inVault(f) && relative(f) != null) files.add(f);
                }
                for (File f : files) total += f.length();
                final long allBytes = total;
                final int count = files.size();
                if (count == 0) throw new IOException("No hay fotos ni videos para guardar");
                runOnUiThread(() -> status.setText("Guardando " + count + " archivos…"));

                Set<String> favs = Store.favorites();
                try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(getContentResolver().openOutputStream(uri, "wt"), 1 << 17))) {
                    out.write(MAGIC);
                    out.writeInt(count);
                    out.writeLong(allBytes);
                    byte[] buf = new byte[1 << 16];
                    long done = 0;
                    for (File f : files) {
                        if (cancel) break;
                        long len = f.length();
                        out.writeByte(1);
                        out.writeUTF(relative(f));
                        out.writeLong(f.lastModified());
                        out.writeLong(len);
                        long left = len;
                        try (InputStream in = new FileInputStream(f)) {
                            while (left > 0) {
                                int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                                if (n < 0) break;
                                out.write(buf, 0, n);
                                left -= n;
                                done += n;
                                if (cancel) break;
                            }
                        } catch (IOException e) {
                            // unreadable file: keep the stream consistent by padding with zeros, the importer will still get the rest
                        }
                        while (left > 0 && !cancel) { int n = (int) Math.min(buf.length, left); out.write(buf, 0, n); left -= n; }
                        written++;
                        if (written % 5 == 0 || len > (1 << 22)) progress(done, allBytes, written + " de " + count + " archivos");
                    }
                    if (!cancel) {
                        List<String> rel = new ArrayList<>();
                        for (String p : favs) { String r = relative(new File(p)); if (r != null) rel.add(r); }
                        out.writeByte(2);
                        out.writeInt(rel.size());
                        for (String r : rel) out.writeUTF(r);
                        out.writeByte(0);
                        ok = true;
                    }
                }
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final boolean good = ok;
            final String err = error;
            final int n = written;
            final long bytes = total;
            runOnUiThread(() -> {
                if (good) {
                    lastUri = uri;
                    finished("¡Archivo listo!", n + " archivos · " + Formatter.formatFileSize(this, bytes), () -> share(uri));
                } else {
                    try { DocumentsContract.deleteDocument(getContentResolver(), uri); } catch (Exception ignored) { }
                    finished(cancel ? "Cancelado" : "No se pudo crear el archivo", cancel ? "No se guardó nada." : String.valueOf(err), null);
                }
            });
        }, "migrate-make").start();
    }

    private void share(Uri uri) {
        new Dlg(this).setTitle("Archivo creado")
                .setMessage("Ya puedes mandarlo al otro celular.")
                .setPositiveButton("Enviar", (d, w) -> {
                    Intent s = new Intent(Intent.ACTION_SEND).setType("application/octet-stream")
                            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(s, "Enviar archivo"));
                })
                .setNegativeButton("Después", null).show();
    }

    // ------------------------------------------------------------------ import

    private void take(final Uri uri) {
        working("Leyendo archivo…");
        new Thread(() -> {
            int added = 0, skipped = 0, bad = 0;
            long total = 0;
            String error = null;
            boolean complete = false;
            List<File> fresh = new ArrayList<>();
            try {
                String rootCanon = Util.ROOT.getCanonicalPath();
                try (DataInputStream in = new DataInputStream(new BufferedInputStream(getContentResolver().openInputStream(uri), 1 << 17))) {
                    byte[] magic = new byte[MAGIC.length];
                    in.readFully(magic);
                    if (!Arrays.equals(magic, MAGIC)) throw new IOException("Este archivo no es de Archivitos (.duckbak)");
                    final int count = in.readInt();
                    total = in.readLong();
                    final long allBytes = total;
                    long free = new StatFs(Util.ROOT.getPath()).getAvailableBytes();
                    if (allBytes > free) throw new IOException("No hay espacio: hacen falta " + Formatter.formatFileSize(this, allBytes)
                            + " y quedan " + Formatter.formatFileSize(this, free));
                    runOnUiThread(() -> status.setText("Importando " + count + " archivos…"));
                    byte[] buf = new byte[1 << 16];
                    long done = 0;
                    int seen = 0;
                    List<File> favs = new ArrayList<>();
                    while (!cancel) {
                        int type = in.readUnsignedByte();
                        if (type == 0) { complete = true; break; }
                        if (type == 2) {
                            int n = in.readInt();
                            for (int i = 0; i < n; i++) {
                                File f = safe(in.readUTF(), rootCanon);
                                if (f != null) favs.add(f);
                            }
                            continue;
                        }
                        if (type != 1) throw new IOException("El archivo está dañado");
                        String rel = in.readUTF();
                        long mtime = in.readLong();
                        long len = in.readLong();
                        File dest = safe(rel, rootCanon);
                        seen++;
                        if (dest == null) { skipFully(in, len); bad++; done += len; continue; }
                        if (dest.isFile() && dest.length() == len) { skipFully(in, len); skipped++; done += len; continue; }
                        File dir = dest.getParentFile();
                        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("No se pudo crear la carpeta " + dir.getName());
                        if (dest.exists()) dest = Util.unique(dir, dest.getName());
                        File part = new File(dir, "." + dest.getName() + ".part");
                        long left = len;
                        try (OutputStream out = new FileOutputStream(part)) {
                            while (left > 0) {
                                int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                                if (n < 0) throw new EOFException("El archivo está incompleto");
                                out.write(buf, 0, n);
                                left -= n;
                                done += n;
                            }
                        } catch (IOException e) {
                            part.delete();
                            throw e;
                        }
                        if (!part.renameTo(dest)) { part.delete(); throw new IOException("No se pudo guardar " + dest.getName()); }
                        dest.setLastModified(mtime);
                        fresh.add(dest);
                        added++;
                        if (fresh.size() >= 40) { Util.scan(getApplicationContext(), fresh.toArray(new File[0])); fresh.clear(); }
                        if (seen % 5 == 0 || len > (1 << 22)) progress(done, allBytes, seen + " de " + count + " archivos");
                    }
                    if (!favs.isEmpty()) Store.setFavorite(favs, true);
                }
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            if (!fresh.isEmpty()) Util.scan(getApplicationContext(), fresh.toArray(new File[0]));
            Library.stale = true;
            final int a = added, s = skipped, b = bad;
            final String err = error;
            final boolean done = complete;
            runOnUiThread(() -> {
                String summary = a + " archivos nuevos" + (s > 0 ? " · " + s + " ya estaban" : "") + (b > 0 ? " · " + b + " omitidos" : "");
                if (err != null) finished("Importación incompleta", err + "\n" + summary, null);
                else if (!done) finished("Cancelado", "Lo ya importado se quedó.\n" + summary, null);
                else finished("¡Listo!", summary + "\nAbre la galería para ver tus álbumes.", null);
            });
        }, "migrate-take").start();
    }

    /** A path from the file is never trusted: it must stay inside the phone's storage folder. */
    private static File safe(String rel, String rootCanon) {
        try {
            if (rel == null || rel.isEmpty() || rel.startsWith("/") || rel.contains("\\") || rel.contains("\u0000")) return null;
            for (String part : rel.split("/")) if (part.equals("..") || part.isEmpty()) return null;
            File f = new File(Util.ROOT, rel);
            String canon = f.getCanonicalPath();
            return canon.startsWith(rootCanon + "/") ? f : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static void skipFully(DataInputStream in, long n) throws IOException {
        while (n > 0) {
            long k = in.skip(n);
            if (k <= 0) {
                if (in.read() < 0) throw new EOFException("El archivo está incompleto");
                k = 1;
            }
            n -= k;
        }
    }
}
