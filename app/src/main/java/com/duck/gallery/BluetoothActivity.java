package com.duck.gallery;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Bluetooth section: send photos, music, documents or any file to another phone, receive and see what arrived. */
public class BluetoothActivity extends Activity {
    private static final int PICK = 41;
    private LinearLayout body;
    private TextView status;
    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        Look.apply(this);
        super.onCreate(b);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        page.setBackgroundColor(Look.background());

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(4), dp(4), dp(4), 0);
        top.addView(Ui.icon(this, R.drawable.ic_back, this::finish), dp(48), dp(48));
        TextView t = Ui.text(this, "Bluetooth", 24, Look.text(), Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(6), 0, 0, 0);
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(Ui.icon(this, R.drawable.ic_settings, () -> open(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))), dp(48), dp(48));
        page.addView(top);

        ScrollView sv = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(8), dp(16), dp(32));
        sv.addView(body, -1, -2);
        page.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(page);
    }

    @Override protected void onResume() { super.onResume(); build(); }

    private boolean on() {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        return a != null && a.isEnabled();
    }

    private void build() {
        body.removeAllViews();
        boolean has = BluetoothAdapter.getDefaultAdapter() != null;

        // Hero card
        LinearLayout hero = new LinearLayout(this);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setPadding(dp(18), dp(18), dp(18), dp(18));
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR, new int[]{0xFF3D7BF0, 0xFF7B4DE8});
        g.setCornerRadius(dp(26));
        hero.setBackground(g);
        FrameLayout circle = new FrameLayout(this);
        circle.setBackground(Ui.round(this, 0x33FFFFFF, 30));
        ImageView ic = new ImageView(this);
        ic.setImageResource(R.drawable.ic_bluetooth);
        ic.setColorFilter(Color.WHITE);
        circle.addView(ic, new FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER));
        hero.addView(circle, dp(60), dp(60));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(16), 0, dp(8), 0);
        TextView h1 = Ui.text(this, "Envía y recibe sin Internet", 18, Color.WHITE, Gravity.START);
        h1.setTypeface(Typeface.DEFAULT_BOLD);
        words.addView(h1);
        status = Ui.text(this, !has ? "Este teléfono no tiene Bluetooth" : on() ? "● Bluetooth activado" : "○ Bluetooth apagado · toca para activarlo", 13, 0xFFE8EEFF, Gravity.START);
        status.setPadding(0, dp(4), 0, 0);
        words.addView(status);
        hero.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        hero.setOnClickListener(v -> open(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        body.addView(hero, new LinearLayout.LayoutParams(-1, -2));

        // Send
        section("Enviar a otro celular");
        LinearLayout r1 = row(), r2 = row();
        r1.addView(tile(R.drawable.ic_photos, 0xFF8E44C8, "Fotos y videos", "De tu galería", () -> pick(new String[]{"image/*", "video/*"})), cell());
        r1.addView(tile(R.drawable.ic_music, 0xFF1F9E8F, "Música", "Canciones y audios", () -> pick(new String[]{"audio/*"})), cell());
        r2.addView(tile(R.drawable.ic_doc, 0xFF2F7DE1, "Documentos", "PDF, textos, libros", () -> pick(new String[]{"application/pdf", "text/*", "application/msword",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/epub+zip", "application/vnd.ms-excel",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.ms-powerpoint",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation"})), cell());
        r2.addView(tile(R.drawable.ic_file, 0xFFE0A030, "Cualquier archivo", "Zips, apps, todo", () -> pick(new String[]{"*/*"})), cell());
        body.addView(r1);
        body.addView(r2);

        // Receive
        section("Recibir");
        LinearLayout rec = card();
        TextView steps = Ui.text(this, "1. Pulsa «Hacer visible».\n2. En el otro celular elige este teléfono y envía.\n3. Acepta la recepción cuando salga el aviso.", 14, Look.text(), Gravity.START);
        steps.setLineSpacing(dp(3), 1f);
        rec.addView(steps);
        TextView vis = Ui.text(this, "Hacer visible por 5 minutos", 15, Color.WHITE, Gravity.CENTER);
        vis.setTypeface(Typeface.DEFAULT_BOLD);
        vis.setBackground(Ui.round(this, Ui.BLUE, 24));
        vis.setOnClickListener(v -> {
            if (BluetoothAdapter.getDefaultAdapter() == null) { Util.toast(this, "Este teléfono no tiene Bluetooth"); return; }
            open(new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300));
        });
        LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(-1, dp(48));
        vl.topMargin = dp(12);
        rec.addView(vis, vl);
        body.addView(rec);

        // Received files
        File dir = receivedDir();
        File[] fs = dir == null ? null : dir.listFiles(File::isFile);
        section("Recibidos");
        LinearLayout got = card();
        if (fs == null || fs.length == 0) {
            got.addView(Ui.text(this, "Aún no has recibido archivos por Bluetooth.", 14, 0xFF999999, Gravity.START));
        } else {
            Arrays.sort(fs, Comparator.comparingLong(File::lastModified).reversed());
            for (int i = 0; i < Math.min(8, fs.length); i++) got.addView(fileRow(fs[i]));
            {
                TextView all = Ui.text(this, "Ver todos en el Archivador (" + fs.length + ")", 14, Ui.BLUE, Gravity.START);
                all.setTypeface(Typeface.DEFAULT_BOLD);
                all.setPadding(dp(4), dp(12), 0, dp(4));
                all.setOnClickListener(v -> startActivity(new Intent(this, ArchiveActivity.class).putExtra("open", dir.getPath())));
                got.addView(all);
            }
        }
        body.addView(got);
        TextView note = Ui.text(this, "El otro celular no necesita tener Archivitos. La primera vez hay que emparejar los dos teléfonos.", 12, 0xFF999999, Gravity.START);
        note.setPadding(dp(4), dp(14), dp(4), 0);
        body.addView(note);
    }

    private File receivedDir() {
        File[] cands = {new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Bluetooth"),
                new File(Environment.getExternalStorageDirectory(), "Bluetooth")};
        for (File f : cands) if (f.isDirectory()) return f;
        return null;
    }

    // ---- widgets ----

    private void section(String s) {
        TextView t = Ui.text(this, s, 15, Ui.BLUE, Gravity.START);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(4), dp(22), 0, dp(8));
        body.addView(t);
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    private LinearLayout.LayoutParams cell() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        return lp;
    }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Ui.round(this, Look.card(), 22));
        l.setPadding(dp(16), dp(16), dp(16), dp(16));
        return l;
    }

    private View tile(int icon, int color, String name, String sub, Runnable run) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setBackground(Ui.round(this, Look.card(), 22));
        t.setPadding(dp(16), dp(16), dp(12), dp(16));
        FrameLayout c = new FrameLayout(this);
        c.setBackground(Ui.round(this, color, 22));
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(Color.WHITE);
        c.addView(i, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
        t.addView(c, dp(46), dp(46));
        TextView n = Ui.text(this, name, 16, Look.text(), Gravity.START);
        n.setTypeface(Typeface.DEFAULT_BOLD);
        n.setPadding(0, dp(12), 0, 0);
        t.addView(n);
        TextView s = Ui.text(this, sub, 12, 0xFF999999, Gravity.START);
        s.setPadding(0, dp(2), 0, 0);
        t.addView(s);
        t.setOnClickListener(v -> run.run());
        return t;
    }

    private View fileRow(File f) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(6), 0, dp(6));
        ImageView th = new ImageView(this);
        th.setScaleType(ImageView.ScaleType.CENTER_CROP);
        th.setBackground(Ui.round(this, Look.popup(), 12));
        th.setClipToOutline(true);
        th.setImageResource(Util.isMedia(f) ? R.drawable.ic_photos : R.drawable.ic_file);
        th.setColorFilter(Look.text());
        th.setPadding(dp(11), dp(11), dp(11), dp(11));
        if (Util.isMedia(f)) { th.setColorFilter(null); th.setPadding(0, 0, 0, 0); Thumbs.load(th, f, f.lastModified(), dp(46)); }
        r.addView(th, dp(46), dp(46));
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setPadding(dp(12), 0, 0, 0);
        TextView n = Ui.text(this, f.getName(), 15, Look.text(), Gravity.START);
        n.setMaxLines(1);
        n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        w.addView(n);
        w.addView(Ui.text(this, ReadLib.sizeText(f.length()), 12, 0xFF999999, Gravity.START));
        r.addView(w, new LinearLayout.LayoutParams(0, -2, 1));
        r.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(ArchiveProvider.uri(f), ArchiveProvider.mime(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            open(i);
        });
        return r;
    }

    private void open(Intent i) {
        try { startActivity(i); } catch (RuntimeException e) { Util.toast(this, "No se pudo abrir"); }
    }

    // ---- sending ----

    private void pick(String[] mimes) {
        if (BluetoothAdapter.getDefaultAdapter() == null) { Util.toast(this, "Este teléfono no tiene Bluetooth"); return; }
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mimes.length == 1 ? mimes[0] : "*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (mimes.length > 1) pick.putExtra(Intent.EXTRA_MIME_TYPES, mimes);
        startActivityForResult(pick, PICK);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req != PICK || res != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        if (uris.isEmpty()) return;
        Intent s = uris.size() == 1 ? new Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.get(0))
                : new Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, new ArrayList<>(uris));
        s.setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        ClipData cd = ClipData.newRawUri("", uris.get(0));
        for (int i = 1; i < uris.size(); i++) cd.addItem(new ClipData.Item(uris.get(i)));
        s.setClipData(cd);
        for (ResolveInfo r : getPackageManager().queryIntentActivities(s, 0)) {
            ActivityInfo ai = r.activityInfo;
            if (ai != null && ai.packageName.toLowerCase().contains("bluetooth")) {
                s.setClassName(ai.packageName, ai.name);
                try { startActivity(s); return; } catch (RuntimeException e) { s.setComponent(null); }
            }
        }
        Util.toast(this, "Elige Bluetooth en la lista");
        open(Intent.createChooser(s, "Enviar por Bluetooth"));
    }
}
