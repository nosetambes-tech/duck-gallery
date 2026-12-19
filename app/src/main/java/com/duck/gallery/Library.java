package com.duck.gallery;

import android.os.Environment;
import java.io.*;
import java.util.*;

/**
 * Every photo and video on the phone, plus count and cover per folder.
 * The raw list is kept (in memory and on disk) so the app opens instantly and rescans in the background.
 */
final class Library {
    static final class Info {
        int direct, total;
        long newest;
        File cover;
    }

    static final class Item {
        final File file;
        final long date;
        Item(File file, long date) { this.file = file; this.date = date; }
    }

    static volatile Library cached;
    static volatile boolean stale = true; // something changed on disk since the last scan
    static volatile boolean exact; // after our own changes the next scan walks the folders instead of trusting the index
    static volatile long at;

    final List<Item> raw;
    final List<File> media = new ArrayList<>();
    final Map<File, Long> dates = new HashMap<>();
    private final Map<File, Info> folders = new HashMap<>();
    private Set<String> hidden = new HashSet<>();

    Library() { this(new ArrayList<>()); }
    private Library(List<Item> raw) { this.raw = raw; }

    private static final Comparator<Item> NEWEST = (a, b) -> Long.compare(b.date, a.date);

    static Library scan() {
        stale = false;
        boolean walkIt = exact;
        exact = false;
        List<Item> items = walkIt ? null : indexed();
        if (items == null || items.isEmpty()) {
            items = new ArrayList<>();
            walk(Util.ROOT, 0, items);
        }
        Set<File> have = new HashSet<>();
        for (Item it : items) if (PhotoLock.is(it.file)) have.add(it.file);
        for (File f : PhotoLock.registered()) if (have.add(f)) items.add(new Item(f, f.lastModified()));
        items.sort(NEWEST);
        Library l = of(items);
        at = System.currentTimeMillis();
        return l;
    }

    /** Every photo and video straight from the phone's media index: seconds faster than opening each folder. */
    private static List<Item> indexed() {
        android.content.Context c = Index.context();
        if (c == null) return null;
        List<Item> out = new ArrayList<>();
        String prefix = Util.ROOT.getPath() + "/";
        String where = android.os.Build.VERSION.SDK_INT >= 30
                ? "media_type IN (1,3) AND is_trashed = 0 AND is_pending = 0" : "media_type IN (1,3)";
        try (android.database.Cursor cur = c.getContentResolver().query(
                android.provider.MediaStore.Files.getContentUri("external"),
                new String[]{"_data", "date_modified"}, where, null, null)) {
            if (cur == null) return null;
            while (cur.moveToNext()) {
                String p = cur.getString(0);
                if (p == null || !p.startsWith(prefix) || p.contains("/.") || p.contains("/Android/data/")
                        || p.contains("/Android/obb/")) continue;
                if (!Util.isMediaName(p.substring(p.lastIndexOf('/') + 1))) continue;
                out.add(new Item(new File(p), cur.getLong(1) * 1000L));
            }
        } catch (RuntimeException e) {
            return null;
        }
        return out;
    }

    private static void walk(File dir, int depth, List<Item> out) {
        File[] all = dir.listFiles();
        if (all == null || depth > 12) return;
        for (File f : all) if (f.getName().equals(".nomedia")) return;
        for (File f : all) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (Util.isMediaName(n)) out.add(new Item(f, f.lastModified()));
            else if (f.isDirectory()) {
                String p = f.getPath();
                if (p.endsWith("/Android/data") || p.endsWith("/Android/obb")) continue;
                walk(f, depth + 1, out);
            }
        }
    }

    /** Builds the folder counts from a list already sorted newest first. Hidden albums are left out. */
    static Library of(List<Item> raw) {
        Library l = new Library(raw);
        l.hidden = Store.hidden();
        for (Item it : raw) {
            File parent = it.file.getParentFile();
            if (parent == null) continue;
            if (!l.hidden.isEmpty()) {
                boolean concealed = false;
                for (File p = parent; p != null && !p.equals(Util.ROOT); p = p.getParentFile())
                    if (l.hidden.contains(p.getPath())) { concealed = true; break; }
                if (concealed) continue;
            }
            l.media.add(it.file);
            l.dates.put(it.file, it.date);
            boolean first = true;
            for (File p = parent; p != null; p = p.getParentFile()) {
                Info i = l.folders.get(p);
                if (i == null) { i = new Info(); l.folders.put(p, i); }
                if (first) i.direct++;
                first = false;
                i.total++;
                if (it.date >= i.newest) { i.newest = it.date; i.cover = it.file; }
                if (p.equals(Util.ROOT)) break;
            }
        }
        return l;
    }

    static Library load(File f) {
        List<Item> items = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new FileReader(f), 1 << 16)) {
            for (String line; (line = r.readLine()) != null; ) {
                int tab = line.indexOf('\t');
                if (tab < 1) continue;
                try {
                    items.add(new Item(new File(line.substring(tab + 1)), Long.parseLong(line.substring(0, tab))));
                } catch (NumberFormatException ignored) { }
            }
        } catch (IOException e) {
            return null;
        }
        if (items.isEmpty()) return null;
        items.sort(NEWEST);
        return of(items);
    }

    static void save(Library l, File f) {
        File tmp = new File(f.getPath() + ".tmp");
        try (BufferedWriter w = new BufferedWriter(new FileWriter(tmp), 1 << 16)) {
            for (Item it : l.raw) {
                String p = it.file.getPath();
                if (p.indexOf('\n') >= 0) continue;
                w.write(Long.toString(it.date));
                w.write('\t');
                w.write(p);
                w.write('\n');
            }
        } catch (IOException e) {
            return;
        }
        tmp.renameTo(f);
    }

    Info info(File dir) {
        Info i = folders.get(dir);
        return i != null ? i : new Info();
    }

    /** Folders that only hold other albums: their subfolders are shown as albums of their own. */
    static boolean isContainer(File d) {
        return d.equals(Util.ROOT) || d.equals(Util.ALBUMS)
                || d.equals(new File(Util.ROOT, Environment.DIRECTORY_DCIM))
                || d.equals(new File(Util.ROOT, Environment.DIRECTORY_PICTURES))
                || d.equals(new File(Util.ROOT, Environment.DIRECTORY_DOWNLOADS))
                || d.equals(new File(Util.ROOT, Environment.DIRECTORY_DOCUMENTS))
                || d.equals(new File(Util.ROOT, Environment.DIRECTORY_MOVIES))
                || d.getPath().startsWith(new File(Util.ROOT, "Android").getPath());
    }

    /** System folders that must not be moved, renamed or deleted as a whole. */
    static boolean isProtected(File d) {
        return isContainer(d) || Util.ROOT.equals(d.getParentFile())
                || d.equals(new File(Util.ROOT, "DCIM/Camera"));
    }

    /** Albums for the main tab. Sub-albums stay inside their parent album. */
    List<File> albums() {
        Set<File> found = new LinkedHashSet<>(Util.folders(Util.ALBUMS));
        for (Map.Entry<File, Info> e : folders.entrySet())
            if (e.getValue().direct > 0 && !e.getKey().equals(Util.ROOT)) found.add(e.getKey());
        List<File> out = new ArrayList<>();
        for (File d : found) {
            boolean skip = hidden.contains(d.getPath());
            for (File p = d.getParentFile(); p != null && !p.equals(Util.ROOT); p = p.getParentFile()) {
                if (hidden.contains(p.getPath())) skip = true;
                if (!isContainer(p) && (found.contains(p) || Util.ALBUMS.equals(p.getParentFile()))) skip = true;
            }
            if (!skip) out.add(d);
        }
        return out;
    }
}
