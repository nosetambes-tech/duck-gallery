package com.duck.gallery;

import android.app.Activity;
import android.app.AlertDialog;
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
        if (always(a)) { cleanAndSend(a, files); return; }
        List<String> found = Metadata.found(first);
        String msg = found.isEmpty() ? "No se encontraron datos privados visibles en la foto, pero otros formatos pueden guardar información oculta."
                : "La foto contiene:\n• " + android.text.TextUtils.join("\n• ", found);
        if (files.size() > 1) msg = "Se revisó la primera foto.\n" + msg;
        new AlertDialog.Builder(a).setTitle("Compartir foto").setMessage(msg + "\n\n¿Quieres quitar estos datos antes de enviarla?")
                .setPositiveButton("Sin metadatos", (d, w) -> cleanAndSend(a, files))
                .setNegativeButton("Original", (d, w) -> original.run())
                .setNeutralButton("Cancelar", null).show();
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
                ready.add(Metadata.isPhoto(f) ? Metadata.strip(f, dir) : f);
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
