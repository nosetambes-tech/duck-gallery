package com.duck.gallery;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.StatFs;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Bottom sheet to choose the destination album. Only the main albums are listed; an album that has
 * sub-albums shows an arrow to open them. The main list is prepared in advance ({@link #warm}) so the sheet opens at once.
 */
final class MovePicker {
    private static final int NEW = 0, BACK = 1, HERE = 2, ALBUM = 3;

    static final class Entry {
        int kind = ALBUM;
        File folder; // null = "new album"
        File cover;
        int direct, total;
        volatile boolean hasSub;
    }

    // ---- prepared list of the main albums ----
    private static volatile Library warmLib;
    private static volatile List<Entry> warmTop;
    private static volatile boolean warming;

    /** Call after the library is loaded: prepares the album list in the background. */
    static void warm() {
        final Library lib = Library.cached;
        if (lib == null || lib == warmLib || warming) return;
        warming = true;
        Thread t = new Thread(() -> {
            try {
                List<Entry> top = top(lib, Collections.<File>emptyList(), false);
                markSubs(top, Store.hidden(), Collections.<File>emptyList(), null);
                warmTop = top;
                warmLib = lib;
            } catch (Throwable ignored) {
            } finally { warming = false; }
        }, "picker-warm");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private final Activity activity;
    private final List<File> moving;
    private final Util.FolderAction action;
    private final List<Entry> entries = new ArrayList<>();
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final float dp;
    private final ArrayDeque<File> trail = new ArrayDeque<>(); // albums opened so far
    private Dialog sheet;
    private Rows rows;
    private TextView summary;
    private String items = "";
    private String free = "";
    private String heading = "Mover a álbum";
    private boolean picking; // choosing an album to work on, not a destination
    private int level;       // bumps on every navigation so late results are ignored

    static void show(Activity a, Collection<File> moving, Util.FolderAction action) {
        if (!moving.isEmpty()) new MovePicker(a, new ArrayList<>(moving), action).open();
    }

    /** Same sheet, but to pick one album (for example to clean it up). */
    static void pick(Activity a, String title, Util.FolderAction action) {
        MovePicker m = new MovePicker(a, new ArrayList<>(), action);
        m.heading = title;
        m.picking = true;
        m.open();
    }

    private MovePicker(Activity a, List<File> moving, Util.FolderAction action) {
        activity = a;
        this.moving = moving;
        this.action = action;
        dp = a.getResources().getDisplayMetrics().density;
    }

    private int px(int v) { return (int) (v * dp); }

    private void open() {
        sheet = new Dialog(activity);
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Look.dialog());
        float r = 32 * dp;
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        box.setBackground(bg);

        View handle = new View(activity);
        handle.setBackground(round(0x88888888, 3));
        LinearLayout.LayoutParams h = new LinearLayout.LayoutParams(px(36), px(4));
        h.gravity = Gravity.CENTER_HORIZONTAL;
        h.setMargins(0, px(10), 0, px(14));
        box.addView(handle, h);

        TextView title = text(heading, 22, Look.text());
        title.setTypeface(Look.bold());
        title.setPadding(px(22), 0, px(22), 0);
        box.addView(title);
        items = picking ? "Elige el álbum" : moving.size() == 1 ? "1 elemento" : moving.size() + " elementos";
        summary = text(items, 14, 0xFF999999);
        summary.setPadding(px(22), px(10), px(22), px(10));
        box.addView(summary);

        ListView list = new ListView(activity);
        list.setDivider(null);
        rows = new Rows();
        list.setAdapter(rows);
        list.setOnItemClickListener((p, v, i, id) -> choose(entries.get(i)));
        box.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        sheet.setContentView(box);
        sheet.setOnDismissListener(d -> pool.shutdownNow());
        Window w = sheet.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setGravity(Gravity.BOTTOM);
        w.setLayout(-1, (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.85f));

        // main albums: ready-made when possible, otherwise built in the background
        Library lib = Library.cached;
        List<Entry> ready = warmTop;
        if (lib != null && lib == warmLib && ready != null && !hasFolders()) {
            if (!picking) entries.add(newEntry());
            entries.addAll(ready);
        } else {
            if (!picking) entries.add(newEntry());
            loadTop();
        }
        sheet.show();

        if (!picking) pool.execute(() -> {
            long bytes = 0;
            for (File f : moving) bytes += size(f);
            String total = Formatter.formatFileSize(activity, bytes);
            String left = Formatter.formatFileSize(activity, new StatFs(Util.ROOT.getPath()).getAvailableBytes());
            activity.runOnUiThread(() -> {
                if (!sheet.isShowing()) return;
                items = items + "  ·  " + total;
                free = "  ·  " + left + " libres";
                if (trail.isEmpty()) summary.setText(items);
                rows.notifyDataSetChanged();
            });
        });
    }

    private Entry newEntry() {
        Entry e = new Entry();
        e.kind = NEW;
        return e;
    }

    private static long size(File f) {
        if (!f.isDirectory()) return f.length();
        long total = 0;
        File[] all = f.listFiles();
        if (all != null) for (File c : all) total += size(c);
        return total;
    }

    // ---- building the lists ----

    private static List<Entry> top(Library library, List<File> moving, boolean picking) {
        List<File> top = library.albums();
        top.sort(Comparator.<File>comparingInt(f ->
                        f.getName().equals("Camera") ? 0 : f.getName().equals("DCIM") ? 1 : 2)
                .thenComparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        List<Entry> out = new ArrayList<>();
        for (File f : top) {
            if (inside(moving, f)) continue;
            out.add(entry(library, f, picking));
        }
        return out;
    }

    /** A folder can't be moved into itself. */
    private static boolean inside(List<File> moving, File folder) {
        for (File m : moving)
            if (m.isDirectory() && (folder.getPath() + "/").startsWith(m.getPath() + "/")) return true;
        return false;
    }

    private static Entry entry(Library library, File folder, boolean picking) {
        Entry e = new Entry();
        e.folder = folder;
        Library.Info info = library.info(folder);
        e.cover = info.cover;
        e.direct = info.direct;
        e.total = info.total;
        return e;
    }

    /** Finds which albums have sub-albums (one folder listing each) and tells the screen when done. */
    private static void markSubs(List<Entry> list, Set<String> hidden, List<File> moving, Runnable changed) {
        int n = 0;
        for (Entry e : new ArrayList<>(list)) {
            if (e.folder == null || e.kind != ALBUM) continue;
            for (File sub : Util.folders(e.folder)) {
                if (hidden.contains(sub.getPath()) || inside(moving, sub)) continue;
                e.hasSub = true;
                break;
            }
            if (changed != null && ++n % 12 == 0) changed.run();
        }
        if (changed != null) changed.run();
    }

    private void loadTop() {
        final int my = ++level;
        pool.execute(() -> {
            Library lib = Library.cached != null ? Library.cached : Library.scan();
            List<Entry> top = top(lib, moving, picking);
            Set<String> hidden = Store.hidden();
            activity.runOnUiThread(() -> {
                if (my != level || !sheet.isShowing()) return;
                entries.clear();
                if (!picking) entries.add(newEntry());
                entries.addAll(top);
                rows.notifyDataSetChanged();
            });
            markSubs(top, hidden, moving, () -> activity.runOnUiThread(() -> {
                if (my == level && sheet.isShowing()) rows.notifyDataSetChanged();
            }));
        });
    }

    private void openAlbum(File album) {
        trail.push(album);
        final int my = ++level;
        summary.setText(breadcrumb());
        entries.clear();
        Entry back = new Entry();
        back.kind = BACK;
        entries.add(back);
        Entry here = entry(Library.cached != null ? Library.cached : new Library(), album, picking);
        here.kind = HERE;
        entries.add(here);
        rows.notifyDataSetChanged();
        pool.execute(() -> {
            Library lib = Library.cached != null ? Library.cached : new Library();
            Set<String> hidden = Store.hidden();
            List<Entry> subs = new ArrayList<>();
            for (File sub : Util.folders(album)) {
                if (hidden.contains(sub.getPath()) || inside(moving, sub)) continue;
                subs.add(entry(lib, sub, picking));
            }
            activity.runOnUiThread(() -> {
                if (my != level || !sheet.isShowing()) return;
                entries.addAll(subs);
                rows.notifyDataSetChanged();
            });
            markSubs(subs, hidden, moving, () -> activity.runOnUiThread(() -> {
                if (my == level && sheet.isShowing()) rows.notifyDataSetChanged();
            }));
        });
    }

    private String breadcrumb() {
        List<String> names = new ArrayList<>();
        for (File f : trail) names.add(0, f.getName());
        return TextUtils.join("  ›  ", names);
    }

    private void goBack() {
        if (trail.isEmpty()) return;
        trail.pop();
        if (trail.isEmpty()) {
            summary.setText(items);
            Library lib = Library.cached;
            List<Entry> ready = warmTop;
            level++;
            if (lib != null && lib == warmLib && ready != null && !hasFolders()) {
                entries.clear();
                if (!picking) entries.add(newEntry());
                entries.addAll(ready);
                rows.notifyDataSetChanged();
            } else loadTop();
        } else {
            File parent = trail.pop();
            openAlbum(parent);
        }
    }

    private void choose(Entry e) {
        if (e.kind == BACK) { goBack(); return; }
        if (e.folder != null) {
            sheet.dismiss();
            action.run(e.folder);
            return;
        }
        Util.ask(activity, "Nuevo álbum", "Se moverá ahí lo seleccionado", "Nombre del álbum", "Crear", "", s -> {
            File n = new File(Util.ALBUMS, s);
            if (n.isDirectory() || n.mkdirs()) {
                sheet.dismiss();
                action.run(n);
            } else Util.toast(activity, "No se pudo crear");
        });
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        Look.style(g, (int) (radius * dp));
        return g;
    }

    private TextView text(String s, int size, int color) {
        TextView t = new TextView(activity);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    private int count(Entry e) { return picking ? e.direct : e.total; }

    private boolean hasFolders() {
        for (File m : moving) if (m.isDirectory()) return true;
        return false;
    }

    private class Rows extends BaseAdapter {
        public int getCount() { return entries.size(); }
        public Object getItem(int i) { return entries.get(i); }
        public long getItemId(int i) { return i; }
        @Override public int getItemViewType(int i) { return IGNORE_ITEM_VIEW_TYPE; }

        public View getView(int i, View old, ViewGroup parent) {
            Entry e = entries.get(i);
            LinearLayout line = new LinearLayout(activity);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(px(22), px(8), px(10), px(8));

            if (e.kind == BACK) {
                TextView back = text("‹  Volver", 16, Ui.BLUE);
                back.setTypeface(Look.bold());
                back.setPadding(0, px(10), 0, px(10));
                line.addView(back);
                return line;
            }

            ImageView image = new ImageView(activity);
            image.setBackground(round(e.folder == null ? Ui.BLUE : Look.card(), 14));
            image.setClipToOutline(true);
            if (e.cover != null) {
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                Thumbs.load(image, e.cover, e.cover.lastModified(), 160);
            } else {
                image.setScaleType(ImageView.ScaleType.CENTER);
                image.setImageResource(e.folder == null ? R.drawable.ic_add : R.drawable.ic_folder);
                image.setColorFilter(e.folder == null ? Color.WHITE : 0xFF999999);
            }
            line.addView(image, px(48), px(48));

            LinearLayout words = new LinearLayout(activity);
            words.setOrientation(LinearLayout.VERTICAL);
            words.setPadding(px(14), 0, 0, 0);
            String name = e.folder == null ? "Crear nuevo álbum"
                    : e.kind == HERE ? "Este álbum: " + e.folder.getName()
                    : e.folder.equals(Util.ALBUMS) ? "Mis álbumes" : e.folder.getName();
            TextView n = text(name, 16, Look.text());
            n.setTypeface(Look.bold());
            n.setSingleLine();
            n.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(n);
            words.addView(text(e.folder == null ? "Crea una carpeta y mueve ahí"
                    : "Interno  ·  " + (count(e) == 1 ? "1 archivo" : count(e) + " archivos") + free,
                    13, 0xFF999999));
            line.addView(words, new LinearLayout.LayoutParams(0, -2, 1));

            if (e.hasSub && e.kind == ALBUM) {
                TextView arrow = text("›", 28, Ui.BLUE);
                arrow.setGravity(Gravity.CENTER);
                arrow.setTypeface(Look.bold());
                arrow.setBackground(round(Look.card(), 14));
                arrow.setOnClickListener(v -> openAlbum(e.folder));
                LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(px(48), px(48));
                al.leftMargin = px(8);
                line.addView(arrow, al);
            }
            return line;
        }
    }
}
