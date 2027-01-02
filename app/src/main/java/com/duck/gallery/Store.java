package com.duck.gallery;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Favorites, hidden albums and the trash. Everything lives in a hidden folder of the phone,
 * so it survives reinstalling the app.
 */
final class Store {
    static final File HOME = new File(Util.ROOT, ".DuckGallery");
    static final File TRASH = new File(HOME, "trash");
    private static final File FAVORITES = new File(HOME, "favorites.properties");
    private static final File HIDDEN = new File(HOME, "hidden.properties");
    private static final File NOPHOTOS = new File(HOME, "nophotos.properties");
    private static final File ORIGINS = new File(HOME, "trash.properties");

    static Properties read(File f) {
        Properties p = new Properties();
        try (Reader r = new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (IOException ignored) { }
        return p;
    }

    static void write(File f, Properties p) {
        TRASH.mkdirs();
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            new File(HOME, ".nomedia").createNewFile();
            p.store(w, null);
        } catch (IOException ignored) { }
    }

    static synchronized Set<String> favorites() { return new HashSet<>(read(FAVORITES).stringPropertyNames()); }
    static synchronized Set<String> hidden() { return new HashSet<>(read(HIDDEN).stringPropertyNames()); }

    /** Albums (folders) whose photos are kept out of the Photos tab. */
    static synchronized Set<String> offTimeline() { return new HashSet<>(read(NOPHOTOS).stringPropertyNames()); }
    static synchronized void setOffTimeline(Collection<File> dirs, boolean on) { set(NOPHOTOS, dirs, on); }

    static boolean isFavorite(File f) { return favorites().contains(f.getPath()); }

    static synchronized void setFavorite(Collection<File> files, boolean on) { set(FAVORITES, files, on); }
    static synchronized void setHidden(Collection<File> dirs, boolean on) { set(HIDDEN, dirs, on); }

    private static void set(File store, Collection<File> files, boolean on) {
        Properties p = read(store);
        for (File f : files) if (on) p.setProperty(f.getPath(), "1"); else p.remove(f.getPath());
        write(store, p);
    }

    /** Keeps favorites and hidden albums after a move or rename. */
    static synchronized void moved(File from, File to) {
        for (File store : new File[]{FAVORITES, HIDDEN, NOPHOTOS}) {
            Properties p = read(store);
            boolean changed = false;
            for (String k : p.stringPropertyNames()) {
                if (k.equals(from.getPath()) || k.startsWith(from.getPath() + "/")) {
                    p.remove(k);
                    p.setProperty(to.getPath() + k.substring(from.getPath().length()), "1");
                    changed = true;
                }
            }
            if (changed) write(store, p);
        }
    }

    static boolean inTrash(File f) { return f.getPath().startsWith(TRASH.getPath() + "/"); }

    /** Returns how many files could not be moved to the trash. */
    static synchronized int trash(Context c, List<File> files) {
        TRASH.mkdirs();
        Properties origins = read(ORIGINS);
        List<File> gone = new ArrayList<>();
        int failed = 0;
        long now = System.currentTimeMillis();
        for (File f : files) {
            File target = Util.unique(TRASH, now + "_" + f.getName());
            if (Util.rename(f, target)) {
                origins.setProperty(target.getName(), f.getPath());
                gone.add(f);
            } else failed++;
        }
        write(ORIGINS, origins);
        Util.scan(c, gone.toArray(new File[0]));
        return failed;
    }

    static synchronized void restore(Context c, Collection<File> files) {
        Properties origins = read(ORIGINS);
        List<File> back = new ArrayList<>();
        for (File f : files) {
            String path = origins.getProperty(f.getName());
            File old = path != null ? new File(path)
                    : new File(Util.ALBUMS, f.getName().substring(f.getName().indexOf('_') + 1));
            old.getParentFile().mkdirs();
            File target = Util.unique(old.getParentFile(), old.getName());
            if (Util.rename(f, target)) {
                origins.remove(f.getName());
                back.add(target);
            }
        }
        write(ORIGINS, origins);
        Util.scan(c, back.toArray(new File[0]));
    }

    static synchronized void destroy(Collection<File> files) {
        Properties origins = read(ORIGINS);
        for (File f : files) if (inTrash(f) && f.delete()) origins.remove(f.getName());
        write(ORIGINS, origins);
    }
}
