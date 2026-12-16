package com.duck.gallery;

import android.app.Activity;
import android.app.AlertDialog;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Folder chooser over the phone's storage and any USB drive or SD card. */
final class Pick {
    private Pick() { }

    interface Chosen { void got(File folder); }

    static void folder(Activity a, File start, String ok, Chosen done) {
        File base = Util.ROOT;
        String s = start.getAbsolutePath();
        if (!s.startsWith(Util.ROOT.getAbsolutePath())) {
            String[] parts = s.split("/");
            if (parts.length > 2 && parts[1].equals("storage")) base = new File("/storage/" + parts[2]);
        }
        show(a, start.isDirectory() ? start : base, base, ok, done);
    }

    private static void show(Activity a, File cur, File base, String ok, Chosen done) {
        List<File> subs = new ArrayList<>();
        File[] all = cur.listFiles();
        if (all != null) for (File f : all) if (f.isDirectory() && !f.getName().startsWith(".")) subs.add(f);
        subs.sort((x, y) -> x.getName().compareToIgnoreCase(y.getName()));
        List<String> names = new ArrayList<>();
        boolean top = cur.equals(base);
        if (!top) names.add("⬆  Atrás");
        for (File f : subs) names.add("📁  " + f.getName());
        String where = top ? (base.equals(Util.ROOT) ? "Almacenamiento" : base.getName())
                : cur.getPath().substring(base.getPath().length() + 1).replace("/", "  ›  ");
        new AlertDialog.Builder(a).setTitle(where)
                .setItems(names.toArray(new String[0]), (d, i) -> {
                    if (!top) {
                        if (i == 0) { show(a, cur.getParentFile(), base, ok, done); return; }
                        i--;
                    }
                    show(a, subs.get(i), base, ok, done);
                })
                .setPositiveButton(ok, (d, w) -> done.got(cur))
                .setNeutralButton("Nueva carpeta", (d, w) -> Util.ask(a, "Nueva carpeta", "En «" + cur.getName() + "»",
                        "Nombre de la carpeta", "Crear", "", n -> {
                            File f = new File(cur, n);
                            if (f.exists() || !f.mkdirs()) Util.toast(a, "No se pudo crear (¿ya existe?)");
                            show(a, f.isDirectory() ? f : cur, base, ok, done);
                        }))
                .setNegativeButton("Cancelar", null).show();
    }
}
