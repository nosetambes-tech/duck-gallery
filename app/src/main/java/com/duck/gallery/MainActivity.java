package com.duck.gallery;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private static final int PHOTOS = 0, ALBUMS = 1, MENU = 2;

    private static final class Row {
        String label;          // month or section title
        List<File> files;      // thumbnails or album cards
        boolean cards, header;
        String action;         // menu entry
        Runnable run;
    }

    private int tab = PHOTOS;
    private File dir; // open album, or null
    private String query = "";
    private Library library = new Library();
    private boolean loaded;
    private int scans;
    private final List<Row> rows = new ArrayList<>();
    private final Set<File> selected = new LinkedHashSet<>();
    private final Deque<Parcelable> positions = new ArrayDeque<>();

    // Newest request first, so the thumbnails on screen load before the ones already scrolled past.
    private final ExecutorService pool = new ThreadPoolExecutor(3, 3, 0, TimeUnit.SECONDS,
            new LinkedBlockingDeque<Runnable>() {
                @Override public boolean offer(Runnable r) { return offerFirst(r); }
            });
    private final ExecutorService scanner = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> cache =
            new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 5)) {
                @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
            };

    private ListView list;
    private BaseAdapter adapter;
    private LinearLayout bar;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            tab = state.getInt("tab");
            if (state.getString("dir") != null) dir = new File(state.getString("dir"));
        }
        FrameLayout root = new FrameLayout(this);
        root.setFitsSystemWindows(true);

        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(96));
        adapter = new Rows();
        list.setAdapter(adapter);
        root.addView(list, -1, -1);

        bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.setBackground(round(0xF0222224, 36));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, dp(68), Gravity.BOTTOM);
        lp.setMargins(dp(12), 0, dp(12), dp(10));
        root.addView(bar, lp);
        setContentView(root);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", tab);
        if (dir != null) out.putString("dir", dir.getPath());
    }

    @Override protected void onResume() {
        super.onResume();
        if (allowed()) reload(); else askPermission();
    }

    private boolean allowed() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void askPermission() {
        rows.clear();
        rows.add(header());
        rows.add(entry("Dar permiso para ver tus fotos", () -> {
            if (Build.VERSION.SDK_INT >= 30) {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } else requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        }));
        bar.setVisibility(View.GONE);
        adapter.notifyDataSetChanged();
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (allowed()) reload();
    }

    /** Scans in the background; the previous content stays on screen meanwhile. */
    private void reload() {
        Util.ALBUMS.mkdirs();
        if (dir != null && !dir.isDirectory()) dir = null;
        build();
        final int mine = ++scans;
        scanner.execute(() -> {
            Library l = Library.scan();
            runOnUiThread(() -> {
                if (mine != scans || isDestroyed()) return;
                library = l;
                loaded = true;
                build();
            });
        });
    }

    private Row header() {
        Row r = new Row();
        r.header = true;
        return r;
    }

    private Row label(String text) {
        Row r = new Row();
        r.label = text;
        return r;
    }

    private Row entry(String text, Runnable run) {
        Row r = new Row();
        r.action = text;
        r.run = run;
        return r;
    }

    private void addRows(List<File> files, int columns, boolean cards) {
        for (int i = 0; i < files.size(); i += columns) {
            Row r = new Row();
            r.cards = cards;
            r.files = new ArrayList<>(files.subList(i, Math.min(i + columns, files.size())));
            rows.add(r);
        }
    }

    private int columns() { return getPreferences(MODE_PRIVATE).getInt("columns", 4); }

    private void build() {
        rows.clear();
        rows.add(header());
        if (dir != null) {
            List<File> subs = Util.folders(dir);
            addRows(subs, 3, true);
            List<File> photos = Util.images(dir);
            addRows(photos, columns(), false);
            if (subs.isEmpty() && photos.isEmpty()) rows.add(label("Álbum vacío"));
        } else if (tab == PHOTOS) {
            SimpleDateFormat month = new SimpleDateFormat("MMMM yyyy", new Locale("es", "CO"));
            List<File> group = new ArrayList<>();
            String current = null;
            for (File f : library.photos) {
                String m = month.format(new Date(library.dates.get(f)));
                if (!m.equals(current)) {
                    addRows(group, columns(), false);
                    group.clear();
                    current = m;
                    rows.add(label(m.substring(0, 1).toUpperCase() + m.substring(1)));
                }
                group.add(f);
            }
            addRows(group, columns(), false);
            if (library.photos.isEmpty()) rows.add(label(loaded ? "No hay fotos" : "Cargando…"));
        } else if (tab == ALBUMS) {
            if (!loaded) rows.add(label("Cargando…"));
            else {
                List<File> albums = library.albums();
                String q = query.toLowerCase();
                albums.removeIf(f -> !name(f).toLowerCase().contains(q));
                sort(albums);
                if (!query.isEmpty()) rows.add(entry("✕  Quitar búsqueda: " + query, () -> { query = ""; build(); }));
                addRows(albums, 3, true);
            }
        } else {
            rows.add(entry("Tamaño de las miniaturas", this::chooseColumns));
            rows.add(entry("Ordenar álbumes", this::chooseSort));
            rows.add(entry("Actualizar", this::reload));
            rows.add(entry("Acerca de", () -> new AlertDialog.Builder(this).setIcon(R.drawable.duck)
                    .setTitle("Duck Gallery").setMessage("Tu galería con pato. 🦆")
                    .setPositiveButton("Cerrar", null).show()));
        }
        Set<File> visible = new HashSet<>();
        for (Row r : rows) if (r.files != null) visible.addAll(r.files);
        selected.retainAll(visible);
        buttons();
        adapter.notifyDataSetChanged();
    }

    private void sort(List<File> albums) {
        int by = getPreferences(MODE_PRIVATE).getInt("sort", 0);
        Comparator<File> byName = (a, b) -> name(a).compareToIgnoreCase(name(b));
        Comparator<File> order = byName;
        if (by == 1) order = (a, b) -> Long.compare(library.info(b).newest, library.info(a).newest);
        if (by == 2) order = (a, b) -> Integer.compare(library.info(b).total, library.info(a).total);
        // Camera and DCIM always go first.
        Comparator<File> first = Comparator.comparingInt(
                f -> f.getName().equals("Camera") ? 0 : f.getName().equals("DCIM") ? 1 : 2);
        albums.sort(first.thenComparing(order));
    }

    private void chooseColumns() {
        new AlertDialog.Builder(this).setTitle("Fotos por fila")
                .setItems(new String[]{"3", "4", "5"}, (d, i) -> {
                    getPreferences(MODE_PRIVATE).edit().putInt("columns", i + 3).apply();
                    build();
                }).show();
    }

    private void chooseSort() {
        new AlertDialog.Builder(this).setTitle("Ordenar álbumes por")
                .setItems(new String[]{"Nombre", "Más recientes", "Más fotos"}, (d, i) -> {
                    getPreferences(MODE_PRIVATE).edit().putInt("sort", i).apply();
                    build();
                }).show();
    }

    private String name(File f) {
        if (f.equals(Util.ALBUMS)) return "Mis álbumes";
        if (f.getName().equals("Download")) return "Descargas";
        return f.getName();
    }

    private String title() {
        if (dir != null) return name(dir);
        return tab == PHOTOS ? "Fotos" : tab == ALBUMS ? "Álbumes" : "Menú";
    }

    private void newAlbum() {
        File parent = dir != null ? dir : Util.ALBUMS;
        Util.ask(this, dir != null ? "Nuevo subálbum" : "Nuevo álbum", "", s -> {
            File n = new File(parent, s);
            if (n.exists() || !n.mkdirs()) Util.toast(this, "No se pudo crear (¿ya existe?)");
            build();
        });
    }

    // ---- Bottom bar ----

    private void buttons() {
        bar.setVisibility(View.VISIBLE);
        bar.removeAllViews();
        if (selected.isEmpty()) {
            tabButton(PHOTOS, "Fotos", R.drawable.ic_photos);
            tabButton(ALBUMS, "Álbumes", R.drawable.ic_albums);
            tabButton(MENU, "Menú", R.drawable.ic_menu);
            return;
        }
        action("Mover (" + selected.size() + ")", () -> Util.pickFolder(this, Util.ROOT, dest -> {
            int failed = 0;
            for (File f : selected) if (!Util.move(this, f, dest)) failed++;
            if (failed > 0) Util.toast(this, "No se pudieron mover: " + failed);
            selected.clear();
            reload();
        }));
        if (selected.size() == 1) action("Renombrar", this::rename);
        action("Borrar", () -> Util.confirm(this,
                "¿Borrar para siempre lo seleccionado, incluidas las fotos dentro de los álbumes?", () -> {
                    for (File f : selected) Util.delete(this, f);
                    selected.clear();
                    reload();
                }));
        action("Cancelar", () -> { selected.clear(); build(); });
    }

    private void tabButton(int which, String text, int icon) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(13);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(8), 0, dp(4));
        t.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        if (which == tab) t.setBackground(round(0xFF3A3A3D, 32));
        t.setOnClickListener(v -> {
            tab = which;
            dir = null;
            query = "";
            positions.clear();
            build();
            list.setSelection(0);
        });
        bar.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private void action(String text, Runnable run) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(14);
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(v -> run.run());
        bar.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private void rename() {
        File f = selected.iterator().next();
        String full = f.getName();
        int dot = f.isFile() ? full.lastIndexOf('.') : -1;
        String ext = dot > 0 ? full.substring(dot) : "";
        Util.ask(this, "Renombrar", dot > 0 ? full.substring(0, dot) : full, s -> {
            File n = new File(f.getParentFile(), s + ext);
            if (n.exists() || !f.renameTo(n)) Util.toast(this, "No se pudo renombrar");
            else if (n.isFile()) Util.scan(this, f, n);
            else for (File img : Util.images(n)) Util.scan(this, new File(f, img.getName()), img);
            selected.clear();
            reload();
        });
    }

    // ---- Navigation ----

    private void toggle(File f) {
        if (f.isDirectory() && Library.isProtected(f)) {
            Util.toast(this, "Esta carpeta del sistema no se puede mover ni borrar");
            return;
        }
        if (!selected.remove(f)) selected.add(f);
        buttons();
        adapter.notifyDataSetChanged();
    }

    private void tap(File f) {
        if (!selected.isEmpty()) toggle(f);
        else if (f.isDirectory()) {
            positions.push(list.onSaveInstanceState());
            dir = f;
            build();
            list.setSelection(0);
        } else {
            List<File> around = new ArrayList<>();
            for (Row r : rows) if (r.files != null && !r.cards) around.addAll(r.files);
            ViewerActivity.sequence = around;
            startActivity(new Intent(this, ViewerActivity.class).putExtra("path", f.getPath()));
        }
    }

    private void up() {
        selected.clear();
        File parent = dir.getParentFile();
        // Go to the parent album only if we came from it.
        dir = positions.size() > 1 ? parent : null;
        build();
        if (!positions.isEmpty()) list.onRestoreInstanceState(positions.pop());
    }

    @Override public void onBackPressed() {
        if (!selected.isEmpty()) { selected.clear(); build(); }
        else if (dir != null) up();
        else if (tab != PHOTOS) { tab = PHOTOS; query = ""; build(); list.setSelection(0); }
        else super.onBackPressed();
    }

    // ---- Views ----

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private TextView text(String s, int size, int gravity) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(Color.WHITE);
        t.setGravity(gravity);
        return t;
    }

    private ImageView icon(int res, Runnable run) {
        ImageView i = new ImageView(this);
        i.setImageResource(res);
        i.setPadding(dp(14), dp(14), dp(14), dp(14));
        i.setOnClickListener(v -> run.run());
        return i;
    }

    private View headerView() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(text(title(), 34, Gravity.CENTER), new LinearLayout.LayoutParams(-1, dp(200)));
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(dp(8), 0, dp(8), 0);
        if (dir != null) actions.addView(icon(R.drawable.ic_back, this::up), dp(52), dp(52));
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        if (allowed()) {
            if (dir == null && tab == ALBUMS) actions.addView(icon(R.drawable.ic_search, () ->
                    Util.ask(this, "Buscar álbum", query, s -> { query = s; build(); })), dp(52), dp(52));
            if (dir != null || tab == ALBUMS)
                actions.addView(icon(R.drawable.ic_add, this::newAlbum), dp(52), dp(52));
            if (dir != null || tab != MENU)
                actions.addView(icon(R.drawable.ic_more, () -> {
                    if (dir == null && tab == ALBUMS) chooseSort(); else chooseColumns();
                }), dp(52), dp(52));
        }
        box.addView(actions, new LinearLayout.LayoutParams(-1, dp(56)));
        return box;
    }

    private void thumbnail(ImageView image, File f) {
        String key = f.getPath() + f.lastModified();
        image.setTag(key);
        Bitmap b = cache.get(key);
        if (b != null) image.setImageBitmap(b);
        else pool.execute(() -> {
            Bitmap t = Util.load(f, 400);
            if (t == null) return;
            cache.put(key, t);
            image.post(() -> { if (key.equals(image.getTag())) image.setImageBitmap(t); });
        });
    }

    private View cell(File f, boolean card) {
        FrameLayout cell = new FrameLayout(this);
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cell.addView(image, -1, -1);
        if (card) {
            cell.setBackground(round(0xFF222224, 22));
            cell.setClipToOutline(true);
            Library.Info info = library.info(f);
            File cover = info.cover;
            int count = Library.isContainer(f) ? info.direct : info.total;
            // A container's cover should be one of its own photos.
            if (Library.isContainer(f)) {
                List<File> own = Util.images(f);
                cover = own.isEmpty() ? null : own.get(0);
            }
            if (cover != null) thumbnail(image, cover);
            TextView t = text(name(f) + "\n" + count, 15, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
            t.setMaxLines(2);
            t.setPadding(dp(6), 0, dp(6), dp(12));
            t.setShadowLayer(8, 0, 2, Color.BLACK);
            t.setBackgroundColor(0x33000000);
            cell.addView(t, -1, -1);
        } else thumbnail(image, f);
        if (selected.contains(f)) {
            TextView mark = text("✔", 30, Gravity.CENTER);
            mark.setTextColor(0xFFFFD54F);
            mark.setBackgroundColor(0x99000000);
            cell.addView(mark, -1, -1);
        }
        cell.setOnClickListener(v -> tap(f));
        cell.setOnLongClickListener(v -> { toggle(f); return true; });
        return cell;
    }

    private class Rows extends BaseAdapter {
        public int getCount() { return rows.size(); }
        public Object getItem(int i) { return rows.get(i); }
        public long getItemId(int i) { return i; }
        // Rows are built fresh each time; only the bitmaps are cached.
        @Override public int getItemViewType(int i) { return IGNORE_ITEM_VIEW_TYPE; }

        public View getView(int i, View old, ViewGroup parent) {
            Row r = rows.get(i);
            if (r.header) return headerView();
            if (r.label != null) {
                TextView t = text(r.label, 18, Gravity.START);
                t.setTypeface(Typeface.DEFAULT_BOLD);
                t.setPadding(dp(20), dp(20), dp(20), dp(12));
                return t;
            }
            if (r.action != null) {
                TextView t = text(r.action, 17, Gravity.CENTER_VERTICAL);
                t.setPadding(dp(24), dp(18), dp(24), dp(18));
                t.setOnClickListener(v -> r.run.run());
                return t;
            }
            int columns = r.cards ? 3 : columns();
            int gap = dp(r.cards ? 11 : 1);
            int side = r.cards ? dp(14) - gap / 2 : 0;
            int size = (parent.getWidth() - 2 * side) / columns - gap;
            LinearLayout line = new LinearLayout(MainActivity.this);
            line.setPadding(side, 0, side, 0);
            for (File f : r.files) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
                lp.setMargins(gap / 2, gap / 2, gap / 2, gap / 2);
                line.addView(cell(f, r.cards), lp);
            }
            return line;
        }
    }

    @Override protected void onDestroy() {
        pool.shutdownNow();
        scanner.shutdownNow();
        super.onDestroy();
    }
}
