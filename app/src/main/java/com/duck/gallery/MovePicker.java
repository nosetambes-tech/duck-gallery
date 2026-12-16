package com.duck.gallery;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.StatFs;
import android.text.format.Formatter;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Bottom sheet to choose the destination album: covers, counts and sub-albums under their album. */
final class MovePicker {
    private static final class Entry {
        File folder; // null = "new album"
        File cover;
        int depth, count;
    }

    private final Activity activity;
    private final List<File> moving;
    private final Util.FolderAction action;
    private final List<Entry> entries = new ArrayList<>();
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final float dp;
    private Dialog sheet;
    private String free = "";
    private String heading = "Mover a álbum";
    private boolean picking; // choosing an album to work on, not a destination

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
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(px(22), 0, px(22), 0);
        box.addView(title);
        String items = picking ? "Elige el álbum" : moving.size() == 1 ? "1 elemento" : moving.size() + " elementos";
        TextView summary = text(items, 14, 0xFF999999);
        summary.setPadding(px(22), px(10), px(22), px(10));
        box.addView(summary);

        ListView list = new ListView(activity);
        list.setDivider(null);
        Rows rows = new Rows();
        if (!picking) entries.add(new Entry());
        list.setAdapter(rows);
        list.setOnItemClickListener((p, v, i, id) -> choose(entries.get(i)));
        box.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        sheet.setContentView(box);
        sheet.setOnDismissListener(d -> pool.shutdownNow());
        Window w = sheet.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setGravity(Gravity.BOTTOM);
        sheet.show();
        w.setLayout(-1, (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.85f));

        new Thread(() -> {
            long bytes = 0;
            for (File f : moving) bytes += size(f);
            List<Entry> found = albums();
            String total = Formatter.formatFileSize(activity, bytes);
            String left = picking ? "" : Formatter.formatFileSize(activity, new StatFs(Util.ROOT.getPath()).getAvailableBytes());
            activity.runOnUiThread(() -> {
                if (!sheet.isShowing()) return;
                if (!picking) {
                    summary.setText(items + "  ·  " + total);
                    free = "  ·  " + left + " libres";
                }
                entries.addAll(found);
                rows.notifyDataSetChanged();
            });
        }).start();
    }

    private static long size(File f) {
        if (!f.isDirectory()) return f.length();
        long total = 0;
        File[] all = f.listFiles();
        if (all != null) for (File c : all) total += size(c);
        return total;
    }

    private List<Entry> albums() {
        if (picking) return pickable();
        Library library = Library.cached != null ? Library.cached : Library.scan();
        List<File> top = library.albums();
        top.sort(Comparator.<File>comparingInt(f ->
                        f.getName().equals("Camera") ? 0 : f.getName().equals("DCIM") ? 1 : 2)
                .thenComparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        Set<String> hidden = Store.hidden();
        List<Entry> out = new ArrayList<>();
        for (File f : top) add(out, library, hidden, f, 0);
        return out;
    }

    private List<Entry> pickable() {
        Library library = Library.cached != null ? Library.cached : Library.scan();
        List<File> top = library.albums();
        top.sort(Comparator.<File>comparingInt(f ->
                        f.getName().equals("Camera") ? 0 : f.getName().equals("DCIM") ? 1 : 2)
                .thenComparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        Set<String> hidden = Store.hidden();
        List<Entry> out = new ArrayList<>();
        for (File f : top) add(out, library, hidden, f, 0);
        return out;
    }

    private void add(List<Entry> out, Library library, Set<String> hidden, File folder, int depth) {
        // A folder can't be moved into itself.
        for (File m : moving)
            if (m.isDirectory() && (folder.getPath() + "/").startsWith(m.getPath() + "/")) return;
        Entry e = new Entry();
        e.folder = folder;
        e.depth = depth;
        Library.Info info = library.info(folder);
        e.cover = info.cover;
        e.count = picking ? info.direct : info.total;
        boolean container = Library.isContainer(folder);
        if (container || picking) {
            List<File> own = Util.media(folder);
            e.cover = own.isEmpty() ? null : own.get(0);
            e.count = own.size();
        }
        out.add(e);
        if (container || depth >= 4) return; // a container's folders are already listed on their own
        for (File sub : Util.folders(folder))
            if (!hidden.contains(sub.getPath())) add(out, library, hidden, sub, depth + 1);
    }

    private void choose(Entry e) {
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
        g.setCornerRadius(radius * dp);
        return g;
    }

    private TextView text(String s, int size, int color) {
        TextView t = new TextView(activity);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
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
            line.setPadding(px(22 + 20 * e.depth), px(8), px(22), px(8));

            ImageView image = new ImageView(activity);
            image.setBackground(round(e.folder == null ? 0xFF4A9BFF : Look.card(), 14));
            image.setClipToOutline(true);
            if (e.cover != null) {
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                pool.execute(() -> {
                    Bitmap b = Util.load(e.cover, 200);
                    if (b != null) image.post(() -> image.setImageBitmap(b));
                });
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
                    : e.folder.equals(Util.ALBUMS) ? "Mis álbumes" : e.folder.getName();
            TextView n = text(name, 16, Look.text());
            n.setTypeface(Typeface.DEFAULT_BOLD);
            words.addView(n);
            words.addView(text(e.folder == null ? "Crea una carpeta y mueve ahí"
                    : "Interno  ·  " + (e.count == 1 ? "1 archivo" : e.count + " archivos") + free,
                    13, 0xFF999999));
            line.addView(words);
            return line;
        }
    }
}
