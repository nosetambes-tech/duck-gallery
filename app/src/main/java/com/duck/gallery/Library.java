package com.duck.gallery;

import android.os.Environment;
import java.io.File;
import java.util.*;

/** One pass over the phone's storage: every photo and video, plus count and cover per folder. */
final class Library {
    static final class Info {
        int direct, total;
        long newest;
        File cover;
    }

    final List<File> media = new ArrayList<>();
    final Map<File, Long> dates = new HashMap<>();
    private final Map<File, Info> folders = new HashMap<>();
    private Set<String> hidden = new HashSet<>();

    static Library scan() {
        Library l = new Library();
        l.hidden = Store.hidden();
        l.walk(Util.ROOT, 0, false);
        l.media.sort((a, b) -> Long.compare(l.dates.get(b), l.dates.get(a)));
        return l;
    }

    private Info walk(File dir, int depth, boolean concealed) {
        Info info = new Info();
        File[] all = dir.listFiles();
        if (all == null || depth > 12) return info;
        boolean noMedia = new File(dir, ".nomedia").exists();
        concealed = concealed || hidden.contains(dir.getPath());
        for (File f : all) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) {
                String p = f.getPath();
                if (p.endsWith("/Android/data") || p.endsWith("/Android/obb")) continue;
                Info sub = walk(f, depth + 1, concealed);
                if (hidden.contains(p)) continue;
                info.total += sub.total;
                if (sub.newest > info.newest) { info.newest = sub.newest; info.cover = sub.cover; }
            } else if (!noMedia && Util.isMedia(f)) {
                long when = f.lastModified();
                if (!concealed) {
                    media.add(f);
                    dates.put(f, when);
                }
                info.direct++;
                info.total++;
                if (when >= info.newest) { info.newest = when; info.cover = f; }
            }
        }
        folders.put(dir, info);
        return info;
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
