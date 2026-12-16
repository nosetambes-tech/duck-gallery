package com.duck.gallery;

import android.app.Activity;

import java.io.*;
import java.util.*;

/** Copy / cut / paste of files and folders, in the background, never overwriting what is already there. */
final class FileOps {
    private FileOps() { }

    static List<File> clip = new ArrayList<>();
    static boolean cut;

    static void set(Collection<File> files, boolean move) {
        clip = new ArrayList<>(files);
        cut = move;
    }

    static void clear() { clip = new ArrayList<>(); cut = false; }

    private static long size(File f) {
        if (!f.isDirectory()) return f.length();
        long n = 0;
        File[] all = f.listFiles();
        if (all != null) for (File c : all) n += size(c);
        return n;
    }

    private static void collect(File f, List<File> out) {
        out.add(f);
        File[] all = f.listFiles();
        if (all != null) for (File c : all) collect(c, out);
    }

    private static void copyTree(File src, File dest, Archives.Progress p, long[] done, long total, List<File> made) throws IOException {
        if (p.cancelled()) throw new Archives.Cancelled();
        if (src.isDirectory()) {
            if (!dest.mkdirs() && !dest.isDirectory()) throw new Archives.Failure("No se pudo crear la carpeta «" + dest.getName() + "»");
            File[] all = src.listFiles();
            if (all != null) for (File c : all) copyTree(c, new File(dest, c.getName()), p, done, total, made);
            return;
        }
        made.add(dest);
        try (InputStream in = new FileInputStream(src); OutputStream out = new BufferedOutputStream(new FileOutputStream(dest), 1 << 16)) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) {
                if (p.cancelled()) throw new Archives.Cancelled();
                out.write(buf, 0, n);
                done[0] += n;
                p.step(done[0], total, src.getName());
            }
        } catch (IOException e) {
            if (e instanceof Archives.Failure) throw e;
            throw new Archives.Failure("No se pudo copiar «" + src.getName() + "» (¿almacenamiento lleno?)", e);
        }
        dest.setLastModified(src.lastModified());
    }

    static void paste(Activity a, File dest, Runnable after) {
        final List<File> items = new ArrayList<>(clip);
        final boolean move = cut;
        if (items.isEmpty()) return;
        for (File f : items) {
            if (f.isDirectory() && (dest.getAbsolutePath() + "/").startsWith(f.getAbsolutePath() + "/")) {
                Work.say(a, "No se puede pegar", "No puedes pegar la carpeta «" + f.getName() + "» dentro de sí misma.");
                return;
            }
        }
        if (!dest.canWrite()) { Work.say(a, "No se puede pegar", "No hay permiso para escribir en esta carpeta."); return; }
        final int[] count = {0};
        Work.run(a, move ? "Moviendo…" : "Copiando…", p -> {
            long total = 0;
            for (File f : items) total += size(f);
            long[] done = {0};
            List<File> tops = new ArrayList<>();
            List<File> touched = new ArrayList<>();
            try {
                for (File f : items) {
                    if (!f.exists()) continue;
                    if (move && dest.equals(f.getParentFile())) continue;
                    if (move && Util.move(a, f, dest)) { count[0]++; continue; }
                    File target = Util.unique(dest, f.getName());
                    tops.add(target);
                    List<File> made = new ArrayList<>();
                    copyTree(f, target, p, done, total, made);
                    touched.addAll(made);
                    count[0]++;
                    if (move) {
                        List<File> old = new ArrayList<>();
                        collect(f, old);
                        Archives.deleteTree(f);
                        touched.addAll(old);
                    }
                }
            } catch (IOException | RuntimeException e) {
                for (File t : tops) Archives.deleteTree(t);
                throw e;
            }
            if (!touched.isEmpty()) Util.scan(a, touched.toArray(new File[0]));
        }, err -> {
            if (err == null) {
                Util.toast(a, (move ? "Movido: " : "Copiado: ") + count[0] + (count[0] == 1 ? " elemento" : " elementos"));
                if (move) clear();
            } else if (err instanceof Archives.Cancelled) Util.toast(a, "Operación cancelada");
            else Work.say(a, "No se pudo completar", Work.message(err));
            after.run();
        });
    }
}
