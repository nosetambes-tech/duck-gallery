package com.duck.gallery;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.res.ColorStateList;
import android.text.format.Formatter;
import android.content.Intent;
import android.media.MediaScannerConnection;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Supplier;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private static final int PHOTOS = 0, ALBUMS = 1;
    // Screens reached from the menu. NONE means one of the two tabs.
    private static final int NONE = 0, VIDEOS = 1, FAVORITES = 2, RECENT = 3, TRASH = 4,
            SETTINGS = 5, DUPLICATES = 6;
    private static final int ALL = 0, IMAGES = 1, ONLY_VIDEOS = 2, GIFS = 3;
    private static final int NOTES = 99, ARCHIVE = 98, CLEAN = 97, LOCKED_UNUSED = 94;

    private static final class Row {
        String label;          // section title
        List<File> files;      // thumbnails or album cards
        boolean cards, header;
        List<File> group;       // files under a month title
        View view;             // ready-made row
        File listFile;         // one file or album shown as a list line
        int mosaic;            // 0 = plain row, 1 = big tile + stacks, 2 = wide tile + singles
        boolean flip;          // big tile on the right
        int mcols;
    }

    private int tab = PHOTOS, screen = NONE, filter = ALL;
    private File dir; // open album, or null
    private String query = "";
    private Library library = Library.cached != null ? Library.cached : new Library();
    private boolean loaded = Library.cached != null;
    private int scans;
    private List<List<File>> duplicates; // null while searching
    private final List<Row> rows = new ArrayList<>();
    private final Set<File> selected = new LinkedHashSet<>();
    private boolean selecting;
    private final Deque<Parcelable> positions = new ArrayDeque<>();

    private final ExecutorService scanner = Executors.newSingleThreadExecutor();
    private final Map<File, Object[]> covers = new HashMap<>(); // album card: cover and count

    private ListView list;
    private BaseAdapter adapter;
    private boolean reordering;
    private List<File> shownAlbums = new ArrayList<>();
    private LinearLayout bar, compact;
    private View compactMore, compactCancel, compactRefresh;
    private TextView compactTitle;

    @Override protected void onCreate(Bundle state) {
        Look.apply(this);
        super.onCreate(state);
        watchCrashes();
        Index.init(this);
        new Thread(Index::build, "index").start();
        if (state == null) tab = pref("startTab", PHOTOS);
        if (state != null) {
            tab = state.getInt("tab");
            screen = state.getInt("screen");
            if (state.getString("dir") != null) dir = new File(state.getString("dir"));
        }
        FrameLayout root = new FrameLayout(this);
        rootView = root;
        root.setFitsSystemWindows(true);

        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(96));
        list.setSmoothScrollbarEnabled(false); // cheaper scrolling with rows of different heights
        list.setScrollingCacheEnabled(false);
        list.setAnimationCacheEnabled(false);
        adapter = new Rows();
        list.setAdapter(adapter);
        list.setOnDragListener((v, e) -> {
            if (!reorderOn()) return false;
            switch (e.getAction()) {
                case DragEvent.ACTION_DRAG_STARTED: return e.getLocalState() instanceof File;
                case DragEvent.ACTION_DRAG_LOCATION:
                    if (e.getY() < dp(120)) list.scrollListBy(-dp(16));
                    else if (e.getY() > list.getHeight() - dp(160)) list.scrollListBy(dp(16));
                    return true;
                case DragEvent.ACTION_DROP: {
                    File to = albumAt(e.getX(), e.getY());
                    File from = (File) e.getLocalState();
                    if (to != null && !to.equals(from)) moveAlbum(from, to);
                    return true;
                }
                default: return true;
            }
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            public void onScrollStateChanged(AbsListView v, int s) { }
            public void onScroll(AbsListView v, int first, int visible, int total) {
                if (compact != null) compact.setVisibility(first > 0 ? View.VISIBLE : View.GONE);
            }
        });
        root.addView(list, -1, -1);

        // Small title bar shown once the big header has scrolled away.
        compact = new LinearLayout(this);
        compact.setGravity(Gravity.CENTER_VERTICAL);
        compact.setBackgroundColor(Look.topBar());
        compact.setPadding(dp(16), 0, dp(8), 0);
        compactTitle = text("", 18, Gravity.START);
        compactTitle.setTypeface(Look.bold());
        compact.addView(compactTitle, new LinearLayout.LayoutParams(0, -2, 1));
        compactRefresh = icon(R.drawable.ic_restore, this::refreshAll);
        compact.addView(compactRefresh, dp(52), dp(52));
        compactMore = icon(R.drawable.ic_more, this::overflow);
        compact.addView(compactMore, dp(52), dp(52));
        compactCancel = cancelButton();
        compact.addView(compactCancel, -2, dp(52));
        compact.setVisibility(View.GONE);
        root.addView(compact, new FrameLayout.LayoutParams(-1, dp(56)));

        bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.setBackground(round(Look.bar(), 36));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, dp(68), Gravity.BOTTOM);
        lp.setMargins(dp(12), 0, dp(12), dp(10));
        root.addView(bar, lp);
        setContentView(root);
    }

    /** If the app ever closes by itself, the next start shows why, to make fixing it possible. */
    private void watchCrashes() {
        File log = new File(getFilesDir(), "crash.txt");
        if (log.exists()) {
            try (BufferedReader r = new BufferedReader(new FileReader(log))) {
                StringBuilder message = new StringBuilder();
                for (String line; (line = r.readLine()) != null && message.length() < 1500; )
                    message.append(line).append('\n');
                new Dlg(this).setTitle("La app se cerró. Manda una captura de esto")
                        .setMessage(message).setPositiveButton("Cerrar", null).show();
            } catch (IOException ignored) { }
            log.delete();
        }
        Thread.UncaughtExceptionHandler next = Thread.getDefaultUncaughtExceptionHandler();
        if (next != null && next.getClass().getName().startsWith("com.duck")) return;
        Thread.setDefaultUncaughtExceptionHandler(new CrashLog(log, next));
    }

    private static final class CrashLog implements Thread.UncaughtExceptionHandler {
        private final File log;
        private final Thread.UncaughtExceptionHandler next;

        CrashLog(File log, Thread.UncaughtExceptionHandler next) {
            this.log = log;
            this.next = next;
        }

        @Override public void uncaughtException(Thread t, Throwable e) {
            try (PrintWriter w = new PrintWriter(log)) {
                e.printStackTrace(w);
            } catch (IOException ignored) { }
            if (next != null) next.uncaughtException(t, e);
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", tab);
        out.putInt("screen", screen);
        if (dir != null) out.putString("dir", dir.getPath());
    }

    @Override protected void onResume() {
        super.onResume();
        if (!allowed()) { askPermission(); return; }
        if (!loaded && Library.cached != null) { library = Library.cached; loaded = true; }
        boolean old = !loaded || Library.stale || System.currentTimeMillis() - Library.at > 10 * 60_000L;
        if (old) reload(); else build();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_BACKGROUND) Thumbs.clear();
    }

    private boolean allowed() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void askPermission() {
        rows.clear();
        rows.add(header());
        rows.add(wrap(pill("Dar permiso para ver tus fotos", () -> {
            if (Build.VERSION.SDK_INT >= 30) {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } else requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        })));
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
        if (loaded) { // hidden albums and favorites take effect at once
            library = Library.of(library.raw);
            Library.cached = library;
            MovePicker.warm();
        }
        build();
        if (screen == DUPLICATES) return;
        final int mine = ++scans;
        final File saved = new File(getCacheDir(), "library.txt");
        scanner.execute(() -> {
            if (!loaded && Library.cached == null) {
                // First start: show what was found last time while the new scan runs.
                Library disk = Library.load(saved);
                if (disk != null) runOnUiThread(() -> {
                    if (isDestroyed() || loaded) return;
                    library = disk;
                    Library.cached = disk;
                    MovePicker.warm();
                    loaded = true;
                    build();
                });
            }
            Library l = Library.scan();
            Library.cached = l;
            MovePicker.warm();
            Library.save(l, saved);
            runOnUiThread(() -> {
                if (mine != scans || isDestroyed()) return;
                library = l;
                loaded = true;
                build();
            });
        });
    }

    // ---- Rows ----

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

    private Row wrap(View v) {
        Row r = new Row();
        r.view = v;
        return r;
    }

    private void addRows(List<File> files, int columns, boolean cards) {
        if (!cards && layoutMode == 1) { addMosaic(files, Math.max(3, columns)); return; }
        for (int i = 0; i < files.size(); i += columns) {
            Row r = new Row();
            r.cards = cards;
            r.files = new ArrayList<>(files.subList(i, Math.min(i + columns, files.size())));
            rows.add(r);
        }
    }

    /** Mosaico: tiles of different sizes (a big one with stacks of small ones, a wide one with singles). */
    private void addMosaic(List<File> files, int cols) {
        int i = 0, n = 0;
        while (i < files.size()) {
            Row r = new Row();
            r.mosaic = n % 2 == 0 ? 1 : 2;
            r.flip = (n / 2) % 2 == 1;
            r.mcols = cols;
            int take = r.mosaic == 1 ? 1 + 2 * (cols - 2) : cols - 1;
            r.files = new ArrayList<>(files.subList(i, Math.min(i + take, files.size())));
            rows.add(r);
            i += take;
            n++;
        }
    }

    private int thumbBoost = 1;

    private int pref(String key, int def) { return getPreferences(MODE_PRIVATE).getInt(key, def); }

    private void setPref(String key, int value) {
        getPreferences(MODE_PRIVATE).edit().putInt(key, value).apply();
        build();
    }

    private int columns() { return pref("columns", 4); }
    private int albumColumns() { return albumLayoutMode == 1 ? 2 : pref("albumColumns", 3); }

    private boolean matches(File f) {
        if (filter == IMAGES) return !Util.isVideo(f) && !Util.isGif(f);
        if (filter == ONLY_VIDEOS) return Util.isVideo(f);
        if (filter == GIFS) return Util.isGif(f);
        return true;
    }

    private int layoutMode, albumLayoutMode;

    /** Favorites, read once per screen build so each photo only checks a set. */
    private Set<String> favSet = new HashSet<>();

    private void build() {
        favSet = Store.favorites();
        layoutMode = pref("layout", 0);
        albumLayoutMode = pref("albumLayout", 0);
        rows.clear();
        covers.clear();
        rows.add(header());
        if (dir != null) buildAlbum();
        else if (screen == SETTINGS) buildSettings();
        else if (screen == DUPLICATES) buildDuplicates();
        else if (screen == TRASH) buildTrash();
        else if (screen != NONE) buildCollection();
        else if (tab == PHOTOS) buildTimeline();
        else buildAlbums();
        if (!selected.isEmpty()) {
            Set<File> visible = new HashSet<>();
            for (Row r : rows) { if (r.files != null) visible.addAll(r.files); if (r.listFile != null) visible.add(r.listFile); }
            selected.retainAll(visible);
        }
        refresh();
    }

    /** Redraws without rebuilding the rows. */
    private void refresh() {
        if (!rows.isEmpty() && rows.get(0).header) rows.get(0).view = null; // header is rebuilt once per change
        compactTitle.setText(selecting ? count() : title());
        compactMore.setVisibility(selecting ? View.GONE : View.VISIBLE);
        compactRefresh.setVisibility(selecting ? View.GONE : View.VISIBLE);
        compactCancel.setVisibility(selecting ? View.VISIBLE : View.GONE);
        buttons();
        adapter.notifyDataSetChanged();
    }

    private String count() {
        return selected.size() == 1 ? "1 seleccionado" : selected.size() + " seleccionados";
    }

    private View cancelButton() {
        TextView t = text("Cancelar", 17, Gravity.CENTER);
        t.setTypeface(Look.bold());
        t.setPadding(dp(16), dp(10), dp(16), dp(10));
        t.setOnClickListener(v -> { clearSelection(); build(); });
        return t;
    }

    private TextView circle(boolean on) { return circle(on, Color.WHITE, Color.BLACK); }

    private TextView circle(boolean on, int ring, int check) {
        TextView t = text("", 15, Gravity.CENTER);
        styleCircle(t, on, ring, check);
        return t;
    }

    private void styleCircle(TextView t, boolean on, int ring, int check) {
        t.setText(on ? "✓" : "");
        t.setTextColor(check);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(on ? ring : 0x22000000);
        g.setStroke(dp(2), ring);
        t.setBackground(g);
    }

    /** What "Todo" selects: the files on screen, or the albums when there are only albums. */
    private List<File> selectable() {
        List<File> files = new ArrayList<>(), albums = new ArrayList<>();
        for (Row r : rows) {
            if (r.files == null) continue;
            if (!r.cards) files.addAll(r.files);
            else albums.addAll(r.files);
        }
        return files.isEmpty() ? albums : files;
    }

    private void selectGroup(List<File> group) {
        if (selected.containsAll(group)) selected.removeAll(group);
        else selected.addAll(group);
        refresh();
    }

    private View selectionHeader() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(text(count(), 34, Gravity.CENTER), new LinearLayout.LayoutParams(-1, dp(200)));
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(dp(20), 0, dp(8), 0);
        List<File> all = selectable();
        LinearLayout every = new LinearLayout(this);
        every.setOrientation(LinearLayout.VERTICAL);
        every.setGravity(Gravity.CENTER_HORIZONTAL);
        every.addView(circle(!all.isEmpty() && selected.containsAll(all), Look.text(), Look.background()), dp(26), dp(26));
        every.addView(text("Todo", 13, Gravity.CENTER));
        every.setOnClickListener(v -> selectGroup(all));
        actions.addView(every);
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        actions.addView(cancelButton());
        box.addView(actions, new LinearLayout.LayoutParams(-1, dp(64)));
        return box;
    }

    private long dateOf(File f) {
        Long d = library.dates.get(f);
        return d != null ? d : f.lastModified();
    }

    /** Orders photos the way the person chose in "Cambiar diseño". */
    private void orderFiles(List<File> files) { orderFiles(files, false); }

    private void orderFiles(List<File> files, boolean newestFirst) {
        int by = pref("photoSort", 0);
        if (by == 0 && newestFirst) { if (pref("photoDir", 0) == 1) Collections.reverse(files); return; } // the library is already newest first
        Comparator<File> c;
        switch (by) {
            case 1: c = (x, y) -> x.getName().compareToIgnoreCase(y.getName()); break;
            case 2: c = (x, y) -> Long.compare(y.length(), x.length()); break;
            case 3: c = (x, y) -> {
                int p = String.valueOf(x.getParent()).compareToIgnoreCase(String.valueOf(y.getParent()));
                return p != 0 ? p : x.getName().compareToIgnoreCase(y.getName());
            }; break;
            case 4: Collections.shuffle(files); return;
            default: c = (x, y) -> Long.compare(dateOf(y), dateOf(x));
        }
        files.sort(c);
        if (pref("photoDir", 0) == 1) Collections.reverse(files);
    }

    /** Photos as a grid or as list lines, depending on the chosen layout. */
    private void addFiles(List<File> files) {
        if (pref("layout", 0) == 2) {
            for (File f : files) {
                Row r = new Row();
                r.listFile = f;
                rows.add(r);
            }
        } else addRows(files, columns(), false);
    }

    private static final class ListCell {
        ImageView image;
        TextView title, sub;
        View mark;
    }

    private static final SimpleDateFormat LIST_DATE = new SimpleDateFormat("d MMM yyyy", new Locale("es", "CO"));

    /** One line of the list layout. The line is reused while scrolling, so only its contents change. */
    private View listLine(File f, View old) {
        LinearLayout r;
        ListCell c;
        if (old instanceof LinearLayout && old.getTag() instanceof ListCell) {
            r = (LinearLayout) old;
            c = (ListCell) old.getTag();
        } else {
            r = new LinearLayout(this);
            c = new ListCell();
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(14), dp(6), dp(14), dp(6));
            c.image = new ImageView(this);
            c.image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            c.image.setClipToOutline(true);
            c.image.setBackground(round(Look.card(), 14));
            r.addView(c.image, dp(58), dp(58));
            LinearLayout w = new LinearLayout(this);
            w.setOrientation(LinearLayout.VERTICAL);
            w.setPadding(dp(14), 0, dp(8), 0);
            c.title = text("", 16, Gravity.START);
            c.title.setMaxLines(1);
            c.title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            w.addView(c.title);
            c.sub = text("", 12, Gravity.START);
            c.sub.setTextColor(0xFF999999);
            w.addView(c.sub);
            r.addView(w, new LinearLayout.LayoutParams(0, -2, 1));
            c.mark = circle(false, Look.text(), Look.background());
            r.addView(c.mark, dp(26), dp(26));
            r.setTag(c);
        }
        final boolean on = selected.contains(f);
        r.setBackground(on ? round(Look.active(), 18) : null);
        final boolean dir = f.isDirectory();
        File shown = f;
        Library.Info info = dir && loaded ? library.info(f) : null;
        if (dir) shown = info != null ? info.cover : null;
        if (shown != null) {
            c.image.clearColorFilter();
            c.image.setPadding(0, 0, 0, 0);
            Thumbs.load(c.image, shown, stamp(shown), dp(120));
        } else {
            c.image.setTag(null);
            c.image.setImageResource(R.drawable.ic_folder);
            c.image.setColorFilter(0xFF999999);
            c.image.setPadding(dp(14), dp(14), dp(14), dp(14));
        }
        c.title.setText(dir ? name(f) : (screen != FAVORITES && favSet.contains(f.getPath()) ? "♥ " : "") + f.getName());
        c.sub.setText(dir ? (info == null ? "" : info.total + (info.total == 1 ? " elemento" : " elementos"))
                : Formatter.formatFileSize(this, f.length()) + "  ·  " + LIST_DATE.format(new Date(dateOf(f))));
        c.mark.setVisibility(selecting ? View.VISIBLE : View.GONE);
        if (selecting) styleCircle((TextView) c.mark, on, Look.text(), Look.background());
        r.setOnClickListener(v -> tap(f));
        r.setOnLongClickListener(v -> { toggle(f); return true; });
        return r;
    }

    /** True when the folder, or one of its parents, was switched off for the Photos tab. */
    private static boolean offTimeline(File dir, Set<String> off, Map<String, Boolean> cache) {
        if (dir == null) return false;
        String k = dir.getPath();
        Boolean known = cache.get(k);
        if (known != null) return known;
        boolean r = off.contains(k) || offTimeline(dir.getParentFile(), off, cache);
        cache.put(k, r);
        return r;
    }

    private void buildTimeline() {
        List<File> all = new ArrayList<>();
        final Set<String> off = Store.offTimeline();
        final Map<String, Boolean> offCache = new HashMap<>();
        for (File f : library.media) if (matches(f) && (off.isEmpty() || !offTimeline(f.getParentFile(), off, offCache))) all.add(f);
        if (all.isEmpty()) {
            rows.add(label(loaded ? "No hay archivos" : "Cargando…"));
            return;
        }
        orderFiles(all, true);
        int sections = pref("sections", 0);
        if (pref("photoSort", 0) != 0 || sections == 2) {
            addFiles(all);
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat(sections == 1 ? "d 'de' MMMM yyyy" : "MMMM yyyy", new Locale("es", "CO"));
        Calendar cal = Calendar.getInstance();
        long from = 0, to = 0; // the day or month being filled
        List<File> group = new ArrayList<>();
        Row title = null;
        for (File f : all) {
            long when = dateOf(f);
            if (title == null || when < from || when >= to) {
                addFiles(group);
                group.clear();
                cal.setTimeInMillis(when);
                if (sections == 0) cal.set(Calendar.DAY_OF_MONTH, 1);
                cal.set(Calendar.HOUR_OF_DAY, 0);
                cal.set(Calendar.MINUTE, 0);
                cal.set(Calendar.SECOND, 0);
                cal.set(Calendar.MILLISECOND, 0);
                from = cal.getTimeInMillis();
                String key = fmt.format(cal.getTime());
                cal.add(sections == 0 ? Calendar.MONTH : Calendar.DAY_OF_MONTH, 1);
                to = cal.getTimeInMillis();
                title = label(key.substring(0, 1).toUpperCase() + key.substring(1));
                title.group = new ArrayList<>();
                rows.add(title);
            }
            group.add(f);
            title.group.add(f);
        }
        addFiles(group);
    }

    private void buildAlbums() {
        if (!loaded) {
            rows.add(label("Cargando…"));
            return;
        }
        List<File> albums = library.albums();
        String q = query.toLowerCase();
        albums.removeIf(f -> !name(f).toLowerCase().contains(q));
        albums.removeIf(f -> library.info(f).total == 0); // empty albums stay out of sight until they hold something
        sort(albums);
        shownAlbums = new ArrayList<>(albums);
        if (reorderOn()) rows.add(wrap(pill("Arrastra los álbumes para ordenarlos  ·  Listo", () -> { reordering = false; build(); })));
        if (!query.isEmpty()) rows.add(wrap(pill("✕  Quitar búsqueda: " + query, () -> { query = ""; build(); })));
        if (pref("albumLayout", 0) == 2) {
            for (File f : albums) {
                Row r = new Row();
                r.listFile = f;
                rows.add(r);
            }
        } else addRows(albums, albumColumns(), true);
    }

    private void buildAlbum() {
        List<File> subs = Util.folders(dir);
        List<File> files = Util.media(dir);
        if (subs.isEmpty() && files.isEmpty()) {
            TextView t = text("Este álbum está vacío", 16, Gravity.CENTER);
            t.setTextColor(0xFF999999);
            t.setPadding(0, dp(24), 0, dp(12));
            rows.add(wrap(t));
            rows.add(wrap(pill("Crear subálbum", this::newAlbum)));
            return;
        }
        if (!subs.isEmpty()) {
            rows.add(label("Subálbumes  " + subs.size()));
            addRows(subs, albumColumns(), true);
        }
        files.removeIf(f -> !matches(f));
        if (!files.isEmpty()) {
            rows.add(label("Archivos  " + files.size()));
            orderFiles(files);
            addFiles(files);
        }
    }

    private void buildCollection() {
        List<File> files = new ArrayList<>(library.media);
        if (screen == VIDEOS) files.removeIf(f -> !Util.isVideo(f));
        if (screen == FAVORITES) {
            Set<String> fav = Store.favorites();
            files.removeIf(f -> !fav.contains(f.getPath()));
        }
        if (screen == RECENT) {
            long since = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(30);
            files.removeIf(f -> library.dates.get(f) < since);
        }
        addRows(files, columns(), false);
        if (files.isEmpty()) rows.add(label(loaded ? "Nada por aquí todavía" : "Cargando…"));
    }

    private void buildTrash() {
        List<File> files = Util.media(Store.TRASH);
        if (files.isEmpty()) rows.add(label("La papelera está vacía"));
        else rows.add(wrap(pill("Vaciar papelera", () -> Util.confirm(this,
                "¿Eliminar para siempre " + files.size() + " archivos? No se pueden recuperar.", () -> {
                    Store.destroy(files);
                    build();
                }))));
        addRows(files, columns(), false);
    }

    private void buildSettings() {
        rows.add(wrap(setting(R.drawable.ic_photos, 0xFF7C9A65, "Logo de la app",
                Logos.NAMES[Logos.current(this)], () -> {
                    Ui.Menu mm = new Ui.Menu(this).title("Logo de la app");
                    for (int i = 0; i < Logos.NAMES.length; i++) {
                        final int k = i;
                        mm.add(Logos.NAMES[i], R.drawable.ic_photos, Logos.current(this) == i, () -> {
                            Logos.set(this, k);
                            Util.toast(this, "Logo cambiado. El teléfono puede tardar unos segundos en mostrarlo");
                            build();
                        });
                    }
                    mm.show();
                })));
        rows.add(wrap(setting(R.drawable.ic_swipe, 0xFF7C9A65, "Sensibilidad al deslizar",
                Look.SENS_NAMES[Look.sensLevel(this)], () -> {
                    Ui.Menu mm = new Ui.Menu(this).title("Sensibilidad al deslizar");
                    for (int i = 0; i < Look.SENS_NAMES.length; i++) {
                        final int k = i;
                        mm.add(Look.SENS_NAMES[i], R.drawable.ic_swipe, Look.sensLevel(this) == i, () -> {
                            Look.setSens(this, k);
                            Util.toast(this, "Sensibilidad: " + Look.SENS_NAMES[k] + " (más alta = basta deslizar menos)");
                            build();
                        });
                    }
                    mm.show();
                })));
        rows.add(wrap(setting(R.drawable.ic_sort, 0xFF7C9A65, "Diseño de la app",
                Look.retro ? "Retro" : "Normal", () -> new Ui.Menu(this).title("Diseño de la app")
                        .add("Normal", R.drawable.ic_photos, !Look.retro, () -> { Look.setRetro(this, false); recreate(); })
                        .add("Retro (verde y monoespaciado)", R.drawable.ic_info, Look.retro, () -> { Look.setRetro(this, true); recreate(); })
                        .show())));
        if (!Look.retro) { // the retro design has its own colors
        rows.add(wrap(setting(R.drawable.ic_palette, 0xFF9C5BE8, "Color de fondo",
                Look.light ? "Blanco" : "Negro", () -> new Ui.Menu(this).title("Color de fondo")
                        .add("Negro", R.drawable.ic_night, !Look.light, () -> { Look.setLight(this, false); recreate(); })
                        .add("Blanco", R.drawable.ic_dot, 0xFFCCCCCC, Look.light, () -> { Look.setLight(this, true); recreate(); })
                        .show())));
        rows.add(wrap(setting(R.drawable.ic_letters, Ui.BLUE, "Color de letras",
                Look.inkName(Look.ink()), () -> {
                    int[] shown = {Look.light ? 0xFF000000 : 0xFFFFFFFF, 0xFF4A9BFF, 0xFFB57BFF};
                    Ui.Menu m = new Ui.Menu(this).title("Color de letras");
                    for (int i = 0; i < Look.INKS.length; i++) {
                        final int k = i;
                        m.add(Look.inkName(i), R.drawable.ic_dot, shown[i], Look.ink() == i, () -> { Look.setInk(this, k); recreate(); });
                    }
                    m.show();
                })));
        rows.add(wrap(setting(R.drawable.ic_palette, Ui.BLUE, "Color del diseño",
                Look.ACCENT_NAMES[Look.accent(this)], () -> {
                    Ui.Menu m = new Ui.Menu(this).title("Color del diseño");
                    for (int i = 0; i < Look.ACCENTS.length; i++) {
                        final int k = i;
                        m.add(Look.ACCENT_NAMES[i], R.drawable.ic_dot, Look.ACCENTS[i], Look.accent(this) == i, () -> { Look.setAccent(this, k); recreate(); });
                    }
                    m.show();
                })));
        }
        rows.add(wrap(setting(R.drawable.ic_lock, 0xFF3F51B5, "Bóveda",
                Vault.has(this) ? "Protegida con " + Vault.methodName(Vault.method(this)) + " · "
                        + Vault.count(this) + " archivos" : "Protege archivos con un código",
                () -> startActivity(new Intent(this, VaultActivity.class)))));
        if (!PhotoLock.list().isEmpty()) rows.add(wrap(setting(R.drawable.ic_lock, 0xFF8E6CF0, "Fotos protegidas (antiguas)",
                PhotoLock.list().size() + " fotos de la versión anterior", () -> startActivity(new Intent(this, LockedActivity.class)))));
        rows.add(wrap(setting(R.drawable.ic_heart, 0xFFEF5A6F, "Favoritos",
                Store.favorites().size() + " elementos", () -> open(FAVORITES))));
        rows.add(wrap(setting(R.drawable.ic_trash, 0xFFF07427, "Papelera",
                Util.media(Store.TRASH).size() + " elementos", () -> open(TRASH))));
        rows.add(wrap(setting(R.drawable.ic_copy, 0xFF10A8A0, "Detector de fotos",
                "Duplicadas, borrosas y oscuras", this::findChooser)));
        rows.add(wrap(setting(R.drawable.ic_folder, 0xFF7B61E8, "Álbumes ocultos",
                Store.hidden().size() + " álbumes", this::showHidden)));
        StatFs s = new StatFs(Util.ROOT.getPath());
        rows.add(wrap(setting(R.drawable.ic_storage, 0xFF4CBB50, "Almacenamiento",
                String.format(Locale.US, "%.1f GB libres de %.1f GB",
                        s.getAvailableBytes() / 1e9, s.getTotalBytes() / 1e9), () -> { })));
        rows.add(wrap(setting(R.drawable.ic_send, 0xFF3B82F6, "Cambiar de celular",
                "Llevar todas tus fotos y álbumes en un archivo", () -> startActivity(new Intent(this, MigrateActivity.class)))));
        rows.add(wrap(setting(R.drawable.ic_info, 0xFF2BB3A3, "Laboratorio de privacidad",
                "Analizar, editar y limpiar metadatos", () -> startActivity(new Intent(this, MetaLabActivity.class)))));
        rows.add(wrap(setting(R.drawable.ic_lock, 0xFF2BB3A3, "Metadatos al compartir",
                Shares.always(this) ? "Siempre se quitan" : "Preguntar cada vez", () ->
                new Ui.Menu(this).title("Al compartir una foto")
                        .add("Preguntar cada vez", R.drawable.ic_info, !Shares.always(this), () -> { Shares.setAlways(this, false); build(); })
                        .add("Quitar siempre los metadatos", R.drawable.ic_lock, Shares.always(this), () -> { Shares.setAlways(this, true); build(); })
                        .show())));
        rows.add(wrap(setting(R.drawable.ic_info, 0xFF8E8E93, "Información", "Archivitos", () ->
                new Dlg(this).setIcon(R.drawable.duck_logo).setTitle("Archivitos")
                        .setMessage("Tu galería con pato. 🦆").setPositiveButton("Cerrar", null).show())));
    }

    // ---- Duplicates ----

    private int findMode; // 0 duplicates, 1 blurry, 2 dark
    private List<File> weak; // blurry or dark photos; null while analyzing

    private void findChooser() {
        new Ui.Menu(this).title("¿Qué quieres buscar?")
                .add("Fotos duplicadas", R.drawable.ic_copy, () -> { findMode = 0; findDuplicates(); })
                .add("Fotos borrosas", R.drawable.ic_zoom_in, () -> chooseScope(1))
                .add("Fotos oscuras", R.drawable.ic_night, () -> chooseScope(2))
                .add("Fotos de un color", R.drawable.ic_palette, () -> chooseColor(null))
                .show();
    }

    private static final String[] COLOR_NAMES = {"rojo", "naranja", "amarillo", "verde", "celeste", "azul", "morado", "rosa", "marrón", "blanco", "gris", "negro"};
    private static final int[] COLOR_SHOWN = {0xFFE53935, 0xFFFB8C00, 0xFFFDD835, 0xFF43A047, 0xFF29B6F6, 0xFF1E4FD8, 0xFF8E24AA, 0xFFEC407A, 0xFF6D4C41, 0xFFF5F5F5, 0xFF9E9E9E, 0xFF111111};
    private int findColor;
    private java.util.Map<File, Float> colorShare = new java.util.HashMap<>();

    /** Asks which color to look for: a grid of color dots. */
    private void chooseColor(File album) {
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(10), dp(6), dp(10), dp(6));
        final Dialog[] dlg = new Dialog[1];
        LinearLayout line = null;
        for (int i = 0; i < COLOR_NAMES.length; i++) {
            if (i % 4 == 0) {
                line = new LinearLayout(this);
                grid.addView(line, new LinearLayout.LayoutParams(-1, -2));
            }
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setPadding(0, dp(8), 0, dp(8));
            View dot = new View(this);
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            g.setColor(COLOR_SHOWN[i]);
            g.setStroke(dp(2), 0x66888888);
            dot.setBackground(g);
            item.addView(dot, dp(48), dp(48));
            TextView t = text(COLOR_NAMES[i], 12, Gravity.CENTER);
            t.setPadding(0, dp(4), 0, 0);
            item.addView(t);
            item.setOnClickListener(v -> {
                if (dlg[0] != null) dlg[0].dismiss();
                findColor = idx;
                if (album != null) { findMode = 3; findDir = album; findWeak(); }
                else chooseScope(3);
            });
            line.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
        }
        dlg[0] = new Dlg(this).setTitle("¿Qué color buscas?").setView(grid).setNegativeButton("Cancelar", null).show();
    }

    /** Share of the picture (0..1) that falls in the wanted color family. */
    private static float colorShare(Bitmap b, int want) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        float[] hsv = new float[3];
        int hit = 0, n = 0;
        for (int y = 0; y < h; y += 2) {
            for (int x = 0; x < w; x += 2) {
                android.graphics.Color.colorToHSV(px[y * w + x], hsv);
                n++;
                if (family(hsv) == want) hit++;
            }
        }
        return n == 0 ? 0f : hit / (float) n;
    }

    /** Puts a pixel in one of the twelve families of COLOR_NAMES. */
    static int family(float[] hsv) {
        float hue = hsv[0], sat = hsv[1], val = hsv[2];
        if (val < 0.18f) return 11;                    // negro
        if (sat < 0.12f) return val > 0.85f ? 9 : 10;  // blanco / gris
        if (sat < 0.2f) return val > 0.9f ? 9 : 10;
        if (hue < 15 || hue >= 345) return 0;          // rojo
        if (hue < 40) return val < 0.6f ? 8 : 1;       // marrón / naranja
        if (hue < 70) return val < 0.4f && sat > 0.4f ? 8 : 2; // amarillo
        if (hue < 165) return 3;                       // verde
        if (hue < 205) return 4;                       // celeste
        if (hue < 255) return 5;                       // azul
        if (hue < 295) return 6;                       // morado
        return 7;                                      // rosa
    }

    private File findDir; // album being analyzed; null = the whole gallery

    /** Blurry and dark photos are analyzed one album at a time, which is much faster than the whole gallery. */
    private void chooseScope(int mode) {
        new Ui.Menu(this).title(mode == 1 ? "Fotos borrosas" : mode == 2 ? "Fotos oscuras" : "Color " + COLOR_NAMES[findColor])
                .add("Elegir un álbum (rápido)", R.drawable.ic_albums, () -> MovePicker.pick(this, "Analizar álbum", d -> {
                    findMode = mode;
                    findDir = d;
                    findWeak();
                }))
                .add("Toda la galería (lento)", R.drawable.ic_photos, () -> { findMode = mode; findDir = null; findWeak(); })
                .show();
    }

    private int scanDone, scanTotal;
    private String scanUnit = "analizadas";

    /** Live counter shown while a search runs: how many are done and how many there are in total. */
    private View progressPanel() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(24), dp(40), dp(24), dp(40));
        box.setBackground(round(Look.card(), 26));
        TextView big = text(scanDone + " de " + scanTotal, 34, Gravity.CENTER);
        big.setTypeface(Look.bold());
        box.addView(big);
        TextView sub = text("fotos " + scanUnit, 15, Gravity.CENTER);
        sub.setTextColor(0xFF999999);
        box.addView(sub);
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(Math.max(1, scanTotal));
        bar.setProgress(Math.min(scanDone, Math.max(1, scanTotal)));
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, dp(6));
        bl.topMargin = dp(18);
        box.addView(bar, bl);
        TextView hint = text(scanTotal == 0 ? "No hay fotos para revisar" : "Puedes salir: la búsqueda sigue y lo ya medido queda guardado", 12, Gravity.CENTER);
        hint.setTextColor(0xFF999999);
        hint.setPadding(0, dp(14), 0, 0);
        box.addView(hint);
        FrameLayout out = new FrameLayout(this);
        out.setPadding(dp(8), dp(8), dp(8), dp(8));
        out.addView(box);
        return out;
    }

    private void findWeak() {
        weak = null;
        final int mode = findMode;
        final int wantColor = findColor;
        final File only = findDir;
        List<File> files = new ArrayList<>();
        for (File f : library.media) if (only == null || only.equals(f.getParentFile())) files.add(f);
        final int token = ++weakToken;
        weakProgress = "";
        final List<File> work = new ArrayList<>();
        for (File f : files) if (!(Util.isVideo(f) || Util.isGif(f) || PhotoLock.is(f) || !f.isFile())) work.add(f);
        scanTotal = work.size();
        scanDone = 0;
        scanUnit = "analizadas";
        open(DUPLICATES);
        Thread t = new Thread(() -> {
            Analyzer.run(this, work, (d, total) -> runOnUiThread(() -> {
                if (token != weakToken || isDestroyed()) return;
                scanDone = work.size() - total + d; // photos measured in earlier searches already count
                weakProgress = total == 0 ? "" : d + " de " + total;
                if (weak == null && screen == DUPLICATES && dir == null) build();
            }), () -> token != weakToken || isDestroyed());
            if (token != weakToken || isDestroyed()) return;
            List<File> bad = new ArrayList<>();
            final java.util.Map<File, Float> share = new java.util.HashMap<>();
            final float need = wantColor >= 9 ? 0.4f : 0.3f; // white, gray and black must cover more of the picture
            for (File f : work) {
                float[] m = Analyzer.known(f);
                if (m == null) continue;
                if (mode == 3) {
                    float sh = m[Analyzer.COLORS + wantColor];
                    if (sh >= need) { bad.add(f); share.put(f, sh); }
                } else if (mode == 1 ? m[Analyzer.BLUR] < 45 : m[Analyzer.BRIGHT] < 45) bad.add(f);
            }
            if (mode == 3) Collections.sort(bad, (x, y) -> Float.compare(share.get(y), share.get(x)));
            runOnUiThread(() -> {
                if (isDestroyed() || token != weakToken) return;
                if (findMode != mode) return;
                colorShare = share;
                weak = bad;
                if (screen == DUPLICATES && dir == null) build();
            });
        }, "analyzer");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    private int weakToken;
    private String weakProgress = "";

    private static int[] gray(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            px[i] = (((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 151 + (c & 255) * 28) >> 8;
        }
        return px;
    }

    /** Few sharp edges: the variance of a Laplacian filter is small when the photo is out of focus. */
    private static boolean isBlurry(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        if (w < 8 || h < 8) return false;
        int[] g = gray(b);
        double sum = 0, sum2 = 0;
        int n = 0;
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                int i = y * w + x;
                int l = 4 * g[i] - g[i - 1] - g[i + 1] - g[i - w] - g[i + w];
                sum += l;
                sum2 += (double) l * l;
                n++;
            }
        }
        double mean = sum / n;
        return sum2 / n - mean * mean < 45;
    }

    private static boolean isDark(Bitmap b) {
        int[] g = gray(b);
        long total = 0;
        for (int v : g) total += v;
        return total / (double) g.length < 45;
    }

    private void buildWeak() {
        String what = findMode == 1 ? "borrosas" : findMode == 2 ? "oscuras" : "de color " + COLOR_NAMES[findColor];
        String listTitle = findMode == 1 ? "Fotos borrosas" : findMode == 2 ? "Fotos oscuras" : "Color " + COLOR_NAMES[findColor];
        if (weak == null) {
            rows.add(label("Analizando fotos…"));
            rows.add(wrap(progressPanel()));
            return;
        }
        weak.removeIf(f -> !f.exists());
        if (weak.isEmpty()) {
            rows.add(label("No se encontraron fotos " + what));
            return;
        }
        final List<File> all = new ArrayList<>(weak);
        rows.add(wrap(resultPanel(all, what, listTitle)));
        rows.add(label(all.size() + " fotos " + what + " · toca una para revisarla"));
        addRows(weak, columns(), false);
    }

    /** Summary card plus big action tiles for the photos a detector found. */
    private View resultPanel(List<File> all, String what, String listTitle) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(4), dp(4), dp(4), dp(4));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(18), dp(16), dp(18), dp(16));
        head.setBackground(round(Look.card(), 26));
        if (findMode == 3) {
            View dot = new View(this);
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            g.setColor(COLOR_SHOWN[findColor]);
            g.setStroke(dp(2), 0x66888888);
            dot.setBackground(g);
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(40), dp(40));
            dl.rightMargin = dp(14);
            head.addView(dot, dl);
        }
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        long bytes = 0;
        for (File f : all) bytes += f.length();
        TextView big = text(all.size() + (all.size() == 1 ? " foto " : " fotos ") + what, 20, Gravity.START);
        big.setTypeface(Look.bold());
        words.addView(big);
        TextView sub = text(android.text.format.Formatter.formatFileSize(this, bytes) + (findDir == null ? " · toda la galería" : " · " + findDir.getName()), 13, Gravity.START);
        sub.setTextColor(0xFF999999);
        words.addView(sub);
        head.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        box.addView(head, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout r1 = new LinearLayout(this);
        r1.addView(actionTile(R.drawable.ic_swipe, 0xFF2BB3A3, "Limpiar", "Deslizar · doble toque ♥", () ->
                SwipeCleanActivity.startWith(this, listTitle, all)), tileLp());
        r1.addView(actionTile(R.drawable.ic_albums, 0xFF3B82F6, "Ordenar", "A dos álbumes", () ->
                SortActivity.startWith(this, all)), tileLp());
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(-1, -2);
        l1.topMargin = dp(8);
        box.addView(r1, l1);

        LinearLayout r2 = new LinearLayout(this);
        r2.addView(actionTile(R.drawable.ic_trash, 0xFFE0434B, "Papelera", "Enviar las " + all.size(), () -> Util.confirmTrash(this, all, () -> {
            Util.delete(this, all);
            weak = null;
            reload();
            findWeak();
        })), tileLp());
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(-1, -2);
        l2.topMargin = dp(8);
        box.addView(r2, l2);
        return box;
    }

    private LinearLayout.LayoutParams tileLp() {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, -2, 1);
        l.setMargins(dp(4), 0, dp(4), 0);
        return l;
    }

    private View actionTile(int icon, int color, String title, String sub, Runnable run) {
        LinearLayout t = Ui.press(new LinearLayout(this));
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setPadding(dp(8), dp(16), dp(8), dp(14));
        t.setBackground(round(Look.card(), 24));
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(Color.WHITE);
        i.setPadding(dp(13), dp(13), dp(13), dp(13));
        i.setBackground(round(color, 28));
        t.addView(i, dp(52), dp(52));
        TextView a = text(title, 16, Gravity.CENTER);
        a.setTypeface(Look.bold());
        a.setPadding(0, dp(10), 0, 0);
        t.addView(a);
        TextView b = text(sub, 12, Gravity.CENTER);
        b.setTextColor(0xFF999999);
        t.addView(b);
        t.setOnClickListener(v -> run.run());
        return t;
    }

    private void findDuplicates() {
        duplicates = null;
        List<File> files = new ArrayList<>(library.media);
        scanTotal = files.size();
        scanDone = 0;
        scanUnit = "comparadas";
        open(DUPLICATES);
        scanner.execute(() -> {
            Map<Long, List<File>> bySize = new HashMap<>();
            for (File f : files) if (!PhotoLock.is(f)) bySize.computeIfAbsent(f.length(), k -> new ArrayList<>()).add(f);
            List<List<File>> found = new ArrayList<>();
            int alone = 0;
            for (List<File> same : bySize.values()) if (same.size() < 2) alone += same.size();
            final int[] seen = {alone}; // files with a unique size need no comparing
            runOnUiThread(() -> { scanDone = seen[0]; if (duplicates == null && screen == DUPLICATES && findMode == 0) build(); });
            for (List<File> same : bySize.values()) {
                if (same.size() < 2) continue;
                Map<String, List<File>> byContent = new HashMap<>();
                for (File f : same) {
                    String h = hash(f);
                    if (h != null) byContent.computeIfAbsent(h, k -> new ArrayList<>()).add(f);
                    if (++seen[0] % 10 == 0) {
                        final int now = seen[0];
                        runOnUiThread(() -> { scanDone = now; if (duplicates == null && screen == DUPLICATES && findMode == 0 && dir == null) build(); });
                    }
                }
                for (List<File> g : byContent.values()) if (g.size() > 1) found.add(g);
            }
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                duplicates = found;
                if (screen == DUPLICATES && dir == null) build();
            });
        });
    }

    private static String hash(File f) {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            for (int n; (n = in.read(buffer)) > 0; ) md.update(buffer, 0, n);
            return Arrays.toString(md.digest());
        } catch (Exception e) {
            return null;
        }
    }

    private void buildDuplicates() {
        if (findMode != 0) { buildWeak(); return; }
        if (duplicates == null) {
            rows.add(label("Buscando archivos repetidos…"));
            rows.add(wrap(progressPanel()));
            return;
        }
        for (List<File> g : duplicates) g.removeIf(f -> !f.exists());
        duplicates.removeIf(g -> g.size() < 2);
        if (duplicates.isEmpty()) {
            rows.add(label("No hay archivos repetidos"));
            return;
        }
        List<File> extra = new ArrayList<>();
        for (List<File> g : duplicates) extra.addAll(g.subList(1, g.size()));
        rows.add(wrap(pill("Revisar rápido (" + duplicates.size() + " grupos)", () -> ReviewActivity.start(this, 0, new ArrayList<>(duplicates)))));
        rows.add(wrap(pill("Enviar " + extra.size() + " copias a la papelera", () -> Util.confirm(this,
                "Se conserva uno de cada grupo. ¿Enviar las copias a la papelera?", () -> {
                    Util.delete(this, extra);
                    reload();
                    build();
                }))));
        for (List<File> g : duplicates) {
            rows.add(label(g.size() + " iguales"));
            addRows(g, columns(), false);
        }
    }

    // ---- Menus ----

    private void overflow() {
        List<String> names = new ArrayList<>();
        List<Runnable> runs = new ArrayList<>();
        int chosen = -1;
        boolean albumsTab = dir == null && screen == NONE && tab == ALBUMS;
        if (screen != SETTINGS) {
            names.add("Seleccionar");
            runs.add(() -> { selecting = true; refresh(); });
        }
        if (screen == NONE) {
            names.add(0, "Cambiar diseño");
            runs.add(0, this::changeDesign);
            if (dir != null) {
                names.add("Foto aleatoria");
                runs.add(this::randomPhoto);
            }
            names.add("Presentación");
            runs.add(this::slideshow);
            if (dir == null) {
                names.add("Fotos duplicadas");
                runs.add(() -> { findMode = 0; findDuplicates(); });
                names.add("Estadísticas");
                runs.add(this::stats);
                names.add("Fijar como inicio");
                runs.add(() -> {
                    getPreferences(MODE_PRIVATE).edit().putInt("startTab", tab).apply();
                    Util.toast(this, "Archivitos abrirá en " + (tab == PHOTOS ? "Fotos" : "Álbumes"));
                });
            }
        }
        if (dir != null) {
            names.add("Limpiar álbum");
            runs.add(() -> {
                if (Util.media(dir).isEmpty()) Util.toast(this, "Este álbum no tiene fotos ni videos");
                else startActivity(new Intent(this, SwipeCleanActivity.class).putExtra("dir", dir.getPath()));
            });
            names.add("Ordenar en dos álbumes");
            runs.add(() -> {
                if (Util.media(dir).isEmpty()) Util.toast(this, "Este álbum no tiene fotos ni videos");
                else startActivity(new Intent(this, SortActivity.class).putExtra("src", dir.getPath()));
            });
            final File album = dir;
            final boolean shown = !Store.offTimeline().contains(album.getPath());
            names.add(shown ? "No mostrar en Fotos" : "Mostrar en Fotos");
            runs.add(() -> {
                Store.setOffTimeline(Collections.singletonList(album), shown);
                Util.toast(this, shown ? "Sus fotos ya no aparecen en la pantalla de Fotos" : "Sus fotos vuelven a aparecer en Fotos");
            });
            names.add("Fotos borrosas");
            runs.add(() -> { findMode = 1; findDir = album; findWeak(); });
            names.add("Fotos oscuras");
            runs.add(() -> { findMode = 2; findDir = album; findWeak(); });
            names.add("Fotos de un color");
            runs.add(() -> chooseColor(album));
            names.add("Nuevo subálbum");
            runs.add(this::newAlbum);
        }
        if (dir == null && screen == NONE && tab == PHOTOS) {
            String[] kinds = {"Todo", "Imágenes", "Videos", "GIFs"};
            chosen = names.size() + filter;
            for (int i = 0; i < kinds.length; i++) {
                final int kind = i;
                names.add(kinds[i]);
                runs.add(() -> { filter = kind; build(); });
            }
        }
        if (screen != SETTINGS) {
            boolean cards = albumsTab;
            String key = cards ? "albumColumns" : "columns";
            int now = cards ? albumColumns() : columns();
            int min = cards ? 2 : 3, max = cards ? 4 : 6;
            names.add("Miniaturas más grandes");
            runs.add(() -> setPref(key, Math.max(min, now - 1)));
            names.add("Miniaturas más pequeñas");
            runs.add(() -> setPref(key, Math.min(max, now + 1)));
        }
        if (albumsTab) {
            names.add("Crear álbum");
            runs.add(this::newAlbum);
            names.add("Crear una caja fuerte");
            runs.add(this::createVault);
            names.add("Mover álbumes de lugar");
            runs.add(this::startReorder);
            names.add("Álbumes ocultos");
            runs.add(this::showHidden);
        }
        if (names.isEmpty()) return;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(Look.popup(), 26));
        box.setPadding(0, dp(8), 0, dp(8));
        PopupWindow popup = new PopupWindow(box, dp(260), -2, true);
        popup.setElevation(dp(16));
        int lastGroup = -1;
        for (int i = 0; i < names.size(); i++) {
            String label = names.get(i);
            int g = menuGroup(label);
            if (lastGroup != -1 && g != lastGroup) {
                View line = new View(this);
                line.setBackgroundColor(Look.light ? 0x1F000000 : 0x26FFFFFF);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(1));
                lp.setMargins(dp(20), dp(6), dp(20), dp(6));
                box.addView(line, lp);
            }
            lastGroup = g;
            boolean on = i == chosen;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), 0, dp(14), 0);
            if (on) row.setBackground(round(Look.active(), 16));
            int res = menuIcon(label);
            if (res == -1) {
                TextView gif = text("GIF", 11, Gravity.CENTER);
                gif.setTypeface(Look.bold());
                gif.setTextColor(on ? Ui.BLUE : Look.text());
                gif.setBackground(round(0x00000000, 4));
                row.addView(gif, dp(24), dp(24));
            } else {
                ImageView ic = new ImageView(this);
                ic.setImageResource(res);
                ic.setColorFilter(on ? Ui.BLUE : Look.text());
                row.addView(ic, dp(22), dp(22));
            }
            TextView t = text(label, 16, Gravity.START);
            t.setPadding(dp(16), 0, 0, 0);
            if (on) t.setTextColor(Ui.BLUE);
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
            if (on) {
                TextView check = text("✓", 17, Gravity.CENTER);
                check.setTextColor(Ui.BLUE);
                row.addView(check);
            }
            Runnable run = runs.get(i);
            row.setOnClickListener(v -> { popup.dismiss(); run.run(); });
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, dp(48));
            rp.setMargins(dp(8), dp(1), dp(8), dp(1));
            box.addView(row, rp);
        }
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        box.setPivotX(dp(260));
        box.setPivotY(0);
        box.setScaleX(0.85f);
        box.setScaleY(0.85f);
        box.setAlpha(0f);
        popup.showAtLocation(list, Gravity.TOP | Gravity.END, dp(10), dp(90));
        box.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(140).start();
    }

    private static int menuGroup(String n) {
        if (n.equals("Seleccionar") || n.equals("Cambiar diseño")) return 0;
        if (n.equals("Todo") || n.equals("Imágenes") || n.equals("Videos") || n.equals("GIFs")) return 1;
        if (n.startsWith("Miniaturas")) return 2;
        if (n.contains("lbumes") || n.contains("lbum")) return n.equals("Nuevo subálbum") ? 4 : 3;
        return 4;
    }

    private static int menuIcon(String n) {
        switch (n) {
            case "Seleccionar": return R.drawable.ic_check;
            case "Foto aleatoria": return R.drawable.ic_shuffle;
            case "Cambiar diseño": return R.drawable.ic_albums;
            case "Presentación": return R.drawable.ic_play;
            case "Limpiar álbum": return R.drawable.ic_swipe;
            case "No mostrar en Fotos": return R.drawable.ic_eye_off;
            case "Mostrar en Fotos": return R.drawable.ic_photos;
            case "Fotos borrosas": return R.drawable.ic_zoom_in;
            case "Fotos oscuras": return R.drawable.ic_night;
            case "Fotos de un color": return R.drawable.ic_palette;
            case "Fotos duplicadas": return R.drawable.ic_copy;
            case "Ordenar en dos álbumes": return R.drawable.ic_albums;
            case "Estadísticas": return R.drawable.ic_usage;
            case "Fijar como inicio": return R.drawable.ic_pages;
            case "Crear álbum": return R.drawable.ic_add;
            case "Crear una caja fuerte": return R.drawable.ic_lock;
            case "Todo": return R.drawable.ic_albums;
            case "Imágenes": return R.drawable.ic_photos;
            case "Videos": return R.drawable.ic_video;
            case "GIFs": return -1;
            case "Miniaturas más grandes": return R.drawable.ic_zoom_in;
            case "Miniaturas más pequeñas": return R.drawable.ic_zoom_out;
            case "Ordenar álbumes": return R.drawable.ic_sort;
            case "Mover álbumes de lugar": return R.drawable.ic_move;
            case "Álbumes ocultos": return R.drawable.ic_lock;
            case "Nuevo subálbum": return R.drawable.ic_add;
            default: return R.drawable.ic_more;
        }
    }

    /** "Limpiar": pick an album, then go through its photos swiping to keep or delete. */
    private void chooseCleanAlbum() {
        MovePicker.pick(this, "Limpiar álbum", d -> {
            if (Util.media(d).isEmpty()) Util.toast(this, "Este álbum no tiene fotos ni videos");
            else startActivity(new Intent(this, SwipeCleanActivity.class).putExtra("dir", d.getPath()));
        });
    }

    private static final int MUSIC = 96, DOCS = 95, READING = 93, BLUETOOTH = 92;

    private GridLayout menuPinned; // holds the Settings entry, which stays still

    private void fillMenu(GridLayout grid, Dialog sheet, int width) {
        grid.removeAllViews();
        if (menuPinned != null) menuPinned.removeAllViews();
        List<Object[]> entries = new ArrayList<>(Arrays.asList(new Object[][]{
                {"Videos", R.drawable.ic_video, VIDEOS},
                {"Favoritos", R.drawable.ic_heart, FAVORITES},
                {"Recientes", R.drawable.ic_recent, RECENT},
                {"Papelera", R.drawable.ic_trash, TRASH},
                {"Notas", R.drawable.ic_note, NOTES},
                {"Música", R.drawable.ic_music, MUSIC},
                {"Documentos", R.drawable.ic_doc, DOCS},
                {"Lectura", R.drawable.ic_book, READING},
                {"Archivador", R.drawable.ic_archive, ARCHIVE},
                {"Bluetooth", R.drawable.ic_bluetooth, BLUETOOTH},
                {"Ajustes", R.drawable.ic_settings, SETTINGS}}));
        final List<Integer> order = new ArrayList<>();
        for (String p : getPreferences(MODE_PRIVATE).getString("menuOrder", "").split(",")) {
            try { if (!p.isEmpty()) order.add(Integer.parseInt(p)); } catch (NumberFormatException ignored) { }
        }
        entries.sort((x, y) -> {
            int i = order.indexOf((Integer) x[2]), j = order.indexOf((Integer) y[2]);
            return Integer.compare(i < 0 ? 1000 : i, j < 0 ? 1000 : j);
        });
        for (Object[] e : entries) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setPadding(0, dp(8), 0, dp(12));
            ImageView i = new ImageView(this);
            i.setImageResource((Integer) e[1]);
            i.setColorFilter(Look.text());
            i.setPadding(dp(14), dp(14), dp(14), dp(14));
            i.setBackground(round(Look.popup(), 28));
            item.addView(i, dp(52), dp(52));
            TextView t = text((String) e[0], 13, Gravity.CENTER);
            t.setPadding(0, dp(8), 0, 0);
            item.addView(t);
            item.setOnClickListener(v -> {
                sheet.dismiss();
                int id = (Integer) e[2];
                if (id == CLEAN) chooseCleanAlbum();
                else if (id == NOTES) startActivity(new Intent(this, NotesActivity.class));
                else if (id == MUSIC) startActivity(new Intent(this, MusicActivity.class));
                else if (id == DOCS) startActivity(new Intent(this, DocsActivity.class));
                else if (id == READING) startActivity(new Intent(this, BibleActivity.class));
                else if (id == BLUETOOTH) startActivity(new Intent(this, BluetoothActivity.class));
                else if (id == ARCHIVE) startActivity(new Intent(this, ArchiveActivity.class));
                else open(id);
            });
            item.setOnLongClickListener(v -> {
                Util.toast(this, "Arrástralo a otro lugar");
                v.startDragAndDrop(null, new View.DragShadowBuilder(v), e, 0);
                v.setAlpha(0.3f);
                return true;
            });
            item.setOnDragListener((v, ev) -> {
                switch (ev.getAction()) {
                    case DragEvent.ACTION_DRAG_STARTED: return true;
                    case DragEvent.ACTION_DRAG_ENTERED: v.setScaleX(1.12f); v.setScaleY(1.12f); return true;
                    case DragEvent.ACTION_DRAG_EXITED: v.setScaleX(1f); v.setScaleY(1f); return true;
                    case DragEvent.ACTION_DROP: {
                        Object[] from = (Object[]) ev.getLocalState();
                        int fi = -1, ti = -1;
                        for (int k = 0; k < entries.size(); k++) {
                            if (entries.get(k)[2].equals(from[2])) fi = k;
                            if (entries.get(k)[2].equals(e[2])) ti = k;
                        }
                        if (fi >= 0 && ti >= 0 && fi != ti) {
                            Object[] moved = entries.remove(fi);
                            entries.add(ti, moved);
                            StringBuilder sb = new StringBuilder();
                            for (Object[] x : entries) sb.append(x[2]).append(',');
                            getPreferences(MODE_PRIVATE).edit().putString("menuOrder", sb.toString()).apply();
                        }
                        return true;
                    }
                    case DragEvent.ACTION_DRAG_ENDED:
                        v.setScaleX(1f); v.setScaleY(1f); v.setAlpha(1f);
                        if (ev.getLocalState() == e) grid.post(() -> fillMenu(grid, sheet, width));
                        return true;
                }
                return true;
            });
            if (menuPinned != null && (Integer) e[2] == SETTINGS) {
                item.setOnLongClickListener(null);
                item.setOnDragListener(null);
                menuPinned.addView(item, new ViewGroup.LayoutParams((width - dp(16)) / 4, -2));
            } else grid.addView(item, new ViewGroup.LayoutParams((width - dp(16)) / 4, -2));
        }
    }

    /** Tall menu on the right edge: one column that scrolls up and down, slides in and lists its options one by one. */
    private void menuSheet() {
        final Dialog sheet = new Dialog(this);
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);
        final int itemW = dp(78);
        menuPinned = new GridLayout(this);
        menuPinned.setColumnCount(1);
        menuPinned.setPadding(dp(4), 0, dp(4), dp(8));
        LinearLayout box = new LinearLayout(this);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(Look.card());
        Look.style(bg, dp(34));
        box.setBackground(bg);
        FrameLayout outer = new FrameLayout(this);
        outer.setPadding(0, dp(30), dp(14), dp(14));
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(1);
        grid.setPadding(dp(4), dp(12), dp(4), dp(12));
        fillMenu(grid, sheet, itemW * 4 + dp(16));
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        sv.addView(grid);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        View sep = new View(this);
        sep.setBackgroundColor(0x22999999);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, dp(1));
        sl.setMargins(dp(14), 0, dp(14), dp(4));
        box.addView(sep, sl);
        box.addView(menuPinned, -2, -2);
        outer.addView(box, -1, -1);
        sheet.setContentView(outer);
        Window w = sheet.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.getDecorView().setPadding(0, 0, 0, 0);
        w.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        w.setWindowAnimations(R.style.SideMenuAnim);
        sheet.show();
        w.setLayout(itemW + dp(8) + dp(14), ViewGroup.LayoutParams.MATCH_PARENT);
        // the options appear one after another
        for (int i = 0; i < grid.getChildCount(); i++) {
            View c = grid.getChildAt(i);
            int fromBottom = grid.getChildCount() - 1 - i;
            c.setAlpha(0f);
            c.setTranslationY(dp(46));
            c.animate().alpha(1f).translationY(0).setStartDelay(140 + fromBottom * 45L).setDuration(260).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        }
    }

    private void openCamera() {
        Library.stale = true;
        try {
            startActivity(new Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            try {
                startActivity(new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE));
            } catch (Exception e2) { Util.toast(this, "No se encontró la cámara"); }
        }
    }

    /** Opens one photo picked by chance from the album being shown, or from the whole gallery on the home screen. */
    private void randomPhoto() {
        List<File> pool = new ArrayList<>();
        List<File> src = dir != null ? Util.media(dir) : screen == NONE ? library.media : new ArrayList<>();
        if (dir == null && screen != NONE) for (Row r : rows) if (r.files != null && !r.cards) src = r.files;
        for (File f : src) if (f.isFile() && !Util.isVideo(f) && !PhotoLock.is(f)) pool.add(f);
        if (pool.isEmpty()) { Util.toast(this, "No hay fotos para elegir"); return; }
        File pick = pool.get(new Random().nextInt(pool.size()));
        ViewerActivity.sequence = pool;
        startActivity(new Intent(this, ViewerActivity.class).putExtra("path", pick.getPath()));
    }

    // ---- Cambiar diseño ----

    private View designRow(int icon, String heading, Supplier<String> value, Runnable open) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(Ui.BLUE);
        head.addView(i, dp(20), dp(20));
        TextView h = text(heading.toUpperCase(new Locale("es")), 13, Gravity.START);
        h.setTextColor(0xFF999999);
        h.setTypeface(Look.bold());
        h.setPadding(dp(10), 0, 0, 0);
        head.addView(h);
        col.addView(head);
        LinearLayout box = new LinearLayout(this);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(round(Look.card(), 16));
        box.setPadding(dp(16), 0, dp(14), 0);
        TextView v = text(value.get(), 16, Gravity.START);
        box.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
        box.addView(text("▾", 16, Gravity.CENTER));
        box.setTag(v);
        box.setOnClickListener(x -> open.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(48));
        lp.topMargin = dp(8);
        col.addView(box, lp);
        col.setPadding(0, 0, 0, dp(18));
        col.setTag(new Object[]{v, value});
        return col;
    }

    private void changeDesign() {
        final boolean albums = dir == null && tab == ALBUMS;
        final int[] st = albums
                ? new int[]{pref("albumLayout", 0), pref("sort", 0) == 3 ? 3 : pref("sort", 0), pref("albumDir", 0), 0}
                : new int[]{pref("layout", 0), pref("photoSort", 0), pref("photoDir", 0), pref("sections", 0)};
        final String[] layouts = albums ? new String[]{"Cuadrícula", "Mosaico", "Lista"} : new String[]{"Cuadrícula", "Mosaico", "Lista"};
        final String[] sorts = albums ? new String[]{"Por nombre", "Más recientes", "Más archivos", "Mi orden"}
                : new String[]{"Por fecha", "Por nombre", "Por tamaño", "Por álbum", "Aleatoriamente"};
        final String[] secs = {"Por mes", "Por día", "Sin secciones"};
        final List<View> rowsList = new ArrayList<>();
        final Runnable[] refreshAll = {null};
        final Supplier<String[]> dirs = () -> {
            if (albums) return new String[]{"De la A a la Z", "De la Z a la A"};
            switch (st[1]) {
                case 1: return new String[]{"De la A a la Z", "De la Z a la A"};
                case 2: return new String[]{"El más grande primero", "El más pequeño primero"};
                case 3: return new String[]{"De la A a la Z", "De la Z a la A"};
                default: return new String[]{"El más nuevo primero", "El más viejo primero"};
            }
        };
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(Look.dialog(), 30));
        box.setPadding(dp(22), dp(22), dp(22), dp(12));
        TextView title = text("Cambiar diseño", 21, Gravity.START);
        title.setTypeface(Look.bold());
        title.setPadding(0, 0, 0, dp(18));
        box.addView(title);
        final Dialog[] dlg = new Dialog[1];
        View r1 = designRow(R.drawable.ic_albums, "Disposición", () -> layouts[st[0]], () -> {
            Ui.Menu mm = new Ui.Menu(this).in(() -> dlg[0]).title("Disposición");
            for (int i = 0; i < layouts.length; i++) {
                final int k = i;
                mm.add(layouts[i], i == 2 ? R.drawable.ic_menu : i == 1 ? R.drawable.ic_albums : R.drawable.ic_photos, st[0] == i, () -> { st[0] = k; refreshAll[0].run(); });
            }
            mm.show();
        });
        View r2 = designRow(R.drawable.ic_sort, "Ordenar", () -> sorts[st[1]], () -> {
            Ui.Menu mm = new Ui.Menu(this).in(() -> dlg[0]).title("Ordenar");
            for (int i = 0; i < sorts.length; i++) {
                final int k = i;
                mm.add(sorts[i], albums ? R.drawable.ic_sort : i == 4 ? R.drawable.ic_shuffle : R.drawable.ic_sort, st[1] == i, () -> { st[1] = k; st[2] = 0; refreshAll[0].run(); });
            }
            mm.show();
        });
        View r3 = designRow(R.drawable.ic_restore, "Dirección", () -> dirs.get()[Math.min(1, st[2])], () -> {
            String[] d = dirs.get();
            new Ui.Menu(this).in(() -> dlg[0]).title("Dirección")
                    .add(d[0], R.drawable.ic_sort, st[2] == 0, () -> { st[2] = 0; refreshAll[0].run(); })
                    .add(d[1], R.drawable.ic_sort, st[2] == 1, () -> { st[2] = 1; refreshAll[0].run(); })
                    .show();
        });
        View r4 = albums ? null : designRow(R.drawable.ic_recent, "Secciones", () -> secs[st[3]], () -> {
            Ui.Menu mm = new Ui.Menu(this).in(() -> dlg[0]).title("Secciones");
            for (int i = 0; i < secs.length; i++) {
                final int k = i;
                mm.add(secs[i], R.drawable.ic_recent, st[3] == i, () -> { st[3] = k; refreshAll[0].run(); });
            }
            mm.show();
        });
        rowsList.add(r1); rowsList.add(r2); rowsList.add(r3);
        if (r4 != null) rowsList.add(r4);
        for (View v : rowsList) box.addView(v);
        refreshAll[0] = () -> {
            for (View v : rowsList) {
                Object[] tag = (Object[]) v.getTag();
                ((TextView) tag[0]).setText(((Supplier<String>) tag[1]).get());
            }
            boolean hide = !albums && st[1] == 4 || albums && st[1] == 3;
            r3.setVisibility(hide ? View.GONE : View.VISIBLE);
            if (r4 != null) r4.setVisibility(st[1] != 0 ? View.GONE : View.VISIBLE);
        };
        refreshAll[0].run();

        Dialog d = new Dialog(this);
        dlg[0] = d;
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        TextView no = text("Cancelar", 15, Gravity.CENTER);
        no.setPadding(dp(18), 0, dp(18), 0);
        no.setOnClickListener(v -> d.dismiss());
        TextView ok = text("Aplicar", 15, Gravity.CENTER);
        ok.setTextColor(Color.WHITE);
        ok.setTypeface(Look.bold());
        ok.setBackground(round(Ui.BLUE, 23));
        ok.setPadding(dp(24), 0, dp(24), 0);
        ok.setOnClickListener(v -> {
            d.dismiss();
            android.content.SharedPreferences.Editor e = getPreferences(MODE_PRIVATE).edit();
            if (albums) {
                e.putInt("albumLayout", st[0]).putInt("sort", st[1]).putInt("albumDir", st[2]);
            } else {
                e.putInt("layout", st[0]).putInt("photoSort", st[1]).putInt("photoDir", st[2]).putInt("sections", st[3]);
            }
            e.apply();
            if (albums && st[1] == 3 && getPreferences(MODE_PRIVATE).getString("albumOrder", "").isEmpty()) startReorder();
            else build();
        });
        buttons.addView(no, -2, dp(46));
        buttons.addView(ok, -2, dp(46));
        box.addView(buttons);
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(box);
        d.setContentView(sv);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        d.show();
        w.setLayout(getResources().getDisplayMetrics().widthPixels - dp(36), -2);
    }

    // ---- Slideshow, statistics, start tab ----

    private void slideshow() {
        List<File> pool = new ArrayList<>();
        List<File> src = dir != null ? Util.media(dir) : new ArrayList<>(library.media);
        for (File f : src) if (f.isFile() && !Util.isVideo(f) && !PhotoLock.is(f)) pool.add(f);
        if (pool.isEmpty()) { Util.toast(this, "No hay fotos para la presentación"); return; }
        SlideshowActivity.pool = pool;
        startActivity(new Intent(this, SlideshowActivity.class));
    }

    private void stats() {
        final List<File> files = new ArrayList<>(library.media);
        final int albums = library.albums().size();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView wait = text("Calculando…", 15, Gravity.START);
        box.addView(wait);
        new Dlg(this).setTitle("Estadísticas").setIcon(R.drawable.ic_usage).setView(box).setPositiveButton("Cerrar", null).show();
        scanner.execute(() -> {
            int photos = 0, videos = 0, gifs = 0;
            long total = 0, biggest = 0;
            File biggestFile = null;
            Map<String, Integer> byMonth = new HashMap<>(), byAlbum = new HashMap<>();
            SimpleDateFormat fmt = new SimpleDateFormat("MMMM yyyy", new Locale("es", "CO"));
            for (File f : files) {
                if (Util.isVideo(f)) videos++; else if (Util.isGif(f)) gifs++; else photos++;
                long len = f.length();
                total += len;
                if (len > biggest) { biggest = len; biggestFile = f; }
                byMonth.merge(fmt.format(new Date(dateOf(f))), 1, Integer::sum);
                byAlbum.merge(f.getParentFile() == null ? "" : f.getParentFile().getName(), 1, Integer::sum);
            }
            String bestMonth = "", bestAlbum = "";
            int bm = 0, ba = 0;
            for (Map.Entry<String, Integer> e : byMonth.entrySet()) if (e.getValue() > bm) { bm = e.getValue(); bestMonth = e.getKey(); }
            for (Map.Entry<String, Integer> e : byAlbum.entrySet()) if (e.getValue() > ba) { ba = e.getValue(); bestAlbum = e.getKey(); }
            final String[][] lines = {
                    {"Fotos", String.valueOf(photos)}, {"Videos", String.valueOf(videos)}, {"GIFs", String.valueOf(gifs)},
                    {"Álbumes", String.valueOf(albums)}, {"Espacio usado", Formatter.formatFileSize(this, total)},
                    {"Archivo más pesado", biggestFile == null ? "-" : Formatter.formatFileSize(this, biggest)},
                    {"Mes con más archivos", bm == 0 ? "-" : bestMonth + " (" + bm + ")"},
                    {"Álbum más grande", ba == 0 ? "-" : bestAlbum + " (" + ba + ")"}};
            runOnUiThread(() -> {
                box.removeAllViews();
                for (String[] l : lines) {
                    LinearLayout row = new LinearLayout(this);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setBackground(round(Look.card(), 14));
                    row.setPadding(dp(14), 0, dp(14), 0);
                    TextView a = text(l[0], 14, Gravity.START);
                    a.setTextColor(0xFF999999);
                    row.addView(a, new LinearLayout.LayoutParams(0, -2, 1));
                    TextView b = text(l[1], 15, Gravity.END);
                    b.setTypeface(Look.bold());
                    row.addView(b);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(42));
                    lp.bottomMargin = dp(6);
                    box.addView(row, lp);
                }
            });
        });
    }

    // ---- Vault creation ----

    private void createVault() {
        if (Vault.has(this)) {
            Util.toast(this, "Ya tienes una caja fuerte");
            startActivity(new Intent(this, VaultActivity.class));
            return;
        }
        if (getSharedPreferences("vault", MODE_PRIVATE).getBoolean("skipWarning", false)) { vaultForm(); return; }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView info = text("Los elementos de la caja fuerte sólo están disponibles para esta aplicación y no para otras.\n\n"
                + "Si desinstalas esta aplicación o borras sus datos, perderás todos estos elementos.", 15, Gravity.START);
        info.setLineSpacing(0, 1.1f);
        box.addView(info);
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(16), 0, 0);
        line.addView(text("No preguntar nuevamente", 15, Gravity.START), new LinearLayout.LayoutParams(0, -2, 1));
        Switch never = new Switch(this);
        line.addView(never);
        box.addView(line);
        new Dlg(this).setTitle("Caja fuerte").setIcon(R.drawable.ic_lock).setView(box)
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Continuar", (d, w) -> {
                    if (never.isChecked()) getSharedPreferences("vault", MODE_PRIVATE).edit().putBoolean("skipWarning", true).apply();
                    vaultForm();
                }).show();
    }

    private void vaultForm() {
        final int[] method = {Vault.WORDS};
        final String[] names = {"", "Palabras", "Números", "Patrón"};
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        EditText name = new EditText(this);
        name.setHint("Nombre de la caja");
        name.setText("Caja fuerte");
        name.setSingleLine();
        name.setTextColor(Look.text());
        name.setHintTextColor(0xFF999999);
        name.setBackground(round(Look.card(), 16));
        name.setPadding(dp(16), 0, dp(16), 0);
        box.addView(name, new LinearLayout.LayoutParams(-1, dp(48)));
        TextView kind = text("Tipo de bloqueo: Palabras  ▾", 15, Gravity.START);
        kind.setBackground(round(Look.card(), 16));
        kind.setGravity(Gravity.CENTER_VERTICAL);
        kind.setPadding(dp(16), 0, dp(16), 0);
        final Dialog[] vdlg = new Dialog[1];
        kind.setOnClickListener(v -> new Ui.Menu(this).in(() -> vdlg[0]).title("Tipo de bloqueo")
                .add("Palabras", R.drawable.ic_letters, method[0] == Vault.WORDS, () -> { method[0] = Vault.WORDS; kind.setText("Tipo de bloqueo: Palabras  ▾"); })
                .add("Números", R.drawable.ic_hash, method[0] == Vault.NUMBERS, () -> { method[0] = Vault.NUMBERS; kind.setText("Tipo de bloqueo: Números  ▾"); })
                .add("Patrón", R.drawable.ic_dialpad, method[0] == Vault.PATTERN, () -> { method[0] = Vault.PATTERN; kind.setText("Tipo de bloqueo: Patrón  ▾"); })
                .show());
        LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(-1, dp(48));
        kl.topMargin = dp(10);
        box.addView(kind, kl);
        Switch lock = new Switch(this), trash = new Switch(this);
        lock.setChecked(true);
        trash.setChecked(true);
        for (Object[] o : new Object[][]{{"Bloquear al apagar la pantalla", lock}, {"Usar papelera", trash}}) {
            LinearLayout l = new LinearLayout(this);
            l.setGravity(Gravity.CENTER_VERTICAL);
            l.setPadding(dp(4), dp(8), dp(4), 0);
            l.addView(text((String) o[0], 15, Gravity.START), new LinearLayout.LayoutParams(0, -2, 1));
            l.addView((Switch) o[1]);
            box.addView(l, -1, dp(52));
        }
        vdlg[0] = new Dlg(this).setTitle("Nueva caja fuerte").setIcon(R.drawable.ic_lock).setView(box)
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Crear", (d, w) -> {
                    String n = name.getText().toString().trim();
                    Vault.setOptions(this, n.isEmpty() ? "Caja fuerte" : n, lock.isChecked(), trash.isChecked());
                    startActivity(new Intent(this, VaultActivity.class).putExtra("method", method[0]));
                }).show();
    }

    private void chooseSort() {
        String[] n = {"Nombre", "Más recientes", "Más archivos", "Mi orden"};
        Ui.Menu m = new Ui.Menu(this).title("Ordenar álbumes por");
        for (int i = 0; i < n.length; i++) {
            final int k = i;
            m.add(n[i], i == 3 ? R.drawable.ic_move : R.drawable.ic_sort, pref("sort", 0) == i, () -> {
                if (k == 3 && getPreferences(MODE_PRIVATE).getString("albumOrder", "").isEmpty()) startReorder();
                else setPref("sort", k);
            });
        }
        m.show();
    }

    private void showHidden() {
        List<String> paths = new ArrayList<>(Store.hidden());
        Collections.sort(paths);
        if (paths.isEmpty()) {
            Util.toast(this, "No hay álbumes ocultos. Mantén presionado un álbum para ocultarlo.");
            return;
        }
        String[] names = new String[paths.size()];
        for (int i = 0; i < names.length; i++) names[i] = new File(paths.get(i)).getName();
        new Dlg(this).setTitle("Toca un álbum para mostrarlo")
                .setItems(names, (d, i) -> {
                    Store.setHidden(Collections.singletonList(new File(paths.get(i))), false);
                    reload();
                })
                .setNegativeButton("Cerrar", null).show();
    }

    private void sort(List<File> albums) {
        int by = pref("sort", 0);
        Comparator<File> byName = (a, b) -> name(a).compareToIgnoreCase(name(b));
        Comparator<File> order = byName;
        if (by == 1) order = (a, b) -> Long.compare(library.info(b).newest, library.info(a).newest);
        if (by == 2) order = (a, b) -> Integer.compare(library.info(b).total, library.info(a).total);
        if (by == 3) {
            Map<String, Integer> at = new HashMap<>();
            int n = 0;
            for (String p : getPreferences(MODE_PRIVATE).getString("albumOrder", "").split("\n")) if (!p.isEmpty()) at.put(p, n++);
            albums.sort((a, b) -> {
                int x = at.containsKey(a.getPath()) ? at.get(a.getPath()) : Integer.MAX_VALUE;
                int y = at.containsKey(b.getPath()) ? at.get(b.getPath()) : Integer.MAX_VALUE;
                return x != y ? Integer.compare(x, y) : name(a).compareToIgnoreCase(name(b));
            });
            return;
        }
        // Camera and DCIM always go first.
        Comparator<File> first = Comparator.comparingInt(
                f -> f.getName().equals("Camera") ? 0 : f.getName().equals("DCIM") ? 1 : 2);
        albums.sort(first.thenComparing(order));
        if (pref("albumDir", 0) == 1 && by == 0) {
            List<File> head = new ArrayList<>(), rest = new ArrayList<>();
            for (File f : albums) (f.getName().equals("Camera") || f.getName().equals("DCIM") ? head : rest).add(f);
            Collections.reverse(rest);
            albums.clear();
            albums.addAll(head);
            albums.addAll(rest);
        }
    }

    private String name(File f) {
        if (f.equals(Util.ALBUMS)) return "Mis álbumes";
        if (f.getName().equals("Download")) return "Descargas";
        return f.getName();
    }

    private String title() {
        if (dir != null) return name(dir);
        String[] screens = {"", "Videos", "Favoritos", "Recientes", "Papelera", "Ajustes", "Duplicados"};
        if (screen == DUPLICATES) return findMode == 0 ? "Duplicados" : (findMode == 1 ? "Fotos borrosas" : findMode == 2 ? "Fotos oscuras" : "Color " + COLOR_NAMES[findColor]) + (findDir == null ? "" : " · " + findDir.getName());
        if (screen != NONE) return screens[screen];
        return tab == PHOTOS ? "Fotos" : "Álbumes";
    }

    private void newAlbum() {
        File parent = dir != null ? dir : Util.ALBUMS;
        Util.ask(this, dir != null ? "Nuevo subálbum" : "Nuevo álbum",
                "En «" + name(parent) + "» · Interno",
                dir != null ? "Nombre del subálbum" : "Nombre del álbum", "Crear", "", s -> {
            File n = new File(parent, s);
            if (n.exists() || !n.mkdirs()) Util.toast(this, "No se pudo crear (¿ya existe?)");
            else if (dir == null) Util.toast(this, "El álbum aparecerá aquí cuando tenga fotos");
            build();
        });
    }

    // ---- Bottom bar and selection ----

    private void clearSelection() {
        selected.clear();
        selecting = false;
    }

    private void buttons() {
        bar.removeAllViews();
        bar.setVisibility(selecting || (dir == null && screen == NONE) ? View.VISIBLE : View.GONE);
        if (!selecting) {
            tabButton("Fotos", R.drawable.ic_photos, tab == PHOTOS, () -> showTab(PHOTOS));
            tabButton("Álbumes", R.drawable.ic_albums, tab == ALBUMS, () -> showTab(ALBUMS));
            tabButton("Cámara", R.drawable.ic_camera, false, this::openCamera);
            tabButton("Menú", R.drawable.ic_menu, false, this::menuSheet);
            return;
        }
        if (screen == TRASH && dir == null) {
            action("Restaurar", R.drawable.ic_restore, () -> {
                Store.restore(this, selected);
                clearSelection();
                reload();
            });
            action("Eliminar", R.drawable.ic_trash, () ->
                    Util.confirm(this, "¿Eliminar para siempre? No se puede recuperar.", () -> {
                        Store.destroy(selected);
                        clearSelection();
                        build();
                    }));
            return;
        }
        boolean folders = false;
        for (File f : selected) if (f.isDirectory()) folders = true;
        if (!folders) action("Enviar", R.drawable.ic_send, this::share);
        if (!folders) action("Bluetooth", R.drawable.ic_bluetooth, () -> {
            for (File f : selected) if (PhotoLock.is(f)) { Util.toast(this, "Las fotos con clave no se pueden enviar. Quítales la clave primero."); return; }
            BtHub.sendFiles(this, new ArrayList<>(selected));
        });
        action("Mover", R.drawable.ic_move, () -> {
            Runnable go = () -> MovePicker.show(this, selected, dest -> {
                int failed = 0;
                for (File f : new ArrayList<>(selected)) if (!Util.move(this, f, dest)) failed++;
                if (failed > 0) Util.toast(this, "No se pudieron mover: " + failed);
                clearSelection();
                reload();
            });
            boolean system = false;
            for (File f : selected) if (f.isDirectory() && Library.isProtected(f)) system = true;
            if (system) Util.confirm(this, "Hay carpetas del sistema (como Pictures o DCIM). Android no deja mover la carpeta en sí, así que se moverá todo su contenido y la carpeta quedará vacía. ¿Continuar?", go);
            else go.run();
        });
        action("Borrar", R.drawable.ic_trash, () ->
                Util.confirmTrash(this, new ArrayList<>(selected), () -> {
                    int failed = Util.delete(this, selected);
                    if (failed > 0) Util.toast(this, "No se pudieron borrar: " + failed);
                    clearSelection();
                    reload();
                }));
        action("Más", R.drawable.ic_more, this::moreActions);
    }

    private void moreActions() {
        Ui.Menu menu = new Ui.Menu(this).title(selected.size() == 1 ? "1 seleccionado" : selected.size() + " seleccionados");
        List<File> dirs = new ArrayList<>(selected);
        dirs.removeIf(f -> !f.isDirectory());
        if (!dirs.isEmpty()) {
            final boolean allShown = Collections.disjoint(Store.offTimeline(), paths(dirs));
            menu.add(allShown ? "No mostrar en Fotos" : "Mostrar en Fotos", allShown ? R.drawable.ic_eye_off : R.drawable.ic_photos, () -> {
                Store.setOffTimeline(dirs, allShown);
                clearSelection();
                build();
            });
            menu.add("Ocultar álbum", R.drawable.ic_folder, () -> {
                Store.setHidden(dirs, true);
                clearSelection();
                reload();
            });
        } else {
            boolean remove = Store.favorites().containsAll(paths(selected));
            menu.add(remove ? "Quitar de favoritos" : "Añadir a favoritos", remove ? R.drawable.ic_heart_line : R.drawable.ic_heart, () -> {
                Store.setFavorite(selected, !remove);
                clearSelection();
                build();
            });
        }
        if (dirs.isEmpty() && screen != TRASH && screen != DUPLICATES) {
            menu.add("Limpiar desde aquí", R.drawable.ic_swipe, () -> {
                List<File> from = filesFromSelection();
                if (from.isEmpty()) return;
                clearSelection();
                build();
                SwipeCleanActivity.startWith(this, "Limpiar desde aquí", from);
            });
            menu.add("Ordenar desde aquí", R.drawable.ic_albums, () -> {
                List<File> from = filesFromSelection();
                if (from.isEmpty()) return;
                clearSelection();
                build();
                SortActivity.startWith(this, from);
            });
        }
        if (dirs.isEmpty() && screen != TRASH) menu.add("Mover a la bóveda", R.drawable.ic_lock, this::toVault);
        if (selected.size() == 1) {
            File one = selected.iterator().next();
            if (one.isFile()) menu.add("Información y metadatos", R.drawable.ic_info, () -> InfoActivity.start(this, one));
        }
        if (selected.size() == 1) menu.add("Renombrar", R.drawable.ic_edit, this::rename);
        menu.show();
    }

    /** The photos shown on screen, from the first selected one downwards. */
    private List<File> filesFromSelection() {
        List<File> shown = new ArrayList<>();
        for (Row r : rows) {
            if (r.listFile != null) { if (!r.listFile.isDirectory()) shown.add(r.listFile); }
            else if (r.files != null && !r.cards) for (File x : r.files) if (x.isFile()) shown.add(x);
        }
        int at = -1;
        for (int i = 0; i < shown.size() && at < 0; i++) if (selected.contains(shown.get(i))) at = i;
        List<File> out = new ArrayList<>();
        if (at < 0) return out;
        for (int i = at; i < shown.size(); i++) if (!PhotoLock.is(shown.get(i))) out.add(shown.get(i));
        return out;
    }

    private void toVault() {
        if (!Vault.has(this)) {
            Util.toast(this, "Primero crea tu bóveda en Menú → Ajustes → Bóveda");
            return;
        }
        final List<File> files = new ArrayList<>(selected);
        Util.confirm(this, "¿Cifrar lo seleccionado y moverlo a la bóveda? Saldrá de la galería.", () ->
                VaultAuth.unlockThen(this, () -> Work.run(this, "Cifrando…",
                        p -> { vaultResult = Vault.add(this, files, "", p); },
                        err -> {
                            Vault.Added r = vaultResult;
                            if (!Vault.anyOpen()) Vault.lock();
                            String msg = r == null ? "No se pudo cifrar" : r.ok + " cifrados" + (r.failed > 0 ? " · " + r.failed + " fallaron" : "")
                                    + (r.notDeleted > 0 ? " · " + r.notDeleted + " originales no se pudieron borrar" : "");
                            Util.toast(this, err instanceof Archives.Cancelled ? "Cancelado. " + msg : msg);
                            clearSelection();
                            Library.stale = true;
                            reload();
                        })));
    }

    private Vault.Added vaultResult;

    /** The media scanner hands back the content address other apps are allowed to read. */
    private void share() {
        for (File f : selected) if (PhotoLock.is(f)) { Util.toast(this, "Las fotos con clave no se pueden compartir. Quítales la clave primero."); return; }
        Shares.ask(this, new ArrayList<>(selected), this::shareOriginal);
    }

    private void shareOriginal() {
        List<String> files = paths(selected);
        List<Uri> uris = new ArrayList<>();
        final int[] pending = {files.size()};
        boolean video = false, photo = false;
        for (File f : selected) if (Util.isVideo(f)) video = true; else photo = true;
        String type = video && photo ? "*/*" : video ? "video/*" : "image/*";
        MediaScannerConnection.scanFile(getApplicationContext(), files.toArray(new String[0]), null,
                (path, uri) -> runOnUiThread(() -> {
                    if (uri != null) uris.add(uri);
                    if (--pending[0] > 0 || isDestroyed()) return;
                    if (uris.isEmpty()) {
                        Util.toast(this, "No se pudo enviar");
                        return;
                    }
                    Intent send = new Intent(uris.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE);
                    send.setType(type);
                    if (uris.size() == 1) send.putExtra(Intent.EXTRA_STREAM, uris.get(0));
                    else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, new ArrayList<>(uris));
                    ClipData clip = ClipData.newRawUri("", uris.get(0));
                    for (int i = 1; i < uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
                    send.setClipData(clip);
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(send, "Enviar"));
                    clearSelection();
                    build();
                }));
    }

    private static List<String> paths(Collection<File> files) {
        List<String> out = new ArrayList<>();
        for (File f : files) out.add(f.getPath());
        return out;
    }

    private void tabButton(String text, int icon, boolean active, Runnable run) {
        TextView t = text(text, 13, Gravity.CENTER);
        t.setPadding(0, dp(8), 0, dp(4));
        t.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        t.setCompoundDrawableTintList(ColorStateList.valueOf(Look.text()));
        if (active) t.setBackground(round(Look.active(), 32));
        t.setOnClickListener(v -> run.run());
        bar.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
    }


    private void action(String name, int icon, Runnable run) {
        tabButton(name, icon, false, () -> { if (!selected.isEmpty()) run.run(); });
        bar.getChildAt(bar.getChildCount() - 1).setAlpha(selected.isEmpty() ? 0.4f : 1f);
    }

    private void rename() {
        File f = selected.iterator().next();
        if (f.isDirectory() && Library.isProtected(f)) { renameSystem(f); return; }
        String full = f.getName();
        int dot = f.isFile() ? full.lastIndexOf('.') : -1;
        String ext = dot > 0 ? full.substring(dot) : "";
        Util.ask(this, "Renombrar", dot > 0 ? full.substring(0, dot) : full, s -> {
            File n = new File(f.getParentFile(), s + ext);
            if (n.exists() || !f.renameTo(n)) Util.toast(this, "No se pudo renombrar");
            else {
                Store.moved(f, n);
                if (n.isFile()) Util.scan(this, f, n);
                else for (File m : Util.media(n)) Util.scan(this, new File(f, m.getName()), m);
            }
            clearSelection();
            reload();
        });
    }

    /** A system folder can't be renamed: a new album with the new name takes all its contents instead. */
    private void renameSystem(File f) {
        Util.ask(this, "Nuevo nombre para «" + f.getName() + "»", "Android no deja renombrar esta carpeta del sistema: se creará un álbum con el nombre nuevo y se pasará ahí todo su contenido.", "Nombre del álbum", "Renombrar", "", s -> {
            File n = new File(f.getParentFile(), s);
            if (n.exists()) { Util.toast(this, "Ya existe un álbum con ese nombre"); return; }
            Toast.makeText(this, "Moviendo…", Toast.LENGTH_SHORT).show();
            final android.content.Context app = getApplicationContext();
            scanner.execute(() -> {
                int failed = Util.moveContents(app, f, n);
                runOnUiThread(() -> {
                    if (failed > 0) Util.toast(this, "No se pudieron mover: " + failed);
                    clearSelection();
                    reload();
                });
            });
        });
    }

    // ---- Navigation ----

    private void showTab(int which) {
        tab = which;
        dir = null;
        screen = NONE;
        query = "";
        positions.clear();
        build();
        list.setSelection(0);
    }

    private void open(int which) {
        clearSelection();
        screen = which;
        dir = null;
        build();
        list.setSelection(0);
    }

    private void toggle(File f) {
        selecting = true;
        if (!selected.remove(f)) selected.add(f);
        refresh();
    }

    private boolean reorderOn() { return reordering && dir == null && screen == NONE && tab == ALBUMS; }

    private File albumAt(float x, float y) {
        int pos = list.pointToPosition((int) x, (int) y);
        if (pos < 0 || pos >= rows.size()) return null;
        Row r = rows.get(pos);
        if (r.files == null || !r.cards || r.files.isEmpty()) return null;
        int idx = (int) (x / (list.getWidth() / (float) albumColumns()));
        return r.files.get(Math.max(0, Math.min(idx, r.files.size() - 1)));
    }

    private void saveOrder(List<File> order) {
        StringBuilder b = new StringBuilder();
        for (File f : order) b.append(f.getPath()).append('\n');
        getPreferences(MODE_PRIVATE).edit().putString("albumOrder", b.toString()).putInt("sort", 3).apply();
    }

    private void moveAlbum(File from, File to) {
        List<File> order = new ArrayList<>(shownAlbums);
        int i = order.indexOf(from), j = order.indexOf(to);
        if (i < 0 || j < 0) return;
        order.remove(i);
        order.add(j, from);
        saveOrder(order);
        build();
    }

    /** Starts the manual order from whatever order is on screen now. */
    private void startReorder() {
        query = "";
        if (pref("sort", 0) != 3 || getPreferences(MODE_PRIVATE).getString("albumOrder", "").isEmpty()) {
            List<File> now = library.albums();
            sort(now);
            saveOrder(now);
        }
        reordering = true;
        build();
        Util.toast(this, "Mantén presionado un álbum y arrástralo");
    }

    private void tap(File f) {
        if (reorderOn()) return;
        if (selecting) toggle(f);
        else if (f.isDirectory()) {
            positions.push(list.onSaveInstanceState());
            dir = f;
            build();
            list.setSelection(0);
        } else if (PhotoLock.is(f)) {
            startActivity(new Intent(this, LockedActivity.class).putExtra("path", f.getPath()));
        } else {
            List<File> around = new ArrayList<>();
            for (Row r : rows) if (r.files != null && !r.cards) for (File x : r.files) if (!PhotoLock.is(x)) around.add(x);
            ViewerActivity.sequence = around;
            startActivity(new Intent(this, ViewerActivity.class).putExtra("path", f.getPath()));
        }
    }

    private void back() {
        if (reordering) {
            reordering = false;
            build();
        } else if (selecting) {
            clearSelection();
            build();
        } else if (dir != null) {
            // Go to the parent album only if we came from it.
            dir = positions.size() > 1 ? dir.getParentFile() : null;
            build();
            if (!positions.isEmpty()) list.onRestoreInstanceState(positions.pop());
        } else if (screen == DUPLICATES) open(SETTINGS);
        else if (screen != NONE) open(NONE);
        else if (tab != PHOTOS) showTab(PHOTOS);
        else finish();
    }

    @Override public void onBackPressed() {
        if (drawer != null) closeDrawer(); else back();
    }

    // ---- Side drawer on the home screen ----

    private FrameLayout rootView, drawer;

    private void closeDrawer() {
        if (drawer == null) return;
        rootView.removeView(drawer);
        drawer = null;
    }

    private View drawerSection(String s) {
        TextView t = text(s, 13, Gravity.START);
        t.setTextColor(0xFF999999);
        t.setPadding(dp(24), dp(16), dp(24), dp(4));
        return t;
    }

    private View drawerEntry(int icon, String name, boolean on, Runnable run) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(dp(24), 0, dp(16), 0);
        if (on) l.setBackground(round(Look.active(), 28));
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(Look.text());
        l.addView(i, dp(22), dp(22));
        TextView t = text(name, 16, Gravity.START);
        t.setPadding(dp(20), 0, 0, 0);
        l.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        l.setOnClickListener(v -> { closeDrawer(); run.run(); });
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(8), dp(1), dp(8), dp(1));
        f.addView(l, -1, dp(50));
        return f;
    }


    private boolean drawerEdit;

    private List<String> prefList(String key) {
        List<String> l = new ArrayList<>();
        for (String s : getPreferences(MODE_PRIVATE).getString(key, "").split(",")) if (!s.isEmpty()) l.add(s);
        return l;
    }

    private void savePrefList(String key, List<String> l) {
        getPreferences(MODE_PRIVATE).edit().putString(key, android.text.TextUtils.join(",", l)).apply();
    }

    private void reopenDrawer() { closeDrawer(); openDrawer(); }

    /** Moves an entry up or down inside its group (the order is saved). */
    private void drawerMove(List<Object[]> items, String id, int by) {
        List<String> order = new ArrayList<>();
        for (Object[] e : drawerSorted(items)) order.add((String) e[0]);
        int i = order.indexOf(id);
        int group = 0;
        for (Object[] e : items) if (e[0].equals(id)) group = (Integer) e[4];
        int j = i + by;
        while (j >= 0 && j < order.size() && groupOf(items, order.get(j)) != group) j += by;
        if (i < 0 || j < 0 || j >= order.size()) return;
        order.add(j, order.remove(i));
        savePrefList("drawerOrder", order);
        reopenDrawer();
    }

    private int groupOf(List<Object[]> items, String id) {
        for (Object[] e : items) if (e[0].equals(id)) return (Integer) e[4];
        return 0;
    }

    private void drawerDrop(List<Object[]> items, String from, String to) {
        if (from.equals(to) || groupOf(items, from) != groupOf(items, to)) return;
        List<String> order = new ArrayList<>();
        for (Object[] e : drawerSorted(items)) order.add((String) e[0]);
        order.remove(from);
        order.add(order.indexOf(to), from);
        savePrefList("drawerOrder", order);
        reopenDrawer();
    }

    private List<Object[]> drawerSorted(List<Object[]> items) {
        List<String> order = prefList("drawerOrder");
        List<Object[]> sorted = new ArrayList<>(items);
        sorted.sort((x, y) -> {
            int i = order.indexOf((String) x[0]), j = order.indexOf((String) y[0]);
            return Integer.compare(i < 0 ? 1000 : i, j < 0 ? 1000 : j);
        });
        return sorted;
    }

    private void drawerBuild(LinearLayout p, List<Object[]> items) {
        List<String> hidden = prefList("drawerHidden");
        String[] titles = {null, "Personalizar", "Herramientas"};
        if (drawerEdit) {
            TextView hint = text("Mantén presionada una opción y arrástrala para cambiar el orden. Usa ▲ ▼ y el ojo para moverla u ocultarla.", 12, Gravity.START);
            hint.setTextColor(0xFF999999);
            hint.setPadding(dp(24), dp(4), dp(24), dp(4));
            p.addView(hint);
        }
        List<Object[]> sorted = drawerSorted(items);
        for (int g = 0; g < 3; g++) {
            if (titles[g] != null) p.addView(drawerSection(titles[g]));
            for (Object[] e : sorted) {
                if ((Integer) e[4] != g) continue;
                String id = (String) e[0];
                boolean off = hidden.contains(id);
                if (off && !drawerEdit) continue;
                View row = drawerEntryEx((Integer) e[1], (String) e[2], (Boolean) e[3], off, id, items, (Runnable) e[5]);
                p.addView(row);
            }
        }
        p.addView(drawerSection(""));
        if (!drawerEdit) {
            p.addView(drawerEntry(R.drawable.ic_edit, "Editar menú", false, () -> { drawerEdit = true; openDrawer(); }));
        } else {
            LinearLayout line = new LinearLayout(this);
            line.setGravity(Gravity.CENTER);
            line.setPadding(dp(16), dp(8), dp(16), 0);
            TextView reset = Ui.pill(this, "Restablecer", () -> {
                getPreferences(MODE_PRIVATE).edit().remove("drawerOrder").remove("drawerHidden").apply();
                reopenDrawer();
            });
            TextView done = Ui.pill(this, "Listo", () -> { drawerEdit = false; reopenDrawer(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMargins(dp(6), 0, dp(6), 0);
            line.addView(reset, lp);
            line.addView(done, lp);
            p.addView(line);
        }
    }

    private View drawerEntryEx(int icon, String name, boolean on, boolean off, String id, List<Object[]> items, Runnable run) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(dp(24), 0, dp(8), 0);
        if (on) l.setBackground(round(Look.active(), 28));
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(Look.text());
        l.addView(i, dp(22), dp(22));
        TextView t = text(name, 16, Gravity.START);
        t.setPadding(dp(20), 0, 0, 0);
        l.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(8), dp(1), dp(8), dp(1));
        f.addView(l, -1, dp(50));
        f.setAlpha(off ? 0.4f : 1f);
        if (drawerEdit) {
            TextView up = text("▲", 16, Gravity.CENTER), down = text("▼", 16, Gravity.CENTER);
            up.setOnClickListener(v -> drawerMove(items, id, -1));
            down.setOnClickListener(v -> drawerMove(items, id, 1));
            l.addView(up, dp(40), dp(40));
            l.addView(down, dp(40), dp(40));
            l.addView(icon(off ? R.drawable.ic_dot : R.drawable.ic_check, () -> {
                List<String> h = prefList("drawerHidden");
                if (off) h.remove(id); else h.add(id);
                savePrefList("drawerHidden", h);
                reopenDrawer();
            }), dp(40), dp(40));
        } else {
            l.setOnClickListener(v -> { closeDrawer(); run.run(); });
        }
        l.setOnLongClickListener(v -> {
            if (!drawerEdit) { drawerEdit = true; reopenDrawer(); return true; }
            v.startDragAndDrop(android.content.ClipData.newPlainText("e", id), new View.DragShadowBuilder(f), id, 0);
            return true;
        });
        f.setOnDragListener((v, e) -> {
            if (!(e.getLocalState() instanceof String)) return false;
            if (e.getAction() == DragEvent.ACTION_DROP) drawerDrop(items, (String) e.getLocalState(), id);
            return true;
        });
        return f;
    }

    private void openDrawer() {
        if (drawer != null) return;
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0x88000000);
        overlay.setOnClickListener(v -> closeDrawer());
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Look.dialog());
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(0, dp(24), 0, dp(24));
        TextView head = text("Archivitos", 24, Gravity.START);
        head.setTextColor(Ui.BLUE);
        head.setTypeface(Look.bold());
        head.setPadding(dp(24), dp(12), dp(24), dp(8));
        p.addView(head);
        // Summary of the gallery
        int videos = 0;
        for (File f : library.media) if (Util.isVideo(f)) videos++;
        int photos = library.media.size() - videos;
        StatFs fs = new StatFs(Util.ROOT.getPath());
        long total = fs.getTotalBytes(), free = fs.getAvailableBytes();
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(16), dp(14), dp(16), dp(14));
        info.setBackground(round(Look.card(), 22));
        info.addView(text(photos + " fotos · " + videos + " videos · " + library.albums().size() + " álbumes", 14, Gravity.START));
        ProgressBar used = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        used.setMax(1000);
        used.setProgress(total == 0 ? 0 : (int) ((total - free) * 1000 / total));
        used.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.BLUE));
        LinearLayout.LayoutParams ul = new LinearLayout.LayoutParams(-1, dp(8));
        ul.topMargin = dp(10);
        info.addView(used, ul);
        TextView space = text(String.format(Locale.US, "%.1f GB libres de %.1f GB", free / 1e9, total / 1e9), 12, Gravity.START);
        space.setTextColor(0xFF999999);
        space.setPadding(0, dp(6), 0, 0);
        info.addView(space);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, -2);
        il.setMargins(dp(16), dp(4), dp(16), dp(8));
        p.addView(info, il);

        List<Object[]> items = new ArrayList<>();
        items.add(new Object[]{"e0", R.drawable.ic_photos, "Fotos", tab == PHOTOS, 0, (Runnable) () -> showTab(PHOTOS)});
        items.add(new Object[]{"e1", R.drawable.ic_folder, "Álbumes", tab == ALBUMS, 0, (Runnable) () -> showTab(ALBUMS)});
        items.add(new Object[]{"e2", R.drawable.ic_camera, "Cámara", false, 0, (Runnable) this::openCamera});
        items.add(new Object[]{"e3", R.drawable.ic_sort, "Cambiar diseño", false, 1, (Runnable) this::changeDesign});
        if (!Look.retro) items.add(new Object[]{"e4", R.drawable.ic_palette, "Color del diseño", false, 1, (Runnable) () -> {
            Ui.Menu m = new Ui.Menu(this).title("Color del diseño");
            for (int i = 0; i < Look.ACCENTS.length; i++) {
                final int k = i;
                m.add(Look.ACCENT_NAMES[i], R.drawable.ic_dot, Look.ACCENTS[i], Look.accent(this) == i, () -> { Look.setAccent(this, k); recreate(); });
            }
            m.show();
        }});
        if (!Look.retro) items.add(new Object[]{"e5", Look.light ? R.drawable.ic_night : R.drawable.ic_dot, Look.light ? "Fondo oscuro" : "Fondo claro", false, 1, (Runnable) () -> { Look.setLight(this, !Look.light); recreate(); }});
        if (!Look.retro) items.add(new Object[]{"e6", R.drawable.ic_letters, "Color de letras", false, 1, (Runnable) () -> {
            int[] shown = {Look.light ? 0xFF000000 : 0xFFFFFFFF, 0xFF4A9BFF, 0xFFB57BFF};
            Ui.Menu m = new Ui.Menu(this).title("Color de letras");
            for (int i = 0; i < Look.INKS.length; i++) {
                final int k = i;
                m.add(Look.inkName(i), R.drawable.ic_dot, shown[i], Look.ink() == i, () -> { Look.setInk(this, k); recreate(); });
            }
            m.show();
        }});
        items.add(new Object[]{"e16", R.drawable.ic_sort, Look.retro ? "Diseño normal" : "Diseño retro", false, 1, (Runnable) () -> { Look.setRetro(this, !Look.retro); recreate(); }});
        items.add(new Object[]{"e7", R.drawable.ic_info, "Fijar esta pestaña como inicio", false, 1, (Runnable) () -> {
            setPref("startTab", tab);
            Util.toast(this, "Ahora la app abrirá en " + (tab == PHOTOS ? "Fotos" : "Álbumes"));
        }});
        items.add(new Object[]{"e8", R.drawable.ic_play, "Presentación", false, 2, (Runnable) this::slideshow});
        items.add(new Object[]{"e9", R.drawable.ic_usage, "Estadísticas", false, 2, (Runnable) this::stats});
        items.add(new Object[]{"e10", R.drawable.ic_copy, "Detector de fotos", false, 2, (Runnable) this::findChooser});
        items.add(new Object[]{"e12", R.drawable.ic_add, "Crear álbum", false, 2, (Runnable) this::newAlbum});
        items.add(new Object[]{"e13", R.drawable.ic_lock, "Crear una caja fuerte", false, 2, (Runnable) this::createVault});
        items.add(new Object[]{"e14", R.drawable.ic_restore, "Actualizar galería", false, 2, (Runnable) this::refreshAll});
        items.add(new Object[]{"e15", R.drawable.ic_settings, "Ajustes", false, 2, (Runnable) () -> open(SETTINGS)});
        drawerBuild(p, items);
        sv.addView(p, -1, -2);
        overlay.addView(sv, new FrameLayout.LayoutParams(dp(300), -1, Gravity.START));
        drawer = overlay;
        rootView.addView(overlay, -1, -1);
    }

    // ---- Views ----

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        Look.style(g, dp(radius));
        return g;
    }

    private TextView text(String s, int size, int gravity) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(Look.text());
        t.setGravity(gravity);
        return t;
    }

    private ImageView icon(int res, Runnable run) {
        ImageView i = new ImageView(this);
        i.setImageResource(res);
        i.setColorFilter(Look.text());
        i.setPadding(dp(14), dp(14), dp(14), dp(14));
        i.setOnClickListener(v -> run.run());
        return i;
    }

    private View pill(String s, Runnable run) {
        TextView t = text(s, 15, Gravity.CENTER);
        t.setTextColor(Color.WHITE);
        t.setBackground(round(Ui.BLUE, 28));
        t.setPadding(dp(24), dp(13), dp(24), dp(13));
        t.setOnClickListener(v -> run.run());
        LinearLayout box = new LinearLayout(this);
        box.setGravity(Gravity.CENTER);
        box.setPadding(0, dp(8), 0, dp(8));
        box.addView(t);
        return box;
    }

    private View setting(int res, int color, String title, String detail, Runnable run) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(16), dp(14), dp(16), dp(14));
        line.setBackground(round(Look.card(), 18));
        ImageView i = new ImageView(this);
        i.setImageResource(res);
        i.setPadding(dp(8), dp(8), dp(8), dp(8));
        i.setBackground(round(Look.retro ? 0xFF7C9A65 : color, 20));
        line.addView(i, dp(40), dp(40));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(16), 0, 0, 0);
        words.addView(text(title, 17, Gravity.START));
        TextView d = text(detail, 13, Gravity.START);
        d.setTextColor(Ui.BLUE);
        words.addView(d);
        line.addView(words);
        line.setOnClickListener(v -> run.run());
        FrameLayout outer = new FrameLayout(this);
        outer.setPadding(dp(12), dp(4), dp(12), dp(4));
        outer.addView(line, -1, -2);
        return outer;
    }

    /** Big cover with the album name, like a banner. */
    private View albumHeader() {
        FrameLayout box = new FrameLayout(this);
        box.setLayoutParams(new AbsListView.LayoutParams(-1, dp(240)));
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        List<File> own = Util.media(dir);
        File first = own.isEmpty() ? library.info(dir).cover : own.get(0);
        if (first != null && first.exists()) thumbnail(cover, first, 640);
        box.addView(cover, -1, -1);
        View shade = new View(this);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x33000000, 0xBB000000}));
        box.addView(shade, -1, -1);
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView heading = text(name(dir), 32, Gravity.CENTER);
        heading.setTextColor(Color.WHITE);
        words.addView(heading, -1, -2);
        long bytes = 0;
        for (File f : own) bytes += f.length();
        TextView summary = text((own.size() == 1 ? "1 archivo" : own.size() + " archivos")
                + "  ·  " + Formatter.formatFileSize(this, bytes), 14, Gravity.CENTER);
        summary.setTextColor(Color.WHITE);
        words.addView(summary, -1, -2);
        words.setPadding(0, 0, 0, dp(20));
        box.addView(words, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        ImageView back = icon(R.drawable.ic_back, this::back);
        ImageView more = icon(R.drawable.ic_more, this::overflow);
        back.setColorFilter(Color.WHITE);
        more.setColorFilter(Color.WHITE);
        back.setBackground(round(0xCC222224, 26));
        more.setBackground(round(0xCC222224, 26));
        FrameLayout.LayoutParams left = new FrameLayout.LayoutParams(dp(52), dp(52), Gravity.TOP | Gravity.START);
        left.setMargins(dp(14), dp(12), 0, 0);
        FrameLayout.LayoutParams right = new FrameLayout.LayoutParams(dp(52), dp(52), Gravity.TOP | Gravity.END);
        right.setMargins(0, dp(12), dp(14), 0);
        box.addView(back, left);
        box.addView(more, right);
        return box;
    }

    /** Looks for new photos and videos: walks the folders instead of trusting the media index. */
    private void refreshAll() {
        Library.stale = true;
        Library.exact = true;
        Util.toast(this, "Buscando fotos nuevas…");
        reload();
    }

    private View headerView() {
        if (selecting) return selectionHeader();
        if (dir != null) return albumHeader();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(text(title(), 34, Gravity.CENTER), new LinearLayout.LayoutParams(-1, dp(200)));
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(dp(8), 0, dp(8), 0);
        if (screen != NONE) actions.addView(icon(R.drawable.ic_back, this::back), dp(52), dp(52));
        else if (allowed()) actions.addView(icon(R.drawable.ic_menu, () -> { drawerEdit = false; openDrawer(); }), dp(52), dp(52));
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        if (allowed()) {
            if (screen == NONE) actions.addView(icon(R.drawable.ic_restore, this::refreshAll), dp(52), dp(52));
            if (screen == NONE && tab == ALBUMS) {
                actions.addView(icon(R.drawable.ic_search, () ->
                        Util.ask(this, "Buscar álbum", query, s -> { query = s; build(); })), dp(52), dp(52));
                actions.addView(icon(R.drawable.ic_add, this::newAlbum), dp(52), dp(52));
            }
            if (screen != SETTINGS)
                actions.addView(icon(R.drawable.ic_more, this::overflow), dp(52), dp(52));
        }
        box.addView(actions, new LinearLayout.LayoutParams(-1, dp(56)));
        return box;
    }

    private long stamp(File f) {
        Long d = library.dates.get(f);
        return d == null ? 0 : d;
    }

    private void thumbnail(ImageView image, File f) { thumbnail(image, f, 320); }

    private void thumbnail(ImageView image, File f, int side) { Thumbs.load(image, f, stamp(f), side); }

    /** Cover and count of an album card, worked out once per screen. */
    private Object[] cardInfo(File f) {
        Object[] info = covers.get(f);
        if (info != null) return info;
        Library.Info i = library.info(f);
        File cover = i.cover;
        int count = i.total;
        if (Library.isContainer(f)) { // a container counts and shows only its own files
            List<File> own = Util.media(f);
            cover = own.isEmpty() ? null : own.get(0);
            count = own.size();
        }
        info = new Object[]{cover, count};
        covers.put(f, info);
        return info;
    }

    private static final class Cell {
        FrameLayout root;
        ImageView image;
        TextView label, badge, mark, heart;
        File file;
        boolean card;
    }

    private Cell newCell(boolean card) {
        Cell c = new Cell();
        c.card = card;
        c.root = new FrameLayout(this);
        if (card) {
            c.root.setBackground(round(Look.card(), 22));
            c.root.setClipToOutline(true);
            if (Look.retro) { // green square frame drawn over the cover picture
                android.graphics.drawable.GradientDrawable frame = new android.graphics.drawable.GradientDrawable();
                frame.setColor(Color.TRANSPARENT);
                Look.style(frame, 0);
                c.root.setForeground(frame);
            }
        } else c.root.setBackgroundColor(Look.card());
        c.image = new ImageView(this);
        c.image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        c.root.addView(c.image, -1, -1);
        if (card) {
            c.label = text("", 14, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
            c.label.setMaxLines(2);
            c.label.setPadding(dp(6), 0, dp(6), dp(10));
            c.root.addView(c.label, -1, -1);
        } else {
            c.badge = text("", 12, Gravity.CENTER);
            c.badge.setTextColor(Color.WHITE);
            c.badge.setBackground(round(0x99000000, 10));
            c.badge.setPadding(dp(7), dp(2), dp(7), dp(2));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
            lp.setMargins(0, 0, dp(4), dp(4));
            c.root.addView(c.badge, lp);
            c.heart = text("♥", 15, Gravity.CENTER);
            c.heart.setTextColor(0xFFFF4D6D);
            c.heart.setShadowLayer(6, 0, 1, Color.BLACK);
            FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
            hp.setMargins(0, dp(4), dp(7), 0);
            c.root.addView(c.heart, hp);
        }
        c.mark = circle(false);
        FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP | Gravity.START);
        corner.setMargins(dp(8), dp(8), 0, 0);
        c.root.addView(c.mark, corner);
        c.root.setOnClickListener(v -> tap(c.file));
        c.root.setOnLongClickListener(v -> {
            if (reorderOn() && c.card) {
                v.startDragAndDrop(ClipData.newPlainText("album", c.file.getPath()), new View.DragShadowBuilder(v), c.file, 0);
                return true;
            }
            toggle(c.file);
            return true;
        });
        return c;
    }

    private void bind(Cell c, File f) {
        c.file = f;
        c.image.clearColorFilter();
        c.image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (c.card) {
            Object[] info = cardInfo(f);
            File cover = (File) info[0];
            if (cover != null) {
                thumbnail(c.image, cover);
                c.label.setTextColor(Color.WHITE);
                c.label.setShadowLayer(8, 0, 2, Color.BLACK);
                c.label.setBackgroundColor(0x33000000);
            } else {
                c.image.setTag(null);
                c.image.setScaleType(ImageView.ScaleType.CENTER);
                c.image.setImageResource(R.drawable.ic_folder);
                c.image.setColorFilter(Look.text());
                c.label.setTextColor(Look.text());
                c.label.setShadowLayer(0, 0, 0, 0);
                c.label.setBackgroundColor(Color.TRANSPARENT);
            }
            c.label.setText(name(f) + "\n" + info[1]);
        } else {
            thumbnail(c.image, f, thumbBoost * Math.max(160, getResources().getDisplayMetrics().widthPixels / (layoutMode == 1 ? Math.max(3, columns()) : columns())));
            boolean video = Util.isVideo(f), gif = Util.isGif(f);
            c.badge.setVisibility(video || gif ? View.VISIBLE : View.GONE);
            c.badge.setText(video ? "▶" : "GIF");
            c.heart.setVisibility(screen != FAVORITES && favSet.contains(f.getPath()) ? View.VISIBLE : View.GONE);
        }
        boolean pick = selecting;
        c.mark.setVisibility(pick ? View.VISIBLE : View.GONE);
        if (pick) styleCircle(c.mark, selected.contains(f), Color.WHITE, Color.BLACK);
    }

    private class Rows extends BaseAdapter {
        public int getCount() { return rows.size(); }
        public Object getItem(int i) { return rows.get(i); }
        public long getItemId(int i) { return i; }

        // Photo rows and album rows are reused while scrolling; the few other rows are not.
        @Override public int getViewTypeCount() { return 4; }
        @Override public int getItemViewType(int i) {
            Row r = rows.get(i);
            return r.listFile != null ? 3 : r.files == null ? IGNORE_ITEM_VIEW_TYPE : r.cards ? 1 : r.mosaic != 0 ? 2 : 0;
        }

        public View getView(int i, View old, ViewGroup parent) {
            Row r = rows.get(i);
            if (r.header) {
                if (r.view == null) r.view = headerView();
                return r.view;
            }
            if (r.view != null) return r.view;
            if (r.label != null) {
                TextView t = text(r.label, 17, Gravity.START);
                t.setTypeface(Look.bold());
                t.setPadding(dp(18), dp(18), dp(18), dp(10));
                if (!selecting || r.group == null) return t;
                LinearLayout line = new LinearLayout(MainActivity.this);
                line.setGravity(Gravity.CENTER_VERTICAL);
                line.setPadding(dp(20), 0, 0, 0);
                line.addView(circle(selected.containsAll(r.group), Look.text(), Look.background()), dp(26), dp(26));
                t.setPadding(dp(14), dp(18), dp(18), dp(10));
                line.addView(t);
                line.setOnClickListener(v -> selectGroup(r.group));
                return line;
            }
            if (r.listFile != null) return listLine(r.listFile, old);
            if (r.mosaic != 0) return mosaicLine(r, old, parent);
            return gridLine(r, old, parent);
        }

        @SuppressWarnings("unchecked")
        private View mosaicLine(Row r, View old, ViewGroup parent) {
            int cols = r.mcols;
            int gap = dp(3);
            int u = parent.getWidth() / cols;
            int tall = r.mosaic == 1 ? 2 : 1;
            FrameLayout box;
            List<Cell> cells;
            if (old instanceof FrameLayout && old.getTag() instanceof List) {
                box = (FrameLayout) old;
                cells = (List<Cell>) old.getTag();
            } else { // built once, then reused while scrolling
                box = new FrameLayout(MainActivity.this);
                cells = new ArrayList<>();
                for (int k = 0; k < 9; k++) {
                    Cell c = newCell(false);
                    cells.add(c);
                    box.addView(c.root);
                }
                box.setTag(cells);
            }
            box.setLayoutParams(new AbsListView.LayoutParams(-1, u * tall));
            // x, y, width units, height units
            List<int[]> spots = new ArrayList<>();
            if (r.mosaic == 1) {
                int bigX = r.flip ? cols - 2 : 0, rest = r.flip ? 0 : 2;
                spots.add(new int[]{bigX, 0, 2, 2});
                for (int j = 0; j < cols - 2; j++) {
                    spots.add(new int[]{rest + j, 0, 1, 1});
                    spots.add(new int[]{rest + j, 1, 1, 1});
                }
            } else {
                int wideX = r.flip ? cols - 2 : 0, rest = r.flip ? 0 : 2;
                spots.add(new int[]{wideX, 0, 2, 1});
                for (int j = 0; j < cols - 2; j++) spots.add(new int[]{rest + j, 0, 1, 1});
            }
            for (int k = 0; k < cells.size(); k++) {
                Cell c = cells.get(k);
                if (k >= r.files.size() || k >= spots.size()) { c.root.setVisibility(View.GONE); continue; }
                int[] s = spots.get(k);
                c.root.setVisibility(View.VISIBLE);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(s[2] * u - gap, s[3] * u - gap);
                lp.leftMargin = s[0] * u + gap / 2;
                lp.topMargin = s[1] * u + gap / 2;
                c.root.setLayoutParams(lp);
                thumbBoost = s[2];
                bind(c, r.files.get(k));
                thumbBoost = 1;
            }
            return box;
        }

        @SuppressWarnings("unchecked")
        private View gridLine(Row r, View old, ViewGroup parent) {
            int max = r.cards ? 4 : 6;
            LinearLayout line;
            List<Cell> cells;
            if (old instanceof LinearLayout && old.getTag() instanceof List) {
                line = (LinearLayout) old;
                cells = (List<Cell>) old.getTag();
            } else {
                line = new LinearLayout(MainActivity.this);
                cells = new ArrayList<>();
                for (int k = 0; k < max; k++) {
                    Cell c = newCell(r.cards);
                    cells.add(c);
                    line.addView(c.root);
                }
                line.setTag(cells);
            }
            int columns = r.cards ? albumColumns() : columns();
            int gap = dp(r.cards ? 11 : (layoutMode == 1 ? 5 : 1));
            int side = r.cards ? dp(14) - gap / 2 : 0;
            int size = (parent.getWidth() - 2 * side) / columns - gap;
            line.setPadding(side, 0, side, 0);
            for (int k = 0; k < max; k++) {
                Cell c = cells.get(k);
                if (k >= r.files.size()) {
                    c.root.setVisibility(View.GONE);
                    continue;
                }
                c.root.setVisibility(View.VISIBLE);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
                lp.setMargins(gap / 2, gap / 2, gap / 2, gap / 2);
                c.root.setLayoutParams(lp);
                bind(c, r.files.get(k));
            }
            return line;
        }
    }

    @Override protected void onDestroy() {
        scanner.shutdownNow();
        super.onDestroy();
    }
}
