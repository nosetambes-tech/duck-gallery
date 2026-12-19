package com.duck.gallery;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.*;

/** Sharing photos with the choice of removing their metadata (place, camera, date) first. */
final class Shares {
    private Shares() { }

    static boolean always(Activity a) { return a.getSharedPreferences("settings", Activity.MODE_PRIVATE).getBoolean("stripAlways", false); }

    static void setAlways(Activity a, boolean on) { a.getSharedPreferences("settings", Activity.MODE_PRIVATE).edit().putBoolean("stripAlways", on).apply(); }

    static File cleanDir(Activity a) {
        File d = a.getExternalFilesDir("clean");
        if (d != null) {
            d.mkdirs();
            File[] old = d.listFiles();
            long limit = System.currentTimeMillis() - 24L * 3600 * 1000;
            if (old != null) for (File f : old) if (f.lastModified() < limit) f.delete();
        }
        return d;
    }

    /** Asks "without metadata or original?" when the files include photos; runs {@code original} for the original. */
    static void ask(Activity a, List<File> files, Runnable original) {
        File first = null;
        for (File f : files) if (Metadata.isPhoto(f)) { first = f; break; }
        if (first == null) { original.run(); return; }
        boolean withGps = false;
        if (always(a) && MetaLab.rule(a, "askgps", true))
            for (File f : files) if (Metadata.isPhoto(f) && MetaLab.hasGps(f)) { withGps = true; break; }
        if (always(a) && !withGps) { cleanAndSend(a, files); return; }
        List<String> found = Metadata.found(first);
        final File preview = first;
        final float dp = a.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.round(a, Look.dialog(), 30));
        box.setPadding((int) (22 * dp), (int) (22 * dp), (int) (22 * dp), (int) (12 * dp));
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView shield = new ImageView(a);
        shield.setImageResource(R.drawable.ic_lock);
        shield.setColorFilter(Color.WHITE);
        shield.setPadding((int) (10 * dp), (int) (10 * dp), (int) (10 * dp), (int) (10 * dp));
        shield.setBackground(Ui.round(a, Ui.BLUE, 22));
        head.addView(shield, (int) (44 * dp), (int) (44 * dp));
        LinearLayout titles = new LinearLayout(a);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding((int) (14 * dp), 0, 0, 0);
        TextView title = Ui.text(a, files.size() > 1 ? "Compartir " + files.size() + " fotos" : "Compartir foto", 20, Look.text(), Gravity.START);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titles.addView(title);
        titles.addView(Ui.text(a, found.isEmpty() ? "Sin datos privados visibles" : found.size() + (found.size() == 1 ? " dato privado" : " datos privados"), 13, 0xFF999999, Gravity.START));
        head.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        box.addView(head);

        LinearLayout info = new LinearLayout(a);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setBackground(Ui.round(a, Look.card(), 20));
        info.setPadding((int) (10 * dp), (int) (10 * dp), (int) (14 * dp), (int) (10 * dp));
        ImageView im = new ImageView(a);
        im.setScaleType(ImageView.ScaleType.CENTER_CROP);
        im.setClipToOutline(true);
        im.setBackground(Ui.round(a, Look.popup(), 14));
        Thumbs.load(im, preview, preview.lastModified(), (int) (160 * dp));
        info.addView(im, (int) (76 * dp), (int) (76 * dp));
        LinearLayout lines = new LinearLayout(a);
        lines.setOrientation(LinearLayout.VERTICAL);
        lines.setPadding((int) (14 * dp), 0, 0, 0);
        if (found.isEmpty()) {
            TextView none = Ui.text(a, "No se vio ubicación, cámara ni fecha, pero otros formatos pueden guardar datos ocultos.", 13, Look.text(), Gravity.START);
            lines.addView(none);
        } else {
            for (int i = 0; i < Math.min(found.size(), 5); i++) {
                TextView l = Ui.text(a, "•  " + found.get(i), 13, Look.text(), Gravity.START);
                l.setSingleLine();
                l.setEllipsize(android.text.TextUtils.TruncateAt.END);
                lines.addView(l);
            }
            if (found.size() > 5) lines.addView(Ui.text(a, "y " + (found.size() - 5) + " más…", 12, 0xFF999999, Gravity.START));
        }
        info.addView(lines, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, -2);
        il.setMargins(0, (int) (16 * dp), 0, (int) (14 * dp));
        box.addView(info, il);
        if (files.size() > 1) {
            TextView more = Ui.text(a, "Se muestra la primera foto; se limpian todas.", 12, 0xFF999999, Gravity.START);
            more.setPadding(0, 0, 0, (int) (10 * dp));
            box.addView(more);
        }

        Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        TextView clean = Ui.text(a, "Quitar metadatos y enviar", 16, Color.WHITE, Gravity.CENTER);
        clean.setTypeface(Typeface.DEFAULT_BOLD);
        clean.setBackground(Ui.round(a, Ui.BLUE, 25));
        clean.setOnClickListener(v -> { d.dismiss(); cleanAndSend(a, files); });
        box.addView(clean, new LinearLayout.LayoutParams(-1, (int) (50 * dp)));
        TextView orig = Ui.text(a, "Enviar original", 16, Look.text(), Gravity.CENTER);
        orig.setBackground(Ui.round(a, Look.card(), 25));
        orig.setOnClickListener(v -> { d.dismiss(); original.run(); });
        LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(-1, (int) (50 * dp));
        ol.topMargin = (int) (8 * dp);
        box.addView(orig, ol);
        TextView lab = Ui.text(a, "Analizar en el laboratorio", 14, Ui.BLUE, Gravity.CENTER);
        lab.setOnClickListener(v -> { d.dismiss(); a.startActivity(new Intent(a, MetaLabActivity.class).putExtra("path", preview.getPath())); });
        box.addView(lab, new LinearLayout.LayoutParams(-1, (int) (42 * dp)));
        TextView cancel = Ui.text(a, "Cancelar", 15, 0xFF999999, Gravity.CENTER);
        cancel.setOnClickListener(v -> d.dismiss());
        box.addView(cancel, new LinearLayout.LayoutParams(-1, (int) (46 * dp)));
        d.setContentView(box);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        d.show();
        w.setLayout(a.getResources().getDisplayMetrics().widthPixels - (int) (40 * dp), -2);
    }

    static void cleanAndSend(Activity a, List<File> files) {
        File dir = cleanDir(a);
        if (dir == null) { Util.toast(a, "No hay almacenamiento disponible"); return; }
        final List<File> ready = new ArrayList<>();
        Work.run(a, "Quitando metadatos…", p -> {
            int n = 0;
            for (File f : files) {
                if (p.cancelled()) throw new Archives.Cancelled();
                p.step(n++, files.size(), f.getName());
                ready.add(Metadata.isPhoto(f) ? MetaLab.cleanForShare(a, f, dir) : f);
            }
        }, err -> {
            if (err == null) send(a, ready);
            else if (!(err instanceof Archives.Cancelled)) Work.say(a, "No se pudo preparar", Work.message(err));
        });
    }

    static void send(Activity a, List<File> files) {
        if (files.isEmpty()) return;
        List<Uri> uris = new ArrayList<>();
        boolean video = false, photo = false;
        for (File f : files) {
            uris.add(ArchiveProvider.uri(f));
            if (Util.isVideo(f)) video = true; else photo = true;
        }
        Intent send = new Intent(uris.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE);
        send.setType(video && photo ? "*/*" : video ? "video/*" : "image/*");
        if (uris.size() == 1) send.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, new ArrayList<>(uris));
        ClipData clip = ClipData.newRawUri("", uris.get(0));
        for (int i = 1; i < uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
        send.setClipData(clip);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Intent chooser = Intent.createChooser(send, "Enviar sin metadatos");
        chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new ComponentName[]{new ComponentName(a, CleanShareActivity.class)});
        a.startActivity(chooser);
    }
}
