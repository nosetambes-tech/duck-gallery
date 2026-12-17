package com.duck.gallery;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.database.Cursor;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.*;
import java.util.*;

/**
 * Appears when another app shares photos with Archivitos: shows what the photos give away and
 * lets the person send clean copies on, or save them.
 */
public class CleanShareActivity extends Activity {
    private final List<File> inputs = new ArrayList<>();
    private TextView info;
    private LinearLayout buttons;

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER);
        page.setFitsSystemWindows(true);
        page.setBackgroundColor(Look.background());
        page.setPadding(Ui.dp(this, 28), 0, Ui.dp(this, 28), 0);
        TextView title = Ui.text(this, "Quitar metadatos", 26, Look.text(), Gravity.CENTER);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        page.addView(title);
        info = Ui.text(this, "Preparando…", 16, 0xFF999999, Gravity.CENTER);
        info.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 24));
        page.addView(info);
        buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.VERTICAL);
        page.addView(buttons, -1, -2);
        setContentView(page);

        Intent in = getIntent();
        final List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(in.getAction())) {
            Uri u = in.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        } else {
            ArrayList<Uri> l = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (l != null) uris.addAll(l);
        }
        if (uris.isEmpty()) { Util.toast(this, "No llegó ninguna foto"); finish(); return; }
        new Thread(() -> {
            File dir = new File(getCacheDir(), "incoming");
            dir.mkdirs();
            File[] old = dir.listFiles();
            if (old != null) for (File f : old) f.delete();
            for (Uri u : uris) {
                try { inputs.add(copy(u, dir)); } catch (IOException | RuntimeException ignored) { }
            }
            List<String> found = inputs.isEmpty() ? new ArrayList<>() : Metadata.found(inputs.get(0));
            runOnUiThread(() -> ready(found));
        }).start();
    }

    private File copy(Uri u, File dir) throws IOException {
        String name = null;
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (RuntimeException ignored) { }
        if (name == null || name.isEmpty()) name = "foto_" + System.nanoTime() + ".jpg";
        name = name.replace('/', '_');
        if (!Metadata.isPhoto(new File(name))) name += ".jpg";
        File out = Util.unique(dir, name);
        try (InputStream in = getContentResolver().openInputStream(u); OutputStream o = new FileOutputStream(out)) {
            if (in == null) throw new IOException();
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
        }
        return out;
    }

    private void ready(List<String> found) {
        if (inputs.isEmpty()) { Util.toast(this, "No se pudieron leer las fotos"); finish(); return; }
        String text = inputs.size() == 1 ? "1 foto" : inputs.size() + " fotos";
        text += found.isEmpty() ? "\nNo se vieron datos privados, pero se limpiará cualquier dato oculto."
                : "\n\nLa primera contiene:\n• " + android.text.TextUtils.join("\n• ", found);
        info.setText(text);
        button("Compartir sin metadatos", true, () -> {
            Shares.cleanAndSend(this, inputs);
        });
        button("Guardar copia limpia", false, this::save);
        button("Cancelar", false, this::finish);
    }

    private void button(String label, boolean primary, Runnable run) {
        TextView t = Ui.text(this, label, 17, primary ? 0xFFFFFFFF : Look.text(), Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setBackground(Ui.round(this, primary ? Ui.BLUE : Look.card(), 28));
        t.setOnClickListener(v -> run.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 54));
        lp.bottomMargin = Ui.dp(this, 10);
        buttons.addView(t, lp);
    }

    private void save() {
        File dir = new File(Util.ROOT, "Pictures/Sin metadatos");
        final List<File> made = new ArrayList<>();
        Work.run(this, "Guardando…", p -> {
            for (File f : inputs) made.add(Metadata.strip(f, dir));
        }, err -> {
            if (err == null) {
                Util.scan(this, made.toArray(new File[0]));
                Util.toast(this, "Guardado en Pictures/Sin metadatos");
                finish();
            } else Work.say(this, "No se pudo guardar", Work.message(err));
        });
    }
}
